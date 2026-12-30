package com.jrb.db

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

object UsersTable : Table("users") {
    val id = javaUUID("id").autoGenerate()
    val email = varchar("email", 128).uniqueIndex()
    val passwordHash = varchar("password_hash", 128).nullable()
    val name = varchar("name", 128)
    val authProvider = varchar("auth_provider", 50)

    // Optional profile data. The phone is stored normalized (E.164) and is unique when present
    val phone = varchar("phone", 20).uniqueIndex().nullable()
    val avatarUrl = varchar("avatar_url", 512).nullable()
    val birthDate = varchar("birth_date", 10).nullable()
    val gender = varchar("gender", 20).nullable()

    val resetPin = varchar("reset_pin", 6).nullable()
    val resetPinExpiresAt = long("reset_pin_expires_at").nullable()
    val resetPinAttempts = integer("reset_pin_attempts").default(0)
    val isActive = bool("is_active").default(true)
    val deletedAt = long("deleted_at").nullable()

    override val primaryKey = PrimaryKey(id)
}

object RefreshTokensTable : Table("refresh_tokens") {
    val email = varchar("email", 128).references(UsersTable.email)
    val deviceId = varchar("device_id", 128)
    // Only the hash of each token is stored (TokenManager.hashed)
    val token = varchar("token", 512)
    val expiresAt = long("expires_at")

    // The token that was renewed last: still accepted for a while, because the app may never have received the new one
    val previousToken = varchar("previous_token", 512).nullable()
    val renewedAt = long("renewed_at").default(0)

    override val primaryKey = PrimaryKey(email, deviceId)
}

/** Other ways into an account, besides its password. [subject] is who they are for the [provider], which never changes; the email there can. */
object UserIdentitiesTable : Table("user_identities") {
    val provider = varchar("provider", 20)
    val subject = varchar("subject", 255)
    val userId = reference("user_id", UsersTable.id)
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(provider, subject)

    init { uniqueIndex(userId, provider) }
}
