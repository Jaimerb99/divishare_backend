package com.jrb.models

import kotlinx.serialization.Serializable

@Serializable
data class UploadReceiptImageRequest(
    val expenseId: String,
    val base64Image: String
)

@Serializable
data class UploadResponse(
    val success: Boolean,
    val message: String,
    val imageUrl: String? = null
)

@Serializable
data class UploadAvatarRequest(
    val base64Image: String
)
