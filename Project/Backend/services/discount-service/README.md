# Discount Service (2.8)

Premium discount packages and the package each room uses.

| Table | Purpose |
|---|---|
| `discount_package` | Name, percentage (more than 0, at most 100), status `ACTIVE` or `CANCELLED`. Cancelling keeps the row, so old quotes can still find the package. |
| `room_policy` | `room_id` is the primary key, so each room has at most one package. `(package_id, provider_id)` is a composite FK to `discount_package`, so a room can only use a package of the same provider. |

Schema: `src/main/resources/db/migration` (Flyway). Hibernate only validates it.

## Run

```bash
../../mvnw -B verify # tests start PostgreSQL with Testcontainers (Docker needed)
docker compose -f ../../../Infra/docker-compose.rating-discount.yml --env-file ../../../Infra/.env up --build discount-service
curl http://localhost:8088/actuator/health
```

| Variable | Default |
|---|---|
| `DISCOUNT_DB_URL` | `jdbc:postgresql://localhost:5432/discount` |
| `DISCOUNT_DB_USER` | `discount` |
| `DISCOUNT_DB_PASSWORD` | (empty) |
| `EUREKA_ENABLED` / `EUREKA_URL` | `true` / `http://localhost:8761/eureka/` |
| `SERVER_PORT` | `8088` |
