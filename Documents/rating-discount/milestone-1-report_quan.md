# Milestone 1 · Provider ratings and Premium discounts

A hotel has one account in the Provider Portal (PP). The receptionist uses it to do two things in my part:

- **See ratings (2.7).** Customers write reviews in the Customer Portal (CP). The reviews belong to CP, so PP asks CP for the ratings and shows them. PP does not calculate them itself.
- **Give discounts (2.8).** The receptionist creates discount packages and picks one package for each room. When a Premium customer asks for a price, the Booking Service uses that package to lower the price.

Each feature is a separate service with its own database. The **Rating Service** uses the Rating DB. The **Discount Service** uses the Discount DB. Both use the hotel's provider ID, which never changes, so editing the profile or moving the account does not break ratings or discounts.

## Reading the final ERD

![ERD for 2.7 and 2.8. The Rating DB is at the top. The Discount DB is below it, with grey tables from the Room and Booking services on each side.](./data-model-2.7-2.8-NguyenMinhQuan.drawio.png)

[Open the full-size picture](./data-model-2.7-2.8-NguyenMinhQuan.drawio.png)

An **ERD** (entity–relationship diagram) shows which tables we keep and how they link. Read it from top to bottom:

- The **Rating DB** keeps the latest ratings from CP and a list of every question we sent to CP.
- The **Discount DB** keeps the discount packages and which package each room uses.
- The grey `room` and `booking_quote` tables belong to other services. They are only there to show where some IDs come from.

How to read the symbols:

- **PK** (primary key) is the column that makes each row unique. **FK** (foreign key) points to a row in another table, and the database checks it.
- A **solid line** is a real FK inside one database. A **dashed line** means two tables share an ID, but there is no FK.
- At the end of a line, a **circle** means zero, a **bar** means one, and a **fork** means many.
- `provider_id` and `room_id` are copied from other services. Each service has its own database (BE-U03), so we never put an FK across services.

### What each table does

Some words first:

- A **cache** is a saved copy of an answer, so we can reuse it instead of asking again.
- **Kafka** is a message system. Services send messages to each other through it, like a post office.
- A **topic** is a named mailbox in Kafka.
- A **correlation ID** is the ID of one question. The answer carries the same ID, so we know which question it answers.

| What we want | How the tables do it | What happens | Good and bad |
| --- | --- | --- | --- |
| **Show ratings fast** | `provider_rating_cache` keeps one row per hotel: average score, number of ratings, scores per category (`statistics`, saved as JSON) and when we got them (`fetched_at`). If the row is recent, we use it. | The ratings page opens at once the second time. | **Good:** we ask CP less often, so the page is faster. **Bad:** the numbers can be a little old. |
| **Match CP's answer to our question** | `rating_request` saves each question with its `correlation_id`, what we asked (`scope`) and its `status`. CP's answer has the same `correlation_id`. | Each answer goes to the right hotel. If the same answer arrives twice, the second one is ignored. | **Good:** answers never get mixed up. **Bad:** one more table to manage. |
| **Ask again if CP does not answer** | `attempt` counts how many times we sent the question. `next_retry_at` says when to send it again. We wait 5 seconds and try up to 3 more times, with the same `correlation_id` (rule D1 in the API contract). | Short CP problems fix themselves. If all tries fail, we mark the question `FAILED` and show the saved numbers. | **Good:** no one has to press anything. **Bad:** the receptionist may wait about 20 seconds before seeing an error. |
| **Show "No ratings yet"** | `overall_average` can be empty (null). CP sends an empty average and a count of 0 for a hotel with no ratings (rule D10). | A new hotel sees "No ratings yet", not "0 stars". | **Good:** it does not look like a bad score. **Bad:** the page must handle the empty value. |
| **Keep several packages** | `discount_package` saves each package's name, percent, owner and status (`ACTIVE` or `CANCELLED`). | A hotel can have, for example, a 5% package and a 10% package. | **Good:** flexible offers. **Bad:** packages need clear names. |
| **One package per room** | In `room_policy`, `room_id` is the primary key, so a room can appear only once. `package_id` is an FK to the package. | Picking a new package for a room replaces the old one. | **Good:** the database itself stops a second package. **Bad:** a room cannot have two offers at once. |
| **Cancel without changing old prices** | Cancelling sets `status` to `CANCELLED` and fills `cancelled_at`. The row is not deleted. | New prices no longer use the package. Bookings already made keep their price (rule D6). | **Good:** old bookings can still be checked. **Bad:** cancelled rows stay in the table. |

**The two links in the picture**

- **APPLIES:** one package can be used by many rooms. Solid line, because `room_policy.package_id` is a real FK. Both tables are in the same database.
- **REFRESHES:** one hotel's saved ratings can be updated by many questions. Dashed line, no FK, because we create the question before the saved ratings exist.
- The hotel that owns a room must also own the package put on it. The Discount Service checks this before saving.

