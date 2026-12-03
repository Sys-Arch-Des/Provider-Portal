# Milestone 1 · Provider ratings and Premium discounts

The receptionist uses the provider's single account to see how customers rate the business and to offer Premium customers a discount on rooms. Customers write and own their reviews in the Customer Portal (CP), so the Provider Portal (PP) asks CP for ratings and only displays the figures CP returns. Discounts belong to PP: the receptionist creates packages and chooses one for each room, and the Booking Service applies it when a Premium customer asks for a quote.

Each feature runs as its own microservice with its own PostgreSQL database. The **Rating Service** (2.7) owns the Rating DB, and the **Discount Service** (2.8) owns the Discount DB. Both use the permanent provider ID that registration assigns, so a profile change or an account move does not affect ratings or discount packages.

## Reading the final ERD

![Provider Portal ERD excerpt for 2.7 and 2.8. The Rating DB is at the top with the rating cache and the request log. The Discount DB is below with discount packages and room policies, between grey context tables from the Room and Booking services.](./data-model-2.7-2.8-NguyenMinhQuan.drawio.png)

[Open the full-size excerpt](./data-model-2.7-2.8-NguyenMinhQuan.drawio.png)

Read this excerpt from top to bottom. The Rating DB holds a saved copy of each provider's latest statistics from CP and a log of every request sent to CP. The Discount DB holds the provider's discount packages and records which package applies to each room. The grey `room` and `booking_quote` tables belong to other services and are shown only to explain the copied IDs.

- **PK** means primary key, the column that identifies one record. **FK** means foreign key, a reference that the database checks against a related record.
- A solid line shows an enforced FK inside one database. A dashed line shows records connected by a shared ID without an FK.
- **Relationship ends** show how many records can be linked. A circle means zero is allowed, a bar means one, and a fork means many.
- IDs from other services, such as `provider_id` (the account ID from Identity) and `room_id` (from the Room Service), are copied values. Each service owns its database (BE-U03), so no FK crosses a service boundary.

### Main records and how they connect

A **cache** is a saved copy of data from another system, kept so a later request can be answered without asking again. **Kafka** is the message broker the services use to send requests and replies. A **topic** is a named channel on Kafka. A **correlation ID** is the ID of one question; the reply carries the same ID so the sender can match them.

| What we do | How we do it | Expected result | Pros and cons |
| --- | --- | --- | --- |
| **Show the provider's ratings quickly** | `provider_rating_cache` keeps one row per `provider_id` with `overall_average`, `overall_count`, the subcategory `statistics` (as `jsonb`) and `fetched_at`. A recent row is returned without asking CP. | Opening the ratings page again shows the figures immediately. | **Pro** Fewer requests to CP and a faster page. **Con** Figures can be slightly older than CP's latest data. |
| **Ask CP for statistics and match the reply** | `rating_request` saves each request with its `correlation_id`, `scope` (statistics or reviews) and `status`. The reply on the response topic carries the same `correlation_id`. | Each reply updates the right provider's cache row, and a duplicate reply changes nothing. | **Pro** Replies cannot be mixed up between providers. **Con** One more table to keep tidy. |
| **Resend when CP does not answer** | `rating_request.attempt` and `next_retry_at` record how many times the request was sent and when to try again. A scheduled job resends after 5 seconds, up to 3 times, with the same `correlation_id` (contract decision D1). | A short CP outage is recovered automatically. After the last attempt the request is marked `FAILED` and the page shows the cached figures. | **Pro** Recovers from temporary failures without user action. **Con** The receptionist may wait up to about 20 seconds before seeing a failure. |
| **Show "no ratings yet" correctly** | `overall_average` allows null. CP returns `average: null` and `count: 0` for a provider with no ratings (D10). | A new provider sees "No ratings yet" instead of "0 stars". | **Pro** Does not suggest a bad rating. **Con** The page must handle the null case. |
| **Create several discount packages** | `discount_package` stores `name`, `discount_percent`, `status` (`ACTIVE` or `CANCELLED`) and the owning `provider_id`. | The receptionist can keep several packages, for example 5% and 10%. | **Pro** Flexible offers per room. **Con** Each package needs a clear name to avoid confusion. |
| **Allow only one package per room** | `room_policy.room_id` is the primary key, and `package_id` is an FK to `discount_package`. | Assigning a second package to a room replaces the first; a room never has two. | **Pro** The database enforces the rule. **Con** A room cannot combine two offers. |
| **Cancel a package without changing past prices** | Cancelling sets `status = CANCELLED` and `cancelled_at`. The row is kept. | New quotes stop using the package; bookings already accepted keep their quoted price (D6). | **Pro** Past bookings stay traceable. **Con** Cancelled rows remain in the table. |

