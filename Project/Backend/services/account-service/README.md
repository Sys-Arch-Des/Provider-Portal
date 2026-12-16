# Account Service databases

Account Service uses one PostgreSQL directory and two shards. It runs Flyway against the three explicit connections at startup. The directory receives the VN to shard 1 and AU to shard 2 mappings. Shard 1 is the default.

## Docker Compose

Set `ACCOUNT_DB_USER` and `ACCOUNT_DB_PASSWORD` in `Project/Infra/.env` alongside the shared PostgreSQL settings. Use a distinct, dedicated login for Account Service. The database bootstrap provisions `account_directory`, `account_shard_1`, and `account_shard_2` on a fresh volume.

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
