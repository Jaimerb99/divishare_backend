package com.jrb.plugins

import io.ktor.server.request.path
import io.ktor.server.request.httpMethod
import com.jrb.utils.AppLogger
import com.jrb.services.GoogleSignIn
import com.jrb.services.GoogleClient
import com.jrb.models.GenericResponse
import com.jrb.routes.activityLogRoutes
import com.jrb.routes.copyRoute
import com.jrb.routes.currencyRoutes
import com.jrb.routes.expenseRoutes
import com.jrb.routes.groupRoutes
import com.jrb.notifications.FirebaseAccount
import com.jrb.notifications.FirebaseChannel
import com.jrb.notifications.NoticeDispatcher
import com.jrb.notifications.PushChannels
import com.jrb.notifications.PushKeys
import com.jrb.notifications.WebPushChannel
import com.jrb.routes.homeRoute
import com.jrb.routes.inviteRoutes
import com.jrb.routes.legalRoutes
import com.jrb.routes.noticeRoutes
import com.jrb.routes.recurringRoutes
import com.jrb.services.NoticeService
import com.jrb.services.RecurringExpenseService
import com.jrb.workers.RecurringExpenseWorker
import com.jrb.routes.liveRoutes
import com.jrb.routes.mediaRoutes
import com.jrb.routes.settlementRoutes
import com.jrb.routes.userRoutes
import com.jrb.services.ActivityLogService
import com.jrb.services.BalanceService
import com.jrb.services.ExpenseService
import com.jrb.services.GroupService
import com.jrb.services.MediaService
import com.jrb.services.SettlementService
import com.jrb.services.UserService
import com.jrb.utils.AppConfig
import com.jrb.utils.Constants
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.RequestRejectedException
import com.jrb.utils.Messages
import com.jrb.utils.getLanguage
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlin.time.Duration.Companion.seconds

fun Application.configureRouting(workersEnabled: Boolean) {
    val userService = UserService()
    val expenseService = ExpenseService()
    val groupService = GroupService()
    val balanceService = BalanceService()
    val settlementService = SettlementService()
    val activityLogService = ActivityLogService()
    val mediaService = MediaService()
    val firebase = FirebaseAccount.of(AppConfig.firebaseAccount)
    val dispatcher = NoticeDispatcher { PushChannels(WebPushChannel(PushKeys.get()), firebase?.let { FirebaseChannel(it) }) }
    val notices = NoticeService(dispatcher, balanceService)
    val recurring = RecurringExpenseService()
    if (workersEnabled) {
        dispatcher.start()
        RecurringExpenseWorker(recurring).start()
    }
    val google = GoogleSignIn(GoogleClient.of(environment.config))

    // A ping every so often tells a dead connection from a quiet one
    install(WebSockets) {
        pingPeriod = 30.seconds
        timeout = 20.seconds
    }

    install(StatusPages) {

        exception<io.ktor.server.plugins.BadRequestException> { call, _ ->
            val lang = call.getLanguage()
            call.respond(
                HttpStatusCode.BadRequest,
                GenericResponse(
                    success = false,
                    message = Messages.get(Constants.Messages.ERROR_BAD_REQUEST, lang)
                )
            )
        }

        exception<DuplicateEntityException> { call, cause ->
            val lang = call.getLanguage()
            call.respond(
                HttpStatusCode.Conflict,
                GenericResponse(
                    success = false,
                    message = Messages.get(cause.errorCode.name.lowercase(), lang)
                )
            )
        }

        exception<RequestRejectedException> { call, cause ->
            call.respond(
                cause.status,
                GenericResponse(false, Messages.get(cause.messageKey, call.getLanguage()))
            )
        }

        exception<SecurityException> { call, _ ->
            call.respond(
                HttpStatusCode.Forbidden,
                GenericResponse(
                    false,
                    Messages.get(Constants.Messages.UNAUTHORIZED_ACCESS, call.getLanguage())
                )
            )
        }

        exception<Throwable> { call, cause ->
            val lang = call.getLanguage()
            // The reason stays here: it can carry details of the database that are nobody's business
            AppLogger.error("Routing", "${call.request.httpMethod.value} ${call.request.path()} failed", cause)

            call.respond(
                HttpStatusCode.InternalServerError,
                GenericResponse(
                    success = false,
                    message = Messages.get(Constants.Messages.ERROR_INTERNAL_SERVER, lang)
                )
            )
        }
    }

    routing {
        userRoutes(userService, google, mediaService)
        currencyRoutes()
        expenseRoutes(expenseService)
        groupRoutes(groupService, balanceService)
        settlementRoutes(settlementService)
        activityLogRoutes(activityLogService)
        mediaRoutes(mediaService, userService, expenseService)
        liveRoutes()
        noticeRoutes(notices, hasFirebase = firebase != null)
        recurringRoutes(recurring)
        inviteRoutes()
        legalRoutes()
        homeRoute()
        copyRoute()
        get("/health") { call.respond(HttpStatusCode.OK, "OK") }
    }
}