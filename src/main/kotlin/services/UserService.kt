package com.jrb.services

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.security.SecureRandom
import com.jrb.utils.rejectUnavailable
import com.jrb.utils.RequestRejectedException
import com.jrb.utils.Messages
import com.jrb.db.UserIdentitiesTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.PendingRegistrationsTable
import com.jrb.db.RefreshTokensTable
import com.jrb.db.factory.DatabaseFactory.dbQuery
import com.jrb.db.UsersTable
import com.jrb.models.ContactMatchDto
import com.jrb.models.LoginRequest
import com.jrb.models.ConfirmRegistrationRequest
import com.jrb.models.LoginResult
import com.jrb.models.RegistrationResult
import com.jrb.models.RegisterRequest
import com.jrb.models.UpdateProfileRequest
import com.jrb.models.UserDto
import com.jrb.models.ResetPasswordRequest
import com.jrb.utils.AppLanguage
import com.jrb.utils.AccountPolicy
import com.jrb.utils.CredentialPolicy
import com.jrb.utils.LiveUpdates
import com.jrb.utils.DuplicateEntityException
import com.jrb.utils.EmailDomainCheck
import com.jrb.utils.DuplicateErrorCode
import com.jrb.utils.ProfilePolicy
import com.jrb.utils.rejectBadRequest
import com.jrb.utils.rejectNotFound
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import com.jrb.utils.SecurityUtils
import com.jrb.utils.TokenManager
import com.jrb.utils.rejectTooManyRequests
import com.jrb.utils.rethrowIfExpected
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import at.favre.lib.crypto.bcrypt.BCrypt
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

// What it takes to check a password. Each hash carries its own, so changing it does not close the door to anybody
private const val HASH_COST = 10

class UserService {

    private val tag = Constants.Logging.USER_SERVICE_TAG
    private val emailService = EmailService()
    private val secureRandom = SecureRandom()

    // ==========================================
    //  AUTHENTICATION (Register & Login)
    // ==========================================

    // First step: nothing is created yet, the data waits for the code that is sent to the email.
    // Returns false when the email already has an account.
    suspend fun requestRegistrationCode(request: RegisterRequest, lang: AppLanguage): Boolean {
        CredentialPolicy.requireValidRegistration(request.email, request.name, request.password, request.phone)
        ProfilePolicy.requireValidBirthDate(request.birthDate)
        EmailDomainCheck.requireDeliverable(request.email)

        // Slow on purpose, so it is done before taking one of the few connections to the database
        val hashedPassword = hashOf(request.password)

        return try {
            val numericPin = dbQuery {
                if (UsersTable.selectAll().where { UsersTable.email eq request.email }.count() > 0) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.REGISTRATION_EMAIL_EXISTS.format(request.email))
                    return@dbQuery null
                }

                if (request.phone != null && isPhoneTaken(request.phone)) {
                    throw DuplicateEntityException(DuplicateErrorCode.PHONE_ALREADY_EXISTS)
                }

                val now = System.currentTimeMillis()
                PendingRegistrationsTable.deleteWhere { PendingRegistrationsTable.expiresAt less now }

                val pending = PendingRegistrationsTable.selectAll().where { PendingRegistrationsTable.email eq request.email }.singleOrNull()
                if (pending != null) {
                    requirePinAllowed(pending[PendingRegistrationsTable.expiresAt], pending[PendingRegistrationsTable.attempts], now)
                }

                val numericPin = newPin()
                // Whoever signs up again with the same address (the real owner, say) replaces the earlier attempt
                PendingRegistrationsTable.deleteWhere { PendingRegistrationsTable.email eq request.email }
                PendingRegistrationsTable.insert {
                    it[email] = request.email
                    it[name] = request.name
                    it[passwordHash] = hashedPassword
                    it[phone] = request.phone
                    it[birthDate] = request.birthDate
                    it[pin] = numericPin
                    it[expiresAt] = now + Constants.Security.PIN_TTL_MS
                    it[attempts] = 0
                }
                numericPin
            } ?: return false

