package com.jrb.utils

object Constants {

    object Messages {
        const val REGISTER_SUCCESS = "register_success"
        const val REGISTER_CONFLICT = "register_conflict"
        const val LOGIN_SUCCESS = "login_success"
        const val LOGIN_ERROR = "login_error"
        const val ERROR_BAD_REQUEST = "error_bad_request"
        const val ERROR_INTERNAL_SERVER = "error_internal_server"
        const val REFRESH_SUCCESS = "refresh_success"
        const val REFRESH_ERROR = "refresh_error"
        const val LOGOUT_SUCCESS = "logout_success"
        const val DELETE_SUCCESS = "delete_success"
        const val DELETE_ERROR = "delete_error"
        const val RECOVERY_INVALID = "recovery_invalid"
        const val RECOVERY_EMAIL_SENT = "recovery_email_sent"
        const val EMAIL_VERIFICATION_SENT = "email_verification_sent"
        const val PIN_VALID = "pin_valid"
        const val PIN_INVALID = "pin_invalid"
        const val PASSWORD_RESET_SUCCESS = "password_reset_success"
        const val PASSWORD_RESET_ERROR = "password_reset_error"
        const val UNAUTHORIZED_ACCESS = "unauthorized_access"
        const val LOGIN_ERROR_PERMANENTLY_DELETED = "login_error_permanently_deleted"
        const val LOGIN_ERROR_REACTIVATE = "login_error_reactivate"
        const val LOGIN_ERROR_WRONG_PROVIDER = "login_error_wrong_provider"
        const val CURRENCY_UNAVAILABLE = "currency_unavailable"
        const val INVALID_USER_ID = "invalid_user_id"
        const val INVALID_REQUEST_BODY = "invalid_request_body"
        const val GROUP_CREATION_FAILED = "group_creation_failed"
        const val GROUP_FETCH_FAILED = "group_fetch_failed"
        const val GROUP_UPDATE_FAILED = "group_update_failed"
        const val EXPENSE_CREATION_FAILED = "expense_creation_failed"
        const val INVALID_GROUP_ID = "invalid_group_id"
        const val EXPENSE_FETCH_FAILED = "expense_fetch_failed"
        const val SETTLEMENT_CREATION_FAILED = "settlement_creation_failed"
        const val SETTLEMENT_FETCH_FAILED = "settlement_fetch_failed"
        const val ACTIVITY_LOG_FETCH_FAILED = "activity_log_fetch_failed"
        const val MEMBER_ADD_FAILED = "member_add_failed"
        const val MEMBER_REMOVE_FAILED = "member_remove_failed"
        const val EXPENSE_NOT_FOUND = "expense_not_found"
        const val EXPENSE_CLOSED = "expense_closed"
        const val EXPENSE_PARTLY_SETTLED = "expense_partly_settled"
        const val EXPENSE_UPDATE_FAILED = "expense_update_failed"
        const val EXPENSE_DELETE_FAILED = "expense_delete_failed"

