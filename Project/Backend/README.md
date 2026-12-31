# Provider Portal backend

Maven multi-module project: Spring Boot 3.5, Spring Cloud 2025.0, Java 21.

## Modules

| Folder | Module | Port | What it is |
|---|---|---|---|
| `libraries/` | `pp-common` | – | Plain Java shared by every service (error codes). No Spring. |
| | `pp-messaging` | – | Kafka envelope, `Reply`, topic names (PP API contract v0.5 §1–2). |
| `infrastructure/` | `discovery` | 8761 | Eureka server. Dashboard at http://localhost:8761 |
| | `gateway` | 8080 | Spring Cloud Gateway. Routes `/api/v1/**` to services found through discovery. |
| `services/` | `account-service` | 8081 | 2.1 Registration, 2.2 Login, 2.3 Profile (`/api/v1/auth`, `/providers`, `/reference`) |
| | `room-service` | 8082 | 2.4 Rooms (`/api/v1/branches`, `/rooms`) |
| | `search-service` | 8083 | 2.5 Search (`/api/v1/search`) |
| | `booking-service` | 8084 | 2.6 Booking (`/api/v1/bookings`) |
| | `pms-service` | 8085 | Empty. The PMS integration (2.9) was dropped on 20 December 2026 |
| | `event-service` | 8086 | 2.10 Regional events (`/api/v1/events`) |
| | `rating-service` | 8087 | 2.7 Ratings (`/api/v1/ratings`). Asks CP for rating statistics on Kafka (CP-02). |
| | `discount-service` | 8088 | 2.8 Discounts (`/api/v1/discounts`) and the quote lookup Booking asks on `pp.discount.request`. |

`discount-service` and `rating-service` are modules of this parent pom, so `./mvnw verify` here builds them; one on its own: `./mvnw -B -pl services/rating-service -am verify` (`-am` also builds `pp-common` and `pp-messaging`). Their Dockerfiles use `Project/Backend` as the build context, like the other services.

Every service and infrastructure app exposes `/actuator/health` (plus `/health/liveness` and `/health/readiness`) and has its own `Dockerfile`. Java packages are `com.roomscanner.pp.<module>`.

## Access through the gateway

Every route needs `Authorization: Bearer <access token>`, except `/api/account/**`, `/api/v1/auth/**` (registration, activation and sign-in), `/api/v1/reference/countries` and reading a stored logo (`GET /api/v1/providers/{accountId}/logo/{file}`). The gateway asks Account Service (`GET /api/v1/auth/session`) on each request, so it holds no token key, and a logout applies to the next request.

| Session check | What the caller gets |
|---|---|
| Usable token | The request goes to the service with `X-Provider-Id` set to the account ID. A value sent by the client is always removed. |
| No token, or an expired, altered or revoked one | `401 INVALID_SESSION`. The request does not reach the service. |
| The copy of Account Service that was asked does not answer within 2 seconds, no copy can be reached, or one of its stores is down | `503 TEMPORARILY_UNAVAILABLE` with `Retry-After`. The request does not reach the service, so it is safe to send again. |

When the connection to one copy of Account Service fails, the gateway asks the next copy, within the same 2 seconds. A copy that accepts no connection is given up after 1 second.

A new route is protected by default. To open one, set `metadata: { public: true }` on it in the gateway's `application.yml`.

For local development the gateway can skip the token check and treat every request as coming from `DEV_PROVIDER_ID`. That needs both the `dev` profile and `DEV_IDENTITY_ENABLED=true`; with only one of them, tokens are checked as usual. `docker-compose.dev.yml` sets both and `docker-compose.yml` sets neither, so never use the dev file on staging, Machine 4 or another shared machine. After a deployment, `curl -s -o /dev/null -w '%{http_code}' <gateway>/api/v1/branches` without a token must print `401`; `200` means the test provider is on.

### Rate limits

The gateway counts the requests of each caller (BE-U04, M2-68). The counts are in the shared Redis, so all copies of the gateway count together.

| Caller | Requests | Limit in 60 seconds | Setting |
|---|---|---|---|
| Signed-in provider | Every request with a usable token | 600 | `GATEWAY_RATE_LIMIT_PROVIDER` |
| Address | Public routes that need no password: activation, refresh, logout, session check, the return from Google, the country list and logos | 300 | `GATEWAY_RATE_LIMIT_ADDRESS` |
| Address | Everything else under `/api/v1/auth/` and `/api/account/`: sign-in, the start of Google sign-in, registration and the activation email, together | 20 | `GATEWAY_RATE_LIMIT_SIGN_IN` |
| Address | Requests with no token or a refused one, to a route that needs one | 300 | `GATEWAY_RATE_LIMIT_ADDRESS` |

`GATEWAY_RATE_LIMIT_WINDOW` changes the 60 seconds. The numbers are a first choice, not measured. The Rooms page sends one request and three more for each property, so 600 lets a provider with 50 properties open it about four times a minute. A provider with 200 properties or more needs a higher limit. Each row has its own count, so a provider at the limit does not stop another one, also at the same address. The lockout after wrong passwords is separate and stays in Account Service.

