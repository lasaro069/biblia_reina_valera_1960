package com.example.data

import kotlinx.coroutines.flow.Flow

class BibleRepository(private val bibleDao: BibleDao) {

    val allUserNotes: Flow<List<UserNote>> = bibleDao.getAllUserNotes()
    val allVoiceNotes: Flow<List<VoiceNote>> = bibleDao.getAllVoiceNotes()
    val allSavedQuotes: Flow<List<SavedQuote>> = bibleDao.getAllSavedQuotes()

    suspend fun getAccountByEmail(email: String): UserAccount? {
        return bibleDao.getAccountByEmail(email)
    }

    suspend fun insertAccount(account: UserAccount) {
        bibleDao.insertAccount(account)
    }

    suspend fun updateAccount(account: UserAccount) {
        bibleDao.updateAccount(account)
    }

    fun getUserNotesForOwner(ownerEmail: String): Flow<List<UserNote>> {
        return bibleDao.getUserNotesForOwner(ownerEmail)
    }

    suspend fun getUserNotesListForOwner(ownerEmail: String): List<UserNote> {
        return bibleDao.getUserNotesListForOwner(ownerEmail)
    }

    fun getVoiceNotesForOwner(ownerEmail: String): Flow<List<VoiceNote>> {
        return bibleDao.getVoiceNotesForOwner(ownerEmail)
    }

    suspend fun getVoiceNotesListForOwner(ownerEmail: String): List<VoiceNote> {
        return bibleDao.getVoiceNotesListForOwner(ownerEmail)
    }

    fun getSavedQuotesForOwner(ownerEmail: String): Flow<List<SavedQuote>> {
        return bibleDao.getSavedQuotesForOwner(ownerEmail)
    }

    suspend fun getSavedQuotesListForOwner(ownerEmail: String): List<SavedQuote> {
        return bibleDao.getSavedQuotesListForOwner(ownerEmail)
    }

    suspend fun getLegacyDataCounts(): LegacyDataCounts {
        return LegacyDataCounts(
            notesCount = bibleDao.countLegacyUserNotes(),
            voiceNotesCount = bibleDao.countLegacyVoiceNotes(),
            quotesCount = bibleDao.countLegacySavedQuotes()
        )
    }

    suspend fun claimLegacyData(ownerEmail: String) {
        bibleDao.claimLegacyDataTransactional(ownerEmail)
    }

    suspend fun insertRestoredContent(
        notes: List<UserNote>,
        quotes: List<SavedQuote>,
        voiceNotes: List<VoiceNote>
    ) {
        bibleDao.insertRestoredContentTransaction(notes, quotes, voiceNotes)
    }

    suspend fun insertUserNote(note: UserNote) {
        bibleDao.insertUserNote(note)
    }

    suspend fun deleteUserNote(note: UserNote) {
        bibleDao.deleteUserNote(note)
    }

    suspend fun insertVoiceNote(voiceNote: VoiceNote) {
        bibleDao.insertVoiceNote(voiceNote)
    }

    suspend fun deleteVoiceNote(voiceNote: VoiceNote) {
        bibleDao.deleteVoiceNote(voiceNote)
    }

    suspend fun countOtherVoiceNotesUsingFile(filePath: String, excludeId: Int): Int {
        return bibleDao.countVoiceNotesReferencingFile(filePath, excludeId)
    }

    suspend fun insertSavedQuote(quote: SavedQuote) {
        bibleDao.insertSavedQuote(quote)
    }

    suspend fun deleteSavedQuote(quote: SavedQuote) {
        bibleDao.deleteSavedQuote(quote)
    }

    suspend fun isQuoteSaved(ownerEmail: String, bookName: String, chapter: Int, verseRange: String): Boolean {
        return bibleDao.isQuoteSaved(ownerEmail, bookName, chapter, verseRange)
    }

    suspend fun deleteQuoteByReference(ownerEmail: String, bookName: String, chapter: Int, verseRange: String) {
        bibleDao.deleteQuoteByReference(ownerEmail, bookName, chapter, verseRange)
    }
}
