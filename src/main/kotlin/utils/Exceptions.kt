package com.jrb.utils

import io.ktor.http.HttpStatusCode

enum class DuplicateErrorCode {
    EXPENSE_ID_ALREADY_EXISTS,
    SPLIT_ID_ALREADY_EXISTS,
    GROUP_ID_ALREADY_EXISTS,
    SETTLEMENT_ID_ALREADY_EXISTS,
    USER_ALREADY_IN_GROUP,
    PHONE_ALREADY_EXISTS
}

class DuplicateEntityException(val errorCode: DuplicateErrorCode, message: String = errorCode.name) : Exception(message)

// A request the server understood but refuses; it is answered with [status] and the localized [messageKey]
class RequestRejectedException(val status: HttpStatusCode, val messageKey: String) : Exception(messageKey)

fun rejectBadRequest(messageKey: String = Constants.Messages.INVALID_REQUEST_BODY): Nothing =
    throw RequestRejectedException(HttpStatusCode.BadRequest, messageKey)

fun rejectNotFound(messageKey: String): Nothing =
    throw RequestRejectedException(HttpStatusCode.NotFound, messageKey)

fun rejectConflict(messageKey: String): Nothing =
    throw RequestRejectedException(HttpStatusCode.Conflict, messageKey)

fun rejectTooManyRequests(messageKey: String): Nothing =
    throw RequestRejectedException(HttpStatusCode.TooManyRequests, messageKey)

fun rejectUnavailable(messageKey: String): Nothing =
    throw RequestRejectedException(HttpStatusCode.ServiceUnavailable, messageKey)

fun rejectUnprocessable(messageKey: String): Nothing =
    throw RequestRejectedException(HttpStatusCode.UnprocessableEntity, messageKey)

// These exceptions are answers for the client, not server failures: services must let them through
// instead of turning them into a generic error.
fun Exception.rethrowIfExpected() {
    if (this is RequestRejectedException || this is SecurityException || this is DuplicateEntityException) throw this
}
