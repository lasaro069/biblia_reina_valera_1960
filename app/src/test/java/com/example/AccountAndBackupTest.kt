package com.example

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.AccountBackupManager
import com.example.data.AppDatabase
import com.example.data.BibleBook
import com.example.data.BibleData
import com.example.data.BibleRepository
import com.example.data.PasswordHasher
import com.example.data.SavedQuote
import com.example.data.UserNote
import com.example.data.VoiceNote
import com.example.ui.BibleViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AccountAndBackupTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var repository: BibleRepository
    private lateinit var testFilesDir: File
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
        testFilesDir = File(app.cacheDir, "acct_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        testFilesDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        repo: BibleRepository = repository,
        filesDir: File = testFilesDir
    ): BibleViewModel {
        return BibleViewModel(
            application = app,
            clock = { System.currentTimeMillis() },
            ioDispatcher = testDispatcher,
            bookJsonLoader = { book: BibleBook ->
                app.assets.open("biblia/${book.fileName}").bufferedReader().use { it.readText() }
            },
            fileExistsChecker = { it.exists() },
            fileDeleter = { it.delete() },
            repositoryOverride = repo,
            filesDirOverride = filesDir
        )
    }

    @Test
    fun `gating - without account reading and search work while saving or customizing prompts login`() = runTest(testDispatcher) {
        val vm = createViewModel()
        assertFalse(vm.isLoggedIn)

        // Reading and search remain free
        vm.selectBookAndChapter(BibleData.books.first { it.name == "Juan" }, 3, 16)
        assertEquals("lectura", vm.activeScreen)
        vm.searchQuery = "gracia"
        vm.performSearch()
        advanceUntilIdle()
        assertTrue(vm.searchMatches.isNotEmpty())
        assertFalse(vm.showAuthDialog)

        // Saving note prompts login and does not insert
        vm.saveUserNote(title = "Sin cuenta", content = "No debe guardarse")
        advanceUntilIdle()
        assertTrue(vm.showAuthDialog)
        assertTrue(repository.allUserNotes.first().isEmpty())
        vm.dismissAuthDialog()

        // Saving quote prompts login and does not insert
        vm.toggleSaveQuote("Juan", 3, "16", "Porque de tal manera...")
        advanceUntilIdle()
        assertTrue(vm.showAuthDialog)
        assertTrue(repository.allSavedQuotes.first().isEmpty())
        vm.dismissAuthDialog()

        // Advancing plan prompts login
        assertFalse(vm.advancePlan())
        assertTrue(vm.showAuthDialog)
        assertEquals(0, vm.currentPlanDay)
        vm.dismissAuthDialog()

        // Customizations prompt login and revert/do not persist
        vm.readerThemeName = "noche"
        assertTrue(vm.showAuthDialog)
        assertEquals("pergamino", vm.readerThemeName)
        vm.dismissAuthDialog()

        vm.readerFontSizeSp = 28f
        assertTrue(vm.showAuthDialog)
        assertEquals(20f, vm.readerFontSizeSp)
    }

    @Test
    fun `email registration and login hashes password with PBKDF2 and validates credentials`() = runTest(testDispatcher) {
        val vm = createViewModel()

        // Invalid email
        vm.registerWithEmail("correo-invalido", "123456", "Luis")
        assertFalse(vm.isLoggedIn)
        assertNotNull(vm.authErrorMessage)

        // Short password
        vm.registerWithEmail("luis@ejemplo.com", "123", "Luis")
        assertFalse(vm.isLoggedIn)
        assertNotNull(vm.authErrorMessage)

        // Valid registration
        vm.registerWithEmail("  Luis@Ejemplo.com ", "secreta123", "Luis Santos")
        advanceUntilIdle()

        assertTrue(vm.isLoggedIn)
        assertEquals("luis@ejemplo.com", vm.currentUserEmail)
        assertFalse(vm.showAuthDialog)

        val storedAccount = repository.getAccountByEmail("luis@ejemplo.com")
        assertNotNull(storedAccount)
        assertNotEquals("secreta123", storedAccount!!.passwordHash)
        assertTrue(storedAccount.passwordHash!!.startsWith("pbkdf2_sha256$"))
        assertTrue(PasswordHasher.verifyPassword("secreta123", storedAccount.passwordHash!!))

        // Duplicate registration rejected
        vm.signOut()
        assertFalse(vm.isLoggedIn)

        vm.registerWithEmail("luis@ejemplo.com", "otra1234", "Otro")
        advanceUntilIdle()
        assertFalse(vm.isLoggedIn)
        assertNotNull(vm.authErrorMessage)

        // Wrong password rejected
        vm.signInWithEmail("luis@ejemplo.com", "incorrecta")
        advanceUntilIdle()
        assertFalse(vm.isLoggedIn)
        assertNotNull(vm.authErrorMessage)

        // Correct password succeeds
        vm.signInWithEmail("luis@ejemplo.com", "secreta123")
        advanceUntilIdle()
        assertTrue(vm.isLoggedIn)
        assertEquals("luis@ejemplo.com", vm.currentUserEmail)
    }

    @Test
    fun `accounts are isolated and persist across ViewModel restarts`() = runTest(testDispatcher) {
        val vm = createViewModel()

        // Account A saves data and customizations
        vm.signInWithGoogleEmail("uno@ejemplo.com", "Usuario Uno")
        advanceUntilIdle()
        vm.readerThemeName = "noche"
        vm.readerFontSizeSp = 26f
        vm.readerFontFamilyName = "Monospace"
        vm.readerIsBold = true
        vm.advancePlan()
        vm.saveUserNote(title = "Nota A", content = "Contenido de A")
        vm.toggleSaveQuote("Salmos", 23, "1", "Jehová es mi pastor")
        advanceUntilIdle()

        assertEquals(1, repository.getUserNotesListForOwner("uno@ejemplo.com").size)
        assertEquals(1, repository.getSavedQuotesListForOwner("uno@ejemplo.com").size)

        // Sign out resets visible state without deleting A's stored data
        vm.signOut()
        assertFalse(vm.isLoggedIn)
        assertEquals("pergamino", vm.readerThemeName)
        assertEquals(20f, vm.readerFontSizeSp)
        assertEquals(0, vm.currentPlanDay)

        // Account B has empty state and default preferences
        vm.signInWithGoogleEmail("dos@ejemplo.com", "Usuario Dos")
        advanceUntilIdle()
        assertEquals("pergamino", vm.readerThemeName)
        assertEquals(0, repository.getUserNotesListForOwner("dos@ejemplo.com").size)

        // Sign back into Account A and recreate ViewModel
        vm.signOut()
        vm.signInWithGoogleEmail("uno@ejemplo.com")
        advanceUntilIdle()

        val restartedVm = createViewModel()
        advanceUntilIdle()
        assertEquals("uno@ejemplo.com", restartedVm.currentUserEmail)
        assertEquals("noche", restartedVm.readerThemeName)
        assertEquals(26f, restartedVm.readerFontSizeSp)
        assertEquals("Monospace", restartedVm.readerFontFamilyName)
        assertTrue(restartedVm.readerIsBold)
        assertEquals(1, restartedVm.currentPlanDay)
        assertEquals(1, repository.getUserNotesListForOwner("uno@ejemplo.com").size)
        assertEquals(1, repository.getSavedQuotesListForOwner("uno@ejemplo.com").size)
    }

    @Test
    fun `Room v1 migration with consent`() = runTest(testDispatcher) {
        // Test Room MIGRATION_1_2 on a real v1 SQLite file
        val dbName = "migration_test_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        try {
            val v1Db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v1Db.execSQL(
                "CREATE TABLE IF NOT EXISTS `user_notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `linkedScripture` TEXT)"
            )
            v1Db.execSQL(
                "CREATE TABLE IF NOT EXISTS `voice_notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `filePath` TEXT NOT NULL, `durationSecs` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL)"
            )
            v1Db.execSQL(
                "CREATE TABLE IF NOT EXISTS `saved_quotes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookName` TEXT NOT NULL, `chapter` INTEGER NOT NULL, `verseRange` TEXT NOT NULL, `text` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)"
            )
            v1Db.execSQL(
                "INSERT INTO `user_notes` (`title`, `content`, `timestamp`, `linkedScripture`) VALUES ('Nota previa', 'Texto previo', 1000, 'Juan 3:16')"
            )
            v1Db.execSQL(
                "INSERT INTO `saved_quotes` (`bookName`, `chapter`, `verseRange`, `text`, `timestamp`) VALUES ('Salmos', 23, '1', 'Jehová es mi pastor', 1000)"
            )
            v1Db.version = 1
            v1Db.close()

            // Legacy SharedPreferences before account system
            app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit()
                .putString("theme_name", "sepia")
                .putFloat("font_size", 24f)
                .putInt("plan_paz_day", 2)
                .commit()

            val migratedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbName)
                .addMigrations(AppDatabase.MIGRATION_1_2)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
            try {
                val migratedRepo = BibleRepository(migratedDb.bibleDao())
                val vm = createViewModel(repo = migratedRepo)
                vm.signInWithGoogleEmail("migrado@ejemplo.com")
                advanceUntilIdle()

                // A1: legacy records must NOT be claimed automatically; prompt must appear first.
                val prompt = vm.pendingLegacyMigration
                assertNotNull(prompt)
                assertEquals("migrado@ejemplo.com", prompt?.targetEmail)
                assertEquals(1, prompt?.notesCount)
                assertEquals(1, prompt?.quotesCount)
                assertTrue(migratedRepo.getUserNotesListForOwner("migrado@ejemplo.com").isEmpty())
                assertTrue(migratedRepo.getSavedQuotesListForOwner("migrado@ejemplo.com").isEmpty())

                assertEquals(0, vm.currentPlanDay)
                assertEquals(20f, vm.readerFontSizeSp)
                // Deferring leaves records unassigned.
                vm.deferLegacyDataMigration()
                assertNull(vm.pendingLegacyMigration)
                assertTrue(migratedRepo.getUserNotesListForOwner("migrado@ejemplo.com").isEmpty())
                assertEquals(1, migratedRepo.getLegacyDataCounts().notesCount)
                assertEquals(1, migratedRepo.getLegacyDataCounts().quotesCount)

                // Re-signing in shows the prompt again; confirming claims all groups atomically.
                vm.signOut()
                vm.signInWithGoogleEmail("migrado@ejemplo.com")
                advanceUntilIdle()
                assertNotNull(vm.pendingLegacyMigration)
                vm.confirmLegacyDataMigration()
                advanceUntilIdle()
                assertNull(vm.pendingLegacyMigration)

                val claimedNotes = migratedRepo.getUserNotesListForOwner("migrado@ejemplo.com")
                val claimedQuotes = migratedRepo.getSavedQuotesListForOwner("migrado@ejemplo.com")
                assertEquals(1, claimedNotes.size)
                assertEquals("Nota previa", claimedNotes.first().title)
                assertEquals(1, claimedQuotes.size)
                assertEquals("Salmos", claimedQuotes.first().bookName)
                assertEquals("sepia", vm.readerThemeName)
                assertEquals(24f, vm.readerFontSizeSp)
                assertEquals(2, vm.currentPlanDay)
            } finally {
                migratedDb.close()
            }
        } finally {
            dbFile.delete()
        }
    }

    @Test
    fun `backup export and import restores notes quotes customizations and m4a audio bytes`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("respaldo@ejemplo.com", "clave1234", "Respaldo")
        advanceUntilIdle()

        vm.readerThemeName = "sepia"
        vm.readerFontSizeSp = 24f
        vm.readerFontFamilyName = "SansSerif"
        vm.readerIsBold = true
        repeat(3) { vm.advancePlan() }
        vm.saveUserNote(title = "Mi devocional", content = "Dios es fiel", linkedScripture = "Salmos 23:1")
        vm.toggleSaveQuote("Filipenses", 4, "13", "Todo lo puedo en Cristo que me fortalece.")

        val audioFile = File(testFilesDir, "nota_voz_12345.m4a")
        val audioBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        audioFile.writeBytes(audioBytes)
        repository.insertVoiceNote(
            VoiceNote(
                title = "Audio devocional",
                filePath = audioFile.absolutePath,
                durationSecs = 18,
                timestamp = 55555L,
                ownerEmail = "respaldo@ejemplo.com"
            )
        )
        advanceUntilIdle()

        // Local snapshot should exist in backups/
        val snapshotDir = File(testFilesDir, "backups/${AccountBackupManager.accountDirHash("respaldo@ejemplo.com")}")
        assertTrue(File(snapshotDir, "latest_backup.json").exists())

        // Export ZIP
        val zipOut = ByteArrayOutputStream()
        val exportedAudios = vm.exportAccountBackupToStream(zipOut)
        assertEquals(1, exportedAudios)
        val zipBytes = zipOut.toByteArray()

        // Simulate wipe on a fresh device (new DB, clean filesDir, clean prefs)
        val freshDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        val freshFilesDir = File(app.cacheDir, "fresh_device_${System.nanoTime()}").apply { mkdirs() }
        try {
            app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit().clear().commit()
            val freshRepo = BibleRepository(freshDb.bibleDao())
            val freshVm = createViewModel(repo = freshRepo, filesDir = freshFilesDir)

            freshVm.registerWithEmail("respaldo@ejemplo.com", "clave1234", "Respaldo")
            advanceUntilIdle()

            // Wrong account cannot import someone else's ZIP
            val otherVm = createViewModel(repo = freshRepo, filesDir = freshFilesDir)
            otherVm.signInWithGoogleEmail("otro@ejemplo.com")
            advanceUntilIdle()
            var rejectedWrongEmail = false
            try {
                otherVm.importAccountBackupFromStream(ByteArrayInputStream(zipBytes))
            } catch (_: IllegalArgumentException) {
                rejectedWrongEmail = true
            }
            assertTrue(rejectedWrongEmail)

            // Switch back to rightful owner and import ZIP
            otherVm.signOut()
            otherVm.signInWithEmail("respaldo@ejemplo.com", "clave1234")
            advanceUntilIdle()

            val summary = otherVm.importAccountBackupFromStream(ByteArrayInputStream(zipBytes))
            assertEquals(1, summary.notesRestored)
            assertEquals(1, summary.voiceNotesRestored)
            assertEquals(1, summary.quotesRestored)
            assertEquals(1, summary.audiosRestored)

            assertEquals("sepia", otherVm.readerThemeName)
            assertEquals(24f, otherVm.readerFontSizeSp)
            assertEquals("SansSerif", otherVm.readerFontFamilyName)
            assertTrue(otherVm.readerIsBold)
            assertEquals(3, otherVm.currentPlanDay)

            val restoredNotes = freshRepo.getUserNotesListForOwner("respaldo@ejemplo.com")
            val restoredQuotes = freshRepo.getSavedQuotesListForOwner("respaldo@ejemplo.com")
            val restoredVoices = freshRepo.getVoiceNotesListForOwner("respaldo@ejemplo.com")
            assertEquals(1, restoredNotes.size)
            assertEquals("Mi devocional", restoredNotes.first().title)
            assertEquals(1, restoredQuotes.size)
            assertEquals("Filipenses", restoredQuotes.first().bookName)
            assertEquals(1, restoredVoices.size)
            val restoredAudioFile = File(restoredVoices.first().filePath)
            assertTrue(restoredAudioFile.exists())
            assertArrayEquals(audioBytes, restoredAudioFile.readBytes())
        } finally {
            freshDb.close()
            freshFilesDir.deleteRecursively()
        }
    }

    @Test
    fun `importBackupZip rejects Zip Slip path traversal entries`() {
        val maliciousZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zipOut ->
                zipOut.putNextEntry(ZipEntry("backup.json"))
                zipOut.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 1000,
                      "email": "seguro@ejemplo.com",
                      "displayName": "Seguro",
                      "authProvider": "email",
                      "settings": {
                        "readerFontSizeSp": 20.0,
                        "readerThemeName": "pergamino",
                        "readerFontFamilyName": "Serif",
                        "readerIsBold": false,
                        "currentPlanDay": 0,
                        "isPlanCompleted": false,
                        "recentReadings": []
                      },
                      "userNotes": [],
                      "savedQuotes": [],
                      "voiceNotes": []
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                zipOut.closeEntry()

                zipOut.putNextEntry(ZipEntry("audio/../../evil.m4a"))
                zipOut.write(byteArrayOf(1, 2, 3))
                zipOut.closeEntry()
            }
        }.toByteArray()

        var threwSecurity = false
        try {
            AccountBackupManager.importBackupZip(
                inputStream = ByteArrayInputStream(maliciousZip),
                expectedEmail = "seguro@ejemplo.com",
                audioTargetDir = testFilesDir
            )
        } catch (_: SecurityException) {
            threwSecurity = true
        }
        assertTrue(threwSecurity)
        assertFalse(File(testFilesDir.parentFile, "evil.m4a").exists())
    }

    @Test
    fun `A2 - incomplete backup skips missing audios on export and import without ghost voice notes`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("audio@ejemplo.com", "clave1234", "Audio")
        advanceUntilIdle()

        val existingAudio = File(testFilesDir, "ok.m4a").apply {
            writeBytes(byteArrayOf(10, 20, 30, 40))
        }
        val missingAudio = File(testFilesDir, "missing.m4a")
        repository.insertVoiceNote(
            VoiceNote(title = "Audio OK", filePath = existingAudio.absolutePath, durationSecs = 5, timestamp = 100L, ownerEmail = "audio@ejemplo.com")
        )
        repository.insertVoiceNote(
            VoiceNote(title = "Audio Faltante", filePath = missingAudio.absolutePath, durationSecs = 8, timestamp = 200L, ownerEmail = "audio@ejemplo.com")
        )

        val zipOut = ByteArrayOutputStream()
        val exportSummary = vm.exportAccountBackupDetailedToStream(zipOut)
        assertEquals(1, exportSummary.exportedAudios)
        assertEquals(listOf("Audio Faltante"), exportSummary.missingAudioTitles)

        // Build a ZIP whose backup.json references both notes, while audio/ contains only ok.m4a
        val incompleteZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 5000,
                      "email": "audio@ejemplo.com",
                      "displayName": "Audio",
                      "authProvider": "email",
                      "settings": {
                        "readerFontSizeSp": 20.0,
                        "readerThemeName": "pergamino",
                        "readerFontFamilyName": "Serif",
                        "readerIsBold": false,
                        "currentPlanDay": 0,
                        "isPlanCompleted": false,
                        "recentReadings": []
                      },
                      "userNotes": [],
                      "savedQuotes": [],
                      "voiceNotes": [
                        { "title": "Audio OK", "audioEntryName": "ok.m4a", "durationSecs": 5, "timestamp": 100 },
                        { "title": "Audio Faltante", "audioEntryName": "missing.m4a", "durationSecs": 8, "timestamp": 200 }
                      ]
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/ok.m4a"))
                z.write(byteArrayOf(10, 20, 30, 40))
                z.closeEntry()
            }
        }.toByteArray()

        val freshDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        val freshDir = File(app.cacheDir, "a2_fresh_${System.nanoTime()}").apply { mkdirs() }
        try {
            app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit().clear().commit()
            val freshRepo = BibleRepository(freshDb.bibleDao())
            val freshVm = createViewModel(repo = freshRepo, filesDir = freshDir)
            freshVm.registerWithEmail("audio@ejemplo.com", "clave1234", "Audio")
            advanceUntilIdle()

            val restoreSummary = freshVm.importAccountBackupFromStream(ByteArrayInputStream(incompleteZip))
            assertEquals(1, restoreSummary.voiceNotesRestored)
            assertEquals(1, restoreSummary.audiosRestored)
            assertEquals(listOf("Audio Faltante"), restoreSummary.missingAudioTitles)

            val voices = freshRepo.getVoiceNotesListForOwner("audio@ejemplo.com")
            assertEquals(1, voices.size)
            assertEquals("Audio OK", voices.first().title)
            assertTrue(File(voices.first().filePath).exists())
        } finally {
            freshDb.close()
            freshDir.deleteRecursively()
        }
    }

    @Test
    fun `A3 - restoring distinct audios with identical filename keeps both files intact`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("colision@ejemplo.com", "clave1234", "Colision")
        advanceUntilIdle()

        fun buildZip(title: String, timestamp: Long, bytes: ByteArray): ByteArray {
            return ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { z ->
                    z.putNextEntry(ZipEntry("backup.json"))
                    z.write(
                        """
                        {
                          "schemaVersion": 1,
                          "exportedAt": $timestamp,
                          "email": "colision@ejemplo.com",
                          "displayName": "Colision",
                          "authProvider": "email",
                          "settings": {
                            "readerFontSizeSp": 20.0,
                            "readerThemeName": "pergamino",
                            "readerFontFamilyName": "Serif",
                            "readerIsBold": false,
                            "currentPlanDay": 0,
                            "isPlanCompleted": false,
                            "recentReadings": []
                          },
                          "userNotes": [],
                          "savedQuotes": [],
                          "voiceNotes": [
                            { "title": "$title", "audioEntryName": "grabacion.m4a", "durationSecs": 4, "timestamp": $timestamp }
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                    )
                    z.closeEntry()
                    z.putNextEntry(ZipEntry("audio/grabacion.m4a"))
                    z.write(bytes)
                    z.closeEntry()
                }
            }.toByteArray()
        }

        val bytesA = byteArrayOf(1, 2, 3, 4, 5)
        val bytesB = byteArrayOf(9, 8, 7, 6, 5)
        vm.importAccountBackupFromStream(ByteArrayInputStream(buildZip("Primera", 1000L, bytesA)))
        vm.importAccountBackupFromStream(ByteArrayInputStream(buildZip("Segunda", 2000L, bytesB)))

        // Repeating the same import must not duplicate rows
        val repeatSummary = vm.importAccountBackupFromStream(ByteArrayInputStream(buildZip("Segunda", 2000L, bytesB)))
        assertEquals(0, repeatSummary.voiceNotesRestored)

        val voices = repository.getVoiceNotesListForOwner("colision@ejemplo.com")
        assertEquals(2, voices.size)
        val first = voices.first { it.title == "Primera" }
        val second = voices.first { it.title == "Segunda" }
        assertNotEquals(first.filePath, second.filePath)
        assertArrayEquals(bytesA, File(first.filePath).readBytes())
        assertArrayEquals(bytesB, File(second.filePath).readBytes())

        assertTrue(File(first.filePath).delete())
        val zip = buildZip("Primera", 1000L, bytesA)
        val repair = vm.importAccountBackupFromStream(ByteArrayInputStream(zip))
        assertEquals(1, repair.repairedAudios)
        assertEquals(0, vm.importAccountBackupFromStream(ByteArrayInputStream(zip)).voiceNotesRestored)
        val repaired = repository.getVoiceNotesListForOwner("colision@ejemplo.com")
        assertEquals(2, repaired.size)
        assertArrayEquals(bytesA, File(repaired.single { it.id == first.id }.filePath).readBytes())
    }

    @Test
    fun `M1 - stageBackupZip accepts only schemaVersion 1 and rejects 0 and 2`() {
        fun zipWithSchema(version: Int): ByteArray {
            return ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { z ->
                    z.putNextEntry(ZipEntry("backup.json"))
                    z.write(
                        """
                        {
                          "schemaVersion": $version,
                          "exportedAt": 1000,
                          "email": "esquema@ejemplo.com",
                          "displayName": "Esquema",
                          "authProvider": "email",
                          "settings": {
                            "readerFontSizeSp": 20.0,
                            "readerThemeName": "pergamino",
                            "readerFontFamilyName": "Serif",
                            "readerIsBold": false,
                            "currentPlanDay": 0,
                            "isPlanCompleted": false,
                            "recentReadings": []
                          },
                          "userNotes": [],
                          "savedQuotes": [],
                          "voiceNotes": []
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8)
                    )
                    z.closeEntry()
                }
            }.toByteArray()
        }

        // Version 0 rejected
        var rejectedV0 = false
        try {
            AccountBackupManager.stageBackupZip(ByteArrayInputStream(zipWithSchema(0)), "esquema@ejemplo.com", testFilesDir)
        } catch (_: IllegalArgumentException) {
            rejectedV0 = true
        }
        assertTrue(rejectedV0)

        // Version 2 rejected
        var rejectedV2 = false
        try {
            AccountBackupManager.stageBackupZip(ByteArrayInputStream(zipWithSchema(2)), "esquema@ejemplo.com", testFilesDir)
        } catch (_: IllegalArgumentException) {
            rejectedV2 = true
        }
        assertTrue(rejectedV2)

        // Version 1 accepted
        val stagedV1 = AccountBackupManager.stageBackupZip(ByteArrayInputStream(zipWithSchema(1)), "esquema@ejemplo.com", testFilesDir)
        assertEquals(1, stagedV1.payload.schemaVersion)
        stagedV1.cleanup()
    }

    @Test
    fun `M2 and M3 - separate backup timestamps and preserve current plan when applySettings is false`() = runTest(testDispatcher) {
        var fakeTime = 10_000L
        val vm = BibleViewModel(
            application = app,
            clock = { fakeTime },
            ioDispatcher = testDispatcher,
            bookJsonLoader = { book: BibleBook ->
                app.assets.open("biblia/${book.fileName}").bufferedReader().use { it.readText() }
            },
            fileExistsChecker = { it.exists() },
            fileDeleter = { it.delete() },
            repositoryOverride = repository,
            filesDirOverride = testFilesDir
        )

        vm.registerWithEmail("m2m3@ejemplo.com", "clave1234", "M2M3")
        advanceUntilIdle()
        val autoBackupAtLogin = vm.lastAutoBackupTimestamp
        assertEquals(10_000L, autoBackupAtLogin)
        assertNull(vm.lastZipExportTimestamp)

        // Advance time and export ZIP -> auto backup timestamp MUST stay untouched
        fakeTime = 25_000L
        vm.exportAccountBackupToStream(ByteArrayOutputStream())
        assertEquals(10_000L, vm.lastAutoBackupTimestamp)
        assertEquals(25_000L, vm.lastZipExportTimestamp)

        // Advance account to day 10 and theme noche
        repeat(10) { vm.advancePlan() }
        vm.readerThemeName = "noche"
        advanceUntilIdle()
        assertEquals(10, vm.currentPlanDay)

        // Import an older backup from day 3 with applySettings = false -> plan day stays 10
        val olderZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 5000,
                      "email": "m2m3@ejemplo.com",
                      "displayName": "M2M3",
                      "authProvider": "email",
                      "settings": {
                        "readerFontSizeSp": 16.0,
                        "readerThemeName": "sepia",
                        "readerFontFamilyName": "Monospace",
                        "readerIsBold": true,
                        "currentPlanDay": 3,
                        "isPlanCompleted": false,
                        "recentReadings": []
                      },
                      "userNotes": [
                        { "title": "Nota antigua", "content": "Contenido recuperado", "timestamp": 5000, "linkedScripture": null },
                        { "title": "Nota antigua", "content": "Contenido recuperado", "timestamp": 5000, "linkedScripture": null },
                        { "title": "Nota antigua", "content": "Contenido recuperado", "timestamp": 5000, "linkedScripture": "Romanos 8:1" }
                      ],
                      "savedQuotes": [],
                      "voiceNotes": []
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                z.closeEntry()
            }
        }.toByteArray()

        val staged = AccountBackupManager.stageBackupZip(ByteArrayInputStream(olderZip), "m2m3@ejemplo.com", testFilesDir)
        try {
            val snapshot = AccountBackupManager.writeLocalSnapshot(testFilesDir, staged.payload)
            val atomic = android.util.AtomicFile(snapshot)
            val interrupted = atomic.startWrite()
            interrupted.write(0)
            atomic.failWrite(interrupted)
            assertEquals(staged.payload.email, AccountBackupManager.deserializePayload(String(atomic.readFully(), Charsets.UTF_8)).email)
            val preview = vm.buildRestorePreview("m2m3@ejemplo.com", staged)
            assertEquals(2, preview.newNotesCount)
            assertEquals(1, preview.skippedCount)
        } finally {
            staged.cleanup()
        }
        val summary = vm.importAccountBackupFromStream(ByteArrayInputStream(olderZip), applySettings = false)
        assertEquals(2, summary.notesRestored)
        assertEquals(10, vm.currentPlanDay)
        assertEquals("noche", vm.readerThemeName)
        assertEquals(setOf(null, "Romanos 8:1"), repository.getUserNotesListForOwner("m2m3@ejemplo.com").map { it.linkedScripture }.toSet())
        assertEquals(0, vm.importAccountBackupFromStream(ByteArrayInputStream(olderZip), false).notesRestored)
    }

    @Test
    fun preferencesOnlyRequireExplicitConsent() = runTest(testDispatcher) {
        app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit().putInt("plan_paz_day", 4).commit()
        val vm = createViewModel()
        vm.signInWithGoogleEmail("uno@ejemplo.com")
        advanceUntilIdle()
        assertTrue(vm.pendingLegacyMigration?.includesPreferences == true)
        vm.deferLegacyDataMigration()
        assertEquals(0, vm.currentPlanDay)
        vm.signOut()
        vm.signInWithGoogleEmail("dos@ejemplo.com")
        advanceUntilIdle()
        vm.confirmLegacyDataMigration()
        advanceUntilIdle()
        assertEquals(4, vm.currentPlanDay)
    }

    @Test
    fun `M4 - search reports failed books without discarding valid matches`() = runTest(testDispatcher) {
        val vm = BibleViewModel(
            application = app,
            clock = { System.currentTimeMillis() },
            ioDispatcher = testDispatcher,
            bookJsonLoader = { book: BibleBook ->
                if (book.name == "Éxodo") {
                    throw RuntimeException("JSON corrupto simulado")
                }
                app.assets.open("biblia/${book.fileName}").bufferedReader().use { it.readText() }
            },
            fileExistsChecker = { it.exists() },
            fileDeleter = { it.delete() },
            repositoryOverride = repository,
            filesDirOverride = testFilesDir
        )

        vm.selectedSearchScope = "Antiguo Testamento"
        vm.searchQuery = "principio"
        vm.performSearch()
        advanceUntilIdle()

        assertTrue(vm.searchFailedBooks.contains("Éxodo"))
        assertTrue(vm.searchMatches.any { it.bookName == "Génesis" })
    }
}
