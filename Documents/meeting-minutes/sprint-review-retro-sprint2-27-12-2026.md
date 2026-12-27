# Sprint Review and Retrospective

| Field | Value |
|---|---|
| Project | Provider Portal |
| Sprint | Sprint 2 |
| Sprint dates | 21/12/2026 - 27/12/2026 |
| Review date | 27/12/2026 |
| Facilitator | Tran Kiem Phuc -- Dang Cuu Dang Khoa |
| Attendees | Dang Cuu Dang Khoa -- Khuu Thien Quang -- Nguyen Minh Quan -- Tran Kiem Phuc -- Tran Quang Minh |
| Sprint goal | Deliver end-to-end room booking, payment/order handling, search, reviews/ratings, registration/sessions, and profile features tested with Team 14. |
| Goal met? | Partially |

---

## Part 1: Sprint Review

### 1.1 Summary

Sprint 2 was **partly successful**. A customer can now book a room with Provider Portal (Team 13) and pay through Team 14's portal, and we can approve the booking. This flow was tested live with Team 14 on **26 December 2026** on the shared Kafka server (Machine 4): all four cases passed on our side (lost reply, two customers wanting the last room, declined payment retried, and normal checkout), though the membership check used a stand-in rather than Team 14's real service. Search, cancellation, booking screens, and reviews screens are also merged.

However, the sprint is not finished: **one third of the cards (22 of 66) are not merged**—mostly in sign-in, profile, and regional events—nothing runs on our own separate machines yet, and most pages still show sample data. A live search test with Team 14 was planned for 27 December, with no result recorded yet.

**Key Sprint 2 metrics (board & GitHub snapshot, 27 December evening):**
- **Cards with merged work:** 44 of 66 (67%)
- **Story points with merged work:** 87 of 140 (62%); 10 cards have no points and are not counted
- **Pull requests merged:** 56
- **API contract (our half):** ~66% (up from 42% on 26 December; own estimate)
- **Contract messages tested live:** 5 of 16
- **Cards in Done:** 5 of 66 (due to deployment not yet started)

### 1.2 Task outcomes

#### Completed / Merged areas (from Sprint 2 conclusion)

| Area | Owner | Result |
|---|---|---|
| Booking and payments | Khoa | Quote with a ten-minute hold, paid orders, approval, release of unused holds, and order lookup. Booking detail and Archive screens. Cancel with a request to return the money. |
| Search | Khoa | Search is filled from room events and answers Team 14's three search requests. Guest view screens. |
| Reviews and ratings | Quan | Ratings from Team 14 with retries and a cache. Overview and All Reviews screens. |
| Discounts | Quan | A provider can only use their own rooms in a discount. |
| Registration and sessions | Quang | Registration with activation email, encrypted tokens, lockout after five wrong passwords, Google registration API, token check in the Gateway. |
| Profile and cities | Minh | Profile page, reading and editing the profile. Viet Tri added to the cities. |
| Test with Team 14 | Khoa, Minh | Joint checkout on Machine 4, evidence recorded (26 December). |

#### Detailed task tracker

