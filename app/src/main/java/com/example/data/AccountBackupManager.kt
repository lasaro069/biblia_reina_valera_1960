package com.example.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

object PasswordHasher {
    private const val ALGORITHM = "HmacSHA256"
    private const val PREFIX = "pbkdf2_sha256"
    private const val DEFAULT_ITERATIONS = 60_000
    private const val SALT_BYTES = 16
    private const val KEY_LENGTH_BYTES = 32
    private val secureRandom = SecureRandom()

    fun hashPassword(password: String, iterations: Int = DEFAULT_ITERATIONS): String {
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val derived = pbkdf2HmacSha256(password.toCharArray(), salt, iterations, KEY_LENGTH_BYTES)
        return "$PREFIX\$$iterations\$${salt.toHex()}\$${derived.toHex()}"
    }

    fun verifyPassword(password: String, storedHash: String): Boolean {
        val parts = storedHash.split('$')
        if (parts.size != 4 || parts[0] != PREFIX) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        if (iterations <= 0) return false
        val salt = parts[2].hexToBytesOrNull() ?: return false
        val expected = parts[3].hexToBytesOrNull() ?: return false
        val actual = pbkdf2HmacSha256(password.toCharArray(), salt, iterations, expected.size)
        return MessageDigest.isEqual(expected, actual)
    }

    private fun pbkdf2HmacSha256(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int
    ): ByteArray {
        val passwordBytes = String(password).toByteArray(Charsets.UTF_8)
        val keySpec = SecretKeySpec(passwordBytes, ALGORITHM)
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(keySpec)

        val hLen = mac.macLength
        val blockCount = (dkLen + hLen - 1) / hLen
        val output = ByteArray(blockCount * hLen)

        for (blockIndex in 1..blockCount) {
            val blockInput = ByteArray(salt.size + 4)
            System.arraycopy(salt, 0, blockInput, 0, salt.size)
            blockInput[salt.size] = ((blockIndex ushr 24) and 0xFF).toByte()
            blockInput[salt.size + 1] = ((blockIndex ushr 16) and 0xFF).toByte()
            blockInput[salt.size + 2] = ((blockIndex ushr 8) and 0xFF).toByte()
            blockInput[salt.size + 3] = (blockIndex and 0xFF).toByte()

            var u = mac.doFinal(blockInput)
            val t = u.copyOf()
            for (iter in 2..iterations) {
                u = mac.doFinal(u)
                for (i in t.indices) {
                    t[i] = t[i] xor u[i]
                }
            }
            System.arraycopy(t, 0, output, (blockIndex - 1) * hLen, hLen)
        }

        return output.copyOf(dkLen)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytesOrNull(): ByteArray? {
        if (length % 2 != 0) return null
        return try {
            ByteArray(length / 2) { index ->
                substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        } catch (_: NumberFormatException) {
            null
        }
    }
}

data class RecentReadingSnapshot(
    val bookName: String,
    val chapter: Int,
    val timestamp: Long
)

data class AccountSettingsSnapshot(
    val readerFontSizeSp: Float,
    val readerThemeName: String,
    val readerFontFamilyName: String,
    val readerIsBold: Boolean,
    val currentPlanDay: Int,
    val isPlanCompleted: Boolean,
    val recentReadings: List<RecentReadingSnapshot>
)

data class VoiceNoteBackupEntry(
    val title: String,
    val audioEntryName: String,
    val durationSecs: Int,
    val timestamp: Long,
    val audioSha256: String? = null
)

data class AccountBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val email: String,
    val displayName: String,
    val authProvider: String,
    val settings: AccountSettingsSnapshot,
    val userNotes: List<UserNote>,
    val savedQuotes: List<SavedQuote>,
    val voiceNotes: List<VoiceNoteBackupEntry>
)

data class BackupRestoreSummary(
    val notesRestored: Int,
    val voiceNotesRestored: Int,
    val quotesRestored: Int,
    val audiosRestored: Int,
    val exportedAt: Long,
    val missingAudioTitles: List<String> = emptyList(),
    val repairedAudios: Int = 0,
    val invalidAudioTitles: List<String> = emptyList(),
    val invalidAudioCount: Int = invalidAudioTitles.size,
    val hashMismatchAudioTitles: List<String> = emptyList(),
    val hashMismatchAudioCount: Int = hashMismatchAudioTitles.size
)

data class BackupExportSummary(
    val exportedAudios: Int,
    val missingAudioTitles: List<String> = emptyList(),
    val hashMismatchAudioTitles: List<String> = emptyList(),
    val hashMismatchAudioCount: Int = hashMismatchAudioTitles.size
)

data class StagedBackup(
    val payload: AccountBackupPayload,
    val tempDir: File,
    val stagedAudioFilesByEntryName: Map<String, File>,
    val missingAudioTitles: List<String>
) {
    fun cleanup() {
        tempDir.deleteRecursively()
    }
}

data class ImportedBackup(
    val payload: AccountBackupPayload,
    val restoredAudioPathsByEntryName: Map<String, String>,
    val missingAudioTitles: List<String> = emptyList()
)

data class BackupImportLimits(
    val maxEntries: Int = DEFAULT_MAX_ZIP_ENTRIES,
    val maxJsonBytes: Long = DEFAULT_MAX_JSON_BYTES,
    val maxAudioEntryBytes: Long = DEFAULT_MAX_AUDIO_ENTRY_BYTES,
    val maxTotalUncompressedBytes: Long = DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES
) {
    init {
        require(maxEntries > 0) { "maxEntries debe ser mayor que 0" }
        require(maxJsonBytes > 0L) { "maxJsonBytes debe ser mayor que 0" }
        require(maxAudioEntryBytes > 0L) { "maxAudioEntryBytes debe ser mayor que 0" }
        require(maxTotalUncompressedBytes > 0L) { "maxTotalUncompressedBytes debe ser mayor que 0" }
    }

    companion object {
        const val DEFAULT_MAX_ZIP_ENTRIES = 500
        const val DEFAULT_MAX_JSON_BYTES = 5L * 1024 * 1024
        const val DEFAULT_MAX_AUDIO_ENTRY_BYTES = 50L * 1024 * 1024
        const val DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES = 250L * 1024 * 1024
    }
}

object AccountBackupManager {
    const val SUPPORTED_SCHEMA_VERSION = 1
    private const val BACKUP_JSON_ENTRY = "backup.json"
    private const val AUDIO_ENTRY_PREFIX = "audio/"