        const val GROUP_ALREADY_EXISTS = "group_already_exists"
        const val EXPENSE_ALREADY_EXISTS = "expense_already_exists"
        const val SETTLEMENT_ALREADY_EXISTS = "settlement_already_exists"
        const val IMAGE_UPLOAD_SUCCESS = "image_upload_success"
        const val IMAGE_UPLOAD_ERROR = "image_upload_error"
        const val IMAGE_TOO_LARGE = "image_too_large"
        const val IMAGE_UNSUPPORTED = "image_unsupported"
        const val INVALID_AMOUNT = "invalid_amount"
        const val INVALID_SPLITS = "invalid_splits"
        const val INVALID_PARTICIPANTS = "invalid_participants"
        const val SETTLEMENT_SAME_PARTIES = "settlement_same_parties"
        const val SETTLEMENT_NOT_FOUND = "settlement_not_found"
        const val GROUP_NOT_FOUND = "group_not_found"
        const val MEMBER_NOT_FOUND = "member_not_found"
        const val USER_NOT_FOUND = "user_not_found"
        const val INVALID_GROUP_NAME = "invalid_group_name"
        const val INVALID_MEMBER_NAME = "invalid_member_name"
        const val INVALID_EMAIL = "invalid_email"
        const val INVALID_EMAIL_DOMAIN = "invalid_email_domain"
        const val INVALID_NAME = "invalid_name"
        const val WEAK_PASSWORD = "weak_password"
        const val INVALID_PHONE = "invalid_phone"
        const val INVALID_BIRTH_DATE = "invalid_birth_date"
        const val INVALID_GENDER = "invalid_gender"
        const val PROFILE_UPDATE_FAILED = "profile_update_failed"
        const val TOO_MANY_CONTACTS = "too_many_contacts"
        const val CONTACTS_MATCH_FAILED = "contacts_match_failed"
        const val INVITATION_NOT_FOUND = "invitation_not_found"
        const val GROUP_LEAVE_FAILED = "group_leave_failed"
        const val GROUP_JOIN_FAILED = "group_join_failed"
        const val INVITATION_CREATE_FAILED = "invitation_create_failed"
        const val INVITATION_PREVIEW_FAILED = "invitation_preview_failed"
        const val INVALID_MAX_USES = "invalid_max_uses"
        const val BALANCE_FETCH_FAILED = "balance_fetch_failed"
        const val PIN_LOCKED = "pin_locked"
        const val RECOVERY_TOO_SOON = "recovery_too_soon"
        const val TOO_MANY_ATTEMPTS = "too_many_attempts"
        const val EMAIL_NOT_SENT = "email_not_sent"
        const val INVALID_DESCRIPTION = "invalid_description"
        const val PUSH_NOT_SENT = "push_not_sent"
        const val REMINDER_NO_ACCOUNT = "reminder_no_account"
        const val REMINDER_NOTHING_OWED = "reminder_nothing_owed"
        const val REMINDER_TOO_SOON = "reminder_too_soon"
        const val GOOGLE_OFF = "google_off"
        const val GOOGLE_EXPIRED = "google_expired"
        const val GOOGLE_NEEDS_PASSWORD = "google_needs_password"
    }

    object Localization {
        const val DEFAULT_LANG_CODE = "en"
        const val SPANISH_LANG_PREFIX = "es"
        const val BUNDLE_BASE_NAME = "messages"
    }

    object User {
        const val GRACE_PERIOD_DAYS = 30
        const val DELETED_NAME = "Deleted User"
        const val DELETED_EMAIL_DOMAIN = "@deleted.divishare.local"
        const val DELETED_EMAIL_PREFIX = "deleted_"
    }

    object Security {
        const val JWT_EXPIRATION_MS = 900_000L // 15 minutes
        const val REFRESH_TOKEN_EXPIRATION_DAYS = 90L
        // How long the previous refresh token is still accepted when the app never used the new one
        const val PREVIOUS_REFRESH_TOKEN_TTL_MS = 72 * 60 * 60 * 1000L
        const val LIVE_TICKET_TTL_MS = 30_000L
        const val AUTH_JWT_NAME = "auth-jwt"
        const val CLAIM_EMAIL = "email"
        const val PIN_MIN = 100000
        const val PIN_MAX = 999999
        const val PIN_TTL_MS = 15 * 60_000L
        const val PIN_MAX_ATTEMPTS = 5
        const val PIN_RESEND_COOLDOWN_MS = 60_000L
        const val CLAIM_USER_ID = "userId"
    }

