package com.jrb.routes

import com.jrb.models.PushDeviceRequest
import com.jrb.models.PushKeyDto
import com.jrb.models.RegisterPushRequest
import com.jrb.models.RemindRequest
import com.jrb.notifications.PushKeys
import com.jrb.services.NoticeService
import com.jrb.services.RecurringExpenseService
import com.jrb.utils.Constants
import com.jrb.utils.getAuthenticatedUserIdOrRespond
import com.jrb.utils.getLanguage
import com.jrb.utils.getUuidPathParameterOrRespond
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

fun Route.noticeRoutes(notices: NoticeService, hasFirebase: Boolean) {
    authenticate(Constants.Security.AUTH_JWT_NAME) {
        route("/notifications") {
            // What is new since ?after=, for the devices that ask by themselves (Android)
            get {
                val lang = call.getLanguage()
                val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@get
                call.respond(notices.since(userId, call.request.queryParameters["after"]?.toLongOrNull(), lang))
            }
            // With this the browser asks for its address, and Android knows whether to ask Firebase for one
            get("/key") { call.respond(PushKeyDto(PushKeys.get().publicKey, hasFirebase)) }
            put("/device") {
                val lang = call.getLanguage()
                val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@put
                notices.register(userId, call.receive<RegisterPushRequest>(), lang)
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/device/{deviceId}") {
                val userId = call.getAuthenticatedUserIdOrRespond(call.getLanguage()) ?: return@delete
                notices.forget(userId, call.parameters["deviceId"].orEmpty())
                call.respond(HttpStatusCode.NoContent)
            }
            post("/test") {
                val userId = call.getAuthenticatedUserIdOrRespond(call.getLanguage()) ?: return@post
                notices.sendTest(userId, call.receive<PushDeviceRequest>().deviceId)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // Tells somebody in the group what they owe to whoever asks
        post("/groups/{groupId}/reminders") {
            val lang = call.getLanguage()
            val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post
            val groupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@post
            notices.remind(userId, groupId, call.receive<RemindRequest>().memberId)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

fun Route.recurringRoutes(recurring: RecurringExpenseService) {
    authenticate(Constants.Security.AUTH_JWT_NAME) {
        get("/groups/{groupId}/recurring") {
            val lang = call.getLanguage()
            val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@get
            val groupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@get
            call.respond(recurring.ofGroup(userId, groupId))
        }
        delete("/recurring/{id}") {
            val lang = call.getLanguage()
            val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@delete
            val id = call.getUuidPathParameterOrRespond("id", Constants.Messages.ERROR_BAD_REQUEST, lang) ?: return@delete
            recurring.stop(userId, id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
