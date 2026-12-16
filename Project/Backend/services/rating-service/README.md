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

## Run and deploy

Deployment facts for the Azure machines (#104, M2-26):

| | |
|---|---|
| Machine | `pp-m2` |
| Image | `Dockerfile` in this folder, built on its own (not in the parent pom yet): `docker build -t provider-portal/rating-service Project/Backend/services/rating-service` |
| Port and health check | `8087`, `GET /actuator/health` (the image's `HEALTHCHECK` waits for `"status":"UP"`) |
| Database | `rating` on the shared PostgreSQL, created by `Project/Infra/postgres/init-databases.sql`; tables `rating_request` and `provider_rating_cache` created by Flyway (V1) |
| Kafka | None yet |
| Memory | About 412 MiB idle (`docker stats`, no limit); suggested `mem_limit: 768m` |
| Depends on | PostgreSQL healthy; Eureka (Machine 4) to register |

### Run locally

```bash
../../mvnw -B verify # tests start PostgreSQL with Testcontainers (Docker needed)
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
| `SERVER_PORT` | `8087` | |

Secrets go to the machine's `.env` through the private channel, never into Git, issues or PRs.