    fun normalizeEmail(email: String): String = email.trim().lowercase()

    fun isValidEmail(email: String): Boolean {
        val normalized = normalizeEmail(email)
        return EMAIL_REGEX.matches(normalized)
    }

    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun accountDirHash(email: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizeEmail(email).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun accountAudioDir(audioRootDir: File, email: String): File {
        return File(audioRootDir, "restored_audio/${accountDirHash(email)}")
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var read = input.read(buffer)
            while (read >= 0) {
                digest.update(buffer, 0, read)
                read = input.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun copyAudioFileSafely(
        tempFile: File,
        entryName: String,
        targetDir: File,
        reuseIfContentMatches: Boolean = true,
        reservedPaths: Set<String> = emptySet()
    ): Pair<File, Boolean> {
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val canonicalRoot = targetDir.canonicalPath + File.separator
        val safeName = sanitizeEntryFileName(entryName)
            ?: throw SecurityException("Nombre de archivo inválido en el respaldo: $entryName")
        val tempHash = sha256Hex(tempFile)

        var candidate = File(targetDir, safeName)
        if (!candidate.canonicalPath.startsWith(canonicalRoot)) {
            throw SecurityException("Ruta destino fuera del directorio permitido: $safeName")
        }

        if (candidate.exists() || candidate.absolutePath in reservedPaths) {
            if (reuseIfContentMatches && candidate.exists() && sha256Hex(candidate) == tempHash) {
                // Identical audio already exists; reuse without overwriting.
                return candidate to false
            }
            val dotIndex = safeName.lastIndexOf('.')
            val baseName = if (dotIndex > 0) safeName.substring(0, dotIndex) else safeName
            val extension = if (dotIndex > 0) safeName.substring(dotIndex) else ""
            val shortHash = tempHash.take(8)
            var attempt = 0
            while (true) {
                val suffix = if (attempt == 0) shortHash else "${shortHash}_$attempt"
                candidate = File(targetDir, "${baseName}_$suffix$extension")
                if (!candidate.canonicalPath.startsWith(canonicalRoot)) {
                    throw SecurityException("Ruta destino fuera del directorio permitido: ${candidate.name}")
                }
                if (!candidate.exists() && candidate.absolutePath !in reservedPaths) break
                if (reuseIfContentMatches && candidate.exists() && sha256Hex(candidate) == tempHash) {
                    return candidate to false
                }
                attempt++
            }
        }

        tempFile.inputStream().use { input ->
            candidate.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        return candidate to true
    }

    @Synchronized
    fun writeLocalSnapshot(filesDir: File, payload: AccountBackupPayload): File {
        val backupDir = File(filesDir, "backups/${accountDirHash(payload.email)}")
        if (!backupDir.exists()) {
            backupDir.mkdirs()
        }
        val targetFile = File(backupDir, "latest_backup.json")
        val atomic = android.util.AtomicFile(targetFile)
        val bytes = serializePayload(payload).toByteArray(Charsets.UTF_8)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
        check(atomic.readFully().contentEquals(bytes)) { "No se pudo verificar la copia local" }
        return targetFile
    }

    fun exportBackupZip(
        outputStream: OutputStream,
        payload: AccountBackupPayload,
        voiceNoteFiles: List<Pair<String, File>>
    ): Int {
        var exportedAudioCount = 0
        val seenEntries = mutableSetOf<String>()

        ZipOutputStream(outputStream.buffered()).use { zipOut ->
            zipOut.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
            zipOut.write(serializePayload(payload).toByteArray(Charsets.UTF_8))
            zipOut.closeEntry()

            for ((rawEntryName, file) in voiceNoteFiles) {
                val safeName = sanitizeEntryFileName(rawEntryName) ?: continue
                if (!file.exists() || !file.isFile) continue
                val entryPath = "$AUDIO_ENTRY_PREFIX$safeName"
                if (!seenEntries.add(entryPath)) continue

                zipOut.putNextEntry(ZipEntry(entryPath))
                file.inputStream().use { input ->
                    input.copyTo(zipOut)
                }
                zipOut.closeEntry()
                exportedAudioCount++
            }
        }

        return exportedAudioCount
    }

    private fun copyWithLimit(
        input: InputStream,
        output: OutputStream,
        maxEntryBytes: Long,
        remainingTotalBytes: Long,
        entryLabel: String,
        checkActive: () -> Unit
    ): Long {
        val buffer = ByteArray(8192)
        var entryBytes = 0L
        while (true) {
            checkActive()
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("Importación cancelada.")
            }
            val read = input.read(buffer)
            if (read < 0) break
            entryBytes += read
            if (entryBytes > maxEntryBytes) {
                throw IllegalArgumentException("La entrada \"$entryLabel\" excede el tamaño máximo permitido.")
            }
            if (entryBytes > remainingTotalBytes) {
                throw IllegalArgumentException("El respaldo descomprimido excede el tamaño total máximo permitido.")
            }
            output.write(buffer, 0, read)
        }
        return entryBytes
    }

    fun stageBackupZip(
        inputStream: InputStream,
        expectedEmail: String,
        audioRootDir: File,
        limits: BackupImportLimits = BackupImportLimits(),
        checkActive: () -> Unit = {}
    ): StagedBackup {
        if (!audioRootDir.exists()) {
            audioRootDir.mkdirs()
        }
        val tempDir = File(audioRootDir, ".import_tmp_${System.nanoTime()}")
        tempDir.mkdirs()

        try {
            var rawJson: String? = null
            val stagedAudioFiles = mutableMapOf<String, File>()
            var entryCount = 0
            var totalUncompressedBytes = 0L

            ZipInputStream(inputStream.buffered()).use { zipIn ->
                var entry = zipIn.nextEntry
                while (entry != null) {
                    checkActive()
                    if (Thread.currentThread().isInterrupted) {
                        throw InterruptedException("Importación cancelada.")
                    }
                    entryCount++
                    if (entryCount > limits.maxEntries) {
                        throw IllegalArgumentException("El respaldo contiene demasiadas entradas (máximo ${limits.maxEntries}).")
                    }
                    if (!entry.isDirectory) {
                        when {
                            entry.name == BACKUP_JSON_ENTRY -> {
                                if (rawJson != null) {
                                    throw IllegalArgumentException("El respaldo contiene múltiples archivos backup.json.")
                                }
                                val buffer = ByteArrayOutputStream()
                                val entryBytes = copyWithLimit(
                                    input = zipIn,
                                    output = buffer,
                                    maxEntryBytes = limits.maxJsonBytes,
                                    remainingTotalBytes = limits.maxTotalUncompressedBytes - totalUncompressedBytes,
                                    entryLabel = BACKUP_JSON_ENTRY,
                                    checkActive = checkActive
                                )
                                totalUncompressedBytes += entryBytes
                                rawJson = buffer.toString(Charsets.UTF_8.name())
                            }
                            entry.name.startsWith(AUDIO_ENTRY_PREFIX) -> {
                                val relativePart = entry.name.removePrefix(AUDIO_ENTRY_PREFIX)
                                if (relativePart.contains("..") || relativePart.contains('/') || relativePart.contains('\\')) {
                                    throw SecurityException("Ruta de audio inválida en el respaldo: ${entry.name}")
                                }
                                val safeName = sanitizeEntryFileName(relativePart)
                                    ?: throw SecurityException("Nombre de archivo inválido en el respaldo: ${entry.name}")
                                if (stagedAudioFiles.containsKey(safeName)) {
                                    throw IllegalArgumentException("El respaldo contiene archivos de audio duplicados: $safeName")
                                }
                                val tempFile = File(tempDir, safeName)
                                val entryBytes = tempFile.outputStream().use { out ->
                                    copyWithLimit(
                                        input = zipIn,
                                        output = out,
                                        maxEntryBytes = limits.maxAudioEntryBytes,
                                        remainingTotalBytes = limits.maxTotalUncompressedBytes - totalUncompressedBytes,
                                        entryLabel = entry.name,
                                        checkActive = checkActive
                                    )
                                }
                                totalUncompressedBytes += entryBytes
                                stagedAudioFiles[safeName] = tempFile
                            }
                        }
                    }
                    zipIn.closeEntry()
                    entry = zipIn.nextEntry
                }
            }

            val jsonText = rawJson
                ?: throw IllegalArgumentException("El archivo seleccionado no contiene un respaldo válido (falta backup.json).")
            val payload = deserializePayload(jsonText)

            if (payload.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
                throw IllegalArgumentException(
                    "Versión de respaldo no compatible (formato ${payload.schemaVersion}). Esta app admite únicamente el formato $SUPPORTED_SCHEMA_VERSION."
                )
            }

            val normalizedExpected = normalizeEmail(expectedEmail)
            if (normalizeEmail(payload.email) != normalizedExpected) {
                throw IllegalArgumentException(
                    "Este respaldo pertenece a ${payload.email}. Inicia sesión con ese correo para restaurarlo."
                )
            }

            val missingAudioTitles = payload.voiceNotes
                .filter { entry ->
                    val file = stagedAudioFiles[entry.audioEntryName]
                    file == null || !file.exists() || file.length() == 0L
                }
                .map { it.title }

            return StagedBackup(
                payload = payload,
                tempDir = tempDir,
                stagedAudioFilesByEntryName = stagedAudioFiles,
                missingAudioTitles = missingAudioTitles
            )
        } catch (t: Throwable) {
            tempDir.deleteRecursively()
            throw t
        }
    }

    fun importBackupZip(
        inputStream: InputStream,
        expectedEmail: String,
        audioTargetDir: File,
        limits: BackupImportLimits = BackupImportLimits(),
        checkActive: () -> Unit = {}
    ): ImportedBackup {
        val staged = stageBackupZip(inputStream, expectedEmail, audioTargetDir, limits, checkActive)
        val perAccountDir = accountAudioDir(audioTargetDir, expectedEmail)
        val createdFiles = mutableListOf<File>()
        try {
            val restoredPaths = mutableMapOf<String, String>()
            for ((safeName, tempFile) in staged.stagedAudioFilesByEntryName) {
                val (destFile, wasCreated) = copyAudioFileSafely(tempFile, safeName, perAccountDir)
                if (wasCreated) {
                    createdFiles.add(destFile)
                }
                restoredPaths[safeName] = destFile.absolutePath
            }
            return ImportedBackup(
                payload = staged.payload,
                restoredAudioPathsByEntryName = restoredPaths,
                missingAudioTitles = staged.missingAudioTitles
            )
        } catch (t: Throwable) {
            createdFiles.forEach { it.delete() }
            throw t
        } finally {
            staged.cleanup()
        }
    }

    private fun sanitizeEntryFileName(rawName: String): String? {
        val fileName = File(rawName).name.trim()
        if (fileName.isEmpty() || fileName == "." || fileName == "..") return null
        if (fileName.contains('/') || fileName.contains('\\')) return null
        return fileName
    }

    fun serializePayload(payload: AccountBackupPayload): String {
        val root = JSONObject().apply {
            put("schemaVersion", payload.schemaVersion)
            put("exportedAt", payload.exportedAt)
            put("email", payload.email)
            put("displayName", payload.displayName)
            put("authProvider", payload.authProvider)
            put("settings", JSONObject().apply {
                put("readerFontSizeSp", payload.settings.readerFontSizeSp.toDouble())
                put("readerThemeName", payload.settings.readerThemeName)
                put("readerFontFamilyName", payload.settings.readerFontFamilyName)
                put("readerIsBold", payload.settings.readerIsBold)
                put("currentPlanDay", payload.settings.currentPlanDay)
                put("isPlanCompleted", payload.settings.isPlanCompleted)
                put("recentReadings", JSONArray().apply {
                    payload.settings.recentReadings.forEach { reading ->
                        put(JSONObject().apply {
                            put("bookName", reading.bookName)
                            put("chapter", reading.chapter)
                            put("timestamp", reading.timestamp)
                        })
                    }
                })
            })
            put("userNotes", JSONArray().apply {
                payload.userNotes.forEach { note ->
                    put(JSONObject().apply {
                        put("title", note.title)
                        put("content", note.content)
                        put("timestamp", note.timestamp)
                        put("linkedScripture", note.linkedScripture ?: JSONObject.NULL)
                    })
                }
            })
            put("savedQuotes", JSONArray().apply {
                payload.savedQuotes.forEach { quote ->
                    put(JSONObject().apply {
                        put("bookName", quote.bookName)
                        put("chapter", quote.chapter)
                        put("verseRange", quote.verseRange)
                        put("text", quote.text)
                        put("timestamp", quote.timestamp)
                    })
                }
            })
            put("voiceNotes", JSONArray().apply {
                payload.voiceNotes.forEach { voice ->
                    put(JSONObject().apply {
                        put("title", voice.title)
                        put("audioEntryName", voice.audioEntryName)
                        put("durationSecs", voice.durationSecs)
                        put("timestamp", voice.timestamp)
                        if (!voice.audioSha256.isNullOrBlank()) {
                            put("audioSha256", voice.audioSha256)
                        }
                    })
                }
            })
        }
        return root.toString(2)
    }

    fun deserializePayload(jsonText: String): AccountBackupPayload {
        val root = JSONObject(jsonText)
        val settingsObj = root.getJSONObject("settings")
        val recentArr = settingsObj.optJSONArray("recentReadings") ?: JSONArray()
        val recentReadings = List(recentArr.length()) { index ->
            val item = recentArr.getJSONObject(index)
            RecentReadingSnapshot(
                bookName = item.getString("bookName"),
                chapter = item.getInt("chapter"),
                timestamp = item.getLong("timestamp")
            )
        }

        val email = normalizeEmail(root.getString("email"))

        val notesArr = root.optJSONArray("userNotes") ?: JSONArray()
        val userNotes = List(notesArr.length()) { index ->
            val item = notesArr.getJSONObject(index)
            UserNote(
                title = item.getString("title"),
                content = item.getString("content"),
                timestamp = item.getLong("timestamp"),
                linkedScripture = if (item.isNull("linkedScripture")) null else item.optString("linkedScripture"),
                ownerEmail = email
            )
        }

        val quotesArr = root.optJSONArray("savedQuotes") ?: JSONArray()
        val savedQuotes = List(quotesArr.length()) { index ->
            val item = quotesArr.getJSONObject(index)
            SavedQuote(
                bookName = item.getString("bookName"),
                chapter = item.getInt("chapter"),
                verseRange = item.getString("verseRange"),
                text = item.getString("text"),
                timestamp = item.getLong("timestamp"),
                ownerEmail = email
            )
        }

        val voicesArr = root.optJSONArray("voiceNotes") ?: JSONArray()
        val voiceNotes = List(voicesArr.length()) { index ->
            val item = voicesArr.getJSONObject(index)
            val rawSha = if (item.isNull("audioSha256")) null else item.optString("audioSha256").trim().lowercase().ifBlank { null }
            VoiceNoteBackupEntry(
                title = item.getString("title"),
                audioEntryName = item.getString("audioEntryName"),
                durationSecs = item.getInt("durationSecs"),
                timestamp = item.getLong("timestamp"),
                audioSha256 = rawSha
            )
        }

        return AccountBackupPayload(
            schemaVersion = root.getInt("schemaVersion"),
            exportedAt = root.getLong("exportedAt"),
            email = email,
            displayName = root.optString("displayName", email.substringBefore("@")),
            authProvider = root.optString("authProvider", "email"),
            settings = AccountSettingsSnapshot(
                readerFontSizeSp = settingsObj.optDouble("readerFontSizeSp", 20.0).toFloat(),
                readerThemeName = settingsObj.optString("readerThemeName", "pergamino"),
                readerFontFamilyName = settingsObj.optString("readerFontFamilyName", "Serif"),
                readerIsBold = settingsObj.optBoolean("readerIsBold", false),
                currentPlanDay = settingsObj.optInt("currentPlanDay", 0),
                isPlanCompleted = settingsObj.optBoolean("isPlanCompleted", false),
                recentReadings = recentReadings
            ),
            userNotes = userNotes,
            savedQuotes = savedQuotes,
            voiceNotes = voiceNotes
        )
    }
}
