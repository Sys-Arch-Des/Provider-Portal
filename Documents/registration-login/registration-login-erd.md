# Provider registration, login and sessions ERDs

**Khuu Thien Quang · Milestone 1 · Ultimo · Design v1.1**

This design covers Provider Portal SRS §§2.1–2.2 and the Identity side of §2.3. Registration assigns one permanent ID to the accommodation provider’s account. Identity stores it as `account_id`, and other features use the same value as `provider_id`. The partner contract calls it `providerId`. [Partner API contract](../api-contract.md)

Start with one record at either end and read the marks beside the other entity. Two bars mean exactly one. A circle and a bar mean zero or one. A circle and a crow’s foot mean zero or more. A bar and a crow’s foot mean one or more. Solid lines connect records within a database. Dashed lines show logical references, including links across stores or services. At a crossing, a small gap shows where two separate lines pass each other.

## Core relationships

The permanent account ID connects sign-in, placement and sessions. Profile, Rooms and Booking use the same value as the provider ID.

![Core relationships ERD](./erd-core.png)

<details>
<summary>Mermaid source</summary>

```mermaid
erDiagram
    direction LR
    ACCOUNT_PLACEMENT ||--|{ LOGIN_DIRECTORY_ENTRY : claims
    ACCOUNT_PLACEMENT ||..o| PROVIDER_ACCOUNT : locates
    PROVIDER_ACCOUNT ||--o{ APP_SESSION : opens
    PROVIDER_ACCOUNT ||..o| PROVIDER_PROFILE : identifies
    PROVIDER_ACCOUNT ||..o{ BRANCH : owns
    BRANCH ||--o{ ROOM : contains
    ROOM ||..o{ BOOKING : receives
    PROVIDER_ACCOUNT ||..o{ BOOKING : manages
```

</details>

## Shared Identity database

The shared PostgreSQL database records registration attempts, identifier claims, the selected shard and account moves.

![Shared Identity database ERD](./erd-identity-directory.png)

<details>
<summary>Mermaid source</summary>

```mermaid
erDiagram
    COUNTRY {
        code country_code PK
        string display_name
    }
    SHARD {
        id shard_id PK
        string destination_ref
        boolean is_default
    }
    RESIDENCE_SHARD_MAP {
        code country_code PK, FK
        id shard_id FK
    }
    REGISTRATION_ATTEMPT {
        id attempt_id PK
        hash attempt_token_hash
        enum auth_method
        enum status
        json accepted_fields
        hash pending_password_hash
        string sso_issuer
        string sso_subject
        time started_at
    }
    ACCOUNT_PLACEMENT {
        id account_id PK
        id shard_id FK
        id registration_attempt_id FK, UK
        enum status
        time reserved_at
    }
    LOGIN_DIRECTORY_ENTRY {
        enum identifier_type PK
        string identifier_value PK
        id account_id FK
        enum state
        id change_id
    }
    SSO_IDENTITY {
        string issuer PK
        string subject PK
        id account_id FK, UK
    }
    ACCOUNT_MOVE {
        id move_id PK
        id account_id FK
        code requested_country FK
        id source_shard_id FK
        id destination_shard_id FK
        int generation
        enum state
    }
    COUNTRY ||--o| RESIDENCE_SHARD_MAP : maps
    SHARD ||--o{ RESIDENCE_SHARD_MAP : serves
    SHARD ||--o{ ACCOUNT_PLACEMENT : hosts
    REGISTRATION_ATTEMPT ||--o| ACCOUNT_PLACEMENT : reserves
    ACCOUNT_PLACEMENT ||--|{ LOGIN_DIRECTORY_ENTRY : claims
    ACCOUNT_PLACEMENT ||--o| SSO_IDENTITY : binds
    ACCOUNT_PLACEMENT ||--o{ ACCOUNT_MOVE : tracks
    COUNTRY ||--o{ ACCOUNT_MOVE : requested
    SHARD ||--o{ ACCOUNT_MOVE : source
    SHARD ||--o{ ACCOUNT_MOVE : destination
```

