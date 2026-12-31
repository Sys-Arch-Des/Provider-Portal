# RoomScanner API Contract — Provider Portal 

For joint review of M1-07 and M1-08, use the Milestone 1 joint review proposal (`milestone-1/integration-contract.md`) for the proposed shared operation schemas, fixtures, and decisions.

| Version | Date | PP owner | CP owner | Status |
|---|---|---|---|---|
| v0.5 | 2026-12-04 | Team 13 (PP) | Team 14 (CP) | PP counterpart of CP v0.5; shared wire proposal pending joint approval |

This contract defines the **Provider Portal (PP)** side of the RoomScanner API. It is the PP companion to `RoomScanner API Contract — Customer Portal (Cross-Team Alignment v0.5)`. It describes (1) the Kafka requests PP answers for CP, (2) the Kafka requests and commands PP sends to CP, (3) the events PP publishes, and (4) how PP stores and routes each exchange.

It follows the Provider Portal SRS v1.0, the Customer Portal SRS v1.0, Common Requirements v1.0, CP contract v0.5 and the squad's final data model (`Documents/diagrams/merged/merged.drawio`). Operation IDs, topics, message types and payload names match CP v0.5. Where PP asks for a change, it is listed in §10 and marked **PP request**. The two documents must be approved together.

> **Baseline vs bonus.** The M1 booking baseline is quote → verified successful pay-now → PP reservation. Escrow (authorize, capture, hold, release, payout) is a separate path, enabled only for a provider and merchant account whose capabilities are verified. PP supports both: the reservation, approval and cancellation decisions are the same, and only the money operations PP asks CP to run differ.

> **Scope.** PP feature 2.9 (paid PMS subscription and the shared cross-squad PMS) is out of scope for this squad since 3 Dec 2026. No operation in this contract involves the PMS (§9, D16).

## 1. Conventions

### 1.1 Boundaries

- CP reaches PP only through Kafka. The PP frontend reaches PP only through the PP API Gateway; that REST API is internal to PP and is not part of this contract.
- PP owns provider accounts, branches, rooms, availability, quote holds, order decisions, reservations, receptionist decisions, and the **decision** to move money for an accepted booking. CP owns customers, membership, events and favourites, reviews and rating statistics, the merchant accounts, and the **execution** of every PSP operation.
- **PP decides, CP executes.** PP never calls VNPAY or PayPal. For an accepted booking, PP asks CP to run a payment operation (PP-09), and CP reports the verified result (CP-05).
- Each PP microservice owns its database (BE-U03). Services talk to each other only through Kafka (BE-U02). IDs that cross a service or portal boundary are opaque references, never foreign keys.

### 1.2 Kafka envelope

All messages are UTF-8 JSON. Dates are `YYYY-MM-DD` in the property's local calendar; timestamps are UTC ISO 8601. IDs are opaque strings. Fields are required unless marked `?`; a nullable field is present with `null`.

| Field | Type | Rule |
|---|---|---|
| `messageId` | string | One published message. An intentional resend gets a new ID; broker redelivery keeps the original. |
| `correlationId` | string | One logical request, constant across resends. The reply copies it. Events without request/reply correlation omit it. |
| `type` | string | Exact operation type from §2. |
| `timestamp` | timestamp | When this message was published. |
| `attempt` | integer | Starts at 1, +1 per intentional resend. Replies echo it. Events omit it. |
| `payload` | object | Request or event data. A reply is `{ "data": {…} }` or `{ "error": Error }`. |

`Error` is `code: string`, `message: string`, `retryable: boolean`. Common codes: `VALIDATION_ERROR` (final), `FORBIDDEN` (final), `UNSUPPORTED_MESSAGE_TYPE` (final), `IDEMPOTENCY_CONFLICT` (final), `TEMPORARILY_UNAVAILABLE` (retryable).

### 1.3 Retries (D1) and security (D2)

- **Retries:** first send plus up to three resends, five seconds per attempt, with the same `correlationId` and business IDs. Accept the first definitive reply for any attempt and ignore later duplicates.
- **A timed-out write is `UNKNOWN`,** never a rejection. It never justifies a second order, a second capture, a refund or a void. PP-04 is reconciled with the same command or with PP-06b.
- **Security:** PP and CP use separate broker identities with least-privilege ACLs per topic and direction, over TLS. PP trusts CP's broker identity for CP-owned assertions (customer identity, membership, `paymentStatus=SUCCEEDED`) and checks them against its own records. Kafka payloads never carry passwords, tokens, passport numbers, card data, bank details or PSP secrets.

### 1.4 Shared values

| Type | Values / structure |
|---|---|
| `ProviderCategory` | `RESORT`, `HOTEL`, `MOTEL_HOSTEL`, `HOMESTAY` |
| `RoomType` | `BUNK_BED`, `SINGLE_TWIN_BED`, `DOUBLE_BED` |
| `Amenity` | `FREE_WIFI`, `PRIVATE_BATHROOM`, `AIR_CONDITIONING`, `DISABLED_FACILITIES`, `KITCHEN`, `WASHING_MACHINE`, `PETS_ALLOWED` |
| `Membership` | `STANDARD`, `PREMIUM` |
| `Money` | `{ "amount": integer, "currency": string }`; minor units (BIGINT on both sides), ISO 4217. |
| `PaymentProvider` | `VNPAY`, `PAYPAL` |
| `OrderDecision` | `ACCEPTED`, `REJECTED`, `UNKNOWN`. `UNKNOWN` is a lookup result only; PP never stores it. |
| `ReservationStatus` | `PENDING`, `APPROVED`, `CANCELLED_BY_CUSTOMER`, `CANCELLED_BY_PROVIDER`, `COMPLETED`. A rejected order is an `OrderDecision`, not a reservation status (§10, R3). |
| `HoldStatus` | `HELD`, `CONVERTED`, `EXPIRED`, `RELEASED` |
| `PaymentTransactionStatus` | CP's values, mirrored by PP as received: `SUCCEEDED`, `REFUND_PENDING`, `REFUNDED`, `REFUND_FAILED`, `VOID_PENDING`, `VOIDED`, `UNKNOWN_REQUIRES_RECONCILIATION` (and CP's earlier states, which PP never sees on an accepted booking). |
| `PaymentOperation` | `VOID`, `REFUND`, `RETURN_PAYOUT`, `RELEASE`, `PAYOUT`, `QUERY` — same meanings as CP v0.5 §8.8. |
| `PaymentOperationStatus` | `PENDING`, `SUCCEEDED`, `FAILED`, `UNSUPPORTED`, `UNKNOWN_REQUIRES_RECONCILIATION` |
| `ReviewEligibilityStatus` | `ELIGIBLE`, `NOT_ELIGIBLE` |
| `PageInput` | `cursor?: string`, `limit?: integer` (default 10, max 50). Replies return `nextCursor: string|null`, `null` on the last page. Cursors are opaque and valid only for the same filters and order. |

