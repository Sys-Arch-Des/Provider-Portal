# Discount Service (2.8)

Premium discount packages and the package each room uses.

| Table | Purpose |
|---|---|
| `discount_package` | Name, percentage (more than 0, at most 90, two decimals; D23 in PP contract v0.6.1; an ended package may keep an older, higher percentage), status `DRAFT`, `ACTIVE` or `CANCELLED`. Ending a package sets `CANCELLED` and keeps the row, so old quotes can still find it. |
| `room_policy` | `room_id` is the primary key, so each room has at most one package. `(package_id, provider_id)` is a composite FK to `discount_package`, so a room can only use a package of the same provider. |
| `room_owner` | Who owns each room and whether it is archived, copied from the Room Service's `room.upserted` events (#106, #201). `source_version` keeps the newest event. |

Schema: `src/main/resources/db/migration` (Flyway). Hibernate only validates it. `V2` adds the `DRAFT` status (M2-15).

## REST API (M2-15)

Reached through the Gateway on `/api/v1/discounts/**`. Every request needs the `X-Provider-Id` header (a UUID). In Sprint 1 the Gateway sets it from a dev account (M2-02); in Sprint 2 its JWE filter sets it from the token. The provider is never taken from the body.

| Method and path | Body | Result |
|---|---|---|
| `GET /packages` | | My packages, newest first |
| `GET /packages/{id}` | | One package |
| `POST /packages` | `{ name, discountPercent, draft }` | `201`. `draft: true` saves a draft, otherwise the package starts now |
| `PUT /packages/{id}` | `{ name, discountPercent }` | Save changes to a draft (no `draft` field; use `/start` to start it) |
| `POST /packages/{id}/start` | | `DRAFT` → `ACTIVE` |
| `POST /packages/{id}/end` | | `ACTIVE` → `CANCELLED`, and the rooms that used it lose it |
| `GET /rooms` | | The package of each of my rooms |
| `PUT /rooms/{roomId}/package` | `{ packageId }` | Give the room an active package; replaces the one it had |
| `DELETE /rooms/{roomId}/package` | | `204`. The room has no package any more |

