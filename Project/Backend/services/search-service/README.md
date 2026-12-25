# Search Service (2.5) · databases, routing and room query (M2-35b)

A read model of the rooms, with one database per country (PP-SEARCH-U01). A search reads only its own country's database.

| Database | Schema | Tables |
|---|---|---|
| One per country (`VN`, `US`) | `src/main/resources/db/country` | `search_listing` (one row per active room), `search_availability` (free rooms per night; the sale window and `bookable` are in `search_listing`), `search_provider_rating` |
| Search Directory | `src/main/resources/db/directory` | `room_route` (room → country) |

Flyway creates the tables at start. PostgreSQL fills `provider_name_norm` and `search_vector` itself, without case and accents (`search_plain`, `search_words`).

## Choosing a database

| `SearchShardRouter` | Used by | Errors |
|---|---|---|
| `forCountry("VN")` | PP-01, PP-02 | Country not configured → `UnknownCountryException` |
| `forRoom(roomId)` | PP-03, through `room_route` | Room not in the directory → `UnknownRoomException` |

A database that is down at start, or a country in the directory that this instance does not have, gives `SearchDatabaseUnavailableException` (retryable). A database that goes down later gives Spring's `DataAccessException`.

## Which rooms match (contract §3.1)

`SearchRepository.findRooms(ListingQuery)` reads the city's rooms in the country's database. Only bookable rooms match. The keyword and every filter group must match the same room; inside a group any value will do.

A keyword matches in one of three ways:

1. The whole keyword is part of the property's name: `a nan` finds "Đà Nẵng".
2. Every word of the keyword is in the property's name: `nikko hotel` finds "Nikko Saigon Hotel".
3. The room has everything the keyword asks for:
   - **Known phrases mean the room itself.** `single bed`, `free wifi` and `homestay` match the room's type, services and category, not words in a description (`KeywordPhrases`).
   - **Every other word** must be in the name, room, type, services, category or description. The last one may be unfinished.

Dates, guests, order and pages come with PP-01, PP-02 and PP-03 (M2-36).

## When a database is down

The others keep working. A database that was down at start is tried again every 10 s (`search.databases.retry-interval`). `/actuator/health` is UP while at least one country can be searched, even if the directory is down: then only the lookup by room ID (PP-03) fails; the log names the database that is down.

## Adding a country

Create an empty database and set three variables, here for Japan. No code changes.

```bash
SEARCH_DATABASES_COUNTRIES_JP_URL=jdbc:postgresql://postgres:5432/search_jp
SEARCH_DATABASES_COUNTRIES_JP_USERNAME=...
SEARCH_DATABASES_COUNTRIES_JP_PASSWORD=...
```

In Compose, add them to the `environment` of `search-service`: it passes only the variables listed there. VN and US are already in `application.yml`, so for those use `SEARCH_VN_URL` and `SEARCH_US_URL`.

## Existing PostgreSQL volume

`Project/Infra/postgres/init-databases.sql` runs only on an empty volume. For an existing one, run this from `Project/Infra`. It creates only the missing databases and is safe to run again.

```bash
docker compose exec -T postgres sh -c 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres' <<'SQL'
SELECT format('CREATE DATABASE %I', name)
FROM (VALUES ('search_directory'), ('search_vn'), ('search_us')) AS required(name)
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = name)
\gexec
SQL
```

## Tests

`./mvnw -B -pl services/search-service -am verify` from `Project/Backend`. Docker must be running.
