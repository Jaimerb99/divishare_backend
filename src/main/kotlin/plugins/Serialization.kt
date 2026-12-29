package com.jrb.plugins

import io.ktor.server.application.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import kotlinx.serialization.json.Json

fun Application.configureSerialization() {
    install(ContentNegotiation) {
        // An app newer than the server may send something more: the rest of it is still good
        json(Json(DefaultJson) { ignoreUnknownKeys = true })
    }
}