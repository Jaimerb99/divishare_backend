package com.jrb

import com.jrb.db.factory.DatabaseFactory
import com.jrb.plugins.configureRouting
import com.jrb.plugins.configureSecurity
import com.jrb.plugins.configureSerialization
import com.jrb.services.MediaService
import com.jrb.workers.AccountCleanupWorker
import com.jrb.workers.CurrencyWorker
import io.ktor.server.application.*
import io.ktor.server.netty.*

fun main(args: Array<String>): Unit = EngineMain.main(args)

fun Application.module() {
    // Init database
    DatabaseFactory.init(environment.config)

    // Workers (can be disabled by config, e.g. in tests)
    val workersEnabled = environment.config
        .propertyOrNull("workers.enabled")
        ?.getString()
        ?.toBoolean() ?: true
    if (workersEnabled) {
        CurrencyWorker.start()
        AccountCleanupWorker(removeAvatar = MediaService()::deleteAvatar).start()
    }

    // Load the rest of the conf ktor generated
    configureSerialization()
    configureSecurity()
    configureRouting()
}