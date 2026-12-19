# Sprint 1 · Provider Portal (Team 13) · Milestone 2

**Sprint:** Monday 14 Dec – Sunday 20 Dec 2026
**Milestone 2 due:** Wednesday 13 Jan 2027, 18:00
**Rule for this plan:** each member builds their own features, both backend and frontend.

| Member | Features | Also owns |
|---|---|---|
| Tran Quang Minh | 2.3 Profile, 2.4 Rooms | Overall integration: repo layout, PP templates, frontend shell |
| Khuu Thien Quang | 2.1 Registration, 2.2 Login and session | The session part of the shared `httpClient` (token refresh) |
| Dang Cuu Dang Khoa | 2.5 Search, 2.6 Booking & Payments | Machine 4 (Kafka, Eureka, Gateway), CI, the CP Kafka contract and the shared messaging library |
| Nguyen Minh Quan | 2.7 Ratings, 2.8 Discounts | — |
| Tran Kiem Phuc | 2.9 PMS, 2.10 Regional events | — |

**Sprint goal:** at the end of the week:

- each member's services start in Docker, register with discovery, and have their schema in place
- each member has a first API working and their first page built against Figma Style E

## Scope from the design report (DesignReport v1.0, §1.3)

| Feature | Owner | Target level in the report | What that means for M2 |
|---|---|---|---|
| 2.1 Registration | Quang | Ultimo | Email activation, Google sign-up, account placed by country of residence |
| 2.2 Login and session | Quang | Ultimo | Email or phone login, Google login, JWE access + refresh tokens, lockout, Redis revocation, circuit breaker |
| 2.3 Profile | Minh | Ultimo | Profile and logo (resize + compress); account moves shard when the country changes |
| 2.4 Rooms | Minh | Ultimo | Branches and rooms, **Room DB sharded by branch country**; images, fixed amenities, archive tables; booking workflow list with archiving (Medium, no Ultimo level in the SRS) |
| 2.5 Search | Khoa | Ultimo | Full-text search on one shard per country; Kafka request/reply with CP (PP-01/02/03) |
| 2.6 Booking & payments | Khoa | Ultimo | Quote holds rooms per night; **pay-now is the baseline, escrow is a bonus**; money moved by CP (PP-09/CP-05); bookings sharded by branch; redundant Booking instance |
| 2.7 Ratings | Quan | Ultimo | On-demand Kafka request/reply with CP (CP-02/03), resend under D1, cache |
| 2.8 Discounts | Quan | **Simplex** (the only level in the SRS) | Several packages, one package per room, cancel by status |
| 2.9 PMS | Phuc | Ultimo | Subscription paid through a sandbox; partner access only while the subscription is current; shared fields depend on the partner squad |
| 2.10 Regional events | Phuc | Ultimo | Kafka messages with CP; **the two-month timing is a bonus** and isn't planned until the core works |

Frontend: Ultimo (headless components, FE-U01). Backend: Ultimo microservices behind one Gateway with Eureka and Kafka. Deployment: Ultimo, five machines.

**Mismatch in the report to settle on Monday:** §1.3 says 2.3 runs in a separate "Profile Service", but the container table (§3.2, §3.3) puts the profile inside the Account Service, and the ERD draws a separate Profile DB. Sprint 1 doesn't touch 2.3, so it doesn't block anything. Minh and Quang should agree before Sprint 2.

**Sprint size:** about 20–25 h per member. The week ends Sunday, so this leaves time for reviews and fixes. Bonuses (escrow, the event two-month timing) and anything that needs the partner squad wait until the core flows work.

**Shared frontend components:** each member builds the common components and headless hooks their own pages need first (FE-M01, FE-U01). That way nobody builds the same component twice:

| Member | Common components | Headless hooks |
|---|---|---|
| Quang | Field, Button, Password rule | — |
| Minh | Select, Chip | — |
| Khoa | Tabs, Status | `useTabs`, `useInfiniteList` |
| Quan | Confirm dialog, Toast | `useConfirmDialog` |
| Phuc | Notice, Empty state, Toggle | — |

Business headless hooks belong to their features. For example, Khoa's `useBookingActions` and `usePaymentStatus` come in Sprint 2.

## Template rules applied (`.github/templates` on `staging`)

