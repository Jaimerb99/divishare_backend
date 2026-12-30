package com.jrb.db

import org.jetbrains.exposed.v1.core.Table

// Sign-ups waiting for the code sent to their email. The account only exists once the code is entered,
// so nobody can create an account in the name of an address they do not own.
object PendingRegistrationsTable : Table("pending_registrations") {
    val email = varchar("email", 128)
    val name = varchar("name", 128)
    val passwordHash = varchar("password_hash", 128)
    val phone = varchar("phone", 20).nullable()
    val birthDate = varchar("birth_date", 10).nullable()
    val pin = varchar("pin", 6)
    val expiresAt = long("expires_at")
    val attempts = integer("attempts").default(0)

    override val primaryKey = PrimaryKey(email)
}
