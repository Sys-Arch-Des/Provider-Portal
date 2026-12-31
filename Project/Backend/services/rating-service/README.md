# Rating Service (2.7)

Keeps a cache of the rating statistics CP calculates, and a log of every request PP sends CP.
Reviews are not stored: they are read from CP page by page (CP-03).

| Table | Purpose |
|---|---|
| `provider_rating_cache` | One row per provider: average (null when no ratings), count, CP's subcategory statistics as `jsonb`, `fetched_at`, `expires_at` |
| `rating_request` | One row per CP request: `correlation_id`, scope (`STATS` = CP-02, `REVIEWS` = CP-03), status, `attempt` (1–4, D1), `next_retry_at` |

Schema: `src/main/resources/db/migration` (Flyway). Hibernate only validates it.

The outbox for `pp.rating.events` (ratings for Search, M2-64) comes from the shared `pp-messaging` library
(`pp.messaging.outbox.enabled: true`): its tables `outbox_event` and `inbox_message` are created in the Rating DB by the
library's own Flyway history (`flyway_schema_history_pp_messaging`).

## Rating statistics from CP (CP-02, M2-38a)

`RatingStatsClient.fetch(providerId)` sends `rating.stats.request` on `rs.cp.rating.request`, keyed by the
provider, with `platformId` (CP's platform code, `rating.cp.platform-id`, default `platform-14`), `providerId` and all four
metrics (`OVERALL`, `SERVICE`, `FRIENDLINESS`, `ROOM`). The reply comes back on `rs.cp.rating.response`.

| Result | When |
|---|---|
| `Found` | CP answered for this provider with every requested metric. CP's averages, counts and preset percentages are kept as sent: a metric with no ratings keeps `average: null`. |
| `Refused` | CP answered with a final error (`retryable: false`). |
| `Unavailable` (`TEMPORARILY_UNAVAILABLE`) | No reply after the D1 resends (first send plus three, 5 s each, same `correlationId`), a retryable error from CP, or a reply for another provider, without a requested metric or not matching the schema. Never shown as "no ratings": the page offers "Try again". |

`pp-messaging` matches the reply by `correlationId` and reply type and drops late duplicates.

## Cache and request log (M2-38c)

The APIs use `CachedRatingStats` and `LoggedReviewList` in front of the two clients:

- **Statistics are cached** in `provider_rating_cache` for `rating.cache.ttl` (`RATING_CACHE_TTL`, default 10 minutes).
  A row that has not expired is the answer and no request is sent; after `expires_at` PP asks CP again. CP's whole
  reply is kept as JSON in `statistics`, so a cached answer is exactly what CP sent; `overall_average` and
  `overall_count` are copies for queries.
- **Failures are never cached.** A refusal or no reply is returned as is (`502` / `503` from the API) and the next
  page load asks CP again. An expired row is not served instead.
- **One request per provider at a time.** Several misses for the same provider while CP is being asked share that
  request. A row is stamped with the time the request was made, so a slow older reply never replaces a newer one.
- **A slow database never holds up CP's replies.** Callers get CP's answer first; the cache and the log are written
  after it, on the rating workers, not on pp-messaging's reply listener thread. Hikari gives up after 2 s
  (`spring.datasource.hikari.connection-timeout`) and a hanging query after 5 s (`socketTimeout`), so with the Rating
  database down or paused the summary still returns CP's answer within a few seconds.
- **Review pages are not cached** (`comments` stays `[]`): CP pages them, and an archived review must disappear at once.
- **Every request is logged** in `rating_request`: `PENDING` when it is sent, then `SUCCEEDED` or `FAILED` with the
  number of attempts pp-messaging published (1–4, D1, also for a reply that does not fit the schema), `replied_at`
  when CP answered, and `last_error`. The log is for tracing; if the database refuses a row the request still goes to
  CP. Rows older than `rating.request-log.retention` (`RATING_REQUEST_LOG_RETENTION`, 7 days) are deleted hourly.
- **D1 and the fake clock.** The cache expiry is tested with a fake clock. pp-messaging's `RequestReplyClient` makes
  its own timer, so D1 (four attempts, same IDs, stop after a definitive reply) is tested with a 200 ms reply timeout
  instead (`RatingStatsD1Test`).

## Ratings for Search (M2-64)

Each time a new CP-02 answer replaces the cached row, the Rating Service writes a `provider.rating.updated` event to
the outbox in the same transaction, and the relay publishes it on `pp.rating.events` (key `providerId`):
`{ providerId, overallRating, ratingCount, refreshedAt }`. The Search Service stores it (see its README).

**Every provider with a room is refreshed once an hour** (M2-64 review), so Search has a rating for providers who
never open their Reviews page:

- `RoomEventListener` reads `room.upserted` on `pp.room.events` from the earliest offset (group
  `rs.pp.rating.room-events`) and keeps each room's provider in `rated_provider` (V2). A new provider is due at once.
  A database that is down is retried (1 s doubling to 30 s); another type or a message without `providerId` is dropped.
- `RatingRefresh` runs every minute (`rating.refresh.tick`). It takes up to 50 due providers (`rating.refresh.batch-size`)
  and moves their turn one hour on (`rating.refresh.interval`, `RATING_REFRESH_INTERVAL`) in the same statement, with
  `FOR UPDATE SKIP LOCKED`, so two copies never ask for the same provider. Each one goes through the cache: a new
  answer is stored and published; a failure publishes nothing, and that provider is asked again after 5 minutes
  (`rating.refresh.retry-after`), so a provider who was due while CP was stopped gets its rating soon after CP is back.
- So CP gets one CP-02 request per provider per hour while it answers, plus the page loads after the 10-minute cache.
  A provider without an answer is asked again every 5 minutes, up to 12 times an hour, and while CP is silent each try
  sends up to four messages (first send plus three resends, D1).

- **Same figures as CP:** `overallRating` and `ratingCount` are CP's overall average and count. With no reviews the
  rating is `null` and the count `0`, never 0 stars.
- **`refreshedAt` is when PP asked CP,** the same stamp as `fetched_at`. A slow older reply does not replace the row,
  so it is not published either.
- **Only new answers are published.** A cached answer, a refusal or no reply publishes nothing, so Search keeps the
  last known rating.
- **A database that cannot be written** costs the cache row and the event together; the next page load asks CP again.
- **Machine 4:** `pp.rating.events` is internal to PP and not provisioned yet (requested from Team 14, PP contract §2):
  compacted by `providerId`, so a new Search group still reads every provider's newest rating. A Search database
  emptied under an existing group is not read again from the topic; the hourly refresh fills it in about an hour, once
  CP answers. Until it exists the relay keeps the events and retries; nothing is lost. Reading `pp.room.events` uses
  the grant `pp` already has; the group is covered by the `rs.pp.` group grant.
- Tests: `RatingCacheTest` (the events in `outbox_event`, the relay is held for an hour), `RatingRefreshTest` (the
  hourly refresh with a fake clock), `RatingStatsKafkaTest` (real Kafka: the relay publishes, a room event adds its
  provider) and `RoomEventErrorHandlingTest` (a room event is retried while the Rating DB is down, anything else
  skipped).

## Review list from CP (CP-03, M2-38b)

`ReviewListClient.fetch(providerId, cursor, limit)` sends `review.list.request` on `rs.cp.rating.request`, keyed by
the provider, with `platformId`, `providerId`, `cursor` (`null` for the first page) and `limit` (1–50, contract
`PageInput`). The reply `review.list.response` comes back on `rs.cp.rating.response`. Resends follow D1 as for CP-02.

| Result | When |
|---|---|
| `Found` | CP answered with a page (possibly empty, `nextCursor: null` on the last page). Only the contract's fields are kept: `reviewId`, `customerName` (CP-approved display name), `overall`, `comment`, `createdAt`. Anything else CP sends is dropped. |
| `Refused` | CP answered with a final error, for example a cursor it does not accept. |
| `Unavailable` (`TEMPORARILY_UNAVAILABLE`) | No reply after the D1 resends, a retryable error, or a reply without `items` or with a review without `reviewId`. Never shown as "no reviews". |

CP returns active reviews only (archived ones are excluded at CP). PP passes CP's `nextCursor` on unchanged and
never builds a cursor or derives statistics from a page. The provider API on top is M2-51b (below).

## Provider rating summary API (M2-51a)

`GET /api/v1/ratings/summary` through the Gateway. The provider comes only from the `X-Provider-Id` header the
Gateway sets from the sign-in; a query or body cannot pick another provider. The figures come from
`RatingStatsSource`: the M2-38c cache when it has not expired, otherwise CP-02 (see "Cache and request log").

`200` body, CP's figures as sent (same shape as CP's reply, topics in the screen's order):

```json
{
  "providerId": "7c9e…",
  "overall": { "average": 4.25, "count": 12 },
  "subcategories": {
    "SERVICE": { "average": 4.5, "count": 12, "presetOptions": [
      { "optionId": "SERVICE_FAST_CHECKIN", "label": "Fast check-in", "starGroup": "4-5", "count": 4, "percentage": 33.3 } ] },
    "FRIENDLINESS": { "average": 4.0, "count": 12, "presetOptions": [] },
    "ROOM": { "average": 3.75, "count": 12, "presetOptions": [] }
  }
}
```

| Status | When |
|---|---|
| `200` | CP answered. No ratings yet is still `200`, with `count: 0` and `average: null` (never 0). |
| `503 TEMPORARILY_UNAVAILABLE` (`retryable: true`) | CP-02 came back `Unavailable`, or the service cannot ask CP right now. The page shows "Couldn't load reviews" with "Try again", never "No reviews yet". |
| `502` with CP's code (`retryable: false`) | CP refused the request. The message is PP's own; CP's text is only logged. |
| `401 UNAUTHORIZED` / `400 VALIDATION_ERROR` | No or invalid `X-Provider-Id`: the request did not come through the Gateway. |

A call that reaches CP can take up to four 5 s attempts (D1); `spring.mvc.async.request-timeout` is 30 s.

## Provider review list API (M2-51b)

`GET /api/v1/ratings/reviews?cursor=<CP's nextCursor>&limit=10` through the Gateway, for the signed-in provider
(`X-Provider-Id`). Each call asks CP-03 through `ReviewListSource` for one page and returns it as CP sent it:

```json
{
  "items": [
    { "reviewId": "rev-1", "customerName": "Guest A", "overall": 5, "comment": "Easy check-in.", "createdAt": "2026-11-18T09:00:00Z" }
  ],
  "nextCursor": "page-2"
}
```

Leave `cursor` out for the first page and pass `nextCursor` back for the next; `nextCursor: null` is the last page.
`limit` is 1 to 50 (default 10). The cursor always goes to CP with the signed-in provider, so it cannot open another
provider's list. The items are CP's active reviews with the contract's fields only; PP never filters a page or works
out statistics from it (those come from the summary API).

| Status | When |
|---|---|
| `200` | CP answered; an empty last page is `items: []`, `nextCursor: null` |
| `400 VALIDATION_ERROR` | `limit` not 1 to 50, a cursor that cannot be CP's (blank or over 512 characters), or CP refusing the cursor or limit |
| `503 TEMPORARILY_UNAVAILABLE` (`retryable: true`) | CP did not answer after the D1 resends, or sent an unusable page. Never an empty list |
| `502` with CP's code (`retryable: false`) | Any other refusal from CP, for example `REVIEW_TOO_LARGE`. The message is PP's own; CP's text is only logged |
| `401 UNAUTHORIZED` | No `X-Provider-Id` |

The star and topic filters in Figma are not offered yet: CP-03 has no filter, and filtering one page would not be
the whole list.

## Run and deploy

Deployment facts for the Azure machines (#104, M2-26):

| | |
|---|---|
| Machine | `pp-m2` |
| Image | `Dockerfile` in this folder, built from `Project/Backend`: `docker build -f services/rating-service/Dockerfile -t provider-portal/rating-service Project/Backend` |
| Port and health check | `8087`, `GET /actuator/health` (the image's `HEALTHCHECK` waits for `"status":"UP"`) |
| Database | `rating` on the shared PostgreSQL, created by `Project/Infra/postgres/init-databases.sql`; tables `rating_request` and `provider_rating_cache` (V1) and `rated_provider` (V2) created by Flyway; `outbox_event` and `inbox_message` by pp-messaging |
| Kafka | `KAFKA_BOOTSTRAP_SERVERS`; sends on `rs.cp.rating.request` and `pp.rating.events` (outbox), reads `pp.room.events` (group `rs.pp.rating.room-events`) and `rs.cp.rating.response` (group `rs.pp.rating.replies.<random>`, one per running copy; never set the same `INSTANCE` on two copies, #300) |
| Memory | About 412 MiB idle (`docker stats`, no limit); suggested `mem_limit: 768m` |
| Depends on | PostgreSQL and Kafka healthy; Eureka (Machine 4) to register |

### Run locally

```bash
cd ../.. && ./mvnw -B -pl services/rating-service -am verify # tests start PostgreSQL and Kafka with Testcontainers (Docker needed)
cd services/rating-service
docker compose -f ../../../Infra/docker-compose.rating-discount.yml --env-file ../../../Infra/.env up --build rating-service
curl http://localhost:8087/actuator/health
```

It works when the health check returns `{"status":"UP"}`.

| Variable | Default | Secret |
|---|---|---|
| `RATING_DB_URL` | `jdbc:postgresql://localhost:5432/rating` | |
| `RATING_DB_USER` | `rating` | |
| `RATING_DB_PASSWORD` | (empty) | yes |
| `RATING_CACHE_TTL` | `10m` | |
| `RATING_REQUEST_LOG_RETENTION` | `7d` | |
| `EUREKA_ENABLED` / `EUREKA_URL` | `true` / `http://localhost:8761/eureka/` | `EUREKA_URL` holds the Eureka login |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | |
| `SERVER_PORT` | `8087` | |

Secrets go to the machine's `.env` through the private channel, never into Git, issues or PRs.
