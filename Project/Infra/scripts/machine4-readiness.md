# Machine 4 readiness · M2-48a (#150)

Run from the Provider Portal root with a JDK 21+, Tailscale on the host and the Maven cache populated by the backend build. The launcher pins the Kafka client, Jackson Core and SLF4J versions from Spring Boot 3.5.16. No container, running PP service, tailnet access or credential is needed for the offline tests. If the Maven cache is empty, run `(cd Project/Backend && ./mvnw -B -DskipTests package)` first.

```sh
Project/Infra/scripts/check-machine4.sh --dry-run
Project/Infra/scripts/check-machine4.sh --health
```

The offline fixtures cover malformed and nested health responses, HTTP errors, missing operations and Kafka authentication versus authorization errors. Health mode verifies the tailnet address before contacting either service, ignores HTTP proxies and redirects, and requires HTTP 200 and top-level status UP. It deliberately skips broker access, so it cannot return a live pass. It does not check which services are registered in Eureka: `GATEWAY` and `ACCOUNT-SERVICE` still need to be looked up there once PP Eureka runs.

## Completing the joint check

1. Ask the Team 14 Machine 4 operator (coordinate with nobi098 for tailnet access and jasonD1101 for Booking) to confirm the [connection guide](https://github.com/Sys-Arch-Des/Customer-Portal/blob/main/deploy/machine4/team13.md), SCRAM cutover, PP topic grants and the rs.pp. group prefix.
2. Use only the operator-issued pp credential, in the client file from the connection guide saved as ~/.config/roomscanner-pp/pp.properties (mode 600, outside Git). The operator’s password format is 64 lowercase hex characters. Never paste the value into arguments, issues or logs.
3. Run the following from the machine that will perform the joint test.

```sh
Project/Infra/scripts/check-machine4.sh --operator-confirmed
```

The Kafka Admin client performs read-only topic descriptions with authorized operations requested. It checks 16 contract topics plus the nine internal room, pricing, search, booking, rating and profile topics needed by the planned shared deployment (`pp.rating.events` from M2-64, `pp.profile.events` from M2-67). It does not send messages, join groups, change offsets or edit ACLs. Read and write grants are checked separately. Missing metadata can mean a missing topic or insufficient access. The operator must distinguish these. Verify consumer-group access separately with the operator and actual flows in #155.

Exit 0 means the selected tests passed, 1 means live readiness is incomplete, an offline test failed or Java could not run the check, and 2 means setup or usage failed. Missing prerequisites, health failures and unverified permissions never count as a live pass.

## Redacted evidence · 24 December 2026, 23:52 Vietnam time

Run as Kafka user `pp` from a Mac on the squad tailnet. No message was sent.

| Check | Result | Contact |
|---|---|---|
| Offline tests | Passed | |
| Tailnet | Machine 4 online; MagicDNS matches its Tailscale address | |
| Kafka login (SCRAM) | Passed | |
| 15 topics with the right grants | `rs.pp.search`, `rs.pp.rooms`, `rs.pp.booking` and `rs.cp.customer` (request and response), `rs.pp.booking.outcome`, `rs.cp.payment.command.request`, `rs.pp.payment.command.response`, `rs.pp.payment.command.result`, `pp.room.events`, `pp.discount.request`, `pp.discount.response` | |
| 4 topics unavailable | `rs.cp.rating.request` and `.response`, `rs.cp.event.favorite.request` and `.response` | Team 14 operator: create them, or confirm the `pp` grants |
| PP Eureka (8762) and Gateway (8081) | Connection refused: not deployed | Khoa, with the Team 14 operator |

The broker answers “unknown topic” for the 4 topics, not “not authorized”, so they most likely do not exist yet. The live check stays blocked until they exist and PP Eureka and Gateway run on Machine 4. The booking flow does not need these 4 topics.

Since M2-44a the check also expects `pp.search.top.request` and `pp.search.top.response`, which were not part of this run. It reports them as blocked until Team 14 creates them. Since M2-66 the same is true for `pp.booking.check.request` and `pp.booking.check.response`: keep `BOOKING_ROOM_CHECK_ENABLED=false` until then.

Earlier runs:

- **24 December 2026, 16:49:** the same 15 topics were ready.
- **23 December 2026, 20:30:** 11 topics ready. `rs.pp.booking.outcome` and the three payment command topics were missing too. `rs.pp.booking.request` was empty, so a first start of Booking would answer no old requests. Check this again before that first start.
- **20 December 2026, 22:43:** the tailnet check passed, both health connections were refused, and Kafka was not tried.
