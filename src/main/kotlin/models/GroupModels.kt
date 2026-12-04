package com.jrb.models

import com.jrb.db.DEFAULT_GROUP_ICON
import kotlinx.serialization.Serializable

// ==========================================
// DTOs (Data Transfer Objects) - What we send to the app
// ==========================================

@Serializable
data class GroupDto(
    val id: String,
    val name: String,
    val currency: String,
    val icon: String,
    val createdById: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    // Optional list of members to send everything in a single request
    val members: List<GroupMemberDto> = emptyList()
)

@Serializable
data class GroupMemberDto(
    val id: String,
    val groupId: String,
    val userId: String?, // Null if it's a ghost user
    val name: String,
    val accountDeleted: Boolean = false, // The person deleted their account; the name is an anonymous placeholder
    val updatedAt: Long,
    val deletedAt: Long? = null
)

// ==========================================
// REQUESTS - What the mobile app sends to us
// ==========================================

@Serializable
data class CreateGroupRequest(
    val id: String, // Mobile generates the UUID for offline-first support
    val name: String,
    val currency: String,
    val icon: String = DEFAULT_GROUP_ICON,
    val createdAt: Long,
    // The members that are added at the time of creation (e.g., the creator + friends)
    val initialMembers: List<CreateMemberRequest>
)

@Serializable
data class UpdateGroupRequest(
    val name: String,
    val icon: String
)

@Serializable
data class CreateMemberRequest(
    val userId: String?,
    val name: String
)

@Serializable
data class AddGroupMembersRequest(
    val members: List<CreateMemberRequest>
)