**Relationships in this excerpt**

- **APPLIES** – `discount_package` 1 — 0..many `room_policy`. A solid line: `room_policy.package_id` is a real FK because both tables are in the Discount DB.
- **REFRESHES** – `provider_rating_cache` 0..1 — 0..many `rating_request`. A dashed line on `provider_id`: there is no FK because a request is created before any cache row exists.
- `room_policy.provider_id` must match the provider of the package and of the room. The Discount Service checks this before it saves an assignment.

## 2.7 Rating statistics

### See the ratings page

1. The receptionist opens the ratings page. The browser sends `GET /api/ratings/stats` through the **gateway**, which checks the sign-in token (JWE) and forwards the request to the Rating Service.
2. If `provider_rating_cache` has a recent row for this provider, the service returns it at once.
3. Otherwise the service saves a `rating_request` with status `PENDING` and publishes `rating.stats.request` on the topic `rs.cp.rating.request` (contract operation CP-02). The request names the provider and the metrics: Overall, Service, Friendliness and Room.
4. CP calculates the figures and replies on `rs.cp.rating.response` with the same `correlation_id`. The service saves the reply in the cache, marks the request `REPLIED`, and returns the figures.

The page shows the overall average and count, and for each subcategory the average plus the preset feedback options CP defines for each star group (1–2, 3 and 4–5 stars), with their counts and percentages. PP displays exactly what CP calculated (PP-RATING-S01, M01).

### When CP does not answer

If no reply arrives within 5 seconds, or CP returns a retryable error, the service resends the request with the same `correlation_id` and a higher `attempt`. It resends at most 3 times. A reply to any attempt completes the request, and later duplicates are ignored. If every attempt fails, the request is marked `FAILED` and the page shows the last cached figures with their date (PP-RATING-U01, U02). The SRS does not require real-time ratings, so a short delay is acceptable.

### See the reviews

The browser sends `GET /api/ratings/reviews?cursor=…`. The service asks CP with `review.list.request` (CP-03) and passes CP's page straight back. A **cursor** is a bookmark CP gives for the next page; `nextCursor = null` means the last page. Pages hold 10 reviews by default and at most 50. Reviews are not stored in PP, so a review the customer edits, deletes or CP archives is never shown from an old copy.

### Rating data in two places

| Table | Service | Used for | Updated from |
| --- | --- | --- | --- |
| `provider_rating_cache` | Rating (2.7) | The provider's ratings page: full statistics and feedback options | CP-02, on demand when the cache is old |
| `search_provider_rating` | Search (2.5) | Sorting search results: overall average and count only | Agreed with the Search owner |

Both are read-only copies. CP remains the owner of all ratings.

## 2.8 Premium discount packages

**Premium** is a customer membership level that CP manages. Only Premium customers receive a room's discount. It is separate from the PMS subscription (2.9), which the provider pays for.

### Create, edit and cancel a package

The receptionist sends the package through the gateway to `/api/discounts/packages`. The Discount Service checks that the percentage is greater than 0 and at most 100, then saves it as `ACTIVE`. Editing changes the name or percentage. Cancelling sets the status to `CANCELLED`; the package stays in effect until then (PP-DISCOUNT-S01).

### Assign a package to a room

The receptionist chooses a package for a room at `/api/discounts/rooms/{id}/policy`. The Discount Service does not own rooms, so it asks the Room Service over Kafka (`pp.room.request` and `pp.room.response`) whether the room belongs to this provider. If it does, and the package is the same provider's and `ACTIVE`, the service saves the `room_policy` row. Otherwise it refuses the change.

### Apply the discount in a quote

1. A customer in CP asks for a quote. CP sends PP-08 to the Booking Service.
2. Booking asks CP for the customer's membership (CP-04).
3. Booking asks the Discount Service for the room's active discount over Kafka (`pp.discount.request`). The Discount Service replies on `pp.discount.response` with the `package_id` and percentage, or with none.
4. If the customer is Premium at quote time, Booking applies the percentage to the stay subtotal. The quote returns `discountPolicyId`, which is the `package_id` (PP-DISCOUNT-S02, D6).

