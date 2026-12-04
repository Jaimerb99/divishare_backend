package com.jrb.services

import com.jrb.utils.rethrowIfExpected
import com.jrb.utils.rejectNotFound
import com.jrb.utils.RequestValidation.toUuidOrReject
import com.jrb.utils.RequestValidation
import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.UsersTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.models.AddGroupMembersRequest
import com.jrb.models.CreateGroupRequest
import com.jrb.models.CreateMemberRequest
import com.jrb.models.GroupDto
import com.jrb.models.GroupMemberDto
import com.jrb.models.UpdateGroupRequest
import com.jrb.utils.AppLogger
import com.jrb.utils.AuditUtils
import com.jrb.utils.Constants
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.SecurityUtils
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.select
import org.jetbrains.exposed.sql.update
import java.util.UUID

class GroupService {

    private val tag = Constants.Logging.GROUP_SERVICE_TAG

    suspend fun createGroup(authenticatedUserId: UUID, request: CreateGroupRequest): GroupDto? {
        return try {
            dbQuery {
                val now = System.currentTimeMillis()
                RequestValidation.requireValidGroup(request.name, request.icon)
                val newGroupId = request.id.toUuidOrReject()

                // Verify if group ID already exists
                val exists = GroupsTable.select { GroupsTable.id eq newGroupId }.count() > 0
                if (exists) {
                    throw DuplicateEntityException(DuplicateErrorCode.GROUP_ID_ALREADY_EXISTS)
                }

                GroupsTable.insert {
                    it[id] = newGroupId
                    it[name] = request.name
                    it[currency] = request.currency
                    it[icon] = request.icon
                    it[createdById] = authenticatedUserId
                    it[createdAt] = request.createdAt
                    it[updatedAt] = now
                }

                val creatorName = UsersTable
                    .select { UsersTable.id eq authenticatedUserId }
                    .single()[UsersTable.name]
                val creator = CreateMemberRequest(userId = authenticatedUserId.toString(), name = creatorName)
                val otherMembers = request.initialMembers.filterNot { it.userId == creator.userId }

                val registeredUserIds = otherMembers.mapNotNull { it.userId }
                if (registeredUserIds.size != registeredUserIds.distinct().size) {
                    throw DuplicateEntityException(DuplicateErrorCode.USER_ALREADY_IN_GROUP)
                }

                val memberDtos = (listOf(creator) + otherMembers).map { memberReq ->
                    insertMemberAndGetDto(newGroupId, memberReq, now)
                }

                AuditUtils.logAction(
                    groupId = newGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_GROUP,
                    entityId = newGroupId,
                    action = Constants.Audit.ACTION_CREATE,
                    timestamp = now
                )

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
                    .select {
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
                    .select {
                        var condition = (GroupsTable.id inList userGroupIds) and (GroupsTable.updatedAt greaterEq since)
                        if (!includeDeleted) {
                            condition = condition and GroupsTable.deletedAt.isNull()
                        }
                        condition
                    }

                val allMembersRows = GroupMembersTable
                    .select {
                        var condition = (GroupMembersTable.groupId inList userGroupIds) and (GroupMembersTable.updatedAt greaterEq since)
                        if (!includeDeleted) {
                            condition = condition and GroupMembersTable.deletedAt.isNull()
                        }
                        condition
                    }

                val membersByGroup = allMembersRows.groupBy { it[GroupMembersTable.groupId] }

                groupsRows.map { groupRow ->
                    val members = membersByGroup[groupRow[GroupsTable.id]].orEmpty().map { it.toMemberDto() }
                    groupRow.toGroupDto(members)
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

                AuditUtils.logAction(
                    groupId = targetGroupId,
                    userId = authenticatedUserId,
                    entityType = Constants.Audit.ENTITY_GROUP,
                    entityId = targetGroupId,
                    action = Constants.Audit.ACTION_UPDATE,
                    timestamp = now
                )

                AppLogger.info(tag, Constants.Logging.LogMessages.GROUP_UPDATE_SUCCESS.format(targetGroupId))

                val members = GroupMembersTable
                    .select { (GroupMembersTable.groupId eq targetGroupId) and GroupMembersTable.deletedAt.isNull() }
                    .map { it.toMemberDto() }

                GroupsTable.select { GroupsTable.id eq targetGroupId }.single().toGroupDto(members)
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.GROUP_UPDATE_ERROR.format(targetGroupId), e)
            null
        }
    }

    suspend fun addMembersToGroup(authenticatedUserId: UUID, targetGroupId: UUID, request: AddGroupMembersRequest): List<GroupMemberDto>? {
        return try {
            dbQuery {
                SecurityUtils.ensureUserIsGroupMember(authenticatedUserId, targetGroupId, tag)
                val now = System.currentTimeMillis()

                val newMembers = request.members.map { memberReq ->
                    // Check if the registered user is already a member of the group
                    if (memberReq.userId != null) {
                        val userUuid = memberReq.userId.toUuidOrReject(Constants.Messages.INVALID_USER_ID)
                        val userAlreadyInGroup = GroupMembersTable.select {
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
                        entityId = memberId,
                        action = Constants.Audit.ACTION_JOIN,
                        timestamp = now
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
                    AuditUtils.logAction(
                        groupId = targetGroupId,
                        userId = authenticatedUserId,
                        entityType = Constants.Audit.ENTITY_MEMBER,
                        entityId = memberIdToRemove,
                        action = Constants.Audit.ACTION_LEAVE,
                        timestamp = now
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

    private fun ResultRow.toMemberDto() = GroupMemberDto(
        id = this[GroupMembersTable.id].toString(),
        groupId = this[GroupMembersTable.groupId].toString(),
        userId = this[GroupMembersTable.userId]?.toString(),
        name = this[GroupMembersTable.name],
        accountDeleted = this[GroupMembersTable.accountDeleted],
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

    private fun insertMemberAndGetDto(
        groupId: UUID,
        memberReq: CreateMemberRequest,
        now: Long,
        memberId: UUID = UUID.randomUUID()
    ): GroupMemberDto {
        RequestValidation.requireValidName(
            memberReq.name, Constants.Validation.MEMBER_NAME_MAX_LENGTH, Constants.Messages.INVALID_MEMBER_NAME
        )

        val userUuid = memberReq.userId?.toUuidOrReject(Constants.Messages.INVALID_USER_ID)

        if (userUuid != null) {
            val userExists = UsersTable.select {
                (UsersTable.id eq userUuid) and UsersTable.deletedAt.isNull()
            }.count() > 0
            if (!userExists) {
                rejectNotFound(Constants.Messages.USER_NOT_FOUND)
            }
        }

        GroupMembersTable.insert {
            it[id] = memberId
            it[this.groupId] = groupId
            it[userId] = userUuid
            it[name] = memberReq.name
            it[updatedAt] = now
        }

        return GroupMemberDto(
            id = memberId.toString(),
            groupId = groupId.toString(),
            userId = memberReq.userId,
            name = memberReq.name,
            updatedAt = now
        )
    }
}