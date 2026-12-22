package com.example.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "voice_notes")
data class VoiceNote(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val filePath: String,
    val durationSecs: Int,
    val timestamp: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val ownerEmail: String = "",
    @ColumnInfo(defaultValue = "''") val audioSha256: String = ""
)
