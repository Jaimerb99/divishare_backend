package com.jrb.models

import kotlinx.serialization.Serializable

@Serializable
data class PushKeyDto(val publicKey: String, /** Whether Android can be told at once. */ val hasFirebase: Boolean = false)

/** A browser gives the three; Android only [address], with "fcm:" before it. */
@Serializable
data class RegisterPushRequest(val deviceId: String, val address: String, val publicKey: String = "", val authSecret: String = "")

@Serializable
data class PushDeviceRequest(val deviceId: String)

/** One notification (notifications/NoticeText.kt). [kind] is a NoticeKind. */
@Serializable
data class NoticeCardDto(val title: String, val text: String, val kind: String, val lines: List<String> = emptyList(), val paymentId: String? = null)

/** What is new in a group: [title] is its name. [body] says all of it, for the app up to 1.2.0; the next ones use [cards]. */
@Serializable
data class NoticeDto(val title: String, val body: String, val groupId: String, val cards: List<NoticeCardDto>)

/** [lastId] is what the device sends the next time, to be told only what is new. */
@Serializable
data class NoticesDto(val lastId: Long, val items: List<NoticeDto>)

@Serializable
data class RemindRequest(val memberId: String)
