# Room Service (2.4)

Owns the provider's branches and rooms, and publishes every change on `pp.room.events`.

## Databases

| Database | Holds |
|---|---|
| `room_directory` | `branch_route` and `room_route`: the country and owner of each ID |
| `room_vn`, `room_us` | One shard per squad country, same schema: `branch`, `room`, `room_image`, `amenity`, `room_amenity`, `branch_archive`, `room_archive`, `provider_snapshot`, `service_city`, plus `outbox_event` and `inbox_message` from `pp-messaging` |

- **Migrations:** `db/directory` and `db/shard` (Flyway), run by the service on every database at startup. `pp-messaging` adds its own outbox and inbox tables to each shard (`MessagingSchema.migrate`, its own history table). Hibernate only validates.
- **Writes:** the city gives the country, and the country gives the shard. A CHECK on each shard refuses the other country's branches.
- **Reads:** the directory gives the country of an ID, then only that shard is read. A provider's branch list reads only the countries where it has branches.
- **In code:** all shard work goes through `Shards.read(country, ...)` or `Shards.write(country, ...)`, one transaction on one shard. Work without a shard fails.
- **Changing a country:** edit the cities in `V2__reference_data.sql` (a new migration once merged) and `room.databases.shards`. The service doesn't start if the two disagree.

## REST API

Through the Gateway. Every request needs `X-Provider-Id` (a UUID, set by the Gateway). Editing and archiving come in Sprint 2.

| Method and path | Body | Result |
|---|---|---|
| `POST /api/v1/branches` | `{ name, addressLine, cityCode, postcode, phone }` | `201`. The country comes from the city |
| `GET /api/v1/branches` | | My branches, newest first |
| `GET /api/v1/branches/{branchId}` | | One branch |
| `POST /api/v1/branches/{branchId}/rooms` | `{ name, description?, roomType, maxGuests, quantity, pricePerNightMinor, availableFrom?, availableUntil?, bookable?, amenities? }` | `201`. The currency comes from the city |
| `GET /api/v1/branches/{branchId}/rooms` | | The branch's rooms, newest first |
| `GET /api/v1/rooms/{roomId}` | | One room with its amenities and images |

| Status | When |
|---|---|
| `400 VALIDATION_ERROR` | A field is missing or wrong; the message names it |
| `401 UNAUTHORIZED` | No `X-Provider-Id` |
| `403 FORBIDDEN` | The branch or room belongs to another provider |
| `404 NOT_FOUND` | No such branch or room |
| `422 CITY_OUTSIDE_SUBREGION` | The city is not in `service_city` |
| `503 TEMPORARILY_UNAVAILABLE` | A Room database is down; retry |

Errors use the contract's shape: `{ "error": { "code", "message", "retryable" } }`.

## Events on `pp.room.events`

The event row is saved in the same transaction as the change, in the shard's `outbox_event` table, through the `pp-messaging` `OutboxWriter`. One `OutboxRelay` per shard (run by `OutboxRelayScheduler`) then publishes it in the `pp-messaging` envelope. The wiring is in `RoomOutboxConfig`. Each event carries a `correlationId`, as the contract requires.

| Type | Key | Payload |
|---|---|---|
| `branch.upserted` | `branchId` | `branchId, providerId, name, address, cityCode, countryCode, postcode, timezone, sourceVersion, updatedAt` |
| `room.upserted` | `roomId` | `roomId, branchId, providerId, countryCode, cityCode, branchAddress, timezone, name, description, roomType, capacity, quantity, pricePerNight { amount, currency }, availableFrom, availableUntil, bookable, status, amenities[], images[{ url, thumbUrl, sortOrder }], sourceVersion, updatedAt` |

For consumers:

- **Skip duplicates** by `messageId`. Delivery is at least once, and a repeat keeps its `messageId`.
- **Skip old versions:** keep the highest `sourceVersion` per room or branch. It starts at 1.
- **Don't wait for the branch event.** Its key is different, so `room.upserted` can arrive first. It carries the branch fields you need.
- **Dates and limits:** a null `availableFrom` or `availableUntil` means no limit.

## Run and test

```bash
./mvnw -pl services/room-service -am verify   # from Project/Backend; needs Docker (PostgreSQL and Kafka containers)
```

| Variable | Default |
|---|---|
| `ROOM_DIRECTORY_URL` | `jdbc:postgresql://localhost:5432/room_directory` |
| `ROOM_SHARD_VN_URL`, `ROOM_SHARD_US_URL` | `jdbc:postgresql://localhost:5432/room_vn`, `.../room_us` |
| `ROOM_DB_USER`, `ROOM_DB_PASSWORD` | `pp`, empty |
| `KAFKA_BOOTSTRAP_SERVERS`, `EUREKA_URL`, `PORT` | `localhost:9092`, `http://localhost:8761/eureka`, `8082` |
