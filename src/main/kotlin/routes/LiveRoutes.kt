package com.jrb.routes

import com.jrb.models.LiveTicketResponse
import com.jrb.utils.Constants
import com.jrb.utils.LiveTickets
import com.jrb.utils.LiveUpdates
import com.jrb.utils.getAuthenticatedUserIdOrRespond
import com.jrb.utils.getLanguage
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.close
import java.util.UUID

fun Route.liveRoutes() {

    authenticate(Constants.Security.AUTH_JWT_NAME) {

        // The device keeps this connection open while the app is in front and receives a notice per changed group
        webSocket("/live") {
            val userId = call.getAuthenticatedUserIdOrRespond(call.getLanguage()) ?: return@webSocket
            keepOpen(userId)
        }

        // A browser cannot send the Authorization header on a WebSocket, so it asks here for a ticket first
        post("/live/ticket") {
            val userId = call.getAuthenticatedUserIdOrRespond(call.getLanguage()) ?: return@post
            call.respond(LiveTicketResponse(LiveTickets.issue(userId)))
        }
    }

    // The same connection for a browser: the ticket in the address is what identifies the user
    webSocket("/live/web") {
        val userId = LiveTickets.consume(call.request.queryParameters["ticket"])
        if (userId == null) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid ticket"))
            return@webSocket
        }
        keepOpen(userId)
    }
}

private suspend fun DefaultWebSocketServerSession.keepOpen(userId: UUID) {
    LiveUpdates.register(userId, this)
    try {
        // Nothing is expected from the device; reading keeps the connection alive until it closes
        for (frame in incoming) { /* ignored */ }
    } finally {
        LiveUpdates.unregister(userId, this)
    }
}
