# Ratings joint test with Team 14 · M2-63 (#286)

PP's side of the live CP-02 and CP-03 test over Machine 4 (PP contract §6). Owner Quan, reviewer Khoa. Team 14: Long.

## Setup

| Item | Value |
|---|---|
| When | 27 Dec 2026, 23:40 to 28 Dec 2026, 00:11 (Vietnam time) |
| PP build | `staging` at `be32eca`, rating-service only |
| CP build | Customer-Portal `main` at `e7ec17a`, which includes the rating responder of Customer-Portal #125 (`bea0ba6`). Ran on Long's machine (Team 14's Machine 3), connected to the Kafka on Machine 4 |
| Broker | Machine 4, `machine4:9094`, SASL SCRAM-SHA-512, user `pp` |
| Provider | `22222222-2222-2222-2222-222222222222`, platform `platform-14` |
| Topics | `rs.cp.rating.request`, `rs.cp.rating.response` (created by Team 14 on 27 Dec) |

How PP was run, from `Project/Infra` with Tailscale on (the override is local and not in Git; it sets `KAFKA_BOOTSTRAP_SERVERS=machine4:9094`, the three `SPRING_KAFKA_PROPERTIES_*` SASL settings, `extra_hosts` for `machine4` and port 8087):

```sh
read -rs KAFKA_PP_PASSWORD && export KAFKA_PP_PASSWORD   # from the operator; not echoed, not in the shell history
docker compose -f docker-compose.yml -f <machine4 override> up -d rating-service
unset KAFKA_PP_PASSWORD
docker compose exec rating-service curl -s -H 'X-Provider-Id: <provider>' http://localhost:8087/api/v1/ratings/summary
docker compose exec rating-service curl -s -H 'X-Provider-Id: <provider>' 'http://localhost:8087/api/v1/ratings/reviews?limit=5'
```

The service was called inside its container: on the test Mac another program held host port 8087.

## Results

| # | Check | Expected | Actual | Result | Evidence |
|---|---|---|---|---|---|
| 1 | Provider without reviews (`3333…`) | `count` 0, `average: null`, no error | As expected | Pass | Output below |
| 2 | CP-02 summary, two seeded reviews (4 and 5 stars) | `overall.average` 4.5, `count` 2 | 4.5 and 2, subcategories filled | Pass | Screenshot in Customer-Portal #57 |
| 3 | CP-03 list, `limit=5` | Both reviews, newest first, `nextCursor: null` | As expected | Pass | Screenshot in Customer-Portal #57 |
| 4 | Paging, `limit=1` | Page 1 with a `nextCursor`; that cursor gives page 2 with `nextCursor: null` | 5-star review, then 4-star review | Pass | Screenshots in #286 |
| 5 | Review edited on the CP web page (4 → 3 stars, new comment) | Same stars and comment in PP's list | `overall` 3, new comment | Pass | Screenshots in #286 |
| 6 | New review on the CP web page (3 stars) | In PP's list with the same stars and comment, newest first | First seen in the call of check 8; no earlier call shows it | Pass | Same call as check 8 |
| 7 | CP Rating Service stopped | `503 TEMPORARILY_UNAVAILABLE`, `retryable: true`, never an empty list | As expected | Pass | Screenshots in #286 |
| 8 | CP Rating Service started again | The same call answers with all reviews | 3 reviews | Pass | Screenshots in #286 |

Output of check 1:

```text
{"providerId":"33333333-3333-3333-3333-333333333333","overall":{"average":null,"count":0},"subcategories":{"SERVICE":{"average":null,"count":0,...},"FRIENDLINESS":{"average":null,"count":0,...},"ROOM":{"average":null,"count":0,...}}}
```

The web app shows "No reviews yet" for check 1 and "Try again" for check 7; `ReviewsHttp.test.tsx` covers both screens for these answers with a fake Gateway. The example correlationId `12b91f9e-a3c7-49cb-8cc6-b0bb170a2138` is the slow first call of R2.

## Found

| ID | What happened | Evidence | Cause | Owner | Follow-up |
|---|---|---|---|---|---|
| R1 | Every call answered 503 after 4 attempts (last at 23:41:40). After a restart of rating-service the same call was answered | rating-service log; Customer-Portal #57 | **Most likely the reply listener stopped for good when the broker refused it** (#300). Spring stops a listener on an authorization error unless a retry interval is set, and the pp-messaging reply listener had none. Quan's copy started before `rs.cp.rating.response` and its ACL were ready, so a refusal stopped it: CP answered, but nothing read the replies until the restart. Khoa's second copy (`369a0c3`) did not run at the same time (Khoa on #300), so a shared reply group is ruled out; it also started before the topics but was not refused (by then the ACL was most likely in place), so its listener kept waiting and connected by itself at 23:31:58. It would be confirmed by two lines in the 27 Dec log: `Authentication/Authorization Exception and no authExceptionRetryInterval set` at the start, and `Reply listener not ready after PT10S; sending ... anyway` on every call (a refused listener never becomes ready). That log is gone (the container was removed), so neither can be checked now; Long's time for the ACL is the remaining evidence. If the second line was missing, the listener worked first and stopped later, or the cause is another one | Quan | Fixed in #300: both pp-messaging listeners try again every 10 s (`ListenerAuthRetryTest`). Also no `INSTANCE` in Compose and an ERROR log when a copy shares its reply group, to stop a second cause |
| R2 | The first CP-03 call after a start timed out 3 times (about 15 s), then was answered | rating-service log, correlationId above | Not known. The stopped listener of R1 does not explain it: this call was answered without a restart, and no "Reply listener not ready" line was logged. A shared reply group is ruled out as for R1 | Quan | #300. Check again in the next joint test, with CP's log for the same correlationId |

## Not covered

- The summary (CP-02) after the reviews changed on the CP web page. Team 14 recorded 3 reviews with an average of 3.67; our summary is cached for 10 minutes, so it was not called again.
- The call through the Gateway with a signed-in provider.
- The web pages in a browser against this setup.