            // Outside the transaction: the mail server can take seconds, and there are only three connections to the database
            if (!emailService.send(request.email, MailDesign.code(CodeMail.VERIFY, numericPin, lang)) && emailService.isConfigured) {
                // Nobody has the code, so it must not make them wait to ask for another one
                dbQuery { PendingRegistrationsTable.deleteWhere { PendingRegistrationsTable.email eq request.email } }
                rejectUnavailable(Constants.Messages.EMAIL_NOT_SENT)
            }
            AppLogger.info(tag, Constants.Logging.LogMessages.REGISTRATION_CODE_SENT.format(request.email))
            true
        } catch (e: Exception) {
            // A failure is thrown (500): answering false would say that the email is already registered
            if (e !is RequestRejectedException && e !is DuplicateEntityException) {
                AppLogger.error(tag, Constants.Logging.LogMessages.REGISTRATION_ERROR.format(request.email), e)
            }
            throw e
        }
    }

    // Second step: the right code creates the account with the data of the first one
    suspend fun registerUser(request: ConfirmRegistrationRequest): RegistrationResult {
        return try {
            dbQuery {
                if (UsersTable.selectAll().where { UsersTable.email eq request.email }.count() > 0) {
                    return@dbQuery RegistrationResult.EmailTaken
                }

                val pending = PendingRegistrationsTable.selectAll().where { PendingRegistrationsTable.email eq request.email }
                    .singleOrNull() ?: return@dbQuery RegistrationResult.InvalidPin

                val isCodeRight = matchesPin(
                    storedPin = pending[PendingRegistrationsTable.pin],
                    expiresAt = pending[PendingRegistrationsTable.expiresAt],
                    attempts = pending[PendingRegistrationsTable.attempts],
                    pin = request.pin,
                    now = System.currentTimeMillis()
                ) {
                    PendingRegistrationsTable.update({ PendingRegistrationsTable.email eq request.email }) {
                        it[attempts] = PendingRegistrationsTable.attempts + 1
                    }
                }
                if (!isCodeRight) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.PIN_VERIFICATION_FAILED.format(request.email))
                    return@dbQuery RegistrationResult.InvalidPin
                }

                val phoneNumber = pending[PendingRegistrationsTable.phone]
                if (phoneNumber != null && isPhoneTaken(phoneNumber)) {
                    throw DuplicateEntityException(DuplicateErrorCode.PHONE_ALREADY_EXISTS)
                }

                UsersTable.insert {
                    it[email] = request.email
                    it[passwordHash] = pending[PendingRegistrationsTable.passwordHash]
                    it[name] = pending[PendingRegistrationsTable.name]
                    it[phone] = phoneNumber
                    it[birthDate] = pending[PendingRegistrationsTable.birthDate]
                    it[authProvider] = Constants.Auth.PROVIDER_LOCAL
                }
                PendingRegistrationsTable.deleteWhere { PendingRegistrationsTable.email eq request.email }

                AppLogger.info(tag, Constants.Logging.LogMessages.REGISTRATION_SUCCESS.format(request.email))
                RegistrationResult.Created(pending[PendingRegistrationsTable.name])
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.REGISTRATION_ERROR.format(request.email), e)
            RegistrationResult.Failed
        }
    }

    suspend fun loginUser(request: LoginRequest): LoginResult {
        // A failure of the database is thrown (500): it must not be answered as a wrong password
        val userRow = dbQuery { UsersTable.selectAll().where { UsersTable.email eq request.email }.singleOrNull() }

        if (userRow == null) {
            AppLogger.warn(tag, Constants.Logging.LogMessages.LOGIN_USER_NOT_FOUND.format(request.email))
            return LoginResult.InvalidCredentials
        }

        val storedHash = userRow[UsersTable.passwordHash]
        if (storedHash == null) {
            AppLogger.warn(tag, Constants.Logging.LogMessages.LOGIN_NO_HASH.format(request.email))
            // One made with Google has no password until its owner asks for one
            return if (userRow[UsersTable.authProvider] == Constants.Auth.PROVIDER_LOCAL) LoginResult.InvalidCredentials
            else LoginResult.WrongAuthProvider
        }

        // Slow on purpose, so it is checked without holding a connection to the database
        val isPasswordValid = withContext(Dispatchers.Default) { BCrypt.verifyer().verify(request.password.toCharArray(), storedHash.toCharArray()).verified }
        if (!isPasswordValid) {
            AppLogger.warn(tag, Constants.Logging.LogMessages.LOGIN_INVALID_PASSWORD.format(request.email))
            return LoginResult.InvalidCredentials
        }
        return userRow.accountStatus()
    }

    // What an account that has proved who it is can do
    private fun ResultRow.accountStatus(): LoginResult = when {
        isPermanentlyDeleted() -> LoginResult.PermanentlyDeleted
        this[UsersTable.deletedAt] != null -> LoginResult.DeactivatedReactivateNeeded
        !this[UsersTable.isActive] -> LoginResult.InvalidCredentials
        else -> LoginResult.Success(this[UsersTable.id].toString())
    }

    /**
     * Whoever Google says they are. The first time it makes their account, unless there is one with that email: then its
     * password is asked for, once. Joining them without asking would let in whoever has that mailbox now.
     * The email of the result is the one of the account, which may not be the one of Google.
     */
    suspend fun loginWithGoogle(person: GooglePerson, password: String?): Pair<LoginResult, String> {
        fun join(id: UUID) = UserIdentitiesTable.insert {
            it[provider] = Constants.Auth.PROVIDER_GOOGLE
            it[subject] = person.subject
            it[userId] = id
            it[createdAt] = System.currentTimeMillis()
        }

        val known = dbQuery {
            (UserIdentitiesTable innerJoin UsersTable).selectAll().where {
                (UserIdentitiesTable.provider eq Constants.Auth.PROVIDER_GOOGLE) and (UserIdentitiesTable.subject eq person.subject)
            }.singleOrNull()
        }
        if (known != null) return known.accountStatus() to known[UsersTable.email]

        val exists = dbQuery { UsersTable.selectAll().where { UsersTable.email eq person.email }.count() > 0 }
        if (!exists) {
            val created = dbQuery {
                val newId = UUID.randomUUID()
                UsersTable.insert {
                    it[id] = newId
                    it[email] = person.email
                    it[name] = person.name
                    it[passwordHash] = null
                    it[authProvider] = Constants.Auth.PROVIDER_GOOGLE
                }
                join(newId)
                // They were half way through the other sign-up
                PendingRegistrationsTable.deleteWhere { PendingRegistrationsTable.email eq person.email }
                newId
            }
            AppLogger.info(tag, Constants.Logging.LogMessages.REGISTRATION_SUCCESS.format(person.email))
            return LoginResult.Success(created.toString()) to person.email
        }

        if (password == null) return LoginResult.PasswordNeeded to person.email
        // The same as signing in with it, and from then on Google is enough
        val result = loginUser(LoginRequest(person.email, password, deviceId = ""))
        if (result is LoginResult.Success) dbQuery {
            val id = UUID.fromString(result.userId)
            // The Google account of before, if they had another one
            UserIdentitiesTable.deleteWhere {
                (UserIdentitiesTable.userId eq id) and (UserIdentitiesTable.provider eq Constants.Auth.PROVIDER_GOOGLE)
            }
            join(id)
        }
        return result to person.email
    }

    suspend fun hasAvatar(userId: UUID): Boolean = dbQuery {
        UsersTable.selectAll().where { (UsersTable.id eq userId) and UsersTable.avatarUrl.isNotNull() }.count() > 0
    }

