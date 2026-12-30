package com.jrb.services

import com.jrb.utils.rethrowIfExpected
import com.jrb.utils.rejectNotFound
import com.jrb.utils.RequestValidation.toUuidOrReject
import com.jrb.utils.RequestValidation
import com.jrb.db.GroupInvitationsTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.ActivityLogsTable
import com.jrb.db.GroupsTable
import com.jrb.db.UsersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.AddGroupMembersRequest
import com.jrb.models.CreateGroupRequest
import com.jrb.models.CreateMemberRequest
import com.jrb.models.GroupDto
import com.jrb.models.GroupMemberDto
import com.jrb.models.ClaimableMemberDto
import com.jrb.models.CreateInvitationRequest
import com.jrb.models.InvitationDto
import com.jrb.models.InvitationPreviewDto
import com.jrb.models.JoinGroupRequest
import com.jrb.models.UpdateGroupRequest
import com.jrb.notifications.Notices
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.utils.Constants
import com.jrb.utils.LiveUpdates
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.SecurityUtils
import com.jrb.utils.rejectBadRequest
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.security.SecureRandom
import java.util.UUID

class GroupService {

    private val tag = Constants.Logging.GROUP_SERVICE_TAG

    suspend fun createGroup(authenticatedUserId: UUID, request: CreateGroupRequest): GroupDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()
                RequestValidation.requireValidGroup(request.name, request.icon)
                RequestValidation.requireValidCurrency(request.currency)
                val newGroupId = request.id.toUuidOrReject()

                // Verify if group ID already exists
                val exists = GroupsTable.selectAll().where { GroupsTable.id eq newGroupId }.count() > 0
                if (exists) {
                    throw DuplicateEntityException(DuplicateErrorCode.GROUP_ID_ALREADY_EXISTS)
                }

                GroupsTable.insert {
                    it[id] = newGroupId
                    it[name] = request.name
                    it[currency] = request.currency
                    it[icon] = request.icon
                    it[createdById] = authenticatedUserId
                    it[createdAt] = RequestValidation.sensibleDate(request.createdAt, now)
                    it[updatedAt] = now
                }

                val creatorName = UsersTable
                    .selectAll().where { UsersTable.id eq authenticatedUserId }
                    .single()[UsersTable.name]
                val ownEntry = request.initialMembers.firstOrNull { it.userId == authenticatedUserId.toString() }
                val creator = CreateMemberRequest(
                    userId = authenticatedUserId.toString(), name = creatorName, id = ownEntry?.id
                )
                val otherMembers = request.initialMembers.filterNot { it.userId == creator.userId }

                val registeredUserIds = otherMembers.mapNotNull { it.userId }
                if (registeredUserIds.size != registeredUserIds.distinct().size) {
                    throw DuplicateEntityException(DuplicateErrorCode.USER_ALREADY_IN_GROUP)
                }

                val memberDtos = (listOf(creator) + otherMembers).map { memberReq ->
                    insertMemberAndGetDto(newGroupId, memberReq, now, isNewGroup = true)
                }

                AuditUtils.logAction(
                    groupId = newGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_GROUP,
                    entityId = newGroupId,
                    action = Constants.Audit.ACTION_CREATE,
                    timestamp = now
                )
                // The people added together with the group are in the log too, apart from its creator
                memberDtos.filter { it.userId != authenticatedUserId.toString() }.forEach { member ->
                    AuditUtils.logAction(
                        groupId = newGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_MEMBER,
                        entityId = UUID.fromString(member.id),
                        action = Constants.Audit.ACTION_CREATE,
                        timestamp = now,
                        changesSummary = member.name
                    )
                }

                AppLogger.info(tag, Constants.Logging.LogMessages.GROUP_CREATE_SUCCESS.format(request.id))

