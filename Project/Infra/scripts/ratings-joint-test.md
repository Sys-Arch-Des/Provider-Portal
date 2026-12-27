# Ratings joint test with Team 14 · M2-63 (#286)

PP's side of the live CP-02 and CP-03 test over Machine 4 (PP contract §6). Owner Quan, reviewer Khoa. Team 14: Long.

## Setup

| Item | Value |
|---|---|
| When | 27 Dec 2026, 23:40 to 28 Dec 2026, 00:11 (Vietnam time) |
| PP build | `staging` at `be32eca`, rating-service only |
| Broker | Machine 4, `machine4:9094`, SASL SCRAM-SHA-512, user `pp` |
| CP | Team 14 Rating Service on Machine 4 |
| Provider | `22222222-2222-2222-2222-222222222222`, platform `platform-14` |
| Topics | `rs.cp.rating.request`, `rs.cp.rating.response` (created by Team 14 on 27 Dec) |

How PP was run, from `Project/Infra` with Tailscale on (the override is local and not in Git; it sets `KAFKA_BOOTSTRAP_SERVERS=machine4:9094`, the three `SPRING_KAFKA_PROPERTIES_*` SASL settings, `extra_hosts` for `machine4` and port 8087):

```sh
export KAFKA_PP_PASSWORD=...   # from the operator, never in Git or chat
docker compose -f docker-compose.yml -f <machine4 override> up -d rating-service
unset KAFKA_PP_PASSWORD
docker compose exec rating-service curl -s -H 'X-Provider-Id: <provider>' http://localhost:8087/api/v1/ratings/summary
docker compose exec rating-service curl -s -H 'X-Provider-Id: <provider>' 'http://localhost:8087/api/v1/ratings/reviews?limit=5'
```

The service was called inside its container: on the test Mac another program held host port 8087.

## Results

| # | Check | Expected | Actual | Result |
|---|---|---|---|---|
| 1 | Provider without reviews (`3333…`) | `count` 0, `average: null`, no error | As expected | Pass |
| 2 | CP-02 summary, two seeded reviews (4 and 5 stars) | `overall.average` 4.5, `count` 2 | 4.5 and 2, subcategories filled | Pass |
| 3 | CP-03 list, `limit=5` | Both reviews, newest first, `nextCursor: null` | As expected | Pass |
| 4 | Paging, `limit=1` | Page 1 with a `nextCursor`; that cursor gives page 2 with `nextCursor: null` | 5-star review, then 4-star review | Pass |
| 5 | Review edited on the CP web page (4 → 3 stars, new comment) | Same stars and comment in PP's list | `overall` 3, new comment | Pass |
| 6 | New review on the CP web page (3 stars) | First in PP's list | First, same stars and comment | Pass |
| 7 | CP Rating Service stopped | `503 TEMPORARILY_UNAVAILABLE`, `retryable: true`, never an empty list | As expected | Pass |
| 8 | CP Rating Service started again | The same call answers with all reviews | 3 reviews | Pass |

The web app shows "No reviews yet" for check 1 and "Try again" for check 7; `ReviewsHttp.test.tsx` covers both screens for these answers. Example correlationId: `12b91f9e-a3c7-49cb-8cc6-b0bb170a2138`. Screenshots are in #286.

## Found

| ID | What happened | Cause | Action |
|---|---|---|---|
| R1 | Every call answered 503 after 4 attempts | rating-service started before the two topics existed | Restart rating-service after a new topic is created. No code change |
| R2 | The first CP-03 call after a start timed out 3 times (about 15 s), then succeeded | The reply consumer was still joining its group | None needed; later calls answered at once |

## Not covered

- The call through the Gateway with a signed-in provider.
- The web pages in a browser against this setup.