    object Validation {
        const val AMOUNT_MAX = 1_000_000_000.0
        // Half a cent: amounts travel as decimals, so the shares of an expense may differ from its total by rounding
        const val SPLIT_TOLERANCE = 0.005
        const val GROUP_NAME_MAX_LENGTH = 128
        const val DESCRIPTION_MAX_LENGTH = 255
        const val ITEM_NAME_MAX_LENGTH = 100
        const val MAX_ITEMS = 200
        const val MAX_WEIGHT = 1000.0
        const val CATEGORY_MAX_LENGTH = 50
        const val RECEIPT_URL_MAX_LENGTH = 512
        const val MEMBER_NAME_MAX_LENGTH = 128
        const val USER_NAME_MAX_LENGTH = 128
        const val CONTACT_KEYS_MAX = 500
        const val SETTLEMENT_METHOD_MAX_LENGTH = 32
        const val EMAIL_MAX_LENGTH = 128
        const val IMAGE_MAX_BYTES = 5 * 1024 * 1024
        const val BIRTH_DATE_MIN_YEAR = 1900
    }

    object Time {
        const val MILLIS_PER_DAY = 86_400_000L
    }

    object Invitations {
        // Letters and digits that cannot be confused when read aloud or typed (no 0/O, 1/I)
        const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val CODE_LENGTH = 8
        const val TTL_MS = 12 * 60 * 60 * 1000L
        // The person who creates a code decides how many people can use it, up to this limit
        const val MAX_USES_LIMIT = 12
    }

    object Workers {
        const val CLEANUP_INITIAL_DELAY_MINUTES = 1L
        const val CLEANUP_INTERVAL_MINUTES = 24L * 60L
    }

    // Auth related constants
    object Auth {
        const val PROVIDER_LOCAL = "LOCAL"
        const val PROVIDER_GOOGLE = "GOOGLE"
    }

    // Logging tags and messages
    object Logging {
        const val GLOBAL_TAG = "DivishareBackend"
        const val USER_SERVICE_TAG = "UserService"
        const val EMAIL_SERVICE_TAG = "EmailService"
        const val GROUP_SERVICE_TAG = "GroupService"
        const val EXPENSE_SERVICE_TAG = "ExpenseService"
        const val SETTLEMENT_SERVICE_TAG = "SettlementService"
        const val BALANCE_SERVICE_TAG = "BalanceService"
        const val ACTIVITY_LOG_SERVICE_TAG = "ActivityLogService"

        object LogMessages {
            const val REGISTRATION_EMAIL_EXISTS = "Registration attempt failed: Email already exists -> %s"
            const val REGISTRATION_SUCCESS = "User successfully registered -> %s"
            const val REGISTRATION_CODE_SENT = "Registration code sent to -> %s"
            const val REGISTRATION_ERROR = "Critical database error while registering user: %s"

            const val LOGIN_USER_NOT_FOUND = "Login attempt failed: User not found -> %s"
            const val LOGIN_NO_HASH = "Login attempt failed: No password hash found for user -> %s"
            const val LOGIN_INVALID_PASSWORD = "Login attempt failed: Invalid password for user -> %s"
            const val LOGIN_ERROR = "Critical database error during login for user: %s"

            const val REFRESH_TOKEN_REVOKED = "Refresh token revoked for user -> %s"
            const val REFRESH_TOKEN_REVOKE_ERROR = "Failed to revoke refresh token for user: %s"
            const val REFRESH_TOKEN_SAVED = "Refresh token updated successfully for user -> %s"

            const val REFRESH_TOKEN_VALIDATION_FAILED = "Refresh token validation failed for user -> %s"
            const val DELETE_USER_SUCCESS = "User deleted successfully -> %s"
            const val DELETE_USER_NOT_FOUND = "Delete failed: User not found -> %s"
            const val DELETE_USER_ERROR = "Critical error deleting user: %s"

