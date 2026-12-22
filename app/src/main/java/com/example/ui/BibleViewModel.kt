package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BibleViewModel internal constructor(
    application: Application,
    private val clock: () -> Long,
    private val ioDispatcher: CoroutineDispatcher,
    private val bookJsonLoader: suspend (BibleBook) -> String,
    private val fileExistsChecker: (File) -> Boolean,
    private val fileDeleter: (File) -> Boolean,
    repositoryOverride: BibleRepository?,
    private val filesDirOverride: File? = null,
    private val audioFileValidator: (File) -> Boolean = { file -> defaultHasAudioTrack(file) }
) : AndroidViewModel(application) {
    constructor(application: Application) : this(
        application = application,
        clock = { System.currentTimeMillis() },
        ioDispatcher = Dispatchers.IO,
        bookJsonLoader = { book ->
            application.applicationContext.assets
                .open("biblia/${book.fileName}")
                .bufferedReader()
                .use { it.readText() }
        },
        fileExistsChecker = { it.exists() },
        fileDeleter = { it.delete() },
        repositoryOverride = null,
        filesDirOverride = null
    )

    companion object {
        private const val PREF_ACTIVE_EMAIL = "active_account_email"
        private const val PREF_LEGACY_MIGRATED = "legacy_prefs_migrated"
        private const val PREF_PLAN_DAY = "plan_paz_day"
        private const val PREF_PLAN_COMPLETED = "plan_paz_completed"
        private const val COLOMBIA_TIMEZONE_ID = "America/Bogota"
        private const val VERSE_ROLLOVER_HOUR = 7

        internal fun defaultHasAudioTrack(file: File): Boolean {
            val reader = android.media.MediaMetadataRetriever()
            return try {
                reader.setDataSource(file.absolutePath)
                reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            } catch (_: Exception) {
                false
            } finally {
                runCatching { reader.release() }
            }
        }
    }

    private val repository: BibleRepository =
        repositoryOverride ?: BibleRepository(AppDatabase.getDatabase(application).bibleDao())
    private val prefs = application.getSharedPreferences("bible_settings", android.content.Context.MODE_PRIVATE)
    private val storageFilesDir: File
        get() = filesDirOverride ?: getApplication<Application>().filesDir

    // --- Account & Auth State ---
    private val activeAccountEmailFlow = MutableStateFlow(
        prefs.getString(PREF_ACTIVE_EMAIL, null)?.let { AccountBackupManager.normalizeEmail(it) }?.ifBlank { null }
    )

    var currentAccount by mutableStateOf<UserAccount?>(null)
        private set

    val currentUserEmail: String?
        get() = currentAccount?.email ?: activeAccountEmailFlow.value

    val isLoggedIn: Boolean
        get() = !currentUserEmail.isNullOrBlank()

    var showAuthDialog by mutableStateOf(false)
    var authPromptReason by mutableStateOf<String?>(null)
    var authErrorMessage by mutableStateOf<String?>(null)
    var isAuthBusy by mutableStateOf(false)
        private set

    var lastAutoBackupTimestamp by mutableStateOf<Long?>(null)
        private set
    var lastZipExportTimestamp by mutableStateOf<Long?>(null)
        private set
    var lastAutoBackupError by mutableStateOf<String?>(null)
        private set
    var lastZipExportError by mutableStateOf<String?>(null)
        private set
    var backupStatusMessage by mutableStateOf<String?>(null)
        private set
    var isBackupBusy by mutableStateOf(false)
        private set

    var pendingLegacyMigration by mutableStateOf<LegacyDataMigrationPrompt?>(null)
        private set

    var pendingBackupRestore by mutableStateOf<PendingBackupRestorePreview?>(null)
        private set

    private var backupJob: Job? = null

    fun clearBackupStatusMessage() {
        backupStatusMessage = null
    }

    fun dismissAuthDialog() {
        showAuthDialog = false
        authErrorMessage = null
        authPromptReason = null
    }

    fun requireAccount(reason: String): Boolean {
        if (isLoggedIn) return true
        authPromptReason = reason
        authErrorMessage = null
        showAuthDialog = true
        return false
    }

    private fun accountKey(email: String, field: String): String {
        return "acct:${AccountBackupManager.normalizeEmail(email)}:$field"
    }

    // --- Repositories Flows (isolated per active account) ---
    val userNotes: StateFlow<List<UserNote>> = activeAccountEmailFlow
        .flatMapLatest { email ->
            if (email.isNullOrBlank()) flowOf(emptyList())
            else repository.getUserNotesForOwner(email)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val voiceNotes: StateFlow<List<VoiceNote>> = activeAccountEmailFlow
        .flatMapLatest { email ->
            if (email.isNullOrBlank()) flowOf(emptyList())
            else repository.getVoiceNotesForOwner(email)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val savedQuotes: StateFlow<List<SavedQuote>> = activeAccountEmailFlow
        .flatMapLatest { email ->
            if (email.isNullOrBlank()) flowOf(emptyList())
            else repository.getSavedQuotesForOwner(email)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // --- Audio System Interface ---
    private val audioRecorderPlayer = AudioRecorderPlayer(application)
    var isRecording by mutableStateOf(false)
        private set
    var isPaused by mutableStateOf(false)
        private set
    var currentRecordedPath by mutableStateOf<String?>(null)
        private set
    var activePlayingNoteId by mutableStateOf<Int?>(null)
        private set

    // --- Selection and View States ---
    var selectedBook by mutableStateOf(BibleData.books.first()) // Default to Génesis
    var selectedChapter by mutableStateOf(1) // Default to Chapter 1
    var selectedVerse by mutableStateOf<Int?>(null) // Target verse to scroll to

    // --- Reader Settings (Persistent per account) ---
    private var _readerFontSizeSp by mutableStateOf(20f)
    var readerFontSizeSp: Float
        get() = _readerFontSizeSp
        set(value) {
            if (!requireAccount("Inicia sesión con tu correo para guardar tus personalizaciones de lectura.")) return
            val email = currentUserEmail ?: return
            _readerFontSizeSp = value
            prefs.edit().putFloat(accountKey(email, "font_size"), value).apply()
            scheduleLocalBackupSnapshot()
        }

    private var _readerThemeName by mutableStateOf("pergamino")
    var readerThemeName: String
        get() = _readerThemeName
        set(value) {
            if (!requireAccount("Inicia sesión con tu correo para guardar tus personalizaciones de lectura.")) return
            val email = currentUserEmail ?: return
            _readerThemeName = value
            prefs.edit().putString(accountKey(email, "theme_name"), value).apply()
            scheduleLocalBackupSnapshot()
        }

    private var _readerFontFamilyName by mutableStateOf("Serif")
    var readerFontFamilyName: String
        get() = _readerFontFamilyName
        set(value) {
            if (!requireAccount("Inicia sesión con tu correo para guardar tus personalizaciones de lectura.")) return
            val email = currentUserEmail ?: return
            _readerFontFamilyName = value
            prefs.edit().putString(accountKey(email, "font_family"), value).apply()
            scheduleLocalBackupSnapshot()
        }

    private var _readerIsBold by mutableStateOf(false)
    var readerIsBold: Boolean
        get() = _readerIsBold
        set(value) {
            if (!requireAccount("Inicia sesión con tu correo para guardar tus personalizaciones de lectura.")) return
            val email = currentUserEmail ?: return
            _readerIsBold = value
            prefs.edit().putBoolean(accountKey(email, "is_bold"), value).apply()
            scheduleLocalBackupSnapshot()
        }

    var isSystemDarkTheme by mutableStateOf(false)
    var showChapterSelection by mutableStateOf(false)

    // --- Notes Sub-Tab Selection ---
    var activeNotesTab by mutableStateOf("notas") // "notas", "voz", "citas"

    // --- Recent Readings Persistence ---
    data class RecentReading(val bookName: String, val chapter: Int, val timestamp: Long)
    
    var recentReadings by mutableStateOf<List<RecentReading>>(emptyList())
        private set

    private fun parseRecentReadingsJson(json: String): List<RecentReading> {
        return try {
            val arr = org.json.JSONArray(json)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                RecentReading(obj.getString("book"), obj.getInt("chapter"), obj.getLong("time"))
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun serializeRecentReadings(list: List<RecentReading>): String {
        val arr = org.json.JSONArray()
        list.forEach {
            arr.put(org.json.JSONObject().apply {
                put("book", it.bookName)
                put("chapter", it.chapter)
                put("time", it.timestamp)
            })
        }
        return arr.toString()
    }

    fun updateRecentReading(book: BibleBook, chapter: Int) {
        val newList = recentReadings.toMutableList()
        newList.removeAll { it.bookName == book.name && it.chapter == chapter }
        newList.add(0, RecentReading(book.name, chapter, clock()))
        val result = newList.take(2)
        recentReadings = result
        val email = currentUserEmail
        if (!email.isNullOrBlank()) {
            prefs.edit().putString(accountKey(email, "recent_readings"), serializeRecentReadings(result)).apply()
            scheduleLocalBackupSnapshot()
        }
    }

    // --- Reading Plan: 30 Días de Paz ---
    val readingPlanPaz = listOf(
        Triple("Salmos", 23, "El Señor es mi pastor"),
        Triple("Juan", 14, "No se turbe vuestro corazón"),
        Triple("Filipenses", 4, "La paz de Dios"),
        Triple("Salmos", 91, "Al abrigo del Altísimo"),
        Triple("Mateo", 11, "Venid a mí y descansad"),
        Triple("Isaías", 41, "No temas, yo estoy contigo"),
        Triple("Juan", 16, "En el mundo tendréis aflicción"),
        Triple("Salmos", 46, "Nuestro pronto auxilio"),
        Triple("Romanos", 8, "Más que vencedores"),
        Triple("Salmos", 121, "Mi auxilio viene del Señor"),
        Triple("Isaías", 26, "Tú guardarás en completa paz"),
        Triple("Salmos", 34, "Busqué a Jehová, y él me oyó"),
        Triple("Mateo", 6, "No os afanéis por vuestra vida"),
        Triple("1 Pedro", 5, "Echando toda vuestra ansiedad"),
        Triple("Salmos", 4, "En paz me acostaré"),
        Triple("Josué", 1, "Esfuérzate y sé valiente"),
        Triple("Salmos", 27, "Jehová es mi luz y mi salvación"),
        Triple("Juan", 10, "Mis ovejas oyen mi voz"),
        Triple("Romanos", 15, "Y el Dios de esperanza os llene"),
        Triple("Salmos", 37, "Encomienda a Jehová tu camino"),
        Triple("Isaías", 40, "Los que esperan a Jehová"),
        Triple("Mateo", 5, "Bienaventurados los que lloran"),
        Triple("2 Corintios", 12, "Bástate mi gracia"),
        Triple("Salmos", 103, "Bendice, alma mía, a Jehová"),
        Triple("Filipenses", 1, "Estando persuadido de esto"),
        Triple("Salmos", 139, "Oh Jehová, tú me has examinado"),
        Triple("Proverbios", 3, "Fíate de Jehová"),
        Triple("Hebreos", 11, "Es, pues, la fe"),
        Triple("Apocalipsis", 21, "Enjugará Dios toda lágrima"),
        Triple("Salmos", 150, "Todo lo que respira alabe a JAH")
    )

    var isPlanCompleted by mutableStateOf(false)
        private set

    var currentPlanDay by mutableIntStateOf(0)
        private set

    val currentPlanEntry: Triple<String, Int, String>?
        get() = if (isPlanCompleted) null else readingPlanPaz.getOrNull(currentPlanDay)

    fun advancePlan(): Boolean {
        if (!requireAccount("Inicia sesión con tu correo para guardar tu progreso del plan de lectura.")) return false
        val email = currentUserEmail ?: return false
        if (isPlanCompleted) return false
        if (currentPlanDay < readingPlanPaz.lastIndex) {
            currentPlanDay++
            prefs.edit()
                .putInt(accountKey(email, PREF_PLAN_DAY), currentPlanDay)
                .putBoolean(accountKey(email, PREF_PLAN_COMPLETED), false)
                .apply()
        } else {
            isPlanCompleted = true
            prefs.edit()
                .putInt(accountKey(email, PREF_PLAN_DAY), readingPlanPaz.lastIndex)
                .putBoolean(accountKey(email, PREF_PLAN_COMPLETED), true)
                .apply()
        }
        scheduleLocalBackupSnapshot()
        return true
    }

    fun resetPlan() {
        if (!requireAccount("Inicia sesión con tu correo para reiniciar tu plan de lectura.")) return
        val email = currentUserEmail ?: return
        currentPlanDay = 0
        isPlanCompleted = false
        prefs.edit()
            .putInt(accountKey(email, PREF_PLAN_DAY), 0)
            .putBoolean(accountKey(email, PREF_PLAN_COMPLETED), false)
            .apply()
        scheduleLocalBackupSnapshot()
    }

    fun goToCurrentPlanDay() {
        val entry = currentPlanEntry ?: return
        val (bookName, chapter, _) = entry
        val book = BibleData.books.firstOrNull { it.name == bookName }
        if (book != null) {
            selectBookAndChapter(book, chapter)
        }
    }

    // --- Advanced Search State ---
    var searchQuery by mutableStateOf("")
    var selectedSearchScope by mutableStateOf("Toda la Biblia") // Toda la Biblia, Antiguo Testamento, Nuevo Testamento, Libro Actual
    var searchMatches by mutableStateOf<List<SearchResult>>(emptyList())
    var searchFailedBooks by mutableStateOf<List<String>>(emptyList())
        private set
    var isSearching by mutableStateOf(false)

    private var searchJob: Job? = null
    private var latestSearchRequestId: Long = 0L

    fun performSearch(
        queryOverride: String = searchQuery,
        scopeOverride: String = selectedSearchScope
    ) {
        val requestId = ++latestSearchRequestId
        searchJob?.cancel()
        searchJob = null

        val normalizedQuery = queryOverride.trim()
        if (normalizedQuery.length < 2) {
            searchMatches = emptyList()
            searchFailedBooks = emptyList()
            isSearching = false
            return
        }

        val request = SearchRequest(
            id = requestId,
            query = normalizedQuery,
            scope = scopeOverride,
            currentBookName = selectedBook.name
        )

        isSearching = true
        searchFailedBooks = emptyList()
        searchJob = viewModelScope.launch {
            try {
                val result = executeSearchDetailed(request)
                if (request.id == latestSearchRequestId) {
                    searchMatches = result.matches
                    searchFailedBooks = result.failedBooks
                    isSearching = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                if (request.id == latestSearchRequestId) {
                    searchMatches = emptyList()
                    searchFailedBooks = emptyList()
                    isSearching = false
                }
            }
        }
    }
    
    // --- Bible Selector State ---
    var isNewTestamentSelected by mutableStateOf(false)

    // --- UI Active Screen Routing (Saves state perfectly) ---
    // Screens: "inicio", "biblia", "notas", "perfil", "lectura", "buscar", "creditos"
    var activeScreen by mutableStateOf("inicio")
    var previousScreenStack = mutableListOf<String>()

    // --- Verse of the Day ---
    internal fun computeVerseDaySeed(nowMillis: Long = clock()): Int {
        val colombiaZone = java.util.TimeZone.getTimeZone(COLOMBIA_TIMEZONE_ID)
        val calendar = java.util.Calendar.getInstance(colombiaZone).apply {
            timeInMillis = nowMillis
        }
        if (calendar.get(java.util.Calendar.HOUR_OF_DAY) < VERSE_ROLLOVER_HOUR) {
            calendar.add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        return calendar.get(java.util.Calendar.YEAR) * 1000 + calendar.get(java.util.Calendar.DAY_OF_YEAR)
    }

    fun millisUntilNextVerseRollover(): Long {
        val now = clock()
        val colombiaZone = java.util.TimeZone.getTimeZone(COLOMBIA_TIMEZONE_ID)
        val next = java.util.Calendar.getInstance(colombiaZone).apply {
            timeInMillis = now
            if (get(java.util.Calendar.HOUR_OF_DAY) >= VERSE_ROLLOVER_HOUR) {
                add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            set(java.util.Calendar.HOUR_OF_DAY, VERSE_ROLLOVER_HOUR)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        // +500ms buffer so waking up is strictly past the rollover boundary
        return (next.timeInMillis - now + 500L).coerceAtLeast(1_000L)
    }

    var currentVerseDaySeed by mutableIntStateOf(computeVerseDaySeed(clock()))
        private set

    val verseOfTheDay: Triple<String, String, String> by derivedStateOf {
        val random = java.util.Random(currentVerseDaySeed.toLong())
        val index = random.nextInt(BibleData.inspirationalVerses.size)
        BibleData.inspirationalVerses[index]
    }

    fun refreshVerseOfTheDay() {
        val updatedSeed = computeVerseDaySeed(clock())
        if (currentVerseDaySeed != updatedSeed) {
            currentVerseDaySeed = updatedSeed
        }
    }

    init {
        val savedEmail = activeAccountEmailFlow.value
        loadAccountPreferences(savedEmail)
        if (!savedEmail.isNullOrBlank()) {
            viewModelScope.launch {
                val existing = withContext(ioDispatcher) { repository.getAccountByEmail(savedEmail) }
                currentAccount = existing ?: UserAccount(
                    email = savedEmail,
                    displayName = savedEmail.substringBefore("@"),
                    authProvider = "email",
                    passwordHash = null,
                    createdAt = clock(),
                    lastLoginAt = clock()
                ).also { fallback ->
                    withContext(ioDispatcher) { repository.insertAccount(fallback) }
                }
            }
        }
    }

    private fun hasLegacyPreferences() =
        !prefs.getBoolean(PREF_LEGACY_MIGRATED, false) &&
            listOf("font_size", "theme_name", "font_family", "is_bold", "recent_readings",
                PREF_PLAN_DAY, PREF_PLAN_COMPLETED).any { prefs.contains(it) }

    private fun migratePreferences(normalized: String) {
        if (hasLegacyPreferences()) {
            val editor = prefs.edit()
            if (prefs.contains("font_size")) editor.putFloat(accountKey(normalized, "font_size"), prefs.getFloat("font_size", 20f))
            if (prefs.contains("theme_name")) editor.putString(accountKey(normalized, "theme_name"), prefs.getString("theme_name", "pergamino"))
            if (prefs.contains("font_family")) editor.putString(accountKey(normalized, "font_family"), prefs.getString("font_family", "Serif"))
            if (prefs.contains("is_bold")) editor.putBoolean(accountKey(normalized, "is_bold"), prefs.getBoolean("is_bold", false))
            if (prefs.contains("recent_readings")) editor.putString(accountKey(normalized, "recent_readings"), prefs.getString("recent_readings", "[]"))
            if (prefs.contains(PREF_PLAN_DAY)) editor.putInt(accountKey(normalized, PREF_PLAN_DAY), prefs.getInt(PREF_PLAN_DAY, 0))
            if (prefs.contains(PREF_PLAN_COMPLETED)) editor.putBoolean(accountKey(normalized, PREF_PLAN_COMPLETED), prefs.getBoolean(PREF_PLAN_COMPLETED, false))
            editor.putBoolean(PREF_LEGACY_MIGRATED, true).apply()
        }
    }

    private fun loadAccountPreferences(email: String?) {
        if (email.isNullOrBlank()) {
            _readerFontSizeSp = 20f
            _readerThemeName = "pergamino"
            _readerFontFamilyName = "Serif"
            _readerIsBold = false
            recentReadings = emptyList()
            currentPlanDay = 0
            isPlanCompleted = false
            lastAutoBackupTimestamp = null
            lastZipExportTimestamp = null
            lastAutoBackupError = null
            lastZipExportError = null
            return
        }

        val normalized = AccountBackupManager.normalizeEmail(email)


        _readerFontSizeSp = prefs.getFloat(accountKey(normalized, "font_size"), 20f)
        _readerThemeName = prefs.getString(accountKey(normalized, "theme_name"), "pergamino") ?: "pergamino"
        _readerFontFamilyName = prefs.getString(accountKey(normalized, "font_family"), "Serif") ?: "Serif"
        _readerIsBold = prefs.getBoolean(accountKey(normalized, "is_bold"), false)
        recentReadings = parseRecentReadingsJson(prefs.getString(accountKey(normalized, "recent_readings"), "[]") ?: "[]")

        val rawPlanDay = prefs.getInt(accountKey(normalized, PREF_PLAN_DAY), 0)
        isPlanCompleted = prefs.getBoolean(accountKey(normalized, PREF_PLAN_COMPLETED), false) || rawPlanDay >= readingPlanPaz.size
        currentPlanDay = rawPlanDay.coerceIn(0, readingPlanPaz.lastIndex)

        val savedAutoBackupTime = prefs.getLong(accountKey(normalized, "last_auto_backup_at"), -1L)
        val legacyBackupTime = prefs.getLong(accountKey(normalized, "last_backup_at"), -1L)
        lastAutoBackupTimestamp = when {
            savedAutoBackupTime > 0L -> savedAutoBackupTime
            legacyBackupTime > 0L -> legacyBackupTime
            else -> null
        }

        val savedZipExportTime = prefs.getLong(accountKey(normalized, "last_zip_export_at"), -1L)
        lastZipExportTimestamp = if (savedZipExportTime > 0L) savedZipExportTime else null
        lastAutoBackupError = prefs.getString(accountKey(normalized, "last_auto_backup_error"), null)
        lastZipExportError = prefs.getString(accountKey(normalized, "last_zip_export_error"), null)
    }

    fun registerWithEmail(email: String, password: String, displayName: String) {
        val normalized = AccountBackupManager.normalizeEmail(email)
        if (!AccountBackupManager.isValidEmail(normalized)) {
            authErrorMessage = "Ingresa un correo electrónico válido."
            return
        }
        if (password.length < 6) {
            authErrorMessage = "La contraseña debe tener al menos 6 caracteres."
            return
        }

        isAuthBusy = true
        authErrorMessage = null
        viewModelScope.launch {
            try {
                val existing = withContext(ioDispatcher) { repository.getAccountByEmail(normalized) }
                if (existing != null) {
                    authErrorMessage = "Ya existe una cuenta con ese correo. Inicia sesión."
                    return@launch
                }
                val hash = withContext(ioDispatcher) { PasswordHasher.hashPassword(password) }
                val now = clock()
                val finalName = displayName.trim().ifBlank { normalized.substringBefore("@") }
                val account = UserAccount(
                    email = normalized,
                    displayName = finalName,
                    authProvider = "email",
                    passwordHash = hash,
                    createdAt = now,
                    lastLoginAt = now
                )
                withContext(ioDispatcher) { repository.insertAccount(account) }
                claimLegacyDataAndActivate(account)
                dismissAuthDialog()
            } finally {
                isAuthBusy = false
            }
        }
    }

    fun signInWithEmail(email: String, password: String) {
        val normalized = AccountBackupManager.normalizeEmail(email)
        if (!AccountBackupManager.isValidEmail(normalized)) {
            authErrorMessage = "Ingresa un correo electrónico válido."
            return
        }
        if (password.isEmpty()) {
            authErrorMessage = "Ingresa tu contraseña."
            return
        }

        isAuthBusy = true
        authErrorMessage = null
        viewModelScope.launch {
            try {
                val existing = withContext(ioDispatcher) { repository.getAccountByEmail(normalized) }
                if (existing == null) {
                    authErrorMessage = "No existe una cuenta registrada con ese correo."
                    return@launch
                }
                if (existing.authProvider == "google" && existing.passwordHash == null) {
                    authErrorMessage = "Esta cuenta fue creada con Google. Usa «Continuar con Google»."
                    return@launch
                }
                val storedHash = existing.passwordHash
                val valid = storedHash != null && withContext(ioDispatcher) {
                    PasswordHasher.verifyPassword(password, storedHash)
                }
                if (!valid) {
                    authErrorMessage = "Contraseña incorrecta."
                    return@launch
                }
                val updated = existing.copy(lastLoginAt = clock())
                withContext(ioDispatcher) { repository.updateAccount(updated) }
                claimLegacyDataAndActivate(updated)
                dismissAuthDialog()
            } finally {
                isAuthBusy = false
            }
        }
    }

    fun signInWithGoogleEmail(email: String, displayName: String? = null) {
        val normalized = AccountBackupManager.normalizeEmail(email)
        if (!AccountBackupManager.isValidEmail(normalized)) {
            authErrorMessage = "No se pudo obtener un correo electrónico válido de Google."
            return
        }

        isAuthBusy = true
        authErrorMessage = null
        viewModelScope.launch {
            try {
                val now = clock()
                val existing = withContext(ioDispatcher) { repository.getAccountByEmail(normalized) }
                val account = if (existing != null) {
                    existing.copy(lastLoginAt = now).also {
                        withContext(ioDispatcher) { repository.updateAccount(it) }
                    }
                } else {
                    val resolvedName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: normalized.substringBefore("@")
                    UserAccount(
                        email = normalized,
                        displayName = resolvedName,
                        authProvider = "google",
                        passwordHash = null,
                        createdAt = now,
                        lastLoginAt = now
                    ).also {
                        withContext(ioDispatcher) { repository.insertAccount(it) }
                    }
                }
                claimLegacyDataAndActivate(account)
                dismissAuthDialog()
            } finally {
                isAuthBusy = false
            }
        }
    }

    private suspend fun claimLegacyDataAndActivate(account: UserAccount) {
        prefs.edit().putString(PREF_ACTIVE_EMAIL, account.email).apply()
        currentAccount = account
        activeAccountEmailFlow.value = account.email
        loadAccountPreferences(account.email)

        val counts = withContext(ioDispatcher) { repository.getLegacyDataCounts() }
        if (counts.total > 0 || hasLegacyPreferences()) {
            pendingLegacyMigration = LegacyDataMigrationPrompt(
                targetEmail = account.email,
                includesPreferences = hasLegacyPreferences(),
                notesCount = counts.notesCount,
                voiceNotesCount = counts.voiceNotesCount,
                quotesCount = counts.quotesCount
            )
        } else {
            pendingLegacyMigration = null
        }

        scheduleLocalBackupSnapshot()
    }

    fun confirmLegacyDataMigration() {
        val prompt = pendingLegacyMigration ?: return
        if (currentUserEmail != prompt.targetEmail) return
        pendingLegacyMigration = null
        viewModelScope.launch {
            withContext(ioDispatcher) {
                repository.claimLegacyData(prompt.targetEmail)
            }
            if (prompt.includesPreferences) migratePreferences(prompt.targetEmail)
            if (currentUserEmail != prompt.targetEmail) return@launch
            loadAccountPreferences(prompt.targetEmail)
            backupStatusMessage = "Datos previos asignados a ${prompt.targetEmail}."
            scheduleLocalBackupSnapshot()
        }
    }

    fun deferLegacyDataMigration() {
        pendingLegacyMigration = null
    }

    fun signOut() {
        if (activePlayingNoteId != null) {
            audioRecorderPlayer.stopPlaying()
            activePlayingNoteId = null
        }
        backupJob?.cancel()
        cancelPendingBackupRestore()
        pendingLegacyMigration = null
        prefs.edit().remove(PREF_ACTIVE_EMAIL).apply()
        currentAccount = null
        activeAccountEmailFlow.value = null
        loadAccountPreferences(null)
    }

    fun navigateTo(screen: String) {
        if (activeScreen != screen) {
            previousScreenStack.add(activeScreen)
            if (previousScreenStack.size > 15) {
                previousScreenStack.removeAt(0)
            }
            activeScreen = screen
        }
    }

    fun navigateBack() {
        if (previousScreenStack.isNotEmpty()) {
            activeScreen = previousScreenStack.removeAt(previousScreenStack.size - 1)
        } else {
            activeScreen = "inicio"
        }
    }

    // --- Bible Reading Navigation Helpers ---
    fun selectBookAndChapter(book: BibleBook, chapter: Int, verse: Int? = null) {
        selectedBook = book
        selectedChapter = chapter.coerceIn(1, book.chapters)
        selectedVerse = verse
        updateRecentReading(book, selectedChapter)
        navigateTo("lectura")
    }

    fun navigateNextChapter() {
        selectedVerse = null
        val nextCh = selectedChapter + 1
        if (nextCh <= selectedBook.chapters) {
            selectedChapter = nextCh
        } else {
            // Next book
            val currentIndex = BibleData.books.indexOf(selectedBook)
            if (currentIndex != -1 && currentIndex + 1 < BibleData.books.size) {
                selectedBook = BibleData.books[currentIndex + 1]
                selectedChapter = 1
            }
        }
        updateRecentReading(selectedBook, selectedChapter)
    }

    fun navigatePrevChapter() {
        selectedVerse = null
        val prevCh = selectedChapter - 1
        if (prevCh >= 1) {
            selectedChapter = prevCh
        } else {
            // Previous book
            val currentIndex = BibleData.books.indexOf(selectedBook)
            if (currentIndex > 0) {
                selectedBook = BibleData.books[currentIndex - 1]
                selectedChapter = selectedBook.chapters
            }
        }
        updateRecentReading(selectedBook, selectedChapter)
    }

    // --- Audio Operations ---
    fun startRecordingVoice() {
        if (!requireAccount("Inicia sesión con tu correo para grabar y guardar notas de voz.")) return
        if (isRecording) return
        val path = audioRecorderPlayer.startRecording()
        if (path != null) {
            currentRecordedPath = path
            isRecording = true
            isPaused = false
        }
    }

    fun pauseRecordingVoice() {
        if (isRecording && !isPaused) {
            audioRecorderPlayer.pauseRecording()
            isPaused = true
        }
    }

    fun resumeRecordingVoice() {
        if (isRecording && isPaused) {
            audioRecorderPlayer.resumeRecording()
            isPaused = false
        }
    }

    fun stopRecordingVoiceAndSave(title: String) {
        if (!isRecording) return
        isRecording = false
        isPaused = false
        val duration = audioRecorderPlayer.stopRecording()
        val path = currentRecordedPath
        val email = currentUserEmail
        if (path != null && !email.isNullOrBlank()) {
            viewModelScope.launch {
                val finalTitle = title.ifBlank { "Reflexión del ${getCurrentDateString()}" }
                val fileSha256 = withContext(ioDispatcher) {
                    val file = File(path)
                    if (file.isFile && file.length() > 0L) {
                        runCatching { AccountBackupManager.sha256Hex(file) }.getOrDefault("")
                    } else ""
                }
                repository.insertVoiceNote(
                    VoiceNote(
                        title = finalTitle,
                        filePath = path,
                        durationSecs = duration,
                        timestamp = clock(),
                        ownerEmail = email,
                        audioSha256 = fileSha256
                    )
                )
                scheduleLocalBackupSnapshot()
            }
        }
        currentRecordedPath = null
    }

    fun playVoiceNote(note: VoiceNote) {
        if (activePlayingNoteId == note.id) {
            audioRecorderPlayer.stopPlaying()
            activePlayingNoteId = null
        } else {
            val file = java.io.File(note.filePath)
            if (!file.exists()) {
                activePlayingNoteId = null
                return
            }
            activePlayingNoteId = note.id
            audioRecorderPlayer.startPlaying(note.filePath) {
                activePlayingNoteId = null
            }
        }
    }

    fun isVoiceNotePlaying(note: VoiceNote): Boolean {
        return activePlayingNoteId == note.id
    }

    // --- OCR/Text Note Operations ---
    fun saveUserNote(id: Int = 0, title: String, content: String, linkedScripture: String? = null) {
        if (!requireAccount("Inicia sesión con tu correo para guardar notas de texto.")) return
        val email = currentUserEmail ?: return
        viewModelScope.launch {
            val noteTitle = title.ifBlank { "Reflexión Bíblica" }
            repository.insertUserNote(
                UserNote(
                    id = id,
                    title = noteTitle,
                    content = content,
                    linkedScripture = linkedScripture,
                    timestamp = clock(),
                    ownerEmail = email
                )
            )
            scheduleLocalBackupSnapshot()
        }
    }

    fun deleteUserNote(note: UserNote) {
        viewModelScope.launch {
            repository.deleteUserNote(note)
            scheduleLocalBackupSnapshot()
        }
    }

    var voiceNoteDeleteError by mutableStateOf<VoiceNoteDeleteError?>(null)
        private set

    fun dismissVoiceNoteDeleteError() {
        voiceNoteDeleteError = null
    }

    fun deleteVoiceNote(voiceNote: VoiceNote) {
        viewModelScope.launch {
            if (activePlayingNoteId == voiceNote.id) {
                audioRecorderPlayer.stopPlaying()
                activePlayingNoteId = null
            }

            val deletedFromDisk = withContext(ioDispatcher) {
                try {
                    val otherRefs = repository.countOtherVoiceNotesUsingFile(voiceNote.filePath, voiceNote.id)
                    if (otherRefs > 0) {
                        // Another voice note still references this file; only remove the DB row.
                        true
                    } else {
                        val file = File(voiceNote.filePath)
                        if (!fileExistsChecker(file)) {
                            true
                        } else {
                            fileDeleter(file)
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    false
                }
            }

            if (deletedFromDisk) {
                repository.deleteVoiceNote(voiceNote)
                if (voiceNoteDeleteError?.voiceNote?.id == voiceNote.id) {
                    voiceNoteDeleteError = null
                }
                scheduleLocalBackupSnapshot()
            } else {
                voiceNoteDeleteError = VoiceNoteDeleteError(
                    voiceNote = voiceNote,
                    message = "No se pudo eliminar el archivo de audio de \"${voiceNote.title}\". La nota se conservó para que puedas intentarlo de nuevo."
                )
            }
        }
    }

    // --- Saved Quotes / Devotion Verse Operations ---
    fun toggleSaveQuote(bookName: String, chapter: Int, verseRange: String, text: String) {
        if (!requireAccount("Inicia sesión con tu correo para guardar versículos destacados.")) return
        val email = currentUserEmail ?: return
        viewModelScope.launch {
            val isSaved = repository.isQuoteSaved(email, bookName, chapter, verseRange)
            if (isSaved) {
                repository.deleteQuoteByReference(email, bookName, chapter, verseRange)
            } else {
                repository.insertSavedQuote(
                    SavedQuote(
                        bookName = bookName,
                        chapter = chapter,
                        verseRange = verseRange,
                        text = text,
                        timestamp = clock(),
                        ownerEmail = email
                    )
                )
            }
            scheduleLocalBackupSnapshot()
        }
    }

    // Expose bookmark checking
    private val _savedStates = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val savedStates = _savedStates.asStateFlow()

    fun checkVerseSavedStatus(bookName: String, chapter: Int, verseRange: String) {
        val email = currentUserEmail
        if (email.isNullOrBlank()) {
            val key = "$bookName|$chapter|$verseRange"
            _savedStates.value = _savedStates.value.toMutableMap().apply { put(key, false) }
            return
        }
        viewModelScope.launch {
            val isSaved = repository.isQuoteSaved(email, bookName, chapter, verseRange)
            val key = "$bookName|$chapter|$verseRange"
            val currentMap = _savedStates.value.toMutableMap()
            currentMap[key] = isSaved
            _savedStates.value = currentMap
        }
    }

    fun deleteSavedQuote(quote: SavedQuote) {
        viewModelScope.launch {
            repository.deleteSavedQuote(quote)
            scheduleLocalBackupSnapshot()
        }
    }

    // --- Account Backup & Restore ---
    private data class BuiltBackupPayload(
        val payload: AccountBackupPayload,
        val audioFiles: List<Pair<String, File>>,
        val missingAudioTitles: List<String>,
        val hashMismatchAudioTitles: List<String>,
        val hashMismatchAudioCount: Int
    )

    private suspend fun buildAccountBackupPayload(
        email: String,
        includeOnlyExistingAudios: Boolean = false
    ): BuiltBackupPayload {
        val account = withContext(ioDispatcher) { repository.getAccountByEmail(email) }
        val notes = withContext(ioDispatcher) { repository.getUserNotesListForOwner(email) }
        val voices = withContext(ioDispatcher) { repository.getVoiceNotesListForOwner(email) }
        val quotes = withContext(ioDispatcher) { repository.getSavedQuotesListForOwner(email) }
        val missingAudioTitles = mutableListOf<String>()
        val hashMismatchAudioTitles = mutableListOf<String>()
        var hashMismatchAudioCount = 0
        val audioFiles = mutableListOf<Pair<String, File>>()
        val voiceEntries = mutableListOf<VoiceNoteBackupEntry>()

        if (includeOnlyExistingAudios) {
            for (voice in voices) {
                val file = File(voice.filePath)
                if (!fileExistsChecker(file) || !file.isFile || file.length() == 0L) {
                    missingAudioTitles.add(voice.title)
                    continue
                }
                val actualHash = withContext(ioDispatcher) {
                    runCatching { AccountBackupManager.sha256Hex(file) }.getOrNull()
                }
                if (actualHash == null) {
                    missingAudioTitles.add(voice.title)
                    continue
                }
                val storedHash = voice.audioSha256.trim().lowercase().ifBlank { null }
                if (storedHash != null && storedHash != actualHash) {
                    hashMismatchAudioCount++
                    hashMismatchAudioTitles.add(voice.title)
                    continue
                }
                voiceEntries.add(
                    VoiceNoteBackupEntry(
                        title = voice.title,
                        audioEntryName = file.name,
                        durationSecs = voice.durationSecs,
                        timestamp = voice.timestamp,
                        audioSha256 = actualHash
                    )
                )
                audioFiles.add(file.name to file)
            }
        } else {
            for (voice in voices) {
                val file = File(voice.filePath)
                val storedHash = voice.audioSha256.trim().lowercase().ifBlank { null }
                val resolvedHash = storedHash ?: withContext(ioDispatcher) {
                    if (file.isFile && file.length() > 0L) {
                        runCatching { AccountBackupManager.sha256Hex(file) }.getOrDefault("")
                    } else ""
                }.ifBlank { null }
                voiceEntries.add(
                    VoiceNoteBackupEntry(
                        title = voice.title,
                        audioEntryName = file.name,
                        durationSecs = voice.durationSecs,
                        timestamp = voice.timestamp,
                        audioSha256 = resolvedHash
                    )
                )
            }
        }

        val now = clock()
        val payload = AccountBackupPayload(
            schemaVersion = AccountBackupManager.SUPPORTED_SCHEMA_VERSION,
            exportedAt = now,
            email = email,
            displayName = account?.displayName ?: currentAccount?.displayName ?: email.substringBefore("@"),
            authProvider = account?.authProvider ?: currentAccount?.authProvider ?: "email",
            settings = AccountSettingsSnapshot(
                readerFontSizeSp = _readerFontSizeSp,
                readerThemeName = _readerThemeName,
                readerFontFamilyName = _readerFontFamilyName,
                readerIsBold = _readerIsBold,
                currentPlanDay = currentPlanDay,
                isPlanCompleted = isPlanCompleted,
                recentReadings = recentReadings.map { RecentReadingSnapshot(it.bookName, it.chapter, it.timestamp) }
            ),
            userNotes = notes,
            savedQuotes = quotes,
            voiceNotes = voiceEntries
        )
        return BuiltBackupPayload(
            payload = payload,
            audioFiles = audioFiles,
            missingAudioTitles = missingAudioTitles,
            hashMismatchAudioTitles = hashMismatchAudioTitles.distinct(),
            hashMismatchAudioCount = hashMismatchAudioCount
        )
    }

    fun scheduleLocalBackupSnapshot() {
        val email = currentUserEmail ?: return
        backupJob?.cancel()
        backupJob = viewModelScope.launch {
            try {
                val built = buildAccountBackupPayload(email, includeOnlyExistingAudios = false)
                withContext(ioDispatcher) {
                    AccountBackupManager.writeLocalSnapshot(storageFilesDir, built.payload)
                }
                lastAutoBackupTimestamp = built.payload.exportedAt
                lastAutoBackupError = null
                prefs.edit()
                    .putLong(accountKey(email, "last_auto_backup_at"), built.payload.exportedAt)
                    .remove(accountKey(email, "last_auto_backup_error"))
                    .apply()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                val errMsg = e.message ?: "Error desconocido"
                lastAutoBackupError = errMsg
                prefs.edit().putString(accountKey(email, "last_auto_backup_error"), errMsg).apply()
            }
        }
    }

    suspend fun exportAccountBackupDetailedToStream(outputStream: OutputStream): BackupExportSummary {
        val email = currentUserEmail
            ?: throw IllegalStateException("Debes iniciar sesión para exportar un respaldo.")
        val built = buildAccountBackupPayload(email, includeOnlyExistingAudios = true)
        val exportedAudios = withContext(ioDispatcher) {
            AccountBackupManager.exportBackupZip(outputStream, built.payload, built.audioFiles)
        }
        lastZipExportTimestamp = built.payload.exportedAt
        lastZipExportError = null
        prefs.edit()
            .putLong(accountKey(email, "last_zip_export_at"), built.payload.exportedAt)
            .remove(accountKey(email, "last_zip_export_error"))
            .apply()
        return BackupExportSummary(
            exportedAudios = exportedAudios,
            missingAudioTitles = built.missingAudioTitles,
            hashMismatchAudioTitles = built.hashMismatchAudioTitles,
            hashMismatchAudioCount = built.hashMismatchAudioCount
        )
    }

    suspend fun exportAccountBackupToStream(outputStream: OutputStream): Int {
        return exportAccountBackupDetailedToStream(outputStream).exportedAudios
    }

    fun exportAccountBackupToUri(uri: Uri) {
        if (!requireAccount("Inicia sesión con tu correo para exportar un respaldo.")) return
        val email = currentUserEmail ?: return
        isBackupBusy = true
        viewModelScope.launch {
            try {
                val summary = withContext(ioDispatcher) {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("No se pudo abrir el archivo de destino.")
                    out.use { exportAccountBackupDetailedToStream(it) }
                }
                val warningParts = buildList {
                    if (summary.missingAudioTitles.isNotEmpty()) {
                        add("faltan ${summary.missingAudioTitles.size} (${summary.missingAudioTitles.joinToString(", ")})")
                    }
                    if (summary.hashMismatchAudioCount > 0) {
                        add("${summary.hashMismatchAudioCount} audios alterados omitidos (${summary.hashMismatchAudioTitles.joinToString(", ")})")
                    }
                }
                backupStatusMessage = if (warningParts.isEmpty()) {
                    "Respaldo ZIP exportado con éxito (${summary.exportedAudios} audios incluidos)."
                } else {
                    "Respaldo ZIP exportado con avisos: ${summary.exportedAudios} audios incluidos; ${warningParts.joinToString("; ")}."
                }
            } catch (e: Exception) {
                e.printStackTrace()
                val errMsg = e.message ?: "desconocido"
                lastZipExportError = errMsg
                prefs.edit().putString(accountKey(email, "last_zip_export_error"), errMsg).apply()
                backupStatusMessage = "Error al exportar respaldo: $errMsg"
            } finally {
                isBackupBusy = false
            }
        }
    }

    private data class AudioOperation(
        val entry: VoiceNoteBackupEntry,
        val file: File,
        val repairId: Int?,
        val contentSha256: String
    )
    private data class RestorePlan(
        val notes: List<UserNote>,
        val quotes: List<SavedQuote>,
        val audio: List<AudioOperation>,
        val skipped: Int,
        val invalidAudioTitles: List<String>,
        val invalidAudioCount: Int,
        val hashMismatchAudioTitles: List<String> = emptyList(),
        val hashMismatchAudioCount: Int = hashMismatchAudioTitles.size
    )

    private fun hasAudioTrack(file: File): Boolean = audioFileValidator(file)

    private suspend fun planRestore(email: String, staged: StagedBackup) = withContext(ioDispatcher) {
        val payload = staged.payload
        fun noteKey(n: UserNote) = n.copy(id = 0, ownerEmail = email)
        val noteKeys = repository.getUserNotesListForOwner(email).map(::noteKey).toMutableSet()
        val notes = payload.userNotes.map(::noteKey).filter { noteKeys.add(it) }
        val quoteKeys = repository.getSavedQuotesListForOwner(email)
            .map { Triple(it.bookName, it.chapter, it.verseRange) }.toMutableSet()
        val quotes = payload.savedQuotes.filter { quoteKeys.add(Triple(it.bookName, it.chapter, it.verseRange)) }
            .map { it.copy(id = 0, ownerEmail = email) }

        val existingByKey = repository.getVoiceNotesListForOwner(email)
            .groupBy { Triple(it.title, it.durationSecs, it.timestamp) }

        // Track valid content hashes already present in DB or already planned in this ZIP.
        val knownValidHashesByKey = mutableMapOf<Triple<String, Int, Long>, MutableSet<String>>()
        val brokenNotesByKey = mutableMapOf<Triple<String, Int, Long>, MutableList<VoiceNote>>()
        for ((key, list) in existingByKey) {
            for (note in list) {
                val local = File(note.filePath)
                if (local.isFile && local.length() > 0L && hasAudioTrack(local)) {
                    val localHash = AccountBackupManager.sha256Hex(local)
                    knownValidHashesByKey.getOrPut(key) { mutableSetOf() }.add(localHash)
                } else {
                    brokenNotesByKey.getOrPut(key) { mutableListOf() }.add(note)
                }
            }
        }

        val audio = mutableListOf<AudioOperation>()
        val invalidAudioTitles = mutableListOf<String>()
        var invalidAudioCount = 0
        val hashMismatchAudioTitles = mutableListOf<String>()
        var hashMismatchAudioCount = 0
        var skipped = payload.userNotes.size - notes.size + payload.savedQuotes.size - quotes.size

        for (voice in payload.voiceNotes) {
            val file = staged.stagedAudioFilesByEntryName[voice.audioEntryName] ?: continue
            if (!file.isFile || file.length() == 0L) continue

            val incomingHash = AccountBackupManager.sha256Hex(file)
            val declaredHash = voice.audioSha256?.trim()?.lowercase()?.ifBlank { null }
            if (declaredHash != null && declaredHash != incomingHash) {
                hashMismatchAudioCount++
                hashMismatchAudioTitles.add(voice.title)
                continue
            }

            // M1: Reject non-audio/corrupt files before counting, repairing, or copying.
            // Count every omitted corrupt entry (not deduplicated by title).
            if (!hasAudioTrack(file)) {
                invalidAudioCount++
                invalidAudioTitles.add(voice.title)
                continue
            }

            val key = Triple(voice.title, voice.durationSecs, voice.timestamp)
            val knownHashes = knownValidHashesByKey.getOrPut(key) { mutableSetOf() }

            // A2: Only skip when BOTH metadata key AND audio content hash match.
            if (incomingHash in knownHashes) {
                skipped++
                continue
            }

            // v5 Alta: Only automatically repair a missing/broken note when its stored SHA-256
            // proves it is the EXACT same recording. Never hijack a missing note with a different audio.
            val repairCandidates = brokenNotesByKey[key]
            val matchedIndex = repairCandidates?.indexOfFirst {
                it.audioSha256.isNotEmpty() && it.audioSha256.equals(incomingHash, ignoreCase = true)
            } ?: -1
            val repairTarget = if (matchedIndex >= 0) repairCandidates?.removeAt(matchedIndex) else null

            knownHashes.add(incomingHash)
            audio.add(AudioOperation(voice, file, repairTarget?.id, incomingHash))
        }

        RestorePlan(
            notes = notes,
            quotes = quotes,
            audio = audio,
            skipped = skipped,
            invalidAudioTitles = invalidAudioTitles.distinct(),
            invalidAudioCount = invalidAudioCount,
            hashMismatchAudioTitles = hashMismatchAudioTitles.distinct(),
            hashMismatchAudioCount = hashMismatchAudioCount
        )
    }

    internal suspend fun buildRestorePreview(email: String, staged: StagedBackup): PendingBackupRestorePreview {
        val payload = staged.payload
        val plan = planRestore(email, staged)
        return PendingBackupRestorePreview(
            email = email,
            exportedAt = payload.exportedAt,
            newNotesCount = plan.notes.size,
            repairedCount = plan.audio.count { it.repairId != null },
            skippedCount = plan.skipped,
            newVoiceNotesCount = plan.audio.count { it.repairId == null },
            newQuotesCount = plan.quotes.size,
            missingAudioTitles = staged.missingAudioTitles,
            invalidAudioTitles = plan.invalidAudioTitles,
            invalidAudioCount = plan.invalidAudioCount,
            hashMismatchAudioTitles = plan.hashMismatchAudioTitles,
            hashMismatchAudioCount = plan.hashMismatchAudioCount,
            backupPlanDay = payload.settings.currentPlanDay.coerceIn(0, readingPlanPaz.lastIndex),
            currentPlanDay = currentPlanDay,
            backupPlanCompleted = payload.settings.isPlanCompleted,
            currentPlanCompleted = isPlanCompleted,
            backupThemeName = payload.settings.readerThemeName,
            backupFontSizeSp = payload.settings.readerFontSizeSp,
            stagedBackup = staged
        )
    }

    private suspend fun applyStagedBackup(
        email: String,
        staged: StagedBackup,
        applySettings: Boolean
    ): BackupRestoreSummary {
        val payload = staged.payload
        val plan = planRestore(email, staged)
        val notesToInsert = plan.notes
        val quotesToInsert = plan.quotes
        val perAccountDir = AccountBackupManager.accountAudioDir(storageFilesDir, email)
        val reservedPaths = withContext(ioDispatcher) {
            repository.getVoiceNotesListForOwner(email).map { it.filePath }.toMutableSet()
        }
        val createdAudioFiles = mutableListOf<File>()
        val voicesToInsert = mutableListOf<VoiceNote>()
        var audiosRestored = 0

        try {
            for ((voice, tempFile, repairId, contentSha256) in plan.audio) {
                // A1 & v5 Alta: Always assign an independent file path per voice note and never write
                // over a path already referenced by another (even currently missing) voice note row.
                val (destFile, wasCreated) = withContext(ioDispatcher) {
                    AccountBackupManager.copyAudioFileSafely(
                        tempFile = tempFile,
                        entryName = voice.audioEntryName,
                        targetDir = perAccountDir,
                        reuseIfContentMatches = false,
                        reservedPaths = reservedPaths
                    )
                }
                reservedPaths.add(destFile.absolutePath)
                if (wasCreated) {
                    createdAudioFiles.add(destFile)
                }
                audiosRestored++
                voicesToInsert.add(
                    VoiceNote(
                        id = repairId ?: 0,
                        title = voice.title,
                        filePath = destFile.absolutePath,
                        durationSecs = voice.durationSecs,
                        timestamp = voice.timestamp,
                        ownerEmail = email,
                        audioSha256 = contentSha256
                    )
                )
            }

            withContext(ioDispatcher) {
                repository.insertRestoredContent(
                    notes = notesToInsert,
                    quotes = quotesToInsert,
                    voiceNotes = voicesToInsert
                )
            }
        } catch (e: Exception) {
            createdAudioFiles.forEach { file ->
                try { file.delete() } catch (_: Exception) {}
            }
            throw e
        }

        // Apply settings strictly AFTER database transaction succeeds.
        if (applySettings) {
            val editor = prefs.edit()
            editor.putFloat(accountKey(email, "font_size"), payload.settings.readerFontSizeSp)
            editor.putString(accountKey(email, "theme_name"), payload.settings.readerThemeName)
            editor.putString(accountKey(email, "font_family"), payload.settings.readerFontFamilyName)
            editor.putBoolean(accountKey(email, "is_bold"), payload.settings.readerIsBold)
            editor.putInt(accountKey(email, PREF_PLAN_DAY), payload.settings.currentPlanDay.coerceIn(0, readingPlanPaz.lastIndex))
            editor.putBoolean(accountKey(email, PREF_PLAN_COMPLETED), payload.settings.isPlanCompleted)
            val restoredRecent = payload.settings.recentReadings.map {
                RecentReading(it.bookName, it.chapter, it.timestamp)
            }
            editor.putString(accountKey(email, "recent_readings"), serializeRecentReadings(restoredRecent))
            editor.apply()
            loadAccountPreferences(email)
        }

        scheduleLocalBackupSnapshot()

        return BackupRestoreSummary(
            notesRestored = notesToInsert.size,
            voiceNotesRestored = voicesToInsert.size,
            quotesRestored = quotesToInsert.size,
            audiosRestored = audiosRestored,
            exportedAt = payload.exportedAt,
            missingAudioTitles = staged.missingAudioTitles,
            repairedAudios = plan.audio.count { it.repairId != null },
            invalidAudioTitles = plan.invalidAudioTitles,
            invalidAudioCount = plan.invalidAudioCount,
            hashMismatchAudioTitles = plan.hashMismatchAudioTitles,
            hashMismatchAudioCount = plan.hashMismatchAudioCount
        )
    }

    suspend fun importAccountBackupFromStream(
        inputStream: InputStream,
        applySettings: Boolean = true,
        limits: BackupImportLimits = BackupImportLimits()
    ): BackupRestoreSummary {
        val email = currentUserEmail
            ?: throw IllegalStateException("Debes iniciar sesión para restaurar un respaldo.")
        val staged = withContext(ioDispatcher) {
            val ctx = currentCoroutineContext()
            AccountBackupManager.stageBackupZip(
                inputStream = inputStream,
                expectedEmail = email,
                audioRootDir = storageFilesDir,
                limits = limits,
                checkActive = { ctx.ensureActive() }
            )
        }
        try {
            return applyStagedBackup(email, staged, applySettings = applySettings)
        } finally {
            staged.cleanup()
        }
    }

    fun importAccountBackupFromUri(uri: Uri) {
        if (!requireAccount("Inicia sesión con tu correo para restaurar un respaldo.")) return
        val email = currentUserEmail ?: return
        isBackupBusy = true
        viewModelScope.launch {
            var staged: StagedBackup? = null
            try {
                staged = withContext(ioDispatcher) {
                    val ctx = currentCoroutineContext()
                    val input = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("No se pudo abrir el archivo de respaldo.")
                    input.use {
                        AccountBackupManager.stageBackupZip(
                            inputStream = it,
                            expectedEmail = email,
                            audioRootDir = storageFilesDir,
                            checkActive = { ctx.ensureActive() }
                        )
                    }
                }
                val preview = buildRestorePreview(email, staged)
                pendingBackupRestore?.stagedBackup?.cleanup()
                pendingBackupRestore = preview
                staged = null
            } catch (e: CancellationException) {
                staged?.cleanup()
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                staged?.cleanup()
                backupStatusMessage = "No se pudo abrir el respaldo: ${e.message ?: "archivo inválido"}"
            } finally {
                isBackupBusy = false
            }
        }
    }

    fun confirmPendingBackupRestore(applySettings: Boolean) {
        val preview = pendingBackupRestore ?: return
        pendingBackupRestore = null
        isBackupBusy = true
        viewModelScope.launch {
            try {
                val summary = applyStagedBackup(
                    email = preview.email,
                    staged = preview.stagedBackup,
                    applySettings = applySettings
                )
                val warningParts = buildList {
                    if (summary.missingAudioTitles.isNotEmpty()) {
                        add("faltan ${summary.missingAudioTitles.size} audios (${summary.missingAudioTitles.joinToString(", ")})")
                    }
                    if (summary.invalidAudioCount > 0) {
                        add("${summary.invalidAudioCount} archivos dañados omitidos (${summary.invalidAudioTitles.joinToString(", ")})")
                    }
                    if (summary.hashMismatchAudioCount > 0) {
                        add("${summary.hashMismatchAudioCount} audios con huella distinta omitidos (${summary.hashMismatchAudioTitles.joinToString(", ")})")
                    }
                }
                backupStatusMessage = if (warningParts.isEmpty()) {
                    "Respaldo restaurado: ${summary.notesRestored} notas, ${summary.voiceNotesRestored} audios (${summary.repairedAudios} reparados), ${summary.quotesRestored} citas."
                } else {
                    "Restauración parcial: ${summary.notesRestored} notas, ${summary.voiceNotesRestored} audios (${summary.repairedAudios} reparados), ${summary.quotesRestored} citas. Avisos: ${warningParts.joinToString("; ")}."
                }
            } catch (e: Exception) {
                e.printStackTrace()
                backupStatusMessage = "No se pudo restaurar el respaldo: ${e.message ?: "error inesperado"}"
            } finally {
                preview.stagedBackup.cleanup()
                isBackupBusy = false
            }
        }
    }

    fun cancelPendingBackupRestore() {
        val preview = pendingBackupRestore ?: return
        pendingBackupRestore = null
        preview.stagedBackup.cleanup()
    }

    override fun onCleared() {
        backupJob?.cancel()
        pendingBackupRestore?.stagedBackup?.cleanup()
        pendingBackupRestore = null
        super.onCleared()
    }

    // --- Search Logic & Advanced Queries ---
    suspend fun getSearchResults(): List<SearchResult> {
        val request = SearchRequest(
            id = latestSearchRequestId,
            query = searchQuery.trim(),
            scope = selectedSearchScope,
            currentBookName = selectedBook.name
        )
        return executeSearch(request)
    }

    internal suspend fun executeSearch(request: SearchRequest): List<SearchResult> {
        return executeSearchDetailed(request).matches
    }

    internal suspend fun executeSearchDetailed(request: SearchRequest): SearchExecutionResult = withContext(ioDispatcher) {
        val query = request.query.trim().lowercase()
        if (query.length < 2) return@withContext SearchExecutionResult(emptyList(), emptyList())

        val results = mutableListOf<SearchResult>()
        val failedBooks = mutableListOf<String>()

        for (book in BibleData.books) {
            currentCoroutineContext().ensureActive()

            when (request.scope) {
                "Antiguo Testamento" -> if (book.isNewTestament) continue
                "Nuevo Testamento" -> if (!book.isNewTestament) continue
                "Libro Actual" -> if (book.name != request.currentBookName) continue
            }

            try {
                val jsonString = bookJsonLoader(book)
                currentCoroutineContext().ensureActive()
                val chaptersArray = org.json.JSONArray(jsonString)

                for (chIndex in 0 until chaptersArray.length()) {
                    currentCoroutineContext().ensureActive()
                    val versesArray = chaptersArray.getJSONArray(chIndex)
                    for (vIndex in 0 until versesArray.length()) {
                        val vText = versesArray.getString(vIndex).replace("/n", "\n")
                        if (vText.lowercase().contains(query)) {
                            results.add(
                                SearchResult(
                                    bookName = book.name,
                                    chapter = chIndex + 1,
                                    verseNumber = vIndex + 1,
                                    text = vText
                                )
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                failedBooks.add(book.name)
            }
        }

        SearchExecutionResult(
            matches = results.distinctBy { "${it.bookName}|${it.chapter}|${it.verseNumber}" },
            failedBooks = failedBooks
        )
    }

    private fun getCurrentDateString(): String {
        val sdf = java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.getDefault())
        return sdf.format(java.util.Date())
    }
}

internal data class SearchRequest(
    val id: Long,
    val query: String,
    val scope: String,
    val currentBookName: String
)

internal data class SearchExecutionResult(
    val matches: List<SearchResult>,
    val failedBooks: List<String>
)

data class LegacyDataMigrationPrompt(
    val targetEmail: String,
    val includesPreferences: Boolean,
    val notesCount: Int,
    val voiceNotesCount: Int,
    val quotesCount: Int
)

data class PendingBackupRestorePreview(
    val email: String,
    val exportedAt: Long,
    val newNotesCount: Int,
    val repairedCount: Int,
    val skippedCount: Int,
    val newVoiceNotesCount: Int,
    val newQuotesCount: Int,
    val missingAudioTitles: List<String>,
    val invalidAudioTitles: List<String> = emptyList(),
    val invalidAudioCount: Int = invalidAudioTitles.size,
    val hashMismatchAudioTitles: List<String> = emptyList(),
    val hashMismatchAudioCount: Int = hashMismatchAudioTitles.size,
    val backupPlanDay: Int,
    val currentPlanDay: Int,
    val backupPlanCompleted: Boolean,
    val currentPlanCompleted: Boolean,
    val backupThemeName: String,
    val backupFontSizeSp: Float,
    val stagedBackup: StagedBackup
)

data class VoiceNoteDeleteError(
    val voiceNote: VoiceNote,
    val message: String
)

data class SearchResult(
    val bookName: String,
    val chapter: Int,
    val verseNumber: Int,
    val text: String
)
