package com.jrb.support

import com.jrb.models.AuthResponse
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.HttpMethod
import io.ktor.http.isSuccess
import io.ktor.client.statement.HttpResponse
import io.ktor.server.testing.ApplicationTestBuilder
import com.jrb.db.PendingRegistrationsTable
import com.jrb.utils.CredentialPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

data class Session(val userId: String, val token: String, val bearer: String = "Bearer $token")

// Both steps of the sign-up. The code is written straight into the database because no email is ever sent;
// a rejected first step (weak password, taken email, ...) is returned as it is.
suspend fun ApplicationTestBuilder.registerViaApi(body: String, lang: String? = null): HttpResponse {
    val first = api(HttpMethod.Post, "/users/register-code", body = body, lang = lang)
    if (!first.status.isSuccess()) return first

    val email = CredentialPolicy.normalizeEmail(Json.parseToJsonElement(body).jsonObject.getValue("email").jsonPrimitive.content)
    transaction {
        PendingRegistrationsTable.update({ PendingRegistrationsTable.email eq email }) { it[pin] = TEST_PIN }
    }
    return api(HttpMethod.Post, "/users/register", body = """{"email":"$email","pin":"$TEST_PIN"}""", lang = lang)
}

const val TEST_PIN = "123456"

// Registers a user through the real API and logs in to obtain a valid JWT
suspend fun ApplicationTestBuilder.registerAndLogin(
    email: String = "user@test.com",
    password: String = "Passw0rd!",
    name: String = "Test User",
    deviceId: String = "device-1",
): Session {
    val client = jsonClient()

    registerViaApi(Fixtures.registerBody(name, email, password))

    val auth = client.post("/users/login") {
        contentType(ContentType.Application.Json)
        setBody("""{"email":"$email","password":"$password","deviceId":"$deviceId"}""")
    }.body<AuthResponse>()

    return Session(userId = auth.userId.toString(), token = auth.token!!)
}
