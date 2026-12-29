# DiviShare Backend

Backend service for **DiviShare**, an expense-splitting application. Built with Kotlin and Ktor (Netty engine), it exposes a REST API designed around an **offline-first** mobile client.

## Table of Contents

1. [Overview](#1-overview)
2. [Tech Stack](#2-tech-stack)
3. [Getting Started](#3-getting-started)
4. [Configuration](#4-configuration)
5. [Project Structure](#5-project-structure)
6. [Architecture](#6-architecture)
7. [Database](#7-database)
8. [Data Models (DTOs)](#8-data-models-dtos)
9. [API Reference](#9-api-reference)
10. [Business Logic (Services)](#10-business-logic-services)
11. [Background Jobs](#11-background-jobs)
12. [Utilities, Security & Localization](#12-utilities-security--localization)
13. [Testing](#13-testing)
14. [License](#14-license)

---

## 1. Overview

Key design decisions:

- **Offline-first:** for creation requests (groups, expenses, settlements) the **mobile client generates the UUIDs** and sends them to the server. This lets the app create records locally while offline and sync them once the connection is restored. The server rejects already-existing IDs with a `DuplicateEntityException`.
- **Incremental sync:** every synced table carries `updatedAt` / `deletedAt` metadata (soft deletes). `GET /expenses/{groupId}` accepts `since` and `includeDeleted` so clients only download what changed. `GET /groups`, `GET /settlements/{groupId}` and `GET /activity-logs/{groupId}` always return the full list (`GroupService.getGroupsForUser` supports both parameters, but the route does not pass them yet).
- **Ghost users:** group members can be people without a registered account (`userId = null`), so they still take part in the group's math.
- **Audit trail:** every create / update / delete / join action in groups, expenses and settlements is recorded in an activity log.
- **Authorization by membership:** sensitive actions verify that the caller belongs to the group.

## 2. Tech Stack

Versions come from `gradle/libs.versions.toml`.

| Area            | Technology                                                                         | Version                                |
|:----------------|:-----------------------------------------------------------------------------------|:---------------------------------------|
| Framework       | Ktor (Netty engine)                                                                | `3.5.2`                                |
| Language        | Kotlin (JVM toolchain 21)                                                          | `2.3.21`                               |
| Database        | PostgreSQL (JDBC driver)                                                           | `42.7.13`                              |
| ORM             | JetBrains Exposed (`core`, `jdbc`, `java-time`)                                    | `0.45.0`                               |
| Connection pool | HikariCP                                                                           | `5.1.0`                                |
| Auth & security | Ktor Auth JWT, jBCrypt                                                             | Ktor `3.5.2`, jBCrypt `0.4`            |
| Serialization   | `kotlinx.serialization` (JSON)                                                     | Kotlin `2.3.21`                        |
| Error handling  | Ktor StatusPages                                                                   | `3.5.2`                                |
| Images          | Cloudinary (`cloudinary-http44`)                                                   | `1.36.0`                               |
| Email           | JavaMail (`javax.mail`)                                                            | `1.6.2`                                |
| Logging         | Logback Classic                                                                    | `1.5.37`                               |
| Testing         | JUnit 5 (`kotlin-test-junit5`), MockK, Testcontainers (PostgreSQL), Ktor Test Host | MockK `1.14.6`, Testcontainers `2.0.2` |

Project coordinates: group `com.jrb`, version `1.0.0-SNAPSHOT`.

**Why Exposed 0.45.0.** It is an older release than the rest of the dependencies and it was kept on purpose: the 0.4x line is the one with the classic DSL used all over the data layer (`select { }`, `update { }`, `Table`), and the later versions (0.5x and 1.0) changed those packages and signatures, so upgrading means rewriting every query without adding any feature the project needs. Queries are built with the DSL, so values always travel as statement parameters. Moving to the new API is listed as an improvement in [Known design decisions](#known-design-decisions).

## 3. Getting Started

### Prerequisites

- JDK 21
- Docker (for the local PostgreSQL database and for the integration tests)

### 1. Start a local PostgreSQL

The application's fallback database settings (see [Configuration](#4-configuration)) match this container:

```bash
docker run --name divishare-db \
  -e POSTGRES_USER=admin \
  -e POSTGRES_PASSWORD=admin \
  -e POSTGRES_DB=divishare \
  -p 5432:5432 \
  -v divishare-pgdata:/var/lib/postgresql/data \
  -d postgres:16
```

> PostgreSQL 16 is used everywhere on purpose: this local container, the Docker Compose deployment (`postgres:16`) and the integration tests (`postgres:16-alpine`, Alpine only makes the image smaller). Running the same major version avoids surprises between development, tests and production.

> `admin` / `admin` are development-only credentials. The schema is created automatically on startup, so no migration step is needed.

Next time, just run `docker start divishare-db`.

### 2. Configure environment variables

Settings and secrets are read from environment variables (`utils/AppConfig.kt`), never from the source code. For local development:

```bash
cp .env.example .env
```

Then fill in your own values in `.env`. Gradle loads this file automatically for `./gradlew run` and `./gradlew test`. The file is ignored by Git, so your credentials are never committed.

The database and the JWT secret have development defaults, so they are optional locally. Email and Cloudinary have no defaults: without them, password recovery and image uploads will fail, but the rest of the API works.

### 3. Run the server

```bash
./gradlew run
```

The server listens on `http://0.0.0.0:8080`. Check it with:

```
GET /health  ->  200 OK
```

### Gradle tasks

| Task  | Command           | Description                                                               |
|:------|:------------------|:--------------------------------------------------------------------------|
| Run   | `./gradlew run`   | Starts the Netty server on `http://0.0.0.0:8080`                          |
| Build | `./gradlew build` | Compiles the project and builds the executable                            |
| Test  | `./gradlew test`  | Runs the JUnit 5 test suite (requires Docker, see [Testing](#13-testing)) |

## 4. Configuration

`src/main/resources/application.yaml` defines the port and the main module:

```yaml
ktor:
  deployment:
    port: 8080
  application:
    modules:
      - com.jrb.MainKt.module
```

### Database

`DatabaseFactory.init(appConfig)` reads these keys from the Ktor configuration (`application.yaml` or any other config source) and falls back to the defaults below when a key is missing:

| Key                 | Default                                      |
|:--------------------|:---------------------------------------------|
| `database.url`      | `jdbc:postgresql://localhost:5432/divishare` |
| `database.user`     | `admin`                                      |
| `database.password` | `admin`                                      |

Example override in `application.yaml`:

```yaml
database:
  url: jdbc:postgresql://localhost:5432/divishare
  user: admin
  password: admin
```

### Workers

| Key               | Description                                                             |
|:------------------|:------------------------------------------------------------------------|
| `workers.enabled` | Set to `false` to skip starting both workers, `CurrencyWorker` and `AccountCleanupWorker` (useful in tests). |

### Environment variables

| Variable                | Required      | Default                                      | Description                                                            |
|:------------------------|:--------------|:---------------------------------------------|:-----------------------------------------------------------------------|
| `DB_URL`                | No            | `jdbc:postgresql://localhost:5432/divishare` | JDBC connection URL                                                    |
| `DB_USER`               | No            | `admin`                                      | Database user                                                          |
| `DB_PASSWORD`           | In production | `admin`                                      | Database password                                                      |
| `JWT_SECRET`            | In production | development-only value                       | HMAC256 signing secret (`openssl rand -base64 48`)                     |
| `JWT_ISSUER`            | No            | `http://localhost:8080/`                     | JWT issuer                                                             |
| `JWT_AUDIENCE`          | No            | `divishare-users`                            | JWT audience                                                           |
| `MAIL_HOST`             | No            | `smtp.gmail.com`                             | SMTP host                                                              |
| `MAIL_PORT`             | No            | `587`                                        | SMTP port (STARTTLS)                                                   |
| `MAIL_SENDER`           | For recovery  | -                                            | SMTP account used to send emails                                       |
| `CHECK_EMAIL_DOMAINS`   | No            | `true`                                       | Refuses sign-ups whose email domain has no mail server (DNS check, so made-up domains never get an email). It cannot tell if the mailbox exists |
| `MAIL_PASSWORD`         | For recovery  | -                                            | SMTP password (Gmail: use an App Password)                             |
| `CLOUDINARY_CLOUD_NAME` | For uploads   | -                                            | Cloudinary cloud name                                                  |
| `CLOUDINARY_API_KEY`    | For uploads   | -                                            | Cloudinary API key                                                     |
| `CLOUDINARY_API_SECRET` | For uploads   | -                                            | Cloudinary API secret                                                  |
| `PUBLIC_URL`            | No            | `https://divishare.duckdns.org` in production, `http://localhost:8080` otherwise | Public address of this server; Google returns to `PUBLIC_URL/users/google/back` |
| `GOOGLE_CLIENT_ID`      | For Google    | -                                            | Web client of Google Cloud (see [docs/GOOGLE.md](docs/GOOGLE.md))      |
| `GOOGLE_CLIENT_SECRET`  | For Google    | -                                            | Its secret. Without both, the app hides the button                     |
| `FIREBASE_ACCOUNT`      | For Android   | -                                            | Key file of Firebase in base64 (see [docs/AVISOS.md](docs/AVISOS.md)). Without it Android asks every 15 minutes |
| `CORS_ALLOWED_ORIGINS`  | For the web   | `http://localhost:8081` in development, none in production | Addresses of the web app, separated by commas            |
| `STORE_URL`             | No            | -                                            | Page in Google Play, shown in the invitation links                     |
| `TRUST_PROXY`           | No            | `true` in production                         | Reads the client address that Caddy sends, for the attempt limits      |
| `APP_ENV`               | No            | -                                            | Set to `production` to abort startup when a required secret is missing |

The remaining non-secret settings are compile-time constants in `utils/Constants.kt` (token lifetime, PIN range, grace period, localization, Cloudinary folders).

## 5. Project Structure

Sources live under `src/main/kotlin` (base package `com.jrb`).

```
divishare_backend
├── build.gradle.kts
├── settings.gradle.kts
├── .env.example                     # template for local environment variables
├── gradle/libs.versions.toml        # version catalog
├── gradle.properties
├── gradlew / gradlew.bat
├── src
│   ├── main
│   │   ├── kotlin
│   │   │   ├── main.kt              # application module (startup sequence)
│   │   │   ├── db                   # Exposed tables
│   │   │   │   ├── factory/DatabaseFactory
│   │   │   │   ├── UsersTable.kt    # UsersTable and RefreshTokensTable
│   │   │   │   ├── PendingRegistrationsTable
│   │   │   │   ├── GroupsTable, GroupMembersTable, GroupInvitationsTable
│   │   │   │   ├── ExpensesTable, ExpenseSplitsTable
│   │   │   │   ├── SettlementsTable
│   │   │   │   ├── ExchangeRatesTable
│   │   │   │   └── ActivityLogsTable
│   │   │   ├── models               # DTOs (UserModels, GroupModels, ExpenseModels,
│   │   │   │                        #   SettlementModels, BalanceModels, MediaModels,
│   │   │   │                        #   CurrencyModels, ActivityLogModels, PaginatedResponse)
│   │   │   ├── plugins              # Routing.kt, Security.kt, Serialization.kt
│   │   │   ├── routes               # User, Group, Expense, Settlement, Media, ActivityLog,
│   │   │   │                        #   Currency and Live (WebSocket) routes
│   │   │   ├── services             # User, Email, Group, Expense, Settlement, Balance,
│   │   │   │                        #   Media and ActivityLog services, plus BalanceCalculator
│   │   │   │                        #   and ExpenseSettlement (the rules both sides share)
│   │   │   ├── utils                # AppConfig, AppLogger, AuditUtils, AuthUtils, Constants,
│   │   │   │                        #   AccountPolicy, CredentialPolicy, ProfilePolicy,
│   │   │   │                        #   RequestValidation, ImageValidation, EmailDomainCheck,
│   │   │   │                        #   LiveUpdates, Exceptions, Localization, SecurityUtils,
│   │   │   │                        #   TokenManager
│   │   │   └── workers              # CurrencyWorker, AccountCleanupWorker
│   │   └── resources
│   │       ├── application.yaml
│   │       ├── logback.xml
│   │       └── messages_en.properties / messages_es.properties
│   └── test
│       └── kotlin
│           ├── ServerTest
│           ├── routes               # one file per area: access control, accounts, balance,
│           │                        #   expenses, groups, invitations, live updates, media,
│           │                        #   member removal, password recovery, profile, settlements...
│           ├── services             # ExpenseSettlementTest
│           └── support              # AuthHelper, Fixtures, Json, Request, Scenarios,
│                                    #   TestApp, TestDb
└── README.md
```

## 6. Architecture

### Startup sequence

The entry point is `io.ktor.server.netty.EngineMain`, which loads the main module `com.jrb.MainKt.module`:

1. **Database initialization:** `DatabaseFactory.init()` sets up the connection pool and creates the schema.
2. **Background workers:** starts `CurrencyWorker` and `AccountCleanupWorker` (unless `workers.enabled = false`).
3. **Plugins:** configures Serialization, Security (JWT) and Routing.

### Layers

| Layer    | Responsibility                                                         |
|:---------|:-----------------------------------------------------------------------|
| Routes   | HTTP endpoints, parameter parsing (call extensions)                    |
| Services | Business rules, authorization, transactions (`dbQuery`), audit logging |
| DB       | Exposed tables and connection management                               |
| Workers  | Scheduled background jobs                                              |
| Utils    | Tokens, security checks, audit, logging, localization                  |

### Error handling

Ktor's `StatusPages` catches `RequestRejectedException`, `BadRequestException`, `DuplicateEntityException`, `SecurityException` and `Throwable`, and returns a localized `GenericResponse` JSON instead of raw stack traces (e.g. `400 Bad Request`, `403 Forbidden`, `409 Conflict`).

Some errors are answered directly by the routes and are **not** wrapped in `GenericResponse`: an unreadable body or path id (`400`), a service that returned no result (`500` with a `*_failed` key, `404 expense_not_found` on delete) and the token checks of `getAuthenticatedUserIdOrRespond` send the localized message as a plain text body. Clients should read `message` from JSON and fall back to the raw text (the mobile app does).

```json
{
  "success": false,
  "message": "<localized message>"
}
```

Status codes used by the API:

| Code  | When                                                                                                   |
|:------|:-------------------------------------------------------------------------------------------------------|
| `400` | Malformed JSON, invalid ids, blank or too long names, amount <= 0, inconsistent splits, weak password, invalid email, invalid base64 |
| `401` | Missing or invalid token, wrong credentials, wrong or expired code in `register` or `verify-pin` (`reset-password` answers a wrong PIN with `400`) |
| `403` | The caller is not an active member of the group (expenses, settlements, receipts, members)             |
| `404` | Unknown group, member, expense, settlement or user                                                     |
| `409` | Duplicate email or phone, or member already in the group                                               |
| `413` | Image larger than 5 MB                                                                                 |
| `415` | Image that is not JPEG, PNG or WebP                                                                    |
| `429` | Recovery PIN locked after 5 wrong attempts, or a new PIN requested less than 60 s after the previous one |

### Credential policy

- Emails are trimmed and lower-cased on every public endpoint, then checked against `^[^@\s]+@[^@\s]+\.[^@\s]+$`.
- Passwords need 8 to 72 bytes (BCrypt ignores anything past 72) with an uppercase letter, a lowercase letter, a digit and a special character. The app shows these rules in sign up and reset password.
- Recovery PIN: 6 digits, valid for 15 minutes, compared in constant time. After 5 wrong attempts it stays locked until it expires. Resetting the password clears the PIN and revokes every refresh token.

### Profile data

- `phone` is optional, stored in international format (`+` and 7 to 15 digits; spaces, dashes and parentheses are removed) and unique. Accounts without a phone can coexist.
- `birthDate` is an ISO date in the past (year 1900 or later). `gender` is `MALE`, `FEMALE`, `OTHER` or `PREFER_NOT_TO_SAY`.
- `avatarUrl` is set when the user uploads an avatar and is also returned for registered members of a group.
- Anonymizing an account clears its phone, avatar, birth date and gender.
- Names of people (accounts and group members) cannot contain parentheses, so in `Name (Previous)` what is in parentheses is always the previous name. Group names are not affected.
- Renaming the account also renames the user's members in their groups, but only those that were showing the account name; a nickname or a `Name (Previous)` set when claiming a ghost member is left as the group knows it. The groups get a new `updatedAt` so clients sync them.

### Finding contacts

- `POST /users/match-contacts` receives up to 500 phones (international format) and emails taken from the contacts of the device and returns, for each key owned by an active account, the `userId`, `name` and `avatarUrl` of that account plus the `key` that matched, so the app knows which contact it belongs to. A contact with a phone and an email that belong to the same account gives one match per key.
- Nothing is stored: the keys are only compared in the query. The caller, deactivated and deleted accounts are never returned. Keys that are neither a valid phone nor an email are ignored; more than 500 answer `400`.
- Anyone who has the phone or email of a person can learn that they use the app, and their name and picture. The app asks for the contacts permission and explains it first.

### Groups: leaving, invitations and balance

- Leaving keeps the member row (same id and name) and detaches it from the user, so the expenses and settlements of that member remain and the balances of the others do not change. Groups sync incrementally, so the group and the member get a new `updatedAt`; the leaver no longer receives the group in `GET /groups`. The member gets `leftAt` (cleared again if someone claims it). If the leaver is the last registered member, the group is soft-deleted instead (and its invitation code removed).
- A removed user who joins again recovers the member they had, with their previous records.
- Invitation codes have 8 characters (no `0`, `O`, `1` or `I`), expire after 12 hours and admit as many people as their creator chose (1 to 12). Creating a new code replaces the previous one, which stops working at once. An unknown, expired, replaced or used-up code always answers `404`. Someone who is already a member, or a join that fails, does not use up the code; the preview never does.
- Claiming: a user who joins can say which ghost member of the group they are (an unregistered participant someone added by name, or their own former member after leaving). The user takes over that member, so its expenses and settlements stay and no new member is created. The member is shown with the account name first and the name the group used in parentheses, for example `Carlos Pérez (Carlos)`; if both are the same, only one is shown. Only active ghost members of that group can be claimed (`404` otherwise). A wrong claim is undone by leaving the group, which turns the member back into a ghost.
- The balance works in whole cents. Per expense, the payer is credited with the sum of the shares and each participant is debited with their own share; a settlement credits the payer and debits the receiver. A positive amount means the group owes that member. Suggested transfers pair creditors and debtors sorted by amount (largest first, then by id). `BalanceCalculator` documents these steps so the app can reproduce them offline.

### Media rules

- Receipts: only active members of the expense's group can upload or read them. The storage folder is fixed on the server and the file is named after the expense id.
- Avatars: the target user is always the authenticated user.
- Uploads are decoded and checked by their magic bytes (JPEG, PNG, WebP) and limited to 5 MB.

### Authentication

Almost every route is protected by Ktor JWT authentication (`Constants.Security.AUTH_JWT_NAME`). The API validates the signature, issuer and audience, and requires a valid `email` claim. Protected endpoints (marked with 🔒 below) need:

```
Authorization: Bearer <jwt>
```

Access tokens are short-lived (15 minutes) and carry these claims: `aud`, `iss`, `email`, `userId` and `exp`. On every request the account behind the token must still exist and not be deleted, so deleting an account invalidates its access tokens immediately. Clients renew them with `POST /users/refresh` using a refresh token and their `deviceId`; refresh tokens are rotated on use and expire after 90 days without being used (each refresh renews the period). Only their SHA-256 hash is stored. The previous token keeps working until the new one is used, for at most 72 hours, so an answer lost on its way does not close the session; a database failure answers `500`, never `401`.

## 7. Database

The schema is defined with JetBrains Exposed and created automatically at startup (`SchemaUtils.create`, no migrations). The connection is managed by the `DatabaseFactory` singleton:

- HikariCP pool with a **maximum of 3 connections**, `autoCommit` disabled and the `TRANSACTION_REPEATABLE_READ` isolation level.
- It connects **once per JVM**: Exposed keeps the default database in global state, so later `init` calls with the same URL are no-ops (this is what lets every Ktor test application reuse the connection), and switching to a different URL fails.
- The pool is closed by a JVM shutdown hook.
- Queries run through `dbQuery { }`, a suspending transaction on `Dispatchers.IO`.

### Entity relationships

```mermaid
erDiagram
  UsersTable {
    UUID id PK
    String email UK
    String password_hash "Nullable"
    String name
    String auth_provider
    String reset_pin "Nullable"
    String phone "Nullable, unique"
    String avatar_url "Nullable"
    String birth_date "Nullable"
    String gender "Nullable"
    Long reset_pin_expires_at "Nullable"
    Int reset_pin_attempts
    Boolean is_active
    Long deleted_at "Nullable"
  }

  PendingRegistrationsTable {
    String email PK
    String name
    String password_hash
    String phone "Nullable"
    String birth_date "Nullable"
    String pin
    Long expires_at
    Int attempts
  }

  RefreshTokensTable {
    String email PK, FK
    String device_id PK
    String token
    Long expires_at
  }

  GroupsTable {
    UUID id PK
    String name
    String currency
    String icon
    UUID created_by_id FK
    Long created_at
    Long updated_at
    Long deleted_at "Nullable"
  }

  GroupInvitationsTable {
    UUID id PK
    UUID group_id FK
    String code UK
    UUID created_by_id FK
    Long expires_at
    Int uses
    Int max_uses
  }

  GroupMembersTable {
    UUID id PK
    UUID group_id FK
    UUID user_id FK "Nullable (Ghost users)"
    String name
    Boolean account_deleted
    Long left_at "Nullable"
    Long updated_at
    Long deleted_at "Nullable"
  }

  ExpensesTable {
    UUID id PK
    UUID group_id FK
    UUID paid_by_id FK
    String description
    Double amount
    String category
    String receipt_url "Nullable"
    Long created_at
    Long updated_at
    Long deleted_at "Nullable"
    Long archived_at "Nullable"
  }

  ExpenseSplitsTable {
    UUID id PK
    UUID expense_id FK
    UUID owed_by_id FK
    Double amount
    Double percentage
    Long updated_at
    Long deleted_at "Nullable"
  }

  SettlementsTable {
    UUID id PK
    UUID group_id FK
    UUID payer_id FK
    UUID receiver_id FK
    Double amount
    String method
    Long created_at
    Long updated_at
    Long deleted_at "Nullable"
  }

  ActivityLogsTable {
    UUID id PK
    UUID group_id FK
    UUID user_id FK
    String entity_type
    UUID entity_id
    String action
    String changes_summary "Nullable"
    Long created_at
  }

  ExchangeRatesTable {
    String currency_code PK
    Double rate_to_usd
    Long updated_at
  }


  UsersTable ||--o{ GroupsTable : "createdById"
  UsersTable ||--o{ GroupMembersTable : "userId (nullable)"
  UsersTable ||--o{ RefreshTokensTable : "email"
  UsersTable ||--o{ ActivityLogsTable : "userId"
  UsersTable ||--o{ GroupInvitationsTable : "createdById"

  GroupsTable ||--o| GroupInvitationsTable : "groupId (at most one live)"

  GroupsTable ||--o{ GroupMembersTable : "groupId"
  GroupsTable ||--o{ ExpensesTable : "groupId"
  GroupsTable ||--o{ SettlementsTable : "groupId"
  GroupsTable ||--o{ ActivityLogsTable : "groupId"

  GroupMembersTable ||--o{ ExpensesTable : "paidById"
  GroupMembersTable ||--o{ ExpenseSplitsTable : "owedById"
  GroupMembersTable ||--o{ SettlementsTable : "payerId / receiverId"

  ExpensesTable ||--o{ ExpenseSplitsTable : "expenseId"
```

`ExchangeRatesTable` and `PendingRegistrationsTable` are standalone: a pending sign-up has no account yet, so it references nothing.

### Known design decisions

- **Amounts are `Double` in the database and in the JSON, but every calculation uses whole cents.** `BalanceCalculator` and `ExpenseSettlement` convert each amount with `round(amount * 100)` before adding anything, so balances never accumulate floating point error, and the apps do the same arithmetic with `Long` cents. Validation only checks that an amount is finite, greater than zero and at most 1,000,000,000 (and that the shares add up to the total within half a cent); more decimals are accepted and rounded when converted to cents. The cleaner design is `NUMERIC(12,2)` columns or an integer number of cents; it was not done because it changes the API contract (JSON numbers) and every service at once, so it is listed as the main improvement.
- **The schema is created by `SchemaUtils.create` plus idempotent `ALTER TABLE ... IF NOT EXISTS` statements** in `DatabaseFactory`, not by a migration tool. It is enough for a project with a single deployment; a tool such as Flyway would be the next step.
- **Exposed 0.45.0** is kept on purpose, see [Tech Stack](#2-tech-stack).

### Identity & authentication

**`UsersTable`**: registered application users.

**`PendingRegistrationsTable`**: sign-ups waiting for their email code (email as primary key, name, password hash, phone, birth date, 6-digit `pin`, `expiresAt` and the number of wrong `attempts`). The row is deleted when the account is created; expired ones are purged on the next request.

| Field          | Type      | Description                                                                                                        |
|----------------|-----------|--------------------------------------------------------------------------------------------------------------------|
| `id`           | `UUID`    | Primary key (auto-generated)                                                                                       |
| `email`        | `String`  | Unique index                                                                                                       |
| `passwordHash` | `String?` | Nullable (OAuth/social logins)                                                                                     |
| `name`         | `String`  | Display name                                                                                                       |
| `authProvider` | `String`  | Account provider, e.g. `LOCAL` for email/password accounts (password recovery is only available for `LOCAL` users) |
| `phone`        | `String?` | Optional, international format, unique when present                                                                |
| `avatarUrl`    | `String?` | Profile picture URL, set when an avatar is uploaded                                                                |
| `birthDate`    | `String?` | Optional ISO date (`yyyy-MM-dd`)                                                                                   |
| `gender`       | `String?` | Optional: `MALE`, `FEMALE`, `OTHER` or `PREFER_NOT_TO_SAY`                                                         |
| `resetPin`     | `String?` | 6-digit PIN for password resets (with `resetPinExpiresAt` and `resetPinAttempts`)                                  |
| `isActive`     | `Boolean` | Defaults to `true`                                                                                                 |
| `deletedAt`    | `Long?`   | Soft-delete timestamp                                                                                              |

**`RefreshTokensTable`**: refresh tokens, supporting multiple devices per user.

| Field      | Type     | Description                                |
|------------|----------|--------------------------------------------|
| `email`    | `String` | References `UsersTable.email` (part of PK) |
| `deviceId` | `String` | Unique device identifier (part of PK)      |
| `token`    | `String` | SHA-256 hash of the refresh token          |
| `previousToken` | `String?` | Hash of the token it replaced, still accepted for 72 hours |
| `renewedAt` | `Long` | When it was replaced |
| `expiresAt`| `Long`   | Expiry in Unix ms: 90 days from the last login or refresh (sliding) |

### Groups & members

**`GroupInvitationsTable`**: the live invitation code of a group (at most one per group; the `AccountCleanupWorker` deletes the expired ones, see [Background Jobs](#11-background-jobs)).

| Field         | Type     | Description                                      |
|---------------|----------|--------------------------------------------------|
| `id`          | `UUID`   | Primary key                                      |
| `groupId`     | `UUID`   | References `GroupsTable`                         |
| `code`        | `String` | Unique, 8 characters                             |
| `createdById` | `UUID`   | References `UsersTable`                          |
| `expiresAt`   | `Long`   | Unix ms, 12 hours after it was created           |
| `uses`        | `Int`    | People who joined with it so far                 |
| `maxUses`     | `Int`    | People allowed to join, chosen by its creator (1 to 12) |

**`GroupsTable`**

| Field                     | Type     | Description                       |
|---------------------------|----------|-----------------------------------|
| `id`                      | `UUID`   | Primary key                       |
| `name`                    | `String` | Group name                        |
| `currency`                | `String` | Base currency code (3 chars)      |
| `icon`                    | `String` | Icon key the apps draw for the group (up to 32 chars, `general` by default); changed with `PUT /groups/{id}` |
| `createdById`             | `UUID`   | References `UsersTable` (creator) |
| `createdAt` / `updatedAt` | `Long`   | Sync & audit metadata             |
| `deletedAt`               | `Long?`  | Soft delete                       |

**`GroupMembersTable`**: participants of a group, including **ghost users** (no registered account). A unique index on `groupId` + `userId` prevents duplicates.

| Field       | Type     | Description                                     |
|-------------|----------|-------------------------------------------------|
| `id`        | `UUID`   | Primary key                                     |
| `groupId`   | `UUID`   | References `GroupsTable`                        |
| `userId`    | `UUID?`  | References `UsersTable`; `null` for ghost users |
| `name`      | `String` | Display name (useful for ghosts or nicknames)   |
| `accountDeleted` | `Boolean` | `true` once the person's account was anonymized; `name` is then an anonymous placeholder |
| `leftAt` | `Long?` | When the person left the group on their own; the member stays as a ghost with the same name and records |
| `updatedAt` | `Long`   | Sync metadata                                   |
| `deletedAt` | `Long?`  | Soft delete                                     |

### Expenses & settlements

**`ExpensesTable`**

| Field                     | Type      | Description                                          |
|---------------------------|-----------|------------------------------------------------------|
| `id`                      | `UUID`    | Primary key                                          |
| `groupId`                 | `UUID`    | References `GroupsTable` (cascades on delete)        |
| `paidById`                | `UUID`    | References `GroupMembersTable` (restricts on delete) |
| `description`             | `String`  | What was bought (e.g. "Dinner")                      |
| `amount`                  | `Double`  | Total cost                                           |
| `category`                | `String`  | Expense category                                     |
| `receiptUrl`              | `String?` | Optional receipt image URL                           |
| `createdAt` / `updatedAt` | `Long`    | Sync metadata                                        |
| `deletedAt`               | `Long?`   | Soft delete (the expense was not paid at all)        |
| `archivedAt`              | `Long?`   | Set instead of `deletedAt` when a fully paid expense is deleted: it leaves the list but its amounts stay in the balances |

**`ExpenseSplitsTable`**: who owes what for a given expense.

| Field        | Type     | Description                                 |
|--------------|----------|---------------------------------------------|
| `id`         | `UUID`   | Primary key                                 |
| `expenseId`  | `UUID`   | References `ExpensesTable`                  |
| `owedById`   | `UUID`   | References `GroupMembersTable` (the debtor) |
| `amount`     | `Double` | Exact amount owed                           |
| `percentage` | `Double` | Percentage of the total expense             |
| `updatedAt`  | `Long`   | Sync metadata                               |
| `deletedAt`  | `Long?`  | Soft delete                                 |

**`SettlementsTable`**: payments between members to settle debts.

| Field                     | Type     | Description                                   |
|---------------------------|----------|-----------------------------------------------|
| `id`                      | `UUID`   | Primary key                                   |
| `groupId`                 | `UUID`   | References `GroupsTable`                      |
| `payerId`                 | `UUID`   | References `GroupMembersTable` (who pays)     |
| `receiverId`              | `UUID`   | References `GroupMembersTable` (who receives) |
| `amount`                  | `Double` | Amount settled                                |
| `method`                  | `String` | `PAID` (money changed hands) or `WAIVED` (the receiver forgives the debt, which is also how a guest's share is covered). Any other text is stored but has no meaning |
| `createdAt` / `updatedAt` | `Long`   | Sync metadata                                 |
| `deletedAt`               | `Long?`  | Soft delete                                   |

### System & audit

**`ExchangeRatesTable`**: currency conversion rates.

| Field | Type | Description |
|---|---|---|
| `currencyCode` | `String` | Primary key (3 chars, e.g. `EUR`) |
| `rateToUsd` | `Double` | Rate against USD |
| `updatedAt` | `Long` | Last update timestamp |

**`ActivityLogsTable`**: audit trail of what happens inside a group.

| Field            | Type      | Description                                             |
|------------------|-----------|---------------------------------------------------------|
| `id`             | `UUID`    | Primary key                                             |
| `groupId`        | `UUID`    | References `GroupsTable`                                |
| `userId`         | `UUID`    | References `UsersTable` (registered user who acted)     |
| `entityType`     | `String`  | `EXPENSE`, `SETTLEMENT`, `MEMBER`, `GROUP`, `RECEIPT`   |
| `entityId`       | `UUID`    | ID of the affected entity                               |
| `action`         | `String`  | `CREATE`, `UPDATE`, `DELETE`, `JOIN`, `LEAVE`           |
| `changesSummary` | `String?` | JSON text with the changes (e.g. `{"field": "amount"}`) |
| `createdAt`      | `Long`    | Event timestamp                                         |

## 8. Data Models (DTOs)

All payloads are serialized with `kotlinx.serialization`.

### Authentication & identity

| Model                    | Purpose & key fields                                                                        |
|:-------------------------|:--------------------------------------------------------------------------------------------|
| `RegisterRequest`        | `email`, `name`, `password`, optional `phone` (international format, unique)                |
| `UserDto`                | `id`, `email`, `name`, optional `phone`, `avatarUrl`, `birthDate` (`yyyy-MM-dd`), `gender`    |
| `UpdateProfileRequest`   | `name`, optional `phone`, `birthDate`, `gender`; a missing field clears the stored value      |
| `MatchContactsRequest`   | `keys`: phones in international format and emails from the contacts (max 500)                 |
| `ContactMatchesDto`      | `matches`: list of `key`, `userId`, `name`, optional `avatarUrl`                              |
| `LoginRequest`           | `email`, `password`, `deviceId`                                                             |
| `AuthResponse`           | `success`, `message`, and optional `userId`, `token` (JWT), `refreshToken` (default `null`) |
| `RefreshTokenRequest`    | `email`, `refreshToken`, `deviceId`                                                         |
| `RecoverPasswordRequest` | `email`                                                                                     |
| `VerifyPinRequest`       | `email`, `pin`                                                                              |
| `ResetPasswordRequest`   | `email`, `pin`, `newPassword`                                                               |
| `GenericResponse`        | `success`, `message`; used for simple acknowledgements and errors                           |

Internally, login uses a `LoginResult` sealed class with the states `Success(userId)`, `InvalidCredentials`, `DeactivatedReactivateNeeded`, `PermanentlyDeleted` and `WrongAuthProvider`.

### Groups & members

| Model                    | Purpose & key fields                                                                                                                             |
|:-------------------------|:-------------------------------------------------------------------------------------------------------------------------------------------------|
| `GroupDto`               | `id`, `name`, `currency`, `createdById`, `createdAt`, `updatedAt`, optional `deletedAt`, embedded `members` (`GroupMemberDto`, empty by default) |
| `GroupMemberDto`         | `id`, `groupId`, `userId` (nullable: `null` for ghost users), `name`, `accountDeleted` (default `false`), optional `leftAt`, optional `avatarUrl`, `updatedAt`, optional `deletedAt` |
| `CreateGroupRequest`     | `id` (client-generated), `name`, `currency`, `createdAt`, `initialMembers` (list of `CreateMemberRequest`)                                       |
| `CreateMemberRequest`    | `userId` (nullable), `name`, `id` (optional, client-generated; repeating the request with the same `id` adds nothing)                              |
| `AddGroupMembersRequest` | `members`: list of `CreateMemberRequest`                                                                                                         |
| `InvitationDto`          | `code`, `expiresAt`, `maxUses`, `uses`                                                                                                           |
| `CreateInvitationRequest` | `maxUses`: how many people can use the code (1 to 12)                                                                                          |
| `InvitationPreviewDto`   | `groupId`, `groupName`, `icon`, `memberCount`, `claimableMembers` (`id`, `name`)                                                                 |
| `JoinGroupRequest`       | `code`, optional `claimMemberId` (a ghost member of the group that the user takes over)                                                          |
| `BalanceDto`             | `groupId`, `currency`, `computedAt`, `balances` (`memberId`, `amount`), `transfers` (`fromMemberId`, `toMemberId`, `amount`)                     |

### Expenses & splits

| Model                       | Purpose & key fields                                                                                                                                                                  |
|:----------------------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `ExpenseDto`                | `id`, `groupId`, `paidById`, `description`, `amount`, `category`, optional `receiptUrl`, `createdAt`, `updatedAt`, optional `deletedAt`, embedded `splits` (`ExpenseSplitDto`)        |
| `ExpenseSplitDto`           | `id`, `expenseId`, `owedById`, `amount`, `percentage`, `updatedAt`, optional `deletedAt`                                                                                              |
| `CreateExpenseRequest`      | Client-generated `id`, `groupId`, `paidById`, `description`, `amount`, `category`, optional `receiptUrl`, `createdAt`, and a mandatory list of `splits` (`CreateExpenseSplitRequest`) |
| `CreateExpenseSplitRequest` | Client-generated `id`, `owedById`, `amount`, `percentage`                                                                                                                             |
| `UpdateExpenseRequest`      | `description`, `amount`, `category`, optional `receiptUrl`, `splits` (replaces the previous ones)                                                                                     |

### Settlements

| Model                     | Purpose & key fields                                                                                         |
|:--------------------------|:-------------------------------------------------------------------------------------------------------------|
| `SettlementDto`           | `id`, `groupId`, `payerId`, `receiverId`, `amount`, `method`, `createdAt`, `updatedAt`, optional `deletedAt` |
| `CreateSettlementRequest` | Client-generated `id`, `groupId`, `payerId`, `receiverId`, `amount`, `method`, `createdAt`                   |
| `UpdateSettlementRequest` | `amount`, `method`                                                                                           |

### Media & uploads

| Model                       | Purpose & key fields                                         |
|:----------------------------|:-------------------------------------------------------------|
| `UploadReceiptImageRequest` | `expenseId`, `base64Image` |
| `UploadAvatarRequest`       | `base64Image`                                                |
| `UploadResponse`            | `success`, `message`, `imageUrl` (Cloudinary)                |

### System, sync & pagination

| Model                       | Purpose & key fields                                            |
|:----------------------------|:----------------------------------------------------------------|
| `PaginatedResponse<T>`      | `items`, `page`, `limit`, `totalItems`, `totalPages`, `hasMore` |
| `ActivityLogDto`            | `id`, `groupId`, `userId`, `actorName` (account name, still known after the person leaves), `entityType`, `entityId`, `action`, `changesSummary`, `createdAt` |
| `ExternalApiRatesResponse`  | Raw `rates` map from the external currency provider             |
| `CurrencyRatesSyncResponse` | `success`, `message`, `lastUpdatedAt`, current `rates` map      |

## 9. API Reference

Legend: 🌐 public, 🔒 requires `Bearer` JWT. Responses are JSON, except `/health` (`OK` as text) and the route-level errors described in [Error handling](#error-handling).

### Users & authentication (`/users`)

| Method   | Endpoint                  | Auth | Description                                                                                                                                  |
|:---------|:--------------------------|:----:|:---------------------------------------------------------------------------------------------------------------------------------------------|
| `POST`   | `/users/register-code`    |  🌐  | First step of the sign-up (`RegisterRequest`: `name`, `email`, `password`, optional `phone` in international format and `birthDate` as `yyyy-MM-dd`): validates the data and emails a 6-digit code. No account is created yet; asking again replaces the earlier attempt (one code per minute) |
| `POST`   | `/users/register`         |  🌐  | Second step: `email` + `pin` create the account with the data of the first step (`401` wrong or expired code, `429` after 5 wrong attempts, `409` email already registered) |
| `POST`   | `/users/login`            |  🌐  | Authenticates and returns JWT + refresh token                                                                                                |
| `POST`   | `/users/refresh`          |  🌐  | Issues a new JWT from a valid refresh token and device ID                                                                                    |
| `GET`    | `/legal/{page}`           |  🌐  | Public web pages (`privacidad`, `terminos`, `eliminar-cuenta`) that the app and Google Play link to. The files are in `resources/legal` |
| `POST`   | `/users/logout`           |  🔒  | Revokes the refresh token of the given `deviceId`; other devices keep their session                                                          |
| `GET`    | `/users/me`               |  🔒  | Returns the profile of the authenticated user (`UserDto`) |
| `PUT`    | `/users/me`               |  🔒  | Updates `name`, `phone`, `birthDate` and `gender` (the email cannot be changed) |
| `POST`   | `/users/match-contacts`   |  🔒  | Finds which phones and emails from the device contacts belong to active accounts (max 500 keys) |
| `POST`   | `/users/recover-password` |  🌐  | Generates and emails a 6-digit recovery PIN                                                                                                  |
| `POST`   | `/users/verify-pin`       |  🌐  | Checks the PIN without using it up (a wrong one counts as an attempt; only `reset-password` clears it). The mobile app calls it as soon as the sixth digit is typed, so the person knows the code is right before choosing a password |
| `POST`   | `/users/reset-password`   |  🌐  | Sets the new password with the PIN, which is checked again here, signs the account out of every device and reactivates it if it was pending deletion. This is the call that really changes the password |
| `DELETE` | `/users`                  |  🔒  | Soft-deletes the authenticated user (email taken from the JWT); see the 30-day grace period in [Business Logic](#10-business-logic-services) |

### Groups (`/groups`)

| Method   | Endpoint                               | Auth | Description                          |
|:---------|:---------------------------------------|:----:|:-------------------------------------|
| `POST`   | `/groups`                              |  🔒  | Creates a group with initial members |
| `GET`    | `/groups`                              |  🔒  | Lists the groups the user belongs to |
| `POST`   | `/groups/{groupId}/members`            |  🔒  | Adds members (registered or ghost)   |
| `DELETE` | `/groups/{groupId}/members/{memberId}` |  🔒  | Removes a member. Only the creator of the group can, and never themself |
| `PUT`    | `/groups/{groupId}`                    |  🔒  | Updates the name and icon of a group |
| `POST`   | `/groups/{groupId}/leave`              |  🔒  | The caller leaves and stays as a former member with the same name and records (`leftAt` is set). If they are the last registered member the group is deleted |
| `POST`   | `/groups/{groupId}/invitation`         |  🔒  | Creates an invitation code (valid 12 h) for the number of people in `maxUses` (1 to 12); it replaces the previous code, which stops working |
| `GET`    | `/groups/{groupId}/invitation`         |  🔒  | The live invitation (`code`, `expiresAt`, `maxUses`, `uses`), or `404` if there is none; lets the app share it again or warn that a new one replaces it |
| `GET`    | `/groups/join/{code}`                  |  🔒  | Previews the group of a code and the ghost members that can be claimed; does not use the code |
| `POST`   | `/groups/join`                         |  🔒  | Joins the group of an invitation code, as a new member or taking over a ghost member; returns the group |
| `GET`    | `/groups/{groupId}/balance`            |  🔒  | Net balance of every member and the suggested transfers |

### Expenses (`/expenses`)

| Method   | Endpoint                | Auth | Description                                                              |
|:---------|:------------------------|:----:|:-------------------------------------------------------------------------|
| `POST`   | `/expenses`             |  🔒  | Creates an expense with its splits                                       |
| `GET`    | `/expenses/{groupId}`   |  🔒  | Paginated list. Query params: `page`, `limit`, `includeDeleted`, `since` |
| `PUT`    | `/expenses/{expenseId}` |  🔒  | Updates an expense and replaces all its splits                           |
| `DELETE` | `/expenses/{expenseId}` |  🔒  | Deletes an expense by how much of it has been paid (see below)           |

**Deleting an expense.** Payments are not tied to an expense, so they are given out in order: what one person paid another covers the oldest expenses between them first.
- Nobody has paid it: it is soft-deleted and the balances change.
- Everybody has paid it in full: it is archived (`archivedAt`). It leaves the list on the app but still counts in the balances, so nothing people owe changes. An archived expense cannot be edited.
- Some have paid and others have not: `409` (`expense_partly_settled`); it can be deleted once it is paid in full.

### Settlements (`/settlements`)

| Method   | Endpoint                      | Auth | Description                      |
|:---------|:------------------------------|:----:|:---------------------------------|
| `POST`   | `/settlements`                |  🔒  | Creates a settlement. The caller must be the payer or the receiver (the group creator acts for members without an account). `method` `WAIVED` ("guest") can only be registered by the receiver |
| `GET`    | `/settlements/{groupId}`      |  🔒  | Paginated list (`page`, `limit`) |
| `PUT`    | `/settlements/{settlementId}` |  🔒  | Updates amount or method         |
| `POST`   | `/settlements/{settlementId}/confirm` |  🔒  | The receiver confirms a payment that was waiting for them |
| `DELETE` | `/settlements/{settlementId}` |  🔒  | Soft-deletes a settlement        |
| `PUT`    | `/groups/{groupId}/payment-review` |  🔒  | `{"reviewsPayments": true}`: whether the caller confirms the payments others register to them |

**Payments to confirm.** When the receiver checks their payments, one registered by somebody else is stored with `isPending: true` and does not count in the balances until they confirm it. Saying that it has not arrived is deleting it; the payer is told either way. It can also be chosen on joining (`reviewsPayments` in `POST /groups/join`).

**Settled accounts.** When the expenses and payments that are still open among some people add up to zero and somebody has paid, all of them get the same `closedAt` (the day of the last one). A closed expense cannot be edited (`409`, `expense_closed`); deleting one of its payments opens the account again. A later expense, even with an earlier date, belongs to another account.

### Media (`/media`)

| Method | Endpoint                       | Auth | Description                                              |
|:-------|:-------------------------------|:----:|:---------------------------------------------------------|
| `POST` | `/media/upload`                |  🔒  | Uploads a base64 receipt image for an `expenseId`        |
| `GET`  | `/media/receipt/{expenseId}`   |  🔒  | Redirects to the receipt image URL                       |
| `POST` | `/media/avatar/upload`         |  🔒  | Uploads a base64 avatar (target user taken from the JWT) |
| `GET`  | `/media/avatar/{targetUserId}` |  🔒  | Redirects to the user's avatar URL                       |

### Activity logs & system

| Method | Endpoint                   | Auth | Description                         |
|:-------|:---------------------------|:----:|:------------------------------------|
| `GET`  | `/activity-logs/{groupId}` |  🔒  | Paginated audit trail of a group. `changesSummary` carries the name the entry is about (expense, member) |
| `GET`  | `/currencies/sync`         |  🌐  | Latest exchange rates mapped to USD |
| `GET`  | `/health`                  |  🌐  | Health check, returns `200 OK`      |

### Live updates (`/live`)

| Protocol  | Endpoint | Auth | Description                                                                  |
|:----------|:---------|:----:|:-----------------------------------------------------------------------------|
| WebSocket | `/live`  |  🔒  | Pushes `{"type":"group_changed","groupId":"…"}` to the members of a changed group |

The device keeps the connection open while the app is in front and sends the `Authorization: Bearer` header in the handshake. The notice carries no data: the device asks for the news through the normal endpoints, so every permission check still applies. Changes made in a burst (about 300 ms) are announced once per group. Postman collections cannot store WebSocket requests: open a new *WebSocket* request in Postman (`ws://localhost:8080/live`, header `Authorization: Bearer {{token}}`) and make changes with a second user.

### Examples

**Login**: `POST /users/login`

```json
{
  "email": "user@example.com",
  "password": "********",
  "deviceId": "my-device-id"
}
```

Response:

```json
{
  "success": true,
  "message": "Inicio de sesión correcto",
  "userId": "<uuid>",
  "token": "<jwt>",
  "refreshToken": "<refresh-token>"
}
```

The `message` is localized according to the `Accept-Language` header (`EN` / `ES`).

**Exchange rates**: `GET /currencies/sync` (rates truncated)

```json
{
  "success": true,
  "message": null,
  "lastUpdatedAt": 1793099859375,
  "rates": {
    "USD": 1.0,
    "EUR": 0.893935,
    "GBP": 0.749228,
    "JPY": 157.437384
  }
}
```

`lastUpdatedAt` is a Unix timestamp in milliseconds and every rate is expressed against USD.

**Create group**: `POST /groups`. The client generates every `id`.

```json
{
  "id": "<group-uuid>",
  "name": "Trip to Rome",
  "currency": "EUR",
  "createdAt": 1793099859375,
  "initialMembers": [
    { "userId": "<registered-user-uuid>", "name": "Alice" },
    { "userId": null, "name": "Bob (ghost user)" }
  ]
}
```

**Create expense**: `POST /expenses`

```json
{
  "id": "<expense-uuid>",
  "groupId": "<group-uuid>",
  "paidById": "<group-member-uuid>",
  "description": "Dinner",
  "amount": 60.0,
  "category": "FOOD",
  "receiptUrl": null,
  "createdAt": 1793099859375,
  "splits": [
    { "id": "<split-uuid>", "owedById": "<group-member-uuid>", "amount": 30.0, "percentage": 50.0 },
    { "id": "<split-uuid>", "owedById": "<group-member-uuid>", "amount": 30.0, "percentage": 50.0 }
  ]
}
```

`paidById` and `owedById` are **group member IDs** (`GroupMembersTable.id`), not user IDs. `category` values shown here are illustrative.

**Incremental sync**: `GET /expenses/{groupId}?page=1&limit=50&since=1793099859375&includeDeleted=true`

Returns a `PaginatedResponse<ExpenseDto>` with `items`, `page`, `limit`, `totalItems`, `totalPages` and `hasMore`. With `includeDeleted=true`, soft-deleted expenses are included (with `deletedAt` set) so the client can remove them locally.

## 10. Business Logic (Services)

Services orchestrate database transactions (wrapped in `dbQuery` blocks), enforce security policies and emit audit entries. Sensitive actions call `SecurityUtils.ensureUserIsGroupMember` first.

| Service              | Responsibilities                                                                                                                                                                                                                                                                                                                                                                                                 |
|:---------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `UserService`        | Passwords hashed with **BCrypt** (unique salt); JWT refresh token rotation and validation; 3-step password recovery (generate numeric PIN, validate PIN, reset password); **soft delete** of accounts (`isActive = false` + `deletedAt`) with a 30-day grace period; at login, a deactivated account must reset its password to be reactivated, and one past the grace period is reported as permanently deleted and can no longer recover its password (`AccountPolicy`); refresh tokens expire after 90 days and `/users/logout` revokes the one of a device |
| `EmailService`       | Sends the sign-up codes and recovery PINs with `javax.mail` over SMTP with STARTTLS. Without `MAIL_SENDER` (or in tests) nothing is sent and, outside production, the message with the code is written to the log; `register-code` still answers `200`                                                                                                                                                                                                                                                                                                                             |
| `GroupService`       | Creates groups and manages memberships; supports ghost users (`null` userId); prevents adding the same registered user twice to a group                                                                                                                                                                                                                                                                          |
| `ExpenseService`     | Aborts on duplicate expense/split IDs (`DuplicateEntityException`); pagination with SQL `LIMIT`/`OFFSET`; `includeDeleted` and `since` for sync; updates replace the old splits atomically in one transaction                                                                                                                                                                                                    |
| `SettlementService`  | Debt repayments with pagination (`page`, `limit`, no `since`/`includeDeleted`) and soft deletes. The payer/receiver rule applies when a payment is created; editing or deleting one only requires being a member of the group                                                                                                                                                                                                                                                                                                                                   |
| `MediaService`       | Cloudinary integration; uses the entity UUID as `public_id` (so re-uploading overwrites the image); returns secure HTTPS URLs                                                                                                                                                                                                                                                                                    |
| `ActivityLogService` | Returns the paginated audit trail; entries are written via `AuditUtils`                                                                                                                                                                                                                                                                                                                                          |

## 11. Background Jobs

### `CurrencyWorker`

Keeps the exchange rate table up to date so expenses can be converted across currencies.

- **Scheduler:** `SingleThreadScheduledExecutor`
- **Frequency:** every **24 hours**
- **Steps:**
  1. Calls the external exchange rate API (`Constants.ExternalApis.EXCHANGE_RATES_URL`) with Java's native `HttpClient`.
  2. Parses the JSON with `kotlinx.serialization`.
  3. Wipes the old rows from `ExchangeRatesTable`.
  4. `batchInsert`s the fresh rates (against USD).
- Can be disabled with `workers.enabled = false`.

### `AccountCleanupWorker`

Housekeeping for sessions, invitations and deleted accounts.

- **Scheduler:** `SingleThreadScheduledExecutor`, first run one minute after startup
- **Frequency:** every **24 hours**
- **Steps:**
  1. Deletes the refresh tokens whose `expiresAt` has passed.
  2. Deletes the group invitations whose `expiresAt` has passed.
  3. Anonymizes every account deleted more than **30 days** ago (`Constants.User.GRACE_PERIOD_DAYS`): email becomes `deleted_<userId>@deleted.divishare.local`, the name becomes `Deleted User`, and the password hash and reset PIN are cleared.
  4. The memberships of that user keep their place in the group (balances and history are preserved) but are renamed to `Deleted User` and flagged with `accountDeleted = true`, so clients can show a localized label. Both the member and the group get a new `updatedAt` so clients pick the change up in their next incremental sync.
  5. Removes the user's avatar from Cloudinary beforehand. A failure there is logged and does not stop the anonymization.
- Accounts are anonymized, not physically deleted, because groups, members and audit entries reference them. The original email becomes free to register again.
- One transaction per account, so a failure on one account does not block the rest. The job never throws, so a failed pass does not cancel the following ones.
- Can be disabled with `workers.enabled = false`; tests build the worker with a fake `removeAvatar` and trigger a pass with `runOnce(now)`.

## 12. Utilities, Security & Localization

| Component                     | Description                                                                                                                       |
|:------------------------------|:----------------------------------------------------------------------------------------------------------------------------------|
| `AppConfig`                   | Reads settings and secrets (database, JWT, SMTP, Cloudinary) from environment variables, with development defaults for local runs |
| `TokenManager`                | Generates 15-minute JWT access tokens (`HMAC256`) and cryptographically secure random 32-byte Base64 refresh tokens               |
| `SecurityUtils`               | `ensureUserIsGroupMember` verifies active group membership                                                                        |
| `AuditUtils`                  | Inserts audit records into `ActivityLogsTable` on create, update, delete and membership changes                                   |
| `AppLogger`                   | Global logger wrapping SLF4J under the tag `DivishareBackend`                                                                     |
| `Localization` & messages     | Resolves the `Accept-Language` header (`EN` / `ES`) and serves strings from `messages_en.properties` / `messages_es.properties`   |
| `AuthUtils` / call extensions | `getAuthenticatedUserIdOrRespond`, `getUuidPathParameterOrRespond`, `getPaginationParams` on Ktor's `ApplicationCall`             |
| `Exceptions`                  | Custom exceptions such as `DuplicateEntityException`, mapped by `StatusPages`                                                     |

## 13. Testing

Integration tests start a real Ktor server and a real PostgreSQL database, so endpoints are exercised the same way the mobile app calls them. **Docker must be running** (Testcontainers).

```bash
./gradlew test
```

### Emails in tests

By default the tests never send an email: `runTestApp` switches the delivery off, because the codes are written straight into the database. To test the real mail service on purpose:

```bash
# Everything, sending the emails the tests trigger (they go to made-up addresses: avoid it)
TEST_SEND_EMAILS=true ./gradlew test

# Only one real message, to an address of yours
TEST_SEND_EMAILS=true TEST_MAIL_TO=you@example.com ./gradlew test --tests "*EmailDeliveryTest*"
```

The mail account comes from `MAIL_SENDER` and `MAIL_PASSWORD` as usual.

### Tooling

- **Ktor Test Host:** `testApplication` runs the routing layer in memory, without binding a network port.
- **Testcontainers:** real `postgres:16-alpine` database.
- **Assertions:** `kotlin.test` (JUnit 5).
- **HTTP client:** Ktor `HttpClient` with JSON content negotiation, emulating the mobile app.

### Isolation

1. **`TestDb` singleton:** starts the PostgreSQL container once per test run.
2. **Fast cleanup:** before each test, `TRUNCATE TABLE ... RESTART IDENTITY CASCADE` runs across all public tables.
3. **`runTestApp` wrapper (`TestApp.kt`):** injects the Testcontainers JDBC URL into the Ktor `ApplicationConfig` (bypassing `application.yaml`) and checks that tests never run against a production/local database.

### Fixtures & scenarios

Test helpers live in `src/test/kotlin/support`: `AuthHelper`, `Fixtures`, `Json`, `Request`, `Scenarios`, `TestApp` and `TestDb`.

- **`Fixtures`:** centralized builders for JSON request payloads; generates UUIDs client-side to mimic offline-first behavior.
- **`newWorld()`:** creates a full test context (`World`) with an `owner` (group creator), a `member` (invited), an `outsider` (registered, not in the group) and a `groupId`.

### Coverage areas

**Access control**
- An `outsider` gets a `4xx` and cannot read, create, update or delete anything in a group they don't belong to.
- A member removed by the owner immediately loses access to `/expenses`, `/settlements` and `/activity-logs`.

**JWT & auth flows**
- Tampered JWT signatures are rejected with `401`.
- A refresh token stops working once the token that replaced it is used, or after 72 hours; then it returns `401`.
- Logging in on a second device issues a separate refresh token without invalidating the first device's session.

**Offline-first sync & pagination**
- `includeDeleted`: soft-deleted expenses disappear from default lists but are returned with `?includeDeleted=true`.
- `since`: only records modified after the given timestamp are returned.
- Invalid pagination values (`?page=-1`, `?limit=1000000`, `?page=abc`) never cause a `500`; the server falls back to safe limits.

**Live updates**
- A member connected to `/live` is told when someone else changes the group; an outsider receives nothing.

**Data integrity**
- Inserting the same member twice neither crashes the server nor duplicates records.
- Ghost members (no `userId`) can be created and manipulated.
- Replacing an expense's splits soft-deletes the old ones.

## 14. License

Released under the [Apache License 2.0](LICENSE), the same as the mobile app, so the whole project has one license. You are free to use, copy, modify and distribute this code, as long as the license text and copyright notices are kept; the license also includes an explicit patent grant.

This project was created for research and learning purposes and as a portfolio piece.