**Identifier mapping.** Wire `platformId` is the originating platform (CP's own code, for example `platform-14`); PP stores it as `platform_code`. Wire `reservationVersion` is PP's `booking.version`. Wire `bookingId`, `quoteId`, `branchId`, `providerId`, `roomId` are PP IDs; `orderId`, `customerId`, `cpPaymentId`, `favoriteId` are CP IDs.

## 2. Operation index

Same IDs, topics and types as CP v0.5 §3. The "PP service" column shows which PP microservice answers or sends.

| ID | Operation | First message | Topic · type | Reply / event | PP service |
|---|---|---|---|---|---|
| PP-01 | Search providers | CP → PP | `rs.pp.search.request` · `provider.search.request` | `rs.pp.search.response` · `provider.search.response` | Search |
| PP-02 | List a provider's available rooms | CP → PP | `rs.pp.rooms.request` · `room.list.request` | `rs.pp.rooms.response` · `room.list.response` | Search |
| PP-03 | Get room details | CP → PP | `rs.pp.rooms.request` · `room.get.request` | `rs.pp.rooms.response` · `room.get.response` | Search |
| PP-08 | Quote and hold inventory | CP → PP | `rs.pp.booking.request` · `booking.quote.request` | `rs.pp.booking.response` · `booking.quote.response` | Booking |
| PP-10 | Release an unused quote hold | CP → PP | `rs.pp.booking.request` · `booking.quote.release.request` | `rs.pp.booking.response` · `booking.quote.release.response` | Booking |
| PP-04 | Create reservation after verified payment | CP → PP | `rs.pp.booking.request` · `booking.create.request` | `rs.pp.booking.response` · `booking.create.response` | Booking |
| PP-05 | Cancel a booking (customer) | CP → PP | `rs.pp.booking.request` · `booking.cancel.request` | `rs.pp.booking.response` · `booking.cancel.response` | Booking |
| PP-06a | List a customer's bookings | CP → PP | `rs.pp.booking.request` · `booking.list.request` | `rs.pp.booking.response` · `booking.list.response` | Booking |
| PP-06b | Look up an order decision | CP → PP | `rs.pp.booking.request` · `booking.lookup.request` | `rs.pp.booking.response` · `booking.lookup.response` | Booking |
| PP-07a | Event-city provider suggestions | CP → PP | `rs.cp.event.favorite.request` · `event.suggestions.request` | `rs.cp.event.favorite.response` · `event.suggestions.response` | Event (asks Search) |
| PP-09 | Payment operation for an accepted booking | PP → CP | `rs.cp.payment.command.request` · `payment.operation.request` | `rs.pp.payment.command.response` · `payment.operation.acknowledged` | Booking |
| CP-01 | Booking outcome snapshot | PP → CP | `rs.pp.booking.outcome` · `booking.outcome.changed` | — | Booking |
| CP-02 | Provider rating statistics | PP → CP | `rs.cp.rating.request` · `rating.stats.request` | `rs.cp.rating.response` · `rating.stats.response` | Rating |
| CP-03 | Provider review list | PP → CP | `rs.cp.rating.request` · `review.list.request` | `rs.cp.rating.response` · `review.list.response` | Rating |
| CP-04 | Customer membership | PP → CP | `rs.cp.customer.request` · `membership.get.request` | `rs.cp.customer.response` · `membership.get.response` | Booking |
| CP-05 | Final PSP operation result | CP → PP | `rs.pp.payment.command.result` · `payment.operation.result` | — | Booking |

**Kafka keys.** Booking requests: `orderId`, or `quoteId` for PP-08/PP-10, or `bookingId` for PP-05. `rs.pp.booking.outcome`: `bookingId`. Payment command topics: `operationId`. Search and event topics: `correlationId`. Keys keep the messages of one order or booking in order.

**PP-internal request/reply.** Not used by CP; listed here so Booking and Discount use the same names. `PP-DISCOUNT-QUOTE`, Booking → Discount: `pp.discount.request` · `discount.quote.request` → `pp.discount.response` · `discount.quote.response`, key `roomId`, consumer group `rs.pp.discount`. Both topics were provisioned on Machine 4 on 16 Dec (one partition, one replica each); `pp` has Read and Write on both and CP is denied. The `rs.pp.discount` group is covered by the `rs.pp.` group grant. Team 14 maintains the provisioning script in `Customer-Portal/deploy/machine4` (D2). Request `{ roomId, providerId }`; reply `{ roomId, providerId, discountPackageId, discountPercent }`, with `null` and `0` when the room has no active package of that provider. Booking uses it in §4.3 step 3.

`PP-BOOKING-CHECK`, Room → Booking, asked before a room is archived: `pp.booking.check.request` · `booking.check.request` → `pp.booking.check.response` · `booking.check.response`, key `roomId`, consumer group `rs.pp.booking`. Request `{ roomId, sourceVersion }`; reply `{ roomId, sourceVersion, closed, activeBookings, activeHolds }`. `closed: true` means the room has no active booking or hold, and Booking takes no new quote for it. When Booking cannot check the room, for example because it has another version of it or a database is down, it replies with the error `TEMPORARILY_UNAVAILABLE`, and the room is not archived. Neither topic is provisioned on Machine 4 yet.

**PP-internal events.** Not used by CP. `pp.rating.events` · `provider.rating.updated`, Rating → Search (M2-64), key `providerId`, consumer group `rs.pp.search.rating-events`. Payload `{ providerId, overallRating: number|null, ratingCount, refreshedAt }`: the provider's overall average and count from CP-02, and when PP asked CP. `overallRating` is `null` when `ratingCount` is 0, never 0. The Rating Service asks CP-02 for every provider with a room once an hour (it learns the providers from `pp.room.events`, group `rs.pp.rating.room-events`) and publishes through its outbox each time a new answer replaces the cached one; a refusal or no reply publishes nothing, so Search keeps the last known rating. Search writes it to `search_provider_rating` in every country shard and keeps only the newest `refreshedAt`, so a repeated or older event changes nothing. Not on Machine 4 yet: requested from Team 14 (D2) with one partition and one replica, `cleanup.policy=compact` keyed by `providerId` (so a new Search group still reads every provider's newest rating, as for `pp.room.events`; an emptied Search database is filled again by the hourly refresh), Read and Write for `pp`, CP denied; the groups are covered by the `rs.pp.` group grant.