## 2.7 Rating statistics

### Opening the ratings page

1. The receptionist opens the ratings page. The browser sends `GET /api/ratings/stats` to the **gateway**. The gateway is the single entry point: it checks the login token (JWE) and passes the request to the Rating Service.
2. If we have recent saved ratings for this hotel, we return them straight away.
3. If not, we save a new question in `rating_request` with status `PENDING`, and send `rating.stats.request` to the Kafka topic `rs.cp.rating.request` (API contract CP-02). We ask for four scores: Overall, Service, Friendliness and Room.
4. CP works out the numbers and answers on `rs.cp.rating.response`, with the same `correlation_id`. We save the answer, mark the question `REPLIED`, and show the numbers.

The page shows the average and the number of ratings. For each category it also shows the **feedback options**: short ready-made comments that customers pick, such as "Quick service", grouped by 1–2, 3 and 4–5 stars, with how many customers picked each one and the percentage. We show CP's numbers exactly as they are (PP-RATING-S01, M01).

### If CP does not answer

If there is no answer after 5 seconds, or CP says "try again later", we send the same question again with the same `correlation_id`. We try up to 3 more times. The first answer that arrives is used, and any copies after it are ignored. If every try fails, we mark the question `FAILED` and show the last saved numbers with their date (PP-RATING-U01, U02). The SRS does not ask for live updates, so a short delay is fine.

### Reading the reviews

The browser sends `GET /api/ratings/reviews?cursor=…`. We ask CP with `review.list.request` (CP-03) and pass CP's page back to the browser. A **cursor** is like a bookmark that tells CP where the next page starts. When `nextCursor` is empty, there are no more pages. A page has 10 reviews by default and 50 at most. We do **not** save reviews in PP. So if a customer edits or deletes a review, or CP hides it, we never show an old copy.

### Ratings are kept in two places

| Table | Service | Used for | Updated from |
| --- | --- | --- | --- |
| `provider_rating_cache` | Rating (2.7) | The hotel's ratings page, with all the details | CP-02, when the saved copy is old |
| `search_provider_rating` | Search (2.5) | Sorting search results, using only the average and count | Agreed with the Search owner |

Both are copies we only read. CP still owns all ratings.

## 2.8 Premium discount packages

**Premium** is a membership level for customers. CP decides who is Premium. Only Premium customers get a room's discount. This is different from the PMS plan (2.9), which the hotel pays for.

### Create, change or cancel a package

The receptionist sends the package to `/api/discounts/packages` through the gateway. The Discount Service checks that the percent is more than 0 and not more than 100, then saves it as `ACTIVE`. The receptionist can change the name or percent. Cancelling sets the status to `CANCELLED`. A package works until it is cancelled (PP-DISCOUNT-S01).

### Put a package on a room

The receptionist picks a package for a room at `/api/discounts/rooms/{id}/policy`. The Discount Service does not know who owns each room, so it asks the Room Service through Kafka (`pp.room.request` and `pp.room.response`). If the room belongs to this hotel, and the package is this hotel's and still `ACTIVE`, we save it in `room_policy`. If not, we refuse.

### Use the discount when a customer asks for a price

1. A customer in CP asks for a price. CP sends PP-08 to the Booking Service.
2. Booking asks CP if the customer is Premium (CP-04).
3. Booking asks the Discount Service, through Kafka (`pp.discount.request`), "what discount does this room have?" The Discount Service answers on `pp.discount.response` with the package and percent, or "none".
4. If the customer is Premium at that moment, Booking takes the percent off the room price. The price answer includes `discountPolicyId`, which is our `package_id` (PP-DISCOUNT-S02, rule D6).

**Example.** Room 101 costs 100 USD a night and has a 10% package. For two nights, a normal customer pays 200 USD and a Premium customer pays 180 USD.

### How the services talk to each other

Services only talk to each other through Kafka (BE-U02). REST (normal web requests) is only used between the browser and the gateway. Every Kafka message has the same envelope from the API contract: `messageId`, `correlationId`, `type`, `timestamp` and `attempt`.

## C4 component diagrams

A **C4 component diagram** (level 3) opens up one service and shows the parts inside it, what each part does, and who it talks to. Light blue boxes are the parts of the service. Darker blue boxes are other PP services and the database; the grey box is the partner system. Both services use the same layout: the controller or Kafka handler calls the service only through an interface. The **Internal API** package holds the interface and DTOs that only the service's own controller uses. The **External API** package holds the interface and DTOs that other services and CP see (BE-M03, BE-M04, BE-M06). A `DtoMapper` turns database entities into DTOs, so entities never leave the service (BE-M05).

### Rating Service (2.7)

