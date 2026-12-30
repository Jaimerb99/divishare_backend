package com.jrb.db.factory

import com.jrb.utils.rejectBadRequest
import java.sql.SQLException
import com.jrb.db.ActivityLogsTable
import com.jrb.db.DEFAULT_GROUP_ICON
import com.jrb.db.ExchangeRatesTable
import com.jrb.db.ExpenseSplitsTable
import com.jrb.db.ExpensesTable
import com.jrb.db.GROUP_ICON_MAX_LENGTH
import com.jrb.db.GroupInvitationsTable
import com.jrb.db.GroupMembersTable
import com.jrb.db.GroupsTable
import com.jrb.db.NoticesTable
import com.jrb.db.PushDevicesTable
import com.jrb.db.RecurringExpensesTable
import com.jrb.db.RefreshTokensTable
import com.jrb.db.ServerKeysTable
import com.jrb.db.SettlementsTable
import com.jrb.db.PendingRegistrationsTable
import com.jrb.db.UserIdentitiesTable
import com.jrb.db.UsersTable
import com.jrb.utils.AppConfig
import com.jrb.utils.TokenManager
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.server.config.ApplicationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

// 32 random bytes in Base64 without padding, see TokenManager.generateRefreshToken
private const val PLAIN_REFRESH_TOKEN_LENGTH = 43

object DatabaseFactory {

    private var connectedUrl: String? = null