**Example.** Room 101 costs 100 USD a night and uses a 10% package. For two nights a Standard customer pays 200 USD and a Premium customer pays 180 USD.

### How the two services talk

All service-to-service messages use Kafka (BE-U02). REST is used only for requests from the browser through the gateway. Each Kafka message carries the shared envelope from the API contract: `messageId`, `correlationId`, `type`, `timestamp` and `attempt`.

## C4 component diagrams

A **C4 component diagram** (level 3) zooms into one container and shows the parts inside it, what each part does, and how it talks to other containers. Blue boxes are the components of the service. Grey boxes are other services or the partner system, shown only where they connect.

### Rating Service (2.7)

![C4 component diagram of the Rating Service. The API Gateway sends REST requests to the RatingController. The RatingService uses the RatingRepository for the Rating DB and the CpRatingKafkaClient to talk to the Customer Portal over Kafka. A RetryScheduler resends unanswered requests.](./c4_backend_Rating_NguyenMinhQuan.drawio.png)

[Open the full-size diagram](./c4_backend_Rating_NguyenMinhQuan.drawio.png)

| Component | What it does | Talks to |
| --- | --- | --- |
| `RatingController` (Spring REST controller) | Receives `GET /api/ratings/stats` and `GET /api/ratings/reviews` from the gateway. | API Gateway, `RatingService` |
| `RatingService` (Spring service) | Returns cached statistics when they are recent, otherwise asks CP. Fetches review pages live. | `RatingRepository`, `CpRatingKafkaClient` |
| `CpRatingKafkaClient` (Kafka producer and consumer) | Publishes `rs.cp.rating.request` and reads `rs.cp.rating.response`, matching replies by correlation ID. | Kafka, Customer Portal |
| `RetryScheduler` (Spring scheduled job) | Resends requests with no reply after 5 seconds, up to 3 times, then marks them failed. | `RatingService`, `RatingRepository` |
| `RatingRepository` (Spring Data JPA) | Reads and writes `provider_rating_cache` and `rating_request`. | Rating DB (PostgreSQL) |

### Discount Service (2.8)

![C4 component diagram of the Discount Service. The API Gateway sends REST requests to the DiscountController. The DiscountKafkaHandler answers the Booking Service over Kafka. The DiscountService checks the rules, uses the RoomKafkaClient to ask the Room Service who owns a room, and saves data through the DiscountRepository.](./c4_backend_Discount_NguyenMinhQuan.drawio.png)

[Open the full-size diagram](./c4_backend_Discount_NguyenMinhQuan.drawio.png)

| Component | What it does | Talks to |
| --- | --- | --- |
| `DiscountController` (Spring REST controller) | Receives `/api/discounts/packages` and `/api/discounts/rooms/{id}/policy` from the gateway. | API Gateway, `DiscountService` |
| `DiscountKafkaHandler` (Kafka consumer and producer) | Answers Booking's request for a room's active discount on `pp.discount.request` and `pp.discount.response`. | Kafka, Booking Service |
| `DiscountService` (Spring service) | Checks that the percentage is above 0 and at most 100, that each room has one package, and that the room and package belong to the provider. Cancels by status. | `DiscountRepository`, `RoomKafkaClient` |
| `RoomKafkaClient` (Kafka producer and consumer) | Asks the Room Service who owns a room on `pp.room.request` and `pp.room.response`. | Kafka, Room Service |
| `DiscountRepository` (Spring Data JPA) | Reads and writes `discount_package` and `room_policy`. | Discount DB (PostgreSQL) |

Services talk to each other only through Kafka (BE-U02). REST is used only for requests that come from the browser through the gateway.

### Frontend: ratings and discounts screens

![C4 component diagram of the frontend, Modularized. The rating and discount feature packages each have a page, a hook and a service. A common package holds a reusable Table and Button. All requests go through a shared httpClient to the API Gateway.](./frontend-component-modularized-NguyenMinhQuan.drawio.png)

[Open the full-size diagram](./frontend-component-modularized-NguyenMinhQuan.drawio.png)

The frontend uses the **Modularized** architecture. Each feature has its own package (`rating/`, `discount/`) with three layers: the **page** draws the screen, the **hook** holds data, loading and errors, and the **service** calls the API. The `common/` package holds reusable components. The shared `httpClient` sends every request with the JWE sign-in token, and only to the gateway.