![C4 component diagram of the Rating Service. The RatingController calls the Internal API; the CpRatingKafkaClient uses the External API to talk to the Customer Portal. The RatingService implements both, saves data through the RatingRepository, and the OutboxRelay sends rating changes to the Search Service. The RetryScheduler sends unanswered questions again.](./c4_backend_Rating_NguyenMinhQuan.drawio.png)

[Open the full-size picture](./c4_backend_Rating_NguyenMinhQuan.drawio.png)

| Part | What it does | Talks to |
| --- | --- | --- |
| `RatingController` (receives web requests) | Takes `GET /api/ratings/stats` and `GET /api/ratings/reviews` from the gateway. | Gateway, Rating Internal Interface |
| Rating Internal Interface + DTOs | `RatingQueryApi`; `RatingStatsView` and `ReviewPage`, the data sent to the frontend. Used only inside the service. | `RatingController`, `RatingService` |
| Rating External Interface + DTOs | `RatingExchangeApi`; the contract messages `RatingStatsRequest/Response`, `ReviewListRequest/Response` and the event `RatingUpdatedEvent`. | `CpRatingKafkaClient`, `RatingService`, CP, Search |
| `RatingService` (main logic) | Implements both interfaces. Uses saved ratings if they are recent, otherwise asks CP. Gets review pages from CP each time. | `RatingRepository`, `CpRatingKafkaClient`, `DtoMapper` |
| `CpRatingKafkaClient` (sends and receives Kafka messages) | Sends questions on `rs.cp.rating.request`, reads answers on `rs.cp.rating.response`, and matches them by correlation ID. | Kafka, Customer Portal, Rating External Interface |
| `RetryScheduler` (timed job) | Sends questions again after 5 seconds without an answer, up to 3 times, then marks them failed. | `RatingService`, `RatingRepository` |
| `DtoMapper` | Turns entities into DTOs. | `RatingService` |
| `RatingRepository` (database access) | Reads and writes `provider_rating_cache`, `rating_request` and `outbox_event`. | Rating DB (PostgreSQL), Rating Model |
| Rating Model (JPA entities) | `ProviderRatingCache`, `RatingRequest`, `OutboxEvent`. | `RatingRepository` |
| `OutboxRelay` (timed job) | Sends new `outbox_event` rows on `pp.rating.events` when the overall rating changes. | Rating DB, Kafka, Search Service |

### Discount Service (2.8)

![C4 component diagram of the Discount Service. The DiscountController calls the Internal API; the DiscountKafkaHandler uses the External API to answer the Booking Service through Kafka. The DiscountService implements both, checks the rules, asks the Room Service who owns a room through the RoomKafkaClient, and saves data through the DiscountRepository.](./c4_backend_Discount_NguyenMinhQuan.drawio.png)

[Open the full-size picture](./c4_backend_Discount_NguyenMinhQuan.drawio.png)

| Part | What it does | Talks to |
| --- | --- | --- |
| `DiscountController` (receives web requests) | Takes `/api/discounts/packages` and `/api/discounts/rooms/{id}/policy` from the gateway. | Gateway, Discount Internal Interface |
| Discount Internal Interface + DTOs | `PackageManagementApi`; `PackageForm`, `PackageView`, `RoomPolicyView`. Used only inside the service. | `DiscountController`, `DiscountService` |
| Discount External Interface + DTOs | `DiscountLookupApi`; `DiscountQuery` and `RoomDiscount` (package ID sent to CP as `discountPolicyId`, and the percent). | `DiscountKafkaHandler`, `DiscountService`, Booking |
| `DiscountKafkaHandler` (answers Kafka questions) | Answers Booking's question "what discount does this room have?" on `pp.discount.request` and `pp.discount.response`. | Kafka, Booking Service, Discount External Interface |
| `DiscountService` (main logic) | Implements both interfaces. Checks the rules: percent more than 0 and up to 100, one package per room, room and package must belong to the same hotel, cancel by status. | `DiscountRepository`, `RoomKafkaClient`, `DtoMapper` |
| `DtoMapper` | Turns entities into DTOs. | `DiscountService` |
| `RoomKafkaClient` (asks through Kafka) | Asks the Room Service who owns a room on `pp.room.request` and `pp.room.response`. | Kafka, Room Service |
| `DiscountRepository` (database access) | Reads and writes `discount_package` and `room_policy`. | Discount DB (PostgreSQL), Discount Model |
| Discount Model (JPA entities) | `DiscountPackage`, `RoomPolicy`. | `DiscountRepository` |

### Frontend: ratings and discounts screens

![C4 component diagram of the frontend. The rating and discount packages each have a page, a hook and a service. A common package holds a shared Table and Button. All requests go through one shared httpClient to the gateway.](./frontend-component-modularized-NguyenMinhQuan.drawio.png)

[Open the full-size picture](./frontend-component-modularized-NguyenMinhQuan.drawio.png)

