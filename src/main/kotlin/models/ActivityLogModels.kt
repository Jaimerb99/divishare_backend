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
    val createdAt: Long
)