| Element | Kind | Responsibility |
| --- | --- | --- |
| `RatingPage` | Page | Shows rating statistics with feedback options and the paged review list. No business rules. |
| `useRatings` | Hook | Holds rating data, loading and error state, and the cursor for the next review page. |
| `ratingService` | API service | Calls `/api/ratings/stats` and `/api/ratings/reviews` and maps the replies for the page. |
| `DiscountPage` | Page | Shows the package list, the create, edit and cancel form, and the package choice for each room. |
| `useDiscounts` | Hook | Holds packages and room policies, loading and error state, and refreshes after each change. |
| `discountService` | API service | Calls `/api/discounts/packages` and `/api/discounts/rooms/{id}/policy`. |
| `Table`, `Button` | Reusable components | Shared table and button used by both features. |
| `httpClient` | Shared REST helper | Sends GET, POST, PUT, PATCH and DELETE requests, adds the JWE token, and handles common errors. |

## Evidence to show in the demonstration

These are planned checks for the design.

| Demonstrate | Expected result |
| --- | --- |
| Open the ratings page twice within a few minutes | The first visit asks CP; the second is answered from the cache without a new request. |
| Stop the CP reply, then open the ratings page | The request is resent after 5 seconds, up to 3 times, with the same correlation ID. It is then marked failed and the page shows the cached figures. |
| Send a duplicate CP reply | The cache is updated once; the duplicate changes nothing. |
| Show a provider with no ratings | The page shows "No ratings yet" (average null), not 0 stars. |
| A customer writes, edits and then deletes a review, then the receptionist opens the reviews | Each page is fetched from CP, so the list reflects the latest active reviews. Statistics follow after the next cache refresh. |
| Create packages with 10%, 0% and 150% | 10% is saved. 0% and 150% are rejected. |
| Assign a package to a room of another provider | The Room Service reports a different owner and the assignment is refused. |
| Assign a second package to the same room | The room keeps only one package. |
| Quote the same room for a Standard and a Premium customer | Only the Premium quote includes the discount and `discountPolicyId`. |
| Cancel a package after a booking was accepted | New quotes have no discount; the accepted booking keeps its quoted price. |

## Design choices and trade-offs

Both services use **PostgreSQL**. The rating cache is kept in PostgreSQL rather than Redis because the ratings page is opened occasionally, the data must survive a restart, and one fewer store keeps the service simpler. Suggested **indexes** are `rating_request (status, next_retry_at)`, so the retry job finds due requests quickly, and `discount_package (provider_id, status)`, so a provider's active packages load quickly. A check constraint keeps `discount_percent` greater than 0 and at most 100, and a unique key on `(provider_id, name)` prevents two packages with the same name.

| Quality | Advantages | Limitations |
| --- | --- | --- |
| Maintainability (ease of changing the design) | Each service follows controller → service → repository, so a rule changes in one place. CP's statistics are stored as received, so PP has no rating formula to maintain. | The cache, the request log and the CP contract must stay in step. A change to CP's message format needs a new contract version. |
| Extensibility (room for new features) | A new rating subcategory arrives inside `statistics` without a schema change. New discount rules can be added in the Discount Service without touching Booking's tables. | Combining two discounts on one room would require a model change, because `room_id` is the primary key. Per-date discounts would need new columns. |
| Resilience (ability to recover) | Requests to CP are resent automatically, and the cache still answers when CP is down. Kafka keeps messages while a service restarts. | After the retry budget is used the receptionist sees a failure. A Room Service outage delays new package assignments. |
| Scalability (ability to handle more demand) | Rating and Discount scale separately from the rest of the portal. The cache reduces load on CP as providers grow. | Many providers opening ratings at once can send a burst of requests to CP. Booking asks Discount on every quote. |
| Security (protecting access) | The gateway checks the JWE token before any request reaches the services. The Discount Service checks that the room and the package belong to the signed-in provider. | Ownership depends on the Room Service's answer. Kafka topics need broker credentials agreed with CP (D2). |
| Performance (how quickly requests are handled) | A cache hit answers without a network call to CP. Indexes make the retry job and the package list fast. | A cache miss waits for CP's reply. A quote waits for both CP-04 and the Discount reply. |

[Milestone 1 rubric](https://rmit.instructure.com/courses/181252/assignments/1300956) · [Provider Portal Software Requirements Specification (SRS v1.3)](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) · [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)
