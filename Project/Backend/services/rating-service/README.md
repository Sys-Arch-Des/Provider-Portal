# Rating Service (2.7)

Keeps a cache of the rating statistics CP calculates, and a log of every request PP sends CP.
Reviews are not stored: they are read from CP page by page (CP-03).

| Table | Purpose |
|---|---|
| `provider_rating_cache` | One row per provider: average (null when no ratings), count, CP's subcategory statistics as `jsonb`, `fetched_at`, `expires_at` |
| `rating_request` | One row per CP request: `correlation_id`, scope (`STATS` = CP-02, `REVIEWS` = CP-03), status, `attempt` (1–4, D1), `next_retry_at` |

Schema: `src/main/resources/db/migration` (Flyway). Hibernate only validates it.

The outbox for `pp.rating.events` (rating changes for Search) is added with the shared
`pp-messaging` library (M2-10), so its table matches the library.

## Rating statistics from CP (CP-02, M2-38a)

`RatingStatsClient.fetch(providerId)` sends `rating.stats.request` on `rs.cp.rating.request`, keyed by the
provider, with `platformId` (CP's platform code, `rating.cp.platform-id`, default `platform-14`), `providerId` and all four
metrics (`OVERALL`, `SERVICE`, `FRIENDLINESS`, `ROOM`). The reply comes back on `rs.cp.rating.response`.

| Result | When |
|---|---|
| `Found` | CP answered for this provider with every requested metric. CP's averages, counts and preset percentages are kept as sent: a metric with no ratings keeps `average: null`. |
| `Refused` | CP answered with a final error (`retryable: false`). |
| `Unavailable` (`TEMPORARILY_UNAVAILABLE`) | No reply after the D1 resends (first send plus three, 5 s each, same `correlationId`), a retryable error from CP, or a reply for another provider, without a requested metric or not matching the schema. Never shown as "no ratings": the page offers "Try again". |

`pp-messaging` matches the reply by `correlationId` and reply type and drops late duplicates. Caching the reply
in `provider_rating_cache` and logging the request in `rating_request` come with M2-38c; CP-03 with M2-38b.

## Run and deploy

Deployment facts for the Azure machines (#104, M2-26):

| | |
|---|---|
| Machine | `pp-m2` |
| Image | `Dockerfile` in this folder, built from `Project/Backend`: `docker build -f services/rating-service/Dockerfile -t provider-portal/rating-service Project/Backend` |
| Port and health check | `8087`, `GET /actuator/health` (the image's `HEALTHCHECK` waits for `"status":"UP"`) |
| Database | `rating` on the shared PostgreSQL, created by `Project/Infra/postgres/init-databases.sql`; tables `rating_request` and `provider_rating_cache` created by Flyway (V1) |
| Kafka | `KAFKA_BOOTSTRAP_SERVERS`; sends on `rs.cp.rating.request`, reads `rs.cp.rating.response` (group `rs.pp.rating.replies.<INSTANCE>`, `INSTANCE` is `1` in Compose) |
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
| `EUREKA_ENABLED` / `EUREKA_URL` | `true` / `http://localhost:8761/eureka/` | `EUREKA_URL` holds the Eureka login |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | |
| `SERVER_PORT` | `8087` | |

Secrets go to the machine's `.env` through the private channel, never into Git, issues or PRs.