The frontend is **Modularized**: each feature has its own folder (`rating/`, `discount/`), split into three layers:

- the **page** draws the screen,
- the **hook** keeps the data, loading state and errors,
- the **service** calls the API.

The `common/` folder holds parts both features share. The shared `httpClient` sends every request with the login token (JWE), and only to the gateway.

| Part | Type | What it does |
| --- | --- | --- |
| `RatingPage` | Page | Shows the scores, feedback options and the review list. No business rules. |
| `useRatings` | Hook | Keeps the rating data, loading state, errors and the bookmark for the next review page. |
| `ratingService` | API service | Calls `/api/ratings/stats` and `/api/ratings/reviews` and prepares the data for the page. |
| `DiscountPage` | Page | Shows the packages, the form to create, change or cancel a package, and the package chosen for each room. |
| `useDiscounts` | Hook | Keeps the packages and room choices, loading state and errors, and reloads after each change. |
| `discountService` | API service | Calls `/api/discounts/packages` and `/api/discounts/rooms/{id}/policy`. |
| `Table`, `Button` | Shared parts | A table and a button used by both features. |
| `httpClient` | Shared helper | Sends GET, POST, PUT, PATCH and DELETE requests, adds the login token, and handles common errors. |

## What we will show in the demo

These are the checks we plan to show.

| What we do | What should happen |
| --- | --- |
| Open the ratings page twice within a few minutes | The first time asks CP. The second time uses the saved ratings and does not ask again. |
| Stop CP from answering, then open the ratings page | We ask again after 5 seconds, up to 3 times, with the same ID. Then the question is marked failed and the page shows the saved ratings. |
| CP sends the same answer twice | The saved ratings change only once. |
| Open the page for a hotel with no ratings | It shows "No ratings yet", not 0 stars. |
| A customer writes, edits and deletes a review, then the receptionist opens the reviews | Reviews come from CP each time, so the list is always up to date. Scores update the next time the saved copy is refreshed. |
| Create packages with 10%, 0% and 150% | 10% is saved. 0% and 150% are refused. |
| Put a package on another hotel's room | The Room Service says the room belongs to someone else, so it is refused. |
| Put a second package on the same room | The room still has only one package. |
| Get a price for the same room as a normal and a Premium customer | Only the Premium price has the discount and `discountPolicyId`. |
| Cancel a package after a booking was made | New prices have no discount. The existing booking keeps its price. |

## Design choices and trade-offs

Both services use **PostgreSQL**. We keep the saved ratings in PostgreSQL, not Redis, because the ratings page is not opened very often, the data should survive a restart, and using one database keeps the service simple.

To make lookups fast, we suggest two **indexes**: `rating_request (status, next_retry_at)`, so the timed job quickly finds questions to resend, and `discount_package (provider_id, status)`, so a hotel's active packages load quickly. We also add two rules: the percent must be more than 0 and up to 100, and a hotel cannot have two packages with the same name.

| Quality | Good points | Limits |
| --- | --- | --- |
| Maintainability (easy to change) | Each service has the same layers (controller, service, repository), so each rule lives in one place. PP saves CP's averages, counts and percentages exactly as they arrive and never works them out again, so PP has no rating maths to keep up to date. If CP changes how it counts, only CP changes its code, and both portals always show the same numbers. | The saved ratings, the question list and the CP contract must stay in line. If CP changes its message format, we need a new contract version. |
| Extensibility (easy to add features) | A new rating category arrives inside `statistics` without changing the table. New discount rules can be added to the Discount Service without touching Booking's tables. | Two packages on one room would need a design change, because `room_id` is the key. Discounts by date would need new columns. |
| Resilience (keeps working when something fails) | Questions to CP are sent again automatically, and saved ratings still show when CP is down. Kafka keeps messages while a service restarts. | After all tries fail, the receptionist sees an error. If the Room Service is down, new packages cannot be put on rooms. |
| Scalability (handles more users) | Rating and Discount can each run more copies on their own. Saved ratings mean fewer questions to CP as more hotels join. | Many hotels opening ratings at the same time can send many questions to CP at once. Booking asks Discount every time a customer asks for a price. |
| Security (protects access) | The gateway checks the login token (JWE) before any request reaches the services. The Discount Service checks that the room and the package belong to the logged-in hotel. | Room ownership depends on the Room Service's answer. The Kafka mailboxes need login details agreed with CP (rule D2). |
| Performance (fast answers) | Saved ratings answer without waiting for CP. The indexes make the timed job and the package list fast. | Without saved ratings, we must wait for CP. A price request waits for both CP-04 and the Discount answer. |

[Milestone 1 rubric](https://rmit.instructure.com/courses/181252/assignments/1300956) · [Provider Portal Software Requirements Specification (SRS v1.3)](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) · [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)
