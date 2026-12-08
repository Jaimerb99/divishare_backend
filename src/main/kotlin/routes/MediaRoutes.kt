package com.jrb.routes

import com.jrb.models.GenericResponse
import com.jrb.models.UploadAvatarRequest
import com.jrb.services.UserService
import com.jrb.models.UploadReceiptImageRequest
import com.jrb.models.UploadResponse
import com.jrb.services.ExpenseService
import com.jrb.services.MediaService
import com.jrb.utils.Constants
import com.jrb.utils.ImageValidation
import com.jrb.utils.Messages
import com.jrb.utils.RequestValidation.toUuidOrReject
import com.jrb.utils.SecurityUtils
import com.jrb.utils.getAuthenticatedUserIdOrRespond
import com.jrb.utils.getLanguage
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

private const val MEDIA_TAG = "MediaRoutes"

fun Route.mediaRoutes(mediaService: MediaService, userService: UserService, expenseService: ExpenseService) {

    authenticate(Constants.Security.AUTH_JWT_NAME) {

        route("/media") {

            // The folder is fixed by the server: letting the client choose it would allow overwriting other files
            post("/upload") {
                val lang = call.getLanguage()
                val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post

                val request = call.receiveOrBadRequest<UploadReceiptImageRequest>() ?: return@post

                // Only the members of the group of the expense can attach a receipt to it
                val expenseId = request.expenseId.toUuidOrReject(Constants.Messages.ERROR_BAD_REQUEST)
                SecurityUtils.ensureUserCanAccessExpense(userId, expenseId, MEDIA_TAG)

                val fileBytes = ImageValidation.decodeOrReject(request.base64Image)
                call.respondUpload(mediaService, fileBytes, Constants.CloudinaryConfig.FOLDER_RECEIPTS, expenseId.toString()) { url ->
                    expenseService.setReceiptUrl(userId, expenseId, url)
                }
            }

            get("/receipt/{expenseId}") {
                val lang = call.getLanguage()
                val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@get

                val expenseId = call.parameters["expenseId"].orEmpty().toUuidOrReject(Constants.Messages.ERROR_BAD_REQUEST)
                SecurityUtils.ensureUserCanAccessExpense(userId, expenseId, MEDIA_TAG)

                // Redirect the client to download the raw bytes directly
                call.respondRedirect(mediaService.getReceiptUrl(expenseId.toString()), permanent = false)
            }

            post("/avatar/upload") {
                val lang = call.getLanguage()

                // The user id comes from the token, so a user can only change their own picture
                val userId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post

                val request = call.receiveOrBadRequest<UploadAvatarRequest>() ?: return@post

                val fileBytes = ImageValidation.decodeOrReject(request.base64Image)
                call.respondUpload(mediaService, fileBytes, Constants.CloudinaryConfig.FOLDER_AVATARS, userId.toString()) { url ->
                    userService.updateAvatarUrl(userId, url)
                }
            }

            get("/avatar/{targetUserId}") {
                val lang = call.getLanguage()
                call.getAuthenticatedUserIdOrRespond(lang) ?: return@get

                val targetUserId = call.parameters["targetUserId"].orEmpty().toUuidOrReject(Constants.Messages.ERROR_BAD_REQUEST)

                call.respondRedirect(
                    mediaService.getFileUrl(targetUserId.toString(), Constants.CloudinaryConfig.FOLDER_AVATARS),
                    permanent = false
                )
            }
        }
    }
}

private suspend inline fun <reified T : Any> ApplicationCall.receiveOrBadRequest(): T? =
    try {
        receive<T>()
    } catch (e: Exception) {
        respond(
            HttpStatusCode.BadRequest,
            GenericResponse(success = false, message = Messages.get(Constants.Messages.INVALID_REQUEST_BODY, getLanguage()))
        )
        null
    }

private suspend fun ApplicationCall.respondUpload(
    mediaService: MediaService,
    fileBytes: ByteArray,
    folder: String,
    publicId: String,
    onUploaded: suspend (imageUrl: String) -> Unit = {}
) {
    val lang = getLanguage()
    val imageUrl = mediaService.uploadImage(fileBytes = fileBytes, folder = folder, publicId = publicId)

    if (imageUrl != null) {
        onUploaded(imageUrl)
        respond(
            HttpStatusCode.OK,
            UploadResponse(
                success = true,
                message = Messages.get(Constants.Messages.IMAGE_UPLOAD_SUCCESS, lang),
                imageUrl = imageUrl
            )
        )
    } else {
        respond(
            HttpStatusCode.InternalServerError,
            GenericResponse(success = false, message = Messages.get(Constants.Messages.IMAGE_UPLOAD_ERROR, lang))
        )
    }
}