            const val RECOVERY_REQUESTED = "Password recovery requested for -> %s"
            const val RECOVERY_UNSUPPORTED_PROVIDER = "Recovery denied: User is not LOCAL -> %s"
            const val RECOVERY_ACCOUNT_PERMANENTLY_DELETED = "Recovery denied: Account permanently deleted -> %s"
            const val RECOVERY_USER_NOT_FOUND = "Recovery denied: User not found -> %s"
            const val RECOVERY_ERROR = "Critical error during password recovery for: %s"
            const val EMAIL_SENT_SUCCESS = "Recovery email successfully sent to -> %s"
            const val EMAIL_NOT_CONFIGURED = "Mail is not configured. Message for %s: %s%n%s"
            const val EMAIL_NOT_CONFIGURED_HIDDEN = "Mail is not configured, message for %s (%s) was not sent"
            const val EMAIL_SENT_ERROR = "Critical error sending email to: %s"

            const val PIN_GENERATED = "Generated recovery PIN for user -> %s"
            const val PIN_VERIFICATION_SUCCESS = "PIN verified successfully for user -> %s"
            const val PIN_VERIFICATION_FAILED = "Invalid PIN attempt for user -> %s"
            const val PASSWORD_RESET_SUCCESSFUL = "Password successfully reset for user -> %s"
            const val PASSWORD_RESET_FAILED = "Failed to reset password for user -> %s"
            const val LOGIN_USER_INACTIVE = "Login attempt failed: User account is deactivated -> %s"
            const val LOGIN_USER_PERMANENTLY_DELETED = "Login attempt failed: Account permanently deleted -> %s"
            const val LOGIN_REACTIVATION_REQUIRED = "Login blocked: User must reset password to reactivate -> %s"
            const val LOGIN_WRONG_PROVIDER = "Login attempt failed: User must use %s -> %s"

            const val CLEANUP_REFRESH_TOKENS_PURGED = "Cleanup: %d expired refresh tokens removed"
            const val CLEANUP_ACCOUNTS_ANONYMIZED = "Cleanup: %d accounts past the grace period anonymized"
            const val CLEANUP_ACCOUNT_ERROR = "Cleanup: failed to anonymize account %s"
            const val CLEANUP_AVATAR_ERROR = "Cleanup: failed to remove the avatar of account %s"
            const val CLEANUP_EXCEPTION = "Exception during the periodic cleanup"
            const val CLEANUP_INVITATIONS_PURGED = "Cleanup: %d expired group invitations removed"
            const val PROFILE_UPDATE_ERROR = "Error updating the profile of user %s"
            const val CONTACTS_MATCH_ERROR = "Error matching the contacts of user %s"
            const val BALANCE_ERROR = "Error computing the balance of group %s"
            const val GROUP_LEAVE_SUCCESS = "User %s left group %s and stays as a former member"
            const val GROUP_LEAVE_ERROR = "Error while user %s was leaving group %s"
            const val GROUP_JOIN_SUCCESS = "User %s joined group %s with an invitation"
            const val GROUP_JOIN_ERROR = "Error while user %s was joining a group with an invitation"
            const val INVITATION_CREATE_ERROR = "Error creating an invitation for group %s"
            const val INVITATION_PREVIEW_ERROR = "Error reading an invitation"
            const val CURRENCY_FETCH_START = "Fetching latest currency rates from external API..."
            const val CURRENCY_FETCH_SUCCESS = "Successfully updated %d exchange rates."
            const val CURRENCY_FETCH_FAILED_HTTP = "Failed to fetch rates. HTTP Status: %d"
            const val CURRENCY_FETCH_EXCEPTION = "Exception while fetching currency rates"

            const val GROUP_CREATE_SUCCESS = "Group created successfully with ID: %s"
            const val GROUP_CREATE_ERROR = "Error creating group with ID: %s"
            const val GROUP_FETCH_ERROR = "Error fetching groups for user ID: %s"
            const val GROUP_UPDATE_SUCCESS = "Group updated successfully: %s"
            const val GROUP_UPDATE_ERROR = "Error updating group: %s"

