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
    // Changes when anything of the group does: with the same one, the expenses and payments a device has are still good
    val revision: String? = null,
    // Whoever asks has put it away from their list
    val isArchived: Boolean = false,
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
    val leftAt: Long? = null, // The person left the group; clients show a "left" chip next to the name
    val avatarUrl: String? = null, // Profile picture of a registered member
    val weight: Double = 1.0, // Part of the usual split of the group
    val reviewsPayments: Boolean = false, // Confirms the payments that others say they have made to them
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
    val icon: String,
    // The usual split: member id -> weight. Null leaves it as it was
    val weights: Map<String, Double>? = null
)

@Serializable
data class ArchiveGroupRequest(val isArchived: Boolean)

@Serializable
data class PaymentReviewRequest(val reviewsPayments: Boolean)

@Serializable
data class CreateMemberRequest(
    val userId: String?,
    val name: String,
    // Chosen by the client, so what it queued while offline already points at the member that will exist
    val id: String? = null,
    // Their part of the usual split. Null: like the others
    val weight: Double? = null
)

@Serializable
data class AddGroupMembersRequest(
    val members: List<CreateMemberRequest>
)
// Code that lets someone join a group; it expires and a new one replaces it
@Serializable
data class InvitationDto(
    val code: String,
    val expiresAt: Long,
    val maxUses: Int, // How many people can join with this code (chosen by its creator)
    val uses: Int // How many have joined with it so far
)

@Serializable
data class CreateInvitationRequest(
    val maxUses: Int
)

// What someone sees before joining: the group and the members they could be (former and ghost members)
@Serializable
data class InvitationPreviewDto(
    val groupId: String,
    val groupName: String,
    val icon: String,
    val memberCount: Int,
    val claimableMembers: List<ClaimableMemberDto>
)

@Serializable
data class ClaimableMemberDto(
    val id: String,
    val name: String
)

// claimMemberId: id of a ghost member of the group that the user says they are; the user takes it over
// with all its expenses instead of getting a new member
@Serializable
data class JoinGroupRequest(
    val code: String,
    val claimMemberId: String? = null,
    // Whether they want to confirm the payments made to them
    val reviewsPayments: Boolean = false
)