- **Over the limit** the answer is `429 TOO_MANY_REQUESTS` with `retryable: true` and `Retry-After`, the seconds until the window ends. The request reaches no service, except that the token of a signed-in provider is still checked by Account Service: only that check says whose request it is. Requests over the limit do not make the window longer.
- **A new public address** under `/api/v1/auth/` or `/api/account/` gets the stricter limit until it is added to the route `account-public` in the gateway's `application.yml`.
- **The window** starts with a caller's first request. Around the end of one window, a caller can send up to twice the limit in a short time.
- **Refused tokens.** Each one costs a session check in Account Service. After 300 of them, every request from that address to a route that needs a token gets `429` before the check, also one with a good token. So somebody who sends made-up tokens can stop others at the same address until the window ends. Requests that arrive together, before Account Service has answered, are all checked, so one burst in each window can go over the 300.
- **Redis is down: nothing is limited and every request goes on.** The limits protect the portal from too many requests, and a Redis outage must not close it. Tokens are still checked, and wrong passwords still lock an account. A request waits for Redis at most 250 ms each time it asks. After three failures in a row the gateway leaves Redis alone for 5 seconds, then one request tries it again. The log says `Could not count a request in Redis` meanwhile.

**The address** is the other end of the connection. The gateway ignores `X-Forwarded-For` and similar headers, because a caller can write anything there. An IPv6 `/64` network counts as one address. Behind a proxy, such as the web app's Nginx, the other end is the proxy, so everyone would share one count. Name the proxy in `GATEWAY_TRUSTED_PROXIES` (addresses or subnets, with commas between them). Then the gateway takes the last address in `X-Forwarded-For`, which that proxy added itself. The gateway logs one warning when a machine that is not named there sends `X-Forwarded-For`.

- With several proxies in a row, name all of them, and each must add the address it sees to `X-Forwarded-For`, as the web app's Nginx does.
- Name the proxy's own address, not the whole Docker network. Requests that enter through a published port can come from an address of that network too (Docker Desktop, or `localhost` on Linux), and such a caller could then choose its own address.
- Find the address with `docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' pp-web`. It can change when the container is created again, so give the container a fixed one (`--ip`) on a shared machine.
- On Docker Desktop, Nginx itself sees one address of the Docker network for every caller, so all callers share one count, also with this setting. A shared machine needs Docker on Linux, or a higher `GATEWAY_RATE_LIMIT_SIGN_IN`.

### When a service does not answer

A service has 35 seconds to answer once it has the whole request (`pp.gateway.response-timeout`). The time a browser needs to send a large photo does not count. A service that stops reading a large photo has the same 35 seconds for each part of it. Then the caller gets `504 GATEWAY_TIMEOUT`. The service may have done what it was asked, so `retryable` is `true` only for a `GET`, a `HEAD` or a request with an `Idempotency-Key`. Only Account Service reads that header, so do not send it to another service until that service does too. The limit has to stay longer than the longest wait of any service, which is 30 seconds in Rating Service. The session check and sign-in have shorter limits of their own.

## Build and test

You need a JDK 21 or newer. Maven is not needed; use the wrapper.

```bash
./mvnw verify                                   # build every module and run the tests
./mvnw -pl services/booking-service -am verify  # one service and the libraries it uses
```

## Run

**Everything in Docker** (from `Project/Infra`):

```bash
cp .env.example .env   # set POSTGRES_PASSWORD, REDIS_PASSWORD, ACCOUNT_REVOCATION_REDIS_PASSWORD, EUREKA_USERNAME and EUREKA_PASSWORD
docker compose up --build
```

This starts Kafka, PostgreSQL (one database per service), Redis, discovery, the gateway and the eight services. Rating and discount use the shared PostgreSQL (databases `rating` and `discount`).

**One service on your machine:** start `discovery` first, then the service. Discovery asks for a login (`EUREKA_USERNAME`, `EUREKA_PASSWORD`, BE-U06) and does not start without both; services send the same login inside `EUREKA_URL` (`http://user:password@localhost:8761/eureka`).

```bash
EUREKA_USERNAME=pp EUREKA_PASSWORD=<letters-and-digits> ./mvnw -pl infrastructure/discovery spring-boot:run
./mvnw -pl services/account-service spring-boot:run
```

Each service reads these environment variables (with local defaults): `PORT`, `EUREKA_URL` (`http://localhost:8761/eureka`, add the login as above), `KAFKA_BOOTSTRAP_SERVERS` (`localhost:9092`). Kafka is only contacted once a service sends or listens.

## Database connections

All services share one PostgreSQL in Compose, and each keeps its connections open. The limit is `max_connections=200` in `Project/Infra/docker-compose.yml`. Three of those are kept for superusers, so Account Service, which has an ordinary account, is the first to be refused when they run out.