            const val EXPENSE_CREATE_SUCCESS = "Expense created successfully with ID: %s"
            const val EXPENSE_CREATE_ERROR = "Error creating expense with ID: %s"
            const val EXPENSE_FETCH_ERROR = "Error fetching expenses for group ID: %s"
            const val EXPENSE_UPDATE_SUCCESS = "Expense updated successfully: %s"
            const val EXPENSE_UPDATE_ERROR = "Error updating expense: %s"
            const val EXPENSE_DELETE_SUCCESS = "Expense soft-deleted successfully: %s"
            const val EXPENSE_DELETE_ERROR = "Error deleting expense: %s"
            const val EXPENSE_NOT_FOUND_LOG = "Expense not found: %s"

            const val UNAUTHORIZED_GROUP_ACCESS = "Security: User %s attempted to access group %s without being a member"

            const val SETTLEMENT_CREATE_SUCCESS = "Settlement created successfully with ID: %s"
            const val SETTLEMENT_CREATE_ERROR = "Error creating settlement with ID: %s"
            const val SETTLEMENT_FETCH_ERROR = "Error fetching settlements for group ID: %s"
            const val SETTLEMENT_UPDATE_SUCCESS = "Settlement updated successfully: %s"
            const val SETTLEMENT_UPDATE_ERROR = "Error updating settlement: %s"
            const val SETTLEMENT_DELETE_SUCCESS = "Settlement soft-deleted successfully: %s"
            const val SETTLEMENT_DELETE_ERROR = "Error deleting settlement: %s"
            const val SETTLEMENT_NOT_FOUND_LOG = "Settlement not found: %s"

            const val ACTIVITY_LOG_FETCH_ERROR = "Error fetching activity logs for group ID: %s"

            const val MEMBER_ADD_SUCCESS = "Members added successfully to group: %s"
            const val MEMBER_ADD_ERROR = "Error adding members to group: %s"
            const val MEMBER_REMOVE_SUCCESS = "Member %s removed from group: %s"
            const val MEMBER_REMOVE_ERROR = "Error removing member %s from group: %s"
        }
    }

    // Mail server conf
    object Email {
        const val SMTP_HOST_KEY = "mail.smtp.host"
        const val SMTP_PORT_KEY = "mail.smtp.port"
        const val SMTP_AUTH_KEY = "mail.smtp.auth"
        const val SMTP_STARTTLS_KEY = "mail.smtp.starttls.enable"
        const val SMTP_STARTTLS_REQUIRED_KEY = "mail.smtp.starttls.required"
        // Without them, a mail server that does not answer would keep whoever signs up waiting for ever
        val SMTP_TIMEOUT_KEYS = listOf("mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout")
        const val SMTP_TIMEOUT_MS = "15000"
        const val TRUE_VALUE = "true"

    }

    object ExternalApis {
        const val EXCHANGE_RATES_URL = "https://open.er-api.com/v6/latest/USD"
    }

    object Settlements {
        const val METHOD_PAID = "PAID"
        const val METHOD_WAIVED = "WAIVED"
    }

    object Audit {
        const val ENTITY_GROUP = "GROUP"
        const val ENTITY_MEMBER = "MEMBER"
        const val ENTITY_EXPENSE = "EXPENSE"
        const val ENTITY_SETTLEMENT = "SETTLEMENT"
        const val ENTITY_RECEIPT = "RECEIPT"

        const val ACTION_CREATE = "CREATE"
        const val ACTION_UPDATE = "UPDATE"
        const val ACTION_DELETE = "DELETE"
        const val ACTION_RESTORE = "RESTORE"
        const val ACTION_CONFIRM = "CONFIRM"
        const val ACTION_JOIN = "JOIN"
        const val ACTION_LEAVE = "LEAVE"
    }

    object Exceptions {
        const val UNAUTHORIZED_GROUP_ACCESS = "Unauthorized group access"
    }

    object CloudinaryConfig {
        const val FOLDER_RECEIPTS = "receipts"
        const val FOLDER_AVATARS = "avatars"
    }
}