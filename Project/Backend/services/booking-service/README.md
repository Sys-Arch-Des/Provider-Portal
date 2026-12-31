# Booking Service (2.6) · shards and router (M2-12)

Booking data is sharded by `branch_id` (BE-M07): every row of one branch lives on one shard, so hold → booking → decision → payment stays one local transaction. A single **Booking Directory DB** finds the shard.

| Database | Schema | Tables |
|---|---|---|
| Booking shard × 2 | `src/main/resources/db/shard` | `room_snapshot`, `room_inventory_day`, `booking_quote`, `quote_hold_night`, `booking`, `order_decision`, `payment`, `payment_operation`, `booking_status_history`, `cancellation_command` (plus `outbox_event` and `inbox_message`, created in every shard by `pp-messaging`'s `MessagingSchema.migrate` at start-up; the directory has no outbox) |
| Booking Directory | `src/main/resources/db/directory` | `branch_shard_map`, `room_locator`, `booking_locator`, `order_locator` (not used, see PP-06b), `command_dispatch`, `customer_booking_index` (not used, see PP-06a) |

Flyway migrates the directory and every shard at startup. Shards are listed under `booking.databases.shards` in `application.yml`.

## ShardRouter

| Call | Path |
|---|---|
| `shardForRoom(roomId)` | `room_locator` → `branch_shard_map` (PP-08 sends only `roomId`). Unknown room → `UnknownRoomException` (PP-08 `ROOM_NOT_FOUND`) |
| `shardForQuote(quoteId)`, `shardForBooking(bookingId)` | `booking_locator` (PP-04, PP-10, approve, cancel, PP-05). Unknown → `UnknownBookingReferenceException` |
| `assignShard(branchId)` | Existing shard, or the shard with the fewest branches for a new branch (ties: lowest id). A branch never moves |

A directory row that names a shard this instance has no database for gives `ShardUnavailableException` (to be answered as the retryable `TEMPORARILY_UNAVAILABLE`), not an internal error.

Pools: `booking.databases.pool.max-size` (5), `connection-timeout` (1 s, the wait for a free connection) and `socket-timeout` (2 s, the wait for the database's answer to a statement). Both are short, so a stuck database is reported within CP's 5 s (D1). Migrations run without the socket timeout. `/actuator/health` checks the directory and each shard with a 2 s test; details show only to authorised callers.

## Room events (`pp.room.events`)

The Room Service (M2-04) publishes `room.upserted` with the whole room, key `roomId`, in the `pp-messaging` envelope. `RoomEventListener` decodes it with `EnvelopeCodec` and `RoomSnapshotProjector` fills `branch_shard_map`, `room_locator` (directory) and `room_snapshot` (the branch's shard). Fields Booking does not store (`description`, `amenities`, `images`, …) are ignored.

Rules:

- **Older or repeated events change nothing.** An event is applied only if its `sourceVersion` is newer than the stored one (`room.upserted` can arrive in any order and more than once).
- **A missing field is an error, not a default.** `bookable`, `quantity`, `capacity`, `sourceVersion` and the price must be present; a payload without them is logged and dropped.
- **A room never changes branch.** An event for a stored room with a different `branchId` is ignored and logged (its snapshot would otherwise stay on the old branch's shard).
- **A lowered quantity is stored as is.** Held and reserved nights are not cancelled; availability is `max(0, quantity − held − reserved)` when PP-08 computes it.
- **Consumer group:** `rs.pp.booking.room-events`. The Machine 4 broker lets the `pp` user read only groups that start with `rs.pp.`.
- **A message that is not a valid envelope is dropped** (logged): it cannot be read, so there is nothing to keep.
- **Database availability failures and uncategorized SQL errors** trigger unlimited retries. The delay doubles from 1 s to a maximum of 30 s (`booking.room-events.retry.*`). A shard may be read-only during failover or out of disk space. If the error persists, inspect the SQL state and restore writes. Later events on that partition wait until the failed event succeeds.
- **A shard this copy does not know** (`ShardUnavailableException`) is retried in the same way. It means that the copy still runs with the settings from before the shard was added (see "Add a shard"). Its later events on that partition wait until it is restarted with the new settings. The other partitions go on: each of the topic's 3 partitions has its own reader (`booking.room-events.readers`). If the topic gets more partitions, raise this number too. Two partitions that share a reader hold each other back.
- **Anything else** (a constraint, a bug in the code, bad data) will fail the same way next time. The event is **set aside at once** in the directory table `room_event_failure` (topic, partition, offset, key, the whole payload, the error) and the events behind it go on, so a rejected event does not stop the partition. If the directory is down while setting it aside, Kafka delivers the event again.
- `RoomEventsRedeliveryTest` shows them: an event that fails 12 times (more than Spring's default of 10) is still handled; an event for an unknown shard waits, holds back only its own partition, and is applied after a restart; a refused event and a bug each leave one row in `room_event_failure` and the next event is handled.
- `source_version` is a `bigint`, like the Room Service's version.

## May this room be archived? (PP-BOOKING-CHECK, M2-66)

Before the Room Service archives a room, it sends `booking.check.request` on `pp.booking.check.request` (key `roomId`, payload `{ roomId, sourceVersion }`). `RoomArchiveResponder` answers on `pp.booking.check.response` with `{ roomId, sourceVersion, closed, activeBookings, activeHolds }`.

- **What blocks:** `PENDING` and `APPROVED` bookings up to and including their check-out day at the property, and every quote that is still `HELD`.
- **Nothing blocks:** `RoomArchiveCheck` sets `bookable = false` on `room_snapshot` in the same transaction and answers `closed: true`. It locks the snapshot row that a quote reads with a shared lock, so a quote is either counted or finds the room closed.
- **Another version of the room is stored,** or a database is down: `TEMPORARILY_UNAVAILABLE`. The Room Service asks again, and does not archive without an answer.
- **The room opens again** with its next `room.upserted`, which the Room Service publishes when it does not archive.
- **Old bookings keep the room's name:** it is copied into `booking` when the booking is made.

`booking.room-check.enabled` (`BOOKING_ROOM_CHECK_ENABLED`) is off by default and on in Compose. All requests share one Kafka listener, so a topic that the broker refuses would also stop CP's orders. Turn it on at Machine 4 only after both topics exist and `pp` may use them.

## Nightly availability (PP-08, #139)

Call `InventoryService.forStay(roomId, checkIn, checkOut)` for an ordered stream of local nights, including check-in and excluding checkout. Both sale-window bounds are inclusive when present. Inactive, unbookable and out-of-window nights return zero.

InventoryRepository loads the room and only the stored counters in one shard query. InventoryService expands dates on demand without holding a database connection. A night with no inventory row uses the snapshot quantity. For an existing night the lower of its stored total and the current room quantity caps supply. Subtract held and reserved units, with a floor of zero. This read does not change inventory. When supply increases, the hold writer must reconcile stored totals with the current snapshot under lock before selling additional units.

The router returns the locator version alongside the shard. Unknown rooms raise `UnknownRoomException`. A missing or older snapshot after a successful lookup is retryable because the projector writes the directory first. The PP-08 handler should map that condition to `TEMPORARILY_UNAVAILABLE`. The hold transaction (#141) must check all nights again under lock.

## Membership (CP-04, #148)

`QuoteService` asks CP for the customer's membership once per quote, through `MembershipClient`: `membership.get.request` on `rs.cp.customer.request`, key `customerId`, reply on `rs.cp.customer.response`.

- **Order (contract §4.3):** stored quote, room and guest rules, CP-04, then the shard transaction, which checks the room and guests again. A resend of a stored quote never asks CP. No lock or connection waits for CP.
- **One attempt of 2 s** (D24), so PP-08 still answers within CP's 5 s. The limit belongs to this request only; other requests keep the D1 resends.
- **Never cached** beyond the quote, and **never replaced by `STANDARD`**.

| CP-04 result | PP-08 reply |
|---|---|
| Membership for this customer | Goes on to the price below |
| `CUSTOMER_NOT_FOUND` | `CUSTOMER_NOT_FOUND`, final |
| No reply, another error, or a reply outside the contract | `TEMPORARILY_UNAVAILABLE`, nothing stored; an identical resend runs the quote again |

`MembershipKafkaTest` runs this over a real Kafka with a fake CP. The live check waits for CP's side (Customer-Portal #59).

## Price of a quote (PP-DISCOUNT-S01, #149)

- **Subtotal** = `pricePerNight` × nights × quantity, in minor units. It is read from the room snapshot after the inventory is locked, so the price and the rooms belong to the same room version.
- **Eligible Premium** (contract §4.3): `PREMIUM` and `premiumUntil` later than PP's clock once CP answered. Everyone else is priced and stored as `STANDARD`, and the Discount Service is not asked.
- **Discount:** `DiscountClient` sends `discount.quote.request` on `pp.discount.request` (key `roomId`), one attempt of 1 s, before the shard transaction. No package gives `PREMIUM` with a discount of 0 (D22).
- **Rounding:** up once, on the full subtotal: 13334 at 10 % is 1334 off, total 12000.
- **No usable answer** (no reply, an error, another room or provider, more than 90 % (D23) or more than two decimals): `TEMPORARILY_UNAVAILABLE`, nothing stored, never the full price.

The quote freezes the package, percentage, amounts and currency, so later changes do not move them. If the room changes provider during the discount lookup, PP-08 answers `TEMPORARILY_UNAVAILABLE` instead of using another provider's package. Before PP-08 goes live, check that `pp` can read `pp.discount.response` on Machine 4: one listener reads both reply topics, so a refused topic also stops CP-04 replies. The local `compose.yaml` creates the topics but runs no Discount Service.

## PP-08 over Kafka (#199)

`QuoteResponder` answers `booking.quote.request` from `rs.pp.booking.request` on `rs.pp.booking.response`, with the request's `correlationId`, `attempt` and key.

- **Own threads.** A quote can wait about 3 s for CP-04 and the Discount Service, so it runs on a pool of at most 64 threads (`QuoteConfiguration`) and not on the Kafka listener thread. Other requests on the topic go on, and slow quotes cannot make the consumer miss its poll limit.
- **No queue.** A queued quote could answer after CP's 5 s. When all 64 threads are busy, CP gets `TEMPORARILY_UNAVAILABLE` at once.
- **A resend during the first attempt** can also ask CP. An advisory lock lets one of them write; the other returns the same quote.
- **A past check-in** (before today in the property's time zone, CP contract D27) is a final `VALIDATION_ERROR` and holds nothing. Check-in today is allowed. A stored quote is still returned after its check-in day.
- **On stop,** new quotes are refused with `TEMPORARILY_UNAVAILABLE`. Running quotes finish before the databases close (at most 30 s, Spring's shutdown phase limit). A quote still waiting for CP or Discount can end as `TEMPORARILY_UNAVAILABLE`. A request read but not answered, for example after a crash, comes back when CP resends it (D1). A quote that was stored is returned again and never holds twice.

- **A stuck shard** gives `TEMPORARILY_UNAVAILABLE` for its own rooms; the other shard goes on. One case can pass 5 s: a shard that gets stuck after slow lookups. CP's resend then gets the answer.

| Shown by | What |
|---|---|
| `QuoteKafkaTest` (real Kafka) | Ten quotes with CP silent and another request in between, a burst of 40, a stuck shard, a resend during the first attempt, a stop in the middle of a quote |
| `QuoteConfigurationTest` | The limit, and that a stop waits for a running quote |
| `QuoteServiceTest.simultaneousInstancesReturnOneCommittedQuote` | The advisory lock |

**First start on a broker:** the group `rs.pp.booking` is new and reads from the beginning, so Booking answers every old request still on `rs.pp.booking.request`. Check that the topic is empty before the first start on Machine 4.

## Paid orders (PP-04, #143, #144)

`OrderResponder` answers `booking.create.request` from `rs.pp.booking.request` on `rs.pp.booking.response`. `OrderService` decides each `(platformId, orderId)` once.

- **Order of the checks (contract §4.5):** stored decision, stay against the quote, payment against the quote, payment not used before, hold still valid. The hold is checked under the quote's lock.
- **A rejection is a decision.** It is stored and sent as `data`, because CP returns the money for it. A resend gets the same answer, also after the quote expired.
- **A technical failure is never a rejection.** It is `TEMPORARILY_UNAVAILABLE` and nothing is stored. This includes a shard that does not have the quote yet.
- **`VALIDATION_ERROR` only for a message PP cannot read** (a missing field, a wrong type). It does not use up the order, and it is logged as an error because CP cannot settle the order alone.
- **A wrong order leaves the hold alone,** so its owner can still pay.
- **PP-08 stores the quote's locator before it answers.** PP-04 finds the shard by `quoteId`, and an unknown quote is a final `QUOTE_NOT_FOUND`.
- **A blank or too long customer name or email never blocks an order.** It is shortened or left empty.
- **The directory must not lose a committed locator.** A standby that takes over without the newest `QUOTE` rows would make PP reject paid orders, so its replication must be synchronous.
- **A resend may not change the order,** except the customer's name and email (`OrderRequest.requestHash`).

**An accepted order** is written by `ReservationWriter` in one transaction on the branch's shard: every night moves from held to reserved in one statement, then the `PENDING` booking (version 1), the `ACCEPTED` decision, the payment copy, the first history row, and the quote as `CONVERTED`. If one part fails, all of it rolls back and the rooms stay held.

- **A pending booking does not expire.** The expiry job only looks at `HELD` quotes.
- **The price comes from the quote.** A room taken off sale after the hold is still booked, because the customer already paid.
- **The `BOOKING` locator is stored last, just before the commit.** Approve, cancel and PP-05 find the shard with it. If that write fails, the whole order rolls back, the rooms stay held and CP's resend tries again. If only the commit fails, the locator points to no booking, which harms nothing.
- **Own threads.** Orders, their lookups (PP-06b), customers' lists (PP-06a) and releases (PP-10) run on `orderPool` (at most 64, no queue), so quotes that wait for CP cannot block a paid order, and a stuck shard cannot hold the Kafka listener.

| Shown by | What |
|---|---|
| `OrderServiceTest` | Every rejection, resends, two instances at once, rollback, the nights, the hold deadline |
| `QuoteKafkaTest` (real Kafka) | Quote then order, a resend, a late payment, an order while every quote thread is busy, a stuck shard, a burst of 40 orders |

| Code | When |
|---|---|
| `QUOTE_NOT_FOUND` | PP never issued this `quoteId` |
| `QUOTE_MISMATCH` | Another customer, platform, quote request, room, branch, provider, date, guest count, quantity or membership |
| `PAYMENT_MISMATCH` | `totalAmount` or `baseAmount` is not the quote's total, or the status is not `SUCCEEDED` or `CAPTURED_HELD`, or the payment provider is unknown, or the gateway amount or rate cannot be stored |
| `CAPTURE_ALREADY_USED` | `cpPaymentId` or `captureReference` already pays for another booking on this shard |
| `QUOTE_EXPIRED` | The hold expired or was released. A hold past its time is expired here and its nights are freed |
| `QUOTE_ALREADY_USED` | Another order converted the quote |

## Approve a booking (#209)

`POST /api/v1/bookings/{bookingId}/approve`, through the Gateway, without a body. The provider comes from the `X-Provider-Id` header that the Gateway sets. The booking becomes `APPROVED` with the next version, and the history row and the message to CP are stored in the same transaction. With escrow (`CAPTURED_HELD`), so is one request to release the money to the provider (PP-09 `RELEASE`, see [below](#the-money-return-pp-09)).

| Answer | When |
|---|---|
| `200` `{bookingId, bookingStatus, reservationVersion}` | Approved now |
| `404 BOOKING_NOT_FOUND` | No such booking, or it belongs to another provider (the same answer on purpose) |
| `409 BOOKING_NOT_PENDING` | Already approved, cancelled or completed. A repeated approval ends here |
| `409 PAYMENT_NOT_RECEIVED` | The payment is neither `SUCCEEDED` (pay-now) nor `CAPTURED_HELD` (escrow) |
| `400 VALIDATION_ERROR` / `401 UNAUTHORIZED` | The booking ID is not a UUID / no `X-Provider-Id` |
| `503 TEMPORARILY_UNAVAILABLE` | A database did not answer. After a timeout the approval may have been saved, so a retry can get `409` |

- **Two approvals at once** wait for each other on the booking row; the second one gets `409`.
- **Reviews open** at midnight of the check-in day in the property's time zone (`review_eligible_from`).

Tests: `ApproveBookingTest` (every answer, two instances, rollback, the `RELEASE` payload).

## Cancel a booking (#263)

`POST /api/v1/bookings/{bookingId}/cancel` with `{"reason": "...", "expectedStatus": "PENDING"}`, through the Gateway, for the receptionist. The booking becomes `CANCELLED_BY_PROVIDER` with the next version. In the same transaction its nights become free, and the history row, the request to return the money (PP-09) and the message to CP (CP-01) are stored (`BookingCancellation`).

| Answer | When |
|---|---|
| `200` `{bookingId, bookingStatus, reservationVersion}` | Cancelled now |
| `400 VALIDATION_ERROR` | No reason, more than 500 characters, or no `expectedStatus` |
| `404 BOOKING_NOT_FOUND` | No such booking, or it belongs to another provider |
| `409 BOOKING_CHANGED` | The booking no longer has the `expectedStatus`. A repeated cancel ends here |
| `409 BOOKING_NOT_CANCELLABLE` | The check-in day has started, or the receptionist already saw a cancelled or completed booking |
| `401 UNAUTHORIZED` / `503 TEMPORARILY_UNAVAILABLE` | As for approve |

- **Cutoff:** until the check-in day starts in the property's time zone. This is contract D18, agreed with CP.
- **`expectedStatus`** is the status on the receptionist's screen (#336). Decline and Cancel are the same request. Without it, a Decline from an old list would cancel a booking that a colleague has just approved. It is the status and not the version, because the version also goes up when only the payment changes.
- **Cancel and approve at once** wait for each other on the booking row. When both started from a new request, only the first one succeeds. A cancelled booking can never be approved, so with escrow PP never stores a new `RELEASE` after the `REFUND`. CP can still receive them in the other order, see the escrow release below.

### The customer cancels (PP-05)

CP sends `booking.cancel.request` (`cancellationId`, `platformId`, `bookingId`, `customerId`, `reason` or null) on `rs.pp.booking.request`. `CustomerCancellation` does the same as the receptionist's cancel, but the booking becomes `CANCELLED_BY_CUSTOMER`. The answer has `bookingId`, `reservationVersion`, `bookingStatus` and `payment`.

| Error | When |
|---|---|
| `BOOKING_NOT_FOUND` | No such booking on this platform |
| `NOT_BOOKING_OWNER` | It belongs to another customer |
| `BOOKING_NOT_CANCELLABLE` | Already cancelled or completed, or the check-in day has started |
| `IDEMPOTENCY_CONFLICT` | This `cancellationId` already cancelled a booking, with other content |
| `VALIDATION_ERROR` | An identifier is missing or too long, or the reason has more than 500 characters |
| `TEMPORARILY_UNAVAILABLE` | A database does not answer or its data is incomplete. Nothing changed; CP asks again |

- **A resend gets the first answer.** It is stored in `cancellation_command`, in the transaction of the cancel. Two attempts at once wait for each other.
- **Refusals are not stored:** a booking that cannot be cancelled now never can be later, so a resend is refused again.
- **`cancellation_command` is per shard,** so a `cancellationId` used again for a booking on the other shard is not seen as a conflict. CP makes a new UUID for each cancellation.

Tests: `CustomerCancellationTest` and, over real Kafka, `QuoteKafkaTest.aCustomerCancelsTheirPaidBookingAndEveryAttemptGetsTheSameAnswer`.

### The money return (PP-09)

`MoneyReturn` stores one row in `payment_operation` (`PENDING`) and one `payment.operation.request` in the outbox, for `rs.cp.payment.command.request`. PP decides that the money goes back; CP moves it.

| Payment | Operation |
|---|---|
| `SUCCEEDED` (pay-now) | `RETURN_PAYOUT`: the provider's account sends it back. CP-01 then says `returnPayoutStatus: PENDING` |
| `CAPTURED_HELD` (escrow) | `REFUND`: CP still holds the money. The payment becomes `REFUND_PENDING` |
| A free booking (price and paid amount 0) | None |
| Anything else, also a price without a paid amount | The cancel fails with `503` and nothing changes |

**The escrow release** uses the same table, message and rules. Approving a `CAPTURED_HELD` booking asks for one `RELEASE` with the reason `PROVIDER_APPROVED` and the key `pp-booking-<bookingId>-release-v1`. The payment stays `CAPTURED_HELD` (contract §4.11, R14), so cancelling later still asks for a `REFUND`. An open release is sent again after a cancellation too, so that PP learns how it ended.

**CP can receive the `RELEASE` after the `REFUND`:** when the release is sent again, or when its first send failed. CP must then not start the release, or the provider is paid as well. Customer-Portal#143 adds this check, so do not use escrow before it is merged.

**A failed release needs manual work.** The booking stays approved (and is completed after the stay), but nothing asks CP again, for example when the provider's PayPal account was not registered yet. The log then has an error with the booking ID. `RELEASE_SUPERSEDED_BY_REFUND` is normal and only logged as information.

- **Amount:** `gateway_amount` in `gateway_currency`, what the customer really paid. CP refuses any other currency than that of the capture.
- **One return per booking:** its idempotency key is `pp-booking-<bookingId>-return-v1`, and it is unique.
- **For a resend:** `operationId`, the key, the content and the `correlationId` (it equals `operationId`) stay the same. `messageId` is new and `attempt` goes up.
- **If the payment topic does not exist yet,** the request waits in the outbox and goes out once it does. CP-01 messages still arrive meanwhile.
- **Sent again until CP gives a final answer:** `MoneyReturnResend` looks every 30 s (`booking.money-returns.check`). The wait doubles from 1 minute to 1 hour and it never gives up. It skips a request that still waits in the outbox. After a long Kafka outage a return can go out twice in a row, which CP answers with the same operation. If a shard does not answer, its returns wait for the next turn. If the payment no longer matches `payload_hash`, nothing is sent and an error is logged.

**CP's answer.** `MoneyReturnListener` (group `rs.pp.booking.money-returns`) reads the acknowledgement on `rs.pp.payment.command.response` and the final result (CP-05) on `rs.pp.payment.command.result`. `MoneyReturnResults` stores a final status. In the same transaction it raises the booking version, adds a `PAYMENT` history row and tells CP (CP-01). The booking keeps its status.

| Answer | `payment_operation` | `payment`, pay-now return | `payment`, escrow refund | `payment`, escrow release |
|---|---|---|---|---|
| `SUCCEEDED` | `SUCCEEDED` and the reference | Stays `SUCCEEDED`; `return_payout_reference` is set | `REFUNDED` and `refund_reference` | Stays as it is; `release_reference` is set |
| `FAILED`, `UNSUPPORTED` | The same status, the failure code, and the reference if CP sent one | Stays `SUCCEEDED`; the reference is stored if there is one | `REFUND_FAILED`; the reference is stored if there is one | No change. A filled `release_reference` always means that the provider got the money |
| `PENDING`, `UNKNOWN_REQUIRES_RECONCILIATION` | No change: the operation stays open | No change | No change | No change |

- **Only the first final answer counts.** A repeat, an unknown operation or another idempotency key changes nothing and, unless it is the same answer again, is logged.
- **CP refuses the request itself** (`error` in the acknowledgement): it is logged as an error and the return stays open. The request is sent again, so the error comes back until someone fixes the cause.
- **A database is down:** the message waits, as a room event does. One that cannot be read or stored is set aside in `room_event_failure`. To apply it again, send its `payload` to the topic in that row.

Tests: `CancelBookingTest` (every answer, two instances, cancel against approve, time zones, rollback, the PP-09 payload), `MissingPaymentTopicTest` (real Kafka without the payment topic), `MoneyReturnResultsTest` (every answer, two copies at once, rollback), `MoneyReturnResendTest` (same content, waiting times, two instances, a bad return before a good one, a shard that fails or does not answer) and `MoneyReturnKafkaTest` (CP's messages over real Kafka, a broken one, a database that does not answer).

## Complete a booking after check-out (#337)

`StayCompletion` looks every 10 minutes (`booking.completion.check`) for `APPROVED` bookings whose stay is over. The booking becomes `COMPLETED` with the next version, and the history row (`SYSTEM`) and the message to CP (CP-01) are stored in the same transaction. The provider then sees it under "Checked out" and can archive it.

- **When:** once the check-out day is over in the property's time zone. A stay in Hanoi until 12 January is completed from 13 January 00:00 there, which is 12 January 17:00 UTC. We store no check-out hour, and on that day the guest can still be in the room.
- **A booking that nobody approved** stays `PENDING`, because a request never expires (PP-BOOK-S02). If it is approved after the stay, the next turn completes it.
- **Every copy of the service runs the job.** The check of the status lets only one copy complete a booking, and `SKIP LOCKED` means that the others do not wait for it.
- **After a stop** the next turn completes everything it missed, 100 bookings at a time.
- **Failures:** a booking that cannot be saved is logged and tried again in the next turn, and the others go on. If a shard does not answer, its bookings wait and the other shard goes on.
- **A result from CP that comes later,** for example of an escrow release, is still stored. The booking stays `COMPLETED`.
- **Index:** `V3` adds one on `check_out` for approved bookings only, so a turn reads the ended stays and not every approved booking.

Tests: `StayCompletionTest` (time zones, rollback, two instances, 205 missed bookings, a shard that fails or does not answer), `ProviderBookingsTest` (the running service completes a stay, then it is archived) and `MoneyReturnResultsTest` (a release result after the stay).

## The Bookings pages: list, one booking, Archive (M2-62)

Through the Gateway, with the provider from `X-Provider-Id`, in the package `overview` (`ProviderBookingController`, `ProviderBookingQuery`, `BookingArchive`). The field names are those of the web app's `BookingListItem` and `BookingDetail`.

| Request | Answer |
|---|---|
| `GET /api/v1/bookings` | `200` every booking of the provider, from every shard, all statuses and archived ones: new requests first, then by arrival (`receivedAt`), the newest first |
| `GET /api/v1/bookings/nights?branchId=…` | `200` `{from, rooms: [{roomId, nights: [{booked, newRequests}]}]}`: how many units of each room are taken on the next 14 nights, for the Rooms page (#346) |
| `GET /api/v1/bookings/{bookingId}` | `200` the row's fields plus `membership`, `subtotalAmount`, `discountPercent`, `approvedAt`, `reviewEligibleFrom`, `cancelledAt`, `cancellationReason` and `moneyReturn` |
| `POST /api/v1/bookings/{bookingId}/archive` | `200` `{bookingId, bookingStatus, reservationVersion, archivedAt}` for a cancelled or completed booking |
| `POST /api/v1/bookings/{bookingId}/unarchive` | `200` the same with `archivedAt: null` |

| Error | When |
|---|---|
| `404 BOOKING_NOT_FOUND` | No such booking, or it belongs to another provider (the same answer on purpose) |
| `409 BOOKING_NOT_ARCHIVABLE` | Archive of a new or confirmed booking: its stay may still happen |
| `400 VALIDATION_ERROR` / `401 UNAUTHORIZED` | The booking or branch ID is not a UUID, or no `branchId` for the nights / no `X-Provider-Id` |
| `503 TEMPORARILY_UNAVAILABLE` | A shard did not answer. The list is never sent without that shard's bookings |

- **Not stored yet:** `providerName` and `branchAddress` are `null`. The room events do not carry them; the web app shows the room instead.
- **`receivedAt`** is when the guest paid (`payment.paid_at`). **Moments** are ISO 8601 in UTC; dates are `YYYY-MM-DD` in the property's time zone.
- **`moneyReturn`** is the newest PP-09 sent because of a cancellation (`status`, `reference`, `failureCode`, `updatedAt`), or `null`. The release and payout after an approval are not a return.
- **Nights:** the first one (`from`) is today at the property, and a check-out day is not a night. `booked` counts confirmed bookings and `newRequests` the ones waiting for an answer; an unpaid quote is neither. For a branch without rooms, an unknown one, or another provider's, the answer is `{from: null, rooms: []}`. A new room is missing until its `room.upserted` arrives.
- **Archive** is the provider's own filing: the status, the version and the money stay as they are, and CP is not told. A second Archive keeps the first time. It waits for a cancel of the same booking on the booking row.

Tests: `ProviderBookingsTest` (two shards, every answer) and `RoomNightsTest` (the nights).

## Booking outcomes for CP (CP-01, #145)

After a booking changes, `BookingOutcomes.enqueue` stores its whole current state in the shard's `outbox_event`, in the transaction of the change. A relay per shard (`OutboxConfiguration`) publishes it to `rs.pp.booking.outcome` as `booking.outcome.changed`, with the booking as the key.

- **The change and its message commit together.** A rolled-back change sends nothing, and a change made while Kafka is down is sent later.
- **The caller raises `booking.version` first.** CP ignores a snapshot whose `reservationVersion` is not higher than the one it has.
- **CP can get a message twice** (a stop between sending and marking it sent), with the same `messageId`. Versions of one booking arrive in order.
- **PP-04 sends no CP-01.** Its reply already carries version 1.
- **While Kafka is down and messages wait, each relay keeps one of its shard's 5 connections almost all the time.** The other four still serve quotes, orders and approvals.

Tests: `BookingOutcomesTest` (contract fields, rollback) and `BookingOutcomeKafkaTest` (real Kafka, both shards, order, an approval over HTTP).

## Order lookup (PP-06b, #146)

When CP loses a PP-04 reply, it asks for the decision with `booking.lookup.request` (`platformId`, `customerId`, `orderId`). `OrderLookup` only reads, so it never creates a booking or a decision.

| Answer | When |
|---|---|
| `ACCEPTED` | The order has a booking. It is returned as it is now, with its current status and `reservationVersion` |
| `REJECTED` | The stored rejection, with the same error as in PP-04 |
| `UNKNOWN` | No decision is stored yet, or this customer and platform have no such order. CP resends the same PP-04 or asks again later, and never returns money for it. If PP-04 never arrived, only the resend helps |
| `TEMPORARILY_UNAVAILABLE` | PP cannot tell now: a database does not answer or its data is incomplete, every order thread is busy, or the service is stopping. This is not a decision |
| `VALIDATION_ERROR` | An identifier is missing, empty, not text, or longer than PP-04 allows |

- **The shard comes from PP-04's claim** in `command_dispatch`, which exists before the decision. `order_locator` is not used.
- **`providerName` and `branchAddress` are null:** no event brings them to Booking yet.

Shown by the PP-06b tests in `OrderServiceTest` and by `QuoteKafkaTest.aLostReplyIsRecoveredWithoutASecondBooking`.

## A customer's bookings (PP-06a, #283)

CP asks with `booking.list.request`: `platformId`, `customerId`, and optionally `statuses`, `limit` (1 to 50, default 10) and `cursor`. `BookingList` answers one page, ordered by `checkIn` (latest first), then `bookingId`.

- **Every shard is asked.** Bookings are sharded by branch, so one customer's can be on all shards. Each shard gives its next `limit + 1` bookings, and the first `limit` of all of them are the page. The status is therefore always the current one, and bookings from before this feature are listed too.
- **The shards are asked one after another**, so each shard adds its time. A stuck shard gives up after at most 3 s (1 s for a connection, 2 s for the answer). With two shards, only a slow first one and a stuck second one can pass CP's 5 s; CP asks again, which is safe for a read. More shards would have to be asked at the same time.
- **`customer_booking_index` is not used.** It would be a copy of every status in the directory, to be updated after each change. That pays off with many shards, not with two.
- **The cursor** holds the last check-in day and booking ID, and belongs to one platform, customer and status filter. `limit` may change between pages. The two values never change, so pages do not repeat or skip a booking, also when a new one arrives. With a status filter, a booking whose status changes between two pages can enter or leave the list.
- **Ordering by ID uses the text form.** PostgreSQL orders a `uuid` by its bytes; Java's `UUID.compareTo` is signed and would skip bookings.

| Answer | When |
|---|---|
| `items` and `nextCursor` | `nextCursor` is null on the last page. An unknown customer gets an empty list |
| `TEMPORARILY_UNAVAILABLE` | A shard does not answer, every order thread is busy, or the service is stopping. Never a list without the bookings of that shard |
| `VALIDATION_ERROR` | A missing or wrong field, an unknown status, or a cursor of another list |

Shown by `BookingListTest` and `QuoteKafkaTest.aCustomerListsTheirBookingsFromBothShards`.

## Release of an unused hold (PP-10, #147)

CP sends `booking.quote.release.request` when the customer abandons a quote or CP closes an order that cannot be paid. `HoldRelease` frees the rooms before the ten minutes are over. A declined payment alone releases nothing: CP does not send PP-10 for it.

| Quote | What happens | Reply |
|---|---|---|
| Held, before `expiresAt` | Its nights are freed and `reasonCode` is stored as `release_reason` | `RELEASED` |
| Held, at or after `expiresAt` | It expires here and its nights are freed, as the expiry job would do | `EXPIRED` |
| Released, expired or converted | Nothing changes, so a resend is safe and a booking stays | Its state |
| Unknown, or another customer or `quoteRequestId` | Nothing changes | `QUOTE_NOT_FOUND`, final |

- **One lock.** PP-04, PP-10 and the expiry job lock the quote first and then its nights (`HoldExpiry`). Only the one that moves the quote off `HELD` changes the nights.
- **CP sends no `platformId`,** so the customer and `quoteRequestId` must match the quote.
- **`reasonCode`** is `CUSTOMER_ABANDONED`, `ORDER_CLOSED_NO_PAYMENT` or `ADMIN_ABORTED`; anything else is `VALIDATION_ERROR`. The first reason stays.
- **A technical failure** is `TEMPORARILY_UNAVAILABLE`, and a resend is safe. If CP gives up, the expiry job still frees the rooms.
- **Runs on `orderPool`,** because `quotePool` can be full of quotes that wait for CP.

Shown by `HoldReleaseTest` (every state, the races) and `QuoteKafkaTest` (a payment after a release, 20 payments and releases at the same time).

## Run and test

```bash
cd Project/Backend
./mvnw -pl services/booking-service -am verify                    # Testcontainers: PostgreSQL (2 shards + directory) and Kafka; needs Docker
docker compose -f services/booking-service/compose.yaml up -d --build # 2 shard DBs, 1 directory DB, local Kafka, booking-service
curl -s localhost:8084/actuator/health                      # status UP (details need authorisation)
```

`RoomEventsKafkaTest` is the whole path: an event in the Room Service's shape through a real Kafka, the listener and the projector into the directory and the shard, and an older event changing nothing.

### Messages that were set aside

```bash
# what failed, newest first (directory database)
psql -d booking_directory -c "SELECT failure_id, failed_at, topic, record_key, error FROM room_event_failure ORDER BY failure_id DESC"
```

The table also keeps CP's answers to money returns; `topic` tells them apart. After the cause is fixed, apply a message again by sending its `payload` to that topic with the same key. An older room version or a second final answer changes nothing. Delete the row afterwards.

### Add a shard

Every copy must have the new settings before the first branch is placed on the new shard. A copy that has them gives the next new branch to the new shard at once, because it has the fewest branches. So do not restart the copies one by one:

1. Create the empty database. Booking creates the tables when it starts.
2. Stop every Booking copy. Room events wait in Kafka. CP's requests get no answer until the copies run again, so choose a quiet moment.
3. Add the shard with a new `id` under `booking.databases.shards` in `application.yml`, add its URL variable to the Compose file, and build a new image for every copy. A variable such as `BOOKING_SHARD_3_URL` alone does nothing. Never change the `id` of a shard that is in use, and never remove such a shard.
4. Start every copy with the new image and check `/actuator/health`. It checks only the shards a copy knows, so a copy with the old settings is `UP` too: check which image each copy runs.

If one copy is started with the old settings by mistake, stop it at once and start it with the new ones. Until then, this copy:

- answers `TEMPORARILY_UNAVAILABLE` for rooms on the new shard;
- holds back the later room events of a partition that has an event for the new shard;
- **shows booking lists without the bookings of the new shard, and without an error;**
- skips CP's money-return results for the new shard. They come again only when Booking repeats its request.

Branches that already have a shard stay where they are.

### Restore a lost directory

**Never start Booking with an empty directory while the shards hold bookings.** The room events cannot repair it:

- Kafka remembers what the group `rs.pp.booking.room-events` has read, so a restart does not read the old events again. Rooms stay unknown until they change.
- Each branch in a new event would get the shard with the fewest branches, which may not be the one with its bookings. The same room could then be sold twice.
- The places of quotes and bookings (`booking_locator`) and the claims of commands (`command_dispatch`) are not in the events. Paid orders would be refused with `QUOTE_NOT_FOUND`.

1. Stop every Booking copy.
2. Restore `booking_directory` from the newest backup. The project has no backup job yet, so make one with `pg_dump` before any risky work.
3. If the backup is older than the last change, first add what is missing from the shards: `branch_shard_map` and `room_locator` from `room_snapshot`, `booking_locator` from `booking_quote` and `booking`, and `command_dispatch` (state `BOUND`) from `booking_quote` for PP-08 and `order_decision` for PP-04. Without its `room_locator` row, a newer room is answered with `ROOM_NOT_FOUND`. Without its `command_dispatch` row, a decided order is answered with `UNKNOWN` in PP-06b until CP sends PP-04 again. Requests that the directory refused itself have no row on a shard and cannot be added. There is no script for this yet.
4. Start Booking and check `/actuator/health`.

## Known limits

- **Room history depends on Kafka retention.** With empty shards and an empty directory, Booking fills both from `pp.room.events`, keyed by `roomId`. A group that has already read the topic must first be set back to the start while every copy is stopped. Compaction keeps the latest value per key. Enabling it cannot restore records Kafka already deleted.

### Existing PostgreSQL volume

`Project/Infra/postgres/init-databases.sql` runs only on a fresh volume. Keep the existing volume. From `Project/Infra`, with the Compose `postgres` service running, connect to the maintenance database and create only missing Booking databases. This is safe to rerun.

```bash
docker compose exec -T postgres sh -c 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres' <<'SQL'
SELECT format('CREATE DATABASE %I', name)
FROM (VALUES ('booking_directory'), ('booking_shard_1'), ('booking_shard_2')) AS required(name)
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = name)
\gexec
SQL
```

### Existing room topic

The local `compose.yaml` creates a compacted topic on a fresh broker. Kafka's `--create --if-not-exists` leaves existing settings unchanged. For an existing topic on Machine 4, the authorized broker operator should set `BROKER` to the bootstrap address and `ADMIN_CONFIG` to the path of the operator's Kafka client properties file. Run the following with Kafka CLI tools on PATH and confirm the output includes `cleanup.policy=compact`.

```bash
kafka-configs.sh --bootstrap-server "$BROKER" --command-config "$ADMIN_CONFIG" \
  --entity-type topics --entity-name pp.room.events --alter --add-config cleanup.policy=compact
kafka-configs.sh --bootstrap-server "$BROKER" --command-config "$ADMIN_CONFIG" \
  --entity-type topics --entity-name pp.room.events --describe
```