// ==========================================
    // 2. SESSION MANAGEMENT (Tokens)
    // ==========================================

    // A failure is thrown (500): handing out a token that was not stored would close the session at the next renewal
    suspend fun saveRefreshToken(email: String, deviceId: String, token: String) {
        dbQuery {
            RefreshTokensTable.deleteWhere {
                (RefreshTokensTable.email eq email) and (RefreshTokensTable.deviceId eq deviceId)
            }
            RefreshTokensTable.insert {
                it[this.email] = email
                it[this.deviceId] = deviceId
                it[this.token] = TokenManager.hashed(token)
                it[RefreshTokensTable.expiresAt] = TokenManager.refreshTokenExpiresAt()
            }
        }
        AppLogger.info(tag, Constants.Logging.LogMessages.REFRESH_TOKEN_SAVED.format(email))
    }

    suspend fun revokeRefreshToken(email: String, deviceId: String) {
        try {
            dbQuery {
                RefreshTokensTable.deleteWhere {
                    (RefreshTokensTable.email eq email) and (RefreshTokensTable.deviceId eq deviceId)
                }
            }
            AppLogger.info(tag, Constants.Logging.LogMessages.REFRESH_TOKEN_REVOKED.format(email))
        } catch (e: Exception) {
            AppLogger.error(tag, Constants.Logging.LogMessages.REFRESH_TOKEN_REVOKE_ERROR.format(email), e)
        }
    }

    /**
     * Replaces the refresh token of a device and returns the new one, or null when [token] is not valid.
     *
     * The answer can get lost on its way, and then the app only has the token it sent. That one keeps working until
     * the app uses the new one, for at most [Constants.Security.PREVIOUS_REFRESH_TOKEN_TTL_MS].
     * Null means 401 and closes the session, so a database failure is thrown (500) and the app tries again.
     */
    suspend fun renewRefreshToken(email: String, deviceId: String, token: String): String? = dbQuery {
        val now = System.currentTimeMillis()
        val row = RefreshTokensTable.selectAll().where {
            (RefreshTokensTable.email eq email) and (RefreshTokensTable.deviceId eq deviceId)
        }.singleOrNull()?.takeIf { it[RefreshTokensTable.expiresAt] > now }

        val isCurrent = row != null && TokenManager.matches(token, row[RefreshTokensTable.token])
        val isPrevious = row != null && !isCurrent &&
                TokenManager.matches(token, row[RefreshTokensTable.previousToken]) &&
                now - row[RefreshTokensTable.renewedAt] <= Constants.Security.PREVIOUS_REFRESH_TOKEN_TTL_MS

        if (!isCurrent && !isPrevious) {
            AppLogger.warn(tag, Constants.Logging.LogMessages.REFRESH_TOKEN_VALIDATION_FAILED.format(email))
            return@dbQuery null
        }

        val newToken = TokenManager.generateRefreshToken()
        RefreshTokensTable.update({
            (RefreshTokensTable.email eq email) and (RefreshTokensTable.deviceId eq deviceId)
        }) {
            it[RefreshTokensTable.token] = TokenManager.hashed(newToken)
            it[expiresAt] = TokenManager.refreshTokenExpiresAt(now)
            // Repeating with the previous token does not extend its 72 hours
            if (isCurrent) {
                it[previousToken] = TokenManager.hashed(token)
                it[renewedAt] = now
            }
        }
        newToken
    }

    // ==========================================
    //  PASSWORD RECOVERY FLOW (PIN)
    // ==========================================

    suspend fun recoverPassword(email: String, lang: AppLanguage): Boolean {
        return try {
            AppLogger.info(tag, Constants.Logging.LogMessages.RECOVERY_REQUESTED.format(email))
            val numericPin = dbQuery {
                val userRow = UsersTable.selectAll().where { UsersTable.email eq email }.singleOrNull()

                if (userRow == null) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.RECOVERY_USER_NOT_FOUND.format(email))
                    return@dbQuery null
                }

                if (userRow.isPermanentlyDeleted()) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.RECOVERY_ACCOUNT_PERMANENTLY_DELETED.format(email))
                    return@dbQuery null
                }

                val now = System.currentTimeMillis()
                requireRecoveryAllowed(userRow, now)

                val numericPin = newPin()

                UsersTable.update({ UsersTable.email eq email }) {
                    it[resetPin] = numericPin
                    it[resetPinExpiresAt] = now + Constants.Security.PIN_TTL_MS
                    it[resetPinAttempts] = 0
                }
                AppLogger.info(tag, Constants.Logging.LogMessages.PIN_GENERATED.format(email))
                numericPin
            } ?: return false

            // Outside the transaction, as in the sign-up
            val sent = emailService.send(email, MailDesign.code(CodeMail.RECOVER, numericPin, lang))
            if (!sent && emailService.isConfigured) {
                dbQuery {
                    UsersTable.update({ UsersTable.email eq email }) {
                        it[resetPin] = null
                        it[resetPinExpiresAt] = null
                    }
                }
                rejectUnavailable(Constants.Messages.EMAIL_NOT_SENT)
            }
            sent
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.RECOVERY_ERROR.format(email), e)
            false
        }
    }

    suspend fun verifyPin(email: String, pin: String): Boolean {
        return try {
            dbQuery {
                val userRow = UsersTable.selectAll().where { UsersTable.email eq email }.singleOrNull()
                val isValid = userRow != null && !userRow.isPermanentlyDeleted() &&
                        checkPin(userRow, pin, System.currentTimeMillis())

                if (isValid) {
                    AppLogger.info(tag, Constants.Logging.LogMessages.PIN_VERIFICATION_SUCCESS.format(email))
                } else {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.PIN_VERIFICATION_FAILED.format(email))
                }
                isValid
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.PIN_VERIFICATION_FAILED.format(email), e)
            false
        }
    }

    suspend fun resetPassword(request: ResetPasswordRequest): Boolean {
        CredentialPolicy.requireStrongPassword(request.newPassword)

        val hashedPassword = hashOf(request.newPassword)

        return try {
            dbQuery {
                val userRow = UsersTable.selectAll().where { UsersTable.email eq request.email }.singleOrNull()

                if (userRow == null || userRow.isPermanentlyDeleted() ||
                    !checkPin(userRow, request.pin, System.currentTimeMillis())
                ) {
                    AppLogger.warn(tag, Constants.Logging.LogMessages.PASSWORD_RESET_FAILED.format(request.email))
                    return@dbQuery false
                }

                val updatedCount = UsersTable.update({ UsersTable.email eq request.email }) {
                    it[passwordHash] = hashedPassword
                    it[resetPin] = null
                    it[resetPinExpiresAt] = null
                    it[resetPinAttempts] = 0
                    it[isActive] = true
                    it[deletedAt] = null
                }
                RefreshTokensTable.deleteWhere { RefreshTokensTable.email eq request.email }

                val isSuccess = updatedCount > 0
                if (isSuccess) {
                    AppLogger.info(tag, Constants.Logging.LogMessages.PASSWORD_RESET_SUCCESSFUL.format(request.email))
                }
                isSuccess
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.PASSWORD_RESET_FAILED.format(request.email), e)
            false
        }
    }

    // A new code is refused while the previous one is fresh, or while a locked one has not expired yet.
    // This also limits how many guesses can be made per hour and how many emails an address can receive.
    private fun requireRecoveryAllowed(userRow: ResultRow, now: Long) =
        requirePinAllowed(userRow[UsersTable.resetPinExpiresAt], userRow[UsersTable.resetPinAttempts], now)

    private fun requirePinAllowed(expiresAt: Long?, attempts: Int, now: Long) {
        if (expiresAt == null || expiresAt <= now) return

        val issuedAt = expiresAt - Constants.Security.PIN_TTL_MS
        val isLocked = attempts >= Constants.Security.PIN_MAX_ATTEMPTS
        if (isLocked || now - issuedAt < Constants.Security.PIN_RESEND_COOLDOWN_MS) {
            rejectTooManyRequests(Constants.Messages.RECOVERY_TOO_SOON)
        }
    }

    // It opens an account, so it must not be possible to guess the next one from the ones before
    private fun newPin(): String =
        (Constants.Security.PIN_MIN + secureRandom.nextInt(Constants.Security.PIN_MAX - Constants.Security.PIN_MIN + 1)).toString()

    private suspend fun hashOf(password: String): String =
        withContext(Dispatchers.Default) { BCrypt.withDefaults().hashToString(HASH_COST, password.toCharArray()) }

    // Compares the code in constant time and counts every wrong attempt through [onWrongPin]; after
    // PIN_MAX_ATTEMPTS the code is locked until it expires. MUST run inside a dbQuery block.
    private fun matchesPin(
        storedPin: String?,
        expiresAt: Long?,
        attempts: Int,
        pin: String,
        now: Long,
        onWrongPin: () -> Unit
    ): Boolean {
        if (storedPin == null || expiresAt == null || expiresAt <= now) return false

        if (attempts >= Constants.Security.PIN_MAX_ATTEMPTS) {
            rejectTooManyRequests(Constants.Messages.PIN_LOCKED)
        }

        val matches = MessageDigest.isEqual(
            storedPin.toByteArray(StandardCharsets.UTF_8),
            pin.toByteArray(StandardCharsets.UTF_8)
        )
        if (!matches) onWrongPin()
        return matches
    }

    private fun checkPin(userRow: ResultRow, pin: String, now: Long): Boolean = matchesPin(
        storedPin = userRow[UsersTable.resetPin],
        expiresAt = userRow[UsersTable.resetPinExpiresAt],
        attempts = userRow[UsersTable.resetPinAttempts],
        pin = pin,
        now = now
    ) {
        UsersTable.update({ UsersTable.id eq userRow[UsersTable.id] }) {
            it[resetPinAttempts] = UsersTable.resetPinAttempts + 1
        }
    }

    suspend fun deleteUser(email: String): Boolean {
        return try {
            var closed: UUID? = null
            val isDeleted = dbQuery {
                closed = UsersTable.select(UsersTable.id).where { UsersTable.email eq email }.singleOrNull()?.get(UsersTable.id)
                val updatedCount = UsersTable.update({ UsersTable.email eq email }) {
                    it[isActive] = false
                    it[deletedAt] = System.currentTimeMillis()
                }

                RefreshTokensTable.deleteWhere { RefreshTokensTable.email eq email }

                val isSuccess = updatedCount > 0
                if (isSuccess) {
                    AppLogger.info(tag, Constants.Logging.LogMessages.DELETE_USER_SUCCESS.format(email))
                } else{
                    AppLogger.warn(tag, Constants.Logging.LogMessages.DELETE_USER_NOT_FOUND.format(email))
                }
                isSuccess
            }
            closed?.let(SecurityUtils::accountClosed)
            isDeleted
        } catch (e: Exception) {
            AppLogger.error(tag, Constants.Logging.LogMessages.DELETE_USER_ERROR.format(email), e)
            false
        }
    }

    suspend fun getUserById(userId: UUID): UserDto? = dbQuery {
        UsersTable
            .selectAll().where { (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() }
            .singleOrNull()
            ?.toUserDto()
    }

    suspend fun updateProfile(userId: UUID, request: UpdateProfileRequest): UserDto? {
        ProfilePolicy.requireValidProfile(request.name, request.phone, request.birthDate, request.gender)

        return try {
            dbQuery {
                if (request.phone != null && isPhoneTaken(request.phone, exceptUserId = userId)) {
                    throw DuplicateEntityException(DuplicateErrorCode.PHONE_ALREADY_EXISTS)
                }

                val previousName = UsersTable.selectAll().where { UsersTable.id eq userId }.singleOrNull()?.get(UsersTable.name)
                    ?: rejectNotFound(Constants.Messages.USER_NOT_FOUND)

                val updatedRows = UsersTable.update({ (UsersTable.id eq userId) and UsersTable.deletedAt.isNull() }) {
                    it[name] = request.name
                    it[phone] = request.phone
                    it[birthDate] = request.birthDate
                    it[gender] = request.gender
                }
                if (updatedRows == 0) rejectNotFound(Constants.Messages.USER_NOT_FOUND)

                if (previousName != request.name) {
                    renameMembers(userId, previousName, request.name)
                }

                UsersTable.selectAll().where { UsersTable.id eq userId }.single().toUserDto()
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.PROFILE_UPDATE_ERROR.format(userId), e)
            null
        }
    }

    // Finds the active accounts that own any of the phones or emails of the user's contacts. Nothing is stored
    // and only the name and picture of the matched accounts leave the server. The caller is never returned.
    suspend fun matchContacts(userId: UUID, keys: List<String>): List<ContactMatchDto>? {
        if (keys.size > Constants.Validation.CONTACT_KEYS_MAX) rejectBadRequest(Constants.Messages.TOO_MANY_CONTACTS)

        val (emailKeys, phoneKeys) = keys.partition { '@' in it }
        val emails = emailKeys.map { CredentialPolicy.normalizeEmail(it) }.toSet()
        val phones = phoneKeys.mapNotNull { ProfilePolicy.normalizePhone(it) }.filter { ProfilePolicy.isValidPhone(it) }.toSet()
        if (emails.isEmpty() && phones.isEmpty()) return emptyList()

        return try {
            dbQuery {
                UsersTable.selectAll().where {
                    val conditions: List<Op<Boolean>> = listOfNotNull(
                        emails.takeIf { it.isNotEmpty() }?.let { UsersTable.email inList it },
                        phones.takeIf { it.isNotEmpty() }?.let { UsersTable.phone inList it }
                    )
                    val keyMatches = conditions.reduce { a, b -> a or b }

                    (UsersTable.id neq userId) and UsersTable.isActive and UsersTable.deletedAt.isNull() and keyMatches
                }.flatMap { row ->
                    val phone = row[UsersTable.phone]
                    listOfNotNull(
                        row[UsersTable.email].takeIf { it in emails },
                        phone?.takeIf { it in phones }
                    ).map { key ->
                        ContactMatchDto(
                            key = key,
                            userId = row[UsersTable.id].toString(),
                            name = row[UsersTable.name],
                            avatarUrl = row[UsersTable.avatarUrl]
                        )
                    }
                }
            }
        } catch (e: Exception) {
            e.rethrowIfExpected()
            AppLogger.error(tag, Constants.Logging.LogMessages.CONTACTS_MATCH_ERROR.format(userId), e)
            null
        }
    }

    suspend fun updateAvatarUrl(userId: UUID, avatarUrl: String?) {
        dbQuery {
            UsersTable.update({ UsersTable.id eq userId }) { it[UsersTable.avatarUrl] = avatarUrl }
        }
        LiveUpdates.userChanged(userId)
    }

    // The members of the user that were showing the account name follow the new one. Members with another name
    // (a nickname, or "Name (Previous)" after claiming a ghost member) are left as the group knows them.
    // MUST be called inside a dbQuery block.
    private fun renameMembers(userId: UUID, previousName: String, newName: String) {
        val now = System.currentTimeMillis()
        val followingAccountName = (GroupMembersTable.userId eq userId) and
                GroupMembersTable.deletedAt.isNull() and
                (GroupMembersTable.name eq previousName)

        val groupIds = GroupMembersTable.selectAll().where { followingAccountName }.map { it[GroupMembersTable.groupId] }.distinct()
        if (groupIds.isEmpty()) return

        GroupMembersTable.update({ followingAccountName }) {
            it[GroupMembersTable.name] = newName
            it[updatedAt] = now
        }
        // Clients sync groups incrementally through updatedAt
        GroupsTable.update({ GroupsTable.id inList groupIds }) { it[updatedAt] = now }
        groupIds.forEach(LiveUpdates::groupChanged)
    }

    // MUST be called inside a dbQuery block
    private fun isPhoneTaken(phone: String, exceptUserId: UUID? = null): Boolean =
        UsersTable.selectAll().where {
            val taken = UsersTable.phone eq phone
            if (exceptUserId != null) taken and (UsersTable.id neq exceptUserId) else taken
        }.count() > 0

    private fun ResultRow.toUserDto() = UserDto(
        id = this[UsersTable.id].toString(),
        email = this[UsersTable.email],
        name = this[UsersTable.name],
        phone = this[UsersTable.phone],
        avatarUrl = this[UsersTable.avatarUrl],
        birthDate = this[UsersTable.birthDate],
        gender = this[UsersTable.gender]
    )

    // Null only when the account does not exist; a database failure is thrown
    suspend fun getUserIdByEmail(email: String): String? = dbQuery {
        UsersTable.selectAll().where { UsersTable.email eq email }.singleOrNull()?.get(UsersTable.id)?.toString()
    }

    private fun ResultRow.isPermanentlyDeleted(): Boolean =
        this[UsersTable.deletedAt]?.let { AccountPolicy.isGracePeriodOver(it) } == true
}
