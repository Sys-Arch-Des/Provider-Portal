# Joint checkout run · M2-48b (#155)

PP's side of joint checkpoint 2 with Team 14 ([Customer-Portal #62](https://github.com/Sys-Arch-Des/Customer-Portal/issues/62), CP M2-38, owner Dinh, reviewer Long). It continues the Machine 4 readiness check of M2-48a ([#150](https://github.com/Sys-Arch-Des/Provider-Portal/issues/150), `machine4-readiness.md`).

The four cases are the same as in CP #62: happy path, declined payment then retry, last-room race, and lost PP-04 reply. The **rehearsal** and the **live run** are recorded separately. A rehearsal result never counts as a live result.

## Rehearsal with saved responses

Run from `Project/Backend` with Java 21 and Docker:

```sh
./mvnw -B -q -pl services/booking-service -am test -Dtest=JointCheckoutRehearsalTest -Dsurefire.failIfNoSpecifiedTests=false
```

`JointCheckoutRehearsalTest` starts the whole Booking service on a disposable Kafka and PostgreSQL. It plays CP, CP-04 and the Discount Service with the saved messages in `services/booking-service/src/test/resources/joint-checkout`. These follow PP contract v0.6 §1.2, §4.3, §4.5, §4.8 and §4.10, not PP's code. Each PP reply is compared with a saved expected reply, and the shard tables are checked after each case. The redacted record is written to `services/booking-service/target/joint-checkout/rehearsal.md`.

| Case | What CP does | What PP must show |
|---|---|---|
| 1. Happy path | PP-08, PP-04; then the receptionist approves over HTTP | `HELD`; `ACCEPTED`, `PENDING` v1; CP-01 `APPROVED` v2. Quote `CONVERTED`, one payment |
| 2. Declined, then retry | PP-08; attempt 1 is declined in CP (nothing reaches PP); PP-04 with attempt 2's `cpPaymentId` | The hold stays `HELD` until PP-04. One booking, with the payment of attempt 2 |
| 3. Last-room race | Two customers send PP-08 for a 1-unit room at once | One `HELD`, one `ROOM_NOT_AVAILABLE`. One hold |
| 4. Lost PP-04 reply | PP-04, reply not read; the same PP-04 again (attempt 2); then PP-06b | Attempt 2 gets the same payload. PP-06b returns `ACCEPTED` with the same `bookingId`. One booking, one payment |

Not rehearsed: PayPal, CP's own states (`RECONCILIATION_REQUIRED`, Confirmed, email), and the Machine 4 network.

### Rehearsal results · 25 December 2026, Vietnam time

