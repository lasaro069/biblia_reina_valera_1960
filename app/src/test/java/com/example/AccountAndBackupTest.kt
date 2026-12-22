package com.example

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.AccountBackupManager
import com.example.data.AppDatabase
import com.example.data.BackupImportLimits
import com.example.data.BibleBook
import com.example.data.BibleData
import com.example.data.BibleRepository
import com.example.data.PasswordHasher
import com.example.data.SavedQuote
import com.example.data.UserNote
import com.example.data.VoiceNote
import com.example.ui.BibleViewModel
import kotlinx.coroutines.CancellationException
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
        filesDir: File = testFilesDir,
        audioFileValidator: (File) -> Boolean = { it.isFile && it.length() > 3 }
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
            filesDirOverride = filesDir,
            audioFileValidator = audioFileValidator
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
                .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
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

    @Test
    fun `v4 A1 - deleting one restored note with identical audio preserves the other and handles legacy shared paths`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("a1@ejemplo.com", "clave1234", "A1")
        advanceUntilIdle()

        val tone440 = ByteArray(128) { (it % 44).toByte() }
        fun buildZip(title: String, timestamp: Long, bytes: ByteArray): ByteArray {
            return ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { z ->
                    z.putNextEntry(ZipEntry("backup.json"))
                    z.write(
                        """
                        {
                          "schemaVersion": 1,
                          "exportedAt": $timestamp,
                          "email": "a1@ejemplo.com",
                          "displayName": "A1",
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

        // Case 1: Restoring identical audio bytes for two different notes assigns independent files
        vm.importAccountBackupFromStream(ByteArrayInputStream(buildZip("Nota 1", 1000L, tone440)))
        vm.importAccountBackupFromStream(ByteArrayInputStream(buildZip("Nota 2", 2000L, tone440)))
        val voices = repository.getVoiceNotesListForOwner("a1@ejemplo.com")
        assertEquals(2, voices.size)
        val n1 = voices.first { it.title == "Nota 1" }
        val n2 = voices.first { it.title == "Nota 2" }
        assertNotEquals(n1.filePath, n2.filePath)

        vm.deleteVoiceNote(n1)
        advanceUntilIdle()
        assertFalse(File(n1.filePath).exists())
        assertTrue(File(n2.filePath).exists())

        // Case 2: Legacy shared path already pointing to the same physical file
        val sharedFile = File(testFilesDir, "legacy_shared.m4a").apply { writeBytes(tone440) }
        repository.insertVoiceNote(
            VoiceNote(title = "Compartida 1", filePath = sharedFile.absolutePath, durationSecs = 4, timestamp = 3000L, ownerEmail = "a1@ejemplo.com")
        )
        repository.insertVoiceNote(
            VoiceNote(title = "Compartida 2", filePath = sharedFile.absolutePath, durationSecs = 4, timestamp = 4000L, ownerEmail = "a1@ejemplo.com")
        )
        val sharedNotes = repository.getVoiceNotesListForOwner("a1@ejemplo.com").filter { it.filePath == sharedFile.absolutePath }
        assertEquals(2, sharedNotes.size)

        vm.deleteVoiceNote(sharedNotes[0])
        advanceUntilIdle()
        assertTrue("Shared file must remain while another note references it", sharedFile.exists())

        vm.deleteVoiceNote(sharedNotes[1])
        advanceUntilIdle()
        assertFalse("Last delete must remove the physical file", sharedFile.exists())
    }

    @Test
    fun `v4 A2 - distinct recordings sharing title duration and timestamp are preserved in both orders`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("a2v4@ejemplo.com", "clave1234", "A2V4")
        advanceUntilIdle()

        val tone440 = ByteArray(128) { (it + 1).toByte() }
        val tone880 = ByteArray(128) { (it + 55).toByte() }
        fun buildZip(bytes: ByteArray): ByteArray {
            return ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { z ->
                    z.putNextEntry(ZipEntry("backup.json"))
                    z.write(
                        """
                        {
                          "schemaVersion": 1,
                          "exportedAt": 1000,
                          "email": "a2v4@ejemplo.com",
                          "displayName": "A2V4",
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
                            { "title": "Misma", "audioEntryName": "grabacion.m4a", "durationSecs": 4, "timestamp": 1000 }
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

        val zip440 = buildZip(tone440)
        val zip880 = buildZip(tone880)

        vm.importAccountBackupFromStream(ByteArrayInputStream(zip440))
        vm.importAccountBackupFromStream(ByteArrayInputStream(zip880))
        // Reimport both in reversed order
        vm.importAccountBackupFromStream(ByteArrayInputStream(zip880))
        vm.importAccountBackupFromStream(ByteArrayInputStream(zip440))

        val voices = repository.getVoiceNotesListForOwner("a2v4@ejemplo.com")
        assertEquals(2, voices.size)
        val hashes = voices.map { AccountBackupManager.sha256Hex(File(it.filePath)) }.toSet()
        assertEquals(2, hashes.size)
    }

    @Test
    fun `v4 M1 - invalid 3-byte audio is rejected on new restore and repair while valid items restore`() = runTest(testDispatcher) {
        val vm = createViewModel(audioFileValidator = { file -> file.isFile && file.length() > 16 })
        vm.registerWithEmail("m1v4@ejemplo.com", "clave1234", "M1V4")
        advanceUntilIdle()

        val invalidZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 5000,
                      "email": "m1v4@ejemplo.com",
                      "displayName": "M1V4",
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
                      "userNotes": [
                        { "title": "Nota válida", "content": "Debe restaurarse", "timestamp": 5000, "linkedScripture": null }
                      ],
                      "savedQuotes": [],
                      "voiceNotes": [
                        { "title": "Audio corrupto", "audioEntryName": "grabacion.m4a", "durationSecs": 4, "timestamp": 1000 }
                      ]
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/grabacion.m4a"))
                z.write(byteArrayOf(1, 2, 3))
                z.closeEntry()
            }
        }.toByteArray()

        val staged = AccountBackupManager.stageBackupZip(ByteArrayInputStream(invalidZip), "m1v4@ejemplo.com", testFilesDir)
        try {
            val preview = vm.buildRestorePreview("m1v4@ejemplo.com", staged)
            assertEquals(0, preview.newVoiceNotesCount)
            assertEquals(listOf("Audio corrupto"), preview.invalidAudioTitles)
            assertEquals(1, preview.newNotesCount)
        } finally {
            staged.cleanup()
        }

        val summary = vm.importAccountBackupFromStream(ByteArrayInputStream(invalidZip))
        assertEquals(0, summary.voiceNotesRestored)
        assertEquals(0, summary.audiosRestored)
        assertEquals(listOf("Audio corrupto"), summary.invalidAudioTitles)
        assertEquals(1, summary.notesRestored)
        assertTrue(repository.getVoiceNotesListForOwner("m1v4@ejemplo.com").isEmpty())
    }

    @Test
    fun `v5 Alta - ambiguous repair does not overwrite missing 440Hz note with 880Hz audio`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("v5repair@ejemplo.com", "clave1234", "V5Repair")
        advanceUntilIdle()

        val tone440 = ByteArray(128) { (it + 10).toByte() }
        val tone880 = ByteArray(128) { (it + 90).toByte() }

        fun buildZip(bytes: ByteArray): ByteArray {
            return ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { z ->
                    z.putNextEntry(ZipEntry("backup.json"))
                    z.write(
                        """
                        {
                          "schemaVersion": 1,
                          "exportedAt": 1000,
                          "email": "v5repair@ejemplo.com",
                          "displayName": "V5Repair",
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
                            { "title": "Primera", "audioEntryName": "grabacion.m4a", "durationSecs": 4, "timestamp": 1000 }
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

        val zip440 = buildZip(tone440)
        val zip880 = buildZip(tone880)

        // Restore original 440 Hz note and simulate losing its physical file
        vm.importAccountBackupFromStream(ByteArrayInputStream(zip440))
        val originalNote = repository.getVoiceNotesListForOwner("v5repair@ejemplo.com").single()
        val originalId = originalNote.id
        assertTrue(originalNote.audioSha256.isNotBlank())
        assertTrue(File(originalNote.filePath).delete())

        // Importing 880 Hz with same metadata MUST NOT hijack the missing 440 Hz row
        val summary880 = vm.importAccountBackupFromStream(ByteArrayInputStream(zip880))
        assertEquals(0, summary880.repairedAudios)
        assertEquals(1, summary880.voiceNotesRestored)

        val after880 = repository.getVoiceNotesListForOwner("v5repair@ejemplo.com")
        assertEquals(2, after880.size)
        val originalAfter880 = after880.first { it.id == originalId }
        assertFalse("Original missing row must not be overwritten with 880 Hz", File(originalAfter880.filePath).exists())
        val separate880 = after880.first { it.id != originalId }
        assertArrayEquals(tone880, File(separate880.filePath).readBytes())

        // Importing the TRUE 440 Hz backup DOES repair the original row by SHA-256 identity
        val summary440Repair = vm.importAccountBackupFromStream(ByteArrayInputStream(zip440))
        assertEquals(1, summary440Repair.repairedAudios)

        val afterRepair = repository.getVoiceNotesListForOwner("v5repair@ejemplo.com")
        assertEquals(2, afterRepair.size)
        val repairedOriginal = afterRepair.first { it.id == originalId }
        assertTrue(File(repairedOriginal.filePath).exists())
        assertArrayEquals(tone440, File(repairedOriginal.filePath).readBytes())
    }

    @Test
    fun `v5 Media - invalidAudioCount counts every corrupt entry even with duplicate titles`() = runTest(testDispatcher) {
        val vm = createViewModel(audioFileValidator = { file -> file.isFile && file.length() > 16 })
        vm.registerWithEmail("v5count@ejemplo.com", "clave1234", "V5Count")
        advanceUntilIdle()

        val validAudio = ByteArray(128) { (it + 5).toByte() }
        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 5000,
                      "email": "v5count@ejemplo.com",
                      "displayName": "V5Count",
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
                        { "title": "Oración", "audioEntryName": "bad1.m4a", "durationSecs": 4, "timestamp": 1000 },
                        { "title": "Oración", "audioEntryName": "bad2.m4a", "durationSecs": 5, "timestamp": 2000 },
                        { "title": "Válida", "audioEntryName": "ok.m4a", "durationSecs": 6, "timestamp": 3000 }
                      ]
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/bad1.m4a"))
                z.write(byteArrayOf(1, 2, 3))
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/bad2.m4a"))
                z.write(byteArrayOf(4, 5, 6))
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/ok.m4a"))
                z.write(validAudio)
                z.closeEntry()
            }
        }.toByteArray()

        val staged = AccountBackupManager.stageBackupZip(ByteArrayInputStream(zipBytes), "v5count@ejemplo.com", testFilesDir)
        try {
            val preview = vm.buildRestorePreview("v5count@ejemplo.com", staged)
            assertEquals(2, preview.invalidAudioCount)
            assertEquals(listOf("Oración"), preview.invalidAudioTitles)
            assertEquals(1, preview.newVoiceNotesCount)
        } finally {
            staged.cleanup()
        }

        val summary = vm.importAccountBackupFromStream(ByteArrayInputStream(zipBytes))
        assertEquals(2, summary.invalidAudioCount)
        assertEquals(listOf("Oración"), summary.invalidAudioTitles)
        assertEquals(1, summary.voiceNotesRestored)
        assertEquals(1, repository.getVoiceNotesListForOwner("v5count@ejemplo.com").size)
    }

    @Test
    fun `v6 Alta - hashMismatch omits mismatched audio in preview and summary while keeping valid and legacy audios`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("v6hash@ejemplo.com", "clave1234", "V6Hash")
        advanceUntilIdle()

        val tone440 = ByteArray(128) { (it + 11).toByte() }
        val tone880 = ByteArray(128) { (it + 77).toByte() }
        val toneOther = ByteArray(128) { (it + 33).toByte() }
        fun sha256(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        val hash440 = sha256(tone440)
        val hashOther = sha256(toneOther)

        // Case 1: Exact hashMismatch reproduction on empty account (declares 440 Hz, contains 880 Hz)
        val singleMismatchZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 1000,
                      "email": "v6hash@ejemplo.com",
                      "displayName": "V6Hash",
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
                        { "title": "Primera", "audioSha256": "$hash440", "audioEntryName": "grabacion.m4a", "durationSecs": 4, "timestamp": 1000 }
                      ]
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/grabacion.m4a"))
                z.write(tone880)
                z.closeEntry()
            }
        }.toByteArray()

        val stagedSingle = AccountBackupManager.stageBackupZip(ByteArrayInputStream(singleMismatchZip), "v6hash@ejemplo.com", testFilesDir)
        try {
            val previewSingle = vm.buildRestorePreview("v6hash@ejemplo.com", stagedSingle)
            assertEquals(1, previewSingle.hashMismatchAudioCount)
            assertEquals(listOf("Primera"), previewSingle.hashMismatchAudioTitles)
            assertEquals(0, previewSingle.newVoiceNotesCount)
        } finally {
            stagedSingle.cleanup()
        }

        val summarySingle = vm.importAccountBackupFromStream(ByteArrayInputStream(singleMismatchZip))
        assertEquals(1, summarySingle.hashMismatchAudioCount)
        assertEquals(listOf("Primera"), summarySingle.hashMismatchAudioTitles)
        assertEquals(0, summarySingle.voiceNotesRestored)
        assertTrue(repository.getVoiceNotesListForOwner("v6hash@ejemplo.com").isEmpty())

        // Case 2: Mixed ZIP with 2 mismatched entries sharing title "Oración", 1 valid uppercase hash, and 1 legacy entry without hash
        val mixedZip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(
                    """
                    {
                      "schemaVersion": 1,
                      "exportedAt": 5000,
                      "email": "v6hash@ejemplo.com",
                      "displayName": "V6Hash",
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
                        { "title": "Oración", "audioSha256": "$hashOther", "audioEntryName": "bad1.m4a", "durationSecs": 4, "timestamp": 1000 },
                        { "title": "Oración", "audioSha256": "$hashOther", "audioEntryName": "bad2.m4a", "durationSecs": 5, "timestamp": 2000 },
                        { "title": "Huella válida", "audioSha256": "${hash440.uppercase()}", "audioEntryName": "ok_hash.m4a", "durationSecs": 6, "timestamp": 3000 },
                        { "title": "Respaldo antiguo", "audioEntryName": "legacy.m4a", "durationSecs": 7, "timestamp": 4000 }
                      ]
                    }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/bad1.m4a"))
                z.write(tone880)
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/bad2.m4a"))
                z.write(tone440)
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/ok_hash.m4a"))
                z.write(tone440)
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/legacy.m4a"))
                z.write(tone880)
                z.closeEntry()
            }
        }.toByteArray()

        val stagedMixed = AccountBackupManager.stageBackupZip(ByteArrayInputStream(mixedZip), "v6hash@ejemplo.com", testFilesDir)
        try {
            val previewMixed = vm.buildRestorePreview("v6hash@ejemplo.com", stagedMixed)
            assertEquals(2, previewMixed.hashMismatchAudioCount)
            assertEquals(listOf("Oración"), previewMixed.hashMismatchAudioTitles)
            assertEquals(2, previewMixed.newVoiceNotesCount)
        } finally {
            stagedMixed.cleanup()
        }

        val summaryMixed = vm.importAccountBackupFromStream(ByteArrayInputStream(mixedZip))
        assertEquals(2, summaryMixed.hashMismatchAudioCount)
        assertEquals(listOf("Oración"), summaryMixed.hashMismatchAudioTitles)
        assertEquals(2, summaryMixed.voiceNotesRestored)
        assertEquals(2, summaryMixed.audiosRestored)

        val storedVoices = repository.getVoiceNotesListForOwner("v6hash@ejemplo.com")
        assertEquals(2, storedVoices.size)
        assertArrayEquals(tone440, File(storedVoices.first { it.title == "Huella válida" }.filePath).readBytes())
        assertArrayEquals(tone880, File(storedVoices.first { it.title == "Respaldo antiguo" }.filePath).readBytes())
    }

    @Test
    fun `v6 Alta - export verifies actual audio bytes and omits modified files while hashing legacy notes`() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.registerWithEmail("v6export@ejemplo.com", "clave1234", "V6Export")
        advanceUntilIdle()

        val tone440 = ByteArray(128) { (it + 15).toByte() }
        val tone880 = ByteArray(128) { (it + 60).toByte() }
        fun sha256(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        val intactFile = File(testFilesDir, "intact.m4a").apply { writeBytes(tone440) }
        val alteredFile = File(testFilesDir, "altered.m4a").apply { writeBytes(tone880) }
        val legacyFile = File(testFilesDir, "legacy.m4a").apply { writeBytes(tone880) }

        repository.insertVoiceNote(
            VoiceNote(
                title = "Audio intacto",
                filePath = intactFile.absolutePath,
                durationSecs = 4,
                timestamp = 1000L,
                ownerEmail = "v6export@ejemplo.com",
                audioSha256 = sha256(tone440)
            )
        )
        repository.insertVoiceNote(
            VoiceNote(
                title = "Audio alterado",
                filePath = alteredFile.absolutePath,
                durationSecs = 4,
                timestamp = 2000L,
                ownerEmail = "v6export@ejemplo.com",
                audioSha256 = sha256(tone440) // Stored hash does not match tone880 on disk
            )
        )
        repository.insertVoiceNote(
            VoiceNote(
                title = "Audio legado",
                filePath = legacyFile.absolutePath,
                durationSecs = 4,
                timestamp = 3000L,
                ownerEmail = "v6export@ejemplo.com",
                audioSha256 = ""
            )
        )

        val zipOut = ByteArrayOutputStream()
        val exportSummary = vm.exportAccountBackupDetailedToStream(zipOut)
        assertEquals(2, exportSummary.exportedAudios)
        assertEquals(1, exportSummary.hashMismatchAudioCount)
        assertEquals(listOf("Audio alterado"), exportSummary.hashMismatchAudioTitles)

        val freshDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        val freshDir = File(app.cacheDir, "v6_export_fresh_${System.nanoTime()}").apply { mkdirs() }
        try {
            app.getSharedPreferences("bible_settings", Context.MODE_PRIVATE).edit().clear().commit()
            val freshRepo = BibleRepository(freshDb.bibleDao())
            val freshVm = createViewModel(repo = freshRepo, filesDir = freshDir)
            freshVm.registerWithEmail("v6export@ejemplo.com", "clave1234", "V6Export")
            advanceUntilIdle()

            val restoreSummary = freshVm.importAccountBackupFromStream(ByteArrayInputStream(zipOut.toByteArray()))
            assertEquals(2, restoreSummary.voiceNotesRestored)
            assertEquals(0, restoreSummary.hashMismatchAudioCount)
            val restored = freshRepo.getVoiceNotesListForOwner("v6export@ejemplo.com")
            assertEquals(setOf("Audio intacto", "Audio legado"), restored.map { it.title }.toSet())
        } finally {
            freshDb.close()
            freshDir.deleteRecursively()
        }
    }

    @Test
    fun `v6 Media - stageBackupZip enforces entry, json, audio and total size limits and cleans temp directories`() {
        fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
            return ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { z ->
                    for ((name, bytes) in entries) {
                        z.putNextEntry(ZipEntry(name))
                        z.write(bytes)
                        z.closeEntry()
                    }
                }
            }.toByteArray()
        }

        val validJsonBytes = """
            {
              "schemaVersion": 1,
              "exportedAt": 1000,
              "email": "limites@ejemplo.com",
              "displayName": "Limites",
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

        fun assertRejectedAndClean(zipBytes: ByteArray, limits: BackupImportLimits) {
            var rejected = false
            try {
                AccountBackupManager.stageBackupZip(
                    inputStream = ByteArrayInputStream(zipBytes),
                    expectedEmail = "limites@ejemplo.com",
                    audioRootDir = testFilesDir,
                    limits = limits
                )
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Expected ZIP to be rejected by limits", rejected)
            val leftoverTemps = testFilesDir.listFiles().orEmpty().filter { it.name.startsWith(".import_tmp_") }
            assertTrue("Temp directories should be cleaned up", leftoverTemps.isEmpty())
        }

        // 1. Entry count limit
        assertRejectedAndClean(
            buildZip(
                listOf(
                    "backup.json" to validJsonBytes,
                    "audio/a.m4a" to byteArrayOf(1, 2, 3, 4),
                    "audio/b.m4a" to byteArrayOf(5, 6, 7, 8)
                )
            ),
            BackupImportLimits(maxEntries = 2)
        )

        // 2. JSON size limit
        assertRejectedAndClean(
            buildZip(listOf("backup.json" to validJsonBytes)),
            BackupImportLimits(maxJsonBytes = 64L)
        )

        // 3. Single audio size limit
        assertRejectedAndClean(
            buildZip(
                listOf(
                    "backup.json" to validJsonBytes,
                    "audio/grande.m4a" to ByteArray(256) { 1 }
                )
            ),
            BackupImportLimits(maxAudioEntryBytes = 128L)
        )

        // 4. Total uncompressed size limit across entries that individually fit
        assertRejectedAndClean(
            buildZip(
                listOf(
                    "backup.json" to validJsonBytes,
                    "audio/uno.m4a" to ByteArray(100) { 1 },
                    "audio/dos.m4a" to ByteArray(100) { 2 }
                )
            ),
            BackupImportLimits(
                maxJsonBytes = validJsonBytes.size.toLong() + 10L,
                maxAudioEntryBytes = 150L,
                maxTotalUncompressedBytes = validJsonBytes.size.toLong() + 150L
            )
        )
    }

    @Test
    fun `v6 Media - cancellation during staging or preview cleans temporary files`() = runTest(testDispatcher) {
        val validJsonBytes = """
            {
              "schemaVersion": 1,
              "exportedAt": 1000,
              "email": "cancel@ejemplo.com",
              "displayName": "Cancel",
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
                { "title": "Audio", "audioEntryName": "audio.m4a", "durationSecs": 4, "timestamp": 1000 }
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { z ->
                z.putNextEntry(ZipEntry("backup.json"))
                z.write(validJsonBytes)
                z.closeEntry()
                z.putNextEntry(ZipEntry("audio/audio.m4a"))
                z.write(ByteArray(64) { 7 })
                z.closeEntry()
            }
        }.toByteArray()

        var checks = 0
        var threwCancel = false
        try {
            AccountBackupManager.stageBackupZip(
                inputStream = ByteArrayInputStream(zipBytes),
                expectedEmail = "cancel@ejemplo.com",
                audioRootDir = testFilesDir,
                checkActive = {
                    checks++
                    if (checks >= 3) throw CancellationException("Cancelado en prueba")
                }
            )
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue(threwCancel)
        assertTrue(testFilesDir.listFiles().orEmpty().none { it.name.startsWith(".import_tmp_") })

        // Preview cancellation cleans staged temp directory
        val vm = createViewModel()
        vm.registerWithEmail("cancel@ejemplo.com", "clave1234", "Cancel")
        advanceUntilIdle()
        val zipFile = File(testFilesDir, "preview_cancel.zip").apply { writeBytes(zipBytes) }
        vm.importAccountBackupFromUri(android.net.Uri.fromFile(zipFile))
        advanceUntilIdle()
        val preview = vm.pendingBackupRestore
        assertNotNull(preview)
        assertTrue(preview!!.stagedBackup.tempDir.exists())
        vm.cancelPendingBackupRestore()
        assertNull(vm.pendingBackupRestore)
        assertFalse(preview.stagedBackup.tempDir.exists())
    }
}