| Task | Title | Owner | Reviewer | Final status | Due | PR | Notes |
|---|---|---|---|---|---|---|---|
| [#57](https://github.com/Sys-Arch-Des/Provider-Portal/issues/57) | M2-07 · Implement local registration and the activation email | Quang | Khoa | Open | 27 Dec | #206 merged | Evidence that password sign-in is refused until activation is in PR #193 (M2-32a · #158), waiting for Khoa's re-review. |
| [#58](https://github.com/Sys-Arch-Des/Provider-Portal/issues/58) | M2-08 · Build the register, activation and sign-in pages | Quang | Khoa | Open (Carryover) | 22 Dec | – | Step 1 completed; built and in open PR. |
| #53 | M2-03 Frontend shell, Style E tokens and layout | Minh | Quang | Done | 15 Dec | #91 merged | Completed in Sprint 1 foundation. |
| #75 | M2-09 · Build the shared httpClient with session refresh | Quang | Khoa | In Progress | 22 Dec | #113 merged | – |
| [#77](https://github.com/Sys-Arch-Des/Provider-Portal/issues/77) | M2-24 Agree and pin the tech stack and versions | Khoa | Everyone | Documentation | 16 Dec | – | Documentation and version agreement. |
| [#56](https://github.com/Sys-Arch-Des/Provider-Portal/issues/56) | M2-06 Account Service directory and shard schemas | Quang | Khoa | Done | 16 Dec | #105 merged | Compose evidence accepted; Machine 4 checks tracked in #150. |
| [#59](https://github.com/Sys-Arch-Des/Provider-Portal/issues/59) | M2-09 Shared httpClient with session refresh | Quang | Khoa | In Progress | 22 Dec | #113 merged | – |
| [#68](https://github.com/Sys-Arch-Des/Provider-Portal/issues/68) | M2-17 PMS and Event service schemas | Phuc | Khoa | Carryover (Sprint 3) | 16 Dec | #181 open | PMS (2.9) stopped in 20 Dec planning; Event tables carried over to Sprint 3. |
| [#71](https://github.com/Sys-Arch-Des/Provider-Portal/issues/71) | M2-20 Receive and store PP-07a event suggestion requests | Phuc | Khoa | Carryover (Sprint 3) | 16 Dec | – | No event code merged yet. |
| #136 | Profile page (2.3) · Part 1: finish the page against Figma | Minh | Khoa | Done | 22 Dec | #192 merged | – |
| [#137](https://github.com/Sys-Arch-Des/Provider-Portal/issues/137) | Profile page (2.3) Part 2: connect it to the Account Service | Minh | Quan | Staging (Carryover) | 26 Dec | – | Connecting Profile page carried over to Sprint 3. |
| [#139](https://github.com/Sys-Arch-Des/Provider-Portal/issues/139) | M2-35c Booking nightly availability | Khoa | – | Done | 21 Dec | #182 merged | Completed. |
| [#140](https://github.com/Sys-Arch-Des/Provider-Portal/issues/140) | M2-37a PP-08 command handling | Khoa | Quan | Staging | 22 Dec | #183 merged | Fresh CI passed; review and staging verification pending. |
| [#141](https://github.com/Sys-Arch-Des/Provider-Portal/issues/141) | M2-37b · Ten-minute holds | Khoa | Quan | Staging | 22 Dec | #186 merged | Staging verification. |
| [#142](https://github.com/Sys-Arch-Des/Provider-Portal/issues/142) | M2-37c · Hold expiry | Khoa | Quan | In Progress | 22 Dec | #195 merged | Staging. |
| [#143](https://github.com/Sys-Arch-Des/Provider-Portal/issues/143) | M2-45a · PP-04 payment and order validation | Khoa | Quan | Staging | 23 Dec | #210 merged | – |
| [#144](https://github.com/Sys-Arch-Des/Provider-Portal/issues/144) | M2-45b · PP-04 reservation transaction | Khoa | Minh | In Progress | 19 Dec | #221 merged | – |
| [#147](https://github.com/Sys-Arch-Des/Provider-Portal/issues/147) | M2-46 · PP-10 release | Khoa | Minh | Staging | 27 Dec | #236 merged | – |
| [#148](https://github.com/Sys-Arch-Des/Provider-Portal/issues/148) | M2-47a · CP-04 membership | Khoa | Quan | Staging | 22 Dec | #200 merged | Tested with stand-in on 26 Dec. |
| [#149](https://github.com/Sys-Arch-Des/Provider-Portal/issues/149) | M2-47b · PP-08 quote total | Khoa | Quan | Staging | 22 Dec | #205 merged | Staging verification. |
| [#150](https://github.com/Sys-Arch-Des/Provider-Portal/issues/150) | M2-48a · Machine 4 readiness | Khoa | Quan | Staging | 22 Dec | #246 merged | Staging. |
| #151 | M2-28a · Profile and countries | Minh | Quang | Done | 23 Dec | #202 merged | – |
| #152 | M2-28b · Profile edits | Minh | Quang | Done | 23 Dec | #204 merged | – |
| [#153](https://github.com/Sys-Arch-Des/Provider-Portal/issues/153) | M2-28c · Country transfer | Minh | Quang | Open PR (Carryover) | 24 Dec | Open PR | Carried over to Sprint 3. |
| [#154](https://github.com/Sys-Arch-Des/Provider-Portal/issues/154) | M2-28d · Logo upload | Minh | Quang | Review (Carryover) | 24 Dec | Open PR | Review caught large-logo & crafted-image bugs; carried over to Sprint 3. |
| [#155](https://github.com/Sys-Arch-Des/Provider-Portal/issues/155) | M2-48b · Joint checkout run and evidence | Minh | Khoa | Done | 26 Dec | #251 merged | Joint test passed 4/4 cases on 26 Dec. |
| [#156](https://github.com/Sys-Arch-Des/Provider-Portal/issues/156) | M2-49a · Repeatable test room setup | Minh | Quang | Open PR (Carryover) | 27 Dec | Open PR | Carried over to Sprint 3. |
| [#157](https://github.com/Sys-Arch-Des/Provider-Portal/issues/157) | M2-49b · Profile migration regression suite | Minh | Quang | Open PR (Carryover) | 27 Dec | Open PR | Carried over to Sprint 3. |
| [#158](https://github.com/Sys-Arch-Des/Provider-Portal/issues/158) | M2-32a · Credential lookup | Quang | Minh | Staging | 23 Dec | #193 merged | – |
| [#159](https://github.com/Sys-Arch-Des/Provider-Portal/issues/159) | M2-32b · Lockout | Quang | Minh | Staging | 23 Dec | #228 merged | Lockout after five wrong passwords. |
| [#160](https://github.com/Sys-Arch-Des/Provider-Portal/issues/160) | M2-32c · Session tokens | Quang | Minh | Staging | 23 Dec | #228 merged | Encrypted tokens. |
| [#161](https://github.com/Sys-Arch-Des/Provider-Portal/issues/161) | M2-33a · Gateway authorization | Quang | Minh | Review (Merged) | 26 Dec | #231 merged | Merged, but card still sits in Review on board. |
| [#162](https://github.com/Sys-Arch-Des/Provider-Portal/issues/162) | M2-33b · Gateway route policy | Quang | Khoa | Review (Carryover) | 26 Dec | Open PR | Built, in open PR; carried over to Sprint 3. |
| [#163](https://github.com/Sys-Arch-Des/Provider-Portal/issues/163) | M2-34 · Sign-in UI | Quang | Quan | Review (Carryover) | 26 Dec | Open PR | Built, in open PR; carried over to Sprint 3. |
| [#164](https://github.com/Sys-Arch-Des/Provider-Portal/issues/164) | M2-50a · Redis email routing | Quang | Minh | Review (Carryover) | 22 Dec | Open PR | Built, in open PR; carried over to Sprint 3. |
| [#165](https://github.com/Sys-Arch-Des/Provider-Portal/issues/165) | M2-50b · Login circuit breaker | Quang | Minh | Review (Carryover) | 27 Dec | Open PR | Built, in open PR; carried over to Sprint 3. |
| [#166](https://github.com/Sys-Arch-Des/Provider-Portal/issues/166) | M2-38a · CP-02 rating statistics | Quan | Khoa | Staging | 26 Dec | #185 merged | – |
| [#167](https://github.com/Sys-Arch-Des/Provider-Portal/issues/167) | M2-38b · CP-03 review list | Quan | Khoa | Staging | 26 Dec | #194 merged | – |
| [#168](https://github.com/Sys-Arch-Des/Provider-Portal/issues/168) | M2-38c · Rating retries and cache | Quan | Khoa | Staging | 26 Dec | #198 merged | – |
| [#169](https://github.com/Sys-Arch-Des/Provider-Portal/issues/169) | M2-39a · Reviews overview | Quan | Phuc | Staging | 26 Dec | #218 merged | – |
| [#170](https://github.com/Sys-Arch-Des/Provider-Portal/issues/170) | M2-39b · Review hook | Quan | Phuc | Staging | 26 Dec | #217 merged | – |
| [#171](https://github.com/Sys-Arch-Des/Provider-Portal/issues/171) | M2-51a · Provider rating summary API | Quan | Phuc | Staging | 26 Dec | #191 merged | – |
| [#172](https://github.com/Sys-Arch-Des/Provider-Portal/issues/172) | M2-51b · Provider review list API | Quan | Quang | Staging | 23 Dec | #197 merged | – |
| [#173](https://github.com/Sys-Arch-Des/Provider-Portal/issues/173) | M2-51c · All Reviews screen | Quan | Phuc | Staging | 26 Dec | #237 merged | – |
| [#174](https://github.com/Sys-Arch-Des/Provider-Portal/issues/174) | M2-51d · Reviews HTTP adapter | Quan | Phuc | Staging | 27 Dec | #249 merged | – |
| [#175](https://github.com/Sys-Arch-Des/Provider-Portal/issues/175) | M2-44b · Event adapter for Search | Phuc | Khoa | In Progress (Carryover) | 26 Dec | – | No event code merged; carried over to Sprint 3. |
| [#177](https://github.com/Sys-Arch-Des/Provider-Portal/issues/177) | M2-42b · Event hook | Phuc | Quan | In Progress (Carryover) | 26 Dec | – | No event code merged; carried over to Sprint 3. |
| [#179](https://github.com/Sys-Arch-Des/Provider-Portal/issues/179) | M2-52a · Event message preview | Phuc | Quan | Dropped / Not required | 26 Dec | – | Excluded from Sprint 3 carryover (not required). |
| [#209](https://github.com/Sys-Arch-Des/Provider-Portal/issues/209) | M2-45e · Receptionist approves a booking | Khoa | Quan | In Progress / Deployment | 26 Dec | #233 merged | – |
| [#211](https://github.com/Sys-Arch-Des/Provider-Portal/issues/211) | M2-47d · Refuse a past check-in on PP-08 | Khoa | Quan | In Progress / Deployment | 27 Dec | #234 merged | – |
| [#224](https://github.com/Sys-Arch-Des/Provider-Portal/issues/224) | M2-54a · Google sign-in API | Quang | Khoa | Review (Carryover) | 24 Dec | Open PR | Built, in open PR; carried over to Sprint 3. |
| [#225](https://github.com/Sys-Arch-Des/Provider-Portal/issues/225) | M2-54b · Google registration API | Quang | Khoa | Review (Merged) | 25 Dec | Merged | Merged, but card still sits in Review on board. |
| [#226](https://github.com/Sys-Arch-Des/Provider-Portal/issues/226) | Google sign-in and registration UI | Quang | Quan | Review (Carryover) | 26 Dec | Open PR | Built, in open PR; carried over to Sprint 3. |
| [#239](https://github.com/Sys-Arch-Des/Provider-Portal/issues/239) | M2-55a · Confirm and Decline on the Bookings page | Quang | Quan | Review | 25 Dec | #245 merged | – |
| [#240](https://github.com/Sys-Arch-Des/Provider-Portal/issues/240) | M2-55b · Booking detail page with Cancel | Quang | Minh | Review | 26 Dec | #262 merged | – |
| [#241](https://github.com/Sys-Arch-Des/Provider-Portal/issues/241) | M2-55c · Cancelled booking states and Archive | Khoa | Quan | In Progress | 27 Dec | – | – |
| [#242](https://github.com/Sys-Arch-Des/Provider-Portal/issues/242) | M2-55d · Guest view search page | Khoa | Quan | Staging | 26 Dec | #244 merged | – |
| [#243](https://github.com/Sys-Arch-Des/Provider-Portal/issues/243) | M2-55e · Room as guests see it | Khoa | Minh | Staging | 27 Dec | #248 merged | – |
| [#247](https://github.com/Sys-Arch-Des/Provider-Portal/issues/247) | M2-35b · Search storage and routing | Khoa | Quan | Staging | 27 Dec | #250 merged | – |
| #261 | M2-36 · Search from room events and PP-01 to PP-03 replies | Khoa | Quan | Staging | 27 Dec | – | Contract check with squad. |

### 1.3 Demo

| Feature or task | Demonstrated by | Working as expected? | Feedback |
|---|---|---|---|
| Joint checkout with Team 14 (4 cases on Machine 4) | Khoa, Minh | Yes (on our side) | All 4 cases passed on 26 Dec: lost reply, last-room race, declined payment retry, and normal checkout. Membership check used a stand-in. |
| Live search test with Team 14 | Khoa | Not recorded yet | Planned for 27 December; result still to be filled in at the review meeting. |

### 1.4 Pull request and merge summary

**Summary:** **56 PRs merged** in Sprint 2; **13 PRs still open** at review (oldest `#190` opened 21 Dec; `#229`, `#230`, and `#232` open since 23 Dec).

#### PRs merged this sprint

- #262 – Booking detail page.
- #251 – Joint checkout run and evidence.
- #250 – Search storage and routing.
- #249 – Reviews HTTP adapter.
- #248 – Guest-facing room display.
- #246 – Machine 4 readiness.
- #245 – Confirm and decline a booking request.
- #244 – Guest-view search page.
- #237 – All Reviews screen.
- #236 – Release unused holds for PP-10.
- #235 – Look up order decisions for PP-06b.
- #234 – Refuse a past check-in on PP-08.
- #233 – Approve a pending booking and notify CP.
- #231 – Gateway authorization.
- #228 – Lockout and session tokens.
- #221 – Reserve inventory atomically for PP-04.
- #219 – Check Flyway's own connection.
- #218 – Reviews overview.
- #217 – Review hook.
- #216 – Room event review follow-ups.
- #215 – Give Flyway its own connection.
- #210 – Validate PP-04 orders and payments.
- #208 – Answer PP-08 over Kafka.
- #205 – Calculate the PP-08 total.
- #204 – Profile edits.
- #202 – Profile and countries.
- #200 – Resolve membership via CP-04.
- #198 – Rating retries and cache.
- #197 – Provider review list API.
- #196 – Refuse PP-08 stays longer than 30 nights.
- #195 – Hold expiry.
- #194 – Fetch CP-03 reviews.
- #193 – Credential lookup.
- #192 – Finish the Profile page and add Password and sign-in.
- #191 – Provider rating summary API.
- #186 – Ten-minute holds.
- #185 – Request CP-02 rating statistics.
- #183 – Handle PP-08 quote commands.
- #182 – Read nightly availability on the room shard.
- #120 – Register local accounts and send activation email.
- #113 – Add shared http client with session refresh.

#### PRs still open at review (13 total)

- **Notable aging PRs:** `#190` (opened 21 Dec), `#229`, `#230`, and `#232` (open since 23 Dec; `#238` and `#269` are blocked waiting on `#232`).
- **Carried-over card PRs:** Open PRs covering `#58`, `#153`, `#154`, `#156`, `#157`, `#162`, `#163`, `#164`, `#165`, `#224`, `#226`, `#227`.

### 1.5 Acceptance criteria check

- [ ] The task table matched the board at every stand-up *(board was out of date for #161 and #225; 10 cards had no points)*
- [x] Every task due this sprint has a PR or a comment explaining the delay
- [x] Each task's final status is recorded above

### 1.6 Stakeholder feedback

- **Stopped in planning (20 December):** PMS (2.9) was stopped in Sprint 2 planning. Because it is still in the course document, the team must be prepared to explain why.
- **To record at review meeting:** Result of the live search test with Team 14 (planned 27 December).

### 1.7 Carry-over to Sprint 3

All **22 unfinished cards** move to Sprint 3, **except `#179` (message preview)**, which is not required.

| Owner | Cards | What is left |
|---|---|---|
| Quang | 8 | Register and sign-in pages (`#58`, `#163`), Google sign-in (`#224`, `#226`), Gateway routes (`#162`), email routing and circuit breaker (`#164`, `#165`), keeping the session (`#227`). All are built and in open PRs. |
| Phuc | 8 | Event tables, PP-07a and its tests, event list and hook, link to Search, message preview (`#179` — dropped, not required), sprint records (`#68`, `#71`, `#175` to `#180`). |
| Minh | 5 | Country move and logo (`#153`, `#154`), test rooms and move tests (`#156`, `#157`), all in open PRs. Connecting the Profile page (`#137`). |
| Khoa | 1 | Contract text (`#212`). Two points still need Team 14's agreement. |

---

## Part 2: Sprint Retrospective

The retrospective looks at how the team worked, not at the product. Keep it blameless and focus on changes the team can actually make.

### 2.1 Metrics snapshot

| Metric | Value | Comment |
|---|---|---|
| Tasks planned | 66 | Sprint 2 board snapshot on 27 December evening. |
| Cards with merged work | 44 of 66 (67%) | Story points with merged work: 87 of 140 (62%; 10 cards unpointed). |
| Tasks completed (Done) | 5 of 66 | Few cards reached Done because separate-machine deployment has not started yet. |
| Tasks carried over to Sprint 3 | 21 (22 unfinished minus #179) | #179 (message preview) is not required and excluded. |
| PRs merged / still open | 56 merged / 13 open | Oldest open PR: #190 (21 Dec). |
| API contract (our half) | ~66% | Up from 42% on 26 Dec (own estimate); 5 of 16 messages tested live. |
| Stand-ups held / planned | To fill in at review | Confirm attendance and stand-ups held during the meeting. |

### 2.2 What went well

1. **The most important flow works with Team 14:** We tested end-to-end room booking and payment on the shared Kafka server (Machine 4), not only on our own computers.
2. **Reviews found real bugs before merging:** Examples include large logos failing in the web container, and a small crafted image blocking uploads for everyone.
3. **Work was split into small cards:** Most pull requests covered one card, making them easier to review.

### 2.3 What did not go well

1. **Pull requests waited too long:** 13 PRs are still open at the end of Sprint 2. The oldest (`#190`) was opened on 21 Dec; `#229`, `#230`, and `#232` have been open since 23 Dec.
2. **Many pull requests depend on each other:** One late review blocks two or three others (e.g., `#238` and `#269` both wait on `#232`).
3. **Regional events fell behind:** No event code is merged; the size of this work was not noticed early enough.
4. **Few cards are really Done:** Only 5 of 66 are in Done because we have not deployed yet.
5. **The board was not always up to date:** `#161` and `#225` are merged but still in Review, and 10 cards have no story points.

### 2.4 Things that slowed us down

- [x] Replaced or stacked PRs that caused rework / blocking (`#238` and `#269` waiting on `#232`).
- [x] Reviews waiting longer than one working day (13 open PRs; oldest from 21 Dec).
- [x] Board hygiene issues (merged cards left in Review; 10 cards missing story points).
- [x] Scope underestimation (regional events).
- [x] Deployment not started yet (blocking cards from moving to Done).

### 2.5 Start / Stop / Continue

| Start doing | Stop doing | Continue doing |
|---|---|---|
| Review PRs the same day, at the latest the next morning. | Letting PRs stack on top of unmerged PRs. | Splitting work into small, single-card PRs. |
| Start new branches from `staging`. | Leaving merged cards in Review on the board. | Testing critical flows live with Team 14 on shared Kafka. |
| Move your own card on the day of the merge. | Delaying regional event check-ins. | Catching real bugs in code reviews before merge. |

### 2.6 Team health check

*To discuss at the review meeting (each member's own opinion of what went well and what did not).*

### 2.7 Action items (Sprint 3 changes)

| # | Change | How we check it | Owner | Due | Status |
|---|---|---|---|---|---|
| 1 | Review on the same day, at the latest the next morning | No PR waits more than one day | All reviewers | Sprint 3 | Open |
| 2 | Merge the open PRs before starting new work | All 13 merged by Tuesday 29 December | All | 29 Dec 2026 | Open |
| 3 | Avoid PRs that build on each other | New branches start from `staging` | All | Sprint 3 | Open |
| 4 | Check regional events early | Check on Tuesday 29 December evening; help planned if late | Phuc / Team | 29 Dec 2026 | Open |
| 5 | Start deployment on Wednesday 30 December | One service runs on each Mac that day | Team | 30 Dec 2026 | Open |
| 6 | Owners move their own card on the day of the merge | Checked at each stand-up | All owners | Sprint 3 | Open |

---

## Part 3: Sign-off

- Review completed by: Dang Cuu Dang Khoa (27/12/2026)
- Retrospective completed by: Tran Kiem Phuc (23/12/2026)
- [ ] Board and this record match: Yes
- [ ] Link to this record posted on the sprint issue: Yes
- To finalize at review meeting:
  - [ ] Who attended, and the stand-ups that were held
  - [ ] Each member's own opinion of what went well and what did not
  - [ ] Result of the search test with Team 14
  - [ ] Agreement on the Sprint 3 changes in §2.7
```[cite: 3, 4, 5, 6]
