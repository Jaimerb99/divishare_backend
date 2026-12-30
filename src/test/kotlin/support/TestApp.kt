package com.jrb.support

import com.jrb.services.EmailService
import com.jrb.utils.AccountLimits
import com.jrb.utils.EmailDomainCheck
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.config.mergeWith
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication

import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

fun runTestApp(settings: Map<String, String> = emptyMap(), block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
    TestDb.clean()
    // They all come from the same address
    AccountLimits.clear()
    // No test depends on the DNS: every domain has a mail server unless a test says otherwise
    EmailDomainCheck.enabled = true
    // The codes are written straight into the database, so the tests never need a real email; sending is only
    // switched on on purpose, with TEST_SEND_EMAILS=true (and then to an address of yours, see EmailDeliveryTest)
    EmailService.deliveryEnabled = System.getenv("TEST_SEND_EMAILS") == "true"
    EmailDomainCheck.hasMailServer = { true }
    environment {
        config = ApplicationConfig("application.yaml").mergeWith(
            MapApplicationConfig(
                "database.url" to TestDb.jdbcUrl,
                "database.user" to TestDb.user,
                "database.password" to TestDb.password,
                "workers.enabled" to "false",
                *settings.toList().toTypedArray(),
            )
        )
    }
    startApplication()

    // Safety net: never run a test against a database that is not the Testcontainers one
    val url = TransactionManager.primaryDatabase?.url
    check(url != null && url.contains(":${TestDb.port}/")) {
        "SAFETY CHECK FAILED: the app is connected to '$url' instead of the test container"
    }

    block()
}

fun ApplicationTestBuilder.jsonClient(): HttpClient =
    createClient { install(ContentNegotiation) { json() } }