`pp.profile.events` · `provider.profile.updated`, Account → Search (M2-67), key `providerId`, consumer group `rs.pp.search.profile-events`. Payload `{ providerId, name, category: string|null, logoUrl: string|null, version }`: what customers see of a provider, never an email, phone number, address or password. `name` is the provider's `displayName`, or its `companyName` without one. `category` is `null` until the provider chooses one. `logoUrl` is a full address on the PP Gateway that needs no sign-in, so CP can load it as it is. `version` rises by one with every event of a provider, also after a change of country. The Account Service publishes through its outbox when an account is activated, when its name, category or logo is saved, and after a change of country; accounts that were active before M2-67 are published once by a scheduled job. Search writes the profile to `search_provider_profile` in every country shard and copies it to the provider's listings. It keeps only the highest `version`, so a repeated or older event changes nothing, and room and profile events can arrive in either order. Not on Machine 4 yet: it needs one partition and one replica, `cleanup.policy=compact` keyed by `providerId`, Read and Write for `pp`, CP denied (D2).

**Removed from PP v0.2.** `event.favorite.request` with `notifyFrom`, and PP-07b `event.suggestions.published`: CP now owns the schedule and asks PP when a favourite is due (PP-07a).

## 3. Search (PP-01, PP-02, PP-03)

Covers `PP-SEARCH-S01–S03`, `M01`, `M02`, `U01`, `U02`, `PP-ROOM-U02` and `CP-SEARCH-S01–S03`, `M01–M03`. PP answers from the Search read model: one shard per country, built from room, profile, inventory and rating events. A search reads only the shard of the requested country.

### 3.1 `SearchCriteria`

`country: string` (ISO 3166-1 alpha-2), `city: string` (agreed city identifier), `checkIn: date`, `checkOut: date`, `adults: integer`, `children?: integer` (default 0), `rooms?: integer` (default 1), `q?: string`, `roomTypes?: RoomType[]`, `categories?: ProviderCategory[]`, `amenities?: Amenity[]`. Rules: `checkOut > checkIn`, `adults ≥ 1`, `children ≥ 0`, `1 ≤ rooms ≤ adults + children`. Invalid criteria return final `VALIDATION_ERROR`.

**Guest matching** (per listing, every night of the stay): `availableQuantity ≥ rooms` and `rooms × capacity ≥ adults + children`. PP does not mix room types to fit one party.

**Matching semantics (D3).** Still open with CP (CP v0.5 §6, D5). PP's proposal: location and availability are mandatory; any value inside one filter group can match; every supplied group and the text must match the same eligible listing. Agree the expected fixtures first, including `Single Bed Free WiFi Homestay`. Until agreed, CP forwards filters unchanged and PP applies them once.

### 3.2 Replies

- **PP-01** `SearchCriteria & PageInput` → `items: ProviderSummary[]`, `nextCursor`. `ProviderSummary`: `providerId`, `name`, `logoUrl|null`, `city`, `country`, `category`, `roomTypes`, `amenities`, `availableQuantity`, `minPricePerNight: Money`, `overallRating: number|null`, `ratingCount`. Order: relevance, then `overallRating` descending, then `providerId`.
- **PP-02** `providerId`, `criteria: SearchCriteria` → `provider: ProviderSummary`, `rooms: RoomListing[]`. `RoomListing`: `roomId`, `branchId`, `name`, `roomType`, `capacity`, `availableQuantity`, `pricePerNight: Money` (base rate), `images: string[]`, `amenities`. Error `PROVIDER_NOT_FOUND`.
- **PP-03** `roomId`, `checkIn`, `checkOut` → `RoomListing` + `description`, `branchAddress`. `availableQuantity` is the smallest free quantity across the nights. A missing or archived room returns `ROOM_NOT_FOUND`; a live room without stock returns `availableQuantity: 0`.

Search is a projection. A night outside a room's availability window, or of a room that is not bookable, has availability 0. PP-08 and PP-04 always decide on Booking's own inventory. A timeout is never an empty result; CP returns `503` (CP v0.5 §6).

## 4. Booking and payment (Booking Service, 2.6)

Covers `PP-BOOK-S01`, `S02`, `U01`, `PP-MONEY-S01`, `M01–M03`, `U01`, `PP-DISCOUNT-S02` and `CP-BOOK-S01–S02`, `CP-MONEY-S01`, `M01–M03`, `U01–U04`.

### 4.1 Ownership and baseline

| Step | Owner | PP behaviour |
|---|---|---|
| Quote and hold | PP (PP-08) | Price with the customer's membership (CP-04) and the room's discount package; hold the rooms on every night until `expiresAt`. |
| Pay now | CP | CP verifies a successful PSP payment server-side. PP is not involved. |
| Reserve | PP (PP-04) | In one transaction on the branch's shard: hold → reservation, `PENDING` booking, payment mirror, `ACCEPTED` decision. A pending booking never expires (PP-BOOK-S02). |
| Approve | Receptionist (PP frontend) | Only the owning provider approves. Pay-now: no money moves. Escrow: PP sends one `RELEASE` (PP-09). |
| Cancel | Customer (PP-05) or receptionist | PP frees the rooms once and decides the return: `RETURN_PAYOUT` for the Medium pay-now path (PP-MONEY-M02), `REFUND` or `VOID` for escrow before release (D9a). |
| Complete | PP scheduler | After check-out the booking becomes `COMPLETED`. |
| Report | PP (CP-01) | One full snapshot per committed change, `reservationVersion` +1 each time. |

### 4.2 How PP routes and protects each command

- **Shard routing (BE-M07).** Booking data is sharded by `branch_id`. PP-08 finds the shard from `roomId` (`room_locator` → `branch_shard_map`). PP-04 and PP-10 find it from `quoteId` (`booking_locator`). PP-05 finds it from `bookingId`. PP-06a asks every shard for the customer's next page and merges them; PP-06b reads the command claim. CP never sees a shard.
- **Command claim.** Before any shard write, the Booking Directory claims each PP-08 and PP-04 once in `command_dispatch` by `(platformId, command type, quoteRequestId or orderId)`, together with the verified customer and the canonical request hash.
  - An identical resend gets the bound shard or the stored rejection.
  - A changed hash gets `IDEMPOTENCY_CONFLICT` before any branch is touched.
  - A directory outage returns `TEMPORARILY_UNAVAILABLE`, never a rejection.
