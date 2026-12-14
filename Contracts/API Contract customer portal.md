# RoomScanner API Contract — Customer Portal (Cross-Team Alignment v0.6)

For joint review of M1-07 and M1-08, use the [Milestone 1 joint review proposal](milestone-1/integration-contract.md) for the proposed shared operation schemas, fixtures, and decisions.

| Version | Date | CP owner | PP owner | Status |
|---|---|---|---|---|
| v0.6 | 2026-12-12 | Team 14 (CP) | Team 13 (PP) | Applies or answers PP v0.5 §10 (R1–R9) and PP v0.6 §10 (R5, R10–R12); pending joint approval with PP v0.6 |

This contract defines the **Customer Portal (CP)** API for the RoomScanner project. It is the CP-side companion to `RoomScanner API Contract — Provider Portal` v0.6 (see [PP v0.6 PR #4](https://github.com/Sys-Arch-Des/API_CONTRACT_SQUAD7/pull/4) until that revision is published in [`API Contract provider portal.md`](API%20Contract%20provider%20portal.md)). It describes (1) the REST API used by the CP frontend through the API Gateway, (2) the Kafka requests CP sends to Provider Portal (PP), and (3) the Kafka requests and events CP receives from PP.

It follows the Customer Portal SRS v1.0, CP Product Backlog v1.0 (including CP-PBI-048 to CP-PBI-053), CP UI Design M1 (CP-UI-07, CP-UI-08 and CP-UI-09), Common Requirements v1.0, the PP API contract v0.6, and the supplied Provider Portal Draw.io data model. Exact HTTP paths and several payload names below are proposed contract decisions because the CP SRS/backlog specifies behaviour but does not define every URL. Items marked **CP/PP decision** must be agreed before implementation. This document does not replace the PP contract; the two documents should be approved together.

> CP v0.6 applies or answers the changes Team 13 requested in PP v0.5 §10 and PP v0.6 §10 (see [§12.1](#121-answers-to-pp-v05-10-requests) and [§12.2](#122-answers-to-pp-v06-10-requests)) and keeps the PostgreSQL architecture recorded in v0.5. Sandbox capability for `RETURN_PAYOUT` still requires joint sign-off.

> **Baseline vs escrow:** the booking baseline is quote → verified successful pay-now transaction → PP reservation. Escrow (authorize, capture, hold, release and payout) is a separate path, committed for M2 (CP-MONEY-U04, PP-MONEY-U01) and enabled only for a provider/account whose capabilities have been verified. CP-UI-07/08/09 and CP-PBI-050–053 remain covered, but UI labels must distinguish the baseline from the escrow timeline.

## 1. API conventions

### 1.1 API boundaries

- The browser calls the **CP frontend/backend through the CP API Gateway** using HTTPS and REST/JSON. The frontend does not call PP directly and does not publish Kafka messages.
- CP backend services publish and consume Kafka messages for cross-portal communication. CP translates the frontend request into the agreed PP message, then maps the reply or event into a customer-facing response.
- CP owns customer accounts, credentials, activation, sessions, membership, regional events, favourites, notifications, reviews, rating calculations, customer-facing booking/payment records, and customer-facing booking status.
- PP owns provider accounts, branches, rooms, room availability, reservations, receptionist decisions, and the provider-side payment operation decision and ledger. CP executes the PSP operation and reports the outcome. CP stores PP identifiers as **external references**.
- Each CP microservice owns its database and database credentials. There are no direct cross-microservice database joins. Internal service-to-service communication uses Kafka as required by the Ultimo architecture.

### 1.2 HTTP conventions

All HTTP request and response bodies use JSON encoded as UTF-8. The base path is `/api/v1`. Dates use `YYYY-MM-DD`; timestamps use UTC ISO 8601. IDs are opaque strings. Fields are required unless marked optional (`?`). A nullable field is present with `null` when the schema says so.

Protected endpoints require:

```http
Authorization: Bearer <access-JWE>
Content-Type: application/json
```

The access token contains the CP customer/admin ID and role. The refresh token is sent only to the refresh endpoint and should be held in a secure client-side location; it must never be placed in a URL or logged.

| HTTP status | Meaning |
|---|---|
| `200` | Request succeeded. |
| `201` | Resource created. |
| `202` | Accepted for asynchronous processing; use the returned resource/status endpoint to check progress. |
| `204` | Request succeeded with no response body. |
| `400` | Malformed request or field validation failed. |
| `401` | Missing, expired, invalid, or revoked authentication. |
| `403` | Authenticated user lacks the required role or Premium entitlement. |
| `404` | Resource does not exist or is not visible to this customer. |
| `409` | Duplicate, state conflict, or idempotency conflict. |
| `422` | Request is valid JSON but violates a business rule. |
| `423` | Account temporarily locked after repeated failed sign-ins; include `Retry-After`. |
| `429` | Gateway rate limit exceeded; include `Retry-After`. |
| `502` | Invalid response from a dependent service. |
| `503` | CP service, Kafka dependency, or downstream operation is temporarily unavailable. |

HTTP errors use this shape:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "The phone number is invalid.",
    "retryable": false,
    "fieldErrors": [
      { "field": "phone", "message": "Use a valid phone number." }
    ]
  }
}
```

`fieldErrors` is optional. Error codes are stable machine-readable values; messages are safe for display. Do not return stack traces, internal database details, credentials, or payment-method data.

### 1.3 Kafka envelope conventions

CP uses the envelope and retry conventions in PP contract v0.6 §1.2–§1.3. All Kafka messages are JSON objects in UTF-8. Dates use `YYYY-MM-DD` where a local calendar date is needed; timestamps use UTC ISO 8601. IDs are opaque strings.

| Envelope field | Type | Rule |
|---|---|---|
| `messageId` | string | Unique ID for one published message. An intentional resend uses a new `messageId`; broker redelivery retains the original ID. |
| `correlationId` | string | Identifies a logical request and stays constant across retries. A reply copies it. Event messages without request/reply correlation follow the PP contract's event schema. |
| `type` | string | Exact operation identifier from the operation index. |
| `timestamp` | timestamp | UTC time the message was published. |
| `attempt` | integer | Starts at 1 and increments for an intentional resend. Replies echo the attempt. Omit where the PP contract defines an event without it. |
| `payload` | object | Operation data. A reply contains either `{ "data": { ... } }` or `{ "error": { ... } }`. |

`Error` contains `code: string`, `message: string`, and `retryable: boolean`. Use `VALIDATION_ERROR` for invalid input, `FORBIDDEN` for access outside an operation's scope, `UNSUPPORTED_MESSAGE_TYPE` for an unknown type when a reply can be routed, and `TEMPORARILY_UNAVAILABLE` for retryable technical failures.

**CP decision D1 — retries and idempotency.** Proposed policy: initial request plus up to three resends, with a five-second reply timeout per attempt, matching shared v0.4 proposal. Keep the same `correlationId` and business identifier across retries. Accept a definitive reply for any attempt of the outstanding request and ignore later duplicates. A timeout is an **unknown outcome**, not proof that a write failed. A timeout must never cause CP to create a second order, capture twice, cancel twice, or issue a refund based only on silence. Reconcile PP-04 booking commands using the same `orderId` and PP-06b order lookup.

**CP decision D2 — broker and data security.** CP and PP use distinct Kafka identities with least-privilege publish/consume permissions. CP validates the customer's session before accepting customer actions and scopes every read/write to the authenticated customer. Messages must contain only the data PP needs. Never publish passwords, password hashes, access/refresh tokens, passport numbers, raw card numbers, CVVs, or VNPAY/PayPal credentials. Agree broker authentication, TLS, topic ACLs, topic retention, and dead-letter handling before deployment.

### 1.4 Shared values and types

| Type | Values / structure |
|---|---|
| `Role` | `CUSTOMER`, `ADMIN` |
| `Membership` | `STANDARD`, `PREMIUM` |
| `Money` | `{ "amount": integer, "currency": string }`; amount is in minor currency units; currency is ISO 4217. |
| `PaymentProvider` | `VNPAY`, `PAYPAL` |
| `PaymentPurpose` | `BOOKING`, `MEMBERSHIP` |
| `ProviderCategory`, `RoomType`, `Amenity` | Use the shared values in PP contract v0.6 §1.4. |
| `OrderStatus` (CP projection) | `PAYMENT_PENDING`, `PAYMENT_VERIFIED`, `BOOKING_SUBMISSION_PENDING`, `BOOKING_ACCEPTED`, `BOOKING_REJECTED`, `COMPENSATION_PENDING`, `COMPENSATED`, `COMPENSATION_FAILED`, `RECONCILIATION_REQUIRED`. |
| `OrderDecision` (PP response) | `ACCEPTED`, `REJECTED`, `UNKNOWN`; `UNKNOWN` is a lookup/reconciliation result, not a definitive stored decision. |
| `ReservationStatus` (PP wire) | `PENDING`, `APPROVED`, `CANCELLED_BY_CUSTOMER`, `CANCELLED_BY_PROVIDER`, `COMPLETED`. A rejected order has no reservation; it appears only as `OrderDecision` `REJECTED` (R3). |
| `BookingDisplayStatus` (CP) | `PENDING`, `CONFIRMED`, `REJECTED`, `CANCELLED`, `COMPLETED`. Wire `APPROVED` maps to display `CONFIRMED`; it does not mean the stay is completed. Display `REJECTED` comes from `OrderDecision` `REJECTED`, not from a reservation status. |
| `PaymentTransactionStatus` (CP) | `CREATED`, `PAYER_ACTION_REQUIRED`, `PAYMENT_PENDING`, `SUCCEEDED`, `CAPTURED_HELD`, `FAILED`, `EXPIRED`, `VOID_PENDING`, `VOIDED`, `REFUND_PENDING`, `REFUNDED`, `REFUND_FAILED`, `UNKNOWN_REQUIRES_RECONCILIATION`. `SUCCEEDED` is the pay-now success; `CAPTURED_HELD` is the escrow success: captured into the platform merchant account and held until PP requests `RELEASE` or `REFUND` (R7). There is no separate `CAPTURED` value. |
| `PaymentOperation` | `VOID`, `REFUND`, `RETURN_PAYOUT`, `RELEASE`, `PAYOUT`, `QUERY`. For cancellation, `RETURN_PAYOUT` is the distinct, capability-gated Medium pay-now return (PP-MONEY-M02). `REFUND` reverses the original capture for escrow funds still held. After-release eligibility follows D18. `RELEASE` and `PAYOUT` retain their escrow/marketplace meanings. |
| `PaymentOperationStatus` | `PENDING`, `SUCCEEDED`, `FAILED`, `UNSUPPORTED`, `UNKNOWN_REQUIRES_RECONCILIATION`. |
| `CustomerReturnStatus` | `NOT_REQUIRED`, `PENDING`, `SUCCEEDED`, `FAILED`, `UNSUPPORTED`, `UNKNOWN_REQUIRES_RECONCILIATION`. Displayed separately from booking/reservation status. |
| `PaymentAttemptLateOutcome` | `LATE_SUCCESS_REQUIRES_COMPENSATION` is an audit/reconciliation outcome for a previously failed/expired or superseded attempt that later receives verified success; it must not trigger a second PP-04. |
| `ReviewCategory` / `StarScore` | `SERVICE`, `FRIENDLINESS`, `ROOM`; integer 1–5 inclusive. |
| `PageInput` | `cursor?: string`, `limit?: integer`; default 10, maximum 50. |

`nextCursor` is `null` on the last page. Cursors are opaque and scoped to the same filters and ordering. CP order state, PP reservation state and payment transaction/operation state are separate dimensions; do not collapse them into one shared status field.

### Payment provider selection rules

- The public provider codes are `VNPAY` and `PAYPAL`. CP Payment Service selects a server-side adapter (`VnPayAdapter` or `PayPalAdapter`) from a purpose/currency/capability registry. The browser never supplies merchant IDs, keys, secrets or raw gateway callback claims.
- **Booking baseline (M1):** pay-now. The customer receives a PP quote, completes the selected provider's normal payment flow, and CP verifies a successful payment server-to-server before it sends PP-04. VNPAY PAY is a pay-now flow; PayPal Orders v2 uses a captured order. The baseline does not require manual authorization, held funds, release or provider payout.
- **Escrow (committed for M2, capability-gated):** `AUTHORIZE → CAPTURE → HOLD → RELEASE/PAYOUT` is a separate capability-gated flow. Do not offer VNPAY escrow unless the contracted VNPAY product and merchant account confirm pre-authorization/deposit and capture. Do not offer PayPal marketplace release/payout unless the relevant PayPal platform approval and seller onboarding are complete.
- Provider availability is purpose- and currency-specific. `GET /payments/providers` returns only combinations enabled by CP configuration and verified merchant capability. Do not assume VNPAY supports USD; if the displayed quote is USD and VNPAY settles VND, CP must obtain and show an explicit FX quote (base amount, gateway amount, rate/source and expiry) before redirect. Otherwise hide VNPAY for that currency.
- One CP order can have multiple payment attempts (for example, a declined VNPAY attempt followed by a PayPal retry); each attempt has its own `cpPaymentId` and provider reference, while only one successful payment may be bound to a final PP reservation.
- **Quote-hold retry rule (v0.4):** a definitive failed/expired payment attempt does not by itself release the PP hold. Keep the same `quoteId` and hold available until `expiresAt` while the customer may retry or switch provider. Send PP-10 early only when checkout is explicitly abandoned or the order is closed with no unresolved payment outcome. PP's expiry worker remains authoritative.
- **Late callback rule:** if a verified success arrives for a previous/superseded attempt, CP atomically checks the order's winning payment. Only one attempt can win and be submitted to PP-04. Any additional/late successful charge is recorded as `LATE_SUCCESS_REQUIRES_COMPENSATION`, reconciled, and returned once through the original merchant path. It never causes another PP-04.
- **Accepted-booking cancellation:** PP decides whether a customer return is due (PP-05 and §8.13). For the Medium pay-now path, PP requests `RETURN_PAYOUT` through PP-09 after both teams approve the source account and verify sandbox support. For escrow still held, PP requests `REFUND` of the original capture. After release, apply D18. CP compensation for a definitive rejection before reservation follows §8.6.

CP owns the merchant integration and executes PSP calls. PP owns booking/reservation decisions and requests accepted-booking operations through PP-09. CP returns final operation results through CP-05. A paid order rejected before a reservation exists is compensated by CP only after PP's definitive rejection is established via PP-04 or PP-06b.

## 2. REST operation index (frontend → CP)

All routes below are proposed CP routes. The CP API Gateway is the single public backend entry point.

| ID | Operation | Method and path | Authentication |
|---|---|---|---|
| HTTP-01 | Register a customer | `POST /api/v1/auth/register` | Guest |
| HTTP-02 | Activate an account | `POST /api/v1/auth/activate` | Activation token |
| HTTP-03 | Log in with email or phone | `POST /api/v1/auth/login` | Guest |
| HTTP-04 | Complete Google sign-in / registration | `POST /api/v1/auth/google/exchange` | Guest / Google OAuth result |
| HTTP-05 | Refresh access token | `POST /api/v1/auth/refresh` | Refresh token |
| HTTP-06 | Log out and revoke tokens | `POST /api/v1/auth/logout` | Customer/Admin |
| HTTP-07 | View or update own profile | `GET/PATCH /api/v1/customers/me` | Customer |
| HTTP-08 | Create avatar upload URL / confirm upload | `POST /api/v1/customers/me/avatar/upload-url`, `POST /api/v1/customers/me/avatar/complete` | Customer |
| HTTP-09 | Get current membership | `GET /api/v1/memberships/me` | Customer |
| HTTP-10 | Start a Premium purchase | `POST /api/v1/memberships/purchases` | Customer |
| HTTP-11 | Browse regional events | `GET /api/v1/events`, `GET /api/v1/events/{eventId}` | Active Premium |
| HTTP-12 | Create, edit, or delete regional events | `POST/PATCH/DELETE /api/v1/admin/events...` | Admin |
| HTTP-13 | Favourite or unfavourite an event | `POST/DELETE /api/v1/events/{eventId}/favourite` | Active Premium |
| HTTP-14 | List notifications / mark read | `GET /api/v1/notifications`, `PATCH /api/v1/notifications/{notificationId}/read` | Customer |
| HTTP-15 | Search providers | `GET /api/v1/providers` | Guest or Customer |
| HTTP-16 | List a provider's available rooms | `GET /api/v1/providers/{providerId}/rooms` | Guest or Customer |
| HTTP-17 | Get room details | `GET /api/v1/rooms/{roomId}` | Guest or Customer |
| HTTP-18 | Request a booking quote | `POST /api/v1/booking-quotes` | Customer |
| HTTP-19 | Create a booking and process payment | `POST /api/v1/bookings` | Customer; `Idempotency-Key` required |
| HTTP-20 | List own bookings | `GET /api/v1/bookings` | Customer |
| HTTP-21 | View own booking | `GET /api/v1/bookings/{orderId}` | Customer |
| HTTP-22 | Request booking cancellation | `POST /api/v1/bookings/{bookingId}/cancellation` | Customer; `Idempotency-Key` required |
| HTTP-23 | List provider reviews | `GET /api/v1/providers/{providerId}/reviews` | Guest or Customer |
| HTTP-24 | Get review preset options | `GET /api/v1/review-options` | Guest or Customer |
| HTTP-25 | Write a provider review | `POST /api/v1/providers/{providerId}/reviews` | Customer |
| HTTP-26 | List own reviews | `GET /api/v1/reviews/me` | Customer |
| HTTP-27 | Edit or archive own review | `PATCH/DELETE /api/v1/reviews/{reviewId}` | Customer |
| HTTP-28 | List payment providers available for a purpose/currency | `GET /api/v1/payments/providers` | Customer |
| HTTP-29 | Get own payment transaction status | `GET /api/v1/payments/{paymentId}` | Customer |
| HTTP-30 | Start a new payment attempt for an existing unpaid order | `POST /api/v1/bookings/{orderId}/payment-attempts` | Customer; `Idempotency-Key` required |

## 3. Kafka operation index (CP ↔ PP)

The following is the shared operation index proposed for both portal contracts. PP-06a and PP-06b are different operations with different semantics. PP-09 is a command from PP to CP; CP-05 is the asynchronous final result from CP to PP. PSP callbacks remain HTTPS into CP and are never published directly by the browser to Kafka.

| ID | Operation | First message | Topic and type | Reply / event |
|---|---|---|---|---|
| PP-01 | Search providers | CP → PP | `rs.pp.search.request` · `provider.search.request` | `rs.pp.search.response` · `provider.search.response` |
| PP-02 | List available rooms | CP → PP | `rs.pp.rooms.request` · `room.list.request` | `rs.pp.rooms.response` · `room.list.response` |
| PP-03 | Get room details | CP → PP | `rs.pp.rooms.request` · `room.get.request` | `rs.pp.rooms.response` · `room.get.response` |
| PP-08 | Create quote and temporary inventory hold | CP → PP | `rs.pp.booking.request` · `booking.quote.request` | `rs.pp.booking.response` · `booking.quote.response` |
| PP-10 | Release an unused quote hold early | CP → PP | `rs.pp.booking.request` · `booking.quote.release.request` | `rs.pp.booking.response` · `booking.quote.release.response` |
| PP-04 | Create reservation after verified pay-now | CP → PP | `rs.pp.booking.request` · `booking.create.request` | `rs.pp.booking.response` · `booking.create.response` |
| PP-05 | Cancel an accepted booking | CP → PP | `rs.pp.booking.request` · `booking.cancel.request` | `rs.pp.booking.response` · `booking.cancel.response` |
| PP-06a | List a customer's bookings | CP → PP | `rs.pp.booking.request` · `booking.list.request` | `rs.pp.booking.response` · `booking.list.response` |
| PP-06b | Look up an order decision by orderId | CP → PP | `rs.pp.booking.request` · `booking.lookup.request` | `rs.pp.booking.response` · `booking.lookup.response` |
| PP-07a | Request event-city provider suggestions when CP schedule becomes due | CP → PP | `rs.cp.event.favorite.request` · `event.suggestions.request` | `rs.cp.event.favorite.response` · `event.suggestions.response` |
| CP-01 | Publish booking/reservation outcome snapshot | PP → CP | `rs.pp.booking.outcome` · `booking.outcome.changed` | CP durably processes; no business reply |
| CP-02 | Request provider rating statistics | PP → CP | `rs.cp.rating.request` · `rating.stats.request` | `rs.cp.rating.response` · `rating.stats.response` |
| CP-03 | Request provider review list | PP → CP | `rs.cp.rating.request` · `review.list.request` | `rs.cp.rating.response` · `review.list.response` |
| CP-04 | Request customer membership | PP → CP | `rs.cp.customer.request` · `membership.get.request` | `rs.cp.customer.response` · `membership.get.response` |
| PP-09 | Request payment operation for an accepted booking | PP → CP | `rs.cp.payment.command.request` · `payment.operation.request` | `rs.pp.payment.command.response` · `payment.operation.acknowledged` |
| CP-05 | Report final PSP operation result | CP → PP | `rs.pp.payment.command.result` · `payment.operation.result` | PP durably stores mirror; no business reply |

**Shared envelope and retry rule:** use `messageId`, `correlationId`, `type`, `timestamp`, `attempt`, `payload`. Initial send plus up to three resends and five-second per-attempt timeout are proposed as shared v0.4 defaults pending joint confirmation. A timed-out write is `UNKNOWN`, not a rejection. PP-06b is the recovery operation after a PP-04 timeout; PP-06a is only for list retrieval. Keep the same `orderId`, `quoteId`, PSP payment reference and idempotency key across retries.

**Ownership and data minimisation:** CP owns customer and payer transaction data; PP owns provider, branch, room, quote hold, reservation and order decision data. PP sends `branchId`, `platformId`, `providerId`, `reviewEligibleFrom`, `reservationVersion` and `propertyTimeZone` where specified below. IDs crossing a service boundary are references, never cross-database foreign keys. No passwords, tokens, passport numbers, phone/email unless explicitly required, card data or PSP secrets are sent in Kafka payloads.

## 4. Identity, authentication and customer profile

### HTTP-01 · Register a customer

`POST /api/v1/auth/register`

Creates a local customer account. Required fields are `email`, `phone`, `countryOfResidence`, `birthday`, and `password`. `passportNumber` is optional. The password is submitted over HTTPS and stored only as a strong password hash; it is never returned by the API.

Request:

```json
{
  "email": "customer@example.com",
  "phone": "+84912345678",
  "countryOfResidence": "VN",
  "birthday": "2000-06-15",
  "password": "ExamplePassw0rd!",
  "passportNumber": null
}
```

Response `201 Created`:

```json
{
  "data": {
    "customerId": "c-9",
    "email": "customer@example.com",
    "accountStatus": "PENDING_ACTIVATION",
    "activationEmailSent": true
  }
}
```

Rules:

- Reject duplicate email addresses case-insensitively with `409 EMAIL_ALREADY_IN_USE`.
- Validate required fields and password rules on the backend, even when frontend validation has already run.
- A local account cannot log in until activated. The Identity Service sends the activation link through Resend.
- Do not return password, password hash, passport number, or activation token in the response.

### HTTP-02 · Activate an account

`POST /api/v1/auth/activate`

Request:

```json
{ "activationToken": "opaque-single-use-token" }
```

Response `200 OK`:

```json
{
  "data": {
    "customerId": "c-9",
    "accountStatus": "ACTIVE",
    "activatedAt": "2026-11-27T02:00:00Z"
  }
}
```

An expired or previously used activation token returns `400 ACTIVATION_TOKEN_EXPIRED` or `409 ACTIVATION_TOKEN_ALREADY_USED`. The activation token is single-use and has the agreed validity period (the current backlog proposal is 24 hours; confirm before implementation).

### HTTP-03 · Log in with email or phone

`POST /api/v1/auth/login`

Request:

```json
{
  "identifier": "customer@example.com",
  "password": "ExamplePassw0rd!"
}
```

`identifier` accepts either the registered email or phone number. Response `200 OK`:

```json
{
  "data": {
    "customer": {
      "customerId": "c-9",
      "role": "CUSTOMER",
      "email": "customer@example.com"
    },
    "accessToken": "<JWE-access-token>",
    "accessTokenExpiresAt": "2026-11-27T02:15:00Z",
    "refreshToken": "<opaque-refresh-token>",
    "refreshTokenExpiresAt": "2026-12-04T02:00:00Z",
    "tokenType": "Bearer"
  }
}
```

Rules:

- Issue a short-lived JWE access token and a longer-lived refresh token. Current backlog defaults are 15 minutes and 7 days respectively; treat these durations as team defaults pending confirmation.
- Reject inactive accounts with `403 ACCOUNT_NOT_ACTIVATED` and invalid credentials with `401 INVALID_CREDENTIALS`.
- **Lockout (CP-LOGIN-M02).** Five failed sign-ins within 60 seconds lock sign-in for 15 minutes. Identity counts failures in Redis per normalized identifier (lower-case email or E.164 phone), whether or not an account exists. For an existing account it also keeps one account-level count shared by its email and phone. Sign-in locks when either count reaches five.
- While locked, every attempt returns `423 ACCOUNT_LOCKED`, including one with the correct password, and does not extend the lock. The lock ends on its own after 15 minutes. A successful sign-in resets both counts. Recovery: wait for the lock to end; there is no unlock by email in M2.
- For the same sequence of attempts on one identifier, `401 INVALID_CREDENTIALS` and `423 ACCOUNT_LOCKED` responses are identical for existing and unknown identifiers, so they do not reveal whether an email or phone is registered. Neither response includes a remaining-attempt count; the client shows the fixed policy text instead. Because the email and phone of an account share one count, an account locked through one identifier also answers `423` on the other from its first attempt.
- `403 ACCOUNT_NOT_ACTIVATED` is returned only after the password has been verified.
- For email login, normalize the address and look up its shard ID in Redis. On a cache miss, look up `email_normalized` in the Identity-owned PostgreSQL `account_directory` and cache the resolved route.
- For phone login, normalize the number to E.164 (for example, `+84912345678`) and look up `phone_e164` directly in `account_directory`.
- Verify credentials on the single resolved account shard. The directory and Redis contain routing information. See [CP persistence](#10-data-ownership-and-persistence-notes) and CP-LOGIN-U03/U04.

Locked response `423 Locked` with header `Retry-After: <seconds until lockedUntil>`:

```json
{
  "error": {
    "code": "ACCOUNT_LOCKED",
    "message": "Too many failed sign-in attempts. Try again after the lock ends.",
    "retryable": true,
    "lockedUntil": "2026-11-27T02:15:00Z"
  }
}
```

| Code | Status | When |
|---|---|---|
| `INVALID_CREDENTIALS` | `401` | Wrong password, or no account for the identifier. |
| `ACCOUNT_NOT_ACTIVATED` | `403` | Correct password; the account is still `PENDING_ACTIVATION`. |
| `ACCOUNT_LOCKED` | `423` | Five failures within 60 s for this identifier or account; lasts 15 minutes. |
| `SERVICE_UNAVAILABLE` | `503` | Gateway fallback: Identity unavailable or the login circuit is open (CP-LOGIN-U06). Never returned for bad credentials. |

### HTTP-04 · Google sign-in / registration exchange

`POST /api/v1/auth/google/exchange`

The frontend completes the Google OAuth2 authorization flow and sends the authorization result to CP. Exact OAuth callback handling depends on the chosen Spring Security OAuth2 Client configuration; the route below is a proposed application contract, not a requirement to expose Google's raw token to the browser.

Request (proposed):

```json
{
  "authorizationCode": "google-authorization-code",
  "redirectUri": "https://roomscanner.example.com/auth/google/callback"
}
```

Response `200 OK` for an existing registered Google customer uses the same token response as HTTP-03. If the Google identity is new, CP requests the missing required profile details (phone, country of residence and birthday) before creating the account. A Google SSO account has no local password and does not require email activation. Duplicate email returns `409 EMAIL_ALREADY_IN_USE`.

### HTTP-05 · Refresh access token

`POST /api/v1/auth/refresh`

Request:

```json
{ "refreshToken": "<opaque-refresh-token>" }
```

Response `200 OK` returns a new access JWE and the refresh-token policy agreed by the team. Revoked or expired refresh tokens return `401 REFRESH_TOKEN_INVALID`.

### HTTP-06 · Log out and revoke tokens

`POST /api/v1/auth/logout`

Request:

```json
{ "refreshToken": "<opaque-refresh-token>" }
```

Response `204 No Content`. CP revokes the access token using the Redis revocation list and invalidates the refresh token. A revoked access token must be rejected by protected endpoints.

### HTTP-07 · View or update own profile

`GET /api/v1/customers/me` returns the authenticated customer's own profile only.

Response `200 OK`:

```json
{
  "data": {
    "customerId": "c-9",
    "email": "customer@example.com",
    "phone": "+84912345678",
    "countryOfResidence": "VN",
    "birthday": "2000-06-15",
    "passportNumber": null,
    "avatarUrl": "https://cdn.example.com/customer/c-9/avatar.webp"
  }
}
```

`PATCH /api/v1/customers/me` accepts the editable profile fields:

```json
{
  "phone": "+84987654321",
  "countryOfResidence": "TH",
  "birthday": "2000-06-15",
  "passportNumber": null
}
```

Rules:

- Proposed editable fields are phone, country of residence, birthday, passport number and avatar. Email is read-only unless the team agrees an email-change verification flow.
- Validate phone and required fields on the backend.
- If country of residence changes the account shard, fence writes on the source and copy the account, activation and session records. After the copy succeeds, switch the authoritative directory route, invalidate the cached email route and retire the old copy. Treat the source as authoritative until the directory switches. After cutover, resume cleanup from the recorded migration state and use the destination shard.
- Never return password-related data.

### HTTP-08 · Upload customer avatar

`POST /api/v1/customers/me/avatar/upload-url`

Request:

```json
{
  "fileName": "avatar.jpg",
  "contentType": "image/jpeg",
  "sizeBytes": 245760
}
```

Response `200 OK`:

```json
{
  "data": {
    "assetId": "asset-17",
    "uploadUrl": "https://api.cloudinary.com/v1_1/<cloud-name>/image/upload",
    "method": "POST",
    "fields": {
      "api_key": "<public-api-key>",
      "timestamp": 1795744800,
      "public_id": "cp/avatars/c-9/asset-17",
      "overwrite": false,
      "signature": "<server-generated-signature>"
    },
    "expiresAt": "2026-11-27T02:10:00Z"
  }
}
```

Identity derives the customer from the authenticated session. Before returning upload fields, it persists a pending upload keyed by `(customerId, assetId)` that records the expected Cloudinary `public_id`, signing timestamp and completion deadline. `assetId` is CP-issued. Identity signs the fields server-side, including `public_id` and `overwrite: false`. The browser sends the signed fields and file in a multipart `POST` directly to Cloudinary.

The browser calls `POST /api/v1/customers/me/avatar/complete` with `{ "assetId": "asset-17" }`. Identity looks up the pending upload using the authenticated `customerId` and supplied `assetId`, checks `expiresAt`, and verifies that the Cloudinary asset matches the recorded `public_id` before attaching or deleting it. A missing, expired, or mismatched issuance is rejected without changing the profile or deleting any asset supplied by the caller. For a matched upload, reject non-image files and files larger than 5 MB. Document the accepted MIME types. If the matched upload is invalid, delete only the asset bound to that issuance. For a valid upload, store the secure URL for the 256×256 compressed crop as `avatar_url` and mark the issuance completed together with the profile update. Preserve the existing avatar until that update succeeds.

`expiresAt` controls CP completion. Cloudinary upload signatures remain valid for one hour after the signing timestamp. Retain expired issuance records through that window and clean up their matching uncompleted assets after it closes. Retry temporary cleanup failures and preserve any asset referenced by a completed avatar.

## 5. Premium membership

### HTTP-09 · Get current membership

`GET /api/v1/memberships/me`

Response `200 OK`:

```json
{
  "data": {
    "customerId": "c-9",
    "membership": "PREMIUM",
    "status": "ACTIVE",
    "startsAt": "2026-11-27T02:00:00Z",
    "premiumUntil": "2027-11-27T02:00:00Z",
    "amountPaid": { "amount": 10000, "currency": "USD" }
  }
}
```

A Standard customer receives `membership: STANDARD`, `status: ACTIVE`, and `premiumUntil: null`. If the Premium period has expired, CP evaluates the customer as Standard and denies Premium-only event access. Membership status is calculated from CP-owned membership records, not trusted from the frontend.

### HTTP-10 · Start a Premium purchase

`POST /api/v1/memberships/purchases`

The annual Premium price is **USD 100.00**. The client does not submit an amount. It submits a provider choice; CP validates that the provider is enabled for the country, currency, purchase purpose and required capabilities. Automatic renewal is not required.

Request:

```json
{
  "paymentProvider": "PAYPAL"
}
```

Allowed `paymentProvider`: `VNPAY` or `PAYPAL`. `VNPAY` may be offered for a USD-priced purchase only when the configured FX conversion policy produces a VND quote that is shown to the customer before redirect. If no approved FX quote is available, CP returns `422 CURRENCY_NOT_SUPPORTED`. The API never silently changes the price or currency.

Response `202 Accepted`:

```json
{
  "data": {
    "purchaseId": "mp-12",
    "paymentId": "pay-12",
    "membership": "STANDARD",
    "paymentProvider": "PAYPAL",
    "paymentStatus": "PAYER_ACTION_REQUIRED",
    "baseAmount": { "amount": 10000, "currency": "USD" },
    "gatewayAmount": { "amount": 10000, "currency": "USD" },
    "fxQuote": null,
    "checkoutUrl": "https://www.sandbox.paypal.com/checkoutnow?token=ORDER-ID",
    "expiresAt": "2026-12-01T15:00:00Z"
  }
}
```

For VNPAY with an approved FX quote, `baseAmount` remains USD 100.00 and `gatewayAmount` is the final VND amount. `fxQuote` contains `quoteId`, `rate`, `source`, `quotedAt` and `expiresAt`. CP stores both values and PP receives both the quote amount and actual captured amount for reconciliation. The customer must see the VND amount and the FX quote expiry before redirect; CP must not imply the PSP settles USD.

The browser redirects the customer to `checkoutUrl`. It must not mark Premium active from the browser return. CP activates Premium only after a verified, idempotently processed server-to-server payment result reaches the required final successful state. A failed, abandoned or incomplete payment leaves the customer Standard. An already-active Premium customer cannot start another purchase. CP sends one confirmation email after success and one expiry email when the period ends.

**Provider behaviour for membership:** PayPal uses Orders v2 with `intent: CAPTURE`; VNPAY uses its payment URL flow and server IPN. VNPAY is offered for this USD-priced membership only if the team has approved and displays an FX quote to VND; otherwise it is not offered. The gateway-specific checkout URL, order/reference ID and status are stored in the Payment Service database, not in the browser or membership collection.

### HTTP-28 · List available payment providers

`GET /api/v1/payments/providers?purpose=MEMBERSHIP&currency=USD&country=VN`

Allowed `purpose`: `BOOKING`, `MEMBERSHIP`. CP returns only providers permitted for the supplied context. The server derives the customer identity from the JWE. The browser may request a filter but cannot override the price, currency, allowed operation set or provider capabilities.

Response `200 OK` (illustrative):

```json
{
  "data": {
    "items": [
      {
        "provider": "VNPAY",
        "available": false,
        "supportedCurrencies": ["VND"],
        "capabilities": ["PAY_NOW", "QUERY", "REFUND"],
        "unavailableReason": "FX_QUOTE_REQUIRED"
      },
      {
        "provider": "PAYPAL",
        "available": true,
        "supportedCurrencies": ["USD"],
        "capabilities": ["PAY_NOW", "AUTHORIZE", "CAPTURE", "VOID", "REFUND"]
      }
    ]
  }
}
```

The response is computed from current server configuration and the merchant agreement. Do not advertise `AUTHORIZE`, `PAYOUT` or marketplace settlement merely because a provider has an unrelated API for that operation.

### HTTP-29 · Get payment status

`GET /api/v1/payments/{paymentId}` returns the current payment view only when the payment belongs to the authenticated customer. It returns CP's normalized payment-attempt status, provider code, base/gateway amounts and a safe error code. When the booking has been cancelled, it also exposes the separate `customerReturnStatus` (`PENDING`, `SUCCEEDED`, `FAILED`, `UNSUPPORTED` or `UNKNOWN_REQUIRES_RECONCILIATION`) and operation type; it does not infer return completion from `bookingStatus=CANCELLED`. It never returns API secrets, raw card/payment-method details, or an unfiltered provider response.

Example response:

```json
{
  "data": {
    "paymentId": "pay-12",
    "businessType": "MEMBERSHIP",
    "businessId": "mp-12",
    "provider": "PAYPAL",
    "status": "SUCCEEDED",
    "baseAmount": { "amount": 10000, "currency": "USD" },
    "gatewayAmount": { "amount": 10000, "currency": "USD" },
    "authorizedAt": null,
    "capturedAt": "2026-12-01T14:45:00Z",
    "failureCode": null
  }
}
```

### External PSP adapter contract

The Payment Service exposes one internal port implemented by `VnPayAdapter` and `PayPalAdapter`. For the pay-now baseline, the common required operations are `createCheckout`, `captureOrPayNow`, `refund`, `query`, and `verifyCallback`. `authorize`, `captureAuthorization`, `voidAuthorization`, `release`, and `payout` are exposed only when an approved escrow/marketplace capability is enabled. Each adapter advertises its verified capability set from server-side configuration; reject an unsupported flow before redirect.

| Capability | VNPAY standard PAY | PayPal Orders / Payments v2 |
|---|---|---|
| Pay-now baseline | Pay-now payment URL and redirect | Orders v2 `intent=CAPTURE`, buyer approval, server-side capture |
| Success confirmation | Signed server IPN; Return URL is display-only; QueryDR for uncertain state | Verified webhook plus server-side Orders/Payments query; pending is not success |
| Query | QueryDR | Show order / capture / refund |
| Refund | Merchant Refund API | Payments v2 refund against original capture |
| Escrow authorize/capture | Not assumed for standard PAY. Enable only after contract and sandbox confirm deposit/pre-authorisation for exact merchant/payment method. | Orders v2 `intent=AUTHORIZE` and later Payments v2 capture, subject to merchant/account capability |
| Marketplace release/payout | Not established by standard public PAY API | Requires applicable platform/multiparty approval and seller onboarding |
| Currency | VND in standard public PAY documentation | Country/account/currency availability applies |

**Currency rule:** if the PP quote is USD but VNPAY settles VND, CP must obtain an FX quote, persist base and gateway amounts/currencies, rate/source/time and show the VND amount plus expiry before redirect. If no approved FX policy is available, VNPAY is not offered for the USD purchase. PayPal is offered only where merchant account country/currency is enabled.

**Callback endpoints (HTTPS, not Kafka):**

- `GET /api/v1/payment-callbacks/vnpay/return` is browser navigation only and cannot set payment success.
- `GET /api/v1/payment-callbacks/vnpay/ipn` verifies signature, merchant reference, amount, currency and result, deduplicates the event and returns the provider-required acknowledgement. CP uses QueryDR when the result is missing, delayed or inconsistent.
- `POST /api/v1/payment-callbacks/paypal/webhook` verifies the webhook transmission and event ID, then confirms final capture state through a verified event/query. Approval-only or pending status is not successful payment.

**Merchant ownership and security.** CP owns VNPAY/PayPal merchant configuration and PSP credentials. Store secrets in a secret manager or inject them at runtime. Databases may store secret references. PP requests accepted-booking operations using PP-09. CP executes them and returns final status through CP-05. CP handles compensation for a pre-reservation rejection using `orderId + cpPaymentId`.

**Escrow/marketplace (committed for M2, capability-gated):** do not mark VNPAY standard PAY or ordinary PayPal Checkout as an escrow/marketplace payout integration. Enable `AUTHORIZE`, `CAPTURE`, `RELEASE` or `PAYOUT` only after the selected merchant contract, payment instrument and sandbox prove the exact operation. `REFUND`, `RELEASE` and `PAYOUT` remain distinct operations.

## 6. Provider and room search (CP → PP)

Search and room catalogue information is owned by PP. CP does not maintain an authoritative provider, branch, room, image, amenity, price or availability catalogue. CP forwards search criteria to PP over Kafka and displays the reply without applying a second, conflicting filter.

### HTTP-15 / PP-01 · Search providers

`GET /api/v1/providers`

Query parameters:

| Parameter | Type | Rule |
|---|---|---|
| `country` | string | Two-letter country code. |
| `city` | string | Agreed city identifier. |
| `checkIn` | date | Required; local check-in date. |
| `checkOut` | date | Required; must be after `checkIn`. |
| `adults` | integer | Required; at least 1. |
| `children` | integer? | Default 0; at least 0. |
| `rooms` | integer? | Default 1; `1 ≤ rooms ≤ adults + children`. |
| `q` | string? | Keyword; case-insensitive substring behaviour is required by the CP backlog. |
| `roomTypes` | array? | Values from `RoomType`. |
| `categories` | array? | Values from `ProviderCategory`. |
| `amenities` | array? | Values from `Amenity`. |
| `cursor` | string? | Opaque cursor. |
| `limit` | integer? | Default 10, maximum 50. |

Invalid guest counts return `422 VALIDATION_ERROR` before any Kafka request. CP sends `provider.search.request` to `rs.pp.search.request`, including the supplied criteria (with `children` and `rooms` defaults applied) and pagination fields, then consumes the matching `provider.search.response` from `rs.pp.search.response` using `correlationId`.

Response `200 OK`:

```json
{
  "data": {
    "items": [
      {
        "providerId": "p-1",
        "name": "Example Hotel",
        "logoUrl": "https://cdn.example.com/p-1.webp",
        "city": "hcmc",
        "country": "VN",
        "category": "HOTEL",
        "roomTypes": ["SINGLE_TWIN_BED"],
        "amenities": ["FREE_WIFI"],
        "availableQuantity": 5,
        "minPricePerNight": { "amount": 8500, "currency": "USD" },
        "overallRating": 4.6,
        "ratingCount": 10
      }
    ],
    "nextCursor": null
  }
}
```

PP returns only listings with enough free rooms on every night and enough capacity for the party: `availableQuantity ≥ rooms` and `rooms × capacity ≥ adults + children` (PP v0.6 §3.1, R12). Search results are a projection; the quote (HTTP-18, PP-08) checks guests and stock again and is binding.

If PP does not reply after the agreed retry budget, return `503 SEARCH_TEMPORARILY_UNAVAILABLE`. Do not fabricate an empty result for a timeout. A valid PP reply with no matches returns `200` with `items: []` and `nextCursor: null`.

**CP/PP decision D5 — search matching semantics.** CP backlog CP-PBI-028 states OR semantics across filters and gives examples. the earlier PP draft D3 proposed location and availability as mandatory, OR within each filter group, and AND across supplied groups/text. These statements may conflict. Both teams must agree expected fixtures and the exact matching rule before implementation. Until agreed, CP forwards all supplied filters without transforming their meaning and does not filter the PP response a second time.

### HTTP-16 / PP-02 · List a provider's rooms

`GET /api/v1/providers/{providerId}/rooms?country=VN&city=hcmc&checkIn=2027-01-10&checkOut=2027-01-12&adults=2`

CP sends `room.list.request` to `rs.pp.rooms.request` and awaits `room.list.response` on `rs.pp.rooms.response`. Request contains `providerId` and `criteria` with the HTTP-15 search fields, including `adults`, `children` and `rooms`. HTTP-16 defaults each omitted guest parameter independently: `adults: 1`, `children: 0`, and `rooms: 1`. Preserve every supplied value, then validate the resulting guest counts using the HTTP-15 rules before forwarding to PP. Response data contains the provider summary and available room listings. Room data is returned from PP; CP does not save it as master data.

### HTTP-17 / PP-03 · Get room details

`GET /api/v1/rooms/{roomId}?checkIn=2027-01-10&checkOut=2027-01-12`

CP sends `room.get.request` to `rs.pp.rooms.request` and awaits `room.get.response` on `rs.pp.rooms.response`. The response contains the requested room's details, images, amenities, capacity, branch address and date-specific available quantity. `ROOM_NOT_FOUND` is returned when the room is missing or archived. A live room with no stock for the dates returns `availableQuantity: 0`.

## 7. Regional events, favourites and notifications

CP owns event records and event favourites. Only an active Premium customer can browse event details or create favourites. Admin is the only role allowed to create, edit or delete events. PP does not own CP's event master records; PP receives the minimum event/favourite details needed to schedule provider suggestions.

### HTTP-11 · Browse regional events

`GET /api/v1/events` and `GET /api/v1/events/{eventId}`

Authentication is required. A guest receives `401 AUTHENTICATION_REQUIRED`; the frontend may redirect the guest to login. A Standard customer or expired Premium customer receives `403 PREMIUM_REQUIRED` and no event content. An active Premium customer receives event details:

```json
{
  "data": {
    "eventId": "e-1",
    "name": "Example City Festival",
    "city": "hcmc",
    "province": "Ho Chi Minh City",
    "country": "VN",
    "description": "Example event description",
    "startsAt": "2027-03-20T01:00:00Z",
    "endsAt": "2027-03-21T15:00:00Z",
    "isFavourite": true
  }
}
```

### HTTP-12 · Admin event management

- `POST /api/v1/admin/events` — create an event.
- `PATCH /api/v1/admin/events/{eventId}` — update event details.
- `DELETE /api/v1/admin/events/{eventId}` — remove the event from the active event list.

The authenticated role must be `ADMIN`; otherwise return `403 FORBIDDEN`. Required event fields: `name`, `city`, `country`, `startsAt`, `endsAt`, and `description` (confirm whether province and other location fields are mandatory in the final schema). Validate non-empty city and ensure `endsAt` is later than `startsAt`.

### HTTP-13 / PP-07a · Favourite an event

`POST /api/v1/events/{eventId}/favourite`

The event must exist and the customer must have active Premium membership. CP gives each favourite its own opaque `favoriteId`, stored as `event_favorite.favorite_id` (UUID). A repeated save returns the same active `favoriteId` for `(customerId, eventId)`.

Response `202 Accepted` (suggestion work acknowledged or queued):

```json
{
  "data": {
    "favoriteId": "f-1",
    "eventId": "e-1",
    "isFavourite": true,
    "suggestionStatus": "QUEUED"
  }
}
```

CP owns the event master, event favourites, notification schedule and recipient eligibility. CP persists the intended trigger time with the favourite: two months before `startsAt` in the event timezone, or at once when the favourite is saved inside that window (CP-EVENT-U03, committed for M2).

When the CP schedule becomes due, CP publishes `event.suggestions.request` to the existing topic `rs.cp.event.favorite.request`; PP replies with `event.suggestions.response` on `rs.cp.event.favorite.response`. The request contains `favoriteId`, `eventId`, `eventName`, `city`, `country`, `startsAt`, `endsAt`, and `searchLink`; it does not contain `notifyFrom` or recipient identity. CP maps `favoriteId` to the customer internally. PP only searches and returns suggestions; it does not retain recipient schedules or decide whether the customer remains Premium. Both teams reuse the existing topics; CP provisions them through the shared topic/IaC configuration and grants PP consumer/publisher ACLs for the reply direction.

`DELETE /api/v1/events/{eventId}/favourite` records `removed_at` and deactivates the schedule. A subsequent save creates a fresh `favoriteId`. Queued work rechecks the original favourite before publishing. Response `204 No Content`.

**CP decision D6 — event scheduling ownership.** CP is the only scheduler and recipient eligibility authority. CP checks favourite active, event window, and current Premium eligibility at trigger and notification time. PP returns provider suggestions only when requested. CP alone computes the two-month trigger date and its cutoff in the event timezone. An event that has ended must not generate a new suggestion notification.

### HTTP-14 / PP-07a response · Notifications

`GET /api/v1/notifications?cursor=...&limit=10` returns the authenticated customer's notifications only. Response:

```json
{
  "data": {
    "items": [
      {
        "notificationId": "n-1",
        "eventId": "e-1",
        "favoriteId": "f-1",
        "title": "Rooms suggested for Example City Festival",
        "message": "Two accommodation options are available in the event city.",
        "event": {
          "name": "Example City Festival",
          "city": "hcmc",
          "country": "VN",
          "startsAt": "2027-03-20T01:00:00Z",
          "endsAt": "2027-03-21T15:00:00Z"
        },
        "suggestedProviders": [
          {
            "providerId": "p-1",
            "name": "Example Hotel",
            "category": "HOTEL",
            "logoUrl": "https://cdn.example.com/p-1.webp",
            "pricePerNight": { "amount": 8500, "currency": "USD" },
            "overallRating": 4.6
          }
        ],
        "searchLink": "/search?country=VN&city=hcmc",
        "isRead": false,
        "createdAt": "2027-01-20T01:00:00Z"
      }
    ],
    "nextCursor": null
  }
}
```

CP consumes the correlated `event.suggestions.response` from `rs.cp.event.favorite.response`. It matches `correlationId`, `favoriteId` and `eventId` to the saved request, then checks that the original favourite is active and that Premium eligibility and event timing still qualify. Resolve the recipient within CP. Skip replies for removed favourites, including when the customer has saved the same event again under a new ID. Store one customer-scoped notification before pushing through WebSocket or server-sent events. An offline customer can read the persisted notification at the next login.

`PATCH /api/v1/notifications/{notificationId}/read` marks the notification as read for its owner and returns `200 OK`. A different customer must not be able to read or modify it; return `404` or `403` according to the agreed resource-visibility policy.

## 8. Booking and payment flow (shared CP ↔ PP contract)

### 8.1 Shared baseline and ownership

**Booking baseline:** `PP-08 quote + inventory hold → CP verified pay-now payment → PP-04 reservation`. This is the normal Medium/direct-payment flow. Escrow is a separate capability-gated path (committed for M2, §8.15) and must not be a prerequisite for the baseline.

- **CP owns the payer side:** merchant account configuration, VNPAY/PayPal adapters, checkout creation, callback/webhook verification, payment transaction ledger, and execution of PSP payment operations requested by PP.
- **PP owns the resource side:** quote pricing, nightly inventory hold, final reservation decision, booking status, receptionist approval, cancellation decision, and the business decision to request a refund/void/release/payout for an accepted booking.
- **PP decides; CP executes:** PP-09 is a command to CP. CP Payment Service makes the PSP API call using the original merchant/provider transaction. CP-05 reports the final verified operation result to PP. PP never calls a PSP directly and CP never decides whether an accepted reservation should be cancelled or released.
- **Definitive pre-reservation rejection:** if PP rejects PP-04, there is no `bookingId`. PP persists a definitive `REJECTED` order decision. CP verifies it through the PP-04 response or PP-06b lookup, then CP returns the already-paid amount through the original merchant. PP-09 is not used because it requires an accepted booking ID.
- **No timeout compensation:** a timeout or `UNKNOWN` order decision is reconciliation only. Neither team may refund, void, create a second reservation, or perform a second capture based only on a timeout.

### 8.2 PP-08 · Quote, price and inventory hold

CP sends `booking.quote.request` to `rs.pp.booking.request`. Required payload:

```json
{
  "quoteRequestId": "qr-001",
  "customerId": "c-9",
  "platformId": "platform-14",
  "roomId": "r-3",
  "checkIn": "2027-01-10",
  "checkOut": "2027-01-12",
  "quantity": 1,
  "adults": 2,
  "children": 0
}
```

PP resolves `roomId → branchId → branchShard` internally. It returns `quoteId`, `quoteRequestId`, `branchId`, `providerId`, `platformId`, `roomId`, date/guest/quantity echo, membership, discount, total amount, currency, `expiresAt`, and `inventoryHoldStatus: HELD`. The quote holds the requested quantity on every night in the half-open interval `[checkIn, checkOut)` until `expiresAt`.

**Quote idempotency:** `quoteRequestId` is generated once by CP for one immutable quote request. A retry with the same ID and same canonical request body returns the same `quoteId`, same expiry and same hold. Reusing the ID with a different body returns `409 IDEMPOTENCY_CONFLICT`. A customer changing room, dates, quantity or guests must create a new `quoteRequestId`.

**Inventory concurrency:** PP must create the hold atomically for every requested night. Competing requests for the last available unit cannot both receive `HELD`. PP-04 atomically converts the active hold into one reservation; no gap is allowed between releasing the hold and reserving inventory. At expiry, PP releases the hold automatically. PP-10 lets CP release a hold early only after explicit abandonment or definitive order closure with no pending/unknown payment attempt; a definitive failed/expired attempt alone does not release the hold while retry/switch remains possible. PP-10 is idempotent and cannot release a hold already converted to a booking.

**Late payment:** if payment is verified only after `expiresAt`, PP-04 returns definitive `QUOTE_EXPIRED` and does not create a reservation. CP then performs one compensation return against the original payment after the definitive rejection is established. A still-active quote can be used only with the same quote/order payload.

### 8.3 HTTP-18 / PP-08 · Request a booking quote

`POST /api/v1/booking-quotes` requires a signed-in customer and returns PP's quote through the CP booking service. Return `200 OK` with the quote, or `409 QUOTE_NOT_AVAILABLE` (PP `ROOM_NOT_AVAILABLE`) / `422 QUANTITY_EXCEEDS_GUESTS` / `422 GUESTS_EXCEED_CAPACITY` (PP-08 errors, PP v0.6 §4.3). `checkOut` must be later than `checkIn`; quantity must be positive and no greater than adults + children, and `quantity × capacity` must cover adults + children. PP checks both once for the stay. The UI displays the authoritative total, currency, any conversion disclosure and expiry returned by CP/PP.

### 8.4 HTTP-19 · Create an order and begin pay-now checkout

`POST /api/v1/bookings` requires `Idempotency-Key`. The request includes `quoteId`, `quoteRequestId`, and `paymentProvider: VNPAY|PAYPAL`. CP creates exactly one `orderId` and one first `cpPaymentId` for this idempotency key, then starts the selected provider's **pay-now** flow. A response can be:

```json
{
  "data": {
    "orderId": "o-1",
    "cpPaymentId": "pay-1",
    "quoteId": "q-1",
    "paymentProvider": "PAYPAL",
    "orderStatus": "PAYMENT_PENDING",
    "paymentStatus": "PAYER_ACTION_REQUIRED",
    "checkoutUrl": "https://provider-checkout.example/redirect",
    "expiresAt": "2026-12-02T15:20:00Z"
  }
}
```

Return `202 Accepted`. The `checkoutUrl` is the provider-hosted continuation URL. The browser return page displays the status retrieved from CP. The Payment Service sets `PaymentTransactionStatus=SUCCEEDED` only after it verifies the PSP result server-side.

**Gateway-specific baseline:**
- **VNPAY PAY:** CP creates and signs the payment URL. A verified IPN is the primary server callback evidence; validate signature, merchant reference, amount, currency and transaction result, then query VNPAY if the callback is absent, delayed or conflicting. The browser Return URL is display-only. VNPAY's standard PAY flow is not treated as manual authorization/capture. Currency and merchant capability must be enabled in CP configuration; show an explicit VND/FX quote before redirect when converting a non-VND quote.
- **PayPal:** CP creates an Orders v2 order with pay-now `intent=CAPTURE`. After buyer approval, CP performs the capture server-side and waits for a completed capture or verified query/webhook result. `PENDING` is not success.

Once an attempt is verified successful and meets the quote eligibility rules below, CP Payment atomically records the order's **winning payment attempt** and queues its internal Kafka event in the Payment outbox. CP Booking consumes that event idempotently, sets `OrderStatus=PAYMENT_VERIFIED` and durably queues PP-04 with the shared top-level capture evidence. PP-04 is sent once logically. Retries reuse the same `orderId`, `quoteId`, `cpPaymentId`, capture reference, idempotency key and canonical payload.

The Gateway routes `POST /api/v1/bookings/{orderId}/payment-attempts` (HTTP-30) to CP Payment with precedence over the general Booking route. Apply the customer JWE and `Idempotency-Key` checks on HTTP-30.

**Failed attempts and provider switching — corrected v0.4 rule:**
- If an attempt is definitively `FAILED` or `EXPIRED` and the quote remains `HELD` and unexpired, CP does **not** send PP-10. The customer may retry or switch provider on the same order/quote.
- Repeating `POST /bookings` with the same `Idempotency-Key` and same body returns the same order and same first payment attempt; it does not create another checkout.
- To switch provider after a prior attempt is definitively `FAILED` or `EXPIRED`, call HTTP-30 with a new `Idempotency-Key`. CP creates a new `cpPaymentId` but retains the same `orderId`, `quoteId` and `quoteRequestId` while the PP hold remains active.
- A new attempt is rejected with `409 PAYMENT_ATTEMPT_IN_PROGRESS` while any attempt is `PAYER_ACTION_REQUIRED`, `PAYMENT_PENDING` or `UNKNOWN_REQUIRES_RECONCILIATION`; first reconcile that attempt. This avoids parallel checkout sessions with unknown charge outcomes.
- A new attempt is rejected with `409 PAYMENT_ALREADY_SUCCEEDED` after a winning attempt exists, or `409 BOOKING_SUBMISSION_STARTED` after PP-04 has been sent.
- **Hold release:** CP sends PP-10 only when the customer explicitly abandons checkout, or the CP order is definitively closed and no payment attempt is pending/unknown. A failed/expired attempt alone is not sufficient. The PP expiry worker releases the hold at `expiresAt`; CP must not extend the PP expiry locally.
- If the quote has expired or has been released, HTTP-30 returns `409 QUOTE_EXPIRED`; the customer must request a new quote and create a new order.

**Late/duplicate successful callback:** a callback is verified even if it arrives after a local `FAILED`/`EXPIRED` state. CP must not ignore a real charge. It records the verified charge as a late outcome, then atomically applies this rule:
1. If no attempt has won, the quote is still `HELD`, and PP-04 has not been submitted, the first verified success may win; any later success from another attempt is returned as a duplicate charge.
2. If another attempt has already won or PP-04 has been submitted/accepted, the late success cannot replace the winner and cannot trigger PP-04. CP starts exactly one compensation return for the late charge after verifying that charge with the PSP.
3. If the quote has expired, CP attempts/retries the same PP-04 only to obtain the authoritative PP decision. PP must return definitive `REJECTED / QUOTE_EXPIRED` with `bookingId=null`; only then does CP compensate the late charge. If the PP outcome is `UNKNOWN`, CP remains in reconciliation and does not return funds based on timeout.
4. If two attempts both succeed before the winner decision is committed, the CP Payment Service uses an atomic compare-and-set/unique winner constraint on `orderId`. Exactly one payment attempt wins; all other verified charges are logged and compensated once.

The compensation for an order definitively rejected before a reservation exists uses the original merchant transaction and is tracked separately from PP-09. Timeout/unknown outcomes never authorize compensation.

### 8.5 PP-04 · Create reservation after verified payment

CP publishes `booking.create.request` to `rs.pp.booking.request`. Use this **single shared payload shape** in both contracts. `captureReference` is a top-level field; do not nest it under `payment`.

```json
{
  "messageId": "m-book-1",
  "correlationId": "order-o-1",
  "type": "booking.create.request",
  "timestamp": "2026-12-01T15:03:00Z",
  "attempt": 1,
  "payload": {
    "orderId": "o-1",
    "quoteId": "q-1",
    "quoteRequestId": "qr-001",
    "customerId": "c-9",
    "customerName": "Example Customer",
    "customerEmail": "customer@example.com",
    "platformId": "platform-14",
    "providerId": "p-1",
    "branchId": "br-1",
    "roomId": "r-3",
    "membership": "PREMIUM",
    "checkIn": "2027-01-10",
    "checkOut": "2027-01-12",
    "quantity": 1,
    "adults": 2,
    "children": 0,
    "totalAmount": { "amount": 12000, "currency": "USD" },
    "paymentProvider": "PAYPAL",
    "cpPaymentId": "pay-1",
    "paymentStatus": "SUCCEEDED",
    "captureReference": "PAYPAL-CAPTURE-ID-1",
    "merchantReference": "o-1",
    "baseAmount": { "amount": 12000, "currency": "USD" },
    "gatewayAmount": { "amount": 12000, "currency": "USD" },
    "fxQuoteId": null,
    "fxRate": null,
    "paidAt": "2026-12-01T15:03:00Z",
    "idempotencyKey": "booking-o-1-v1"
  }
}
```

`captureReference` is the normalized successful PSP transaction/capture reference (for VNPAY, the transaction reference accepted by the VNPAY merchant result; for PayPal, the completed capture ID). PP trusts only the CP broker identity for the assertion `paymentStatus=SUCCEEDED` or `CAPTURED_HELD`, then checks required fields, quote binding, order binding and amount/currency equality against the PP quote. PP must not call VNPAY/PayPal directly. `branchId` and `providerId` are echoed from PP-08 and revalidated by PP against its own room/branch directory.

**`paymentStatus` by path (R7).** Pay-now sends `SUCCEEDED`. Escrow sends `CAPTURED_HELD`: the payment is captured into the platform merchant account and held until PP requests `RELEASE`, or `REFUND` on cancellation, through PP-09. CP sends `CAPTURED_HELD` only for a provider with escrow enabled in CP's payment configuration. PP stores the value in its payment mirror (`payment.status` in PP-04 and PP-06b replies and CP-01 snapshots stays `CAPTURED_HELD` until `RELEASE` succeeds) and uses it to choose the PP-09 operation; any other value is rejected as `PAYMENT_MISMATCH`. A `CAPTURED_HELD` payment is already captured, so `VOID` never applies to it; cancellation uses `REFUND`.

PP records the definitive decision under `(platformId, orderId)` (PP's `platform_code`; there is no `partnerId`, R2) before replying. For `ACCEPTED`, it atomically converts the unexpired quote hold into a reservation, returns `bookingId`, `bookingStatus=PENDING`, `reservationVersion=1`, route/review metadata and a payment mirror with the CP references. For definitive `REJECTED`, it stores the order decision with `bookingId=null`; no reservation/payment row is created. The stored rejection reason is one of PP's decision codes (PP v0.6 §4.5): `QUOTE_NOT_FOUND`, `QUOTE_EXPIRED`, `QUOTE_MISMATCH`, `QUOTE_ALREADY_USED`, `PAYMENT_MISMATCH`, `CAPTURE_ALREADY_USED` or `ROOM_NOT_FOUND`. Envelope errors (`VALIDATION_ERROR`, `IDEMPOTENCY_CONFLICT`, `TEMPORARILY_UNAVAILABLE`) are not decisions: CP never compensates on them and resolves the order by resending PP-04 or by PP-06b.

### 8.6 Paid order rejected before reservation — CP compensation

When PP-04 returns `REJECTED`, CP must persist the rejection, verify that the same `orderId` is definitively `REJECTED` (PP-04 reply is sufficient; PP-06b is the recovery path if the reply was lost), and start **one** compensating refund/void against the original CP payment and original merchant. Track it by `orderId + cpPaymentId + compensationOperationId`; use the PSP's idempotency facility where available. No `bookingId` is required or invented. The customer sees `BOOKING_REJECTED` plus `COMPENSATION_PENDING`, then `COMPENSATED` or `COMPENSATION_FAILED` after a verified PSP result.

If PP-04 times out or PP-06b returns `UNKNOWN`, CP keeps `RECONCILIATION_REQUIRED`; it does not refund, void, resubmit with a new orderId, or mark the order rejected. Retry PP-04 with the same business fields/idempotency key or call PP-06b until a definitive decision is obtained. If a late acceptance appears, CP links that booking and does not compensate.

### 8.7 PP-06a and PP-06b · List vs. order lookup

- **PP-06a** `booking.list.request` is only for listing a customer's bookings with pagination. It uses `platformId`, `customerId`, optional `statuses` filter and `PageInput`; it must not be used to recover an order decision.
- **PP-06b** `booking.lookup.request` is only for reconciliation by `platformId + customerId + orderId`. It returns `orderDecision: ACCEPTED|REJECTED|UNKNOWN`, `bookingId` nullable, PP reservation snapshot if accepted, and definitive `error` if rejected. It returns no booking ID for a rejected order.

A PP-04 timeout is recovered using PP-06b. `UNKNOWN` is non-terminal and must not trigger payment compensation. If PP-06b says `ACCEPTED`, CP adopts the returned booking projection and does not capture or refund again. If `REJECTED`, CP may compensate once. If `UNKNOWN`, CP remains in reconciliation and retries lookup with backoff.

### 8.8 PP-09 and CP-05 · PP decides, CP executes PSP operations

**Ownership rule: PP decides the business outcome; CP Payment Service executes the configured PSP operation.** PP-09 is only for an accepted PP booking (`bookingId` required). It must not be used for a paid order rejected before reservation; in that case PP stores `orderDecision=REJECTED`, `bookingId=null`, and CP compensates by `orderId + cpPaymentId` only after PP-04/PP-06b confirms the rejection.

PP publishes `payment.operation.request` to `rs.cp.payment.command.request`. The v0.6 payload is below; `providerId` replaces the v0.5 `sourceAccountReference` and `recipientReference` (R4):

```json
{
  "messageId": "m-op-1",
  "correlationId": "corr-op-1",
  "type": "payment.operation.request",
  "timestamp": "2026-12-02T10:00:00Z",
  "attempt": 1,
  "payload": {
    "operationId": "op-return-1",
    "idempotencyKey": "pp-booking-b-1-return-v1",
    "orderId": "o-1",
    "bookingId": "b-1",
    "cpPaymentId": "pay-1",
    "paymentProvider": "PAYPAL",
    "operation": "RETURN_PAYOUT",
    "sourceAccountOwner": "PP_PROVIDER_ACCOUNT",
    "providerId": "p-1",
    "originalCaptureReference": "PAYPAL-CAPTURE-ID-1",
    "amount": { "amount": 12000, "currency": "USD" },
    "reasonCode": "PROVIDER_CANCELLED"
  }
}
```

**Operation semantics:**

| Operation | Meaning | Use |
|---|---|---|
| `VOID` | Cancel an uncaptured authorization | Only when the payment attempt is authorized but not captured and the provider supports void. |
| `REFUND` | Reverse all/part of the original captured payer transaction | Pre-reservation compensation after definitive PP rejection; cancellation of an escrow booking whose payment is `CAPTURED_HELD` and not yet released; or only where the approved cancellation policy explicitly says refund the original capture. Requires `originalCaptureReference`. |
| `RETURN_PAYOUT` | A separate return transfer from the provider/beneficiary-side account to the customer | **Medium accepted-booking cancellation path described by PP-MONEY-M02.** Requires `sourceAccountOwner` and `providerId`; CP resolves the source account and the customer recipient (R4). It is not a refund of the original capture. |
| `RELEASE` | Transfer held/captured marketplace funds to an approved provider/seller account | Escrow path only (§8.15). |
| `PAYOUT` | Move funds from a platform/connected account to a bank account | Escrow/marketplace path only; not the customer return. |
| `QUERY` | Query an uncertain PSP operation without moving funds | Reconciliation only. |

`RETURN_PAYOUT` is included because the reviewed Medium requirement describes a separate provider-to-customer transfer. **It is not enabled for production or treated as supported by VNPAY/PayPal by default.** Before freeze, Team 13 and Team 14 must agree (a) who owns the source merchant/account, (b) how CP Payment Service is authorised to execute it, (c) how Team 13 registers each provider's source account with CP, and (d) whether the selected VNPAY/PayPal sandbox and merchant account support the transfer. If the provider cannot support it, the contract must be amended by joint agreement (and, if required, lecturer approval) to use a documented alternative. Do not silently map `RETURN_PAYOUT` to `REFUND`.

**Account resolution (R4).** CP Payment derives `platformId` from the trusted accepted-booking binding supplied by CP Booking. Before a PSP operation, match the command's `orderId`, `bookingId`, `cpPaymentId`, `providerId`, and `paymentProvider` to that binding and its winning payment attempt. CP Booking obtains the binding from its verified PP-04 or PP-06b outcome and shares it through CP's internal service boundary. Payment keeps the binding with the operation for retries, and PP correlates CP-05 through its stored `operationId`. PP-09 and CP-05 preserve the shared wire payloads.

CP resolves the customer recipient from the winning `cpPaymentId` and looks up any required provider source or payout account by `(platform_code, pp_provider_id, gateway)`, using the bound `platformId`, `providerId`, and `paymentProvider`. Team 13 registers each account reference with Team 14 outside Kafka. Store account references securely. If the accepted-booking binding has not arrived, keep the operation `PENDING` for reconciliation. Reject a mismatched binding before calling the PSP. For a valid binding with no verified account or capability, return `UNSUPPORTED` when that provider account is required. PP preserves its cancellation decision and shows the customer the actual return status.

**Acknowledgement:** CP replies on `rs.pp.payment.command.response` with type `payment.operation.acknowledged`, including `operationId`, `idempotencyKey`, `status=PENDING|SUCCEEDED|FAILED|UNSUPPORTED|UNKNOWN_REQUIRES_RECONCILIATION`, and optional `providerOperationReference` / `failureCode`. `PENDING` and `UNKNOWN_REQUIRES_RECONCILIATION` are not final. PP must not mark the financial return complete from those states.

**Final result (CP-05):** after a verified final PSP result, CP publishes `payment.operation.result` to `rs.pp.payment.command.result`, keyed by `operationId`, with `operationId`, `idempotencyKey`, `orderId`, `bookingId`, `cpPaymentId`, `paymentProvider`, `operation`, `sourceAccountOwner`, `providerId`, `providerOperationReference`, `amount`, `currency`, `status`, `failureCode`, and `completedAt`. CP uses a durable outbox; PP deduplicates by `operationId` and updates its `payment` / `payment_operation` mirror. `REFUND`, `RETURN_PAYOUT`, `RELEASE` and `PAYOUT` have distinct reference fields and must not overwrite one another. Same operationId/key + same payload returns the stored result; same key with changed payload returns `IDEMPOTENCY_CONFLICT`.

### 8.9 PP-10 · Release an unused quote hold

PP-10 is only for an unused quote hold that the customer explicitly abandons or a CP order that has been definitively closed with no payment attempt pending or unknown. A definitive `FAILED`/`EXPIRED` payment attempt alone does **not** cause PP-10 while the customer can still retry or switch provider. The quote remains `HELD` until its original `expiresAt`.

Request payload: `quoteId`, `quoteRequestId`, `customerId`, `reasonCode` (`CUSTOMER_ABANDONED`, `ORDER_CLOSED_NO_PAYMENT`, `ADMIN_ABORTED`), and `idempotencyKey`. PP releases the hold only if still `HELD`; if already converted or expired, it returns the current state without altering a reservation. PP automatically releases at `expiresAt`, even if PP-10 never arrives. The hold is never extended by CP. A paid order rejected after expiry is handled by the definitive PP-04/PP-06b decision and CP compensation, not by PP-10.

### 8.10 Status models and booking groups

Keep three status dimensions separate:

1. **CP order status:** `PAYMENT_PENDING`, `PAYMENT_VERIFIED`, `BOOKING_SUBMISSION_PENDING`, `BOOKING_ACCEPTED`, `BOOKING_REJECTED`, `COMPENSATION_PENDING`, `COMPENSATED`, `COMPENSATION_FAILED`, `RECONCILIATION_REQUIRED`.
2. **PP reservation status (wire):** `PENDING`, `APPROVED`, `CANCELLED_BY_CUSTOMER`, `CANCELLED_BY_PROVIDER`, `COMPLETED`. CP display map: `PENDING→PENDING`, `APPROVED→CONFIRMED`, either cancellation→`CANCELLED`, `COMPLETED→COMPLETED`. A definitive `OrderDecision` `REJECTED` has no reservation and displays as `REJECTED` (R3).
3. **Payment transaction/operation status:** use §1.4 values. `FAILED` and `EXPIRED` are terminal transaction states; `UNKNOWN_REQUIRES_RECONCILIATION` is not terminal and never displays as paid/refunded. A refund remains `REFUND_PENDING` until PSP final success. A Medium `RETURN_PAYOUT` remains `PENDING` until CP-05 reports a verified final result; cancellation does not mean the return has completed.

`GET /api/v1/bookings` groups each accepted booking exactly once, using the property's local timezone and exclusive `checkOut` boundary:

1. `NOT_REVIEWED`: the authoritative `reviewEligibleFrom` has been reached, PP's current `reviewEligibilityStatus` is `ELIGIBLE`, the reservation is not cancelled, and no active review exists. This takes precedence during the stay.
2. `PENDING_AND_ACTIVE`: reservation is `PENDING` or `APPROVED` and the property-local date is before `checkOut`, unless it qualifies for `NOT_REVIEWED`. A reservation with `reviewEligibilityStatus=NOT_ELIGIBLE` cannot enter `NOT_REVIEWED`.
3. `PAST`: the property-local date is on/after `checkOut`, the order was rejected, or the reservation is cancelled/otherwise terminal, subject to the agreed cancellation grouping rule.

CP must not derive review eligibility from `reviewEligibleFrom` alone. A current PP snapshot must confirm the reservation is still eligible. PP cancellation/rejection outcomes override any older eligible snapshot by `reservationVersion`.

Unpaid orders with no PP reservation are not listed as paid bookings. Provider approval maps to `CONFIRMED`; it does not map to `COMPLETED` until the stay itself is complete.

### 8.11 CP-01 · Versioned booking outcome and review evidence

PP publishes `booking.outcome.changed` after committing each reservation/payment decision. Use `bookingId` as Kafka key and monotonically increasing `reservationVersion`. Payload:

```json
{
  "messageId": "m-outcome-1",
  "type": "booking.outcome.changed",
  "timestamp": "2026-12-01T15:10:00Z",
  "payload": {
    "bookingId": "b-1",
    "orderId": "o-1",
    "customerId": "c-9",
    "platformId": "platform-14",
    "providerId": "p-1",
    "branchId": "br-1",
    "reservationVersion": 2,
    "status": "APPROVED",
    "reviewEligibleFrom": "2027-01-10T00:00:00+07:00",
    "reviewEligibilityStatus": "ELIGIBLE",
    "propertyTimeZone": "Asia/Ho_Chi_Minh",
    "payment": {
      "paymentProvider": "PAYPAL",
      "cpPaymentId": "pay-1",
      "status": "SUCCEEDED",
      "captureReference": "PAYPAL-CAPTURE-ID-1",
      "releaseReference": null,
      "refundReference": null,
      "returnPayoutReference": null,
      "returnPayoutStatus": "NOT_REQUIRED",
      "payoutReference": null
    },
    "updatedAt": "2026-12-01T15:10:00Z"
  }
}
```

PP emits `platformId`, `providerId`, `branchId`, `reviewEligibleFrom`, `propertyTimeZone` and `reservationVersion` on the event and PP-06b accepted lookup. CP Booking consumes CP-01 and persists only snapshots newer than the stored version. It supplies the verified projection to CP Rating over Kafka. When verified order identity exists, CP Booking can refresh incomplete or stale evidence via PP-06b. CP Rating routes reviews through `review_directory.provider_review_shard` by `(platformId, providerId)`. PP resolves a booking or room to `branchId` and then queries its branch's shard.

### 8.12 CP-UI-08 / CP-PBI-051 · Live booking updates

After durable event processing and notification persistence, CP sends a customer-scoped STOMP message to `/user/queue/booking-updates`. REST remains the source of truth; reconnecting clients reload through `GET /bookings`. Deduplicate by event `messageId` and only apply a higher `reservationVersion`.

### 8.13 CP-UI-09 / CP-PBI-052 · Customer cancellation

`POST /api/v1/bookings/{bookingId}/cancellation` requires `Idempotency-Key`. CP stores the request and sends PP-05 with `cancellationId`, `platformId`, `bookingId`, `customerId` and optional `reason`. PP deduplicates on `(platformId, cancellationId)`, decides whether the booking can be cancelled and, if accepted, records the reservation as cancelled.

| Payment path | PP-09 operation for an accepted cancellation |
|---|---|
| Medium pay-now (PP-MONEY-M02) | `RETURN_PAYOUT` from the provider or beneficiary account to the customer, subject to verified account and PSP capability. Substituting a refund of the original capture requires joint approval and lecturer approval where required. |
| Escrow still held (`CAPTURED_HELD`) | `REFUND` using `originalCaptureReference` once CP verifies that funds are still held. A release with an uncertain outcome must be reconciled first. |
| Escrow already released | Apply the agreed after-release policy in D18. Keep this path capability-disabled until that policy is agreed. |

CP executes the supported operation and reports its verified outcome through CP-05. The booking remains `CANCELLED` while the financial return is pending, failed, or unsupported. If PP rejects cancellation, the existing reservation and payment states remain authoritative. Show the cancellation and financial outcome separately.

### 8.14 CP-PBI-053 · Booking confirmation email

After PP emits `APPROVED` and CP maps it to customer-facing `CONFIRMED`, the Notification Service sends one confirmation email through Resend. Send it at confirmation. Pending, rejected and cancelled reservations are ineligible. Deduplicate by `(bookingId, templateCode)` and retry temporary delivery errors up to three times. Preserve the authoritative booking and payment states if email delivery fails. Deployment requires a verified CP sending domain and a sending credential for the target environment.

### 8.15 Escrow — separate capability-gated flow (committed for M2)

Escrow is not the Medium booking baseline. It may be enabled only when CP and PP agree the merchant account, provider capabilities, quote hold duration, held-funds evidence, release/payout ownership and refund-after-release rules. The escrow path is `quote/hold → authorize → capture before PP review → PP-04 with paymentStatus=CAPTURED_HELD → PP accepts booking → PP requests RELEASE/PAYOUT through PP-09 → CP executes PSP operation → CP-05 final result`. PayPal authorization/capture and VNPAY pre-authorization must each be validated in the actual merchant sandbox. If a gateway only supports pay-now, it remains available for the baseline but not escrow. A release is not a refund; payout is not release.

## 9. Reviews and rating statistics

CP owns reviews and all rating calculations. A review applies to a **provider**, not to an individual room. PP provides booking evidence over Kafka. A customer can submit a provider review from the first eligible local day of the stay, subject to the final agreed PP eligibility field/timezone rule.

### HTTP-23 · List provider reviews

`GET /api/v1/providers/{providerId}/reviews?cursor=...&limit=10`

Returns active, non-archived reviews only. Response:

```json
{
  "data": {
    "items": [
      {
        "reviewId": "rev-1",
        "customerName": "Guest A",
        "overall": 5,
        "comment": "Easy check-in.",
        "createdAt": "2026-11-18T09:00:00Z"
      }
    ],
    "nextCursor": null
  }
}
```

The display name must be CP-approved for public review display. Do not expose email, phone, passport, internal account identifiers or hidden profile data.

### HTTP-24 · Get review preset options

`GET /api/v1/review-options?category=SERVICE&stars=4`

Returns the preset feedback choices available for the selected category and star group. The options are CP-managed configuration data and must have stable `optionId` values because reviews store selected option identifiers.

Response example:

```json
{
  "data": {
    "category": "SERVICE",
    "starGroup": "4-5",
    "options": [
      { "optionId": "svc-high-1", "label": "Quick service" },
      { "optionId": "svc-high-2", "label": "Convenient service" }
    ]
  }
}
```

### HTTP-25 · Write a provider review

`POST /api/v1/providers/{providerId}/reviews`

Request:

```json
{
  "sourceBookingId": "b-1",
  "overall": 4,
  "comment": "The room was clean and check-in was easy.",
  "categoryRatings": [
    {
      "category": "SERVICE",
      "score": 4,
      "selectedOptionIds": ["svc-high-1"]
    },
    {
      "category": "FRIENDLINESS",
      "score": 5,
      "selectedOptionIds": ["friend-high-1"]
    },
    {
      "category": "ROOM",
      "score": 4,
      "selectedOptionIds": []
    }
  ]
}
```

`sourceBookingId` is the PP booking reference and is an external ID, not a CP foreign key to a PP table. The customer does not submit `orderId`. CP first loads its own booking projection by `sourceBookingId` and verifies that the projection belongs to the authenticated customer and the requested `providerId` (and `platformId`). CP obtains the authoritative `orderId` from that verified projection. If the projection is not present yet, CP returns `503 BOOKING_PROJECTION_NOT_READY` with `retryable=true`; it waits for the CP-01 outcome to be durably consumed and does not guess an order ID or ask PP to search by bookingId.

When the projection exists but eligibility evidence is missing or stale, CP Rating requests a refresh from CP Booking over Kafka. CP Booking calls PP-06b with the verified `(customerId, orderId)` and returns the verified projection to Rating. Verify that PP's response `bookingId` equals `sourceBookingId` and that the matching customer, provider and platform have a qualifying `APPROVED` or `COMPLETED` stay with `reviewEligibilityStatus=ELIGIBLE` and an effective `reviewEligibleFrom`. Return a retryable evidence-unavailable error for `UNKNOWN` or stale, incomplete or mismatched evidence. Return `409 REVIEW_NOT_ELIGIBLE` for a verified ineligible stay. CP persists the latest `reservationVersion` and routes the review shard by `(platformId, providerId)`. A review's Overall score is independent of its subcategory scores.

Response `201 Created`:

```json
{
  "data": {
    "reviewId": "rev-1",
    "providerId": "p-1",
    "sourceBookingId": "b-1",
    "overall": 4,
    "createdAt": "2026-11-27T02:30:00Z"
  }
}
```

Validation rules:

- `overall` must be an integer from 1 to 5.
- `comment` is optional and limited to 1,000 words.
- `SERVICE`, `FRIENDLINESS` and `ROOM` are independent subcategory scores from 1 to 5. Whether all or some category ratings are optional is a pending CP decision; the backlog proposal is optional.
- For each supplied category score, selected preset options must belong to that category and its star group. A maximum of two options can be selected for one category. Overall has no preset options.
- A review is provider-level; CP must not require a PP room ID as the review target.
- If the CP booking projection has not arrived, return `503 BOOKING_PROJECTION_NOT_READY` (`retryable=true`); never call PP-06b without a verified `orderId`.
- If PP confirms a cancelled/rejected reservation or `reviewEligibilityStatus=NOT_ELIGIBLE`, return `409 REVIEW_NOT_ELIGIBLE`. If PP returns UNKNOWN or evidence is stale/unavailable, return `503 REVIEW_EVIDENCE_UNAVAILABLE`.

### HTTP-26 · List my reviews

`GET /api/v1/reviews/me?cursor=...&limit=10`

Returns only the authenticated customer's active reviews, newest first. Archived reviews are excluded.

### HTTP-27 · Edit or archive own review

`PATCH /api/v1/reviews/{reviewId}` accepts the same editable fields as HTTP-25 (except provider and source booking references cannot be changed). Only the review owner may edit. Reviews remain editable after submission, subject to validation.

`DELETE /api/v1/reviews/{reviewId}` archives the review instead of hard-deleting it. Store the original review ID, customer ID, provider ID, and source booking reference in the archive. The archived review must disappear from active review lists and must be excluded from all subsequent rating statistics.

### CP-02 · Respond to provider rating-statistics request

PP publishes `rating.stats.request` on `rs.cp.rating.request`. Request contains `platformId`, `providerId` and `metrics`, where `metrics` is an array of `OVERALL`, `SERVICE`, `FRIENDLINESS`, and/or `ROOM`. CP calculates the requested statistics from active reviews only and replies on `rs.cp.rating.response` with the same `correlationId` and `attempt`.

Response data follows PP contract v0.6 §6:

```json
{
  "providerId": "p-1",
  "overall": { "average": 4.6, "count": 10 },
  "subcategories": {
    "SERVICE": {
      "average": 4.2,
      "count": 10,
      "presetOptions": [
        {
          "optionId": "svc-high-1",
          "label": "Quick service",
          "starGroup": "4-5",
          "count": 4,
          "percentage": 50
        }
      ]
    }
  }
}
```

A zero-count rating returns `count: 0` and `average: null`. CP calculates Overall independently and calculates every requested subcategory separately. PP displays these CP-provided figures and does not recalculate them.

**CP decision D8 — preset percentage denominator.** The shared CP/PP v0.3 proposal is: for a preset option in a star group, percentage = count selecting that option / all active reviews with a rating in that subcategory's same star group, including reviews that selected no preset option. A zero denominator returns 0. Confirm this denominator, rounding precision and stable option labels/IDs with PP before implementation.

### CP-03 · Respond to provider review-list request

PP publishes `review.list.request` on `rs.cp.rating.request` with `platformId`, `providerId` and `PageInput` (R1). CP returns only active reviews for that `(platformId, providerId)`, excluding archived reviews, on `rs.cp.rating.response`:

```json
{
  "data": {
    "items": [
      {
        "reviewId": "rev-1",
        "customerName": "Guest A",
        "overall": 5,
        "comment": "Easy check-in.",
        "createdAt": "2026-11-18T09:00:00Z"
      }
    ],
    "nextCursor": null
  }
}
```

CP and PP must agree whether comments are included in all review-list responses, whether the display name is masked, and the authorization scope for the provider requesting the review list.

### CP-04 · Respond to customer membership request

PP publishes `membership.get.request` on `rs.cp.customer.request` with `customerId`. CP returns the membership evaluated at the time of the request on `rs.cp.customer.response`:

```json
{
  "data": {
    "customerId": "c-9",
    "membership": "PREMIUM",
    "premiumUntil": "2027-11-27T02:00:00Z"
  }
}
```

Unknown customer returns `CUSTOMER_NOT_FOUND`. CP must calculate current status from its membership record; PP must not infer Premium status from a stale booking or frontend value.

## 10. Data ownership and persistence notes

Team 14 runs **PostgreSQL in Docker Compose** (DEP-M02). The shared cluster on **Machine 1** hosts the databases of non-sharded services and the Identity and Rating shard directories. Account and review data live in dedicated PostgreSQL shard instances on **Machines 1 and 2**. Each service owns its databases, database roles, connection strings and migrations (BE-U03). Identity and Rating configure distinct data sources for their directory and each shard.

| Owner | PostgreSQL placement | Persistence responsibility |
|---|---|---|
| CP Identity Service | `identity_directory` on Machine 1's shared cluster. Dedicated account shards on Machines 1 and 2. | Customer profile, authentication identities, activation and sessions. Place accounts by `country_of_residence`. The directory owns globally unique `email_normalized` and `phone_e164` lookup keys. Redis caches email routes. |
| CP Rating Service | `review_directory` on Machine 1's shared cluster. Dedicated review shards on Machines 1 and 2. | `provider_review_shard` maps `(platform_code, pp_provider_id)` to one shard, including providers with zero reviews. `review_locator` locates a customer's reviews for My Reviews. Rating owns review, archive and statistics data. |
| CP Booking Service | `booking_db` on Machine 1's shared cluster. | Orders, quote bindings, cancellation requests, idempotency records, verified booking projections and reservation versions. |
| CP Payment Service | `payment_db` on Machine 1's shared cluster. | Payment attempts, winning attempt, PayPal/VNPAY references, deduplicated PSP callbacks, compensation and PP-09 operation records, and the provider account registry keyed by `(platform_code, pp_provider_id, gateway)` for source or payout account references (R4). Store secret references and redacted metadata. |
| CP Membership & Event Service | `membership_db` on Machine 1's shared cluster. | Membership entitlement, regional events, favourites and their notification schedules. The `suggestion_request.favorite_id` FK identifies the original `event_favorite` row. A partial unique index on `(customer_id, event_id)` with `removed_at IS NULL` enforces repeat-save behaviour. |
| CP Notification Service | `notification_db` on Machine 1's shared cluster. | Customer-scoped notifications, delivery state and deduplication keys. |

Use physical foreign keys within a single database. Across databases, shards, services or portals, store logical references and exchange data through Kafka. PP owns its quote holds, authoritative order decisions and reservations, and its payment mirror and operation ledger. PP resolves `roomId` to `branchId` and the owning shard. For CP architecture review, use `RoomScanner-Squad7-Final-PostgreSQL.drawio` and `RoomScanner-diagrams-PostgreSQL-v2.zip`.

Store the separate order, reservation, payment and return states from [§1.4](#14-shared-values-and-types) as PostgreSQL `TEXT` with a `CHECK` for each state's allowed values. Preserve the full values, including `PAYER_ACTION_REQUIRED` and `UNKNOWN_REQUIRES_RECONCILIATION`.

**Persistence needed for safe retries.** Booking stores the authenticated customer's mutation key, the operation scope, the request fingerprint and the replayable result for create and cancel requests. Payment applies the same pattern to HTTP-30. The fingerprint covers the target resource and canonical payload. The same key and fingerprint replay the recorded result within that scope. A different fingerprint yields `409 IDEMPOTENCY_CONFLICT`. In the physical schema, enforce one verified winner per order and commit the Payment outbox record with that winner. Booking persists the PP-04 command with its state change and deduplicates by message and business identity when consuming the winner event.

## 11. Security, resilience and operational requirements

1. **Gateway entry:** all public browser requests enter through Spring Cloud Gateway. Use the configured Redis rate limiter. Current CP backlog defaults are 100 requests per 60 seconds per client IP and 20 login requests per 60 seconds per client IP; confirm and document deployment values.
2. **Authentication:** JWE access token and refresh token; use TLS for all HTTP endpoints. Validate role and ownership in the backend, not only in the frontend.
3. **Service discovery:** services register with Eureka using credentials. Gateway routes to healthy instances and returns a safe `503` when no healthy instance exists.
4. **Kafka:** use distinct CP/PP service identities and ACLs. Use correlation IDs for request/reply, stable business IDs for idempotency, and durable outbox/inbox handling for messages that must not be lost.
5. **Payment safety:** the baseline is pay-now; verify the PSP server-side before PP-04. Escrow authorize/capture/release/payout is a separately gated path, committed for M2. PP-09 commands are idempotent; CP-05 reports terminal PSP results. Never compensate a `UNKNOWN` order or infer refund success from timeout/cancellation request.
6. **Data isolation.** Restrict each PostgreSQL role to the service's databases, including its directory and shard instances where applicable. Use the service-owned directories as the authoritative routing records. Exchange cross-service data through Kafka.
7. **DTO minimization:** return only fields required by the endpoint. Do not expose full persistence models or internal fields to the browser or other portal.
8. **Resilience:** use the CP login circuit breaker as specified in the backlog. Do not translate a technical failure into a business result such as “no search results”, “booking rejected”, or “refund successful”.
9. **Logging:** use message IDs, correlation IDs, order IDs and non-sensitive customer IDs for traceability. Never log passwords, tokens, passport numbers, raw payment data or payment secrets.
10. **Notifications:** booking and event notifications are customer-scoped. Process duplicates idempotently and persist before pushing to connected clients.

## 12. Decisions pending joint review (M1-07)

Team 14 (CP) and Team 13 (PP) still need to approve the proposed shared positions and payloads below. D14 records the CP deployment baseline. Record shared decisions in M1-07 and align both contracts in the same revision.

| ID | Decision required | Proposed shared position |
|---|---|---|
| D1 | Retry timeout/count and idempotency retention. | Initial send + up to 3 resends; 5-second per-attempt timeout, pending confirmation. A write timeout is UNKNOWN and reconciled, never treated as rejection. |
| D2 | Kafka broker identities, ACLs, topic provisioning/retention/DLQ. | Separate CP/PP identities; least-privilege ACLs; CP provisions shared event topics; both teams confirm infra owner. |
| D3 | Search matching and pagination semantics. | Remains existing search decision; not changed by payment alignment. |
| D4 | Selected gateways and merchant/currency capability. | VNPAY and PayPal are the only candidate gateway codes. CP owns merchant adapter; provider/currency/purpose appears only if capability is verified. Confirm VNPAY VND/FX and PayPal merchant/country eligibility. |
| D5 | PP-08 price + inventory rule. | Quote holds quantity per night until `expiresAt`; PP `quoteRequestId` is idempotent; PP-04 atomically converts hold to booking; PP-10 releases early only on explicit abandonment/definitive order closure; expiry worker always releases. |
| D5a | Hold retention during provider switch. | Keep the original hold until `expiresAt` when a payment attempt fails/expires but the customer may retry/switch. Do not send PP-10 for an ordinary failed attempt. |
| D5b | Late success from a previous/superseded attempt. | One atomic payment winner per order; late extra success is recorded and compensated once; never submit a second PP-04. |
| D6 | Payment baseline vs escrow. | Baseline is quote → verified pay-now → PP-04. Escrow is a separate path, committed for M2, with independently verified authorize/capture/hold/release/payout capability. PP-04 `paymentStatus` tells the two apart (`SUCCEEDED` or `CAPTURED_HELD`, R7). |
| D7 | PP-04 shared wire schema. | `captureReference`, `paymentProvider`, `cpPaymentId`, amounts, currency, `branchId`, `platformId`, quote and idempotency fields are top-level; do not nest captureReference under payment. |
| D8 | Paid order rejected before reservation. | PP records definitive REJECTED with nullable bookingId. CP verifies via PP-04 or PP-06b and refunds/voids original merchant exactly once. No PP-09 because no bookingId. UNKNOWN/timeout means reconcile only. |
| D9 | PP-09 / CP-05 ownership. | PP decides operation for accepted booking; CP Payment Service executes via the configured account; acknowledgement may be pending; CP-05 reports final result. REFUND, RETURN_PAYOUT, RELEASE and PAYOUT are distinct. |
| D9a | Medium cancellation return. | PP-MONEY-M02 is modelled as `RETURN_PAYOUT` (provider/beneficiary-side transfer to customer), not silently as a refund of the original capture. PP sends `providerId`; CP resolves the provider source account and the customer recipient (R4). Confirm sandbox support; obtain lecturer/team approval for an alternative if unsupported. |
| D10 | PP-06a / PP-06b split. | PP-06a lists bookings. PP-06b looks up the decision by orderId and reconciles a PP-04 timeout. An outstanding definitive reply can settle that order under D1. |
| D11 | Status mapping and booking group precedence. | Separate CP order, PP reservation and payment operation statuses. `APPROVED → CONFIRMED`; only stay end → `COMPLETED`. `NOT_REVIEWED` precedence over `PENDING_AND_ACTIVE`; use property timezone/checkOut exclusive. |
| D12 | Review routing and booking evidence. | PP resolves room→branch→shard. CP review uses platformId+providerId. CP-01 and PP-06b return providerId, platformId, branchId, reviewEligibleFrom, `reviewEligibilityStatus`, reservationVersion and propertyTimeZone. CP obtains `orderId` from its verified booking projection before PP-06b; missing projection returns retryable `BOOKING_PROJECTION_NOT_READY`. |
| D13 | Event scheduling and two-month rule. | CP owns schedule/recipient eligibility; PP only returns suggestions when CP requests them. Reuse existing event favorite request/response topics. The two-month trigger (CP-EVENT-U03) is committed for M2. |
| D14 | CP database baseline and ERD ownership. | CP runs PostgreSQL in Docker Compose. Machine 1 hosts the shared cluster and both directories. Machines 1 and 2 host the dedicated account and review shards. Each portal owns its schema and exposes logical references across the boundary. See [§10](#10-data-ownership-and-persistence-notes). |
| D15 | Resend and confirmation email trigger. | CP uses Resend for activation and booking confirmation emails. Confirm the verified sending domain and environment credentials before deployment. Send once when PP `APPROVED` maps to CP `CONFIRMED`. Preserve the authoritative booking state if email delivery fails. |
| D16 | Cross-squad PMS. | **Open.** PP feature 2.9 remains in PP scope (reinstated 4 Dec 2026, PP v0.5.1). Team 13 (PP) is Squad 7's contact with Squad 1 for the Shared PMS. PMS operations, including any CP↔PP exchange CP needs for BE-U09, are added once the shared PMS contract is agreed. No new CP-owned PMS payment table. |
| D17 | Escrow merchant permissions and payout. | Confirm PayPal platform approval/seller onboarding; confirm VNPAY preauth product. If unsupported, keep these adapters disabled for escrow while leaving pay-now baseline where supported. |
| D18 | Cancellation cutoff and after-release policy. | PP decides cancellability/refund eligibility for accepted booking; define cutoff, partial/full refund and already released/payout recovery. |
| D19 | Operation failure and delayed PSP result. | Persist PENDING until verified terminal callback/query; same operationId/idempotencyKey for retries; reconcile uncertain PSP operation before another attempt. |
| D20 | Last-room and late-payment test. | Only one live quote hold for last inventory. A payment completed after quote expiry produces no reservation; CP compensates only after definitive PP rejection. |
| D21 | PP-04 lost reply / accepted booking. | Retry same order or PP-06b; accepted result is returned; never capture/refund again. |


### 12.1 Answers to PP v0.5 §10 requests

| # | PP request | CP v0.6 answer | Where |
|---|---|---|---|
| R1 | Add `platformId` to PP-05, PP-06a, PP-06b, CP-02 and CP-03. | Applied. CP-02 already carried it. | §8.7, §8.13, CP-03 |
| R2 | Use `platformId`, not `partnerId`, for the PP-04 decision key. | Applied: `(platformId, orderId)`. | §8.5 |
| R3 | Remove `REJECTED` from `ReservationStatus`. | Applied. Display `REJECTED` comes from `OrderDecision` `REJECTED`. | §1.4, §8.10 |
| R4 | PP sends `providerId` instead of `sourceAccountReference` and `recipientReference`. | Applied as proposed. CP resolves the recipient from the winning `cpPaymentId` and scopes the provider account registry lookup using the verified accepted-booking binding. Team 13 confirmed the shared wire fields on the pull request. | §8.8, D9a |
| R5 | Close D16. | Superseded by PP v0.5.1, which reinstated 2.9. D16 stays open: 2.9 is in PP scope and Team 13 works with Squad 1; PMS operations are added once the shared PMS contract is agreed. | D16 |
| R6 | Reference PP v0.5, not PP v0.3 or v0.4. | Applied. | Header, §1.3, §1.4, CP-02 |
| R7 | Define the escrow `paymentStatus` for PP-04. | Applied: `CAPTURED_HELD`. | §1.4, §8.5, §8.15 |
| R8 | State that escrow is designed. | Answered: the M1 report did. For M2, escrow is committed (CP-MONEY-U04, PP-MONEY-U01) and stays capability-gated per provider. | Header, §8.15, D6 |
| R9 | Owners Team 14 (CP) and Team 13 (PP). | No change needed. | Header |

### 12.2 Answers to PP v0.6 §10 requests

| # | PP request | CP v0.6 answer | Where |
|---|---|---|---|
| R5 | Keep D16 open; 2.9 stays in PP scope. | Applied in `080200c`. | D16, §12.1 |
| R10 | Use PP's stored PP-04 rejection codes. | Applied in `080200c`. | §8.5 |
| R11 | Reference PP v0.6. | Applied. | Header, §1.3, §1.4, §8.5, §8.13, CP-02 |
| R12 | Add `adults`, `children?` and `rooms?` to HTTP-15/16 and PP-01/02. | Applied. HTTP-15 requires `adults`; HTTP-16 applies guest defaults independently to omitted fields. HTTP-18 also maps PP-08 `GUESTS_EXCEED_CAPACITY` to `422`. | §6, §8.3 |

### Milestone 1 acceptance checks

1. **Medium accepted-booking cancellation:** confirm whether `RETURN_PAYOUT` is executable in the chosen VNPAY/PayPal sandbox and identify the source merchant/account owner. The contract models this separately from a `REFUND` of the original capture. Until signed off, the operation is specified but capability-disabled.
2. **Switching gateway:** run VNPAY definitive failure → PayPal retry while the same quote remains HELD. Verify PP-10 is not sent on the first failed attempt.
3. **Late callback:** deliver a verified success for the earlier VNPAY attempt after the PayPal attempt has started/succeeded. Prove only one PP-04 occurs and any duplicate charge is compensated once.
4. **Review evidence:** verify CP projection ownership → orderId → PP-06b lookup → bookingId/provider/status/reviewEligibilityStatus match. If projection is not present, prove CP returns a retryable error and waits for CP-01.
5. **Shard routing.** Force an email routing-cache miss, test an E.164 phone login and check that Identity verifies credentials on one resolved shard in both cases. Resolve the Rating shard for a provider before its first review.
6. **Favourite lifecycle.** Save, remove and re-save the same event. Deliver a PP-07a reply for the first `favoriteId` and verify that CP skips delivery. Replay a reply for the active ID and verify that it yields one visible notification.
7. **Persistence and idempotency.** Compare the CP PostgreSQL topology and logical references with the C4 and ERD. Restart after Payment commits the winner and before it publishes the outbox record. Verify that recovery publishes the same logical booking outcome and Booking submits one logical PP-04.

## 13. Change log

| Version | Date | Change |
|---|---|---|
| v0.1 | 2026-11-27 | First CP-side draft covering REST endpoints, CP↔PP Kafka exchanges, data ownership, booking/escrow, events, reviews, and decisions requiring joint approval. |
| v0.2 | 2026-12-01 | Added VNPAY/PayPal switch and proposed payment-operation messages. |
| v0.3 | 2026-12-01 | Aligned CP/PP baseline to quote → verified pay-now → reservation; escrow separated as M1 bonus; quote inventory hold, PP-06a/06b split, PP-09/CP-05 shared schema, pre-reservation compensation, status/routing/event ownership and cross-team verification cases added. |
| v0.4 | 2026-12-02 | Kept quote hold during retry/provider switching until original expiry; added late-success/duplicate-charge handling; added Medium `RETURN_PAYOUT` for accepted-booking cancellation as a distinct, capability-gated operation; clarified review projection-to-orderId lookup and current reservation eligibility; aligned CP MongoDB Atlas with per-portal datastore ownership and revised ERD references. |
| v0.5 | 2026-12-03 | Recorded the CP PostgreSQL baseline, service ownership, shard routing, favourite identity and durable payment hand-off. Clarified Gateway routing and review-evidence refresh. |
| v0.6 | 2026-12-12 | Aligned to PP v0.6 and answered PP v0.5 §10 and PP v0.6 §10 (§12.1–§12.2). Added `platformId` on PP-05, PP-06a, PP-06b and CP-03; scoped PP-04 decisions by `(platformId, orderId)`; removed `REJECTED` from reservation statuses; and aligned stored PP-04 rejection codes with PP v0.6 §4.5. PP-09 and CP-05 carry `providerId`; CP scopes account lookup using the verified booking binding. Escrow uses `CAPTURED_HELD`, with cancellation branches for pay-now, held escrow, and released escrow. Escrow and the two-month event rule are committed for M2. D16 remains open with Team 13 coordinating Shared PMS with Squad 1. HTTP-08 uses Cloudinary signed uploads with owner binding and cleanup. HTTP-15/16 retain guest counts with independent HTTP-16 defaults, and HTTP-18 maps `GUESTS_EXCEED_CAPACITY` to `422`. CP uses Resend for transactional email. HTTP-03 adds `423 ACCOUNT_LOCKED` with `lockedUntil` and `Retry-After`; failures are counted per normalized identifier and per account, and login errors do not reveal whether an identifier is registered. Older drafts are marked superseded. |


## 14. External provider references (checked 2026-12-01)

- VNPAY PAY integration: https://sandbox.vnpayment.vn/apis/docs/thanh-toan-pay/pay.html — signed payment URL, Return URL, server IPN, VND currency and amount in minor units.
- VNPAY QueryDR and Refund: https://sandbox.vnpayment.vn/apis/docs/truy-van-hoan-tien/querydr%26refund.html — merchant-side transaction query and refund operations.
- PayPal Orders v2: https://developer.paypal.com/api/orders/v2 — create, authorize and capture order operations.
- PayPal authorize and delayed capture: https://developer.paypal.com/checkout/delay-capture — authorization is valid up to 29 days; capture is recommended within the first 3 days. Verify account/platform permissions.
- PayPal webhooks: https://developer.paypal.com/payment-methods/webhooks/ — use server-verified webhook events; do not fulfil on pending capture.
- PayPal refund captured payment: https://developer.paypal.com/api/payments/v2/captures-refund — full or partial refund by captured payment ID.
- PayPal platforms and marketplaces: https://developer.paypal.com/platforms/overview/ and https://developer.paypal.com/platforms/seller-onboarding — multiparty features include seller onboarding, partner approval, FX and payouts.

These links document API mechanics, not a guarantee that RoomScanner's merchant account is approved for every capability. In particular, they do not establish that VNPAY or PayPal supports the proposed Medium `RETURN_PAYOUT` from the PP provider account to the customer. Merchant agreement, country eligibility, currency, VNPAY pre-authorisation, PayPal platform approval and provider payout must be confirmed by the business/merchant onboarding process.

---

**Approval:** CP owner: ____________________  Date: __________  
**Approval:** PP owner: ____________________  Date: __________


> **Input note (v0.4, kept for history):** the uploaded `erd_full.drawio` was parsed and used as the PP payment-model reference. This v0.4 incorporates the written v0.2 feedback, the v0.3 review comments in `message.txt`, the RoomScanner ERD walkthrough dated 1 December 2026, and the proposed PP v0.3 counterpart. The PP v0.4 document supplied with this package is a proposed aligned counterpart, not a claim that Team 13 has merged it. The proposed changes still require joint approval; they do not claim PP has implemented them.
