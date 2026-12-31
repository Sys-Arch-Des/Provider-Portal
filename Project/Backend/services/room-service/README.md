# Room Service (2.4)

Owns the provider's branches and rooms, and publishes every change on `pp.room.events`.

## Databases

| Database | Holds |
|---|---|
| `room_directory` | `branch_route` and `room_route`: the country and owner of each ID |
| `room_vn`, `room_us` | One shard per squad country, same schema: `branch`, `room`, `room_image`, `amenity`, `room_amenity`, `branch_archive`, `room_archive`, `room_archive_request` (archives that are not finished), `provider_snapshot`, `service_city`, plus `outbox_event` and `inbox_message` from `pp-messaging` |

- **Migrations:** `db/directory` and `db/shard` (Flyway), run by the service on every database at startup. `pp-messaging` adds its own outbox and inbox tables to each shard (`MessagingSchema.migrate`, its own history table). Hibernate changes nothing; at startup it validates the entities against the first shard (VN) only. The other shards are not checked at startup, on purpose: every shard runs the same `db/shard` scripts, and Flyway stops the service if a migration fails or a script was changed, so the shards can only differ after a change made by hand. `RoomShardsTest` checks in the build that every shard has the same columns (names, types, lengths, precision, nullability).
- **Writes:** the city gives the country, and the country gives the shard. A CHECK on each shard refuses the other country's branches.
- **Reads:** the directory gives the country of an ID, then only that shard is read. A provider's branch list reads only the countries where it has branches.
- **In code:** all shard work goes through `Shards.read(country, ...)` or `Shards.write(country, ...)`, one transaction on one shard. Work without a shard fails.
- **A database that is down or hangs (#308, point 19):** a request waits at most 3 s for a connection and 3 s for each answer, a row lock included, then gets `503` with `Retry-After: 5`. The 3 s are for each answer, not for the whole request, so a request with several slow statements can take longer and still succeed. The other shard goes on. After a write, a `503` does not say whether it was saved: a commit that got no answer may still have gone through. Read again before repeating it, because a repeated create can add a second room, branch or photo. Limits are in `RoomDatabases`; migrations have their own (60 s for each statement).
- **Price limit (#308, point 23):** `pricePerNightMinor` is at most 10,000,000,000 (10 billion VND, or 100 million USD), so a 30-night total in Booking does not overflow, for up to 30 million rooms. A higher one gets `400`. A room saved earlier with a higher price keeps it, but every edit of it gets `400` until the price is lowered, also when only the name changes. Its photos can still be changed.
- **Changing a country:** edit the cities in `V2__reference_data.sql` (a new migration once merged) and `room.databases.shards`. The service doesn't start if the two disagree.

## REST API

Through the Gateway. Every request needs `X-Provider-Id` (a UUID, set by the Gateway).

| Method and path | Body | Result |
|---|---|---|
| `POST /api/v1/branches` | `{ name, addressLine, district?, cityCode, postcode?, phone? }` | `201`. The country comes from the city |
| `GET /api/v1/branches` | | My branches, newest first |
| `GET /api/v1/branches/{branchId}` | | One branch |
| `POST /api/v1/branches/{branchId}/rooms` | `{ name, description?, roomType, maxGuests, quantity, pricePerNightMinor, availableFrom?, availableUntil?, bookable?, amenities? }` | `201`. The currency comes from the city |
| `GET /api/v1/branches/{branchId}/rooms` | | The branch's rooms, newest first |
| `GET /api/v1/rooms/{roomId}` | | One room with its amenities and images (`images[{ imageId, url, thumbUrl, sortOrder, altText }]`, cover first) |
| `PUT /api/v1/rooms/{roomId}` | the same as to create a room, but `bookable` and `amenities` are required; header `If-Match: <version>` | `200` with the room and its next `version`. Replaces every field: a date or description left out is cleared. The branch and currency stay |
| `POST /api/v1/rooms/{roomId}/images` | multipart, field `file`: a JPEG, PNG or WebP up to 10 MB | `201` with the room. The image goes after the others; the first one is the cover |
| `DELETE /api/v1/rooms/{roomId}/images/{imageId}` | | `200` with the room. The images after it move up |
| `POST /api/v1/rooms/{roomId}/archive` | optional `{ reason }`, up to 300 characters | `200` with the archived room, as `GET /api/v1/rooms/archived/{roomId}` shows it. A repeat returns the same room and keeps the first reason. Takes up to about 8 s when Booking Service does not answer. See [Archiving a room](#archiving-a-room-pp-room-s04) |
| `GET /api/v1/branches/{branchId}/rooms/archived` | | The branch's archived rooms, most recently archived first: `roomId, branchId, name, roomType, pricePerNight, archivedAt` |
| `GET /api/v1/rooms/archived/{roomId}` | | One archived room, read-only: `{ room, archivedAt, reason }`. `room` is `room_archive.snapshot`: the room as `GET /api/v1/rooms/{roomId}` showed it when it was archived |
| `GET /api/v1/cities` | | The cities a branch can be in: `cityCode, name, countryCode, currency`, by country and name. The service itself needs no `X-Provider-Id`, but the Gateway asks for a signed-in caller |

| Status | When |
|---|---|
| `400 VALIDATION_ERROR` | A field is missing or wrong, or an ID (`X-Provider-Id` included) is not a UUID; the message names it, and `fieldErrors` lists the wrong body fields |
| `401 UNAUTHORIZED` | No `X-Provider-Id` |
| `403 FORBIDDEN` | The branch or room belongs to another provider |
| `404 NOT_FOUND` | No such branch, room or image |
| `409 VERSION_CONFLICT` | The room was changed after the version in `If-Match`, or by another request at the same moment; nothing was saved |
| `409 ROOM_HAS_BOOKINGS` | Archive: the room has pending or approved bookings that have not ended |
| `409 ROOM_BEING_BOOKED` | Archive: a quote still holds the room, so a paid order may follow (at most about ten minutes) |
| `409 ARCHIVE_IN_PROGRESS` | Archive: another archive of this room has not finished |
| `409 IMAGE_LIMIT_REACHED` | The room has 10 images already |
| `413 IMAGE_TOO_LARGE` | The upload is over 10 MB |
| `422 CITY_OUTSIDE_SUBREGION` | The city is not in `service_city` |
| `428 VERSION_REQUIRED` | An update without `If-Match` |
| `503 TEMPORARILY_UNAVAILABLE` | A Room database or the image storage is down, or does not answer, or Booking Service did not say whether the room can be archived. Retry a read or an archive; after another write, first check whether it was saved (see "A database that is down or hangs") |

Errors use the contract's shape: `{ "error": { "code", "message", "retryable" } }`. A `VALIDATION_ERROR` about body fields adds `"fieldErrors": [{ "field", "message" }]`, as in Account Service.

**Two people editing one room (M2-65):** an update needs `If-Match` with the `version` from the last read, and is refused with `409 VERSION_CONFLICT` when the room has moved on. Adding or removing an image also makes a new version, so a caller that gets the `409` should read the room again: if only its images or version differ from what it started with, it can send the same update with the new version.

## Room images (PP-ROOM-S05)

`ImageProcessor` checks the file type by its first bytes (not its name or the browser's type), refuses images over 50 megapixels before decoding them, turns JPEGs upright from their EXIF orientation and draws the image again, so no EXIF, GPS or camera data is kept. It stores a WebP at most 1600 px wide and a 400 px thumbnail; smaller photos are not enlarged. The stored WebP is the simple format (a single `VP8 ` chunk), so it carries no EXIF, XMP or ICC data.

Slow JPEGs (M2-73): a small crafted JPEG can keep the decoder busy for a long time, whatever its size in pixels. So a JPEG with more than 20 scans, or with more than 1,000 `APP1` and `APP2` metadata segments together, gets `400 VALIDATION_ERROR`, like any photo that can't be read. A normal progressive JPEG has about 10 scans. Both are counted over the whole file before a processing slot is taken, so such a file does not hold up other uploads. Account Service has the same limits for logos.

Memory: a 10 MB file can hold a 50-megapixel image, about 200 MB decoded. So images are decoded already shrunk (JPEG and PNG by source subsampling, WebP by libwebp's scaling) to about twice the stored width and at most 8 megapixels. At most `room.images.max-concurrent` uploads (default 2) are processed at once; the next waits `room.images.busy-wait` (default 3 s), then gets `503` with `Retry-After: 5`. `MinioImageStorage` (the MinIO client, for any S3 storage) puts both in the photo storage under `rooms/{roomId}/{imageId}.webp` and `...-thumb.webp`. It makes the bucket on the first upload and lets anyone read `rooms/*`, so browsers and Search's listings load the URLs directly; listing the bucket stays closed.

Changes to one room's photos wait for each other, so the positions (`sortOrder`) stay 0, 1, 2 without gaps or repeats. The files are stored first, then the `room_image` row, the room's new version and its `room.upserted` are saved in one shard transaction. If that transaction fails before its commit, the files are deleted again. If the commit fails or gets no answer, they are kept, because the row may have been saved; at worst two unused files stay behind. A removed image's files are deleted after its row. Without `ROOM_IMAGES_ACCESS_KEY` and `ROOM_IMAGES_SECRET_KEY` the service still starts, and uploads answer `503`.

## Archiving a room (PP-ROOM-S04)

`RoomArchiver` moves the room from `room` to `room_archive` under the same ID. Booking Service has its own databases, so it takes four steps:

1. Save the room's ID and `version` in `room_archive_request`.
2. Ask Booking Service on Kafka (`PP-BOOKING-CHECK`: `pp.booking.check.request` → `pp.booking.check.response`). If the room has no active bookings and no live holds, Booking closes that version for new quotes before it answers. So no booking can start after a yes.
3. In one shard transaction, if the room still has that `version`: write `room_archive` with the room as it was, delete the room, and save its last `room.upserted` with status `ARCHIVED`.
4. Mark the route as archived in the directory and delete the request.

Without a usable answer the room is not archived. Booking may be a moment behind the room's last change, so it is asked again for up to 6 s.

**A room that is not archived gets its next `version`,** also after a refusal or a missing answer. A late or repeated question can still close the room in Booking, and only a newer version opens it again. An edit page that was already open therefore gets `409 VERSION_CONFLICT` on its next save and has to read the room again, as after an image change.

If the service stops in the middle, `RoomArchiver.settleOldRequests` finishes step 4 or opens the room again. It runs every 30 s (`room.archive.recovery-interval`) for requests older than a minute.

Both topics must exist, and Booking Service must run with `BOOKING_ROOM_CHECK_ENABLED=true` (Compose does). Otherwise every archive answers `503`. For Machine 4, see `Project/Infra/scripts/machine4-readiness.md`.

## Events on `pp.room.events`

The event row is saved in the same transaction as the change, in the shard's `outbox_event` table, through the `pp-messaging` `OutboxWriter`. One `OutboxRelay` per shard (run by `OutboxRelayScheduler`) then publishes it in the `pp-messaging` envelope. The wiring is in `pp-messaging` (its sharded outbox), switched on by the `OutboxShards` bean in `RoomDatabaseConfig`. Each event carries a `correlationId`. This is a documented deviation (D-1) from contract §1.2, which doesn't ask for one on events: CP's decoder rejects a message without it.

| Type | Key | Payload |
|---|---|---|
| `branch.upserted` | `branchId` | `branchId, providerId, name, address, district?, cityCode, countryCode, postcode?, timezone, sourceVersion, updatedAt` (`?` may be null) |
| `room.upserted` | `roomId` | `roomId, branchId, providerId, countryCode, cityCode, branchAddress, timezone, name, description, roomType, capacity, quantity, pricePerNight { amount, currency }, availableFrom, availableUntil, bookable, status, amenities[], images[{ url, thumbUrl, sortOrder }], sourceVersion, updatedAt` |

For consumers:

- **Skip duplicates** by `messageId`. Delivery is at least once, and a repeat keeps its `messageId`.
- **Skip old versions:** keep the highest `sourceVersion` per room or branch. It starts at 1. An update, and adding or removing an image, is a new version.
- **An archived room** sends one last `room.upserted` with `status: "ARCHIVED"` and `bookable: false`. Until then the status is `ACTIVE`.
- **Don't wait for the branch event.** Its key is different, so `room.upserted` can arrive first. It carries the branch fields you need.
- **Dates and limits:** a null `availableFrom` or `availableUntil` means no limit.

## Run and test

```bash
./mvnw -pl services/room-service -am verify   # from Project/Backend; needs Docker (PostgreSQL and Kafka containers)
```

The API tests keep images in memory (`InMemoryImageStorage`). `StoredPhotosTest` checks `MinioImageStorage` against the photo storage that Compose runs, Versity S3 Gateway (`room-images`), because MinIO no longer publishes an image: browsers can load a photo, only the service can change one, and photos survive a new container.

The joint checkout's test rooms (M2-49a) are set up through this API by `TestRoomSetup` in the test sources, run with `Project/Infra/scripts/setup-test-rooms.sh`. See `Project/Infra/scripts/test-rooms.md`.

| Variable | Default |
|---|---|
| `ROOM_DIRECTORY_URL` | `jdbc:postgresql://localhost:5432/room_directory` |
| `ROOM_SHARD_VN_URL`, `ROOM_SHARD_US_URL` | `jdbc:postgresql://localhost:5432/room_vn`, `.../room_us` |
| `ROOM_DB_USER`, `ROOM_DB_PASSWORD` | `pp`, empty |
| `KAFKA_BOOTSTRAP_SERVERS`, `EUREKA_URL`, `PORT` | `localhost:9092`, `http://localhost:8761/eureka`, `8082` |
| `ROOM_IMAGES_ENDPOINT` | `http://localhost:9000` (the photo storage's S3 API, as the service reaches it). Compose: `http://room-images:9000` |
| `ROOM_IMAGES_ACCESS_KEY`, `ROOM_IMAGES_SECRET_KEY` | empty: uploads fail until set |
| `ROOM_IMAGES_BUCKET` | `room-images` |
| `ROOM_IMAGES_PUBLIC_URL` | `http://localhost:9000/room-images` (the bucket as browsers reach it). Set it before the first upload, to an address that does not change: Room Service and Search both keep the full address of every photo. If it does change, older photos stay broken on every page until they are removed and uploaded again |

Discovery refuses clients without its login, so the `EUREKA_URL` default can't register. Set `http://<EUREKA_USERNAME>:<EUREKA_PASSWORD>@localhost:8761/eureka`.

### Try it through the Gateway

The Gateway removes any `X-Provider-Id` a client sends, and Compose checks tokens by default, so a call without an access token gets `401`. To try the API without signing in, replace it with a dev Gateway that treats every request as one test provider. From `Project/Infra`, with `.env` filled in:

```bash
docker compose up -d --build --wait room-service gateway
docker compose stop gateway
docker compose run --rm --service-ports -e SPRING_PROFILES_ACTIVE=dev -e DEV_IDENTITY_ENABLED=true \
  -e DEV_PROVIDER_ID=11111111-1111-1111-1111-111111111111 gateway
```

Then, in another terminal, once the Gateway has found room-service (up to a minute; until then it answers `503`):

```bash
curl -i -X POST localhost:8080/api/v1/branches -H 'Content-Type: application/json' \
  -d '{"name":"Lotus Riverside","addressLine":"1 River Road","cityCode":"hcmc","postcode":"700000","phone":"+84 28 1234 5678"}'
```

The dev Gateway runs inside the Compose network because room-service registers its container address, which Docker Desktop doesn't make reachable from your machine.

### Existing Postgres volumes

Recreate the volume if it is older than this version. `init-databases.sql` runs only on an empty volume, so `room_directory`, `room_vn` and `room_us` would be missing. A volume from an earlier build of this branch also fails, because the old `V3__outbox_event.sql` migration is gone. This deletes **all** local data, the other services' included:

```bash
docker compose down -v   # from Project/Infra
```