- **Redundancy (PP-BOOK-U01).** Two Booking Service instances share the same shards and directory, so a resend that lands on the other instance gets the same answer. Separately, each shard and the directory has a hot standby.

### 4.3 PP-08 · Quote and hold inventory

Request (same as CP v0.5 §8.2):

```json
{
  "messageId": "m-q-1", "correlationId": "quote-qr-001", "type": "booking.quote.request",
  "timestamp": "2026-12-01T15:00:00Z", "attempt": 1,
  "payload": {
    "quoteRequestId": "qr-001", "customerId": "c-9", "platformId": "platform-14", "roomId": "r-3",
    "checkIn": "2027-01-10", "checkOut": "2027-01-12", "quantity": 1, "adults": 2, "children": 0
  }
}
```

PP behaviour:
1. Claim `(platformId, PP-08, quoteRequestId)`. The same body returns the stored quote, the same `expiresAt` and the same hold, even after the hold expired or became a booking. A different body returns `IDEMPOTENCY_CONFLICT`.
2. Resolve `roomId → branchId → shard`; check the room is active, bookable and inside its availability window; apply the guest rules of §3.1.
3. Ask CP for the membership (CP-04). The percentage applies to Premium only (PP-DISCOUNT-S01): `membership == PREMIUM && premiumUntil != null && premiumUntil.isAfter(quoteTime)`. A `STANDARD` customer, an expired Premium and a Premium with `premiumUntil: null` get no discount (Premium is a yearly subscription; a null expiry never means lifetime). Only for an eligible Premium customer does PP ask the Discount Service for the room's package (`PP-DISCOUNT-QUOTE`, §2), so a Discount Service outage never blocks a quote for anyone else. If CP-04 does not answer in time, or the discount lookup does not answer in time or answers with an error, PP-08 returns `TEMPORARILY_UNAVAILABLE`; PP never quotes the full price instead, so an eligible Premium customer is never charged without the discount (§8, rule 3). This `TEMPORARILY_UNAVAILABLE` is not stored under the step-1 claim: an identical resend runs steps 2–4 again, and a changed body still gets `IDEMPOTENCY_CONFLICT`. Within one PP-08 attempt CP-04 has 2 s and the discount lookup 1 s; each gets one attempt within its budget and no D1 resends, so PP-08 still answers within CP's 5 s (D1, D24). `quoteTime` is PP's clock when step 3 evaluates the CP-04 reply, not the envelope `timestamp`; a resend under step 1 returns the stored quote and does not re-evaluate membership.

   The discount is rounded **up** once, on the full subtotal, to the minor currency unit, in exact decimal arithmetic: `discountAmount = ceil(subtotalAmount × discountPercent / 100)` and `totalAmount = subtotalAmount − discountAmount`. The package in this example is 10 %: `13334` → `1334` → `12000`. CP pays the `totalAmount` PP-08 quotes.
4. In one transaction: lock the inventory nights `[checkIn, checkOut)`, add `held_quantity`, write one `quote_hold_night` per night and the quote (`HELD`). Two requests for the last unit cannot both succeed.

Reply:

```json
{
  "messageId": "m-q-2", "correlationId": "quote-qr-001", "type": "booking.quote.response",
  "timestamp": "2026-12-01T15:00:01Z", "attempt": 1,
  "payload": { "data": {
    "quoteId": "q-1", "quoteRequestId": "qr-001", "platformId": "platform-14",
    "providerId": "p-1", "branchId": "br-1", "roomId": "r-3",
    "checkIn": "2027-01-10", "checkOut": "2027-01-12", "quantity": 1, "adults": 2, "children": 0,
    "membership": "PREMIUM", "discountPackageId": "d-1",
    "subtotalAmount": { "amount": 13334, "currency": "USD" },
    "discountAmount": { "amount": 1334, "currency": "USD" },
    "totalAmount": { "amount": 12000, "currency": "USD" },
    "expiresAt": "2026-12-01T15:10:01Z", "inventoryHoldStatus": "HELD"
  } }
}
```

When no discount applies, `discountPackageId` is `null`, `discountAmount` is `0` and `totalAmount` equals `subtotalAmount`. `membership` is the tier PP priced with: `STANDARD` for a customer who is not an eligible Premium, and `PREMIUM` for an eligible Premium customer on a room with no active package (D22).

Rules: the hold and the price last until `expiresAt` (proposed 10 minutes, D5). PP's expiry job releases an expired hold once; CP never extends it. An accepted booking keeps the quoted amount even if prices or packages change later. One active hold per `(platformId, customerId, roomId, checkIn, checkOut)`: a new quote for the same stay releases the older hold first. Errors: `ROOM_NOT_FOUND`, `ROOM_NOT_AVAILABLE`, `QUANTITY_EXCEEDS_GUESTS`, `GUESTS_EXCEED_CAPACITY`, `CUSTOMER_NOT_FOUND`, `IDEMPOTENCY_CONFLICT`, `TEMPORARILY_UNAVAILABLE`.

### 4.4 PP-10 · Release an unused quote hold

Request: `quoteId`, `quoteRequestId`, `customerId`, `reasonCode` (`CUSTOMER_ABANDONED`, `ORDER_CLOSED_NO_PAYMENT`, `ADMIN_ABORTED`), `idempotencyKey`. Reply data: `quoteId`, `holdStatus: HELD|CONVERTED|EXPIRED|RELEASED`.

PP-04, PP-10 and the expiry job each lock the quote first, then its nights; only the one that moves the quote off `HELD` changes inventory. A quote already `CONVERTED` keeps its booking untouched; an `EXPIRED` quote stays expired. A resend returns the same state. Error: `QUOTE_NOT_FOUND`. CP sends PP-10 only after explicit abandonment or a definitively closed order (CP v0.5 §8.9); a failed payment attempt alone does not release the hold.

### 4.5 PP-04 · Create reservation after verified payment

Request: exactly the shape of CP v0.5 §8.5, with `captureReference` and the payment fields at the top level:

