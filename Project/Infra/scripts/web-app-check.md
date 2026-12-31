# Web app check on real services · M2-69 (#289)

Every page of the web app, opened with sample data off (`VITE_USE_MOCK_API=false`) against the real services. Owner MilkySin, reviewer Khoa.

## Setup

| Item | Value |
|---|---|
| When | 29 December 2026, 15:40 to 16:06 (Vietnam time) |
| Build | `staging` at `f9ab5ca`: the web app and all service images built from it |
| Where | One Mac, the whole `docker-compose.yml` without `pms-service`. **Not the deployed machines** (#282) |
| Browser | Chrome 159, 1440 × 900 (desktop) and 390 × 844 (phone) |
| Sign-in | The "Sign in" button does not work on this build (W1). The test signed in through `POST /api/v1/auth/login` and the browser sent that token, so the Gateway checked it as usual. The dev Gateway was not used |
| Customer Portal | Played by a script on the local Kafka (now `play-customer-portal.mjs`, see [Run it again](#run-it-again)): membership (CP-04), ratings (CP-02, CP-03), quotes (PP-08) and orders (PP-04) |

## Pages

Each page was opened at both widths with data, with an empty account, and with its service stopped. "Pass" means that the page showed what the services hold, said so when there was nothing, showed a message with "Try again" when the service was stopped, and did not scroll sideways. A problem in any column makes the page a "Fail", also a small one. A button that only says "not available yet" does not (W9), because the page is honest about it.

| Page | With data | Empty | Service stopped | Result | Problem |
|---|---|---|---|---|---|
| `/register` | Pass | – | Pass (Account) | **Pass** | |
| `/activate` | Pass, from the link in the email | – | Pass (Account) | **Pass** | |
| `/sign-in` | Fail | – | Not checked | **Fail** | W1, W9 |
| `/bookings` | Pass | Pass | Pass (Booking, Room, Account) | **Pass** | |
| `/bookings/:id` | Pass: new, confirmed, cancelled | Pass: "Booking not found" | Pass (Booking) | **Pass** | |
| `/guest-view` | Fail: finds no property | Pass | Pass (Search, Room) | **Fail** | W3 |
| `/guest-view/rooms/:id` | Pass | Pass: asks for dates | Pass (Search) | **Pass** | |
| `/rooms` | Partly: no booked nights | Pass | Pass (Room, Account) | **Fail** | W6 |
| `/rooms/new` | Partly: the room is saved, its photos are not | Pass | Pass (Room) | **Fail** | W4 |
| `/rooms/properties/new` | Pass | Pass | Pass (Room) | **Pass** | |
| `/rooms/:id/edit` | Fail: no photos, no archiving | Fail | Pass (Room) | **Fail** | W4, W5, W7 |
| `/rooms/archived/:id` | Pass, with a room archived by SQL | Fail | Pass (Room) | **Fail** | W7 |
| `/reviews` | Pass | Pass | Pass (Rating) | **Pass** | |
| `/reviews/all` | Pass, first page of 13 reviews | Pass | Pass (Rating) | **Pass** | |
| `/promotions` | Pass: create, switch a room on and off | Pass | Pass (Discount, Room) | **Pass** | |
| `/events` | Fail: "this page is not built yet" | – | – | **Fail** | W2 |
| `/profile` | Partly: details and logo are saved, but the preview has no numbers and "Sign out" does nothing | – | Pass (Account) | **Fail** | W1, W8 |
| `/profile/password` | Pass: shows the sign-in methods. Changing them is not built and the page says so | – | Pass (Account) | **Pass** | W9 |
| `/more`, unknown address | Pass | – | – | **Pass** | |
| `/`, `/search` | Pass: open Bookings and Guest view | – | – | **Pass** | |

**Sample data:** no page showed any. With the switch off, all seven services of the web app use the HTTP version.

## Full path

| Step | `staging` | `staging` with the sign-in pull request #230 (`0df0f07`) |
|---|---|---|
| Sign in on the page | Fail (W1) | Pass. A wrong password is refused, and a signed-out visitor is sent to `/sign-in` |
| Add a property and a room | Pass | Pass |
| A booking arrives | Pass | Pass |
| Confirm it | Pass, and the Customer Portal was told (`APPROVED`) | Pass |
| Cancel another one | Pass: one declined, one cancelled after confirming. The money return was requested over Kafka | Pass: declined |
| Sign out | Fail (W1) | Pass |

So the full path did not work on this build of `staging`. It works with #230, merged on 31 December 2026, which changes only the web app.

## Problems

| ID | Problem | Issue | Owner |
|---|---|---|---|
| W1 | "Sign in" is always disabled, "Sign out" does nothing, and a signed-out visitor sees "We could not load…" on most pages | #163, merged in #230 after this build | khuuthienquang123 |
| W2 | Events is a placeholder. #176 and #177 build the page on sample data only. The Event Service has no HTTP endpoint yet, so the page has no real data after both are done | #176, #177 for the page. #359 for the real data | Tkphuc |
| W3 | Guest view finds no property, also with free rooms. Search has no provider names or categories yet, and it hides a room when either is missing. #290 publishes both, but registration does not ask for the category: a provider is not found until they choose "Type of property" on the profile. The page says "No places match these dates" | #290 | khuuthienquang123 |
| W4 | A room photo can't be saved: `503`. Compose has no storage for photos and does not pass its settings to Room Service | #346 | MilkySin |
| W5 | "Archive room" only says that archiving is waiting for Booking Service | #288, merged in #333 after this build | MilkySin |
| W6 | "Next 14 nights" on Rooms always says "Bookings not available yet". No service provides the booked nights to this page | #346 | MilkySin |
| W7 | A room that does not exist (`404`) shows "could not be loaded" and "Try again", which can never help. Small | #346 | MilkySin |
| W8 | "How guests see you" on the profile always says "Reviews and prices are unavailable right now". `GET /api/v1/providers/me/guest-preview` does not exist (`404`) | #346 | MilkySin |
| W9 | "Forgot it?" on `/sign-in` and "Change password" on `/profile/password` only say "not available yet". A provider who forgets the password cannot recover the account alone | No issue needed: out of scope for Milestone 2, decided in the review of #347 | – |

## Not checked

- The deployed web app (#282), Machine 4, and the real Customer Portal and PayPal.
- Google sign-in.
- The pages on `staging` after `f9ab5ca`. #338 changed Decline and Cancel: the request now needs `expectedStatus`, and Booking Service answers `400` without it. Repeat both steps, with the web app and Booking Service from the same build. #343 changed Rating Service: it now also asks the Customer Portal in the background and sends the answer to Search, so Guest view can show a rating that this build could not show. Repeat the ratings check with it too.

On a busy Mac, the Gateway sometimes answered `503` because its check of the session took longer than 2 seconds. The same calls worked when they were repeated.

## Run it again

You need Docker, Node 20 or newer, and `Project/Infra/.env` filled in from `.env.example`. **The build must contain #230**, which is on `staging` since 31 December 2026 (`ff51729`). Without it, "Sign in" is disabled (W1) and no portal page can be used by clicking.

For this check, look at these two in `.env`:

- Set `ACCOUNT_ACTIVATION_BASE_URL=http://localhost:3000`, so that the link in the activation email opens this web app.
- Make sure `BOOKING_ROOM_CHECK_ENABLED` is not `false`, or no room can be archived. Compose uses `true` when it is missing. On Machine 4, read the note in `.env.example` first.

**1. Start the services and the web app.** Run this from the project root:

```sh
docker compose -f Project/Infra/docker-compose.yml up -d --build --wait --scale pms-service=0
docker build --build-arg VITE_USE_MOCK_API=false -t provider-portal/web Project/Frontend
docker run -d --rm --name pp-web --network provider-portal_default -p 127.0.0.1:3000:80 provider-portal/web
```

- **Do not forget the build argument.** The image uses sample data without it, and the check would then say nothing about the services.
- The web app is not in `docker-compose.yml`. Its Nginx sends `/api` to `http://gateway:8080`, so the container must be in the Compose network. If the Gateway runs somewhere else, add `-e API_UPSTREAM=http://<host>:8080`.
- The Gateway counts everyone behind this Nginx as one address, with 20 sign-ins and registrations a minute together. That is enough for one person. On a shared machine, name the Nginx in `GATEWAY_TRUSTED_PROXIES` ("Rate limits" in `Project/Backend/README.md`).
- Open `http://localhost:3000`. Emails are at `http://localhost:8025`. If a page answers `503` in the first minute, the services are still registering: wait and try again.

**2. Prepare the data.** Register and activate a provider in the browser, and sign in. Reloading the page signs you out, because the session is only kept in memory: sign in again. Choose a "Type of property" on the profile (W3). Then add a property and a room. The room ID is in the address of "Edit a room". For the empty pages, use a second account with nothing in it.

**3. Play the Customer Portal,** on a local stack only. Run this **in a second terminal**, from the project root, and keep it running while you confirm the booking and open the review pages. The script answers the membership and rating questions until Ctrl+C. With `--room`, it also sends one paid booking:

```sh
mkdir -p /tmp/pp-check && cp Project/Infra/scripts/play-customer-portal.mjs /tmp/pp-check && cd /tmp/pp-check
npm install --no-save kafkajs
node play-customer-portal.mjs --room <roomId> --check-in 2027-02-01 --check-out 2027-02-03 --name "Ana"
```

It prints every message it receives, so a confirmed booking shows `rs.pp.booking.outcome … APPROVED`. Use `--reviews 0` for a provider without reviews. If the script is not running yet, Rating Service asks again after about 5 minutes, and opening the Reviews page is faster. An answer is kept for 10 minutes, so after `--reviews 0` for the same provider the old numbers stay that long: use another provider or wait 10 minutes.

**4. Archive a room** with "Archive room" on "Edit a room". The build of this check could not do that yet (W5), so the room was moved by hand with SQL, from `room` to `room_archive` in `room_us`. SQL is not needed any more.

**5. Stop one service at a time** and open its pages, then start it again. Use the first terminal, in the project root:

```sh
docker compose -f Project/Infra/docker-compose.yml stop booking-service
docker compose -f Project/Infra/docker-compose.yml start booking-service
```

**6. Clean up:** stop the script with Ctrl+C. In the first terminal, run `docker stop pp-web`, then `docker compose -f Project/Infra/docker-compose.yml down`. Add `-v` only if the data in the local databases can go too.

On the deployed web app (#282), skip steps 1, 3 and 6: Team 14's real portal sends the bookings there.
