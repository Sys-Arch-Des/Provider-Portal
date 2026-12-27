# Test rooms for the joint checkout · M2-49a (#156)

The joint checkout with Team 14 (M2-48b, `joint-checkout.md`, CP #62) needs rooms with IDs, dates and availability that are known in advance. `setup-test-rooms.sh` sets them up through the existing Rooms API, like a provider would. It changes no PP code, table or contract.

## The fixtures

One branch, `PP test fixtures (M2-49a)`, in `hcmc` (VN shard, VND), with two rooms. Both are `DOUBLE_BED`, 2 guests, bookable, with no sale window limits. Their description starts with "Test-only fixture (M2-49a)".

| Key | Room name | Quantity | Price per night | Used by |
|---|---|---|---|---|
| `single` | M2-49a single unit (last-room race) | 1 | 1,000,000 VND | Case 3 |
| `multi` | M2-49a multi unit (direct checkout) | 3 | 1,200,000 VND | Cases 1, 2 and 4 |

## Dates and availability

Every case books 1 unit for 2 nights. Each case has its own nights on its room, so a booking made in one case does not change the availability of another case. The arrival date defaults to the first Monday at least 30 days ahead (Vietnam time), or set it with `--arrival`.

| Case | Room | Check-in | Check-out | Free before the case |
|---|---|---|---|---|
| 1. Happy path | `multi` | arrival | arrival + 2 | 3 of 3 |
| 2. Declined, then retry | `multi` | arrival + 3 | arrival + 5 | 3 of 3 |
| 3. Last-room race | `single` | arrival | arrival + 2 | 1 of 1 |
| 4. Lost PP-04 reply | `multi` | arrival + 6 | arrival + 8 | 3 of 3 |

"Free before the case" is true only if nothing else booked those nights:

- A hold returns its unit after 10 minutes (contract D5). Case 3 holds the single room but never books it, so it can run again after 10 minutes.
- A booking (cases 1, 2 and 4) keeps its unit. Use a new `--arrival` for each live run, or cancel the bookings. The IDs stay the same.
- To check, run the inventory query of `joint-checkout-evidence.sql` for the room on its Booking shard.

## Running it

Run from the project root, with Java 21 or newer. Run it once at a time.

```sh
# Local Compose with the dev Gateway (docker-compose.dev.yml), which sets the provider:
Project/Infra/scripts/setup-test-rooms.sh --base-url http://localhost:8080 --provider "$DEV_PROVIDER_ID" --out test-rooms.json

# Another disposable test environment, through its Gateway, as a test provider account:
export PP_ACCESS_TOKEN=...   # the test provider's access token; never pass it as an argument
Project/Infra/scripts/setup-test-rooms.sh --base-url http://<host>:8080 --dry-run
Project/Infra/scripts/setup-test-rooms.sh --base-url http://<host>:8080 --allow-host <host> --arrival 2027-01-25 --out test-rooms.json
```

- **Disposable environments only.** It writes only to `localhost` or `127.*`, or to a host named with `--allow-host`. Name a host only if it is a test environment that can be thrown away, and use a test provider account, never a real provider's. The rooms belong to the account of the token (or `--provider`).
- **Repeat runs.** It finds the branch by name and city, and each room by name in that branch. A fixture that exists is reused (`REUSED`). Only a missing one is created (`CREATED`), so a repeat run adds no branch, room or inventory, and sends no `room.upserted`. A run cut short is finished by the next run.
- **`--dry-run`** reads and creates nothing (`MISSING` marks what a real run would create). It works against any host.
- **Output.** It prints a table of the case, room ID and dates to paste into the live record and send to CP. `--out` also writes them as JSON. It does not print the token or the provider ID.
- **Exit codes.** `0` done. `1` an API call failed (it names the call and the error code). `2` wrong options or a refused host. `3` the fixtures differ from this file, or are duplicated.
- **A fixture that differs** (for example another quantity, or a sale window) is reported, not fixed: the Rooms API cannot edit a room yet. Archive it, or remove the extra copy, and run again.
- **Booking sees the rooms after the event.** Booking learns about a new room from `room.upserted` on `pp.room.events`. Wait for it before the first PP-08, or the quote fails because Booking does not know the room yet.

## Tests

`TestRoomSetupTest` (room-service) runs the tool over HTTP against the real Room Service on disposable PostgreSQL and Kafka:

```sh
cd Project/Backend && ./mvnw -B -q -pl services/room-service -am test -Dtest=TestRoomSetupTest -Dsurefire.failIfNoSpecifiedTests=false
```

It checks the first run, a repeat run (same IDs, still one branch and two rooms, no new event), the dates of each case, the JSON output, another provider's own fixtures, a refused host, a dry run, a changed room, and a run cut short after the branch.