```json
{
  "messageId": "m-book-1", "correlationId": "order-o-1", "type": "booking.create.request",
  "timestamp": "2026-12-01T15:03:00Z", "attempt": 1,
  "payload": {
    "orderId": "o-1", "quoteId": "q-1", "quoteRequestId": "qr-001",
    "customerId": "c-9", "customerName": "Example Customer", "customerEmail": "customer@example.com",
    "platformId": "platform-14", "providerId": "p-1", "branchId": "br-1", "roomId": "r-3",
    "membership": "PREMIUM", "checkIn": "2027-01-10", "checkOut": "2027-01-12",
    "quantity": 1, "adults": 2, "children": 0,
    "totalAmount": { "amount": 12000, "currency": "USD" },
    "paymentProvider": "PAYPAL", "cpPaymentId": "pay-1", "paymentStatus": "SUCCEEDED",
    "captureReference": "PAYPAL-CAPTURE-ID-1", "merchantReference": "o-1",
    "baseAmount": { "amount": 12000, "currency": "USD" },
    "gatewayAmount": { "amount": 12000, "currency": "USD" },
    "fxQuoteId": null, "fxRate": null, "paidAt": "2026-12-01T15:03:00Z",
    "idempotencyKey": "booking-o-1-v1"
  }
}
```

`customerName` and `customerEmail` are shown to the receptionist; `customerName` may be null if CP has no display name.

PP behaviour:
1. Claim `(platformId, PP-04, orderId)`. A replay returns the stored decision, **before** quote expiry or stock is evaluated, so a retried acceptance stays accepted after the quote expires.
2. Check the quote binding: same customer, platform, room, branch, provider, dates, guests, quantity and membership; `totalAmount` and `baseAmount` equal the quote's total; `paymentStatus=SUCCEEDED`. PP does not call the PSP.
3. **Quote still held:** in one transaction on the shard, move the quote's nights from held to reserved, write the `PENDING` booking (`reservationVersion` 1, with the property timezone), the payment mirror (`cpPaymentId`, provider, base and gateway amounts, `captureReference`) and the `ACCEPTED` decision, and mark the quote `CONVERTED`.
4. **Quote expired:** re-check the nights. Free: same as step 3. Not free: store `REJECTED` with `QUOTE_EXPIRED`. No booking and no payment row are created.

Accepted reply:

```json
{
  "messageId": "m-book-2", "correlationId": "order-o-1", "type": "booking.create.response",
  "timestamp": "2026-12-01T15:03:01Z", "attempt": 1,
  "payload": { "data": {
    "orderId": "o-1", "orderDecision": "ACCEPTED", "bookingId": "b-1",
    "platformId": "platform-14", "providerId": "p-1", "branchId": "br-1",
    "bookingStatus": "PENDING", "reservationVersion": 1,
    "checkIn": "2027-01-10", "checkOut": "2027-01-12",
    "reviewEligibleFrom": null, "reviewEligibilityStatus": "NOT_ELIGIBLE",
    "propertyTimeZone": "Asia/Ho_Chi_Minh",
    "payment": {
      "paymentProvider": "PAYPAL", "cpPaymentId": "pay-1", "status": "SUCCEEDED",
      "captureReference": "PAYPAL-CAPTURE-ID-1", "releaseReference": null, "refundReference": null,
      "returnPayoutReference": null, "returnPayoutStatus": "NOT_REQUIRED", "payoutReference": null
    },
    "error": null
  } }
}
```

Definitive rejection. A business rejection of an identified order is a stored decision, returned as `data`:

```json
{ "messageId": "m-book-3", "correlationId": "order-o-1", "type": "booking.create.response",
  "timestamp": "2026-12-01T15:23:01Z", "attempt": 1,
  "payload": { "data": {
    "orderId": "o-1", "orderDecision": "REJECTED", "bookingId": null,
    "error": { "code": "QUOTE_EXPIRED", "message": "The hold expired and the rooms are no longer available.", "retryable": false }
  } } }
```

Rejection codes stored as decisions: `QUOTE_NOT_FOUND`, `QUOTE_EXPIRED`, `QUOTE_MISMATCH`, `QUOTE_ALREADY_USED`, `PAYMENT_MISMATCH`, `CAPTURE_ALREADY_USED`, `ROOM_NOT_FOUND`. Envelope errors (`VALIDATION_ERROR` for a message that cannot be identified, `IDEMPOTENCY_CONFLICT`, `TEMPORARILY_UNAVAILABLE`) are not decisions. CP treats them as defined in CP v0.5 §8.

### 4.6 Paid order rejected before a reservation

When PP rejects PP-04, there is no booking and PP stores no payment. CP confirms the `REJECTED` decision from the PP-04 reply or PP-06b and returns the money through the original merchant exactly once (CP v0.5 §8.6). PP-09 is never used, because it requires a `bookingId`. A timeout or `UNKNOWN` is reconciliation only.

`CAPTURE_ALREADY_USED` is checked per booking shard. Across shards, CP's payment ledger guarantees that one successful attempt (`cpPaymentId`, `captureReference`) is bound to at most one order.

### 4.7 PP-05 · Cancel a booking (customer)

Request: `cancellationId`, `platformId`, `bookingId`, `customerId`, `reason?`. `(platformId, cancellationId)` is the idempotency key; a different body under the same key returns `IDEMPOTENCY_CONFLICT`.

PP checks ownership and cancellability (D18), sets `CANCELLED_BY_CUSTOMER`, frees the reserved nights once, and decides the money operation:

| Payment path | Booking state when cancelled | PP-09 operation |
|---|---|---|
| Pay-now (M1 baseline, Medium) | Any cancellable state | `RETURN_PAYOUT` from the provider side to the customer (PP-MONEY-M02); not a refund of the original capture |
| Escrow (bonus) | Funds still held | `REFUND` of the original capture (or `VOID` if only authorized) |
| Escrow (bonus) | Funds already released | Per the agreed after-release policy (D18) |

Reply data: `bookingId`, `reservationVersion`, `bookingStatus`, `payment` (mirror; the return is `PENDING` until CP-05). A cancellation never itself means the money was returned. A receptionist cancellation follows the same rules and ends as `CANCELLED_BY_PROVIDER`. Errors: `BOOKING_NOT_FOUND`, `NOT_BOOKING_OWNER`, `BOOKING_NOT_CANCELLABLE`, `IDEMPOTENCY_CONFLICT`.

### 4.8 PP-06a and PP-06b

- **PP-06a** `booking.list.request`: `platformId`, `customerId`, `statuses?: ReservationStatus[]`, `PageInput` → `items: BookingSummary[]`, `nextCursor`. Only that customer's bookings, across all branches, ordered by `checkIn` descending, then `bookingId`, so pages never repeat or skip. PP asks every shard and merges the answers, so each status is the current one. With a `statuses` filter, a booking whose status changes between two pages can enter or leave the list. An unknown customer gets an empty list. Never used to recover an order decision.
- **PP-06b** `booking.lookup.request`: `platformId`, `customerId`, `orderId` → `orderId`, `orderDecision`, `bookingId|null`, `booking: BookingSummary|null`, `error: Error|null`.