                GroupDto(
                    id = request.id,
                    name = request.name,
                    currency = request.currency,
                    icon = request.icon,
                    createdById = authenticatedUserId.toString(),
                    createdAt = request.createdAt,
                    updatedAt = now,
                    members = memberDtos
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.GROUP_CREATE_ERROR.format(request.id), e)
            null
        }
    }

    suspend fun getGroupsForUser(
        authenticatedUserId: UUID,
        includeDeleted: Boolean = false,
        since: Long = 0L
    ): List<GroupDto>? {
        return try {
            dbQuery {
                val userGroupIds = GroupMembersTable
                    .selectAll().where {
                        var condition = (GroupMembersTable.userId eq authenticatedUserId)
                        if (!includeDeleted) {
                            condition = condition and GroupMembersTable.deletedAt.isNull()
                        }
                        condition
                    }
                    .map { it[GroupMembersTable.groupId] }
                    .distinct()

                if (userGroupIds.isEmpty()) {
                    return@dbQuery emptyList()
                }

                val groupsRows = GroupsTable
                    .selectAll().where {
                        var condition = (GroupsTable.id inList userGroupIds) and (GroupsTable.updatedAt greaterEq since)
                        if (!includeDeleted) {
                            condition = condition and GroupsTable.deletedAt.isNull()
                        }
                        condition
                    }

                val allMembersRows = GroupMembersTable
                    .selectAll().where {
                        var condition = (GroupMembersTable.groupId inList userGroupIds) and (GroupMembersTable.updatedAt greaterEq since)
                        if (!includeDeleted) {
                            condition = condition and GroupMembersTable.deletedAt.isNull()
                        }
                        condition
                    }

                val allMembers = allMembersRows.toList()
                val avatars = avatarUrlsByUser(allMembers)
                val membersByGroup = allMembers.groupBy { it[GroupMembersTable.groupId] }

                val revisions = revisionsOf(userGroupIds)

                groupsRows.map { groupRow ->
                    val groupId = groupRow[GroupsTable.id]
                    groupRow.toGroupDto(membersByGroup[groupId].orEmpty().map { it.toMemberDto(avatars) }).copy(
                        revision = revisions[groupId],
                        isArchived = membersByGroup[groupId].orEmpty().any { it[GroupMembersTable.userId] == authenticatedUserId && it[GroupMembersTable.archivedAt] != null }
                    )
                }
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.GROUP_FETCH_ERROR.format(authenticatedUserId), e)
            null
        }
    }

    suspend fun updateGroup(authenticatedUserId: UUID, targetGroupId: UUID, request: UpdateGroupRequest): GroupDto? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                RequestValidation.requireValidGroup(request.name, request.icon)
                val now = System.currentTimeMillis()

                val updatedRows = GroupsTable.update({
                    (GroupsTable.id eq targetGroupId) and GroupsTable.deletedAt.isNull()
                }) {
                    it[name] = request.name
                    it[icon] = request.icon
                    it[updatedAt] = now
                }

                if (updatedRows == 0) {
                    rejectNotFound(Constants.Messages.GROUP_NOT_FOUND)
                }
                request.weights?.let { setWeights(targetGroupId, it, now) }

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_GROUP,
                    entityId = targetGroupId,
                    action = Constants.Audit.ACTION_UPDATE,
                    timestamp = now
                )

                AppLogger.info(tag, Constants.Logging.LogMessages.GROUP_UPDATE_SUCCESS.format(targetGroupId))

                loadGroupDto(targetGroupId)
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.GROUP_UPDATE_ERROR.format(targetGroupId), e)
            null
        }
    }

    // The part of whoever comes in: with 60 and 40, a 1 would be nothing. MUST be called inside a dbQuery block
    private fun smallestWeight(groupId: UUID): Double = GroupMembersTable
        .select(GroupMembersTable.weight)
        .where { (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull() and GroupMembersTable.leftAt.isNull() }
        .map { it[GroupMembersTable.weight] }.filter { it > 0 }.minOrNull() ?: 1.0

    private fun requireSensibleWeight(weight: Double) {
        if (!weight.isFinite() || weight < 0.0 || weight > Constants.Validation.MAX_WEIGHT) rejectBadRequest()
    }

    // MUST be called inside a dbQuery block
    private fun setWeights(groupId: UUID, weights: Map<String, Double>, now: Long) {
        val byMember = weights.mapKeys { it.key.toUuidOrReject() }
        byMember.values.forEach(::requireSensibleWeight)
        if (byMember.values.none { it > 0.0 }) rejectBadRequest()
        RequestValidation.ensureActiveMembers(groupId, byMember.keys)
        byMember.forEach { (memberId, weight) ->
            GroupMembersTable.update({ GroupMembersTable.id eq memberId }) {
                it[this.weight] = weight
                it[updatedAt] = now
            }
        }
    }

    /** Puts the group away from the list of this person, or brings it back. The others do not notice. */
    suspend fun setArchived(authenticatedUserId: UUID, targetGroupId: UUID, isArchived: Boolean) = dbQuery {
        SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
        GroupMembersTable.update({
            (GroupMembersTable.groupId eq targetGroupId) and (GroupMembersTable.userId eq authenticatedUserId) and GroupMembersTable.deletedAt.isNull()
        }) { it[archivedAt] = if (isArchived) System.currentTimeMillis() else null }
    }

    /** Whether this person wants to confirm the payments others make to them. What is already waiting goes on waiting. */
    suspend fun setPaymentReview(authenticatedUserId: UUID, targetGroupId: UUID, reviewsPayments: Boolean) = dbQuery {
        SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
        reviewPayments(authenticatedUserId, targetGroupId, reviewsPayments)
        LiveUpdates.groupChanged(targetGroupId)
    }

    private fun reviewPayments(userId: UUID, groupId: UUID, reviews: Boolean) {
        GroupMembersTable.update({
            (GroupMembersTable.groupId eq groupId) and (GroupMembersTable.userId eq userId) and GroupMembersTable.deletedAt.isNull()
        }) { it[reviewsPayments] = reviews }
    }

    suspend fun addMembersToGroup(authenticatedUserId: UUID, targetGroupId: UUID, request: AddGroupMembersRequest): List<GroupMemberDto>? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                val now = System.currentTimeMillis()

                val newMembers = request.members.map { memberReq ->
                    // The same request again, because its answer was lost: this one is already in
                    val chosenId = memberReq.id?.toUuidOrReject(Constants.Messages.INVALID_USER_ID)
                    if (chosenId != null) {
                        memberOf(targetGroupId, chosenId)?.let { return@map it }
                    }

                    // Check if the registered user is already a member of the group
                    if (memberReq.userId != null) {
                        val userUuid = memberReq.userId.toUuidOrReject(Constants.Messages.INVALID_USER_ID)
                        val userAlreadyInGroup = GroupMembersTable.selectAll().where {
                            (GroupMembersTable.groupId eq targetGroupId) and
                                    (GroupMembersTable.userId eq userUuid) and
                                    GroupMembersTable.deletedAt.isNull()
                        }.count() > 0

                        if (userAlreadyInGroup) {
                            throw DuplicateEntityException(DuplicateErrorCode.USER_ALREADY_IN_GROUP)
                        }
                    }

                    // Backend generates the unique ID for the new member
                    val memberId = UUID.randomUUID()

                    val dto = insertMemberAndGetDto(targetGroupId, memberReq, now, memberId)

                    AuditUtils.logAction(
                        groupId = targetGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_MEMBER,
                        entityId = UUID.fromString(dto.id),
                        action = Constants.Audit.ACTION_CREATE,
                        timestamp = now,
                        changesSummary = dto.name
                    )

                    dto
                }

                AppLogger.info(tag, Constants.Logging.LogMessages.MEMBER_ADD_SUCCESS.format(targetGroupId))
                newMembers
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.MEMBER_ADD_ERROR.format(targetGroupId), e)
            null
        }
    }

    suspend fun removeMemberFromGroup(authenticatedUserId: UUID, targetGroupId: UUID, memberIdToRemove: UUID): Boolean {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                // Only who created the group sends people away, and never themself: leaving is another action
                val creatorId = GroupsTable.selectAll().where { GroupsTable.id eq targetGroupId }.single()[GroupsTable.createdById]
                if (creatorId != authenticatedUserId) throw SecurityException(Constants.Messages.UNAUTHORIZED_ACCESS)
                val memberRow = GroupMembersTable.selectAll().where {
                    (GroupMembersTable.id eq memberIdToRemove) and (GroupMembersTable.groupId eq targetGroupId) and
                            GroupMembersTable.deletedAt.isNull()
                }.singleOrNull() ?: rejectNotFound(Constants.Messages.MEMBER_NOT_FOUND)
                if (memberRow[GroupMembersTable.userId] == authenticatedUserId) throw SecurityException(Constants.Messages.UNAUTHORIZED_ACCESS)
                val now = System.currentTimeMillis()

                val updatedRows = GroupMembersTable.update({
                    (GroupMembersTable.id eq memberIdToRemove) and
                            (GroupMembersTable.groupId eq targetGroupId) and
                            GroupMembersTable.deletedAt.isNull()
                }) {
                    it[deletedAt] = now
                    it[updatedAt] = now
                }

                if (updatedRows > 0) {
                    memberRow[GroupMembersTable.userId]?.let { LiveUpdates.leftGroup(targetGroupId, it) }
                    AuditUtils.logAction(
                        groupId = targetGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_MEMBER,
                        entityId = memberIdToRemove,
                        action = Constants.Audit.ACTION_DELETE,
                        timestamp = now,
                        changesSummary = memberRow[GroupMembersTable.name]
                    )
                    AppLogger.info(tag, Constants.Logging.LogMessages.MEMBER_REMOVE_SUCCESS.format(memberIdToRemove, targetGroupId))
                    true
                } else {
                    rejectNotFound(Constants.Messages.MEMBER_NOT_FOUND)
                }
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.MEMBER_REMOVE_ERROR.format(memberIdToRemove, targetGroupId), e)
            false
        }
    }

    // The user stops being a member but stays in the group as a former member with the same name and
    // records, so the balances of the others do not change.
    suspend fun leaveGroup(authenticatedUserId: UUID, targetGroupId: UUID): Boolean {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                val now = System.currentTimeMillis()

                val registeredMembers = GroupMembersTable.selectAll().where {
                    (GroupMembersTable.groupId eq targetGroupId) and
                            GroupMembersTable.userId.isNotNull() and
                            GroupMembersTable.deletedAt.isNull()
                }.count()

                val memberId = GroupMembersTable.selectAll().where {
                    (GroupMembersTable.groupId eq targetGroupId) and
                            (GroupMembersTable.userId eq authenticatedUserId) and
                            GroupMembersTable.deletedAt.isNull()
                }.single()[GroupMembersTable.id]

                if (registeredMembers <= 1) {
                    // The last registered member closes the group: nobody is left to use it
                    GroupsTable.update({ GroupsTable.id eq targetGroupId }) {
                        it[deletedAt] = now
                        it[updatedAt] = now
                    }
                    GroupInvitationsTable.deleteWhere { GroupInvitationsTable.groupId eq targetGroupId }
                } else {
                    GroupMembersTable.update({ GroupMembersTable.id eq memberId }) {
                        it[userId] = null
                        it[leftAt] = now
                        it[archivedAt] = null
                        it[reviewsPayments] = false
                        it[updatedAt] = now
                    }
                    touchGroup(targetGroupId, now)
                }
                LiveUpdates.leftGroup(targetGroupId, authenticatedUserId)

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_MEMBER,
                    entityId = memberId,
                    action = Constants.Audit.ACTION_LEAVE,
                    timestamp = now
                )
                AppLogger.info(tag, Constants.Logging.LogMessages.GROUP_LEAVE_SUCCESS.format(authenticatedUserId, targetGroupId))
                true
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.GROUP_LEAVE_ERROR.format(authenticatedUserId, targetGroupId), e)
            false
        }
    }

    suspend fun createInvitation(authenticatedUserId: UUID, targetGroupId: UUID, request: CreateInvitationRequest): InvitationDto? {
        if (request.maxUses !in 1..Constants.Invitations.MAX_USES_LIMIT) {
            rejectBadRequest(Constants.Messages.INVALID_MAX_USES)
        }

        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                val now = System.currentTimeMillis()

                // Only one live invitation per group: the new code replaces the previous one
                GroupInvitationsTable.deleteWhere { GroupInvitationsTable.groupId eq targetGroupId }

                var code = generateInvitationCode()
                while (GroupInvitationsTable.selectAll().where { GroupInvitationsTable.code eq code }.count() > 0) {
                    code = generateInvitationCode()
                }

                val expiresAt = now + Constants.Invitations.TTL_MS
                GroupInvitationsTable.insert {
                    it[this.groupId] = targetGroupId
                    it[this.code] = code
                    it[createdById] = authenticatedUserId
                    it[this.expiresAt] = expiresAt
                    it[maxUses] = request.maxUses
                }

                InvitationDto(code = code, expiresAt = expiresAt, maxUses = request.maxUses, uses = 0)
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.INVITATION_CREATE_ERROR.format(targetGroupId), e)
            null
        }
    }

    // The live invitation of the group, so its creator can share it again or knows that a new one replaces it
    suspend fun getInvitation(authenticatedUserId: UUID, targetGroupId: UUID): InvitationDto? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)

                val invitation = GroupInvitationsTable
                    .selectAll().where {
                        (GroupInvitationsTable.groupId eq targetGroupId) and
                                (GroupInvitationsTable.expiresAt greaterEq System.currentTimeMillis())
                    }
                    .singleOrNull() ?: rejectNotFound(Constants.Messages.INVITATION_NOT_FOUND)

                InvitationDto(
                    code = invitation[GroupInvitationsTable.code],
                    expiresAt = invitation[GroupInvitationsTable.expiresAt],
                    maxUses = invitation[GroupInvitationsTable.maxUses],
                    uses = invitation[GroupInvitationsTable.uses]
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.INVITATION_PREVIEW_ERROR, e)
            null
        }
    }

    // Lets the app show the group and the members that can be claimed before the user decides to join
    suspend fun previewInvitation(rawCode: String): InvitationPreviewDto? {
        return try {
            dbQuery {
                val groupId = requireLiveInvitation(rawCode, System.currentTimeMillis())[GroupInvitationsTable.groupId]
                val group = GroupsTable.selectAll().where { GroupsTable.id eq groupId }.single()
                val members = GroupMembersTable
                    .selectAll().where { (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull() }
                    .toList()

                InvitationPreviewDto(
                    groupId = groupId.toString(),
                    groupName = group[GroupsTable.name],
                    icon = group[GroupsTable.icon],
                    memberCount = members.size,
                    claimableMembers = members
                        .filter { it[GroupMembersTable.userId] == null && !it[GroupMembersTable.accountDeleted] }
                        .map { ClaimableMemberDto(it[GroupMembersTable.id].toString(), it[GroupMembersTable.name]) }
                )
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.INVITATION_PREVIEW_ERROR, e)
            null
        }
    }

    suspend fun joinGroup(authenticatedUserId: UUID, request: JoinGroupRequest): GroupDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()
                val invitation = requireLiveInvitation(request.code, now)
                val targetGroupId = invitation[GroupInvitationsTable.groupId]

                val alreadyMember = GroupMembersTable.selectAll().where {
                    (GroupMembersTable.groupId eq targetGroupId) and
                            (GroupMembersTable.userId eq authenticatedUserId) and
                            GroupMembersTable.deletedAt.isNull()
                }.count() > 0
                if (alreadyMember) {
                    throw DuplicateEntityException(DuplicateErrorCode.USER_ALREADY_IN_GROUP)
                }

                // The use is counted only when the join is going to happen, and the condition keeps
                // concurrent joins from going past the limit. A later failure rolls the count back.
                val countedRows = GroupInvitationsTable.update({
                    (GroupInvitationsTable.id eq invitation[GroupInvitationsTable.id]) and
                            (GroupInvitationsTable.uses less GroupInvitationsTable.maxUses)
                }) {
                    it[uses] = uses + 1
                }
                if (countedRows == 0) {
                    rejectNotFound(Constants.Messages.INVITATION_NOT_FOUND)
                }

                val userName = UsersTable.selectAll().where { UsersTable.id eq authenticatedUserId }.single()[UsersTable.name]
                val memberId = if (request.claimMemberId != null) {
                    claimGhostMember(targetGroupId, request.claimMemberId, authenticatedUserId, userName, now)
                } else {
                    val member = insertMemberAndGetDto(
                        targetGroupId,
                        CreateMemberRequest(userId = authenticatedUserId.toString(), name = userName),
                        now
                    )
                    UUID.fromString(member.id)
                }
                reviewPayments(authenticatedUserId, targetGroupId, request.reviewsPayments)
                touchGroup(targetGroupId, now)

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_MEMBER,
                    entityId = memberId,
                    action = Constants.Audit.ACTION_JOIN,
                    timestamp = now
                )
                Notices.joined(targetGroupId, authenticatedUserId)
                AppLogger.info(tag, Constants.Logging.LogMessages.GROUP_JOIN_SUCCESS.format(authenticatedUserId, targetGroupId))

                loadGroupDto(targetGroupId)
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.GROUP_JOIN_ERROR.format(authenticatedUserId), e)
            null
        }
    }

    // An unknown, expired, replaced or used-up code is answered the same way, so codes cannot be probed.
    // MUST be called inside a dbQuery block.
    private fun requireLiveInvitation(rawCode: String, now: Long): ResultRow {
        val code = normalizeInvitationCode(rawCode)
        val invitation = GroupInvitationsTable
            .selectAll().where {
                (GroupInvitationsTable.code eq code) and
                        (GroupInvitationsTable.expiresAt greaterEq now) and
                        (GroupInvitationsTable.uses less GroupInvitationsTable.maxUses)
            }
            .singleOrNull() ?: rejectNotFound(Constants.Messages.INVITATION_NOT_FOUND)

        val groupIsActive = GroupsTable
            .selectAll().where { (GroupsTable.id eq invitation[GroupInvitationsTable.groupId]) and GroupsTable.deletedAt.isNull() }
            .count() > 0
        if (!groupIsActive) {
            rejectNotFound(Constants.Messages.INVITATION_NOT_FOUND)
        }
        return invitation
    }

    // The user becomes an existing ghost member (an unregistered participant or someone who left), which keeps
    // its name and all its expenses and settlements.
    private fun claimGhostMember(groupId: UUID, rawMemberId: String, claimingUserId: UUID, accountName: String, now: Long): UUID {
        val memberId = rawMemberId.toUuidOrReject(Constants.Messages.ERROR_BAD_REQUEST)

        val ghost = GroupMembersTable.selectAll().where {
            (GroupMembersTable.id eq memberId) and
                    (GroupMembersTable.groupId eq groupId) and
                    GroupMembersTable.userId.isNull() and
                    GroupMembersTable.deletedAt.isNull() and
                    (GroupMembersTable.accountDeleted eq false)
        }.singleOrNull() ?: rejectNotFound(Constants.Messages.MEMBER_NOT_FOUND)
        val claimedName = nameAfterClaim(accountName, ghost[GroupMembersTable.name])

        // A member removed earlier keeps the row and the unique slot of this user in the group: detach it first
        GroupMembersTable.update({
            (GroupMembersTable.groupId eq groupId) and
                    (GroupMembersTable.userId eq claimingUserId) and
                    GroupMembersTable.deletedAt.isNotNull()
        }) {
            it[GroupMembersTable.userId] = null
        }

        GroupMembersTable.update({ GroupMembersTable.id eq memberId }) {
            it[GroupMembersTable.userId] = claimingUserId
            it[leftAt] = null
            it[name] = claimedName
            it[updatedAt] = now
        }
        return memberId
    }

    // The group knew this member by another name: it stays in parentheses so nobody gets confused
    private fun nameAfterClaim(accountName: String, previousName: String): String {
        if (accountName.equals(previousName, ignoreCase = true)) return accountName
        val combined = "$accountName ($previousName)"
        return if (combined.length <= Constants.Validation.MEMBER_NAME_MAX_LENGTH) combined else accountName
    }

    private fun generateInvitationCode(): String {
        val random = SecureRandom()
        val alphabet = Constants.Invitations.CODE_ALPHABET
        return buildString {
            repeat(Constants.Invitations.CODE_LENGTH) { append(alphabet[random.nextInt(alphabet.length)]) }
        }
    }

    // Users may type the code in lower case or with separators
    private fun normalizeInvitationCode(rawCode: String): String =
        rawCode.uppercase().filter { it.isLetterOrDigit() }

    // Clients sync groups incrementally through updatedAt, so any change to the members touches the group too
    private fun touchGroup(groupId: UUID, now: Long) {
        GroupsTable.update({ GroupsTable.id eq groupId }) { it[updatedAt] = now }
    }

    // Every change of a group leaves a line in its log, and lines are never taken away. The count tells apart two of the same millisecond
    private fun revisionsOf(groupIds: List<UUID>): Map<UUID, String> {
        val lines = ActivityLogsTable.id.count()
        val latest = ActivityLogsTable.createdAt.max()
        return ActivityLogsTable.select(ActivityLogsTable.groupId, lines, latest)
            .where { ActivityLogsTable.groupId inList groupIds }
            .groupBy(ActivityLogsTable.groupId)
            .associate { it[ActivityLogsTable.groupId] to "${it[lines]}-${it[latest]}" }
    }

    private fun loadGroupDto(groupId: UUID): GroupDto {
        val memberRows = GroupMembersTable
            .selectAll().where { (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull() }
            .toList()
        val avatars = avatarUrlsByUser(memberRows)
        return GroupsTable.selectAll().where { GroupsTable.id eq groupId }.single()
            .toGroupDto(memberRows.map { it.toMemberDto(avatars) })
    }

    private fun avatarUrlsByUser(memberRows: List<ResultRow>): Map<UUID, String> {
        val userIds = memberRows.mapNotNull { it[GroupMembersTable.userId] }.distinct()
        if (userIds.isEmpty()) return emptyMap()
        return UsersTable
            .select(UsersTable.id, UsersTable.avatarUrl)
            .where { (UsersTable.id inList userIds) and UsersTable.avatarUrl.isNotNull() }
            .associate { it[UsersTable.id] to it[UsersTable.avatarUrl].orEmpty() }
    }

    private fun ResultRow.toMemberDto(avatars: Map<UUID, String> = emptyMap()) = GroupMemberDto(
        id = this[GroupMembersTable.id].toString(),
        groupId = this[GroupMembersTable.groupId].toString(),
        userId = this[GroupMembersTable.userId]?.toString(),
        name = this[GroupMembersTable.name],
        accountDeleted = this[GroupMembersTable.accountDeleted],
        leftAt = this[GroupMembersTable.leftAt],
        avatarUrl = this[GroupMembersTable.userId]?.let { avatars[it] },
        weight = this[GroupMembersTable.weight],
        reviewsPayments = this[GroupMembersTable.reviewsPayments],
        updatedAt = this[GroupMembersTable.updatedAt],
        deletedAt = this[GroupMembersTable.deletedAt]
    )

    private fun ResultRow.toGroupDto(members: List<GroupMemberDto>) = GroupDto(
        id = this[GroupsTable.id].toString(),
        name = this[GroupsTable.name],
        currency = this[GroupsTable.currency],
        icon = this[GroupsTable.icon],
        createdById = this[GroupsTable.createdById].toString(),
        createdAt = this[GroupsTable.createdAt],
        updatedAt = this[GroupsTable.updatedAt],
        deletedAt = this[GroupsTable.deletedAt],
        members = members
    )

    private fun memberOf(groupId: UUID, memberId: UUID): GroupMemberDto? = GroupMembersTable
        .selectAll().where {
            (GroupMembersTable.id eq memberId) and (GroupMembersTable.groupId eq groupId) and GroupMembersTable.deletedAt.isNull()
        }
        .singleOrNull()?.let { row -> row.toMemberDto(avatarUrlsByUser(listOf(row))) }

    // A user who was removed earlier gets the old member back, so their previous records stay linked to them
    private fun insertMemberAndGetDto(
        groupId: UUID,
        memberReq: CreateMemberRequest,
        now: Long,
        memberId: UUID = UUID.randomUUID(),
        // Nobody can have been in it before
        isNewGroup: Boolean = false
    ): GroupMemberDto {
        val chosenId = memberReq.id?.toUuidOrReject(Constants.Messages.INVALID_USER_ID)
        // A repeated request must not fail because the member it created before is already there
        chosenId?.takeUnless { isNewGroup }?.let { id ->
            GroupMembersTable.selectAll().where { (GroupMembersTable.id eq id) and (GroupMembersTable.groupId eq groupId) }
                .singleOrNull()?.let { return it.toMemberDto() }
        }
        RequestValidation.requireValidPersonName(
            memberReq.name, Constants.Validation.MEMBER_NAME_MAX_LENGTH, Constants.Messages.INVALID_MEMBER_NAME
        )

        memberReq.weight?.let(::requireSensibleWeight)
        val userUuid = memberReq.userId?.toUuidOrReject(Constants.Messages.INVALID_USER_ID)

        val userRow = userUuid?.let { id ->
            UsersTable.selectAll().where { (UsersTable.id eq id) and UsersTable.deletedAt.isNull() }.singleOrNull()
                ?: rejectNotFound(Constants.Messages.USER_NOT_FOUND)
        }

        val removedMember = userUuid?.takeUnless { isNewGroup }?.let { id ->
            GroupMembersTable.selectAll().where {
                (GroupMembersTable.groupId eq groupId) and
                        (GroupMembersTable.userId eq id) and
                        GroupMembersTable.deletedAt.isNotNull()
            }.singleOrNull()
        }
        val newWeight = memberReq.weight ?: if (isNewGroup) 1.0 else smallestWeight(groupId)
        val effectiveId = removedMember?.get(GroupMembersTable.id) ?: chosenId ?: memberId

        if (removedMember != null) {
            GroupMembersTable.update({ GroupMembersTable.id eq effectiveId }) {
                it[name] = memberReq.name
                it[updatedAt] = now
                it[deletedAt] = null
                memberReq.weight?.let { chosen -> it[weight] = chosen }
                it[archivedAt] = null
                it[reviewsPayments] = false
            }
        } else {
            GroupMembersTable.insert {
                it[id] = effectiveId
                it[this.groupId] = groupId
                it[userId] = userUuid
                it[name] = memberReq.name
                it[weight] = newWeight
                it[updatedAt] = now
            }
        }

        return GroupMemberDto(
            id = effectiveId.toString(),
            groupId = groupId.toString(),
            userId = memberReq.userId,
            name = memberReq.name,
            avatarUrl = userRow?.get(UsersTable.avatarUrl),
            weight = memberReq.weight ?: removedMember?.get(GroupMembersTable.weight) ?: newWeight,
            updatedAt = now
        )
    }
}
