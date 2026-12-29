package com.jrb.routes

import com.jrb.models.ArchiveGroupRequest
import com.jrb.models.AddGroupMembersRequest
import com.jrb.models.CreateGroupRequest
import com.jrb.models.CreateInvitationRequest
import com.jrb.models.JoinGroupRequest
import com.jrb.models.PaymentReviewRequest
import com.jrb.models.UpdateGroupRequest
import com.jrb.services.BalanceService
import com.jrb.services.GroupService
import com.jrb.utils.Constants
import com.jrb.utils.Messages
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

fun Route.groupRoutes(groupService: GroupService, balanceService: BalanceService) {

    authenticate(Constants.Security.AUTH_JWT_NAME) {

        route("/groups") {

            post {
                val lang = call.getLanguage()

                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post

                val request = try {
                    call.receive<CreateGroupRequest>()
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                    return@post
                }

                val createdGroup = groupService.createGroup(authenticatedUserId, request)

                if (createdGroup != null) {
                    call.respond(HttpStatusCode.Created, createdGroup)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.GROUP_CREATION_FAILED, lang))
                }
            }

            get {
                val lang = call.getLanguage()

                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@get

                val groups = groupService.getGroupsForUser(authenticatedUserId)

                if (groups != null) {
                    call.respond(HttpStatusCode.OK, groups)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.GROUP_FETCH_FAILED, lang))
                }
            }

            put("/{groupId}") {
                val lang = call.getLanguage()

                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@put
                val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@put

                val request = try {
                    call.receive<UpdateGroupRequest>()
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                    return@put
                }

                val updatedGroup = groupService.updateGroup(authenticatedUserId, targetGroupId, request)

                if (updatedGroup != null) {
                    call.respond(HttpStatusCode.OK, updatedGroup)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.GROUP_UPDATE_FAILED, lang))
                }
            }

            put("/{groupId}/archived") {
                val lang = call.getLanguage()
                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@put
                val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@put
                val request = try {
                    call.receive<ArchiveGroupRequest>()
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                    return@put
                }
                groupService.setArchived(authenticatedUserId, targetGroupId, request.isArchived)
                call.respond(HttpStatusCode.NoContent)
            }

            put("/{groupId}/payment-review") {
                val lang = call.getLanguage()
                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@put
                val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@put
                val request = try {
                    call.receive<PaymentReviewRequest>()
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                    return@put
                }
                groupService.setPaymentReview(authenticatedUserId, targetGroupId, request.reviewsPayments)
                call.respond(HttpStatusCode.NoContent)
            }

            post("/join") {
                val lang = call.getLanguage()

                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post

                val request = try {
                    call.receive<JoinGroupRequest>()
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                    return@post
                }

                val group = groupService.joinGroup(authenticatedUserId, request)

                if (group != null) {
                    call.respond(HttpStatusCode.OK, group)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.GROUP_JOIN_FAILED, lang))
                }
            }

            get("/join/{code}") {
                val lang = call.getLanguage()

                call.getAuthenticatedUserIdOrRespond(lang) ?: return@get

                val preview = groupService.previewInvitation(call.parameters["code"].orEmpty())

                if (preview != null) {
                    call.respond(HttpStatusCode.OK, preview)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.INVITATION_PREVIEW_FAILED, lang))
                }
            }

            post("/{groupId}/leave") {
                val lang = call.getLanguage()

                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post
                val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@post

                if (groupService.leaveGroup(authenticatedUserId, targetGroupId)) {
                    call.respond(HttpStatusCode.NoContent)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.GROUP_LEAVE_FAILED, lang))
                }
            }

            route("/{groupId}/invitation") {

                post {
                    val lang = call.getLanguage()

                    val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post
                    val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@post

                    val request = try {
                        call.receive<CreateInvitationRequest>()
                    } catch (e: Exception) {
                        call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                        return@post
                    }

                    val invitation = groupService.createInvitation(authenticatedUserId, targetGroupId, request)

                    if (invitation != null) {
                        call.respond(HttpStatusCode.Created, invitation)
                    } else {
                        call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.INVITATION_CREATE_FAILED, lang))
                    }
                }

                get {
                    val lang = call.getLanguage()

                    val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@get
                    val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@get

                    val invitation = groupService.getInvitation(authenticatedUserId, targetGroupId)

                    if (invitation != null) {
                        call.respond(HttpStatusCode.OK, invitation)
                    } else {
                        call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.INVITATION_PREVIEW_FAILED, lang))
                    }
                }
            }

            get("/{groupId}/balance") {
                val lang = call.getLanguage()

                val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@get
                val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@get

                val balance = balanceService.getGroupBalance(authenticatedUserId, targetGroupId)

                if (balance != null) {
                    call.respond(HttpStatusCode.OK, balance)
                } else {
                    call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.BALANCE_FETCH_FAILED, lang))
                }
            }

            route("/{groupId}/members") {

                post {
                    val lang = call.getLanguage()

                    val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@post
                    val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@post

                    val request = try {
                        call.receive<AddGroupMembersRequest>()
                    } catch (e: Exception) {
                        call.respond(HttpStatusCode.BadRequest, Messages.get(Constants.Messages.INVALID_REQUEST_BODY, lang))
                        return@post
                    }

                    val addedMembers = groupService.addMembersToGroup(authenticatedUserId, targetGroupId, request)

                    if (addedMembers != null) {
                        call.respond(HttpStatusCode.Created, addedMembers)
                    } else {
                        call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.MEMBER_ADD_FAILED, lang))
                    }
                }

                delete("/{memberId}") {
                    val lang = call.getLanguage()

                    val authenticatedUserId = call.getAuthenticatedUserIdOrRespond(lang) ?: return@delete
                    val targetGroupId = call.getUuidPathParameterOrRespond("groupId", Constants.Messages.INVALID_GROUP_ID, lang) ?: return@delete
                    val memberIdToRemove = call.getUuidPathParameterOrRespond("memberId", Constants.Messages.ERROR_BAD_REQUEST, lang) ?: return@delete

                    val success = groupService.removeMemberFromGroup(authenticatedUserId, targetGroupId, memberIdToRemove)

                    if (success) {
                        call.respond(HttpStatusCode.NoContent)
                    } else {
                        call.respond(HttpStatusCode.InternalServerError, Messages.get(Constants.Messages.MEMBER_REMOVE_FAILED, lang))
                    }
                }
            }
        }
    }
}