| Service | Databases | Connections for one copy |
|---|---|---|
| `account-service` | 3 | 30 |
| `room-service` | 3 | 30 |
| `search-service` | 3 | 15 |
| `booking-service` | 3 | 15 (Compose runs two copies: 30) |
| `rating-service` | 1 | 10 |
| `discount-service` | 1 | 10 |
| `event-service` | 1 | 10 |
| **Total in Compose** | | **135** |

A second copy of `account-service` makes it 165. Migrations at startup need no more than this. `account-service` opens its connections when it first uses them, about a minute after it starts if no request comes, so count them after that. Two copies of every service would need 240, so before you add a database, a larger pool or more copies, add it up again. On another PostgreSQL, set its own limit in the same way.

## Sign-in when a copy of Account Service is down

The gateway keeps one circuit breaker for each registered copy of `account-service`, for `POST /api/v1/auth/login` only (PP-LOGIN-U06, BE-U08). Settings are under `pp.gateway.login-circuit`.

| What happens | What the gateway does |
|---|---|
| A copy refuses the connection, or accepts none within 2 seconds | Sends the sign-in to the next copy. It reached nobody, so this is safe. |
| A copy accepts the connection but does not answer within 5 seconds, or the connection breaks | Answers `503`. It does not try another copy, because this one may already have counted a wrong password. |
| Three sign-ins in a row get no answer from a copy | Opens its circuit: the copy is skipped for 10 seconds. Then one sign-in probes it. An answer closes the circuit, and no answer opens it for another 10 seconds. |
| No copy can take the sign-in | Answers `503 TEMPORARILY_UNAVAILABLE` at once. |

Both `503` answers carry `Retry-After: 10`, as long as a circuit stays open. A body over 16 KB gets `413 VALIDATION_ERROR`.

Every HTTP answer counts as working. A wrong password (`401`) never opens a circuit. Neither does a `503` from Account Service, which can mean that one database shard is down while accounts on the other can still sign in. Account Service gives a database 3 seconds for a connection (1 of them to check one already in the pool) and 3 seconds for each answer, so its `503` arrives before the gateway's 5 seconds end, also when the database is frozen. Migrations use their own connections, with 60 seconds for each answer. A database that is slow, but answers each statement within its limit, can still add up to more than 5 seconds. An outage adds no password failure, because only Account Service counts them, after it has checked a password.

After an outage, sign-in works again as soon as the gateway knows that a copy is back. A copy that crashed is still in the gateway's list, so the next probe finds it, at most 10 seconds after it accepts connections. A copy that was stopped normally, or has been gone for a few minutes, has left the list and must register again first. The gateway reads the list from discovery every 5 seconds and keeps it for 5 seconds, so that takes about 10 seconds at most. This holds for every service.

`Project/Infra/scripts/check-sign-in-failover.py` shows all of this on a running Compose stack with two copies: one copy killed, both killed, and both back. **It stops sign-in and most pages for about a minute**, so agree on a time before you run it on a shared machine. The steps are at the top of the file.

Google sign-in (everything under `/api/v1/auth/google/`) does not use the circuits in the same way, because Account Service waits for Google during these requests, and a slow Google says nothing about the copy:

- A copy that refuses the connection, or accepts none within 2 seconds, is passed over for the next one, as for a password sign-in. If every copy does, the answer is the same `503`.
- A request that reached a copy is never sent to another one, because its one-time code may be used up already. If the connection breaks, the answer is the same `503`.
- The limit for an answer is 25 seconds (`google-response-timeout`) instead of 5. When Google and then a database do not answer, Account Service itself gives up after 20 seconds: 7 for Google's token, 7 for Google's keys and 6 for the database. So its own answer normally arrives first, and the gateway's `503` usually means that the copy hangs. Several slow database answers in a row can still add up to more.
- These requests never open or close a circuit. A copy whose circuit is open is tried last, but it is still tried.
- The 16 KB body limit applies here too.

Every other request for Account Service, such as refresh, logout or a profile change, also goes to the next copy when one refuses the connection or accepts none within 2 seconds. If every copy does, the answer is `503` with `Retry-After: 5`. A request that reached a copy is not sent again, because the copy may have done what it asked. These requests never open or close a circuit, and a copy whose circuit is open is tried last.

## When a copy of Booking Service is down

A request for `/api/v1/bookings/**` goes to the next copy when one refuses the connection or accepts none within 2 seconds (PP-BOOK-U01). If every copy does, the answer is `503 TEMPORARILY_UNAVAILABLE` with `Retry-After: 5`. A request that reached a copy is not sent again, because the copy may have approved or cancelled the booking already. Kafka requests, and how long all of this takes, are in the [booking-service README](services/booking-service/README.md).

## Adding a service

1. Copy a folder under `services/`, rename the module, package and application class, and pick the next port.
2. Add it to `<modules>` in `pom.xml`, to `docker-compose.yml`, and add a gateway route in `infrastructure/gateway/src/main/resources/application.yml`.
