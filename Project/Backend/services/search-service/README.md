# Search Service (2.5) · PP-01, PP-02, PP-03 and the Guest view

A read model of the rooms, with one database per country (PP-SEARCH-U01). Room events fill it, and it answers the Customer Portal's searches over Kafka. A search reads only its own country's database.

| Database | Schema | Tables |
|---|---|---|
| One per country (`VN`, `US`) | `src/main/resources/db/country` | `search_listing` (one row per active room), `search_availability` (free rooms per night; the sale window and `bookable` are in `search_listing`), `search_provider_rating`, `search_provider_profile` |
| Search Directory | `src/main/resources/db/directory` | `room_route` (room → country, and the newest event version), `room_event_failure` (events set aside) |

Flyway creates the tables at start. PostgreSQL fills `provider_name_norm` and `search_vector` itself, without case and accents (`search_plain`, `search_words`).

## Choosing a database

| `SearchShardRouter` | Used by | Errors |
|---|---|---|
| `forCountry("VN")` | PP-01, PP-02 | Country not configured → `UnknownCountryException` |
| `forRoom(roomId)` | PP-03, through `room_route` | Room not in the directory → `UnknownRoomException` |

A database that is down at start, or a country in the directory that this instance does not have, gives `SearchDatabaseUnavailableException` (retryable). A database that goes down later gives Spring's `DataAccessException`.

## Room events (`pp.room.events`)

`RoomEventListener` (group `rs.pp.search.room-events`) reads `room.upserted` from the Room Service. `RoomListingProjector` writes the listing first and `room_route` last, so an event that failed halfway is finished by the next try.

- **Older or repeated events change nothing.** `room_route` keeps the newest version, also for an archived room, so a late event cannot bring the room back.
- **A room with a status other than `ACTIVE` leaves search.**
- **A missing field:** the event is logged and dropped. Only the address and the sale window dates may be missing.
- **A database is down:** the event is tried again without a limit, waiting 1 s to 30 s (`search.room-events.retry.*`). Later events of that partition wait, also those of other countries.
- **Any other failure** (unknown country, a room that changed country, refused value): the event is kept in `room_event_failure` and the next one goes on. After the cause is fixed, send its `payload` again to the topic in that row (`pp.room.events`, `pp.rating.events` or `pp.profile.events`) with the same key, then delete the row.

## Requests from the Customer Portal (contract §3)

| Request | Topic | Result | Own error |
|---|---|---|---|
| PP-01 `provider.search.request` | `rs.pp.search.request` | A page of providers | |
| PP-02 `room.list.request` | `rs.pp.rooms.request` | The provider and its matching rooms, the cheapest first | `PROVIDER_NOT_FOUND`: no room in this city |
| PP-03 `room.get.request` | `rs.pp.rooms.request` | One room; `availableQuantity` 0 if it is full | `ROOM_NOT_FOUND`: unknown or archived |

- Wrong criteria, an unknown country or a cursor of another search: `VALIDATION_ERROR`, final.
- A database that is down, or 64 searches already running: `TEMPORARILY_UNAVAILABLE`, retryable. Never an empty result.
- Country and city codes may be in any case. The city must be a code (`hcmc`, `da-nang`), not a name.

## The Guest view of our web app (REST, #266)

The same searches as above, through the Gateway, so a provider sees what customers see. The criteria are query parameters with the contract's names; a filter with several values is written `amenities=FREE_WIFI,KITCHEN`.

| `GET /api/v1/search/…` | Returns |
|---|---|
| `providers?country=&city=&checkIn=&checkOut=&adults=` | As PP-01. Optional: `children`, `rooms`, `q`, `roomTypes`, `categories`, `amenities`, `cursor`, `limit` |
| `providers/{providerId}/rooms?` + the same criteria | As PP-02 |
| `rooms/{roomId}?checkIn=&checkOut=` | As PP-03, plus `providerName` (null without a profile), `overallRating` and `ratingCount` |

Errors have the codes of the Kafka replies: `400 VALIDATION_ERROR`, `404 PROVIDER_NOT_FOUND` or `ROOM_NOT_FOUND`, `503 TEMPORARILY_UNAVAILABLE`.

## Best providers of a city, for the Event Service (PP-07a)

An internal request, not used by CP. The names are in `SearchOperations`.

| | Topic | Type | Payload |
|---|---|---|---|
| Request | `pp.search.top.request` | `provider.top.request` | `{ country, city, date }`: codes as in PP-01; `date` is the day the event starts **in the city's time zone** (`2027-01-10`) |
| Reply | `pp.search.top.response` | `provider.top.response` | `{ providers }`: 0 to 2 of `{ providerId, name, category, logoUrl, pricePerNight, overallRating }` |

- It is a PP-01 search for one guest and one night, so a provider needs a free room that night. The best rating comes first, unrated ones last, equal ratings by provider ID.
- No match, or a country without a search database, is an empty list. A UTC time instead of a date is a `VALIDATION_ERROR`, because its day can be another one than in the city.
- **Off by default** (`SEARCH_TOP_PROVIDERS_ENABLED`). Turn it on for Machine 4 only after both topics exist there and `pp` has Read and Write on them (`Project/Infra/scripts/check-machine4.sh`). All requests share one consumer, and Kafka stops it for a topic it may not read: PP-01, PP-02 and PP-03 would stop too. While it is off, the Event Service gets no reply.