| PP build | Booking tests | Rehearsal |
|---|---|---|
| This branch: `0f5fb76` (M2-48a) with the M2-48b changes, not committed | 399 of 399 passed | 4 of 4 cases passed, 12 of 12 steps |
| Test merge with `staging` `2ea5c5e` (with PP-10, #236) | 427 of 427 passed | 4 of 4 cases passed |

**Found while preparing the rehearsal.** When the resend of PP-04 had a new `paidAt`, PP answered `IDEMPOTENCY_CONFLICT`. That is correct: a replay must have the same body (contract §4.5 step 1, §1.2). The saved PP-04 now keeps `paidAt` for each payment attempt. CP #62 says the resend keeps the `correlationId` and `idempotencyKey`. CP should confirm that it also keeps the whole payload, `paidAt` included.

## Before the live run

| Item | Owner | State on 25 December | Source |
|---|---|---|---|
| PP-06b (#235) and PP-10 (#236) on PP `staging` | Khoa | Done: merged, `staging` is `2ea5c5e` | PP Git history |
| CP M2-30 (#134) and M2-31 (#135) on CP `main` | Dinh | Done: merged, CP `main` is `b86cab3` | CP Git history |
| CP-04 responder (`rs.cp.customer.request`) | Tri (CP #59) | **Open.** Every live quote fails without it | CP #59, CP #62 |
| PP Booking, PP Eureka and PP Gateway on Machine 4 | Khoa, with the Team 14 operator | **Not deployed** on 24 Dec, 23:52: Eureka and Gateway refused connections. Booking not checked | `machine4-readiness.md` |
| PP Room Service on Machine 4 | MilkySin | **Not checked.** Before the run: Eureka lists `ROOM-SERVICE` as `UP`, and after the test rooms are saved, `room_locator` in Booking's directory and `room_owner` in the `discount` database both hold their room IDs. Both learn about a room only from its `room.upserted` on `pp.room.events` | `test-rooms.md`, Booking and Discount READMEs |
| PP Discount Service on Machine 4 | Quanoscar09 | **Not checked.** Before the run: Eureka lists `DISCOUNT-SERVICE` as `UP`, it runs without `DISCOUNT_RESPONDER_ENABLED=false`, and one test quote (PP-08) succeeds. Without its answer within 1 s on `pp.discount.response`, every quote fails | Discount README |
| Kafka topics for the four cases | Team 14 operator | Ready on 24 Dec: `rs.pp.booking.request` and `.response`, `rs.pp.booking.outcome`, `rs.cp.customer.request` and `.response`, `pp.discount.request` and `.response`, `pp.room.events` | `machine4-readiness.md` |
| Two test rooms published by PP: one with 1 unit (case 3), one with 2 or more | MilkySin, with Dinh | **Done for the first run.** The four cases passed with Team 14 on 26 Dec with other rooms ([CP #62](https://github.com/Sys-Arch-Des/Customer-Portal/issues/62)). For repeat runs and the retest, `test-rooms.md` (M2-49a) sets up a 1-unit and a 3-unit room in USD, with the nights of each case. Not run on Machine 4 yet. Send the room IDs and dates to CP before the slot | `test-rooms.md`, CP #62 |
| PayPal sandbox buyers: one that pays, one that is declined | Dinh | Not confirmed | CP #62 |
| Slot (Saturday, after the PP-06b check) with Khoa, Long, Tri and Dinh; both build IDs written down | Dinh | Not agreed | CP #62, #155 |

The hold lasts 10 minutes (contract D5). Case 2, the declined attempt and the retry, must finish within that time, or PP-04 is checked against an expired hold (§4.5 step 4).

## Running a live case (PP side)

1. **Builds.** Write down the PP commit or image digest that runs on Machine 4, and CP's.
2. **Lost reply (case 4).** PP has no switch to drop a reply. CP stops its reply consumer for the PP-04, as proposed in CP #62, then resends the same PP-04 and sends PP-06b.
3. **Evidence from PP.** After each case, run the read-only queries in `joint-checkout-evidence.sql` on the shard that holds the room. The file shows how to find that shard in the directory database. Use a read-only database user.

   ```sh
   psql "<shard URL>" -v qr=<quoteRequestId> -v order=<orderId> -v room=<roomId> -f Project/Infra/scripts/joint-checkout-evidence.sql
   ```

4. **Redaction.** Record IDs and correlation IDs. Do not record the customer's name or email, full capture references (the query shows the last 4 characters), credentials, or connection strings.

## Live record

| Case | When (VN) | CP build | PP build | Correlations | Expected | Actual | Result | Defect |
|---|---|---|---|---|---|---|---|---|
| 1. Happy path | | | | | See the rehearsal table | | Not run: blocked | |
| 2. Declined, then retry | | | | | See the rehearsal table | | Not run: blocked | |
| 3. Last-room race | | | | | See the rehearsal table | | Not run: blocked | |
| 4. Lost PP-04 reply | | | | | See the rehearsal table | | Not run: blocked | |

Blocked by: the CP-04 responder, PP on Machine 4, the test rooms, PayPal buyers and the slot (see above).

## Defects and open items

| ID | Symptom | Evidence | Owner | Retest |
|---|---|---|---|---|
| J1 | PP contract §2 "Kafka keys" says PP-08 is keyed by `quoteId`. PP-08 has no `quoteId` yet: both sides key it by `quoteRequestId` | Raised in CP #62. `ApiContractProviderPortal.md` on `staging` | PP contract owner, to assign | After the contract fix |
| J2 | The PP-08 reply has no `providerName` or `roomName` (CP's D26) | Raised in CP #62 | To agree with Team 14 | |
| J3 | CP must resend PP-04 with the same payload, `paidAt` included | Rehearsal, above | Dinh to confirm | In live case 4 |
