/*
 * This file is part of Open Sudoku - an open-source Sudoku game.
 * Copyright (C) 2026 by Open Sudoku authors.
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.opensudokuce.repository

import app.cash.sqldelight.db.SqlDriver
import io.github.opensudokuce.backup.BackupContent
import io.github.opensudokuce.backup.BackupFormat
import io.github.opensudokuce.backup.BackupImportSource
import io.github.opensudokuce.backup.BackupWriter
import io.github.opensudokuce.db.OpenSudokuDatabase
import io.github.opensudokuce.db.Puzzles
import io.github.opensudokuce.game.FolderInfo
import io.github.opensudokuce.game.SudokuBoard
import io.github.opensudokuce.game.SudokuGame
import io.github.opensudokuce.game.VirtualFolder
import io.github.opensudokuce.game.currentTimeMillis
import io.github.opensudokuce.game.definition.PuzzleDefinitionCodec
import io.github.opensudokuce.game.io.FilePuzzleImportSource
import io.github.opensudokuce.game.io.ImportFile
import io.github.opensudokuce.game.io.ParsedPuzzle
import io.github.opensudokuce.game.io.PuzzleImportSource
import io.github.opensudokuce.game.nextstep.StrategyIds
import io.github.opensudokuce.game.rating.ratingStrategiesSerialize
import io.github.opensudokuce.game.state.SavedProgress
import io.github.opensudokuce.gui.settings.ImportStrategy
import io.github.opensudokuce.gui.settings.PuzzleSortOption
import io.github.opensudokuce.gui.settings.PuzzleStatusFilter

/** @param openBackup opens the backup file at a path, see `DatabaseDriverFactory` */
class SqlDelightSudokuRepository(
    private val driver: SqlDriver,
    private val openBackup: (path: String) -> SqlDriver = { error("Backups cannot be opened") }
) : SudokuRepository {

    private val database = OpenSudokuDatabase(driver)
    private val folderQueries = database.folderQueries
    private val puzzleQueries = database.puzzleQueries

    override fun getFolderList(withCounts: Boolean): List<FolderInfo> {
        val folders = folderQueries.selectAll().executeAsList().map { it.toFolderInfo() }
        if (withCounts) {
            folders.forEach { supplyCounts(it) }
        }
        return folders
    }

    override fun getVirtualFolders(): List<FolderInfo> =
        VirtualFolder.entries.mapNotNull { getFolderInfoWithCounts(it.id) }.filter { it.puzzleCount > 0 }

    override fun getFolderInfo(folderId: Long): FolderInfo? {
        return folderQueries.selectById(folderId).executeAsOneOrNull()?.toFolderInfo()
    }

    override fun getFolderInfoByName(name: String): FolderInfo? {
        return folderQueries.selectByName(name).executeAsOneOrNull()?.toFolderInfo()
    }

    override fun getFolderInfoWithCounts(folderId: Long): FolderInfo? {
        val folder = if (VirtualFolder.of(folderId) != null) FolderInfo(folderId, "", 0L) else getFolderInfo(folderId) ?: return null
        supplyCounts(folder)
        return folder
    }

    private fun supplyCounts(folder: FolderInfo) {
        val counts = if (folder.virtualFolder != null) {
            puzzleQueries.countPuzzlesByStateForVirtualFolder(folder.id) { state, count -> state to count }.executeAsList()
        } else {
            puzzleQueries.countPuzzlesByStateForFolder(folder.id) { state, count -> state to count }.executeAsList()
        }
        folder.puzzleCount = 0
        folder.solvedCount = 0
        folder.playingCount = 0
        for ((state, stateCount) in counts) {
            val count = stateCount.toInt()
            folder.puzzleCount += count
            if (state.toInt() == SudokuGame.GAME_STATE_COMPLETED) {
                folder.solvedCount = count
            } else if (state.toInt() == SudokuGame.GAME_STATE_PLAYING) {
                folder.playingCount = count
            }
        }
    }

    override fun insertFolder(name: String, created: Long): FolderInfo {
        val existing = getFolderInfoByName(name)
        if (existing != null) return existing

        val creationTime = if (created > 0L) created else currentTimeMillis()
        val rowId = database.transactionWithResult {
            folderQueries.insertFolder(creationTime, name)
            val id = folderQueries.lastInsertRowId().executeAsOne()
            if (id > 0L) id else (folderQueries.selectByName(name).executeAsOneOrNull()?._id ?: id)
        }
        val finalId = if (rowId > 0L) rowId else (getFolderInfoByName(name)?.id ?: rowId)
        return FolderInfo(finalId, name, creationTime)
    }

    override fun renameFolder(folderId: Long, name: String) {
        folderQueries.updateFolderName(name, folderId)
    }

    override fun deleteFolder(folderId: Long) {
        database.transaction {
            puzzleQueries.deletePuzzlesInFolder(folderId)
            folderQueries.deleteFolder(folderId)
        }
    }

    override fun folderExists(folderName: String): Boolean {
        return getFolderInfoByName(folderName) != null
    }

    override fun getPuzzle(puzzleId: Long, isEditMode: Boolean): SudokuGame? {
        return puzzleQueries.selectById(puzzleId).executeAsOneOrNull()?.toSudokuGame(isEditMode)
    }

    override fun findPuzzle(originalValues: String, isEditMode: Boolean): SudokuGame? {
        return puzzleQueries.selectByOriginalValues(originalValues).executeAsOneOrNull()?.toSudokuGame(isEditMode)
    }

    override fun findFolderNameOfPuzzle(originalValues: String, exceptPuzzleId: Long?): String? =
        puzzleQueries.selectFolderNameByOriginalValues(originalValues, exceptPuzzleId ?: -1L).executeAsOneOrNull()

    override fun findFolderNameOfPuzzle(puzzle: ParsedPuzzle): String? =
        findCopies(puzzle).firstNotNullOfOrNull { it.folderId }?.let { getFolderInfo(it)?.name }

    override fun insertCopies(folderId: Long, puzzles: List<ParsedPuzzle>) = database.transaction {
        puzzles.forEach { insertImported(it, folderId, isProgressKept = false) }
    }

    override fun findOrAddDecemberChallenge(folderName: String, userNote: String): Long {
        puzzleQueries.selectByOriginalValues(DECEMBER_CHALLENGE).executeAsOneOrNull()?.let { return it._id }
        val challenge = SudokuGame(SudokuBoard.fromString(DECEMBER_CHALLENGE, false)).apply {
            folderId = insertFolder(folderName).id
            created = currentTimeMillis()
            this.userNote = userNote
        }
        return insertPuzzle(challenge)
    }

    override fun isDecemberChallengeSolved(): Boolean =
        puzzleQueries.isSolvedByOriginalValues(DECEMBER_CHALLENGE, SudokuGame.GAME_STATE_COMPLETED.toLong()).executeAsOne()

    override fun getPuzzlesForFolder(
        folderId: Long,
        isEditMode: Boolean,
        statusFilter: PuzzleStatusFilter,
        withMistakes: Boolean,
        withHints: Boolean,
        sortOption: PuzzleSortOption,
        limit: Int,
        offset: Int
    ): List<SudokuGame> {
        val statusState = when (statusFilter) {
            PuzzleStatusFilter.ALL -> -1L
            PuzzleStatusFilter.NOT_STARTED -> SudokuGame.GAME_STATE_NOT_STARTED.toLong()
            PuzzleStatusFilter.PLAYING -> SudokuGame.GAME_STATE_PLAYING.toLong()
            PuzzleStatusFilter.SOLVED -> SudokuGame.GAME_STATE_COMPLETED.toLong()
        }
        val sortCode = when (sortOption) {
            PuzzleSortOption.NUMBER_ASC -> 0L
            PuzzleSortOption.NUMBER_DESC -> 1L
            PuzzleSortOption.CREATED_ASC -> 2L
            PuzzleSortOption.CREATED_DESC -> 3L
            PuzzleSortOption.TIME_ASC -> 4L
            PuzzleSortOption.TIME_DESC -> 5L
            PuzzleSortOption.STATUS_SOLVED_FIRST -> 6L
            PuzzleSortOption.STATUS_UNSOLVED_FIRST -> 7L
            PuzzleSortOption.LAST_PLAYED_DESC -> 8L
            PuzzleSortOption.LAST_PLAYED_ASC -> 9L
            PuzzleSortOption.RATING_DESC -> 10L
            PuzzleSortOption.RATING_ASC -> 11L
        }
        val rows = if (VirtualFolder.of(folderId) != null) {
            puzzleQueries.selectByVirtualFolderFiltered(
                virtualFolderId = folderId,
                statusState = statusState,
                withMistakes = if (withMistakes) 1L else 0L,
                withHints = if (withHints) 1L else 0L,
                sortOption = sortCode,
                limit = limit.toLong(),
                offset = offset.toLong(),
                mapper = ::Puzzles
            )
        } else {
            puzzleQueries.selectByFolderIdFiltered(
                folderId = folderId,
                statusState = statusState,
                withMistakes = if (withMistakes) 1L else 0L,
                withHints = if (withHints) 1L else 0L,
                sortOption = sortCode,
                limit = limit.toLong(),
                offset = offset.toLong(),
                mapper = ::Puzzles
            )
        }
        return rows.executeAsList().map { row ->
            row.toSudokuGame(isEditMode).apply { isHistoryOmitted = true }
        }
    }

    override fun countPuzzlesForFolder(
        folderId: Long,
        statusFilter: PuzzleStatusFilter,
        withMistakes: Boolean,
        withHints: Boolean
    ): Long {
        val statusState = when (statusFilter) {
            PuzzleStatusFilter.ALL -> -1L
            PuzzleStatusFilter.NOT_STARTED -> SudokuGame.GAME_STATE_NOT_STARTED.toLong()
            PuzzleStatusFilter.PLAYING -> SudokuGame.GAME_STATE_PLAYING.toLong()
            PuzzleStatusFilter.SOLVED -> SudokuGame.GAME_STATE_COMPLETED.toLong()
        }
        val count = if (VirtualFolder.of(folderId) != null) {
            puzzleQueries.countPuzzlesByVirtualFolderFiltered(
                virtualFolderId = folderId,
                statusState = statusState,
                withMistakes = if (withMistakes) 1L else 0L,
                withHints = if (withHints) 1L else 0L
            )
        } else {
            puzzleQueries.countPuzzlesByFolderFiltered(
                folderId = folderId,
                statusState = statusState,
                withMistakes = if (withMistakes) 1L else 0L,
                withHints = if (withHints) 1L else 0L
            )
        }
        return count.executeAsOne()
    }

    override fun insertPuzzle(game: SudokuGame): Long {
        val progress = game.savedProgress
        val targetFolder = if (game.folderId > 0L) game.folderId else 1L
        val rowId = database.transactionWithResult {
            puzzleQueries.insertPuzzle(
                folder_id = targetFolder,
                created = game.created,
                state = game.state.toLong(),
                time = game.playingDuration,
                mistake_counter = game.mistakeCounter?.toLong(),
                hint_usage = game.hintUsage?.toLong(),
                last_played = game.lastPlayed,
                title = game.title,
                original_values = game.originalValues,
                definition = game.definitionData,
                definition_hash = game.definitionHash,
                board_state = progress.boardState,
                history = progress.history,
                user_note = game.userNote,
                rating_level = game.ratingLevel.toLong(),
                rating_value = game.ratingValue.toLong(),
                suid = game.suid,
                solution = game.solution,
                rating_strategies = ratingStrategiesSerialize(game.ratingStrategies),
                rating_version = game.ratingVersion.toLong(),
                is_solver_used = if (game.usedSolver()) 1L else 0L,
                is_favorite = if (game.isFavorite) 1L else 0L
            )
            val id = puzzleQueries.lastInsertRowId().executeAsOne()
            if (id > 0L) id else (puzzleQueries.selectByOriginalValues(game.originalValues).executeAsOneOrNull()?._id ?: id)
        }
        game.id = rowId
        return rowId
    }

    override fun insertPuzzleWithId(game: SudokuGame) {
        val progress = game.savedProgress
        puzzleQueries.insertPuzzleWithId(
            id = game.id,
            folder_id = game.folderId,
            created = game.created,
            state = game.state.toLong(),
            time = game.playingDuration,
            mistake_counter = game.mistakeCounter?.toLong(),
            hint_usage = game.hintUsage?.toLong(),
            last_played = game.lastPlayed,
            title = game.title,
            original_values = game.originalValues,
            definition = game.definitionData,
            definition_hash = game.definitionHash,
            board_state = progress.boardState,
            history = progress.history,
            user_note = game.userNote,
            rating_level = game.ratingLevel.toLong(),
            rating_value = game.ratingValue.toLong(),
            suid = game.suid,
            solution = game.solution,
            rating_strategies = ratingStrategiesSerialize(game.ratingStrategies),
            rating_version = game.ratingVersion.toLong(),
            is_solver_used = if (game.usedSolver()) 1L else 0L,
            is_favorite = if (game.isFavorite) 1L else 0L
        )
    }

    override fun updatePuzzle(game: SudokuGame): Int {
        val progress = game.savedProgress
        puzzleQueries.updatePuzzle(
            folder_id = game.folderId,
            created = game.created,
            state = game.state.toLong(),
            time = game.playingDuration,
            mistake_counter = game.mistakeCounter?.toLong(),
            hint_usage = game.hintUsage?.toLong(),
            last_played = game.lastPlayed,
            title = game.title,
            original_values = game.originalValues,
            board_state = progress.boardState,
            history = progress.history,
            user_note = game.userNote,
            rating_level = game.ratingLevel.toLong(),
            rating_value = game.ratingValue.toLong(),
            suid = game.suid,
            solution = game.solution,
            rating_strategies = ratingStrategiesSerialize(game.ratingStrategies),
            rating_version = game.ratingVersion.toLong(),
            is_solver_used = if (game.usedSolver()) 1L else 0L,
            id = game.id
        )
        return 1
    }

    override fun updatePuzzleRating(
        puzzleId: Long,
        ratingVersion: Int,
        ratingLevel: Int,
        ratingValue: Int,
        ratingStrategies: Map<StrategyIds, Int>
    ) {
        puzzleQueries.updatePuzzleRating(
            rating_version = ratingVersion.toLong(),
            rating_level = ratingLevel.toLong(),
            rating_value = ratingValue.toLong(),
            rating_strategies = ratingStrategiesSerialize(ratingStrategies),
            id = puzzleId
        )
    }

    override fun updatePuzzleSuid(puzzleId: Long, suid: String) {
        puzzleQueries.updatePuzzleSuid(suid, puzzleId)
    }

    override fun updatePuzzleSolution(puzzleId: Long, solution: String?) {
        puzzleQueries.updatePuzzleSolution(solution, puzzleId)
    }

    override fun updateTitle(puzzleId: Long, title: String?) {
        puzzleQueries.updateTitle(title = title, id = puzzleId)
    }

    override fun updateDefinition(puzzleId: Long, definition: ByteArray?) {
        puzzleQueries.updateDefinition(definition = definition, id = puzzleId)
    }

    override fun updateUserNote(puzzleId: Long, userNote: String) {
        puzzleQueries.updateUserNote(user_note = userNote, id = puzzleId)
    }

    override fun updateFavorite(puzzleId: Long, isFavorite: Boolean) {
        puzzleQueries.updateFavorite(is_favorite = if (isFavorite) 1L else 0L, id = puzzleId)
    }

    override fun resetAllPuzzles(folderId: Long) {
        puzzleQueries.resetPuzzlesInFolder(folderId)
    }

    override fun resetPuzzle(puzzleId: Long, isTimeKept: Boolean) {
        val game = getPuzzle(puzzleId) ?: return
        game.reset(isTimeKept)
        updatePuzzle(game)
    }

    override fun deletePuzzle(puzzleId: Long) {
        puzzleQueries.deletePuzzle(puzzleId)
    }

    override fun getRandomPuzzleId(
        unsolved: Boolean,
        withMistakes: Boolean,
        withHints: Boolean,
        folderId: Long?
    ): Long? {
        return puzzleQueries.selectRandomPuzzleId(
            folderId = folderId,
            unsolved = if (unsolved) 1L else 0L,
            withMistakes = if (withMistakes) 1L else 0L,
            withHints = if (withHints) 1L else 0L
        ).executeAsOneOrNull()
    }

    override fun exportBackup(path: String, content: BackupContent, appVersion: String) =
        BackupWriter(driver).write(path, content, appVersion)

    override fun openImportFile(file: ImportFile): PuzzleImportSource =
        if (BackupFormat.isBackup(file)) BackupImportSource.open(file, openBackup) else FilePuzzleImportSource.scan(file)

    /** A stored copy of an imported puzzle. */
    private class ExistingCopy(
        val id: Long,
        val folderId: Long?,
        val created: Long,
        val state: Int,
        val lastPlayed: Long,
        val title: String?,
        val rating: Rating
    )

    private class Rating(val version: Long, val strategies: String?, val level: Long, val value: Long)

    private val ParsedPuzzle.rating: Rating
        get() = Rating(ratingVersion.toLong(), ratingStrategies, ratingLevel.toLong(), ratingValue.toLong())

    /** The copies of [puzzle] in all folders. They are always read from the indexed database, however large the import is. */
    private fun findCopies(puzzle: ParsedPuzzle): List<ExistingCopy> {
        val hash = puzzle.definitionHash
            ?: return puzzleQueries.selectCopies(puzzle.originalValues).executeAsList().map {
                ExistingCopy(
                    it._id, it.folder_id, it.created, it.state.toInt(), it.last_played, it.title,
                    Rating(it.rating_version, it.rating_strategies, it.rating_level, it.rating_value)
                )
            }
        val identity = identityOf(puzzle.definition)
        return puzzleQueries.selectCopiesByDefinitionHash(hash).executeAsList()
            .filter { identityOf(it.definition).contentEquals(identity) }
            .map {
                ExistingCopy(
                    it._id, it.folder_id, it.created, it.state.toInt(), it.last_played, it.title,
                    Rating(it.rating_version, it.rating_strategies, it.rating_level, it.rating_value)
                )
            }
    }

    private fun identityOf(definition: ByteArray?): ByteArray? =
        definition?.let { PuzzleDefinitionCodec.identityBytes(PuzzleDefinitionCodec.decode(it)) }

    private fun insertImported(puzzle: ParsedPuzzle, folderId: Long, isProgressKept: Boolean) {
        val progress = if (isProgressKept) puzzle.progress else SavedProgress.EMPTY
        puzzleQueries.insertPuzzle(
            folder_id = folderId,
            created = puzzle.created,
            state = if (isProgressKept) puzzle.state.toLong() else SudokuGame.GAME_STATE_NOT_STARTED.toLong(),
            time = if (isProgressKept) puzzle.time else 0L,
            mistake_counter = if (isProgressKept) puzzle.mistakeCounter?.toLong() else null,
            hint_usage = if (isProgressKept) puzzle.hintUsage?.toLong() else null,
            last_played = if (isProgressKept) puzzle.lastPlayed else 0L,
            title = puzzle.title,
            original_values = puzzle.originalValues,
            definition = puzzle.definition,
            definition_hash = puzzle.definitionHash,
            board_state = progress.boardState,
            history = progress.history,
            user_note = puzzle.userNote,
            rating_level = puzzle.ratingLevel.toLong(),
            rating_value = puzzle.ratingValue.toLong(),
            suid = puzzle.suid,
            solution = puzzle.solution,
            rating_strategies = puzzle.ratingStrategies,
            rating_version = puzzle.ratingVersion.toLong(),
            is_solver_used = if (isProgressKept && puzzle.usedSolver) 1L else 0L,
            is_favorite = if (puzzle.isFavorite) 1L else 0L
        )
    }

    private fun updateFromImport(existing: ExistingCopy, puzzle: ParsedPuzzle, created: Long, rating: Rating, isProgressKept: Boolean) {
        val progress = if (isProgressKept) puzzle.progress else SavedProgress.EMPTY
        puzzleQueries.updatePuzzle(
            folder_id = existing.folderId,
            created = created,
            state = if (isProgressKept) puzzle.state.toLong() else SudokuGame.GAME_STATE_NOT_STARTED.toLong(),
            time = if (isProgressKept) puzzle.time else 0L,
            mistake_counter = if (isProgressKept) puzzle.mistakeCounter?.toLong() else null,
            hint_usage = if (isProgressKept) puzzle.hintUsage?.toLong() else null,
            last_played = if (isProgressKept) puzzle.lastPlayed else 0L,
            title = puzzle.title ?: existing.title,
            original_values = puzzle.originalValues,
            board_state = progress.boardState,
            history = progress.history,
            user_note = puzzle.userNote,
            rating_level = rating.level,
            rating_value = rating.value,
            suid = puzzle.suid,
            solution = puzzle.solution,
            rating_strategies = rating.strategies,
            rating_version = rating.version,
            is_solver_used = if (isProgressKept && puzzle.usedSolver) 1L else 0L,
            id = existing.id
        )
        // An import never takes the mark away: files of older versions and text files know no favorites.
        if (puzzle.isFavorite) updateFavorite(existing.id, true)
    }

    override fun importPuzzles(
        source: PuzzleImportSource,
        targetFolderId: Long,
        targetFolderName: String?,
        importStrategy: ImportStrategy,
        onProgress: ((current: Int, total: Int, imported: Int, duplicates: Int) -> Unit)?,
        isCancelled: () -> Boolean
    ): ImportResult {
        if (source.puzzleCount == 0) {
            return ImportResult(
                totalProcessed = 0,
                importedCount = 0,
                duplicatesCount = 0,
                isCancelled = false,
                affectedFolderIds = emptySet(),
                updatedCount = 0
            )
        }

        val folderCache = mutableMapOf<String, Long>()

        // A folder chosen for the import takes all puzzles; without one they go to the folders named in the file.
        val chosenFolderName = targetFolderName?.takeIf { it.isNotBlank() }
        val isFolderChosen = chosenFolderName != null || targetFolderId > 0L

        fun getTargetFolderNameForPuzzle(puzzle: ParsedPuzzle): String? =
            if (isFolderChosen) chosenFolderName else puzzle.folderName?.takeIf { it.isNotBlank() }

        fun findExistingFolderId(puzzle: ParsedPuzzle): Long? {
            val name = getTargetFolderNameForPuzzle(puzzle)
            if (name != null) {
                // Existing folders are remembered too, so a large import looks each folder name up only once.
                return folderCache[name] ?: getFolderInfoByName(name)?.id?.also { folderCache[name] = it }
            }
            return if (targetFolderId > 0L) targetFolderId else null
        }

        fun resolveFolderIdOnDemand(puzzle: ParsedPuzzle): Long {
            val name = getTargetFolderNameForPuzzle(puzzle)
            if (name != null) {
                return folderCache.getOrPut(name) {
                    // The date in the file belongs to the folder of the file, not to one chosen for the import.
                    val created = puzzle.folderCreated.takeUnless { isFolderChosen } ?: 0L
                    insertFolder(name, created).id
                }
            }
            if (targetFolderId > 0L) {
                return targetFolderId
            }
            val fallbackName = "Imported"
            return folderCache.getOrPut(fallbackName) {
                val f = insertFolder(fallbackName)
                f.id
            }
        }

        fun newerRating(existing: ExistingCopy, puzzle: ParsedPuzzle): Rating =
            if (existing.rating.version < puzzle.ratingVersion) puzzle.rating else existing.rating

        var processed = 0
        var imported = 0
        var duplicates = 0
        var updated = 0
        var cancelled = false
        val affectedFolders = mutableSetOf<Long>()
        val total = source.puzzleCount
        val chunkSize = 500

        source.usePuzzles { puzzles ->
            // Puzzles are pulled one by one: a list of parsed puzzles with long histories can exceed the heap (issue #264).
            val iterator = puzzles.iterator()
            while (iterator.hasNext()) {
                if (isCancelled()) {
                    cancelled = true
                    break
                }
                database.transaction {
                    for (puzzle in iterator.asSequence().take(chunkSize)) {
                        if (isCancelled()) {
                            cancelled = true
                            break
                        }
                        val copies = findCopies(puzzle)
                        val folderId = findExistingFolderId(puzzle)
                        val copiesInFolder = copies.filter { it.folderId != null && it.folderId == folderId }
                        // A folder can hold several copies; the creation time tells them apart.
                        val sameCopy = copiesInFolder.filter { it.created == puzzle.created }.singleOrNull()
                        val isProgressKept = importStrategy != ImportStrategy.CLEAN

                        val isNew = when (importStrategy) {
                            ImportStrategy.NO_DUPLICATES -> copies.isEmpty() // ORIG not in DB
                            ImportStrategy.CLEAN -> copiesInFolder.isEmpty() // ORIG not in FOLDER
                            ImportStrategy.SYNCHRONIZE -> (sameCopy == null) // ORIG+CREATED not in FOLDER
                        }
                        val copyToUpdate = when (importStrategy) {
                            // Only newer progress replaces the stored one, and never that of a solved puzzle.
                            ImportStrategy.NO_DUPLICATES -> sameCopy?.takeIf {
                                it.state != SudokuGame.GAME_STATE_COMPLETED && it.lastPlayed < puzzle.lastPlayed
                            }
                            // Puzzles are imported without progress, so a started puzzle is left alone.
                            ImportStrategy.CLEAN -> sameCopy?.takeIf {
                                it.state == SudokuGame.GAME_STATE_NOT_STARTED
                            }
                            // Only newer progress replaces the stored one, and never that of a solved puzzle.
                            ImportStrategy.SYNCHRONIZE -> sameCopy?.takeIf {
                                it.state != SudokuGame.GAME_STATE_COMPLETED && it.lastPlayed < puzzle.lastPlayed
                            }
                        }
                        if (isNew) {
                            val destFolderId = resolveFolderIdOnDemand(puzzle)
                            insertImported(puzzle, destFolderId, isProgressKept)
                            affectedFolders.add(destFolderId)
                            imported++
                        } else if (copyToUpdate != null) {
                            updateFromImport(copyToUpdate, puzzle, puzzle.created, newerRating(copyToUpdate, puzzle), isProgressKept)
                            copyToUpdate.folderId?.let { affectedFolders.add(it) }
                            updated++
                        } else {
                            duplicates++
                        }
                        processed++
                    }
                }
                onProgress?.invoke(processed, total, imported, duplicates)
                if (cancelled) break
            }
        }

        return ImportResult(
            totalProcessed = processed,
            importedCount = imported,
            duplicatesCount = duplicates,
            isCancelled = cancelled,
            affectedFolderIds = affectedFolders,
            updatedCount = updated
        )
    }

    private companion object {
        const val DECEMBER_CHALLENGE = "690040013400792008000010000000409000004573200000020000000108000007000300041237890"
    }
}
