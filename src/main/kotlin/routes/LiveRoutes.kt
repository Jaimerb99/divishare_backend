package com.jrb.routes

import com.jrb.utils.Constants
import com.jrb.utils.LiveUpdates
import com.jrb.utils.getAuthenticatedUserIdOrRespond
import com.jrb.utils.getLanguage
import io.ktor.server.auth.authenticate
import io.ktor.server.routing.Route
import io.ktor.server.websocket.webSocket

fun Route.liveRoutes() {

    authenticate(Constants.Security.AUTH_JWT_NAME) {

        // The device keeps this connection open while the app is in front and receives a notice per changed group
        webSocket("/live") {
            val userId = call.getAuthenticatedUserIdOrRespond(call.getLanguage()) ?: return@webSocket
            LiveUpdates.register(userId, this)
            try {
                // Nothing is expected from the device; reading keeps the connection alive until it closes
                for (frame in incoming) { /* ignored */ }
            } finally {
                LiveUpdates.unregister(userId, this)
            }
        }
    }
}