| `orderDecision` | `booking` | `error` | Meaning for CP |
|---|---|---|---|
| `ACCEPTED` | Current snapshot | null | Adopt it if `reservationVersion` is newer; never capture or refund again. |
| `REJECTED` | null | The stored final error | CP may compensate once (§4.6). |
| `UNKNOWN` | null | null | No decision visible yet. Resend the same PP-04 or retry later; never compensate. |

The lookup is limited to the given platform and customer; another customer always gets `UNKNOWN`. Right after a decision commits, the directory may lag for a moment, so PP-06b can briefly return `UNKNOWN`. A resend of the same PP-04 still reaches the right shard through `quoteId` and returns the stored decision.

`BookingSummary`: `bookingId`, `orderId`, `platformId`, `providerId`, `providerName`, `branchId`, `branchAddress`, `roomId`, `roomName`, `checkIn`, `checkOut`, `quantity`, `adults`, `children`, `reservationVersion`, `bookingStatus`, `totalAmount`, `payment` (as in §4.5), `reviewEligibleFrom: timestamp|null`, `reviewEligibilityStatus`, `propertyTimeZone`.

**Review eligibility (D11, D12).** `ELIGIBLE` only for an `APPROVED` or `COMPLETED` stay; pending, cancelled and rejected bookings are `NOT_ELIGIBLE`. `reviewEligibleFrom` is the start of the first stay day in the property timezone stored with the booking, so a later branch change cannot move it. CP compares it with the current time and owns the booking groups.

### 4.9 PP-09 and CP-05 · PP decides, CP executes

PP sends PP-09 only for an accepted booking, after committing the change that needs money to move. The command is written to the Booking outbox in the same transaction. Payload, as in CP v0.5 §8.8:

```json
{
  "messageId": "m-op-1", "correlationId": "corr-op-1", "type": "payment.operation.request",
  "timestamp": "2026-12-02T10:00:00Z", "attempt": 1,
  "payload": {
    "operationId": "op-return-1", "idempotencyKey": "pp-booking-b-1-return-v1",
    "orderId": "o-1", "bookingId": "b-1", "cpPaymentId": "pay-1", "paymentProvider": "PAYPAL",
    "operation": "RETURN_PAYOUT",
    "sourceAccountOwner": "PP_PROVIDER_ACCOUNT", "sourceAccountReference": "provider-account-ref-1",
    "recipientReference": "customer-recipient-ref-1",
    "originalCaptureReference": "PAYPAL-CAPTURE-ID-1",
    "amount": { "amount": 12000, "currency": "USD" }, "reasonCode": "PROVIDER_CANCELLED"
  }
}
```

- `operationId` and `idempotencyKey` stay the same on every resend. PP stores `amount`, `reasonCode` and a hash of the payload with the operation. CP refuses the same key with a changed payload (`IDEMPOTENCY_CONFLICT`).
- `reasonCode`: `PROVIDER_APPROVED` (escrow release), `CUSTOMER_CANCELLED`, `PROVIDER_CANCELLED`.
- `sourceAccountReference` and `recipientReference` are opaque references, never bank details. Who provides them is open; see §10, R4.
- **Acknowledgement** (`payment.operation.acknowledged`): `PENDING` and `UNKNOWN_REQUIRES_RECONCILIATION` are not final; PP keeps the return pending.
- **CP-05** (`payment.operation.result`, keyed by `operationId`): PP deduplicates by `operationId` and updates the payment mirror. `REFUND`, `RETURN_PAYOUT`, `RELEASE` and `PAYOUT` keep separate references. PP raises `reservationVersion` and publishes a new CP-01 snapshot in the same transaction. `FAILED` keeps CP's `failureCode` (PP-MONEY-M03). `UNSUPPORTED` leaves the booking cancelled with the return shown as unsupported.
- PP resends a PP-09 left `PENDING` or `UNKNOWN_REQUIRES_RECONCILIATION` with the same key. It never creates a second operation for the same move.

### 4.10 CP-01 · Booking outcome snapshot

PP publishes `booking.outcome.changed` after committing each booking or payment change after the PP-04 reply, through the transactional outbox, keyed by `bookingId`. Payload (as in CP v0.5 §8.11): `bookingId`, `orderId`, `customerId`, `platformId`, `providerId`, `branchId`, `reservationVersion`, `status`, `reviewEligibleFrom`, `reviewEligibilityStatus`, `propertyTimeZone`, `payment` (as in §4.5), `updatedAt`.

**Versions.** `reservationVersion` goes up by 1 on every snapshot PP sends, including payment-only changes where the status stays the same, for example `CANCELLED_BY_CUSTOMER` with the return moving from `PENDING` to `SUCCEEDED`. There is no separate payment version. CP applies only a snapshot newer than the last one it stored, whether it arrived as a reply or an event.

### 4.11 Status rules

| From | Event | `status` | Money (pay-now) | Money (escrow) | Version |
|---|---|---|---|---|---|
| — | PP-04 accepted | `PENDING` | payment `SUCCEEDED` | payment held | 1 |
| `PENDING` | Receptionist approves | `APPROVED` | — | `RELEASE` requested | +1 |
| `APPROVED` | CP-05 release result | `APPROVED` | — | released or failed | +1 |
| `PENDING`/`APPROVED` | Customer or receptionist cancels | `CANCELLED_BY_*` | `RETURN_PAYOUT` requested | `REFUND`/`VOID` requested | +1 |
| Cancelled | CP-05 return result | unchanged | return succeeded / failed / unsupported | refund succeeded / failed | +1 |
| `APPROVED` | After check-out | `COMPLETED` | — | — | +1 |

Approve and cancel are serialized per booking, so a concurrent approve and cancel cannot both succeed.

## 5. Regional-event suggestions (PP-07a, Event Service, 2.10)

Covers `PP-EVENT-S01`, `S02`, `M01`, `U01`, `U02` and `CP-EVENT-M02`, `U01–U03`. CP owns events, favourites, the schedule and recipient eligibility (CP v0.5 §7, D6/D13). PP does not keep schedules or decide Premium eligibility. When a favourite is due, CP asks PP for suggestions; PP answers on the CP-created reply topic (PP-EVENT-U01).

Request `event.suggestions.request`: `favoriteId`, `eventId`, `eventName`, `city`, `country`, `startsAt`, `endsAt`, `searchLink`. No recipient identity and no `notifyFrom`.