## Which rooms match (contract §3.1)

A room matches if it has enough free rooms on every night, and the rooms together have space for the guests. A night without a row in `search_availability` has every room free. A night outside the sale window, or a room that is not bookable, has none.

The keyword and every filter group must match the same room; inside a group any value will do.

A keyword matches in one of three ways:

1. The whole keyword is part of the property's name: `a nan` finds "Đà Nẵng".
2. Every word of the keyword is in the property's name: `nikko hotel` finds "Nikko Saigon Hotel".
3. The room has everything the keyword asks for:
   - **Known phrases mean the room itself.** `single bed`, `free wifi` and `homestay` match the room's type, services and category, not words in a description (`KeywordPhrases`).
   - **Every other word** must be in the name, room, type, services, category or description. The last one may be unfinished.

Providers are ordered by text relevance, name similarity, rating (unrated last) and ID. A cursor holds the place where the page ended.

## Rating events (`pp.rating.events`, M2-64)

`RatingEventListener` (group `rs.pp.search.rating-events`) reads `provider.rating.updated` from the Rating Service: `{ providerId, overallRating, ratingCount, refreshedAt }`. `ProviderRatingProjector` writes it to `search_provider_rating` in every country's database, because a search reads only one database and a provider can have rooms in any country. PP-01, PP-02, PP-03 and the top providers show it from there.

- **Older or repeated events change nothing:** only a newer `refreshed_at` replaces the stored rating. Kafka may deliver an event twice.
- **No reviews:** `overall_rating` is null and `rating_count` 0, never 0 stars (also when a sender writes 0 with a count of 0).
- **CP does not answer:** the Rating Service publishes nothing, so the last known rating stays.
- **Every provider with a room gets a rating:** the Rating Service asks CP for each provider once an hour (and when the provider opens its Reviews page), so a provider who never opens that page is rated too.
- **From the earliest offset:** a new Search group reads every rating still on the topic; `pp.rating.events` is compacted by `providerId`, so the newest rating of every provider stays on it. A database emptied under an existing group is not read again from the topic (the group has passed those events); the Rating Service's hourly refresh fills it in about an hour, once CP answers.
- **The average has two decimals** (`numeric(3,2)`), as Rating sends it, so 4.64 comes before 4.55. PP-01, PP-02 and the top providers return both decimals; the Guest view shows one. A rating stored before `V3` keeps its one decimal until Rating sends a newer one. After `V3`, do not go back to an image from before it: that version refuses the cursor of a page that ends with a rated provider, so the next page fails.
- **An invalid event** (a rating outside 0 to 5, a negative count, a count without a rating, a missing field) is logged and dropped.
- **A database is down:** the event being tried is still written to every other country, then it is tried again without a limit, as for room events (`search.room-events.retry.*`, one error handler for all event topics); a country already written is written again harmlessly. The events behind it on the partition wait until it succeeds, also for the healthy countries. If one country refuses the rating for good and another is only down, the temporary failure wins, so the event is retried and not set aside. Any other failure is kept in `room_event_failure` with its topic.
- **The topic is not granted yet** (Machine 4): the listener tries again every 10 s (`spring.kafka.listener.auth-exception-retry-interval`) and reads the waiting ratings once the grant exists, without a restart. After the grant it can take up to 5 minutes, until Kafka refreshes its list of topics (`metadata.max.age.ms`). PP-01 to PP-03 and room events are not affected.

## Profile events (`pp.profile.events`, M2-67)

`ProfileEventListener` (group `rs.pp.search.profile-events`) reads `provider.profile.updated` from the Account Service: `{ providerId, name, category, logoUrl, version }`. `ProviderProfileProjector` writes it to `search_provider_profile` in every country's database and then copies it to the provider's listings, where the keyword and category filter read it.

- **Older or repeated events change nothing:** only a higher `version` replaces the stored profile, and a listing remembers the version it shows (`profile_version`).
- **Room and profile events can arrive in either order.** The profile is saved before the listings are filled, and a room's listing is saved before it takes the profile, each as its own step. Whichever side comes last sees the other, also when both are handled at the same moment.
- **From the earliest offset:** the topic is compacted by `providerId`, so a new Search group reads the newest profile of every provider (the Account Service README names two rare exceptions after a change of country). A database emptied under an existing group is not filled again by itself. Stop Search, then set the group back with `kafka-consumer-groups.sh --group rs.pp.search.profile-events --topic pp.profile.events --reset-offsets --to-earliest --execute`; reading a profile again is safe.
- **An invalid event** (no provider ID, name or version) is logged and dropped.
- **A database is down, or the topic is not granted yet:** as for rating events above.

## Known limits

- **A provider without a category** is left out of PP-01 and PP-02, because the contract requires one there. Registration does not ask for it: the provider chooses it on the Profile page. The Rooms page reminds a provider who has not chosen one.
- **Bookings do not lower the free rooms yet:** nothing fills `search_availability`. PP-08 checks again before a booking.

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
