package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.BibleBook
import com.example.data.BibleData
import com.example.data.BibleRepository
import com.example.data.VoiceNote
import com.example.ui.BibleViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesViewModelTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var repository: BibleRepository
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        repository = BibleRepository(db.bibleDao())
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        clock: () -> Long = { System.currentTimeMillis() },
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        bookJsonLoader: suspend (BibleBook) -> String = { book ->
            app.assets.open("biblia/${book.fileName}").bufferedReader().use { it.readText() }
        },
        fileExistsChecker: (File) -> Boolean = { it.exists() },
        fileDeleter: (File) -> Boolean = { it.delete() }
    ): BibleViewModel {
        return BibleViewModel(
            application = app,
            clock = clock,
            ioDispatcher = ioDispatcher,
            bookJsonLoader = bookJsonLoader,
            fileExistsChecker = fileExistsChecker,
            fileDeleter = fileDeleter,
            repositoryOverride = repository
        )
    }

    @Test
    fun `audit 01 - query graciaxyz returns zero matches`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.selectedSearchScope = "Toda la Biblia"
        vm.searchQuery = "graciaxyz"

        vm.performSearch()
        advanceUntilIdle()

        assertFalse(vm.isSearching)
        assertTrue(vm.searchMatches.isEmpty())
    }

    @Test
    fun `audit 01 - every search result matches exact json reference and literal text`() = runTest(testDispatcher) {
        val vm = createViewModel()
        val queries = listOf("gracia", "amor", "fe", "paz", "pastor", "fortaleza", "camino")
        val scopes = listOf("Toda la Biblia", "Antiguo Testamento", "Nuevo Testamento", "Libro Actual")

        for (scope in scopes) {
            vm.selectedSearchScope = scope
            for (query in queries) {
                vm.searchQuery = query
                vm.performSearch()
                advanceUntilIdle()

                for (match in vm.searchMatches) {
                    val book = BibleData.books.firstOrNull { it.name == match.bookName }
                    assertNotNull("Book not found for ${match.bookName}", book)
                    val jsonString = app.assets.open("biblia/${book!!.fileName}").bufferedReader().use { it.readText() }
                    val chaptersArray = JSONArray(jsonString)
                    assertTrue(
                        "Chapter ${match.chapter} out of bounds for ${match.bookName}",
                        match.chapter in 1..chaptersArray.length()
                    )
                    val versesArray = chaptersArray.getJSONArray(match.chapter - 1)
                    assertTrue(
                        "Verse ${match.verseNumber} out of bounds for ${match.bookName} ${match.chapter}",
                        match.verseNumber in 1..versesArray.length()
                    )
                    val expectedText = versesArray.getString(match.verseNumber - 1).replace("/n", "\n")
                    assertEquals(
                        "Text mismatch for ${match.bookName} ${match.chapter}:${match.verseNumber}",
                        expectedText,
                        match.text
                    )
                    assertTrue(
                        "Result does not contain query '$query'",
                        match.text.lowercase().contains(query.lowercase())
                    )
                }
            }
        }
    }

    @Test
    fun `audit 01 - inspirationalVerses and readingPlanPaz match valid json references`() {
        val vm = createViewModel()
        for ((bookName, chapter, _) in vm.readingPlanPaz) {
            val book = BibleData.books.firstOrNull { it.name == bookName }
            assertNotNull("Plan book missing: $bookName", book)
            val verses = BibleData.getVerses(app, bookName, chapter)
            assertTrue("Plan chapter empty: $bookName $chapter", verses.isNotEmpty())
        }

        for ((bookName, ref, _) in BibleData.inspirationalVerses) {
            val chapter = ref.split(':')[0].toInt()
            val versePart = ref.split(':')[1]
            val startVerse = versePart.substringBefore('-').toInt()
            val verses = BibleData.getVerses(app, bookName, chapter)
            assertTrue("Verse missing: $bookName $ref", verses.any { it.first == startVerse })
        }
    }

    @Test
    fun `audit 02 - completing last day persists completion and supports explicit reset`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.signInWithGoogleEmail("plan@test.com")
        advanceUntilIdle()

        repeat(vm.readingPlanPaz.size - 1) {
            assertTrue(vm.advancePlan())
        }

        assertEquals(vm.readingPlanPaz.lastIndex, vm.currentPlanDay)
        assertFalse(vm.isPlanCompleted)
        assertNotNull(vm.currentPlanEntry)

        // Complete the final day (day 30)
        assertTrue(vm.advancePlan())
        assertTrue(vm.isPlanCompleted)
        assertEquals(vm.readingPlanPaz.lastIndex, vm.currentPlanDay)
        assertNull(vm.currentPlanEntry)

        // Cannot advance again while completed
        assertFalse(vm.advancePlan())

        // Survives app restart (new ViewModel instance)
        val restartedVm = createViewModel()
        advanceUntilIdle()
        assertTrue(restartedVm.isPlanCompleted)
        assertEquals(restartedVm.readingPlanPaz.lastIndex, restartedVm.currentPlanDay)
        assertNull(restartedVm.currentPlanEntry)

        // Explicit reset
        restartedVm.resetPlan()
        assertFalse(restartedVm.isPlanCompleted)
        assertEquals(0, restartedVm.currentPlanDay)
        assertEquals(restartedVm.readingPlanPaz[0], restartedVm.currentPlanEntry)

        val afterResetVm = createViewModel()
        advanceUntilIdle()
        assertFalse(afterResetVm.isPlanCompleted)
        assertEquals(0, afterResetVm.currentPlanDay)
    }

    @Test
    fun `audit 03 - delayed previous search cannot overwrite cleared query or newer scope`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        var booksLoaded = 0

        val vm = createViewModel(
            bookJsonLoader = { book ->
                booksLoaded++
                if (booksLoaded == 2) {
                    gate.await()
                }
                app.assets.open("biblia/${book.fileName}").bufferedReader().use { it.readText() }
            }
        )

        vm.selectedSearchScope = "Toda la Biblia"
        vm.searchQuery = "amor"
        vm.performSearch()
        testDispatcher.scheduler.runCurrent()

        assertTrue(vm.isSearching)
        assertEquals(2, booksLoaded)

        // Change scope and clear query while first search is suspended
        vm.selectedSearchScope = "Nuevo Testamento"
        vm.searchQuery = ""
        vm.performSearch()
        testDispatcher.scheduler.runCurrent()

        assertFalse(vm.isSearching)
        assertTrue(vm.searchMatches.isEmpty())

        // Let the first task resume and settle
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.isSearching)
        assertTrue(vm.searchMatches.isEmpty())
        // Cooperative cancellation should prevent reading all 66 books
        assertTrue("Expected early cancellation, loaded $booksLoaded books", booksLoaded < BibleData.books.size)
    }

    @Test
    fun `audit 03 - isSearching stays true until latest overlapping search finishes`() = runTest(testDispatcher) {
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        var loadCount = 0

        val vm = createViewModel(
            bookJsonLoader = { book ->
                if (book.name == "Génesis") {
                    loadCount++
                    if (loadCount == 1) {
                        firstGate.await()
                    } else if (loadCount == 2) {
                        secondGate.await()
                    }
                }
                """[["Versículo de prueba con amor y fe"]]"""
            }
        )

        vm.selectedSearchScope = "Libro Actual"
        vm.searchQuery = "amor"
        vm.performSearch()
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.isSearching)

        // Start a second search before the first finishes
        vm.searchQuery = "fe"
        vm.performSearch()
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.isSearching)

        // Even if first gate completes, second search is still active
        firstGate.complete(Unit)
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.isSearching)

        // Now second gate completes
        secondGate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.isSearching)
        assertEquals(1, vm.searchMatches.size)
    }

    @Test
    fun `audit 05 - failed file delete keeps voice note and offers retry`() = runTest(testDispatcher) {
        var shouldDelete = false
        val vm = createViewModel(
            fileExistsChecker = { true },
            fileDeleter = { shouldDelete }
        )

        val note = VoiceNote(id = 10, title = "Reflexión", filePath = "/fake/audio.m4a", durationSecs = 15)
        repository.insertVoiceNote(note)
        assertEquals(1, repository.allVoiceNotes.first().size)

        vm.deleteVoiceNote(note)
        advanceUntilIdle()

        assertEquals(1, repository.allVoiceNotes.first().size)
        assertNotNull(vm.voiceNoteDeleteError)
        assertEquals(note.id, vm.voiceNoteDeleteError?.voiceNote?.id)

        // Retry with delete returning true
        shouldDelete = true
        vm.deleteVoiceNote(note)
        advanceUntilIdle()

        assertTrue(repository.allVoiceNotes.first().isEmpty())
        assertNull(vm.voiceNoteDeleteError)
    }

    @Test
    fun `audit 05 - exception during file delete keeps voice note and sets error`() = runTest(testDispatcher) {
        val vm = createViewModel(
            fileExistsChecker = { true },
            fileDeleter = { throw SecurityException("Denied") }
        )

        val note = VoiceNote(id = 11, title = "Audio protegido", filePath = "/fake/protected.m4a", durationSecs = 20)
        repository.insertVoiceNote(note)

        vm.deleteVoiceNote(note)
        advanceUntilIdle()

        assertEquals(1, repository.allVoiceNotes.first().size)
        assertNotNull(vm.voiceNoteDeleteError)
    }

    @Test
    fun `audit 05 - missing file allows cleaning database record and real file delete works`() = runTest(testDispatcher) {
        val vmMissing = createViewModel(
            fileExistsChecker = { false },
            fileDeleter = { false }
        )

        val missingNote = VoiceNote(id = 12, title = "Huérfana", filePath = "/fake/missing.m4a", durationSecs = 5)
        repository.insertVoiceNote(missingNote)

        vmMissing.deleteVoiceNote(missingNote)
        advanceUntilIdle()
        assertTrue(repository.allVoiceNotes.first().isEmpty())
        assertNull(vmMissing.voiceNoteDeleteError)

        // Real file on disk + Room
        val tempFile = File.createTempFile("voice_test_", ".m4a", app.cacheDir)
        assertTrue(tempFile.exists())
        val realNote = VoiceNote(id = 13, title = "Real", filePath = tempFile.absolutePath, durationSecs = 12)
        repository.insertVoiceNote(realNote)

        val vmReal = createViewModel()
        vmReal.deleteVoiceNote(realNote)
        advanceUntilIdle()

        assertFalse(tempFile.exists())
        assertTrue(repository.allVoiceNotes.first().isEmpty())
        assertNull(vmReal.voiceNoteDeleteError)
    }

    @Test
    fun `audit 06 - verse of the day updates when clock crosses rollover after midnight`() {
        val colombiaZone = TimeZone.getTimeZone("America/Bogota")
        fun cotMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
            return Calendar.getInstance(colombiaZone).apply {
                set(year, month - 1, day, hour, minute, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        var fakeNow = cotMillis(2026, 12, 21, 23, 55)
        val vm = createViewModel(clock = { fakeNow })

        val seedBeforeMidnight = vm.currentVerseDaySeed
        assertEquals(2026 * 1000 + 355, seedBeforeMidnight)

        // Cross midnight to 00:05 COT (still before 07:00 AM rollover)
        fakeNow = cotMillis(2026, 12, 22, 0, 5)
        vm.refreshVerseOfTheDay()
        assertEquals(seedBeforeMidnight, vm.currentVerseDaySeed)

        // Time until rollover should be ~6h 55m (+500ms buffer)
        val millisToRollover = vm.millisUntilNextVerseRollover()
        assertTrue(millisToRollover in (6 * 3600_000L)..(7 * 3600_000L))

        // Reach 07:00 AM COT on Dec 22
        fakeNow = cotMillis(2026, 12, 22, 7, 0)
        vm.refreshVerseOfTheDay()
        val seedAfterRollover = vm.currentVerseDaySeed
        assertEquals(2026 * 1000 + 356, seedAfterRollover)

        val expectedIndex = java.util.Random(seedAfterRollover.toLong()).nextInt(BibleData.inspirationalVerses.size)
        assertEquals(BibleData.inspirationalVerses[expectedIndex], vm.verseOfTheDay)
    }
}
