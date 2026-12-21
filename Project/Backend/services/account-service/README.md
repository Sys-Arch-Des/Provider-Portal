# Account Service databases

Account Service uses one PostgreSQL directory and two shards. It runs Flyway against the three explicit connections at startup. The directory receives the VN to shard 1 and AU to shard 2 mappings. Shard 1 is the default.

## Account schema

```mermaid
erDiagram
    REGISTRATION_ATTEMPT ||--o| ACCOUNT_PLACEMENT : reserves
    ACCOUNT_PLACEMENT ||--o{ LOGIN_DIRECTORY_ENTRY : owns
    ACCOUNT_PLACEMENT ||..|| PROVIDER_ACCOUNT : "routes by account ID"
    LOGIN_DIRECTORY_ENTRY {
        text identifier_type PK
        text identifier_value PK
        uuid account_id FK
    }
    PROVIDER_ACCOUNT {
        uuid account_id PK
        text email
        text phone "canonical international number"
        timestamptz created_at
        timestamptz updated_at
        timestamptz activated_at "nullable"
    }
```

The directory enforces global uniqueness and lowercase email identifiers via `login_directory_entry`. The shard stores one complete international phone number. Country of residence determines the account shard and is independent of the phone calling code and Room Service's property-country mapping.

`created_at` and `updated_at` are set by the shard. `activated_at` is recorded with the first activation and preserved on later writes. When upgrading older local shards, the migration uses the migration time for the previously untracked creation and update times. A historical activation time remains unknown until an activation is recorded. A cancelled registration outcome retains the reserved account ID even when no account row exists.

Each shard runs the shared `pp-messaging` migration for `outbox_event` and `inbox_message`. The upgrade removes the empty placeholder outbox from the original Account Service schema. A populated placeholder stops the upgrade and retains its rows for reconciliation.

## Docker Compose

Set `ACCOUNT_DB_USER` and `ACCOUNT_DB_PASSWORD` in `Project/Infra/.env` alongside the shared PostgreSQL settings. Compose and the bootstrap require the account password. Use a distinct, dedicated login for Account Service. The database bootstrap provisions `account_directory`, `account_shard_1`, and `account_shard_2` on a fresh volume.

For an existing development volume, run the additive bootstrap after Compose picks up the environment values. Run these commands from `Project/Infra`.

```sh
docker compose up -d --wait postgres
docker compose exec -T postgres /docker-entrypoint-initdb.d/02-account-databases.sh
docker compose up --build -d account-service
```

Use the configured role's existing password when rerunning the bootstrap. Account Service can also connect to independently hosted databases through the `ACCOUNT_DATABASE_DIRECTORY_*`, `ACCOUNT_DATABASE_SHARD1_*`, and `ACCOUNT_DATABASE_SHARD2_*` variables. Each target takes `URL`, `USERNAME`, and `PASSWORD`.

## Local verification

Run the module's tests from `Project/Backend` with Java 21 and Docker. The tests use disposable PostgreSQL 17 databases and exercise the service startup path.

```sh
./mvnw -B -pl services/account-service -am verify
```

## Local credential lookup

The internal `CredentialLookup` service accepts the registered email or full international phone number. It lowercases the email and preserves the phone's calling code after removing surrounding whitespace. `LoginRouteResolver` accepts that canonical identifier and returns one account ID and configured destination, or an empty result. The directory resolver requires a current identifier and placed account. Redis email routing can wrap the directory lookup through the same interface.

The selected shard checks the current identifier, serving guard and active local account before verifying the password. A wrong password for an eligible account returns its internal route for future account-level lockout. Other rejections carry no account information. Storage errors propagate as availability failures. This component exposes no HTTP or session API. See [credential lookup #158](https://github.com/Sys-Arch-Des/Provider-Portal/issues/158) and [Redis email routing #164](https://github.com/Sys-Arch-Des/Provider-Portal/issues/164).
