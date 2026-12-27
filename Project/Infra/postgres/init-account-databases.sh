#!/bin/sh
set -eu

if [ -z "${ACCOUNT_DB_PASSWORD:-}" ]; then
    printf '%s\n' 'Set ACCOUNT_DB_PASSWORD to provision the Account Service databases.' >&2
    exit 1
fi

if [ "$ACCOUNT_DB_USER" = "$POSTGRES_USER" ]; then
    printf '%s\n' 'ACCOUNT_DB_USER must differ from the PostgreSQL bootstrap user.' >&2
    exit 1
fi

psql --no-psqlrc --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<'SQL'
\getenv account_user ACCOUNT_DB_USER
\getenv account_password ACCOUNT_DB_PASSWORD

SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'account_user', :'account_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'account_user')
\gexec

SELECT format('CREATE DATABASE %I OWNER %I', name, :'account_user')
FROM (VALUES ('account_directory'), ('account_shard_1'), ('account_shard_2')) AS expected(name)
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = expected.name)
\gexec

SELECT format('REVOKE CONNECT, TEMPORARY ON DATABASE %I FROM PUBLIC', datname)
FROM pg_database
WHERE datname IN ('account_directory', 'account_shard_1', 'account_shard_2')
  AND pg_get_userbyid(datdba) = :'account_user'
\gexec
SQL