Reply `event.suggestions.response` (same `correlationId`): `favoriteId`, `eventId`, `eventName`, `city`, `country`, `startsAt`, `endsAt`, `searchLink`, `providers: EventProvider[]` (0–2). `EventProvider`: `providerId`, `name`, `category`, `logoUrl|null`, `pricePerNight: Money`, `overallRating: number|null`.

```json
{ "messageId": "m-ev-2", "correlationId": "fav-f-1", "type": "event.suggestions.response",
  "timestamp": "2027-01-20T01:00:01Z", "attempt": 1,
  "payload": { "data": {
    "favoriteId": "f-1", "eventId": "e-1", "eventName": "Example City Festival", "city": "hcmc", "country": "VN",
    "startsAt": "2027-03-20T01:00:00Z", "endsAt": "2027-03-21T15:00:00Z", "searchLink": "/search?country=VN&city=hcmc",
    "providers": [
      { "providerId": "p-1", "name": "Example Hotel", "category": "HOTEL", "logoUrl": "https://example.com/p-1.webp",
        "pricePerNight": { "amount": 8500, "currency": "USD" }, "overallRating": 4.6 },
      { "providerId": "p-2", "name": "Example Homestay", "category": "HOMESTAY", "logoUrl": null,
        "pricePerNight": { "amount": 7000, "currency": "USD" }, "overallRating": 4.4 }
    ]
  } } }
```

PP rules:
- The two highest-rated **distinct** providers in the event city, ties broken by `providerId`.
- Each must have at least one active, bookable room with free quantity on the event's start date (proposed; D13).
- Fewer than two qualify: PP returns those that do, or `[]`.
- PP keeps each request and its reply (`event_request`, `event_message`), so a resend with the same `correlationId` and `favoriteId` returns the same suggestions.
- An event that has already ended returns final `EVENT_ENDED`.

## 6. Customer Portal data PP requests (CP-02, CP-03, CP-04)

- **CP-02** `rating.stats.request`: `platformId`, `providerId`, `metrics` (`OVERALL`, `SERVICE`, `FRIENDLINESS`, `ROOM`). PP displays CP's figures and never recalculates them. Zero ratings: `count: 0`, `average: null`. Preset percentages use CP's denominator (D8). PP caches the reply in `provider_rating_cache` with an expiry, and asks again after it (PP-RATING-U01/U02).
- **CP-03** `review.list.request`: `platformId`, `providerId`, `PageInput` → active reviews only, with a CP-approved display name.
- **CP-04** `membership.get.request`: `customerId` → `customerId`, `membership`, `premiumUntil|null`, evaluated now. PP uses it once per quote and does not cache it beyond the quote. `CUSTOMER_NOT_FOUND` becomes PP-08's `CUSTOMER_NOT_FOUND`; a timeout becomes `TEMPORARILY_UNAVAILABLE`.

## 7. PP data ownership and persistence

Each PP service owns its databases (BE-U03). The final model is `Documents/diagrams/merged/merged.drawio`.

