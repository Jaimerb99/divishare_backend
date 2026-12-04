package com.jrb.models

import kotlinx.serialization.Serializable

// Positive amount: the group owes this member. Negative: the member owes the group.
@Serializable
data class MemberBalanceDto(
    val memberId: String,
    val amount: Double
)

// Suggested payment that settles the group with the fewest transfers
@Serializable
data class TransferDto(
    val fromMemberId: String,
    val toMemberId: String,
    val amount: Double
)

@Serializable
data class BalanceDto(
    val groupId: String,
    val currency: String,
    val computedAt: Long,
    val balances: List<MemberBalanceDto>,
    val transfers: List<TransferDto>
)