</details>

## References across stores

Profile, Rooms and Booking reference Identity by ID. The public profile is optional and has its own owner. Redis has separate routing and revocation stores.

![References across stores ERD](./erd-cross-store.png)

<details>
<summary>Mermaid source</summary>

```mermaid
erDiagram
    PROVIDER_PROFILE {
        id provider_id PK
        string display_name
        enum category
        string logo_ref
    }
    BRANCH {
        id branch_id PK
        id provider_id
    }
    ROOM {
        id room_id PK
        id branch_id FK
    }
    BOOKING {
        id booking_id PK
        id room_id
        id provider_id
        enum status
    }
    ROUTE_CACHE {
        enum identifier_type PK
        string identifier_value PK
        id account_id
        id shard_id
    }
    REVOKED_SESSION {
        id session_id PK
        time expires_at
    }
    ACCOUNT_PLACEMENT ||..o| PROVIDER_ACCOUNT : locates
    REGISTRATION_ATTEMPT ||..o| SHARD_REGISTRATION_OUTCOME : resolves
    ACCOUNT_PLACEMENT ||..o{ ROUTE_CACHE : caches
    APP_SESSION ||..o| REVOKED_SESSION : revokes
    PROVIDER_ACCOUNT ||..o| PROVIDER_PROFILE : identifies
    PROVIDER_ACCOUNT ||..o{ BRANCH : owns
    BRANCH ||--o{ ROOM : contains
    ROOM ||..o{ BOOKING : receives
    PROVIDER_ACCOUNT ||..o{ BOOKING : manages
```

</details>

## Account shard

Each shard stores its provider accounts, activation and delivery records, failed logins and application sessions.

![Account shard ERD](./erd-identity-shard.png)

<details>
<summary>Mermaid source</summary>

```mermaid
erDiagram
    direction LR
    PROVIDER_ACCOUNT {
        id account_id PK
        enum role
        string company_name
        string address
        code country_of_residence
        string email
        string phone
        enum auth_method
        hash password_hash
        enum account_status
        time blocked_until
        int version
    }
    SHARD_ACCOUNT_GUARD {
        id account_id PK
        int generation
        id move_id
        enum mode
    }
    SHARD_REGISTRATION_OUTCOME {
        id attempt_id PK
        id account_id
        enum outcome
    }
    ACTIVATION_CHALLENGE {
        id account_id PK, FK
        int version PK
        hash token_hash
        time expires_at
        enum state
        bytes encrypted_message
        time next_resend_at
    }
    ACTIVATION_SEND {
        id send_id PK
        id account_id FK
        int version FK
        enum state
        time created_at
        string provider_message_id
        time accepted_at
        int attempt_count
    }
    RESEND_REQUEST {
        id account_id PK
        id request_id PK
        id send_id FK
    }
    FAILED_LOGIN {
        id failure_id PK
        id account_id FK
        time failed_at
    }
    APP_SESSION {
        id session_id PK
        id account_id FK
        enum auth_method
        time issued_at
        hash refresh_secret_hash
        time refresh_expires_at
        time revoked_at
        time latest_access_expires_at
    }
    SHARD_ACCOUNT_GUARD ||--o| PROVIDER_ACCOUNT : guards
    SHARD_REGISTRATION_OUTCOME |o..o| PROVIDER_ACCOUNT : "CREATED outcome"
    PROVIDER_ACCOUNT ||--o{ ACTIVATION_CHALLENGE : receives
    ACTIVATION_CHALLENGE ||--|{ ACTIVATION_SEND : queues
    ACTIVATION_SEND ||--o{ RESEND_REQUEST : acknowledges
    PROVIDER_ACCOUNT ||--o{ FAILED_LOGIN : accumulates
    PROVIDER_ACCOUNT ||--o{ APP_SESSION : opens
```

</details>