| PP service | Databases | Tables behind this contract |
|---|---|---|
| Search (2.5) | Search DB × N, one shard per country | `search_listing`, `search_availability`, `search_provider_rating` |
| Booking (2.6) | Booking DB × N, sharded by `branch_id`, hot standby per shard | `booking_quote`, `quote_hold_night`, `room_inventory_day`, `room_snapshot`, `order_decision`, `booking`, `payment` (mirror of CP's), `payment_operation` (PP-09 requests), `booking_status_history`, `cancellation_command`, `outbox_event` |
| Booking (2.6) | Booking Directory DB, not sharded, hot standby | `command_dispatch`, `room_locator`, `branch_shard_map`, `booking_locator`, `order_locator` (not used), `customer_booking_index` (not used) |
| Rating (2.7) | Rating DB | `rating_request`, `provider_rating_cache` |
| Discount (2.8) | Discount DB | `discount_package`, `room_policy`, `room_owner` (local copy of each room's owner and whether it is archived, from `room.upserted`; #106, #201) |
| Event (2.10) | Event DB | `event_request`, `event_message` |

Rules:
- **Same transaction:** every outgoing PP message that follows a state change (CP-01, PP-09, inventory events, directory updates) is written to the outbox in the same transaction as the change.
- **Order keys:** `(platform_code, order_id)` is unique on `order_decision`, `booking` and `payment`.
- **Quote keys:** `(platform_code, quote_request_id)` and `(platform_code, used_by_order_id)` are unique on `booking_quote`.
- **Inventory check:** `held + reserved ≤ total` on every night.

## 8. Security, resilience and operations

1. **Broker identities:** CP and PP use separate identities with ACLs per topic. PP validates provider ownership for every receptionist action, and the customer and platform scope for every CP request.
2. **Idempotency:** PP-08, PP-04, PP-05, PP-10 and PP-09 are idempotent by their business keys. Replies are replayed from stored results.
3. **No silent conversion:** PP never turns a technical failure into a business result. A directory, shard or dependency outage is `TEMPORARILY_UNAVAILABLE`, never `REJECTED`, `ROOM_NOT_AVAILABLE` or an empty search.
4. **Consumers:** PP processes CP-05 and other incoming messages through an inbox, deduplicated by `messageId` and business ID.
5. **Logging:** PP logs message, correlation, order, booking and operation IDs. It never logs tokens, customer contact data beyond what the receptionist needs, or payment references beyond the mirror.

## 9. Decisions pending joint review (M1-07)

IDs follow CP v0.5 §12.

| ID | Topic | PP position |
|---|---|---|
| D1 | Retries and idempotency retention | Agree: first send + 3 resends, 5 s each; a timed-out write is `UNKNOWN`. Keep order decisions and command claims for the agreed reconciliation period. |
| D2 | Broker identities, ACLs, topics | Agree. PP provisions `rs.pp.*` topics; CP provisions `rs.cp.*`. PP's internal `pp.discount.request` / `pp.discount.response` (§2) were provisioned on Machine 4 on 16 Dec; `pp` has Read and Write, CP is denied, and the `rs.pp.` group grant covers `rs.pp.discount`. The provisioning script is maintained by Team 14 in `Customer-Portal/deploy/machine4`. `pp.booking.check.request` / `pp.booking.check.response` (§2) still need the same setup. `pp.rating.events` (§2, M2-64) is requested in Sys-Arch-Des/Customer-Portal#161. `pp.profile.events` (§2, M2-67) needs the same setup. |
| D3 / D5 (search) | Search matching | Open. PP proposal in §3.1; agree fixtures first. |
| D4 | Gateways and currency | CP's decision; PP mirrors `paymentProvider`, base and gateway amounts. |
| D5 | Quote price and hold | Agree: hold per night until `expiresAt` (proposed 10 min), idempotent `quoteRequestId`, atomic hold → booking, PP-10 early release, expiry job always releases. |
| D5a | Hold during provider switch | Agree: a failed attempt does not release the hold. |
| D5b | Late success | CP's responsibility; PP sees at most one PP-04 per order. |
| D6 | Pay-now baseline vs escrow bonus | Agree for M1, with the rubric risk in §10 (R8). |
| D7 | PP-04 wire schema | Agree with CP v0.5 §8.5 (§4.5). |
| D8 | Paid order rejected before reservation | Agree: `REJECTED`, `bookingId` null, no PP payment row; CP compensates once. |
| D9 | PP-09 / CP-05 ownership | Agree (§4.9). |
| D9a | Medium cancellation return | Agree `RETURN_PAYOUT` ≠ `REFUND`. Source account and recipient references still to agree (R4). |
| D10 | PP-06a / PP-06b split | Agree, with `platformId` added to both requests (R1). |
| D11 | Status mapping and booking groups | Agree. PP sends `reviewEligibilityStatus`; `REJECTED` is not a reservation status (R3). |
| D12 | Review routing and evidence | Agree. CP-01 and PP-06b carry `platformId`, `providerId`, `branchId`, `reviewEligibleFrom`, `reviewEligibilityStatus`, `reservationVersion`, `propertyTimeZone`. |
| D13 | Event scheduling | Agree: CP schedules, PP answers PP-07a. Agree the provider availability rule (§5). |
| D14 | CP database baseline | CP's decision. PP runs PostgreSQL per service (§7). |
| D15 | Confirmation email | CP's decision; triggered by PP's `APPROVED` snapshot. |
| D16 | Cross-squad PMS | **Dropped by PP** (3 Dec 2026). No PMS operations; CP can close D16. |
| D17 | Escrow merchant permissions | CP's decision; PP sends `RELEASE`/`PAYOUT` only when escrow is enabled for that provider. |
| D18 | Cancellation cutoff and after-release policy | Open. PP proposal: cancellable while `PENDING` or `APPROVED` and before check-in; full return; after-release return through `RETURN_PAYOUT`. |
| D19 | Delayed PSP result | Agree: PP keeps the operation `PENDING` and resends with the same key. |
| D20 | Last-room and late-payment test | Agree; PP's locking in §4.3 and §4.4. |
| D21 | Lost PP-04 reply | Agree; PP replays the stored decision (§4.5, step 1). |
| D22 | Premium customer, room with no package | Agreed (CP §12): `membership: PREMIUM`, `discountPackageId: null`, `discountAmount: 0` (§4.3). |
| D23 | 100 % package | Agreed (CP §12): packages are capped below 100 %, at most 90 %, so `totalAmount` stays at 1 minor unit or more for any subtotal of 10 minor units or more; PayPal and VNPAY cannot charge 0. The Discount Service lowers its limit from 100 % to 90 % in a follow-up change. |
| D24 | Time budget inside one PP-08 attempt | Agreed (CP §12): 2 s for CP-04 and 1 s for the discount lookup, one attempt each and no D1 resends; a call over its budget counts as no answer, and that `TEMPORARILY_UNAVAILABLE` is not stored under the PP-08 claim (§4.3 step 3). |

## 10. Changes PP asks CP to make in CP v0.5

| # | CP v0.5 says | PP request |
|---|---|---|
| R1 | PP-06a and PP-06b use `customerId` and `orderId` only. | Add `platformId` to PP-05, PP-06a, PP-06b, CP-02 and CP-03. PP keys orders, cancellations and reviews by platform. |
| R2 | §8.5: PP records the decision under `(partnerId, orderId)`. | Use `platformId` (PP's `platform_code`); there is no `partnerId`. |
| R3 | `ReservationStatus` includes `REJECTED`. | Remove it. A rejected order has no reservation; it appears only as `orderDecision: REJECTED`. |
| R4 | PP-09 `RETURN_PAYOUT` carries `sourceAccountReference` and `recipientReference` from PP. | PP does not hold payout accounts or customer payment recipients. Proposal: CP resolves the recipient from `cpPaymentId`, and the provider's source account is registered in CP's payment configuration against `providerId`. PP then sends `providerId` instead of both references. Agree with Team 13 before freezing D9a. |
| R5 | D16: cross-squad PMS remains pending. | Close D16: PP dropped 2.9 (PMS) on 3 Dec 2026. |
| R6 | CP-02 "follows the shared PP contract v0.3 schema"; the intro names a "proposed PP API contract v0.4". | Reference this document (PP v0.5). |
| R7 | PP-04 `paymentStatus` is always `SUCCEEDED`. | Define the escrow value (captured and held) for the bonus path, so PP-04 can tell the two paths apart. |
| R8 | Escrow is an M1 bonus and pay-now is the baseline. | Agreed for M1, but PP-MONEY-U01 and CP-MONEY-U04 make escrow the Ultimo requirement. Both teams should state in the M1 report that the escrow path is designed, even if its sandbox capability is unconfirmed. |
| R9 | Owners: Team 14 (CP), Team 13 (PP). | Matches the squad data model. PP will align its own project charter. |

## 11. Change log

| Version | Date | Change |
|---|---|---|
| v0.1 | 2026-11-20 | First PP draft. |
| v0.2 | 2026-11-20 | Ultimo Kafka messages, pre-capture quote, escrow with PP verifying the capture, booking retries, PP-scheduled event trigger and notification. |
| v0.5 | 2026-12-04 | Rewritten as the PP counterpart of CP v0.5 and renamed from `api-contract.md`. Changes: quote holds rooms per night, with `quoteRequestId` and PP-10; PP-04 in CP's shared schema; CP runs every PSP operation; PP-09/CP-05 added; pay-now baseline with escrow as a bonus. Also: rejected paid orders compensated by CP; `platformId`, `branchId`, `reservationVersion`, `reviewEligibilityStatus` and `propertyTimeZone`; PP-07a as request/reply with CP-owned scheduling (PP-07b removed); command claims and shard routing; PMS dropped; operation IDs, topics and decision IDs aligned with CP v0.5. |

**Approval:** PP owner: ____________________  Date: __________  
**Approval:** CP owner: ____________________  Date: __________
