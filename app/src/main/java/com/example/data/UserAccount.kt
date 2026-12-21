package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "user_accounts")
data class UserAccount(
    @PrimaryKey val email: String,
    val displayName: String,
    val authProvider: String, // "email" or "google"
    val passwordHash: String?, // null when authProvider == "google"
    val createdAt: Long = System.currentTimeMillis(),
    val lastLoginAt: Long = System.currentTimeMillis()
)