    // Connects once per JVM. Exposed keeps the "default database" in global static state, so
    // closing and reconnecting it between Ktor test applications leaves stale references behind
    // (errors like "Database ... does not have any transaction manager").
    @Synchronized
    fun init(appConfig: ApplicationConfig) {
        // Ktor config takes priority (tests inject their own URL), then environment variables / defaults
        fun setting(key: String, default: String) =
            appConfig.propertyOrNull(key)?.getString() ?: default

        val url = setting("database.url", AppConfig.dbUrl)

        // Already connected to this database in this JVM (every test after the first one)
        if (connectedUrl == url) return

        check(connectedUrl == null) {
            "DatabaseFactory is already connected to '$connectedUrl' and cannot switch to '$url'"
        }

        val config = HikariConfig().apply {
            jdbcUrl = url
            driverClassName = "org.postgresql.Driver"
            username = setting("database.user", AppConfig.dbUser)
            password = setting("database.password", AppConfig.dbPassword)
            maximumPoolSize = 8
            isAutoCommit = false
            // The one Exposed works with: with another one it changes it, and changes it back, in every transaction
            transactionIsolation = "TRANSACTION_READ_COMMITTED"
            // Several rows of the same table go in one trip
            addDataSourceProperty("reWriteBatchedInserts", "true")
            validate()
        }
        val dataSource = HikariDataSource(config)
        Database.connect(dataSource)

        // The pool is released when the JVM exits (production stop or end of the test run)
        Runtime.getRuntime().addShutdownHook(Thread { dataSource.close() })

        transaction {
            SchemaUtils.create(
                UsersTable,
                UserIdentitiesTable,
                PendingRegistrationsTable,
                GroupsTable,
                GroupMembersTable,
                ExpensesTable,
                ExpenseSplitsTable,
                RefreshTokensTable,
                ExchangeRatesTable,
                SettlementsTable,
                ActivityLogsTable,
                GroupInvitationsTable,
                PushDevicesTable,
                NoticesTable,
                ServerKeysTable,
                RecurringExpensesTable,
            )

            // SchemaUtils.create never alters existing tables, so columns added after the first release go here
            exec(
                "ALTER TABLE groups ADD COLUMN IF NOT EXISTS icon " +
                        "VARCHAR($GROUP_ICON_MAX_LENGTH) NOT NULL DEFAULT '$DEFAULT_GROUP_ICON'"
            )
            exec("ALTER TABLE expenses ADD COLUMN IF NOT EXISTS archived_at BIGINT")
            exec("ALTER TABLE expenses ADD COLUMN IF NOT EXISTS payers TEXT")
            exec("ALTER TABLE expenses ADD COLUMN IF NOT EXISTS items TEXT")
            exec("ALTER TABLE recurring_expenses ADD COLUMN IF NOT EXISTS payers TEXT")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS phone VARCHAR(20)")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_url VARCHAR(512)")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS birth_date VARCHAR(10)")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS gender VARCHAR(20)")
            exec("ALTER TABLE pending_registrations ADD COLUMN IF NOT EXISTS birth_date VARCHAR(10)")
            exec("CREATE UNIQUE INDEX IF NOT EXISTS users_phone_unique ON users (phone)")
            exec("ALTER TABLE group_invitations ADD COLUMN IF NOT EXISTS uses INTEGER NOT NULL DEFAULT 0")
            exec("ALTER TABLE group_invitations ADD COLUMN IF NOT EXISTS max_uses INTEGER NOT NULL DEFAULT 10")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS reset_pin_expires_at BIGINT")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS reset_pin_attempts INTEGER NOT NULL DEFAULT 0")
            // PostgreSQL does not index foreign keys by itself: without these every request goes through the whole tables
            listOf(
                "group_members (group_id)", "group_members (user_id)", "expenses (group_id, created_at)", "expense_splits (expense_id)",
                "settlements (group_id, created_at)", "activity_logs (group_id, created_at)", "recurring_expenses (group_id)",
                "notices (group_id)"
            ).forEach { on ->
                val (table, columns) = on.removeSuffix(")").split(" (")
                exec("CREATE INDEX IF NOT EXISTS ${table}_by_${columns.replace(", ", "_")} ON $on")
            }
            // The few that are still to be sent, among those of two weeks
            exec("CREATE INDEX IF NOT EXISTS notices_waiting ON notices (id) WHERE NOT pushed")
            // Emails are stored in lower case. Sessions of the accounts that change are dropped (refresh_tokens
            // references users.email); an address that would collide with an existing one is left untouched.
            exec("DELETE FROM refresh_tokens WHERE email <> lower(email)")
            exec(
                "UPDATE users SET email = lower(email) WHERE email <> lower(email) " +
                        "AND NOT EXISTS (SELECT 1 FROM users other WHERE other.email = lower(users.email))"
            )
            exec("ALTER TABLE group_members ADD COLUMN IF NOT EXISTS account_deleted BOOLEAN NOT NULL DEFAULT FALSE")
            exec("ALTER TABLE group_members ADD COLUMN IF NOT EXISTS left_at BIGINT")
            exec("ALTER TABLE group_members ADD COLUMN IF NOT EXISTS weight DOUBLE PRECISION NOT NULL DEFAULT 1")
            exec("ALTER TABLE group_members ADD COLUMN IF NOT EXISTS archived_at BIGINT")
            exec("ALTER TABLE group_members ADD COLUMN IF NOT EXISTS reviews_payments BOOLEAN NOT NULL DEFAULT FALSE")
            exec("ALTER TABLE settlements ADD COLUMN IF NOT EXISTS is_pending BOOLEAN NOT NULL DEFAULT FALSE")
            exec("ALTER TABLE settlements ADD COLUMN IF NOT EXISTS closed_at BIGINT")
            exec("ALTER TABLE expenses ADD COLUMN IF NOT EXISTS closed_at BIGINT")
            exec("ALTER TABLE activity_logs ADD COLUMN IF NOT EXISTS changes TEXT")
            // Rows created before the expiry existed get a full period from now, so nobody is logged out
            exec("ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS expires_at BIGINT NOT NULL DEFAULT 0")
            exec("UPDATE refresh_tokens SET expires_at = ${TokenManager.refreshTokenExpiresAt()} WHERE expires_at = 0")
            exec("ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS previous_token VARCHAR(512)")
            exec("ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS renewed_at BIGINT NOT NULL DEFAULT 0")
            // Tokens stored as they were (43 characters) become their hash (64), so nobody has to sign in again
            exec(
                "UPDATE refresh_tokens SET token = encode(sha256(convert_to(token, 'UTF8')), 'hex') " +
                        "WHERE length(token) = $PLAIN_REFRESH_TOKEN_LENGTH"
            )
        }

        connectedUrl = url
    }

    suspend fun <T> dbQuery(block: suspend () -> T): T = try {
        withContext(Dispatchers.IO) { suspendTransaction { block() } }
    } catch (e: SQLException) {
        // Text with a null character, which PostgreSQL cannot hold wherever it is: it is the request that is wrong, and
        // answering that the server failed would make the app try it again for ever
        if (e.sqlState == INVALID_TEXT) rejectBadRequest()
        throw e
    }

    private const val INVALID_TEXT = "22021"
}