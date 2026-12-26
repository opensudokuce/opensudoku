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

import io.github.opensudokuce.gui.settings.PuzzleStatusFilter
import io.github.opensudokuce.gui.settings.PuzzleSortOption
import io.github.opensudokuce.gui.settings.PuzzleSortField
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.github.opensudokuce.db.OpenSudokuDatabase
import io.github.opensudokuce.db.createTestDriver
import io.github.opensudokuce.game.CellMarks
import io.github.opensudokuce.game.SudokuBoard
import io.github.opensudokuce.game.SudokuGame
import io.github.opensudokuce.game.VirtualFolder
import io.github.opensudokuce.game.currentTimeMillis
import io.github.opensudokuce.game.definition.PuzzleAttribution
import io.github.opensudokuce.game.io.ListPuzzleImportSource
import io.github.opensudokuce.game.io.ParsedPuzzle
import io.github.opensudokuce.game.io.SudokuImportExport
import io.github.opensudokuce.game.io.json.PuzzleSharing
import io.github.opensudokuce.game.nextstep.StrategyIds
import io.github.opensudokuce.game.nextstep.StrategyLevelIds
import io.github.opensudokuce.game.rating.ratingStrategiesSerialize
import io.github.opensudokuce.game.startOfLocalDay
import io.github.opensudokuce.gui.settings.ImportStrategy
import io.kotest.matchers.shouldNotBe
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class SudokuRepositoryTest {

    private lateinit var driver: SqlDriver
    private lateinit var database: OpenSudokuDatabase
    private lateinit var repository: SqlDelightSudokuRepository

    @BeforeTest
    fun setUp() {
        driver = createTestDriver()
        database = OpenSudokuDatabase(driver)
        repository = SqlDelightSudokuRepository(driver)
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private fun ParsedPuzzle.copy(
        userNote: String,
        state: Int = this.state,
        time: Long = this.time,
        lastPlayed: Long = this.lastPlayed,
        created: Long = this.created
    ) = ParsedPuzzle(originalValues = originalValues, userNote = userNote, state = state, time = time, lastPlayed = lastPlayed, created = created)

    @Test
    fun testFolderCrudAndCounts() {
        val folder1 = repository.insertFolder("Easy", 1000L)
        folder1.id shouldBe 1L
        folder1.name shouldBe "Easy"
        folder1.created shouldBe 1000L

        repository.folderExists("Easy") shouldBe true
        repository.folderExists("Nonexistent") shouldBe false

        val fetched = repository.getFolderInfo(folder1.id)
        fetched.shouldNotBeNull()
        fetched.name shouldBe "Easy"

        val fetchedByName = repository.getFolderInfoByName("Easy")
        fetchedByName.shouldNotBeNull()
        fetchedByName.id shouldBe folder1.id

        // Rename
        repository.renameFolder(folder1.id, "Very Easy")
        repository.getFolderInfo(folder1.id)?.name shouldBe "Very Easy"

        // Insert second folder
        repository.insertFolder("Medium", 2000L)
        val list = repository.getFolderList(withCounts = false)
        list shouldHaveSize 2

        // Delete folder
        repository.deleteFolder(folder1.id)
        repository.getFolderInfo(folder1.id).shouldBeNull()
    }

    @Test
    fun testPuzzleInsertAndRetrieval() {
        val folder = repository.insertFolder("TestFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_NOT_STARTED
        }

        val puzzleId = repository.insertPuzzle(game)
        puzzleId shouldBe 1L

        val loaded = repository.getPuzzle(puzzleId)
        loaded.shouldNotBeNull()
        loaded.id shouldBe puzzleId
        loaded.folderId shouldBe folder.id
        loaded.state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        loaded.board.originalValues shouldBe puzzleString

        // Find by original values
        val found = repository.findPuzzle(puzzleString)
        found.shouldNotBeNull()
        found.id shouldBe puzzleId
    }

    @Test
    fun testPuzzleUpdateAndCounts() {
        val folder = repository.insertFolder("CountsFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_NOT_STARTED
        }
        val puzzleId = repository.insertPuzzle(game)

        // Initial counts
        var folderWithCounts = repository.getFolderInfoWithCounts(folder.id)
        folderWithCounts.shouldNotBeNull()
        folderWithCounts.puzzleCount shouldBe 1
        folderWithCounts.solvedCount shouldBe 0
        folderWithCounts.playingCount shouldBe 0

        // Play and modify game
        val cell = game.board.getCell(0, 0)
        game.setCellValue(cell, 3, true)
        game.state = SudokuGame.GAME_STATE_PLAYING
        game.playingDuration = 120L
        game.mistakeCounter = 2
        game.hintUsage = 1
        repository.updatePuzzle(game)

        val updatedGame = repository.getPuzzle(puzzleId)
        updatedGame.shouldNotBeNull()
        updatedGame.state shouldBe SudokuGame.GAME_STATE_PLAYING
        updatedGame.playingDuration shouldBe 120L
        updatedGame.mistakeCounter shouldBe 2
        updatedGame.hintUsage shouldBe 1
        updatedGame.board.getCell(0, 0).value shouldBe 3
        updatedGame.hasSomethingToUndo() shouldBe true

        folderWithCounts = repository.getFolderInfoWithCounts(folder.id)
        folderWithCounts.shouldNotBeNull()
        folderWithCounts.playingCount shouldBe 1

        // Complete game
        game.state = SudokuGame.GAME_STATE_COMPLETED
        repository.updatePuzzle(game)
        folderWithCounts = repository.getFolderInfoWithCounts(folder.id)
        folderWithCounts.shouldNotBeNull()
        folderWithCounts.solvedCount shouldBe 1
        folderWithCounts.playingCount shouldBe 0

        // In edit mode (for solved puzzle), user-inputted values should not be shown
        val editModeGame = repository.getPuzzle(puzzleId, isEditMode = true)
        editModeGame.shouldNotBeNull()
        editModeGame.state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        editModeGame.board.isEditMode shouldBe true
        editModeGame.board.getCell(0, 0).value shouldBe 0
        editModeGame.playingDuration shouldBe 0L
        editModeGame.mistakeCounter shouldBe 0
        editModeGame.hintUsage shouldBe 0
        editModeGame.hasSomethingToUndo() shouldBe false
    }

    @Test
    fun `undone moves can be redone after reopening the puzzle`() {
        val folder = repository.insertFolder("Redo", 1000L)
        val game = SudokuGame("530070000600195000098000060800060003400803001700020006060000280000419005000080079").apply { folderId = folder.id }
        val puzzleId = repository.insertPuzzle(game)
        game.id = puzzleId
        game.setCellValue(game.board.getCell(0, 2), 4, isManual = true)
        game.undo()
        repository.updatePuzzle(game)

        val reopened = repository.getPuzzle(puzzleId).shouldNotBeNull()
        reopened.board.getCell(0, 2).value shouldBe 0
        reopened.hasSomethingToRedo() shouldBe true
        reopened.redo() shouldBe reopened.board.getCell(0, 2)
        reopened.board.getCell(0, 2).value shouldBe 4
        reopened.hasSomethingToRedo() shouldBe false
    }

    @Test
    fun testRatingAndSuidUpdates() {
        val folder = repository.insertFolder("RatingFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply { folderId = folder.id }
        val puzzleId = repository.insertPuzzle(game)

        val strategies = mapOf(
            StrategyIds.HIDDEN_SINGLE to 3,
            StrategyIds.NAKED_PAIR to 1
        )
        repository.updatePuzzleRating(puzzleId, 2, 3, 450, strategies)
        repository.updatePuzzleSuid(puzzleId, "suid-12345")
        repository.updatePuzzleSolution(puzzleId, "123456789...")

        val loaded = repository.getPuzzle(puzzleId)
        loaded.shouldNotBeNull()
        loaded.ratingVersion shouldBe 2
        loaded.ratingLevel shouldBe 3
        loaded.ratingValue shouldBe 450
        loaded.ratingStrategies[StrategyIds.HIDDEN_SINGLE] shouldBe 3
        loaded.ratingStrategies[StrategyIds.NAKED_PAIR] shouldBe 1
        loaded.suid shouldBe "suid-12345"
        loaded.solution shouldBe "123456789..."
    }

    @Test
    fun testResetAllPuzzles() {
        val folder = repository.insertFolder("ResetFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_PLAYING
            playingDuration = 300L
            mistakeCounter = 5
        }
        val puzzleId = repository.insertPuzzle(game)

        repository.resetAllPuzzles(folder.id)

        val resetGame = repository.getPuzzle(puzzleId)
        resetGame.shouldNotBeNull()
        resetGame.state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        resetGame.playingDuration shouldBe 0L
        resetGame.mistakeCounter shouldBe 0
        resetGame.hintUsage shouldBe 0
    }

    @Test
    fun testResetSinglePuzzle() {
        val folder = repository.insertFolder("ResetSingleFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_PLAYING
            playingDuration = 12345L
            mistakeCounter = 3
            hintUsage = 2
        }
        val puzzleId = repository.insertPuzzle(game)

        repository.resetPuzzle(puzzleId)

        val resetGame = repository.getPuzzle(puzzleId)
        resetGame.shouldNotBeNull()
        resetGame.state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        resetGame.playingDuration shouldBe 0L
        resetGame.mistakeCounter shouldBe 0
        resetGame.hintUsage shouldBe 0
    }

    @Test
    fun testCascadingDeleteFolder() {
        val folder = repository.insertFolder("CascadeFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply { folderId = folder.id }
        val puzzleId = repository.insertPuzzle(game)

        repository.deleteFolder(folder.id)

        repository.getFolderInfo(folder.id).shouldBeNull()
        repository.getPuzzle(puzzleId).shouldBeNull()
    }

    @Test
    fun testDatabaseSeeder() {
        DatabaseSeeder.seedIfEmpty(database, "Fácil", "Medio", "Difícil")

        val folders = repository.getFolderList(withCounts = true)
        folders shouldHaveSize 3

        folders[0].name shouldBe "Fácil"
        folders[0].puzzleCount shouldBe 30

        folders[1].name shouldBe "Medio"
        folders[1].puzzleCount shouldBe 30

        folders[2].name shouldBe "Difícil"
        folders[2].puzzleCount shouldBe 30

        val allPuzzles = repository.getPuzzlesForFolder(folders[0].id)
        allPuzzles shouldHaveSize 30

        // Idempotency: second run shouldn't re-seed
        DatabaseSeeder.seedIfEmpty(database, "Easy", "Medium", "Hard")
        repository.getFolderList() shouldHaveSize 3
    }

    @Test
    fun testUpdateUserNote() {
        val folder = repository.insertFolder("NotesFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)
        val game = SudokuGame(board).apply {
            folderId = folder.id
            userNote = "Initial note"
        }
        val puzzleId = repository.insertPuzzle(game)

        val retrieved1 = repository.getPuzzle(puzzleId)
        retrieved1.shouldNotBeNull()
        retrieved1.userNote shouldBe "Initial note"

        repository.updateUserNote(puzzleId, "Updated memo for strategy")
        val retrieved2 = repository.getPuzzle(puzzleId)
        retrieved2.shouldNotBeNull()
        retrieved2.userNote shouldBe "Updated memo for strategy"

        repository.updateUserNote(puzzleId, "")
        val retrieved3 = repository.getPuzzle(puzzleId)
        retrieved3.shouldNotBeNull()
        retrieved3.userNote shouldBe ""
    }

    @Test
    fun aTitleCanBeChangedAndRemoved() {
        val folder = repository.insertFolder("Titles", 1L)
        val clues = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        val id = repository.insertPuzzle(SudokuGame(SudokuBoard.fromString(clues, false)).apply { folderId = folder.id })
        for (title in listOf("First", "Second", null)) {
            repository.updateTitle(id, title)
            repository.getPuzzle(id)!!.title shouldBe title
            repository.getPuzzlesForFolder(folder.id).single().title shouldBe title
        }
    }

    @Test
    fun theDefinitionOfAPuzzleWithClassicRulesCanBeReplaced() {
        val folder = repository.insertFolder("Authors", 1L)
        val clues = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        fun shared(author: String, digits: String) = SudokuImportExport.parse(
            """{"format":"opensudoku-puzzle","version":1,"size":[9,9],"givens":[${digits.chunked(9).joinToString(",") { "\"${it.replace('0', '.')}\"" }}],"authors":[{"name":"$author"}]}"""
        ).single()
        repository.insertCopies(folder.id, listOf(shared("Bob", clues)))
        val game = repository.getPuzzlesForFolder(folder.id).single().let { repository.getPuzzle(it.id)!! }
        PuzzleAttribution.of(game.definitionData).authors shouldBe "Bob"

        val definition = shared("Ann", clues.reversed()).definition
        game.board = SudokuBoard.fromString(clues.reversed(), false)
        repository.updatePuzzle(game)
        repository.getPuzzle(game.id)!!.definitionData.shouldBeNull()
        repository.updateDefinition(game.id, definition)
        PuzzleAttribution.of(repository.getPuzzle(game.id)!!.definitionData).authors shouldBe "Ann"

        val variant = SudokuImportExport.parse("""{"format":"opensudoku-puzzle","version":1,"size":[4,4],"givens":["1...","..2.",".3..","...4"],"antiking":true}""")
        repository.insertCopies(folder.id, variant)
        val variantId = repository.getPuzzlesForFolder(folder.id).single { !it.isPlayable }.id
        repository.updateDefinition(variantId, null)
        repository.getPuzzle(variantId)!!.definitionData.contentEquals(variant.single().definition) shouldBe true
    }

    @Test
    fun testRandomPuzzleIdFilters() {
        val folder = repository.insertFolder("RandomTestFolder", 1000L)
        val puzzleString = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"
        val (board, _) = SudokuBoard.deserialize(puzzleString, false)

        // Puzzle 1: Not started
        val game1 = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_NOT_STARTED
        }
        val id1 = repository.insertPuzzle(game1)

        // Puzzle 2: Completed
        val game2 = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_COMPLETED
            mistakeCounter = 2
            hintUsage = 4
        }
        val id2 = repository.insertPuzzle(game2)

        // Puzzle 3: Playing with mistakes and hints
        val game3 = SudokuGame(board).apply {
            folderId = folder.id
            state = SudokuGame.GAME_STATE_PLAYING
            mistakeCounter = 3
            hintUsage = 1
        }
        val id3 = repository.insertPuzzle(game3)

        // Filter only unsolved: id1 and id3 match, id2 is excluded
        val randomUnsolved = repository.getRandomPuzzleId(unsolved = true, withMistakes = false, withHints = false)
        (randomUnsolved == id1 || randomUnsolved == id3) shouldBe true

        // Filter with mistakes & unsolved: only id3
        val randomMistakesUnsolved = repository.getRandomPuzzleId(unsolved = true, withMistakes = true, withHints = false)
        randomMistakesUnsolved shouldBe id3

        // Filter with hints & unsolved: only id3
        val randomHintsUnsolved = repository.getRandomPuzzleId(unsolved = true, withMistakes = false, withHints = true)
        randomHintsUnsolved shouldBe id3
    }

    @Test
    fun testBatchInsertPuzzlesWithDuplicatesAndCancellation() {
        val folder = repository.insertFolder("BatchPack", 1000L)
        val puzzle1 = "003020600900305001001806400008102900700000008006708200002609500800203009005010300"
        val puzzle2 = "200080300060070084030500209000105408000000000402706000301007040720040060004010003"
        val puzzle3 = "590000007040010083008034900001402000069000820000109300004670200980040030700000016"

        // Copies are matched by their creation date, so all of them have the same one.
        val created = 1000L

        // Pre-insert puzzle 1 into folder
        val (board1, _) = SudokuBoard.deserialize(puzzle1, false)
        repository.insertPuzzle(SudokuGame(board1).apply { folderId = folder.id ; this.created = created ; userNote = "(0) New puzzle1"})

        val lastPlayedDefault = 10000L
        val lastPlayedLower = lastPlayedDefault - 1L
        val lastPlayedHigher = lastPlayedDefault + 1L

        val batchPuzzles = listOf(
            ParsedPuzzle(originalValues = puzzle1, created = created, userNote = "(1) Duplicate of puzzle1, lastPlayed =="),
            ParsedPuzzle(originalValues = puzzle2, created = created, userNote = "(2) New puzzle2"),
            ParsedPuzzle(originalValues = puzzle2, created = created, userNote = "(3) Duplicate of puzzle2, lastPlayed equal"),
            ParsedPuzzle(originalValues = puzzle3, created = created, userNote = "(4) New puzzle3", lastPlayed = lastPlayedDefault),
            ParsedPuzzle(originalValues = puzzle3, created = created, userNote = "(5) Duplicate of puzzle3. import lastPlayed lower", lastPlayed = lastPlayedLower),
            ParsedPuzzle(originalValues = puzzle3, created = created, userNote = "(6) Duplicate of puzzle3. import lastPlayed higher", lastPlayed = lastPlayedHigher)
        )

        var progressCount = 0
        val result = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = batchPuzzles,
            importStrategy = ImportStrategy.NO_DUPLICATES,
            onProgress = { /*current*/ _, total, /*imported*/ _, /*duplicates*/ _ ->
                progressCount++
                total shouldBe 6
            }
        )

        result.totalProcessed shouldBe 6
        result.importedCount shouldBe 2 // (2), (4)
        result.updatedCount shouldBe 1 // (6)
        result.duplicatesCount shouldBe 3 // (1) , (3), (5)
        result.isCancelled shouldBe false
        progressCount shouldBe 1

        val inFolder = repository.getPuzzlesForFolder(folder.id)
        inFolder shouldHaveSize 3 // puzzle1 + puzzle2 + puzzle3

        // Test cancellation
        var cancelAfter = 1
        var processedSoFar = 0
        val cancelResult = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(
                ParsedPuzzle(originalValues = "100000000000000000000000000000000000000000000000000000000000000000000000000000000"),
                ParsedPuzzle(originalValues = "200000000000000000000000000000000000000000000000000000000000000000000000000000000")
            ),
            isCancelled = { true }
        )
        cancelResult.isCancelled shouldBe true
        cancelResult.importedCount shouldBe 0
    }

    @Test
    fun testInsertFolderAndBatchImportTargetResolution() {
        val newFolder = repository.insertFolder("Diabolical", 12345L)
        (newFolder.id > 0L) shouldBe true
        newFolder.name shouldBe "Diabolical"

        val puzStr = "123456789456789123789123456234567891567891234891234567345678912678912345912345678"
        val batchRes = repository.batchInsertPuzzles(
            targetFolderId = newFolder.id,
            puzzles = listOf(
                ParsedPuzzle(originalValues = puzStr, userNote = "Diabolical 1")
            )
        )
        batchRes.importedCount shouldBe 1
        batchRes.duplicatesCount shouldBe 0

        val inFolder = repository.getPuzzlesForFolder(newFolder.id)
        inFolder shouldHaveSize 1
        inFolder[0].folderId shouldBe newFolder.id
        inFolder[0].userNote shouldBe "Diabolical 1"
        // Verify board is accessible lazily
        inFolder[0].board.originalValues shouldBe puzStr
    }

    @Test
    fun testBatchImportDuplicateDetectionAcrossFoldersWithNoDuplicates() {
        val folder1 = repository.insertFolder("Source Folder", 100L)
        val folder2 = repository.insertFolder("Empty Target Folder", 200L)

        val puzzleStr = "123456789456789123789123456234567891567891234891234567345678912678912345912345678"
        // Pre-insert puzzle into folder1
        val (board, _) = SudokuBoard.deserialize(puzzleStr, false)
        repository.insertPuzzle(SudokuGame(board).apply {
            folderId = folder1.id
        })

        repository.getPuzzlesForFolder(folder1.id) shouldHaveSize 1
        repository.getPuzzlesForFolder(folder2.id) shouldHaveSize 0

        // Import identical puzzle into empty folder2 using NO_DUPLICATES strategy
        val result = repository.batchInsertPuzzles(
            targetFolderId = folder2.id,
            puzzles = listOf(
                ParsedPuzzle(originalValues = puzzleStr, userNote = "Should be skipped")
            ),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )

        result.totalProcessed shouldBe 1
        result.importedCount shouldBe 0
        result.duplicatesCount shouldBe 1
        result.updatedCount shouldBe 0

        // Folder 2 should still be completely empty
        repository.getPuzzlesForFolder(folder2.id) shouldHaveSize 0
    }

    @Test
    fun testBatchImportInProgressPuzzleTimestampComparisonInNoDuplicates() {
        val folder = repository.insertFolder("In-Progress Timestamp Folder", 150L)
        val puzzleStr = "123456789456789123789123456234567891567891234891234567345678912678912345912345678"

        val initialImport = ParsedPuzzle(
            originalValues = puzzleStr,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L,
            userNote = "Initial played puzzle"
        )

        // 1. Initial import of played puzzle
        val result1 = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(initialImport),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )
        result1.importedCount shouldBe 1
        result1.duplicatesCount shouldBe 0
        result1.updatedCount shouldBe 0

        // 2. Re-import with IDENTICAL lastPlayed timestamp (10000L) -> should be duplicate
        val result2 = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(initialImport),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )
        result2.importedCount shouldBe 0
        result2.duplicatesCount shouldBe 1
        result2.updatedCount shouldBe 0

        // 3. Re-import with OLDER lastPlayed timestamp (5000L < 10000L) -> should be duplicate
        val olderImport = initialImport.copy(lastPlayed = 5000L, userNote = "Older state")
        val result3 = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(olderImport),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )
        result3.importedCount shouldBe 0
        result3.duplicatesCount shouldBe 1
        result3.updatedCount shouldBe 0

        // 4. Re-import with NEWER lastPlayed timestamp (20000L > 10000L) -> should update
        val newerImport = initialImport.copy(lastPlayed = 20000L, userNote = "Newer state", time = 240000L)
        val result4 = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(newerImport),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )
        result4.importedCount shouldBe 0
        result4.duplicatesCount shouldBe 0
        result4.updatedCount shouldBe 1

        val updatedPuzzles = repository.getPuzzlesForFolder(folder.id)
        updatedPuzzles shouldHaveSize 1
        updatedPuzzles[0].userNote shouldBe "Newer state"
        updatedPuzzles[0].playingDuration shouldBe 240000L
        updatedPuzzles[0].lastPlayed shouldBe 20000L
    }

    @Test
    fun `a puzzle restarted with its time kept is stored and not overwritten by an older copy`() {
        val folder = repository.insertFolder("Restarted", 1L)
        val clues = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        val oldCopy = ParsedPuzzle(originalValues = clues, state = SudokuGame.GAME_STATE_PLAYING, time = 90_000L, lastPlayed = 10_000L, created = 5L)
        fun import(puzzle: ParsedPuzzle) = repository.batchInsertPuzzles(
            targetFolderId = folder.id, puzzles = listOf(puzzle), importStrategy = ImportStrategy.NO_DUPLICATES
        )
        import(oldCopy)
        val id = repository.getPuzzlesForFolder(folder.id).single().id

        val game = repository.getPuzzle(id)!!
        game.setCellValue(game.board.getCell(0, 2), 4, true)
        repository.updatePuzzle(game)
        repository.resetPuzzle(id, isTimeKept = true)

        import(oldCopy).duplicatesCount shouldBe 1
        val stored = repository.getPuzzle(id)!!
        stored.playingDuration shouldBe 90_000L
        stored.state shouldBe SudokuGame.GAME_STATE_PLAYING
        stored.board.getCell(0, 2).value shouldBe 0
        stored.hasSomethingToUndo() shouldBe false

        import(oldCopy.copy(userNote = "", time = 120_000L, lastPlayed = stored.lastPlayed + 1)).updatedCount shouldBe 1
        repository.getPuzzle(id)!!.playingDuration shouldBe 120_000L

        // Restarted from the beginning, the puzzle takes the progress of any started copy.
        repository.resetPuzzle(id)
        import(oldCopy).updatedCount shouldBe 1
    }

    @Test
    fun testBatchImportCleanStrategyAllowsImportIntoEmptyFolder() {
        val folder1 = repository.insertFolder("Source Folder 2", 300L)
        val folder2 = repository.insertFolder("Target Folder 2", 400L)

        val puzzleStr = "234567891567891234891234567345678912678912345912345678123456789456789123789123456"
        val (board, _) = SudokuBoard.deserialize(puzzleStr, false)
        repository.insertPuzzle(SudokuGame(board).apply {
            folderId = folder1.id
        })

        // Import into folder2 using CLEAN strategy
        val result = repository.batchInsertPuzzles(
            targetFolderId = folder2.id,
            puzzles = listOf(
                ParsedPuzzle(
                    originalValues = puzzleStr,
                    userNote = "Clean Import",
                    time = 5000L,
                    state = SudokuGame.GAME_STATE_PLAYING
                )
            ),
            importStrategy = ImportStrategy.CLEAN
        )

        result.totalProcessed shouldBe 1
        result.importedCount shouldBe 1
        result.duplicatesCount shouldBe 0
        result.updatedCount shouldBe 0

        val inFolder2 = repository.getPuzzlesForFolder(folder2.id)
        inFolder2 shouldHaveSize 1
        // Verify it was cleaned: state is NOT_STARTED and time is 0
        inFolder2[0].state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        inFolder2[0].playingDuration shouldBe 0L
    }

    @Test
    fun testBatchImport_Logic_RatingVersion() {
        // rating will be updated only if the new rating version is higher
        var currentImportStrategy = ImportStrategy.NO_DUPLICATES
        val folder1 = repository.insertFolder("Folder 1", 150L)
        val puzzle1 = "003020600900305001001806400008102900700000008006708200002609500800203009005010300"
        var puzzle1lastPlayedDB = 10000L
        var puzzle1RatingVersionDB = 3

        // rating set A
        val aRatingLevel = StrategyLevelIds.BASIC.getStrategyLevelId()
        val aRatingValue = 99
        val aRatingStrategies = mapOf( StrategyIds.HIDDEN_SINGLE to 2 , StrategyIds.NAKED_PAIR to  3)
        val aRatingStrategiesString = ratingStrategiesSerialize(aRatingStrategies)

        // rating set B
        val bRatingLevel = StrategyLevelIds.MASTER.getStrategyLevelId()
        val bRatingValue = 9
        val bRatingStrategies = mapOf( StrategyIds.NO_NEXT_STEP_FOUND to 1)
        val bRatingStrategiesString = ratingStrategiesSerialize(bRatingStrategies)

        // NO_DUPLICATES ... test all variants
        currentImportStrategy = ImportStrategy.NO_DUPLICATES

        // 1. Import of puzzle 1 in folder 1

        val puzzle1Import1 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB,
            ratingLevel = aRatingLevel,
            ratingValue = aRatingValue,
            ratingStrategies = aRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result1 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import1),
            importStrategy = currentImportStrategy
        )
        result1.importedCount shouldBe 1
        result1.duplicatesCount shouldBe 0
        result1.updatedCount shouldBe 0

        val inFolder1 = repository.getPuzzlesForFolder(folder1.id)
        inFolder1 shouldHaveSize 1
        // Verify rating
        inFolder1[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder1[0].ratingLevel shouldBe aRatingLevel
        inFolder1[0].ratingValue shouldBe aRatingValue
        inFolder1[0].ratingStrategies shouldBe aRatingStrategies

        // 2. Import of puzzle 1 in folder 1 as update
        // - with same rating version, but different rating data
        // - update, but no change of the ratings

        val puzzle1Import2 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB,
            ratingLevel = bRatingLevel,
            ratingValue = bRatingValue,
            ratingStrategies = bRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result2 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import2),
            importStrategy = currentImportStrategy
        )
        result2.importedCount shouldBe 0
        result2.duplicatesCount shouldBe 0
        result2.updatedCount shouldBe 1

        val inFolder2 = repository.getPuzzlesForFolder(folder1.id)
        inFolder2 shouldHaveSize 1
        // Verify rating
        inFolder2[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder2[0].ratingLevel shouldBe aRatingLevel
        inFolder2[0].ratingValue shouldBe aRatingValue
        inFolder2[0].ratingStrategies shouldBe aRatingStrategies

        // 3. Import of puzzle 1 in folder 1 as update
        // - with lower rating version, but different rating data
        // - update, but no change of the ratings

        val puzzle1Import3 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB -1,
            ratingLevel = bRatingLevel,
            ratingValue = bRatingValue,
            ratingStrategies = bRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result3 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import3),
            importStrategy = currentImportStrategy
        )
        result3.importedCount shouldBe 0
        result3.duplicatesCount shouldBe 0
        result3.updatedCount shouldBe 1

        val inFolder3 = repository.getPuzzlesForFolder(folder1.id)
        inFolder3 shouldHaveSize 1
        // Verify rating
        inFolder3[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder3[0].ratingLevel shouldBe aRatingLevel
        inFolder3[0].ratingValue shouldBe aRatingValue
        inFolder3[0].ratingStrategies shouldBe aRatingStrategies

        // 4. Import of puzzle 1 in folder 1 as update
        // - with higher rating version, but different rating data
        // - update, with change of the ratings

        val puzzle1Import4 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = ++puzzle1RatingVersionDB,
            ratingLevel = bRatingLevel,
            ratingValue = bRatingValue,
            ratingStrategies = bRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result4 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import4),
            importStrategy = currentImportStrategy
        )
        result4.importedCount shouldBe 0
        result4.duplicatesCount shouldBe 0
        result4.updatedCount shouldBe 1

        val inFolder4 = repository.getPuzzlesForFolder(folder1.id)
        inFolder4 shouldHaveSize 1
        // Verify rating
        inFolder4[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder4[0].ratingLevel shouldBe bRatingLevel
        inFolder4[0].ratingValue shouldBe bRatingValue
        inFolder4[0].ratingStrategies shouldBe bRatingStrategies

        // CLEAN ... test all variants
        currentImportStrategy = ImportStrategy.CLEAN

        // 5. Import of puzzle 1 in folder 1 as update
        // - with same rating version, but different rating data
        // - update, but no change of the ratings

        val puzzle1Import5 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB,
            ratingLevel = aRatingLevel,
            ratingValue = aRatingValue,
            ratingStrategies = aRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result5 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import5),
            importStrategy = currentImportStrategy
        )
        result5.importedCount shouldBe 0
        result5.duplicatesCount shouldBe 0
        result5.updatedCount shouldBe 1

        val inFolder5 = repository.getPuzzlesForFolder(folder1.id)
        inFolder5 shouldHaveSize 1
        // Verify rating
        inFolder5[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder5[0].ratingLevel shouldBe bRatingLevel
        inFolder5[0].ratingValue shouldBe bRatingValue
        inFolder5[0].ratingStrategies shouldBe bRatingStrategies

        // 6. Import of puzzle 1 in folder 1 as update
        // - with lower rating version, but different rating data
        // - update, but no change of the ratings

        val puzzle1Import6 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB -1,
            ratingLevel = aRatingLevel,
            ratingValue = aRatingValue,
            ratingStrategies = aRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result6 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import6),
            importStrategy = currentImportStrategy
        )
        result6.importedCount shouldBe 0
        result6.duplicatesCount shouldBe 0
        result6.updatedCount shouldBe 1

        val inFolder6 = repository.getPuzzlesForFolder(folder1.id)
        inFolder6 shouldHaveSize 1
        // Verify rating
        inFolder6[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder6[0].ratingLevel shouldBe bRatingLevel
        inFolder6[0].ratingValue shouldBe bRatingValue
        inFolder6[0].ratingStrategies shouldBe bRatingStrategies

        // 7. Import of puzzle 1 in folder 1 as update
        // - with higher rating version, but different rating data
        // - update, with change of the ratings

        val puzzle1Import7 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = ++puzzle1RatingVersionDB,
            ratingLevel = aRatingLevel,
            ratingValue = aRatingValue,
            ratingStrategies = aRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result7 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import7),
            importStrategy = currentImportStrategy
        )
        result7.importedCount shouldBe 0
        result7.duplicatesCount shouldBe 0
        result7.updatedCount shouldBe 1

        val inFolder7 = repository.getPuzzlesForFolder(folder1.id)
        inFolder7 shouldHaveSize 1
        // Verify rating
        inFolder7[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder7[0].ratingLevel shouldBe aRatingLevel
        inFolder7[0].ratingValue shouldBe aRatingValue
        inFolder7[0].ratingStrategies shouldBe aRatingStrategies

        // SYNCHRONIZE ... test all variants
        currentImportStrategy = ImportStrategy.SYNCHRONIZE

        // 8. Import of puzzle 1 in folder 1 as update
        // - with same rating version, but different rating data
        // - update, but no change of the ratings

        val puzzle1Import8 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB,
            ratingLevel = bRatingLevel,
            ratingValue = bRatingValue,
            ratingStrategies = bRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result8 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import8),
            importStrategy = currentImportStrategy
        )
        result8.importedCount shouldBe 0
        result8.duplicatesCount shouldBe 0
        result8.updatedCount shouldBe 1

        val inFolder8 = repository.getPuzzlesForFolder(folder1.id)
        inFolder8 shouldHaveSize 1
        // Verify rating
        inFolder8[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder8[0].ratingLevel shouldBe aRatingLevel
        inFolder8[0].ratingValue shouldBe aRatingValue
        inFolder8[0].ratingStrategies shouldBe aRatingStrategies

        // 9. Import of puzzle 1 in folder 1 as update
        // - with lower rating version, but different rating data
        // - update, but no change of the ratings

        val puzzle1Import9 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = puzzle1RatingVersionDB -1,
            ratingLevel = bRatingLevel,
            ratingValue = bRatingValue,
            ratingStrategies = bRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result9 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import9),
            importStrategy = currentImportStrategy
        )
        result9.importedCount shouldBe 0
        result9.duplicatesCount shouldBe 0
        result9.updatedCount shouldBe 1

        val inFolder9 = repository.getPuzzlesForFolder(folder1.id)
        inFolder9 shouldHaveSize 1
        // Verify rating
        inFolder9[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder9[0].ratingLevel shouldBe aRatingLevel
        inFolder9[0].ratingValue shouldBe aRatingValue
        inFolder9[0].ratingStrategies shouldBe aRatingStrategies

        // 10. Import of puzzle 1 in folder 1 as update
        // - with higher rating version, but different rating data
        // - update, with change of the ratings

        val puzzle1Import10 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 100L,
            ratingVersion = ++puzzle1RatingVersionDB,
            ratingLevel = bRatingLevel,
            ratingValue = bRatingValue,
            ratingStrategies = bRatingStrategiesString,
            userNote = "puzzle 1"
        )

        val result10 = repository.batchInsertPuzzles(
            targetFolderId = folder1.id,
            puzzles = listOf(puzzle1Import10),
            importStrategy = currentImportStrategy
        )
        result10.importedCount shouldBe 0
        result10.duplicatesCount shouldBe 0
        result10.updatedCount shouldBe 1

        val inFolder10 = repository.getPuzzlesForFolder(folder1.id)
        inFolder10 shouldHaveSize 1
        // Verify rating
        inFolder10[0].ratingVersion shouldBe puzzle1RatingVersionDB
        inFolder10[0].ratingLevel shouldBe bRatingLevel
        inFolder10[0].ratingValue shouldBe bRatingValue
        inFolder10[0].ratingStrategies shouldBe bRatingStrategies
    }

    @Test
    fun testBatchImport_StrategyClean_Logic_Duplicates() {
        val folderA = repository.insertFolder("Folder A", 150L)
        val folderB = repository.insertFolder("Folder B", 200L)
        val puzzle1 = "123456789456789123789123456234567891567891234891234567345678912678912345912345678"

        val initialImportA = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L,
            created = 100L,
            userNote = "Initial played puzzle in folder A"
        )

        // 1. Import of played puzzle in folder A
        val result1 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(initialImportA),
            importStrategy = ImportStrategy.CLEAN
        )
        result1.importedCount shouldBe 1
        result1.duplicatesCount shouldBe 0
        result1.updatedCount shouldBe 0

        // 2. Import of played puzzle in folder B
        val initialImportB = initialImportA.copy(userNote = "Initial played puzzle in folder B")
        val result2 = repository.batchInsertPuzzles(
            targetFolderId = folderB.id,
            puzzles = listOf(initialImportB),
            importStrategy = ImportStrategy.CLEAN
        )
        result2.importedCount shouldBe 1
        result2.duplicatesCount shouldBe 0
        result2.updatedCount shouldBe 0

        // 3. Re-import with identical data -> should be updated
        val result3 = repository.batchInsertPuzzles(
            targetFolderId = folderB.id,
            puzzles = listOf(initialImportB),
            importStrategy = ImportStrategy.CLEAN
        )
        result3.importedCount shouldBe 0
        result3.duplicatesCount shouldBe 0
        result3.updatedCount shouldBe 1

        // 4. Re-import with different CREATED -> should be duplicate
        val newerImport = initialImportB.copy(userNote = "Different CREATED", created = 200L)
        val result4 = repository.batchInsertPuzzles(
            targetFolderId = folderB.id,
            puzzles = listOf(newerImport),
            importStrategy = ImportStrategy.CLEAN
        )
        result4.importedCount shouldBe 0
        result4.duplicatesCount shouldBe 1
        result4.updatedCount shouldBe 0
    }

    @Test
    fun testBatchImport_StrategyClean_Logic_State() {
        val folderA = repository.insertFolder("Folder A", 150L)
        val puzzle1 = "123456789456789123789123456234567891567891234891234567345678912678912345912345678"
        val puzzle2 = "003020600900305001001806400008102900700000008006708200002609500800203009005010300"

        val puzzle1import0 = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L,
            created = 100L,
            userNote = "puzzle 1 with state PLAYING"
        )

        // 1. CLEAN-Import of puzzle 1 in folder A - state will be changed to NOT-STARTED
        val result1 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle1import0),
            importStrategy = ImportStrategy.CLEAN
        )
        result1.importedCount shouldBe 1
        result1.duplicatesCount shouldBe 0
        result1.updatedCount shouldBe 0

        // 2. Re-import with identical data -> should be updated
        val result2 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle1import0),
            importStrategy = ImportStrategy.CLEAN
        )
        result2.importedCount shouldBe 0
        result2.duplicatesCount shouldBe 0
        result2.updatedCount shouldBe 1

        // 3. Re-import with state NOT-STARTED -> should be updated
        val puzzle1import3 = puzzle1import0.copy(userNote = "with state NOT-STARTED", state = SudokuGame.GAME_STATE_NOT_STARTED)
        val result3 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle1import3),
            importStrategy = ImportStrategy.CLEAN
        )
        result3.importedCount shouldBe 0
        result3.duplicatesCount shouldBe 0
        result3.updatedCount shouldBe 1

        // 4. Re-import with state COMPLETED -> should be updated
        val puzzle1import4 = puzzle1import0.copy(userNote = "with state COMPLETED", state = SudokuGame.GAME_STATE_COMPLETED)
        val result4 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle1import4),
            importStrategy = ImportStrategy.CLEAN
        )
        result4.importedCount shouldBe 0
        result4.duplicatesCount shouldBe 0
        result4.updatedCount shouldBe 1

        // puzzle 2

        // 5. Create initial puzzle 2 with state PLAYING
        val (board, _) = SudokuBoard.deserialize(puzzle2, false)
        repository.insertPuzzle(SudokuGame(board).apply {
            folderId = folderA.id
            state = SudokuGame.GAME_STATE_PLAYING
            created = 100L
            userNote = "puzzle 2 with state PLAYING"
        })

        // prepare import data for puzzle 2
        val puzzle2import0 = ParsedPuzzle(
            originalValues = puzzle2,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            created = 100L,
            userNote = "puzzle 2 with state NOT-STARTED"
        )

        // 6. Re-import puzzle 2 with state NOT_STARTED -> should be duplicated
        val result6 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle2import0),
            importStrategy = ImportStrategy.CLEAN
        )
        result6.importedCount shouldBe 0
        result6.duplicatesCount shouldBe 1
        result6.updatedCount shouldBe 0

        // 7. Re-import puzzle 2 with state PLAYING -> should be duplicated
        val puzzle2import7 = puzzle2import0.copy(userNote = "state = PLAYING", state = SudokuGame.GAME_STATE_PLAYING)
        val result7 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle2import7),
            importStrategy = ImportStrategy.CLEAN
        )
        result7.importedCount shouldBe 0
        result7.duplicatesCount shouldBe 1
        result7.updatedCount shouldBe 0

        // 8. Re-import puzzle 2 with state COMPLETED -> should be duplicated
        val puzzle2import8 = puzzle2import0.copy(userNote = "state = COMPLETED", state = SudokuGame.GAME_STATE_COMPLETED)
        val result8 = repository.batchInsertPuzzles(
            targetFolderId = folderA.id,
            puzzles = listOf(puzzle2import8),
            importStrategy = ImportStrategy.CLEAN
        )
        result8.importedCount shouldBe 0
        result8.duplicatesCount shouldBe 1
        result8.updatedCount shouldBe 0

    }

    @Test
    fun testBatchImport_StrategySynchronize_Logic_Duplicates() {
        var resultX: ImportResult
        var puzzleX: ParsedPuzzle
        var inFolderX: List<SudokuGame>

        val folder = repository.insertFolder("Sync Folder", 500L)

        val puzzle1 = "345678912678912345912345678123456789456789123789123456234567891567891234891234567"

        val createdBase = 100L
        val createdMinus = createdBase - 1L
        val createdPlus = createdBase + 1L

        // 1. Insert puzzle 1 in an empty folder

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L,
            created = createdBase,
            userNote = "puzzle 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 1
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 0

        // 2. Insert puzzle 1 again, but with a higher CREATED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L,
            created = createdPlus,
            userNote = "puzzle 1 with higher created - copy 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 1
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 0

        // 3. Insert puzzle 1 again, but with a lower CREATED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L,
            created = createdMinus,
            userNote = "puzzle 1 with lower created - copy 2"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 1
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 0

        // 4. Check count of puzzles in folder
        inFolderX = repository.getPuzzlesForFolder(folder.id)
        inFolderX shouldHaveSize 3

        // 5. Update puzzle 1 copy 1

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = 10000L + 1L,
            created = createdPlus,
            userNote = "puzzle 1 with higher created - copy 1 - update"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 1

        // 6. Check if the correct one got the update
        inFolderX = repository.getPuzzlesForFolder(folder.id)
        inFolderX shouldHaveSize 3

        for (game in inFolderX) {
            if (game.created == createdPlus)
                game.userNote shouldBe "puzzle 1 with higher created - copy 1 - update"
            else
                game.userNote shouldNotBe "puzzle 1 with higher created - copy 1 - update"
        }
    }

    @Test
    fun testBatchImport_StrategySynchronize_Logic_State() {
        var resultX: ImportResult
        var puzzleX: ParsedPuzzle
        var inFolderX: List<SudokuGame>

        val folder = repository.insertFolder("Sync Folder", 500L)

        val puzzle1 = "345678912678912345912345678123456789456789123789123456234567891567891234891234567"

        var puzzle1lastPlayedDB = 10000L

        // 1. Insert puzzle 1 in an empty folder with state GAME_STATE_NOT_STARTED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 1
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 0

        // 2. Try to update with lower lastPlayed in state GAME_STATE_NOT_STARTED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = puzzle1lastPlayedDB -1L,
            created = 1000L,
            userNote = "puzzle 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 1
        resultX.updatedCount shouldBe 0

        // 3. Try to update with equal lastPlayed in state GAME_STATE_NOT_STARTED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 1
        resultX.updatedCount shouldBe 0

        // 4. Update with higher lastPlayed in state GAME_STATE_NOT_STARTED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_NOT_STARTED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1 - update 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 1

        // 5. Check update
        inFolderX = repository.getPuzzlesForFolder(folder.id)
        inFolderX shouldHaveSize 1
        inFolderX[0].userNote shouldBe "puzzle 1 - update 1"

        // 6. Update with higher lastPlayed in state GAME_STATE_NOT_STARTED the state to GAME_STATE_PLAYING

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1 - update 2"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 1

        // 7. Check update
        inFolderX = repository.getPuzzlesForFolder(folder.id)
        inFolderX shouldHaveSize 1
        inFolderX[0].userNote shouldBe "puzzle 1 - update 2"
        inFolderX[0].state shouldBe SudokuGame.GAME_STATE_PLAYING

        // 8. Try to update with lower lastPlayed in state GAME_STATE_PLAYING

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = puzzle1lastPlayedDB -1L,
            created = 1000L,
            userNote = "puzzle 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 1
        resultX.updatedCount shouldBe 0

        // 9. Try to update with equal lastPlayed in state GAME_STATE_PLAYING

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 1
        resultX.updatedCount shouldBe 0

        // 10. Update with higher lastPlayed in state GAME_STATE_PLAYING

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_PLAYING,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1 - update 3"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 1

        // 11. Check update
        inFolderX = repository.getPuzzlesForFolder(folder.id)
        inFolderX shouldHaveSize 1
        inFolderX[0].userNote shouldBe "puzzle 1 - update 3"

        // 12. Update with higher lastPlayed in state GAME_STATE_PLAYING the state to GAME_STATE_COMPLETED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_COMPLETED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1 - update 4"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 0
        resultX.updatedCount shouldBe 1

        // 13. Check update
        inFolderX = repository.getPuzzlesForFolder(folder.id)
        inFolderX shouldHaveSize 1
        inFolderX[0].userNote shouldBe "puzzle 1 - update 4"
        inFolderX[0].state shouldBe SudokuGame.GAME_STATE_COMPLETED

        // 14. Try to update with higher lastPlayed in state GAME_STATE_COMPLETED

        puzzleX = ParsedPuzzle(
            originalValues = puzzle1,
            state = SudokuGame.GAME_STATE_COMPLETED,
            time = 120000L,
            lastPlayed = ++puzzle1lastPlayedDB,
            created = 1000L,
            userNote = "puzzle 1 - update 5"
        )

        resultX = repository.batchInsertPuzzles(
            targetFolderId = folder.id,
            puzzles = listOf(puzzleX),
            importStrategy = ImportStrategy.SYNCHRONIZE
        )
        resultX.importedCount shouldBe 0
        resultX.duplicatesCount shouldBe 1
        resultX.updatedCount shouldBe 0

    }

    @Test
    fun testBatchImportAllDuplicatesDoesNotCreateFolder() {
        val folder = repository.insertFolder("Existing Folder", 600L)
        val puzzleStr = "456789123789123456123456789567891234891234567234567891678912345912345678345678912"
        val (board, _) = SudokuBoard.deserialize(puzzleStr, false)
        repository.insertPuzzle(SudokuGame(board).apply {
            folderId = folder.id
        })

        // 1. Importing with explicit targetFolderName when all are duplicates
        val resultTargetName = repository.batchInsertPuzzles(
            targetFolderId = 0L,
            targetFolderName = "Never Created Folder",
            puzzles = listOf(
                ParsedPuzzle(originalValues = puzzleStr)
            ),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )

        resultTargetName.importedCount shouldBe 0
        resultTargetName.duplicatesCount shouldBe 1
        repository.folderExists("Never Created Folder") shouldBe false
        repository.getFolderInfoByName("Never Created Folder").shouldBeNull()

        // 2. Importing with file-specified folderName when all are duplicates
        val resultFileFolder = repository.batchInsertPuzzles(
            targetFolderId = 0L,
            puzzles = listOf(
                ParsedPuzzle(
                    originalValues = puzzleStr,
                    folderName = "File Level Folder Never Created"
                )
            ),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )

        resultFileFolder.importedCount shouldBe 0
        resultFileFolder.duplicatesCount shouldBe 1
        repository.folderExists("File Level Folder Never Created") shouldBe false
        repository.getFolderInfoByName("File Level Folder Never Created").shouldBeNull()
    }

    @Test
    fun testBatchInsertPuzzlesRoutingAndFallbacks() {
        val existingFolder = repository.insertFolder("Existing Folder", 100L)
        val puzzleStr1 = "123456789456789123789123456234567891567891234891234567345678912678912345912345678"
        val puzzleStr2 = "987654321654321987321987654876543219543219876219876543765432198432198765198765432"

        // 1. The chosen folder wins over the folder named in the file
        val result1 = repository.batchInsertPuzzles(
            targetFolderId = existingFolder.id,
            puzzles = listOf(
                ParsedPuzzle(
                    originalValues = puzzleStr1,
                    folderName = "Explicit XML Folder"
                )
            ),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )

        result1.importedCount shouldBe 1
        repository.folderExists("Explicit XML Folder") shouldBe false
        repository.getPuzzlesForFolder(existingFolder.id) shouldHaveSize 1

        // 2. Mixed batch: puzzle without folderName uses targetFolderName fallback instead of "Imported"
        val result2 = repository.batchInsertPuzzles(
            targetFolderId = 0L,
            targetFolderName = "Target Fallback Folder",
            puzzles = listOf(
                ParsedPuzzle(
                    originalValues = puzzleStr2,
                    folderName = null
                )
            ),
            importStrategy = ImportStrategy.NO_DUPLICATES
        )

        result2.importedCount shouldBe 1
        repository.folderExists("Target Fallback Folder") shouldBe true
        repository.folderExists("Imported") shouldBe false
        val fallbackFolder = repository.getFolderInfoByName("Target Fallback Folder")
        fallbackFolder.shouldNotBeNull()
        val fallbackPuzzles = repository.getPuzzlesForFolder(fallbackFolder.id)
        fallbackPuzzles shouldHaveSize 1
    }

    @Test
    fun testPuzzleSolverUsedPersistence() {
        val folder = repository.insertFolder("Solver Test", 100L)
        val puzzleStr = "456789123789123456123456789567891234891234567234567891678912345912345678345678912"
        val (board, _) = SudokuBoard.deserialize(puzzleStr, false)
        val game = SudokuGame(board).apply {
            folderId = folder.id
            isSolverUsed = true
        }
        val insertedId = repository.insertPuzzle(game)

        val fetched = repository.getPuzzle(insertedId)
        fetched.shouldNotBeNull()
        fetched.isSolverUsed shouldBe true
        fetched.usedSolver() shouldBe true

        // Update with solver flag false
        fetched.isSolverUsed = false
        repository.updatePuzzle(fetched)
        val updated = repository.getPuzzle(insertedId)
        updated.shouldNotBeNull()
        updated.isSolverUsed shouldBe false
    }

    @Test
    fun testPaginationForLargeFolders() {
        val folder = repository.insertFolder("Large Folder Test", 2000L)
        val basePuzzle = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        val (board, _) = SudokuBoard.deserialize(basePuzzle, false)

        for (i in 1..25) {
            repository.insertPuzzle(SudokuGame(board).apply {
                folderId = folder.id
                created = 2000L + i
            })
        }

        val totalCount = repository.countPuzzlesForFolder(folder.id)
        totalCount shouldBe 25L

        val page1 = repository.getPuzzlesForFolder(folder.id, limit = 10, offset = 0)
        page1.size shouldBe 10

        val page2 = repository.getPuzzlesForFolder(folder.id, limit = 10, offset = 10)
        page2.size shouldBe 10

        val page3 = repository.getPuzzlesForFolder(folder.id, limit = 10, offset = 20)
        page3.size shouldBe 5

        val ids = (page1 + page2 + page3).map { it.id }
        ids.distinct() shouldHaveSize 25

        val randomId = repository.getRandomPuzzleId(folderId = folder.id)
        randomId.shouldNotBeNull()
        (randomId in ids) shouldBe true
    }

    @Test
    fun importKeepsCreationDateAndSortsNewestFirst() {
        val older = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        val newer = "000200000007000309100308204040000038000905000750000060401709003509000700000004000"
        val xml = """
            <opensudoku version="2">
                <folder name="Dated" created="1000">
                    <game created="1700000002000" state="0" data="$newer" />
                    <game created="1700000001000" state="0" data="$older" />
                </folder>
            </opensudoku>
        """.trimIndent()
        val source = ListPuzzleImportSource(
            SudokuImportExport.parse(xml)
        )
        repository.importPuzzles(source = source, importStrategy = ImportStrategy.NO_DUPLICATES)

        val folder = repository.getFolderInfoByName("Dated").shouldNotBeNull()
        val newestFirst = repository.getPuzzlesForFolder(folder.id, sortOption = io.github.opensudokuce.gui.settings.PuzzleSortOption.CREATED_DESC)
        newestFirst.map { it.created } shouldBe listOf(1700000002000L, 1700000001000L)
    }

    @Test
    fun `a new folder gets its creation date from the file`() {
        val first = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        val second = "000200000007000309100308204040000038000905000750000060401709003509000700000004000"
        val third = "000000010400000000020000000000050407008000300001090000300400200050100000000806000"
        fun import(content: String, strategy: ImportStrategy = ImportStrategy.NO_DUPLICATES) = repository.importPuzzles(
            source = ListPuzzleImportSource(SudokuImportExport.parse("<opensudoku>$content</opensudoku>")),
            importStrategy = strategy
        )
        fun created(folder: String) = repository.getFolderInfoByName(folder)?.created
        repository.insertFolder("Existing", 5_000_000_000_000L)
        val importTime = currentTimeMillis()

        import(
            """<folder name="New" created="1250000000000"><game created="1700000000000" data="$first" /></folder>""" +
                """<folder name="Existing" created="1250000000000"><game created="1700000000000" data="$second" /></folder>""" +
                """<folder name="Only copies" created="1250000000000"><game created="1700000000000" data="$first" /></folder>""" +
                """<folder name="Without date"><game created="1700000000000" data="$third" /></folder>"""
        ).importedCount shouldBe 3
        created("New") shouldBe 1250000000000L
        created("Existing") shouldBe 5_000_000_000_000L
        created("Only copies") shouldBe null
        (created("Without date")!! >= importTime) shouldBe true

        // A later import does not change the date of the folder.
        import("""<folder name="New" created="1000000000000"><game data="$third" /></folder>""", ImportStrategy.SYNCHRONIZE).importedCount shouldBe 1
        created("New") shouldBe 1250000000000L

        import("""<name>Old</name><created>2009-05-15</created><game data="$first" />""", ImportStrategy.CLEAN).importedCount shouldBe 1
        created("Old") shouldBe startOfLocalDay(1242345600000L)
    }

    @Test
    fun `a folder chosen for the import takes the puzzles of all folders in the file`() {
        val first = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        val second = "000200000007000309100308204040000038000905000750000060401709003509000700000004000"
        val xml = """<opensudoku><folder name="Alpha" created="1250000000000"><game created="1700000000000" data="$first" /></folder>""" +
            """<folder name="Beta" created="1300000000000"><game created="1700000000000" data="$second" /></folder></opensudoku>"""
        fun import(strategy: ImportStrategy, folderId: Long = 0L, folderName: String? = null) =
            repository.importPuzzles(ListPuzzleImportSource(SudokuImportExport.parse(xml)), folderId, folderName, strategy)
        fun folders() = repository.getFolderList().map { it.name }.toSet()
        fun count(folderId: Long) = repository.getPuzzlesForFolder(folderId).size
        val chosen = repository.insertFolder("Chosen", 5_000_000_000_000L)
        val before = folders()

        import(ImportStrategy.NO_DUPLICATES, folderId = chosen.id).affectedFolderIds shouldBe setOf(chosen.id)
        folders() shouldBe before
        count(chosen.id) shouldBe 2
        repository.getFolderInfo(chosen.id)?.created shouldBe 5_000_000_000_000L

        // Only copies: the chosen new folder is not created, nor are those of the file.
        import(ImportStrategy.NO_DUPLICATES, folderName = "Alpha").duplicatesCount shouldBe 2
        folders() shouldBe before

        // A folder made by the choice gets the time of the import, even if the file has one with the same name.
        val importTime = currentTimeMillis()
        import(ImportStrategy.SYNCHRONIZE, folderName = "Alpha").importedCount shouldBe 2
        folders() shouldBe before + "Alpha"
        val alpha = repository.getFolderInfoByName("Alpha").shouldNotBeNull()
        (alpha.created >= importTime) shouldBe true
        count(alpha.id) shouldBe 2

        // Copies are looked for in the chosen folder, not in the one named in the file.
        val other = repository.insertFolder("Other", 1L)
        for (strategy in listOf(ImportStrategy.SYNCHRONIZE, ImportStrategy.CLEAN)) {
            repository.getPuzzlesForFolder(other.id).forEach { repository.deletePuzzle(it.id) }
            // create
            import(strategy, folderId = other.id).importedCount shouldBe 2
            // update
            if (strategy == ImportStrategy.SYNCHRONIZE)
                import(strategy, folderId = other.id).updatedCount shouldBe 0 // lastPlayed are equal
            else
                import(strategy, folderId = other.id).updatedCount shouldBe 2
            count(other.id) shouldBe 2
            count(alpha.id) shouldBe 2
        }

        // Without a choice the folders of the file are used.
        import(ImportStrategy.SYNCHRONIZE).importedCount shouldBe 1
        folders() shouldBe before + setOf("Alpha", "Other", "Beta")
        repository.getFolderInfoByName("Beta")?.created shouldBe 1300000000000L
    }

    @Test
    fun newestFirstListsSameDatePuzzlesByAscendingNumber() {
        val folder = repository.insertFolder("Batch", 1700000000000L)
        val puzzles = listOf(
            "530070000600195000098000060800060003400803001700020006060000280000419005000080079",
            "000200000007000309100308204040000038000905000750000060401709003509000700000004000",
            "100000000000000000000000000000000000000000000000000000000000000000000000000000000"
        )
        repository.importPuzzles(
            source = ListPuzzleImportSource(
                puzzles.map { ParsedPuzzle(folderName = "Batch", originalValues = it, created = 1700000005000L) }
            ),
            targetFolderId = folder.id
        )

        val ids = repository.getPuzzlesForFolder(folder.id, sortOption = io.github.opensudokuce.gui.settings.PuzzleSortOption.CREATED_DESC).map { it.id }
        ids shouldHaveSize 3
        ids shouldBe ids.sorted()
    }

    @Test
    fun unsolvedFirstListsStartedPuzzlesOnTopByLastPlayed() {
        val folder = repository.insertFolder("Unsolved", 1700000000000L)
        fun insert(state: Int, lastPlayed: Long): Long {
            val game = SudokuGame(SudokuBoard.fromString("530070000600195000098000060800060003400803001700020006060000280000419005000080079", false))
            game.folderId = folder.id
            game.state = state
            game.lastPlayed = lastPlayed
            return repository.insertPuzzle(game)
        }
        val notStarted = insert(SudokuGame.GAME_STATE_NOT_STARTED, 0L)
        val solved = insert(SudokuGame.GAME_STATE_COMPLETED, 9000L)
        val startedEarlier = insert(SudokuGame.GAME_STATE_PLAYING, 1000L)
        val startedLater = insert(SudokuGame.GAME_STATE_PLAYING, 2000L)

        val ids = repository.getPuzzlesForFolder(
            folder.id,
            sortOption = io.github.opensudokuce.gui.settings.PuzzleSortOption.STATUS_UNSOLVED_FIRST
        ).map { it.id }

        ids shouldBe listOf(startedLater, startedEarlier, notStarted, solved)
    }

    @Test
    fun puzzleListRowsAreLoadedWithoutUndoHistory() {
        val folder = repository.insertFolder("List", 1700000000000L)
        val board = SudokuBoard.fromString("530070000600195000098000060800060003400803001700020006060000280000419005000080079", false)
        val game = SudokuGame(board)
        game.folderId = folder.id
        game.state = SudokuGame.GAME_STATE_PLAYING
        game.setCellValue(board.getCell(0, 2), 4, false)
        game.playingDuration = 42_000L
        val id = repository.insertPuzzle(game)
        val savedBoard = board.serialize()

        val listed = repository.getPuzzlesForFolder(folder.id).single()

        listed.isHistoryOmitted shouldBe true
        listed.board.serialize() shouldBe savedBoard
        listed.state shouldBe SudokuGame.GAME_STATE_PLAYING
        listed.playingDuration shouldBe 42_000L
        shouldThrow<IllegalStateException> { repository.updatePuzzle(listed) }
        shouldThrow<IllegalStateException> { repository.insertPuzzle(listed) }

        val opened = repository.getPuzzle(id).shouldNotBeNull()
        opened.hasSomethingToUndo() shouldBe true
        opened.undo()
        opened.board.getCell(0, 2).value shouldBe 0
    }

    @Test
    fun everySortOrderAndPageMatchesTheFolderContent() {
        val folder = repository.insertFolder("Orders", 1700000000000L)
        val clues = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        repeat(60) { i ->
            val game = SudokuGame(SudokuBoard.fromString(clues, false))
            game.folderId = folder.id
            game.state = i % 3
            game.created = 1000L + i / 7
            game.playingDuration = (i * 7 % 11).toLong()
            game.lastPlayed = (i * 5 % 13).toLong()
            game.ratingLevel = i % 4
            game.ratingValue = i * 3 % 5
            game.mistakeCounter = i % 2
            repository.insertPuzzle(game)
        }
        val all = repository.getPuzzlesForFolder(folder.id)
        all shouldHaveSize 60
        fun key(field: PuzzleSortField): List<(SudokuGame) -> Long> = when (field) {
            PuzzleSortField.CREATED -> listOf { it.created }
            PuzzleSortField.NUMBER -> listOf { it.id }
            PuzzleSortField.PLAY_TIME -> listOf { it.playingDuration }
            PuzzleSortField.LAST_PLAYED -> listOf { it.lastPlayed }
            PuzzleSortField.DIFFICULTY -> listOf({ it.ratingLevel.toLong() }, { it.ratingValue.toLong() })
            PuzzleSortField.STATUS -> listOf { it.state.toLong() }
        }
        for (option in PuzzleSortOption.entries) {
            val sign = if (option.isAscending) 1 else -1
            var keys = key(option.field).map { k -> { game: SudokuGame -> sign * k(game) } }
            if (option == PuzzleSortOption.STATUS_UNSOLVED_FIRST) keys = keys + { game: SudokuGame -> -game.lastPlayed }
            val order = Comparator<SudokuGame> { a, b ->
                keys.map { it(a).compareTo(it(b)) }.firstOrNull { it != 0 } ?: a.id.compareTo(b.id)
            }
            val paged = (0 until 60 step 25).flatMap { repository.getPuzzlesForFolder(folder.id, sortOption = option, limit = 25, offset = it) }
            paged.map { it.id } shouldBe all.sortedWith(order).map { it.id }

            val filtered = repository.getPuzzlesForFolder(
                folder.id, statusFilter = PuzzleStatusFilter.SOLVED, withMistakes = true, sortOption = option
            )
            filtered.map { it.id } shouldBe all.filter { it.state == 2 && it.mistakeCounter == 1 }.sortedWith(order).map { it.id }
        }
    }

    @Test
    fun findsTheFolderOfAnotherPuzzleWithTheSameClues() {
        val clues = "530070000600195000098000060800060003400803001700020006060000280000419005000080079"
        repository.findFolderNameOfPuzzle(clues).shouldBeNull()

        val easy = repository.insertFolder("Easy", 1L)
        val id = repository.insertPuzzle(SudokuGame(SudokuBoard.fromString(clues, false)).apply { folderId = easy.id })
        repository.findFolderNameOfPuzzle(clues) shouldBe "Easy"
        repository.findFolderNameOfPuzzle(clues, exceptPuzzleId = id).shouldBeNull()

        repository.insertPuzzle(SudokuGame(SudokuBoard.fromString(clues, false)).apply { folderId = easy.id })
        repository.findFolderNameOfPuzzle(clues, exceptPuzzleId = id) shouldBe "Easy"
    }

    @Test
    fun sharedVariantsAreStoredButNeverOfferedForPlaying() {
        val json = """{"format":"opensudoku-puzzle","version":1,"title":"Small","size":[4,4],"givens":["1...","..2.",".3..","...4"],"antiking":true}"""
        val variant = SudokuImportExport.parse(json).single()
        val folder = repository.insertFolder("Variants", 1L)
        repository.findFolderNameOfPuzzle(variant).shouldBeNull()
        repository.batchInsertPuzzles(targetFolderId = folder.id, puzzles = listOf(variant), importStrategy = ImportStrategy.NO_DUPLICATES)
        repository.findFolderNameOfPuzzle(variant) shouldBe "Variants"

        repository.insertCopies(folder.id, listOf(variant))
        val stored = repository.getPuzzlesForFolder(folder.id)
        stored shouldHaveSize 2
        for (game in stored) {
            game.isPlayable shouldBe false
            game.title shouldBe "Small"
            val shared = SudokuImportExport.parse(PuzzleSharing.toJson(game)).single()
            shared.definitionHash shouldBe variant.definitionHash
        }
        repository.getRandomPuzzleId(folderId = folder.id, unsolved = false, withMistakes = false, withHints = false).shouldBeNull()
    }

    @Test
    fun theDecemberChallengeIsAddedOnce() {
        val id = repository.findOrAddDecemberChallenge("Challenge", "Xmas")
        repository.findOrAddDecemberChallenge("Wyzwanie", "Xmas") shouldBe id

        repository.getFolderList().map { it.name } shouldBe listOf("Challenge")
        val puzzle = repository.getPuzzle(id).shouldNotBeNull()
        puzzle.userNote shouldBe "Xmas"
        puzzle.state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        puzzle.board.solutionCount shouldBe 1
    }

    @Test
    fun theDecemberChallengeIsSolvedWhenAnyCopyIsSolved() {
        repository.isDecemberChallengeSolved() shouldBe false
        val id = repository.findOrAddDecemberChallenge("Challenge", "Xmas")
        repository.isDecemberChallengeSolved() shouldBe false

        val copy = repository.getPuzzle(id).shouldNotBeNull().apply { state = SudokuGame.GAME_STATE_COMPLETED }
        val copyId = repository.insertPuzzle(copy)
        (copyId != id) shouldBe true
        repository.isDecemberChallengeSolved() shouldBe true
    }

    private val favoriteClues = "052006000160900004049803620400000800083201590001000002097305240200009056000100970"

    private fun addPuzzle(folderId: Long, isFavorite: Boolean = false, setUp: SudokuGame.() -> Unit = {}): Long =
        repository.insertPuzzle(SudokuGame(SudokuBoard.fromString(favoriteClues, false)).apply {
            this.folderId = folderId
            this.isFavorite = isFavorite
            created = 1L
            setUp()
        })

    @Test
    fun `the favorites list collects marked puzzles of all folders`() {
        val favorites = VirtualFolder.FAVORITES.id
        val first = repository.insertFolder("Favorites", 1L).id
        val second = repository.insertFolder("Second", 2L).id
        val a = addPuzzle(first)
        val b = addPuzzle(second) { state = SudokuGame.GAME_STATE_PLAYING; mistakeCounter = 1 }
        addPuzzle(first)
        repository.getVirtualFolders() shouldHaveSize 0

        repository.updateFavorite(a, true)
        repository.updateFavorite(b, true)
        repository.getPuzzlesForFolder(favorites, sortOption = PuzzleSortOption.NUMBER_ASC).map { it.id to it.folderId } shouldBe listOf(a to first, b to second)
        repository.getPuzzlesForFolder(favorites, sortOption = PuzzleSortOption.NUMBER_DESC, limit = 1, offset = 1).map { it.id } shouldBe listOf(a)
        repository.getPuzzlesForFolder(favorites, statusFilter = PuzzleStatusFilter.PLAYING).map { it.id } shouldBe listOf(b)
        repository.getPuzzlesForFolder(favorites, withMistakes = true).map { it.id } shouldBe listOf(b)
        repository.countPuzzlesForFolder(favorites) shouldBe 2L
        repository.countPuzzlesForFolder(favorites, PuzzleStatusFilter.PLAYING) shouldBe 1L
        with(repository.getVirtualFolders().single()) {
            virtualFolder shouldBe VirtualFolder.FAVORITES
            puzzleCount shouldBe 2
            playingCount shouldBe 1
        }
        repository.getPuzzlesForFolder(first).associate { it.id to it.isFavorite }[a] shouldBe true

        repository.deletePuzzle(a)
        repository.updateFavorite(b, false)
        repository.getVirtualFolders() shouldHaveSize 0
    }

    @Test
    fun `saving and restarting a puzzle leaves its favorite mark alone`() {
        val folderId = repository.insertFolder("F", 1L).id
        val id = addPuzzle(folderId)
        val openGame = repository.getPuzzle(id)!!
        repository.updateFavorite(id, true)
        repository.updatePuzzle(openGame)
        repository.resetPuzzle(id)
        repository.resetAllPuzzles(folderId)
        repository.getPuzzle(id)!!.isFavorite shouldBe true
    }

    @Test
    fun `an import adds the favorite mark to new and updated puzzles only`() {
        fun importInto(existing: Boolean?, strategy: ImportStrategy, isPlayed: Boolean, isMarked: Boolean = true): Boolean {
            val folderId = repository.insertFolder("F${repository.getFolderList().size}", 1L).id
            repository.getPuzzlesForFolder(folderId - 1).forEach { repository.deletePuzzle(it.id) }
            if (existing != null) addPuzzle(folderId, isFavorite = existing)
            val puzzle = ParsedPuzzle(
                originalValues = favoriteClues, created = 1L, isFavorite = isMarked,
                state = if (isPlayed) SudokuGame.GAME_STATE_PLAYING else SudokuGame.GAME_STATE_NOT_STARTED, lastPlayed = if (isPlayed) 5L else 0L
            )
            repository.importPuzzles(ListPuzzleImportSource(listOf(puzzle)), targetFolderId = folderId, importStrategy = strategy)
            return repository.getPuzzlesForFolder(folderId).single().isFavorite
        }
        for (strategy in ImportStrategy.entries) {
            importInto(existing = null, strategy, isPlayed = false) shouldBe true
            importInto(existing = true, strategy, isPlayed = true, isMarked = false) shouldBe true
        }
        importInto(existing = false, ImportStrategy.SYNCHRONIZE, isPlayed = true) shouldBe true
        importInto(existing = false, ImportStrategy.SYNCHRONIZE, isPlayed = false) shouldBe false
        importInto(existing = false, ImportStrategy.NO_DUPLICATES, isPlayed = true) shouldBe true
        importInto(existing = false, ImportStrategy.NO_DUPLICATES, isPlayed = false) shouldBe false
    }

    @Test
    fun `the favorites are found with their own index`() {
        for (query in listOf(
            "SELECT _id FROM puzzles WHERE is_favorite = 1 AND ? = -101",
            "SELECT state, COUNT(*) FROM puzzles WHERE _id IN (SELECT _id FROM puzzles WHERE is_favorite = 1 AND ? = -101) GROUP BY state"
        )) {
            val plan = driver.executeQuery(null, "EXPLAIN QUERY PLAN $query", { cursor ->
                val lines = mutableListOf<String>()
                while (cursor.next().value) lines += cursor.getString(3).orEmpty()
                QueryResult.Value(lines)
            }, 1) { bindLong(0, VirtualFolder.FAVORITES.id) }.value
            plan.any { "puzzles_favorite_idx" in it } shouldBe true
        }
    }

    @Test
    fun `file of the original Open Sudoku 5_1_3 is imported`() {
        // The history ends with moves to redo, which are left out; the marks of the cell with a 6 stay under it.
        val played = SudokuBoard.fromString("530070000600195000098000060800060003400803001700020006060000280000419005000080079", false).apply {
            getCell(0, 3).value = 6
            getCell(0, 3).primaryMarks = CellMarks(34)
            getCell(0, 5).color = 3
        }.serialize().replace("\n", "&#10;")
        val untouched = "000000010400000000020000000000050407008000300001090000300400200050100000000806000"
        val xml = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><opensudoku version="3">""" +
            """<folder name='A &amp; "B"' created="1765000000000" icon="local_fire_department" tone="violet">""" +
            """<game created="1766000000001" state="0" mistake_counter="2" hint_usage="9" time="61234" last_played="1766500000123" """ +
            """cells_data="$played" user_note="" command_stack="6|c0|c2|0|3|34|0|c0|c9|0|5|3|c0|c4|0|3|6|0|0|1|2|c0|c4|0|5|8|0|" """ +
            """rating_version="0" rating_level="0" rating_value="0" rating_strategies="" />""" +
            """<game created="1766000000002" state="1" mistake_counter="0" hint_usage="0" time="0" last_played="0" """ +
            """cells_data="$untouched" user_note='"x" &lt;b&gt;&#10;Å¼' command_stack="" """ +
            """rating_version="1" rating_level="4" rating_value="71" rating_strategies="S5*3S64*1" /></folder></opensudoku>"""
        repository.importPuzzles(ListPuzzleImportSource(SudokuImportExport.parse(xml))).totalProcessed shouldBe 2

        repository.getFolderList().single().let { it.name to it.created } shouldBe ("A & \"B\"" to 1765000000000L)
        val game = repository.getPuzzle(1L).shouldNotBeNull()
        game.board.serialize().replace("\n", "&#10;") shouldBe played
        listOf(game.created, game.playingDuration, game.lastPlayed) shouldBe listOf(1766000000001L, 61234L, 1766500000123L)
        listOf(game.state, game.mistakeCounter, game.hintUsage) shouldBe listOf(SudokuGame.GAME_STATE_PLAYING, 2, 9)
        game.hasSomethingToRedo() shouldBe false
        val cell = game.board.getCell(0, 3)
        game.undo()
        listOf(cell.value, cell.primaryMarks, cell.secondaryMarks) shouldBe listOf(0, CellMarks(34), CellMarks.EMPTY)
        game.undo()
        game.board.getCell(0, 5).color shouldBe 0
        game.undo()
        game.hasSomethingToUndo() shouldBe false
        game.board.serialize() shouldBe SudokuBoard.fromString(game.originalValues, false).serialize()

        val notStarted = repository.getPuzzle(2L).shouldNotBeNull()
        notStarted.originalValues shouldBe untouched
        notStarted.state shouldBe SudokuGame.GAME_STATE_NOT_STARTED
        notStarted.userNote shouldBe "\"x\" <b>\nÅ¼"
        listOf(notStarted.ratingVersion, notStarted.ratingLevel, notStarted.ratingValue) shouldBe listOf(1, 4, 71)
        notStarted.ratingStrategies shouldBe mapOf(StrategyIds.NAKED_SINGLE to 3, StrategyIds.DYNAMIC_FORCING_CHAIN to 1)
        notStarted.hasSomethingToUndo() shouldBe false
    }
}
