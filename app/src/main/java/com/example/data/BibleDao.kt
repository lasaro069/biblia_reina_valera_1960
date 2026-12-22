package com.example.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

data class LegacyDataCounts(
    val notesCount: Int,
    val voiceNotesCount: Int,
    val quotesCount: Int
) {
    val total: Int get() = notesCount + voiceNotesCount + quotesCount
}

@Dao
interface BibleDao {
    // --- User Accounts ---
    @Query("SELECT * FROM user_accounts WHERE email = :email LIMIT 1")
    suspend fun getAccountByEmail(email: String): UserAccount?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccount(account: UserAccount)

    @Update
    suspend fun updateAccount(account: UserAccount)

    // --- User Text Notes ---
    @Query("SELECT * FROM user_notes ORDER BY timestamp DESC")
    fun getAllUserNotes(): Flow<List<UserNote>>

    @Query("SELECT * FROM user_notes WHERE ownerEmail = :ownerEmail ORDER BY timestamp DESC")
    fun getUserNotesForOwner(ownerEmail: String): Flow<List<UserNote>>

    @Query("SELECT * FROM user_notes WHERE ownerEmail = :ownerEmail ORDER BY timestamp DESC")
    suspend fun getUserNotesListForOwner(ownerEmail: String): List<UserNote>

    @Query("SELECT COUNT(*) FROM user_notes WHERE ownerEmail = ''")
    suspend fun countLegacyUserNotes(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUserNote(note: UserNote): Long

    @Delete
    suspend fun deleteUserNote(note: UserNote)

    @Query("UPDATE user_notes SET ownerEmail = :ownerEmail WHERE ownerEmail = ''")
    suspend fun claimLegacyUserNotes(ownerEmail: String)

    // --- Voice Notes ---
    @Query("SELECT * FROM voice_notes ORDER BY timestamp DESC")
    fun getAllVoiceNotes(): Flow<List<VoiceNote>>

    @Query("SELECT * FROM voice_notes WHERE ownerEmail = :ownerEmail ORDER BY timestamp DESC")
    fun getVoiceNotesForOwner(ownerEmail: String): Flow<List<VoiceNote>>

    @Query("SELECT * FROM voice_notes WHERE ownerEmail = :ownerEmail ORDER BY timestamp DESC")
    suspend fun getVoiceNotesListForOwner(ownerEmail: String): List<VoiceNote>

    @Query("SELECT COUNT(*) FROM voice_notes WHERE ownerEmail = ''")
    suspend fun countLegacyVoiceNotes(): Int

    @Query("SELECT COUNT(*) FROM voice_notes WHERE filePath = :filePath AND id != :excludeId")
    suspend fun countVoiceNotesReferencingFile(filePath: String, excludeId: Int): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVoiceNote(voiceNote: VoiceNote): Long

    @Delete
    suspend fun deleteVoiceNote(voiceNote: VoiceNote)

    @Query("UPDATE voice_notes SET ownerEmail = :ownerEmail WHERE ownerEmail = ''")
    suspend fun claimLegacyVoiceNotes(ownerEmail: String)

    // --- Saved Quotes ---
    @Query("SELECT * FROM saved_quotes ORDER BY timestamp DESC")
    fun getAllSavedQuotes(): Flow<List<SavedQuote>>

    @Query("SELECT * FROM saved_quotes WHERE ownerEmail = :ownerEmail ORDER BY timestamp DESC")
    fun getSavedQuotesForOwner(ownerEmail: String): Flow<List<SavedQuote>>

    @Query("SELECT * FROM saved_quotes WHERE ownerEmail = :ownerEmail ORDER BY timestamp DESC")
    suspend fun getSavedQuotesListForOwner(ownerEmail: String): List<SavedQuote>

    @Query("SELECT COUNT(*) FROM saved_quotes WHERE ownerEmail = ''")
    suspend fun countLegacySavedQuotes(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedQuote(quote: SavedQuote): Long

    @Delete
    suspend fun deleteSavedQuote(quote: SavedQuote)

    @Query("SELECT EXISTS(SELECT 1 FROM saved_quotes WHERE ownerEmail = :ownerEmail AND bookName = :bookName AND chapter = :chapter AND verseRange = :verseRange LIMIT 1)")
    suspend fun isQuoteSaved(ownerEmail: String, bookName: String, chapter: Int, verseRange: String): Boolean

    @Query("DELETE FROM saved_quotes WHERE ownerEmail = :ownerEmail AND bookName = :bookName AND chapter = :chapter AND verseRange = :verseRange")
    suspend fun deleteQuoteByReference(ownerEmail: String, bookName: String, chapter: Int, verseRange: String)

    @Query("UPDATE saved_quotes SET ownerEmail = :ownerEmail WHERE ownerEmail = ''")
    suspend fun claimLegacySavedQuotes(ownerEmail: String)

    // --- Atomic Transactions ---
    @Transaction
    suspend fun claimLegacyDataTransactional(ownerEmail: String) {
        claimLegacyUserNotes(ownerEmail)
        claimLegacyVoiceNotes(ownerEmail)
        claimLegacySavedQuotes(ownerEmail)
    }

    @Transaction
    suspend fun insertRestoredContentTransaction(
        notes: List<UserNote>,
        quotes: List<SavedQuote>,
        voiceNotes: List<VoiceNote>
    ) {
        notes.forEach { insertUserNote(it) }
        quotes.forEach { insertSavedQuote(it) }
        voiceNotes.forEach { insertVoiceNote(it) }
    }
}
