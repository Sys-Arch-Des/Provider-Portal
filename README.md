# Provider-Portal

Design repository for the **RoomScanner Provider Portal (PP)**, Squad 7. The Provider Portal lets accommodation providers register, manage their profile, branches and rooms, take bookings, answer ratings, run discounts and publish regional events. It talks to the Customer Portal (CP) through Kafka.

## Team

| Full name | GitHub | Features |
|---|---|---|
| Tran Quang Minh | [MilkySin](https://github.com/MilkySin) | 2.3 Profile, 2.4 Rooms; overall integration |
| Khuu Thien Quang | [khuuthienquang123](https://github.com/khuuthienquang123) | 2.1 Registration, 2.2 Login and session |
| Dang Cuu Dang Khoa | [dangkhoa0203](https://github.com/dangkhoa0203) | 2.5 Search, 2.6 Booking |
| Nguyen Minh Quan | [Quanoscar09](https://github.com/Quanoscar09) | 2.7 Ratings, 2.8 Discounts |
| Tran Kiem Phuc | [Tkphuc](https://github.com/Tkphuc) | 2.10 Regional events; project records |

## Repository layout

| Path | Contents |
|---|---|
| `Project/Backend/` | The services, the Gateway and Eureka (Java 21, Spring Boot); see its README |
| `Project/Frontend/` | The web portal (React, TypeScript) |
| `Project/Infra/` | Docker Compose, database setup, and scripts for Machine 4 and the joint runs with CP |
| `Milestone1/` | Milestone 1 submission set: data model, the exact C4 diagram set (CamelCase names), design report, charter, API contract and minutes; its README lists what is still missing |
| `Documents/API Contract provider portal.md` | PP API contract v0.5 from Milestone 1. The current version is in the [API_CONTRACT_SQUAD7](https://github.com/Sys-Arch-Des/API_CONTRACT_SQUAD7) repository |
| `Documents/diagrams/merged/merged.drawio` | Final squad model: shared identifiers, CP data models, PP containers (C4 Level 2), data ownership, the full PP data model and the PP frontend containers |
| `Documents/diagrams/all-in-one/` | The same final model plus the combined backend and frontend draw.io files |
| `Documents/search-and-booking/` | Design notes and diagrams for 2.5 Search and 2.6 Booking |
| `Documents/meeting-minutes/` | Meeting minutes (later minutes are kept on the project board under Documentation) |

Open `.drawio` files with [draw.io](https://app.diagrams.net) or the draw.io extension for VS Code.

## Scope notes

- The PMS integration (2.9) was dropped on 20 December 2026. The ERD and the C4 diagrams in `merged.drawio` never included it.
- Bookings are sharded by `branch_id`; payments run in the Customer Portal (PP decides, CP executes).

## Checks (CI)

GitHub Actions (`.github/workflows/ci.yml`) runs two jobs on every pull request into `staging` and `main`. Both must be green, and the pull request needs one approval, before it can merge.

| Job | Run the same checks locally |
|---|---|
| `backend` | `cd Project/Backend && ./mvnw -B verify` (every module, `discount-service` and `rating-service` included). Needs JDK 21 and a running Docker: the tests start PostgreSQL and Kafka with Testcontainers. |
| `frontend` | `cd Project/Frontend && npm ci && npm run typecheck && npm run lint && npm run build && npm test` (Node 24). |

## Working process

Tasks are tracked on the [Provider-Portal project board](https://github.com/orgs/Sys-Arch-Des/projects/2). Each task has its own branch and a pull request into `staging`. `staging` is merged into `main` for a release.