| Status | When |
|---|---|
| `400 VALIDATION_ERROR` | Empty name, name over 100 characters, percentage not in (0, 90] or with more than two decimals |
| `401 UNAUTHORIZED` | No `X-Provider-Id` header |
| `403 FORBIDDEN` | The package or the room belongs to another provider |
| `404 NOT_FOUND` | No such package, no room event yet for the room (assign), or the room has no package to remove |
| `409 PACKAGE_NOT_DRAFT` | Editing or starting a package that is not a draft |
| `409 PACKAGE_NOT_ACTIVE` | Ending a package that is not active, or giving a room a draft or ended package |
| `409 ROOM_ARCHIVED` | Giving a package to a room that the Room Service has archived (#201) |
| `409 CONCURRENT_UPDATE` (retryable) | PostgreSQL refused a row lock (for example a deadlock it broke); try again |
| `409 CONFLICT` | A database constraint refused the change |
| `503 TEMPORARILY_UNAVAILABLE` (retryable, `Retry-After: 5`) | The database is down or does not answer (#313) |
| `500 INTERNAL_ERROR` (retryable) | Unexpected error |

Every error, including Spring's own (unknown path, wrong method) and unexpected ones, uses the contract's shape: `{ "error": { "code", "message", "retryable" } }` (PP contract v0.6 §1).

**Database outage (#313, from #308 point 19).** The waits are short, so the answer comes within 3 s instead of a `500` after Hikari's default 30 s: 1 s to get a connection from the pool (`spring.datasource.hikari.connection-timeout`), 1 s to open a new one (`connectTimeout`) and 2 s for any answer (`socketTimeout`). An outage is recognised as for room events (`DatabaseOutage`). The 2 s also ends a wait for a row lock that another request holds, with the same `503`; the edits in this service hold their locks only for a few statements. Flyway uses its own connection (`spring.flyway.url`), so a migration is not cut off after 2 s. `DatabaseOutageApiTest` pauses the database container and checks the `503` twice, the second time when the pool has no working connection left, and the recovery.

**After a `503` on a write** (create, edit, start, end, assign, remove a package from a room), the change may have been saved: PostgreSQL can finish a commit after the service stopped waiting. Read the list again before repeating it; a create repeated blindly can make a second package, and a removal repeated after a saved one gives `404`. `FlywayConnectionConfigTest` checks that Flyway keeps its own connection, which the Spring tests cannot see.

## Rules

- **Life cycle:** `DRAFT` → `ACTIVE` → `CANCELLED`. Only a draft can be edited, so a started package's name and percentage never change.
- **One package per room:** `room_policy.room_id` is the primary key. Giving a room another package replaces the old one.
- **Own rooms only (#106):** a provider can put a package only on its own rooms. Discount reads `room.upserted` on `pp.room.events` (group `rs.pp.discount.room-events`, from the earliest offset) into `room_owner`. Assigning a package to a room with no event yet is `404`; to another provider's room it is `403`, even when the room has no package yet; removing a package from another provider's room is `403`. An older or repeated event changes nothing. If a room's owner changes, a package of the old owner is removed from it. **Archived rooms (#201):** a `room.upserted` whose `status` is not `ACTIVE` (as Search reads it) marks the room archived and removes its package in the same transaction, so an archived room is never listed or quoted as discounted; the package itself stays. Assigning a package to an archived room is `409 ROOM_ARCHIVED` (`403` if it is another provider's). A newer `ACTIVE` event restores the room without its old package; the provider gives it one again. An event without `status` is dropped, like one without another field. Room Service sends the archive event from #333 (`feat(room): archive a room (M2-66)`) on; this version must run before it, because the version before it saved an archive event without reading its status. An assign and an archive of the same room wait for each other (`FOR SHARE` on `room_owner` in `assignPackage`), so an archived room never keeps a package (`ArchiveLockTest`). The quote lookup gives no discount unless both the policy and the room are the asking provider's. A database outage while applying an event is retried without a limit (1 s doubling to 30 s, `discount.room-events.retry`, a warning every 10 tries), so a room never loses its owner to a short outage. An outage is any failure whose cause chain shows the database unavailable: no connection, a connection lost mid-transaction (even when Spring reports it as `JpaSystemException` after a failed rollback), or SQL states 08, 53, 57, 25006, 40001, 40P01, 55P03 as in Booking's `TemporarySqlStates` (#184). Any other failure is logged by class name and skipped. Because Discount rebuilds `room_owner` from the earliest offset, `pp.room.events` must keep the latest event of every room: `cleanup.policy=compact`, keyed by `roomId` (as for Booking).
- **Same provider:** a room can only use an active package of its own provider (service check plus the composite FK).
- **Ending a package** removes it from its rooms, so new quotes stop using it. Quotes and bookings that already froze its ID and percentage keep their price (PP-08: an accepted booking keeps the quoted amount).
- **Requests at the same time:** edit, start, end and assign lock the package row first (`SELECT ... FOR UPDATE`), so they run one after the other on the same package and the second one sees the new status (no lost edits, no room left on an ended package). Assigning a room is one `INSERT ... ON CONFLICT (room_id) DO UPDATE ... WHERE provider_id = ...`: a double click succeeds twice, and two providers assigning the same new room give one `200` and one `403`, never a `500`. Removing a room's package is one `DELETE ... WHERE room_id = ? AND provider_id = ?`: a double click gives `204` then `404`, never a `500`.

### Calculation and eligibility (used by Booking's PP-08 quote)

- **Premium only** (agreed with Team 14 in #107): the discount applies only when CP-04 returns `membership = PREMIUM` **and** `premiumUntil` is not null **and** later than the quote time. Otherwise the discount is `0` and `discountPackageId` is `null`.

  | `membership` | `premiumUntil` | Discount |
  |---|---|---|
  | `STANDARD` | `null` | No |
  | `PREMIUM` | later than the quote time | Yes |
  | `PREMIUM` | earlier than or equal to the quote time | No |
  | `PREMIUM` | `null` | No (Premium is a yearly subscription; a null expiry never means lifetime) |

  If CP-04 times out, PP-08 returns `TEMPORARILY_UNAVAILABLE`; Booking must not treat the customer as `STANDARD`. Until CP-04 is live (Integration 2, M2-35), Booking uses a CP-04 mock that follows the contract.
- **The room needs an active package.** A room with no package, or a package that is not `ACTIVE`, gets no discount.
- **Minor units:** all amounts are integers in the currency's minor unit (`Money`, contract §1.4).
  `totalAmount = subtotalAmount − discountAmount`.
- **Rounding** (agreed with Team 14 in #107): round the discount **up** once, on the full subtotal, to the minor unit:
  `discountAmount = ceil(subtotalAmount × discountPercent / 100)`, in Java `subtotal.multiply(percent).divide(BigDecimal.valueOf(100), 0, RoundingMode.CEILING)`.
  Example (contract §4.3, 10 %): subtotal `13334` → discount `1334` → total `12000`. The rule is being written into §4.3 of the PP API contract.
- The quote freezes `discount_package_id` and `discount_percent`, so later changes don't move its price.

## Quote lookup over Kafka (M2-15 part 2)

Booking asks for a room's discount while it builds a PP-08 quote. It is an internal request/reply (2.5-2.6 design §7), sent with `pp-messaging` (`RequestReplyClient` on Booking's side, `RequestResponder` here). Inside this service the strings live in `DiscountOperations.QUOTE`. Booking can't depend on another service, so it takes the topic names and types from PP API contract §2 ("PP-internal request/reply", #114), the agreed source; the table below matches it.

| | Topic | Envelope `type` | Payload |
|---|---|---|---|
| Request (Booking → Discount) | `pp.discount.request` | `discount.quote.request` | `{ "roomId": "<uuid>", "providerId": "<uuid>" }`, Kafka key = `roomId` |
| Reply (Discount → Booking) | `pp.discount.response` | `discount.quote.response` | `{ "data": { "roomId", "providerId", "discountPackageId", "discountPercent" } }` |

- The reply carries the request's `correlationId`, `attempt` and key, so Booking's client matches it (pp-messaging, contract §1.3).
- **No discount** (`discountPackageId: null`, `discountPercent: 0`) when the room has no package, its package is not `ACTIVE`, or the room's policy or the room itself (`room_owner`, #106) belongs to another provider than `providerId`. One provider's percentage is never applied to another provider's room.
- A payload without valid UUIDs gets `{ "error": { "code": "VALIDATION_ERROR", "retryable": false } }`; an unexpected failure gets a retryable `TEMPORARILY_UNAVAILABLE` (pp-messaging).
- Read only, so a request delivered twice gets the same answer. No inbox needed.
- Booking checks Premium (CP-04), computes the amounts and freezes `discountPackageId` and `discountPercent` in the quote.
- Consumer group `rs.pp.discount` (pp-messaging default). The `pp.discount.*` topics are PP-internal and live on the Machine 4 broker, with read/write for the `pp` user only (agreed with Team 14 in #107; checked on 16 Dec: both topics exist and `rs.pp.discount` gets `pp.discount.request-0`).
- `DISCOUNT_RESPONDER_ENABLED=false` turns the responder off (the REST tests use it, as they run without Kafka).

## Run and deploy

Deployment facts for the Azure machines (#104, M2-26):

| | |
|---|---|
| Machine | `pp-m2` |
| Image | `services/discount-service/Dockerfile`, build context `Project/Backend` (parent pom and `pp-messaging`): `cd Project/Backend && docker build -f services/discount-service/Dockerfile -t provider-portal/discount-service .` |
| Port and health check | `8088`, `GET /actuator/health` (the image's `HEALTHCHECK` waits for `"status":"UP"`) |
| Database | `discount` on the shared PostgreSQL, created by `Project/Infra/postgres/init-databases.sql`; tables `discount_package`, `room_policy` and `room_owner` created by Flyway (V1–V5) |
| Kafka | Consumes `pp.discount.request`, produces `pp.discount.response` (PP-DISCOUNT-QUOTE); consumer group `rs.pp.discount`. Both topics are provisioned on Machine 4 (`pp-messaging` never creates topics). Also reads `pp.room.events` (group `rs.pp.discount.room-events`) for room owners; where internal `pp.*` topics live on Machine 4 is open (G3) |
| Memory | About 490 MiB idle (`docker stats`, no limit); suggested `mem_limit: 768m` |
| Depends on | PostgreSQL and Kafka healthy; Eureka (Machine 4) to register |

### Run locally

discount-service needs a Kafka broker to start its quote responder, so both compose files start Kafka with it (`kafka:9092`). Without Kafka, set `DISCOUNT_RESPONDER_ENABLED=false` (REST only).

discount-service is a module of the backend parent pom (`Project/Backend/pom.xml`), so build it from `Project/Backend`:

```bash
cd Project/Backend
./mvnw -B -pl services/discount-service -am verify   # tests start PostgreSQL and Kafka with Testcontainers (Docker needed)
docker compose -f ../Infra/docker-compose.rating-discount.yml --env-file ../Infra/.env up --build discount-service
curl http://localhost:8088/actuator/health
```

It works when the health check returns `{"status":"UP"}`.

| Variable | Default | Secret |
|---|---|---|
| `DISCOUNT_DB_URL` | `jdbc:postgresql://localhost:5432/discount` | |
| `DISCOUNT_DB_USER` | `discount` | |
| `DISCOUNT_DB_PASSWORD` | (empty) | yes |
| `EUREKA_ENABLED` / `EUREKA_URL` | `true` / `http://localhost:8761/eureka/` | `EUREKA_URL` holds the Eureka login |
| `SERVER_PORT` | `8088` | |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | |
| `KAFKA_PP_PASSWORD` | (none; only with `pp-messaging-machine4.yml` for the Machine 4 broker) | yes |
| `DISCOUNT_RESPONDER_ENABLED` | `true` | |

Secrets go to the machine's `.env` through the private channel, never into Git, issues or PRs.
