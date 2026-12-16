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
| | `pms-service` | 8085 | 2.9 PMS (`/api/v1/pms`) |
| | `event-service` | 8086 | 2.10 Regional events (`/api/v1/events`) |
| | `rating-service` | 8087 | 2.7 Ratings (`/api/v1/ratings`). Standalone Maven project for now, see below. |
| | `discount-service` | 8088 | 2.8 Discounts (`/api/v1/discounts`) and the quote lookup Booking asks on `pp.discount.request`. |

`discount-service` is a module of this parent pom, so `./mvnw verify` here builds it; on its own: `./mvnw -B -pl services/discount-service -am verify` (`-am` also builds `pp-common` and `pp-messaging`). `rating-service` still uses `spring-boot-starter-parent` and is not in `<modules>`, so `./mvnw verify` here skips it: build it from its own folder (`../../mvnw -B verify`). Its Dockerfile uses the service folder as the build context. Once it switches its parent to `pp-backend`, add it to `<modules>` and to the shared build context in `docker-compose.yml`.

Every service and infrastructure app exposes `/actuator/health` (plus `/health/liveness` and `/health/readiness`) and has its own `Dockerfile`. Java packages are `com.roomscanner.pp.<module>`.

## Build and test

You need a JDK 21 or newer. Maven is not needed; use the wrapper.

```bash
./mvnw verify                                   # build every module and run the tests
./mvnw -pl services/booking-service -am verify  # one service and the libraries it uses
```

## Run

**Everything in Docker** (from `Project/Infra`):

```bash
cp .env.example .env   # set POSTGRES_PASSWORD, REDIS_PASSWORD, EUREKA_USERNAME and EUREKA_PASSWORD
docker compose up --build
```

This starts Kafka, PostgreSQL (one database per service), Redis, discovery, the gateway and the eight services. Rating and discount use the shared PostgreSQL (databases `rating` and `discount`).

**One service on your machine:** start `discovery` first, then the service. Discovery asks for a login (`EUREKA_USERNAME`, `EUREKA_PASSWORD`, BE-U06) and does not start without both; services send the same login inside `EUREKA_URL` (`http://user:password@localhost:8761/eureka`).

```bash
EUREKA_USERNAME=pp EUREKA_PASSWORD=<letters-and-digits> ./mvnw -pl infrastructure/discovery spring-boot:run
./mvnw -pl services/account-service spring-boot:run
```

Each service reads these environment variables (with local defaults): `PORT`, `EUREKA_URL` (`http://localhost:8761/eureka`, add the login as above), `KAFKA_BOOTSTRAP_SERVERS` (`localhost:9092`). Kafka is only contacted once a service sends or listens.

## Adding a service

1. Copy a folder under `services/`, rename the module, package and application class, and pick the next port.
2. Add it to `<modules>` in `pom.xml`, to `docker-compose.yml`, and add a gateway route in `infrastructure/gateway/src/main/resources/application.yml`.
