package com.jrb.models

import kotlinx.serialization.Serializable

@Serializable
data class ActivityLogDto(
    val id: String,
    val groupId: String,
    val userId: String,
    val actorName: String?, // Account name of the person who did it; still available after they leave the group
    val entityType: String,
    val entityId: String,
    val action: String,
    val changesSummary: String?,
    val createdAt: Long,
    // What an edit has changed
    val changes: List<ChangeDto> = emptyList(),
    // Of the lines about a payment: who paid whom and how much, also when it was undone later
    val payment: ActivityPaymentDto? = null
)

@Serializable
data class ActivityPaymentDto(val payerId: String, val receiverId: String, val amount: Double, val method: String)

/** [field]: description, amount, payer, date, category or shares. The amounts go in units, the dates in milliseconds. */
@Serializable
data class ChangeDto(val field: String, val before: String? = null, val after: String? = null)