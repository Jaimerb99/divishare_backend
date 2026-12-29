package com.jrb.models

import kotlinx.serialization.Serializable

@Serializable
enum class RepeatPeriod { WEEKLY, MONTHLY, YEARLY }

@Serializable
data class RecurringExpenseDto(
    val id: String,
    val paidById: String,
    val description: String,
    val amount: Double,
    val category: String,
    val period: RepeatPeriod,
    val nextAt: Long
)

@Serializable
data class RecurringShare(val memberId: String, val amount: Double, val percentage: Double)
