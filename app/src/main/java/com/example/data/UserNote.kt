package com.example.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "user_notes")
data class UserNote(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val linkedScripture: String? = null, // e.g. "Juan 3:16"
    @ColumnInfo(defaultValue = "''") val ownerEmail: String = ""
)