- **Branch name:** `<type>/m2-<NN>-<short-slug>`, lowercase kebab-case, at most 60 characters, no personal names.
- **PR title:** `<type>(<scope>): <summary> (M2-NN)`. Closing PRs say `Closes #<issue>`; partial PRs say `Refs #<issue>`.
- **Commit message:** `<type>(<scope>): <imperative lowercase summary>`, at most 72 characters.
- **Reviewer:** named in each issue (the board's *Task Reviewer* field). The reviewer uses P0–P3 severity. The owner copies every P0–P2 finding and its fix into the issue (TW-M02).
- **Merge:** after 1 approval and green `backend` and `frontend` checks. Use *Squash and merge*. Delete the branch afterwards.
- **New secret or environment variable:** add the empty key to `.env.example` **and** to the service's `environment:` block in `infra/docker-compose.yml`.

Changed for PP:

- The template's scopes are CP's. These issues use PP scopes, which M2-01 writes into the templates: `account`, `room`, `search`, `booking`, `rating`, `discount`, `pms`, `event`, `gateway`, `discovery`, `messaging`, `frontend`, `headless`, `db`, `infra`, `machine4`, `contract`, `ci`, `security`, `docs`.
- **Branch flow (proposed, confirm on Monday):** feature branch → PR into `staging`. One release PR goes from `staging` into `main` at the end of each sprint.

**Definition of Done (TW-U01):** every development task has testing, review **and** a deployment item. In Sprint 1, "deployed" means the work runs in the Docker Compose stack (`infra/docker-compose.yml`) with a green health check. The move to five machines (DEP-U01–U05) is Sprint 3.

**Board fields set on every issue:** Assignee, Task Reviewer, Deadline, Effort, Sprint = 1, Labels (Sprint Backlog onward, TW-S03).

**Reviewers are chosen by feature links:** the reviewer of a task is the member whose features use, feed, or reuse that task's output. They know the code they review, and they catch integration breaks early. Each issue says why that reviewer was picked.

| Link | Why the two features affect each other | Review direction |
|---|---|---|
| Minh ↔ Quang | 2.1–2.3 share one Account Service; a Profile country change moves the account; the Gateway and frontend shell carry Quang's login and session | Minh reviews Quang's backend; Quang reviews Minh's integration work |
| Minh ↔ Khoa | Room events feed Booking and Search; the booking workflow list is a 2.4 requirement; property tabs reuse `useTabs` | Each reviews the other's linked tasks |
| Khoa ↔ Quan | Discounts are priced into the PP-08 quote; ratings rank search results; the discount responder uses `pp-messaging` | Each reviews the other |
| Khoa ↔ Phuc | Events need Search's top-2; PMS entitlement gates partner search and booking | Khoa reviews Phuc's backend |
| Minh ↔ Phuc | The PMS card sits on Profile; sharing toggles list Minh's rooms | Each reviews the other's pages |
| Quang → Quan, Phuc | Their forms and pages reuse `Field`, `Button` and `httpClient` | Quan and Phuc review Quang's frontend |

**Review load (effort of the tasks each member reviews):**

| Reviewer | Hours |
|---|---|
| Minh | 34 h |
| Khoa | 32 h |
| Quan | 21 h |
| Quang | 14 h |
| Phuc | 14 h |



Khoa and Minh review the most, because 2.4, 2.5 and 2.6 sit in the middle of the data flow.


**Dates and what "deadline" means:**

- **Deadline = merged into `staging`.** Open the PR at least one day before the deadline. Reviewers review within 24 h.
- A task's deadline is always **after** the deadlines of everything it uses, so nobody waits on unfinished work (see *Timeline* below).
- Stand-ups: Mon 14 and Thu 17 Dec. Sprint review and retrospective: Sun 20 Dec.

**Timeline (merged into `staging` by the end of the day):**

| Day | Merged | Unblocks |
|---|---|---|
| Mon 14 | M2-01 repo layout | every code task |
| Tue 15 | M2-02 Machine 4 (Kafka, Eureka, Gateway) · M2-03 frontend shell | services that register with Eureka or go through the Gateway; every page and the `httpClient` |
| Wed 16 | M2-22 CI · M2-06, M2-14, M2-17 schemas · M2-09 `httpClient` | CI checks on all later PRs; each member's APIs; pages that call the API |
| Thu 17 | M2-10 `pp-messaging` · **step 1 of every page task: its common components** (`Field`, `Button`, `Password rule`, `Select`, `Chip`, `Tabs`, `Status`, `useTabs`, `Confirm dialog`, `Toast`, `useConfirmDialog`, `Notice`, `Empty state`, `Toggle`) | every Kafka producer and consumer; pages that reuse another member's component |
| Fri 18 | M2-04 Room events · M2-07 register API · M2-15 discount API · M2-18 PMS status API | M2-12 (consumes room events); the pages that call these APIs |
| Sat 19 | M2-12 Booking shards · M2-20 Event listener · M2-11 contract · all pages (M2-05, M2-08, M2-13, M2-16, M2-19) | Sprint 2 |
| Sun 20 | M2-21 records, sprint review and retrospective | — |

---

## Summary

| ID | Title | Member | Reviewer | Effort | Deadline |
|---|---|---|---|---|---|
| **Integration (Minh, Khoa)** | | | | | |
| M2-01 | Monorepo layout and PP templates | Minh | Quang | 4 h | Mon 14 Dec |
| M2-02 | Machine 4 stack: Kafka, Eureka with credentials, API Gateway | Khoa | Quang | 6 h | Tue 15 Dec |
| M2-22 | CI checks `backend` and `frontend`, and branch protection | Khoa | Minh | 3 h | Wed 16 Dec |
| M2-03 | Frontend shell, Style E tokens and layout (desktop and mobile) | Minh | Quang | 4 h | Tue 15 Dec |
| **2.3–2.4 (Minh)** | | | | | |
| M2-04 | Room Service: schema, branches and rooms CRUD, room events | Minh | Khoa | 7 h | Fri 18 Dec |
| M2-05 | Rooms page (2.4), with Select and Chip | Minh | Phuc | 4 h | Sat 19 Dec |
| **2.1–2.2 (Quang)** | | | | | |
| M2-06 | Account Service: directory and shard schemas | Quang | Minh | 5 h | Wed 16 Dec |
| M2-07 | Register a local account and send the activation email (BE) | Quang | Minh | 8 h | Fri 18 Dec |
| M2-08 | Register, activation and sign-in pages, with Field, Button and Password rule | Quang | Quan | 7 h | Sat 19 Dec |
| M2-09 | Shared `httpClient` with in-memory token and refresh once on 401 | Quang | Phuc | 3 h | Wed 16 Dec |
| **2.5–2.6 (Khoa)** | | | | | |
| M2-10 | Shared Kafka messaging library (`pp-messaging`) | Khoa | Quan | 8 h | Thu 17 Dec |
| M2-11 | API contract: align PP v0.5.1 with CP v0.6 | Khoa | Quan | 3 h | Sat 19 Dec |
| M2-12 | Booking Service: shard and directory schemas, ShardRouter | Khoa | Minh | 8 h | Sat 19 Dec |
| M2-13 | Bookings list page (2.6), with Tabs, Status and `useTabs` | Khoa | Minh | 4 h | Sat 19 Dec |
| **2.7–2.8 (Quan)** | | | | | |
| M2-14 | Rating and Discount services: skeletons and schemas | Quan | Khoa | 4 h | Wed 16 Dec |
| M2-15 | Discount packages and room policy API (BE) | Quan | Khoa | 8 h | Fri 18 Dec |
| M2-16 | Promotions page (2.8), with Confirm dialog, Toast and `useConfirmDialog` | Quan | Phuc | 7 h | Sat 19 Dec |
| **2.9–2.10 (Phuc)** | | | | | |
| M2-17 | PMS and Event services: skeletons and schemas | Phuc | Khoa | 4 h | Wed 16 Dec |
| M2-18 | PMS subscription status API (BE) | Phuc | Khoa | 5 h | Fri 18 Dec |
| M2-19 | Partner sharing page and the Profile PMS card (2.9), with Notice, Empty state and Toggle | Phuc | Minh | 6 h | Sat 19 Dec |
| M2-20 | Event Service: receive and store PP-07a requests | Phuc | Khoa | 4 h | Sat 19 Dec |
| **Records** | | | | | |
| M2-21 | Sprint 1 records: stand-ups, review and retrospective | Phuc + all | Quan | 3 h | Sun 20 Dec |

**Effort per member:**

| Member | Hours |
|---|---|
| Khoa | 32 h (Machine 4 6 h + CI 3 h + messaging 8 h + own features 15 h) |
| Quang | 23 h |
| Phuc | 22 h (includes the 3 h records task) |
| Minh | 19 h (integration 8 h + own features 11 h) |
| Quan | 19 h |
| **Team** | **115 h** |




**Load note:** Khoa owns Machine 4 and CI as well, so his share (32 h) is well above everyone else's (19–23 h). Machine 4 (M2-02), CI (M2-22) and messaging (M2-10) all block other members, so they come first, by Wed 16 – Thu 17 Dec. **Recommended:** move the Bookings page (M2-13, 4 h, mock data) and the contract update (M2-11, 3 h) to Sprint 2, which brings Khoa to 25 h. Neither blocks anyone in Sprint 1, and the contract isn't due until Fri 1 Jan. Already moved to Sprint 2 to keep the sprint small: the Gateway rate limiter, editing rooms, and the real data behind the booking list.

**Dependencies (each task's deadline is after all of these):**

| Task | Needs |
|---|---|
| M2-02, M2-03, M2-22, every service task | M2-01 |
| M2-06, M2-14, M2-17 (register with Eureka) · M2-04, M2-07, M2-15, M2-18 (reached through the Gateway) | M2-02 |
| M2-09 and every page task | M2-03 |
| M2-04, M2-12, M2-15, M2-20 (publish or consume on Kafka) | M2-10 |
| M2-07 | M2-06 |
| M2-04 | M2-10 |
| M2-12 (fills its tables from room events) | M2-04, M2-10 |
| M2-15 | M2-14, M2-10 |
| M2-18 | M2-17 |
| M2-20 | M2-17, M2-10 |
| Pages that call an API: M2-05, M2-08, M2-16, M2-19 | M2-09 and their own API (M2-04, M2-07, M2-15, M2-18) |
| M2-16 Promotions (uses `Field`, `Button`, `Toggle`) | step 1 of M2-08 and M2-19 |
| M2-13 Bookings (uses `Select` for the property filter) | step 1 of M2-05 |
| M2-05 Rooms (uses `Tabs`/`useTabs` for property tabs) | step 1 of M2-13 |
| Ownership checks (`403`) in M2-04, M2-15, M2-18 | the dev identity header from M2-02; real login replaces it in Sprint 2 |


---

# Integration · Tran Quang Minh (M2-01, M2-03) and Dang Cuu Dang Khoa (M2-02, M2-22)

## M2-01 · Monorepo layout and PP templates

- **Type / scope:** `chore(infra)`
- **Branch:** `chore/m2-01-monorepo-templates`
- **PR title:** `chore(infra): add monorepo layout and pp templates (M2-01)`
- **Owner:** Tran Quang Minh · **Reviewer:** Khuu Thien Quang · **Effort:** 4 h · **Deadline:** Mon 14 Dec
- **Why this reviewer:** Quang reviews the layout and templates as Minh’s partner on the shared Account/Profile service and the gateway.
- **Labels:** `chore`, `infra`, `integration`, `sprint-1`

**Why:**

- The repo holds only documents.
- The templates on `staging` were copied from the Customer Portal: they name Team 14, use CP scopes, and link to a missing PR template.

**Acceptance criteria:**

- [ ] **`backend/`:** a Maven multi-module project (Spring Boot 3.5, Java 21) with these modules:
  - libraries: `pp-messaging`, `pp-common`
  - services: `account-service`, `room-service`, `search-service`, `booking-service`, `rating-service`, `discount-service`, `pms-service`, `event-service`
  - infrastructure: `gateway`, `discovery`
- [ ] **`frontend/`:** the PP web app (React 18, Vite, TypeScript), taken from `buildwithcode/`.
- [ ] **`infra/`:** `docker-compose.yml` and `.env.example`, with no secrets. Each service has a Dockerfile and `/actuator/health`.
- [ ] **Templates updated for PP:**
  - the team name, Team 13
  - the branch flow, feature → `staging` → `main`
  - the PP scope list
  - a PP review checklist, replacing CP order states and payment-provider callbacks
  - a new `.github/pull_request_template.md`

**Definition of Done:**

- [ ] `mvn -B verify` and `npm run build` pass locally.
- [ ] Reviewer approved; P0–P2 findings copied into this issue.
- [ ] Merged into `staging`.
- [ ] `docker compose up` starts every container.

## M2-02 · Machine 4 stack: Kafka, Eureka with credentials, API Gateway

- **Type / scope:** `feat(machine4)`
- **Branch:** `feat/m2-02-machine4-stack`
- **PR title:** `feat(machine4): run kafka, discovery and gateway together (M2-02)`
- **Owner:** Dang Cuu Dang Khoa · **Reviewer:** Khuu Thien Quang · **Effort:** 6 h · **Deadline:** Tue 15 Dec
- **Why this reviewer:** the Gateway’s JWE check, rate limit and login circuit breaker (BE-U04, U08) carry Quang’s 2.2 login work.
- **Requirements:** BE-U02, BE-U05, BE-U06, BE-U07, DEP-U04
- **Labels:** `feat`, `machine4`, `gateway`, `discovery`, `integration`, `sprint-1`
- **Why Khoa owns it:** every CP exchange (PP-01 to PP-10, CP-01, CP-05) runs on this Kafka, and the booking failover demo (PP-BOOK-U01) depends on the Gateway and Eureka setup.

**Acceptance criteria:**

- [ ] Kafka runs in KRaft mode. A script creates the `rs.pp.*` topics (contract §2) and the internal `pp.*` topics.
- [ ] Eureka requires a username and password. A client with wrong credentials can't register (BE-U06).
- [ ] The Gateway routes `/api/<service>/**` through Eureka (`lb://`).
- [ ] Until login exists (Sprint 2), the Gateway adds a **dev-only** `X-Provider-Id` header from a configured test account, and services read the provider from that header only. This lets Sprint 1 ownership checks (`403`) work. It is switched off by a profile flag, and Quang's JWE filter replaces it in Sprint 2.
- [ ] When a service has no instance, the Gateway returns `503` with `{ error: { code: "TEMPORARILY_UNAVAILABLE", retryable: true } }` and `Retry-After` (BE-U07).

**Definition of Done:**

- [ ] A script or test checks the 503 response and the failed registration.

*Sprint 2: the Redis rate limiter (100 requests / 60 s per client IP, `429` with `Retry-After`, BE-U04).*
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack as the "machine4" profile, with green health checks.

## M2-03 · Frontend shell, Style E tokens and layout (desktop and mobile)

- **Type / scope:** `feat(frontend)`
- **Branch:** `feat/m2-03-web-shell-tokens`
- **PR title:** `feat(frontend): add app shell, style e tokens and layout (M2-03)`
- **Owner:** Tran Quang Minh · **Reviewer:** Khuu Thien Quang · **Effort:** 4 h · **Deadline:** Tue 15 Dec
- **Why this reviewer:** the shell hosts Quang’s `httpClient`, `sessionStore` and the sign-in routes.
- **Requirements:** FE-L01, FE-L05, FE-S02 · Figma "Style E" (desktop and mobile)
- **Labels:** `feat`, `frontend`, `integration`, `sprint-1`

**Acceptance criteria:**

- [ ] Folders: `app/`, `config/`, `utils/`, `services/http/`, `stores/`, `components/common/`, `components/headless/`, `features/<feature>/{ui,hooks,headless,services}`.
- [ ] Style E colours, radius, spacing and type ramp (Instrument Sans) live in one tokens file, taken from the Figma variables.
- [ ] **Desktop:** a top bar with Bookings, Guest view, Rooms, Reviews, Promotions, Events and Profile.
- [ ] **Mobile (390 px):** a top bar plus a tab bar (Bookings, Rooms, Search, Reviews, More). Routes exist for every feature, with placeholder pages.
- [ ] A lint rule enforces the layers: `ui/` must not import `services/` or `stores/`.

**Definition of Done:**

- [ ] `npm run build` passes. Checked by eye at 1440 px and 390 px.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Served by the Nginx container in the Compose stack.
## M2-22 · CI checks `backend` and `frontend`, and branch protection

- **Type / scope:** `ci(ci)`
- **Branch:** `ci/m2-22-required-checks`
- **PR title:** `ci(ci): add backend and frontend required checks (M2-22)`
- **Owner:** Dang Cuu Dang Khoa · **Reviewer:** Tran Quang Minh · **Effort:** 3 h · **Deadline:** Wed 16 Dec
- **Why this reviewer:** the CI builds Minh's monorepo layout (M2-01), so he knows what each job must run.
- **Requirements:** TW-S01 (frequent GitHub use), template rule "merge after one approval and green `backend` and `frontend` checks"
- **Labels:** `ci`, `integration`, `sprint-1`

**Why:** the templates require green `backend` and `frontend` checks before a merge, but there is no CI. Also, `staging` no longer requires an approving review.

**Acceptance criteria:**

- [ ] A GitHub Actions workflow runs on every PR into `staging` and `main`:
  - job `backend`: `mvn -B verify`, with Testcontainers able to start Kafka and PostgreSQL
  - job `frontend`: `npm ci`, `npm run typecheck`, `npm run build`, `npm test`
- [ ] Both jobs cache dependencies (Maven, npm), so a run takes a few minutes.
- [ ] Branch protection on `staging` and `main`: both checks are required, 1 approval is required, admins included, and force pushes are blocked.
- [ ] The README explains how to run the same checks locally.

**Definition of Done:**

- [ ] A test PR shows both checks; a failing check blocks the merge; a PR without approval can't merge.
- [ ] Reviewer approved; P0–P2 findings copied into this issue.
- [ ] Merged into `staging`.

*No deployment item: CI is the pipeline itself, not an app that gets deployed.*

# 2.3 Profile · 2.4 Rooms · Tran Quang Minh

## M2-04 · Room Service: schema, branches and rooms CRUD, room events

- **Type / scope:** `feat(room)`
- **Branch:** `feat/m2-04-room-crud-events`
- **PR title:** `feat(room): add branch and room crud with room events (M2-04)`
- **Owner:** Tran Quang Minh · **Reviewer:** Dang Cuu Dang Khoa · **Effort:** 7 h · **Deadline:** Fri 18 Dec
- **Why this reviewer:** Booking and Search consume `pp.room.events` to fill `room_snapshot`, `room_locator` and `search_listing`.
- **Requirements:** PP-ROOM-S01, S02, S03, S06, BE-U03 · ERD "2.4 Room resources"
- **Labels:** `feat`, `room`, `db`, `sprint-1`

**Acceptance criteria:**

- [ ] Flyway migrations create `branch`, `room`, `room_image`, `amenity`, `room_amenity`, `branch_archive`, `room_archive`, `provider_snapshot`, `service_city` and `outbox_event` on **two Room DB shards, one per branch country** (report §3.3). Hibernate uses `ddl-auto: validate`.
- [ ] REST API to create, list and view branches and rooms. Each write goes to the shard of the branch's country; reads target that shard only. Editing comes in Sprint 2.
- [ ] A city outside our sub-region is rejected.
- [ ] Changes from anyone but the owning provider get `403`.
- [ ] Every change writes `room.upserted` (with `source_version`) to the outbox, which publishes it on `pp.room.events` through `pp-messaging`.

**Definition of Done:**

- [ ] Tests: CRUD, the `403` ownership check, the city rule, and that the outbox row is written in the same transaction.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack, registers with Eureka, and is reachable through the Gateway.

## M2-05 · Rooms page (2.4), with Select and Chip

- **Type / scope:** `feat(room)`
- **Branch:** `feat/m2-05-rooms-page`
- **PR title:** `feat(room): add rooms page with property tabs and room list (M2-05)`
- **Owner:** Tran Quang Minh · **Reviewer:** Tran Kiem Phuc · **Effort:** 4 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** Phuc’s Partner sharing page lists the same rooms, and his PMS card sits on Minh’s Profile page.
- **Requirements:** PP-ROOM-S02, S03, S06, FE-L01–L04, FE-M01 · Figma "2.4 Rooms" and "M · 2.4 Rooms"
- **Labels:** `feat`, `room`, `frontend`, `sprint-1`
- **Two-step delivery:** step 1, the common components `Select` and `Chip`, is merged by **Thu 17 Dec** in its own PR (`Refs #`), because Khoa's Bookings page (M2-13) uses `Select`. Step 2, the page itself, is merged by the issue deadline (`Closes #`).

**Acceptance criteria:**

- [ ] The Rooms page lists properties and their rooms from the M2-04 API, on desktop and mobile, as in Figma.
- [ ] Layers: UI → `useRooms` hook → `roomService` → `httpClient`.
- [ ] Common components `Select` and `Chip` are in `components/common/`, split into separate files per package (FE-M02).

**Definition of Done:**

- [ ] `npm test` covers the hook. Checked by eye against Figma at 1440 px and 390 px.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Included in the frontend container and working against Room Service through the Gateway.

*Sprint 2: edit and archive a room, images, add a property, and the Profile pages (2.3).*

# 2.1 Registration · 2.2 Login and session · Khuu Thien Quang

## M2-06 · Account Service: directory and shard schemas

- **Type / scope:** `feat(db)`
- **Branch:** `feat/m2-06-account-schemas`
- **PR title:** `feat(db): add account directory and shard schemas (M2-06)`
- **Owner:** Khuu Thien Quang · **Reviewer:** Tran Quang Minh · **Effort:** 5 h · **Deadline:** Wed 16 Dec
- **Why this reviewer:** 2.1–2.3 run in one Account Service; Minh’s Profile uses `provider_account` and the account shards.
- **Requirements:** PP-REG-U03, PP-LOGIN-U03, BE-U03 · ERD "2.1 Registration", "Shared Provider Identity", "2.2 Login and sessions"
- **Labels:** `feat`, `db`, `account`, `sprint-1`

**Acceptance criteria:**

- [ ] **Directory DB:** `country`, `shard`, `residence_shard_map`, `registration_attempt`, `account_placement`, `login_directory_entry`, `sso_identity`, `account_move`.
- [ ] **Two account shards:** `provider_account`, `activation_challenge`, `activation_send`, `resend_request`, `app_session`, `failed_login`, `shard_account_guard`, `shard_registration_outcome`, `outbox_event`.
- [ ] Each database has its own connection string (BE-U03).
- [ ] Seed data: our two countries, each mapped to a shard.

**Definition of Done:**

- [ ] Migrations run cleanly on empty databases. The constraints match the ERD.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack with the directory DB and 2 shard databases.

## M2-07 · Register a local account and send the activation email (BE)

- **Type / scope:** `feat(account)`
- **Branch:** `feat/m2-07-register-activate-api`
- **PR title:** `feat(account): register local accounts and send activation email (M2-07)`
- **Owner:** Khuu Thien Quang · **Reviewer:** Tran Quang Minh · **Effort:** 8 h · **Deadline:** Fri 18 Dec
- **Why this reviewer:** a Profile country change moves the account between shards (PROFILE-U02), so it reuses this registration placement and validation.
- **Requirements:** PP-REG-S01, S02, S03, S04, M01, M02, M03, U03
- **Labels:** `feat`, `account`, `sprint-1`

**Acceptance criteria:**

- [ ] `POST /api/account/register` accepts exactly the 7 registration fields.
- [ ] The email is unique across all shards, compared in lowercase (S02).
- [ ] The password, email and phone rules are checked on the server too. A direct API call that skips the browser gets `400` with `fieldErrors` (M01–M03).
- [ ] The account is saved on the shard chosen from the country of residence (U03). A retry with the same attempt doesn't create a second account.
- [ ] An activation email is sent through SMTP (MailHog in the Compose stack).
  - The link activates the account once and expires after 24 h.
  - "Send it again" works.
  - Password login is refused until the account is activated (S03).

**Definition of Done:**

- [ ] Tests: valid registration, duplicate email, each invalid field, a direct API call, activating twice, and an expired link.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack, with the email visible in MailHog.

## M2-08 · Register, activation and sign-in pages, with Field, Button and Password rule

- **Type / scope:** `feat(account)`
- **Branch:** `feat/m2-08-register-signin-pages`
- **PR title:** `feat(account): add register, activation and sign-in pages (M2-08)`
- **Owner:** Khuu Thien Quang · **Reviewer:** Nguyen Minh Quan · **Effort:** 7 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** Quan’s promotion form reuses `Field`, `Button` and the validation pattern.
- **Requirements:** PP-REG-S01, M01–M03, FE-L01–L04, FE-M01, FE-M02 · Figma "2.1 Register", "2.1 Register · fix these fields", "2.1 Turn on your account", "2.1 Account is on", "2.1 Activation link expired", "2.1–2.2 Sign in" (desktop and mobile)
- **Labels:** `feat`, `account`, `frontend`, `sprint-1`
- **Two-step delivery:** step 1, the common components `Field`, `Button` and `Password rule`, is merged by **Thu 17 Dec** in its own PR (`Refs #`), because Quan's Promotions form (M2-16) uses `Field` and `Button`. Step 2, the page itself, is merged by the issue deadline (`Closes #`).

**Acceptance criteria:**

- [ ] The pages match Figma on desktop and mobile. They show field errors from browser checks and from the server's `fieldErrors`.
- [ ] Layers: UI → `useRegisterForm` hook → `accountService` → `httpClient`.
- [ ] Common components `Field`, `Button` and `PasswordRule` are in `components/common/`, split into separate files per package (FE-M02).
- [ ] The sign-in page layout is in place. Login itself (JWE) is Sprint 2.

**Definition of Done:**

- [ ] `npm test` covers the validation hook. Checked by eye against Figma.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Registration works end to end through the Gateway in the Compose stack.

## M2-09 · Shared `httpClient` with in-memory token and refresh once on 401

- **Type / scope:** `feat(frontend)`
- **Branch:** `feat/m2-09-http-client-session`
- **PR title:** `feat(frontend): add shared http client with session refresh (M2-09)`
- **Owner:** Khuu Thien Quang · **Reviewer:** Tran Kiem Phuc · **Effort:** 3 h · **Deadline:** Wed 16 Dec
- **Why this reviewer:** Phuc’s PMS pages are among the first to call the API and need the refresh-on-401 behaviour.
- **Requirements:** FE-S03, FE-L04, PP-LOGIN-U02 (session handling)
- **Labels:** `feat`, `frontend`, `account`, `sprint-1`

**Acceptance criteria:**

- [ ] `httpClient` supports GET, POST, PUT, PATCH and DELETE, with headers and request bodies (FE-S03).
- [ ] It keeps the access token in memory (`sessionStore`) and adds it to each request.
- [ ] On a `401` it refreshes once and retries the request. A second `401` sends the user to sign in.
- [ ] Errors become an `ApiError` with `code`, `message`, `retryable`, `httpStatus` and an optional `fieldErrors`.
- [ ] Every feature service uses this client. No component calls `fetch` itself.

**Definition of Done:**

- [ ] Unit tests: the token is added, refresh happens once, the error is mapped.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Included in the frontend container build.

*Sprint 2: login (email or phone) with JWE, the 5-tries lockout, Redis revocation and the Gateway JWE filter.*

# 2.5 Search · 2.6 Booking & Payments · Dang Cuu Dang Khoa

## M2-10 · Shared Kafka messaging library (`pp-messaging`)

- **Type / scope:** `feat(messaging)`
- **Branch:** `feat/m2-10-pp-messaging`
- **PR title:** `feat(messaging): add envelope, request reply, outbox and inbox (M2-10)`
- **Owner:** Dang Cuu Dang Khoa · **Reviewer:** Nguyen Minh Quan · **Effort:** 8 h · **Deadline:** Thu 17 Dec
- **Why this reviewer:** Quan’s discount responder is the first internal request/reply built on `pp-messaging`.
- **Requirements:** INT-U01, INT-U02, INT-U03, BE-U02 · contract §1.2, §1.3 (D1), §8
- **Labels:** `feat`, `messaging`, `sprint-1`

**Why Khoa:** most CP ↔ PP Kafka traffic is Search and Booking (PP-01 to PP-10, CP-01, CP-05), and Khoa wrote that contract.

**Acceptance criteria:**

- [ ] **Envelope:** `messageId`, `correlationId`, `type`, `timestamp`, `attempt`, `payload`. A reply is either `{ data }` or `{ error: { code, message, retryable } }`.
- [ ] **Request/reply client:** matches the reply by `correlationId`.
  - It waits 5 s per attempt and resends up to 3 times with the same `correlationId`, a new `messageId`, and `attempt` + 1.
  - When all attempts time out, the result is `UNKNOWN`, never a failure.
- [ ] **Transactional outbox:** an `outbox_event` table and a relay that publishes after commit.
- [ ] **Inbox:** drops duplicate incoming messages by `messageId`.
- [ ] A short README shows other members how to send, reply and publish with it.

**Definition of Done:**

- [ ] Unit tests: reply matched by `correlationId`, a resend after a timeout, `UNKNOWN` after the last attempt, a duplicate `messageId` ignored.
- [ ] An integration test against Kafka in Testcontainers passes.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] A sample producer and consumer use it in the Compose stack. Its first real users are Room events (M2-04, Fri) and Booking (M2-12, Sat).

## M2-11 · API contract: align PP v0.5.1 with CP v0.6

- **Type / scope:** `docs(contract)`
- **Branch:** `docs/m2-11-contract-cp-v06`
- **PR title:** `docs(contract): align pp contract with cp v0.6 (M2-11)`
- **Owner:** Dang Cuu Dang Khoa · **Reviewer:** Nguyen Minh Quan · **Effort:** 3 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** the contract also covers CP-02/CP-03 ratings and CP-04 membership, which Quan’s discounts depend on.
- **Requirements:** TW-S06, TW-M01, TW-U04
- **Labels:** `docs`, `contract`, `sprint-1`

**Acceptance criteria:**

- [ ] A diff list between CP v0.6 and PP v0.5.1, posted in this issue.
- [ ] Each of these points is raised with Team 14, with PP's position:
  - per-night availability for PP-03
  - whether a cancellation needs an in-between "waiting for the property" state on PP-05
  - a "property reply" to reviews on CP-03
  - the open items D3, D16, D18 and R1–R9
- [ ] PP contract v0.6 draft, with its change log updated. The M2 contract is due on Friday of Week N−2, which we think is 1 Jan 2027 (to confirm).

**Definition of Done:**

- [ ] Reviewer approved.
- [ ] Sent to Team 14, with the link in this issue.
- [ ] Merged into `staging`.

*No deployment item: this is a documentation task.*

## M2-12 · Booking Service: shard and directory schemas, ShardRouter

- **Type / scope:** `feat(booking)`
- **Branch:** `feat/m2-12-booking-shards-router`
- **PR title:** `feat(booking): add sharded booking schema and shard router (M2-12)`
- **Owner:** Dang Cuu Dang Khoa · **Reviewer:** Tran Quang Minh · **Effort:** 8 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** `room_snapshot`, `room_locator` and `branch_shard_map` are filled from Minh’s room events.
- **Requirements:** BE-M07, BE-U03, PP-BOOK-S02 · ERD "2.6 Reservations and payments" and the Booking Directory DB · contract §4.2, §7
- **Labels:** `feat`, `booking`, `db`, `sprint-1`

**Acceptance criteria:**

- [ ] **Two booking shards:** `booking_quote`, `quote_hold_night`, `room_snapshot`, `room_inventory_day`, `order_decision`, `booking`, `payment`, `payment_operation`, `booking_status_history`, `cancellation_command`, `outbox_event`. CHECK constraint: held + reserved ≤ total, and both are ≥ 0.
- [ ] **Directory DB:** `command_dispatch`, `room_locator`, `branch_shard_map`, `booking_locator`, `order_locator`, `customer_booking_index`.
- [ ] **`ShardRouter`** finds the shard in three ways:
  - `roomId` → `room_locator` → `branch_shard_map`
  - `quoteId` or `bookingId` → `booking_locator`
  - a new branch is assigned a shard
- [ ] A consumer of `pp.room.events` fills `room_snapshot`, `room_locator` and `branch_shard_map`. It skips events with an older `source_version`.

**Definition of Done:**

- [ ] Tests:
  - the router picks the right shard
  - an unknown room gives a clear error
  - a repeated event changes nothing
  - the CHECK constraint rejects overbooking
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack with 2 shard databases and 1 directory database.

## M2-13 · Bookings list page (2.6), with Tabs, Status and `useTabs`

- **Type / scope:** `feat(booking)`
- **Branch:** `feat/m2-13-bookings-list-page`
- **PR title:** `feat(booking): add bookings list page with status tabs (M2-13)`
- **Owner:** Dang Cuu Dang Khoa · **Reviewer:** Tran Quang Minh · **Effort:** 4 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** the booking workflow list is PP-ROOM-M02, a 2.4 requirement, and Minh’s property tabs reuse `useTabs`.
- **Requirements:** PP-ROOM-M02, PP-BOOK-S01, FE-L01–L05, FE-M01, FE-M02, FE-U01 · Figma "2.6 New requests", "2.6 No new requests", "M · 2.6 New requests"
- **Labels:** `feat`, `booking`, `frontend`, `headless`, `sprint-1`
- **Two-step delivery:** step 1, the common components `Tabs`, `Status` and `useTabs`, is merged by **Thu 17 Dec** in its own PR (`Refs #`), because Minh's Rooms page (M2-05) uses `Tabs` and `useTabs`. Step 2, the page itself, is merged by the issue deadline (`Closes #`).

**Acceptance criteria:**

- [ ] The Bookings page matches Figma on desktop (table) and mobile (cards):
  - tabs: New requests, Confirmed, Cancelled, Checked out, Archived
  - a property filter
  - newest pending first
  - an empty state
- [ ] Data comes from a mock `bookingService` that uses the contract's `BookingSummary` shape. It switches to the real API in Sprint 2, when GET `/api/bookings` exists.
- [ ] Common component `Tabs` and headless hook `useTabs` (active tab, keyboard navigation, ARIA, no markup). They're reused by Minh's property tabs, so presentation changes per page (FE-U01, FE-U02).
- [ ] Common component `Status`, with the states from Figma.
- [ ] `bookingFilterStore` (tab and property) lives in `stores/` (FE-L05). The property filter can be a placeholder until Room data is wired in Sprint 2.

**Definition of Done:**

- [ ] `npm test` covers `useTabs` and the list hook. Checked by eye against Figma at 1440 px and 390 px.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Included in the frontend container build.

*Sprint 2: Search read model and projector, PP-01/02/03 over Kafka, PP-08 quote and hold, PP-04 reservation, PP-10, the Guest view search page with `useInfiniteList`.*

# 2.7 Ratings · 2.8 Discounts · Nguyen Minh Quan

## M2-14 · Rating and Discount services: skeletons and schemas

- **Type / scope:** `feat(db)`
- **Branch:** `feat/m2-14-rating-discount-schemas`
- **PR title:** `feat(db): add rating and discount service schemas (M2-14)`
- **Owner:** Nguyen Minh Quan · **Reviewer:** Dang Cuu Dang Khoa · **Effort:** 4 h · **Deadline:** Wed 16 Dec
- **Why this reviewer:** the discount package is frozen into Khoa’s `booking_quote`, and the rating is copied to `search_provider_rating`.
- **Requirements:** BE-U03 · ERD "2.7 Rating statistics" and "2.8 Premium discounts"
- **Labels:** `feat`, `db`, `rating`, `discount`, `sprint-1`

**Acceptance criteria:**

- [ ] **Rating DB:** `rating_request`, `provider_rating_cache`.
- [ ] **Discount DB:** `discount_package`, `room_policy`, with a composite FK on `(package_id, provider_id)` so a room can't use another provider's package. This is the fix from the ERD review.
- [ ] Both services register with Eureka and are reachable through the Gateway.

**Definition of Done:**

- [ ] Migrations run cleanly and the constraints match the ERD.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Both run in the Compose stack with green health checks.

## M2-15 · Discount packages and room policy API (BE)

- **Type / scope:** `feat(discount)`
- **Branch:** `feat/m2-15-discount-packages-api`
- **PR title:** `feat(discount): manage packages and room policies (M2-15)`
- **Owner:** Nguyen Minh Quan · **Reviewer:** Dang Cuu Dang Khoa · **Effort:** 8 h · **Deadline:** Fri 18 Dec
- **Why this reviewer:** Khoa’s PP-08 quote calls `pp.discount.request` for the package and percentage.
- **Requirements:** PP-DISCOUNT-S01, S02
- **Labels:** `feat`, `discount`, `sprint-1`

**Acceptance criteria:**

- [ ] REST API to create, list, start, end and save a draft of a package. A package has a name and a percentage only.
- [ ] Assign or unassign a package to a room. Each room can have only one package.
- [ ] Ending a package stops new quotes using it. Existing bookings keep their price.
- [ ] A Kafka responder on `pp.discount.request` / `.response` returns the room's package and percentage, for Booking's PP-08 quote. It uses `pp-messaging`.
- [ ] The calculation and eligibility rules are written in the README: Premium only, and rounding in minor units.

**Definition of Done:**

- [ ] Tests: CRUD, ownership `403`, one package per room, and the responder echoing the `correlationId`.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack.

## M2-16 · Promotions page (2.8), with Confirm dialog, Toast and `useConfirmDialog`

- **Type / scope:** `feat(discount)`
- **Branch:** `feat/m2-16-promotions-page`
- **PR title:** `feat(discount): add promotions page with end dialog (M2-16)`
- **Owner:** Nguyen Minh Quan · **Reviewer:** Tran Kiem Phuc · **Effort:** 7 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** Phuc’s PMS payment dialog reuses `ConfirmDialog`, `useConfirmDialog` and `Toast`.
- **Requirements:** PP-DISCOUNT-S01, FE-L01–L04, FE-M01, FE-M02, FE-U01 · Figma "2.8 Promotions", "2.8 End a promotion", "2.8 No promotions yet" (desktop and mobile)
- **Labels:** `feat`, `discount`, `frontend`, `headless`, `sprint-1`
- **Two-step delivery:** step 1, the common components `Confirm dialog`, `Toast` and `useConfirmDialog`, is merged by **Thu 17 Dec** in its own PR (`Refs #`), because Sprint 2 pages (cancel booking, archive room, PMS payment) use them. Step 2, the page itself, is merged by the issue deadline (`Closes #`).

**Acceptance criteria:**

- [ ] The Promotions page matches Figma on desktop and mobile:
  - a list of packages
  - a form for a new package or a draft
  - room assignment with toggles
  - the end dialog
  - an empty state
- [ ] Layers: UI → `usePromotions` hook → `discountService` → `httpClient`.
- [ ] Common components `ConfirmDialog` and `Toast`.
- [ ] Headless hook `useConfirmDialog`: open and close, focus trap, an optional reason field, and a returned promise. It's reused by Khoa's cancel booking and Minh's archive room (FE-U01).

**Definition of Done:**

- [ ] `npm test` covers `useConfirmDialog` and the page hook. Checked by eye against Figma.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Working against Discount Service through the Gateway in the Compose stack.

*Sprint 2: CP-02/CP-03 rating requests over Kafka (with resend), and the Reviews pages.*

# 2.9 PMS · 2.10 Regional events · Tran Kiem Phuc

## M2-17 · PMS and Event services: skeletons and schemas

- **Type / scope:** `feat(db)`
- **Branch:** `feat/m2-17-pms-event-schemas`
- **PR title:** `feat(db): add pms and event service schemas (M2-17)`
- **Owner:** Tran Kiem Phuc · **Reviewer:** Dang Cuu Dang Khoa · **Effort:** 4 h · **Deadline:** Wed 16 Dec
- **Why this reviewer:** event suggestions need Search’s top-2, and partner bookings go through Khoa’s booking flow.
- **Requirements:** BE-U03 · ERD "2.9 PMS subscription" and "2.10 Regional events"
- **Labels:** `feat`, `db`, `pms`, `event`, `sprint-1`

**Acceptance criteria:**

- [ ] **PMS DB:** `pms_subscription`, `pms_payment`, `pms_room_publication`.
- [ ] **Event DB:** `event_request`, `event_message`. There's no scheduling status: CP owns the schedule (contract §5, D13).
- [ ] Both services register with Eureka.

**Definition of Done:**

- [ ] Migrations run cleanly and the constraints match the ERD.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Both run in the Compose stack with green health checks.

## M2-18 · PMS subscription status API (BE)

- **Type / scope:** `feat(pms)`
- **Branch:** `feat/m2-18-pms-status-api`
- **PR title:** `feat(pms): return subscription status and period (M2-18)`
- **Owner:** Tran Kiem Phuc · **Reviewer:** Dang Cuu Dang Khoa · **Effort:** 5 h · **Deadline:** Fri 18 Dec
- **Why this reviewer:** Booking and Search must check PMS entitlement before serving partner platforms (PP-PMS-S02).
- **Requirements:** PP-PMS-S01
- **Labels:** `feat`, `pms`, `sprint-1`

**Acceptance criteria:**

- [ ] `GET /api/pms/subscription` returns the status (`NONE`, `ACTIVE` or `EXPIRED`) and the period, for the signed-in provider only.
- [ ] A subscription is `ACTIVE` only while today is inside its period.
- [ ] Payment (200 USD through the sandbox) isn't part of this issue; it's Sprint 2.

**Definition of Done:**

- [ ] Tests: each status, the boundary days of the period, and `403` for another provider.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack, reachable through the Gateway.

## M2-19 · Partner sharing page and the Profile PMS card (2.9), with Notice, Empty state and Toggle

- **Type / scope:** `feat(pms)`
- **Branch:** `feat/m2-19-partner-sharing-page`
- **PR title:** `feat(pms): add partner sharing page and profile card (M2-19)`
- **Owner:** Tran Kiem Phuc · **Reviewer:** Tran Quang Minh · **Effort:** 6 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** the PMS card sits in Minh’s Profile slot and the sharing toggles list Minh’s rooms.
- **Requirements:** PP-PMS-S01, FE-L01–L04, FE-M01, FE-M02 · Figma "2.9 Partner sharing · not subscribed", "2.9 Sharing ended", "2.9 Sharing active · choose rooms", and the PMS card on "2.3 Property profile" (desktop and mobile)
- **Labels:** `feat`, `pms`, `frontend`, `sprint-1`
- **Two-step delivery:** step 1, the common components `Notice`, `Empty state` and `Toggle`, is merged by **Thu 17 Dec** in its own PR (`Refs #`), because Quan's Promotions page (M2-16) uses `Toggle` for room assignment. Step 2, the page itself, is merged by the issue deadline (`Closes #`).

**Acceptance criteria:**

- [ ] The Partner sharing page shows the not subscribed, active and ended states from the M2-18 API, as in Figma. The room toggles are shown read-only until Sprint 2.
- [ ] The `PmsStatusCard` component is built and shown on the Partner sharing page. The Profile page doesn't exist until Sprint 2 (2.3), so placing the card there through Minh's slot is a Sprint 2 task. Phuc doesn't edit Minh's page code.
- [ ] Layers: UI → `usePmsSubscription` hook → `pmsService` → `httpClient`.
- [ ] Common components `Notice`, `EmptyState` and `Toggle`.

**Definition of Done:**

- [ ] `npm test` covers the hook. Checked by eye against Figma.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Working against PMS Service through the Gateway in the Compose stack.

## M2-20 · Event Service: receive and store PP-07a requests

- **Type / scope:** `feat(event)`
- **Branch:** `feat/m2-20-event-suggestion-requests`
- **PR title:** `feat(event): receive and store event suggestion requests (M2-20)`
- **Owner:** Tran Kiem Phuc · **Reviewer:** Dang Cuu Dang Khoa · **Effort:** 4 h · **Deadline:** Sat 19 Dec
- **Why this reviewer:** the PP-07a reply is built from Search’s top-2 providers.
- **Requirements:** PP-EVENT-S01, PP-EVENT-U01 · contract §5 (PP-07a)
- **Labels:** `feat`, `event`, `messaging`, `sprint-1`

**Acceptance criteria:**

- [ ] A listener on `rs.cp.event.favorite.request` (type `event.suggestions.request`) stores the request in `event_request`. It uses `pp-messaging` and drops duplicates through the inbox.
- [ ] For now it replies on `rs.cp.event.favorite.response` with the same `correlationId` and an empty `providers: []`. The real top-2 from Search is Sprint 2.
- [ ] An event that has already ended returns the final error `EVENT_ENDED`.
- [ ] A resend with the same `correlationId` and `favoriteId` returns the stored reply.

**Definition of Done:**

- [ ] Tests: store and reply, a duplicate request, `EVENT_ENDED`.
- [ ] Reviewer approved; P0–P2 findings copied here.
- [ ] Merged into `staging`.
- [ ] Runs in the Compose stack, consuming from Kafka.

*Sprint 2: PMS payment through the sandbox, room sharing toggles, the PP-07a top-2 from Search, and the Events pages.*

# Records

## M2-21 · Sprint 1 records: stand-ups, review and retrospective

- **Type / scope:** `docs(docs)`
- **Owner:** Tran Kiem Phuc, with all members · **Reviewer:** Nguyen Minh Quan · **Effort:** 3 h · **Deadline:** Sun 20 Dec
- **Why this reviewer:** records task; Quan has the lightest review load.
- **Requirements:** TW-S04, TW-S05, TW-M01
- **Labels:** `docs`, `process`, `sprint-1`
- **Board column:** Documentation

**Acceptance criteria:**

- [ ] Stand-up minutes for Mon 14 and Thu 17 Dec. For each member they record did / do / blocks, and each is uploaded within 24 h.
- [ ] Sprint review on Sun 20 Dec: each member demos their own backend and frontend work.
- [ ] Retrospective notes: what worked, barriers, risks, improvements.
- [ ] Unfinished issues move to Sprint 2 with a reason.

**Definition of Done:**

- [ ] All records are on the board under Documentation.
- [ ] The reviewer checked that every member appears in each record.

*No deployment item: this is a records task.*

---

## Later sprints (each member continues their own features, backend and frontend)

| Sprint | Dates | Khoa (2.5, 2.6) | Quang (2.1, 2.2) | Minh (2.3, 2.4) | Quan (2.7, 2.8) | Phuc (2.9, 2.10) |
|---|---|---|---|---|---|---|
| 2 | 21–27 Dec | Gateway rate limiter (BE-U04); Search read model, PP-01/02/03 over Kafka, Guest view page; PP-08, PP-04, PP-10 | Login with JWE, lockout, Redis revocation, Gateway JWE filter; sign-in pages | Edit and archive rooms, images, edit room and property pages; Profile API and page | CP-02/03 over Kafka with resend; Reviews pages | PMS payment through the sandbox, room sharing; PP-07a top-2; Events pages |
| 3 | 28 Dec – 3 Jan | Approve, cancel, PP-05, PP-09/CP-05, CP-01; booking detail and money states pages. **Contract due Fri 1 Jan (to confirm)** | Google SSO, refresh tokens, circuit breaker | Shard move on country change (PROFILE-U02); booking archive list | Discount applied in quotes, end-to-end with Booking | Partner access only while subscribed (PMS-S02) |
| 4 | 4–10 Jan | Booking failover demo (BOOK-U01); end-to-end with CP | Login failover demo | Five-machine deployment with Khoa on Machine 4 (all help) | End-to-end tests | End-to-end tests |
| Final | 11–13 Jan | Bug fixes, demo data | Bug fixes | Repo public 24 h before; squad ZIP | Contribution declaration | Peer review within 48 h after |
