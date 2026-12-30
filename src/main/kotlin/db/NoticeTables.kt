package com.jrb.db

import org.jetbrains.exposed.v1.core.Table

/** Devices that want to be told with the app closed: browsers (Web Push) and Android phones (Firebase, "fcm:" and no keys). */
object PushDevicesTable : Table("push_devices") {
    val deviceId = varchar("device_id", 128)
    val userId = reference("user_id", UsersTable.id)
    // What the browser gives: where to write to it and with what to encrypt, so the service in between cannot read it
    val address = text("address")
    val publicKey = varchar("public_key", 128)
    val authSecret = varchar("auth_secret", 64)
    val language = varchar("language", 8)

    override val primaryKey = PrimaryKey(deviceId)

    init { index(false, userId) }
}

/** What a person has to be told, written in the same transaction as the change it tells about. Kept for some days. */
object NoticesTable : Table("notices") {
    val id = long("id").autoIncrement()
    val userId = reference("user_id", UsersTable.id)
    val groupId = reference("group_id", GroupsTable.id)
    val event = varchar("event", 32)
    // What the text needs: names and amounts (notifications/Notices.kt)
    val data = text("data")
    val createdAt = long("created_at")
    val pushed = bool("pushed").default(false)

    override val primaryKey = PrimaryKey(id)

    init { index(false, userId, id) }
}

/** The pair of keys that signs the notifications. The server makes it the first time, so there is nothing to set up. */
object ServerKeysTable : Table("server_keys") {
    val name = varchar("name", 32)
    val publicKey = varchar("public_key", 128)
    val privateKey = varchar("private_key", 128)

    override val primaryKey = PrimaryKey(name)
}
