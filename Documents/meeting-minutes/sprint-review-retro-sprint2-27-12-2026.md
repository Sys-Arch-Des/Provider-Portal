# Sprint Review and Retrospective

| Field | Value |
|---|---|
| Project | Provider Portal |
| Sprint | Sprint 1|
| Sprint dates | 20/12/2026 - 27/12/2026|
| Review date | 27/12/2026|
| Facilitator | Tran Kiem Phuc -- Dang Cuu Dang Khoa |
| Attendees | Dang Cuu Dang Khoa --  Khuu Thien Quang -- Nguyen Minh Quan -- Tran Kiem Phuc -- Tran Quang Minh |
| Sprint goal |  |
| Goal met? | Partially |

---

## Part 1: Sprint Review



### 1.1 Summary



### 1.2 Task outcomes


| Task | Title | Owner | Reviewer | Final status | Due | PR | Notes |
|---|---|---|---|---|---|---|---|
| [#57](https://github.com/Sys-Arch-Des/Provider-Portal/issues/57) |M2-07 · Implement local registration and the activation emai | Quang  | Khoa      | Open      | 27 Dec | #206 merged| Evidence that password sign-in is refused until activation is in PR #193 (M2-32a · Credential lookup #158), which is waiting for Khoa's re-review. The registration and activation check in Compose on merged staging.|
| [#58](https://github.com/Sys-Arch-Des/Provider-Portal/issues/58) | M2-08 · Build the register, activation and sign-in pages | Quang | Khoa | Open | 22 Dec | | Step 1 completed. |
| #53 | M2-03 Frontend shell, Style E tokens and layout | Minh | Quang | Done | 15 Dec | #91 merged |  |
| #75 |M2-09 · Build the shared httpClient with session refresh | Quang | Khoa | In progress | 22 Dec |  |  |
| [#77](https://github.com/Sys-Arch-Des/Provider-Portal/issues/77) | M2-24 Agree and pin the tech stack and versions | Khoa | Everyone | Documentation | 16 Dec | – | Documentation and version agreement. |
| [#56](https://github.com/Sys-Arch-Des/Provider-Portal/issues/56) | M2-06 Account Service directory and shard schemas | Quang | Khoa | Done | 16 Dec | #105 merged | Compose evidence accepted; Machine 4 checks tracked in #150. |
| [#59](https://github.com/Sys-Arch-Des/Provider-Portal/issues/59) | M2-17  Create the PMS and Event service schemas | Phuc | Khoa | In progress | 22 Dec |  |  |
| [#68](https://github.com/Sys-Arch-Des/Provider-Portal/issues/68) | M2-17 PMS and Event service schemas | Phuc | Khoa | Aborted | 16 Dec | #181 open | Schema verification remains; #132 has changes requested. |
| [#71](https://github.com/Sys-Arch-Des/Provider-Portal/issues/71) | M2-20  Receive and store PP-07a event suggestion requests | Quan | Khoa | Deployment | 16 Dec | #81, #89 merged | Rating and Discount moved to Project/Backend/services. |
| #136 | Profile page (2.3) · Part 1: finish the page against Figma | Minh | Khoa | Done | 22 Dec | – | Deployment verification remains. |
| [#137](https://github.com/Sys-Arch-Des/Provider-Portal/issues/137) | Profile page (2.3) Part 2: connect it to the Account Service | Minh | Quan | Staging | 26 Dec |  | Follow-up work remains. |
| [#139](https://github.com/Sys-Arch-Des/Provider-Portal/issues/139) |M2-35c Booking nightly availability | Khoa |  | Done | 21 Dec |  | Completed. |
| [#140](https://github.com/Sys-Arch-Des/Provider-Portal/issues/140) | M2-37a PP-08 command handling | Khoa | Quan | Staging | 22 Dec |  | Fresh CI passed; review and staging verification pending. |
| [#141](https://github.com/Sys-Arch-Des/Provider-Portal/issues/141) |M2-37b · Ten-minute holds | Khoa | Quan | Staging | 22 Dec |  | Staging verification. |
| [#142](https://github.com/Sys-Arch-Des/Provider-Portal/issues/142) | M2-37c · Hold expiry | Khoa | Quan | In Progress | 22 Dec | – | Staging |
| [#143](https://github.com/Sys-Arch-Des/Provider-Portal/issues/143) | M2-45a · PP-04 payment and order validation | Khoa | Quan | Staging | 23 Dec |  |  |
| [#144](https://github.com/Sys-Arch-Des/Provider-Portal/issues/144) | M2-45b · PP-04 reservation transaction | Khoa | Minh | In Progress (Sprint 2) | 19 Dec | [#115](https://github.com/Sys-Arch-Des/Provider-Portal/issues/115) merged | Shared controls shipped; remaining pages and browser verification carried over. |
| [#147](https://github.com/Sys-Arch-Des/Provider-Portal/issues/147) | M2-46 · PP-10 release | Khoa | Minh | Staging | 27 Dec |  |  |
| [#148](https://github.com/Sys-Arch-Des/Provider-Portal/issues/148) | M2-47a · CP-04 membership | Khoa | Quan | Staging | 22 Dec |  | Completed implementation; staging verification. |
| [#149](https://github.com/Sys-Arch-Des/Provider-Portal/issues/149) | M2-47b · PP-08 quote total | Khoa | Quan | Staging | 22 Dec |  | Staging verification. |
| [#150](https://github.com/Sys-Arch-Des/Provider-Portal/issues/150) | M2-48a · Machine 4 readiness | Khoa | Quan | Staging | 22 Dec | – | Staging |
| #151 | M2-28a · Profile and countries | Minh | Quang | Sprint Backlog (Sprint 2) | 23 Dec | Done | PP-07a receiver and Kafka verification carried over. |
| #152 | M2-28b · Profile edits | Minh | Quang | Done | 23 Dec |  |  |
| [#153](https://github.com/Sys-Arch-Des/Provider-Portal/issues/153) | M2-28c · Country transfer | Minh | Quang | Done | 24 Dec |  |  |
| [#154](https://github.com/Sys-Arch-Des/Provider-Portal/issues/154) | M2-28d · Logo upload | Minh | Quang | Review | 24 Dec |  |  |
| [#155](https://github.com/Sys-Arch-Des/Provider-Portal/issues/155) | M2-48b · Joint checkout run and evidence | Minh | Khoa | In progress | 26 Dec |  |  |
| [#156](https://github.com/Sys-Arch-Des/Provider-Portal/issues/156) | M2-49a · Repeatable test room setup | Minh | Quang | Sprint Backlog | 27 Dec |  |  |
| [#157](https://github.com/Sys-Arch-Des/Provider-Portal/issues/157) | M2-49b · Profile migration regression suite | Minh | Quang | Sprint Backlog | 27 Dec |  |  |
| [#158](https://github.com/Sys-Arch-Des/Provider-Portal/issues/158) | M2-32a · Credential lookup | Quang | Minh | Staging | 23 Dec |  |  |
| [#159](https://github.com/Sys-Arch-Des/Provider-Portal/issues/159) | M2-32b · Lockout | Quang | Minh | Staging | 23 Dec |  |  |
| [#160](https://github.com/Sys-Arch-Des/Provider-Portal/issues/160) | M2-32c · Session tokens | Quang | Minh | Staging | 23 Dec |  |  |
| [#161](https://github.com/Sys-Arch-Des/Provider-Portal/issues/161) | M2-33a · Gateway authorization | Quang | Minh | Staging | 26 Dec |  |  |
| [#161](https://github.com/Sys-Arch-Des/Provider-Portal/issues/161) | M2-33a · Gateway authorization | Quang | Minh | Staging | 26 Dec |  |  |
| [#162](https://github.com/Sys-Arch-Des/Provider-Portal/issues/162) | M2-33b · Gateway route policy | Quang | Khoa | Review | 26 Dec |  |  |
| [#163](https://github.com/Sys-Arch-Des/Provider-Portal/issues/163) |M2-34 · Sign-in UI | Quang | Quan | Review | 26 Dec |  |  |
| [#164](https://github.com/Sys-Arch-Des/Provider-Portal/issues/164) |M2-50a · Redis email routing | Quang | Minh | Review | 22 Dec |  |  |
| [#165](https://github.com/Sys-Arch-Des/Provider-Portal/issues/165) |M2-50b · Login circuit breaker | Quang | Minh | Review | 27 Dec |  |  |
| [#166](https://github.com/Sys-Arch-Des/Provider-Portal/issues/166) |M2-38a · CP-02 rating statistics | Quan | Khoa | Staging | 26 Dec |  |  |
| [#167](https://github.com/Sys-Arch-Des/Provider-Portal/issues/167) |M2-38b · CP-03 review list | Quan | Khoa | Staging | 26 Dec |  |  |
| [#168](https://github.com/Sys-Arch-Des/Provider-Portal/issues/168) |M2-38c · Rating retries and cache | Quan | Khoa | Staging | 26 Dec |  |  |
| [#169](https://github.com/Sys-Arch-Des/Provider-Portal/issues/169) | M2-39a · Reviews overview | Quan | Phuc | Staging | 26 Dec |  |  |
| [#170](https://github.com/Sys-Arch-Des/Provider-Portal/issues/170) | M2-39b · Review hook | Quan | Phuc | Staging | 26 Dec |  |  |
| [#171](https://github.com/Sys-Arch-Des/Provider-Portal/issues/171) |M2-51a · Provider rating summary API | Quan | Phuc | Staging | 26 Dec |  |  |
|[#172](https://github.com/Sys-Arch-Des/Provider-Portal/issues/172) | M2-51b · Provider review list API | Quan | Quang | Staging | 23 Dec |  |  |
|[#173](https://github.com/Sys-Arch-Des/Provider-Portal/issues/173)| M2-51c · All Reviews screen | Quan | Phuc | Staging | 26 Dec |  |  |
|[#174](https://github.com/Sys-Arch-Des/Provider-Portal/issues/174)|  M2-51d · Reviews HTTP adapter| Quan | Phuc | Staging | 27 Dec |  |  |
|[#175](https://github.com/Sys-Arch-Des/Provider-Portal/issues/175)|  M2-44b · Event adapter for Search | Phuc | Khoa | In progress | 26 Dec |  |  |
|[#177](https://github.com/Sys-Arch-Des/Provider-Portal/issues/177)|  M2-42b · Event hook | Phuc | Quan | In progress | 26 Dec |  |  |
|[#179](https://github.com/Sys-Arch-Des/Provider-Portal/issues/179)| M2-52a · Event message preview | Phuc | Quan | In progress | 26 Dec |  |  |
|[#209](https://github.com/Sys-Arch-Des/Provider-Portal/issues/209)|M2-45e · Receptionist approves a booking | Khoa | Quan | In progress | 26 Dec | Deployment  |  |  |
|[#211](https://github.com/Sys-Arch-Des/Provider-Portal/issues/211)|M2-47d · Refuse a past check-in on PP-08 | Khoa | Quan | In progress | 27 Dec | Deployment  |  |  |
|[#224](https://github.com/Sys-Arch-Des/Provider-Portal/issues/224)|M2-54a · Google sign-in API | Quang | Khoa | Review | 24 Dec | Deployment  |  |  |
|[#225](https://github.com/Sys-Arch-Des/Provider-Portal/issues/225)|M2-54b · Google registration API | Quang | Khoa | Review | 25 Dec | Review  |  |  |
|[#226](https://github.com/Sys-Arch-Des/Provider-Portal/issues/226)|Google sign-in and registration UI| Quang | Quan | Review | 26 Dec | Review  |  |  |
|[#239](https://github.com/Sys-Arch-Des/Provider-Portal/issues/239)|M2-55a · Confirm and Decline on the Bookings page | Quang | Quan | Review | 25 Dec | Staging  |  |  |
|[#240](https://github.com/Sys-Arch-Des/Provider-Portal/issues/240)|M2-55b · Booking detail page with Cancel | Quang | Minh | Review | 26 Dec | Staging  |  |  |
|[#241](https://github.com/Sys-Arch-Des/Provider-Portal/issues/241)|M2-55c · Cancelled booking states and Archive | Khoa | Quan | In progress | 27 Dec |  |  |  |
|[#242](https://github.com/Sys-Arch-Des/Provider-Portal/issues/242)|M2-55d · Guest view search page | Khoa | Quan | Staging | 26 Dec |  |  |  |
|[#243](https://github.com/Sys-Arch-Des/Provider-Portal/issues/243)|M2-55e · Room as guests see it | Khoa | Minh | Staging | 27 Dec |  |  |  |
|[#247](https://github.com/Sys-Arch-Des/Provider-Portal/issues/247)|M2-35b · Search storage and routing | Khoa | Quan | Staging | 27 Dec |  |  |  |
|#261 |M2-36 · Search from room events and PP-01 to PP-03 replies | Khoa | Quan | Staging | 27 Dec |  |  | Contract check with squad |



Status counts:

- Done: 6 ([#203](https://github.com/Sys-Arch-Des/Provider-Portal/issues/203), [#155](https://github.com/Sys-Arch-Des/Provider-Portal/issues/155), [#152](https://github.com/Sys-Arch-Des/Provider-Portal/issues/152), [#151](https://github.com/Sys-Arch-Des/Provider-Portal/issues/151), [#136](https://github.com/Sys-Arch-Des/Provider-Portal/issues/136), [#124](https://github.com/Sys-Arch-Des/Provider-Portal/issues/124))
- Staging: 12 ([#158](https://github.com/Sys-Arch-Des/Provider-Portal/issues/158), [#159](https://github.com/Sys-Arch-Des/Provider-Portal/issues/159), [#160](https://github.com/Sys-Arch-Des/Provider-Portal/issues/160), [#166](https://github.com/Sys-Arch-Des/Provider-Portal/issues/166), [#167](https://github.com/Sys-Arch-Des/Provider-Portal/issues/167), [#167](https://github.com/Sys-Arch-Des/Provider-Portal/issues/167), [#169](https://github.com/Sys-Arch-Des/Provider-Portal/issues/169))
- Deployment: 15 ([#139](https://github.com/Sys-Arch-Des/Provider-Portal/issues/139), [#140](https://github.com/Sys-Arch-Des/Provider-Portal/issues/140), [#141](https://github.com/Sys-Arch-Des/Provider-Portal/issues/141), [#142](https://github.com/Sys-Arch-Des/Provider-Portal/issues/142), [#143](https://github.com/Sys-Arch-Des/Provider-Portal/issues/143), [#144](https://github.com/Sys-Arch-Des/Provider-Portal/issues/144), [#145](https://github.com/Sys-Arch-Des/Provider-Portal/issues/145), [#146](https://github.com/Sys-Arch-Des/Provider-Portal/issues/146), [#147](https://github.com/Sys-Arch-Des/Provider-Portal/issues/147), [#148](https://github.com/Sys-Arch-Des/Provider-Portal/issues/148), [#149](https://github.com/Sys-Arch-Des/Provider-Portal/issues/149), [#150](https://github.com/Sys-Arch-Des/Provider-Portal/issues/150), [#199](https://github.com/Sys-Arch-Des/Provider-Portal/issues/199), [#209](https://github.com/Sys-Arch-Des/Provider-Portal/issues/209), [#211](https://github.com/Sys-Arch-Des/Provider-Portal/issues/211), [#158](https://github.com/Sys-Arch-Des/Provider-Portal/issues/158), [#159](https://github.com/Sys-Arch-Des/Provider-Portal/issues/159), [#160](https://github.com/Sys-Arch-Des/Provider-Portal/issues/160), [#166](https://github.com/Sys-Arch-Des/Provider-Portal/issues/166), [#167](https://github.com/Sys-Arch-Des/Provider-Portal/issues/167), [#168](https://github.com/Sys-Arch-Des/Provider-Portal/issues/168), [#169](https://github.com/Sys-Arch-Des/Provider-Portal/issues/169), [#170](https://github.com/Sys-Arch-Des/Provider-Portal/issues/170), [#171](https://github.com/Sys-Arch-Des/Provider-Portal/issues/171), [#172](https://github.com/Sys-Arch-Des/Provider-Portal/issues/172), [#173](https://github.com/Sys-Arch-Des/Provider-Portal/issues/173), [#174](https://github.com/Sys-Arch-Des/Provider-Portal/issues/174), [#161](https://github.com/Sys-Arch-Des/Provider-Portal/issues/161), [#162](https://github.com/Sys-Arch-Des/Provider-Portal/issues/162), [#163](https://github.com/Sys-Arch-Des/Provider-Portal/issues/163), [#164](https://github.com/Sys-Arch-Des/Provider-Portal/issues/164), [#165](https://github.com/Sys-Arch-Des/Provider-Portal/issues/165), [#212](https://github.com/Sys-Arch-Des/Provider-Portal/issues/212), [#124](https://github.com/Sys-Arch-Des/Provider-Portal/issues/124), [#136](https://github.com/Sys-Arch-Des/Provider-Portal/issues/136), [#151](https://github.com/Sys-Arch-Des/Provider-Portal/issues/151), [#152](https://github.com/Sys-Arch-Des/Provider-Portal/issues/152), [#155](https://github.com/Sys-Arch-Des/Provider-Portal/issues/155), [#203](https://github.com/Sys-Arch-Des/Provider-Portal/issues/203))
- In Progress (including Sprint 3 carryover): 5 ([#68](https://github.com/Sys-Arch-Des/Provider-Portal/issues/68), [#69](https://github.com/Sys-Arch-Des/Provider-Portal/issues/69), [#70](https://github.com/Sys-Arch-Des/Provider-Portal/issues/70), [#58](https://github.com/Sys-Arch-Des/Provider-Portal/issues/58), [#72](https://github.com/Sys-Arch-Des/Provider-Portal/issues/72), [#137](https://github.com/Sys-Arch-Des/Provider-Portal/issues/137), [#153](https://github.com/Sys-Arch-Des/Provider-Portal/issues/153), [#154](https://github.com/Sys-Arch-Des/Provider-Portal/issues/154), [#175](https://github.com/Sys-Arch-Des/Provider-Portal/issues/175), [#176](https://github.com/Sys-Arch-Des/Provider-Portal/issues/176), [#177](https://github.com/Sys-Arch-Des/Provider-Portal/issues/177), [#178](https://github.com/Sys-Arch-Des/Provider-Portal/issues/178), [#179](https://github.com/Sys-Arch-Des/Provider-Portal/issues/179), [#266](https://github.com/Sys-Arch-Des/Provider-Portal/issues/266))
- Open: 2 ([#57](https://github.com/Sys-Arch-Des/Provider-Portal/issues/57), [#58](https://github.com/Sys-Arch-Des/Provider-Portal/issues/58))
- Review: 6 ([#161](https://github.com/Sys-Arch-Des/Provider-Portal/issues/161), [#162](https://github.com/Sys-Arch-Des/Provider-Portal/issues/162), [#163](https://github.com/Sys-Arch-Des/Provider-Portal/issues/163), [#164](https://github.com/Sys-Arch-Des/Provider-Portal/issues/164), [#165](https://github.com/Sys-Arch-Des/Provider-Portal/issues/165), [#212](https://github.com/Sys-Arch-Des/Provider-Portal/issues/212))
- Sprint Backlog (Sprint 3 carryover): 3 ([#151](https://github.com/Sys-Arch-Des/Provider-Portal/issues/151), [#156](https://github.com/Sys-Arch-Des/Provider-Portal/issues/156), [#157](https://github.com/Sys-Arch-Des/Provider-Portal/issues/157), [#180](https://github.com/Sys-Arch-Des/Provider-Portal/issues/180), [#201](https://github.com/Sys-Arch-Des/Provider-Portal/issues/201), [#71](https://github.com/Sys-Arch-Des/Provider-Portal/issues/71))
- Sprint 3 carryover total: 5 original sprint cards moved to Sprint 2 ([#57](https://github.com/Sys-Arch-Des/Provider-Portal/issues/57), [#58](https://github.com/Sys-Arch-Des/Provider-Portal/issues/58), [#59](https://github.com/Sys-Arch-Des/Provider-Portal/issues/59), [#68](https://github.com/Sys-Arch-Des/Provider-Portal/issues/68), [#71](https://github.com/Sys-Arch-Des/Provider-Portal/issues/71); [#72](https://github.com/Sys-Arch-Des/Provider-Portal/issues/72) remains ongoing).
- Documentation: 2 ([#214](https://github.com/Sys-Arch-Des/Provider-Portal/issues/214))
- Aborted: 1 ([#68](https://github.com/Sys-Arch-Des/Provider-Portal/issues/68))


### 1.3 Demo

| Feature or task | Demonstrated by | Working as expected? | Feedback |
|---|---|---|---|
| Monorepo and frontend foundation (#51, #53, #75) | Minh | Not recorded | PR #91 merged into staging. |
| Machine 4 infrastructure (#52) | Khoa | Not recorded | PR #97 merged. |
| Room Service and Rooms page (#54, #55) | Minh | Not recorded | PRs #98, #103 and #131 merged. |
| Account Service schemas (#56) | Quang | Partly verified | Compose evidence accepted; shared Machine 4 checks tracked in #150. |
| Booking functionality (#62, #64) | Khoa | Not recorded | PRs #74 and #87 merged. |
| Discount and Promotions (#65, #66, #67) | Quan | Not recorded | Related PRs merged; staging/deployment verification remains. |

### 1.4 Pull request and merge summary

### PRs merged this sprint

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
### PRs still open at review

.
- [#57](https://github.com/Sys-Arch-Des/Provider-Portal/issues/57) – M2-07 · Implement local registration and the activation emai
- [#58](https://github.com/Sys-Arch-Des/Provider-Portal/issues/58) - M2-08 · Build the register, activation and sign-in pages 


### PRs replaced, closed or reverted

- #78 – TypeScript and test runner: replaced by #91.
- #79 – Frontend shell and Style E layout: replaced by #91.
- #83 and #84 – Monorepo layout and PP templates: replaced by #91.
- #93 – Azure VMs and deployment stack: closed in GitHub and outside the filtered Sprint 1 board.


### Merge conflicts and base-branch issues

PR #91 resolved merge conflicts involving the monorepo layout, frontend shell and TypeScript work. It was merged into staging on 15 December.

The merged staging branch contains the shared Project/Backend parent, Project/Infra, the TypeScript frontend and Kafka 4.1.1.

The Eureka CI failure was fixed through PR #138, which isolated Eureka dashboard authentication tests. PRs #120 and #113 were then updated from staging, and both fresh CI jobs passed.

New work should branch from staging to maintain a consistent shared base.

### 1.5 Acceptance criteria check

- [ ] The task table matched the board at every stand-up
- [ ] Every task due this sprint has a PR or a comment explaining the delay
- [ ] Each task's final status is recorded above

### 1.6 Stakeholder feedback

Recorded technical decisions:

- The shared staging branch is the current base for new work.
- The TypeScript frontend and Kafka 4.1.1 are part of the shared foundation.
- Compose evidence for Account Service was accepted by Khoa.
- Shared Machine 4 readiness is tracked in #150.
- Fresh CI passed for registration PR #120 and httpClient PR #113.
- Staging and deployment evidence must still be confirmed on the relevant tasks.

### 1.7 Carry-over to next sprint

| Task | Reason not finished | Next sprint target | Owner |
|---|---|---|---|
| #57 – Registration and activation email | Updated PR needs fresh approval and staging verification. | Complete review and verify staging. | Quang |
| #59 – Shared httpClient | Updated PR needs fresh approval and staging verification. | Complete review and verify staging. | Quang |
| #58 – Registration, activation and sign-in pages | Shared controls shipped, but remaining pages and browser verification are incomplete. | Finish pages and browser verification. | Quang |
| #68 – PMS and Event service schemas | PMS and Event schema verification remains; #132 has changes requested. | Complete schema verification. | Phuc |


**Additional ongoing work:**
- #72 – Sprint 1 stand-ups, review and retrospective: attach final sprint evidence (Phuc).
---

## Part 2: Sprint Retrospective

The retrospective looks at how the team worked, not at the product. Keep it blameless and focus on changes the team can actually make.

### 2.1 Metrics snapshot

| Metric | Value | Comment |
|---|---|---|
| Tasks planned | 20 | Based on the Sprint 1 closeout board snapshot. |
| Tasks completed | 7 | Seven cards were in Done at the closeout snapshot. |
| Tasks carried over | 5 | Five original sprint cards moved to Sprint 2. |
| Tasks that missed their due date | At least 5 carried over | Exact number of missed deadlines cannot be confirmed from the comment alone. |
| PRs opened / merged | Not fully recorded | Multiple PRs were opened and merged; some were replaced or remain open. |
| Average review turnaround | Not recorded | Target was within one working day. |
| Stand-ups held / planned | Not recorded | Stand-up documentation tracked in #72. |

### 2.2 What went well

1. **Shared development foundation:** The team successfully established the monorepo, frontend TypeScript environment, infrastructure templates and shared staging branch through PR #91.
2. **Collaboration and integration:** Team members coordinated backend, frontend and infrastructure work. The Booking, Room Service, Account Service, Discount and Promotions features progressed through merged PRs.
3. **CI improvements:** The Eureka authentication test issue was fixed through PR #138. The updated registration and shared httpClient PRs both passed fresh CI checks after being updated from staging.

### 2.3 What did not go well

1. **PR replacement and rework:** Several early PRs (#78, #79, #83 and #84) had to be replaced by PR #91, creating additional coordination and merge work.
2. **Review and verification delays:** Registration (#120) and shared httpClient (#113) passed fresh CI but still required reviewer approval and staging verification.
3. **Incomplete task closure:** Some tasks remained in Staging, Deployment or In Progress, while PMS integration and final sprint documentation still needed additional work.

### 2.4 Things that slowed us down

- [x] Replaced or stacked PRs that caused rework.
- [x] Merge conflicts or work branched from the wrong base.
- [x] Reviews waiting longer than one working day: review delays are a risk, but actual turnaround is not confirmed.
- [ ] Unclear task ownership or acceptance criteria: not confirmed.
- [x] CI failures or environment problems (Eureka CI failure).
- [x] Dependencies on another task or PR.
- [ ] Blockers not reported on the task issue the same day: not confirmed.

**Additional observations:**

- Shared infrastructure and staging readiness affected dependent tasks.
- PR #184 remained open as follow-up work for Kafka messaging and Booking.
- PMS and Event schema verification required further coordination.
- Some tasks needed additional staging and deployment evidence before closure.

### 2.5 Start / Stop / Continue

| Start doing | Stop doing | Continue doing |
|---|---|---|
| Branch new work from the latest shared staging branch. | Creating overlapping PRs without checking existing shared work. | Running CI checks before requesting reviews. |
| Update task issues immediately when blockers or due dates change. | Replacing PRs without clearly communicating which PR is authoritative. | Linking every PR to its corresponding task. |
| Verify staging and deployment evidence before moving tasks to Done. | Merging dependent work without checking its shared base. | Fixing CI problems and coordinating integration across services. |

### 2.6 Team health check

Rate each item from 1 (poor) to 5 (strong). Discuss any item scoring 2 or lower.

| Area | Score | Comment |
|---|---|---|
| Clarity of goals and tasks | To discuss | Task owners and reviewers were assigned in the tracker. |
| Quality of code reviews | To discuss | Review requests and CI results were tracked, but review quality was not documented. |
| Communication and responsiveness | To discuss | The tracker established expectations for same-day blocker reporting. |
| Workload balance | To discuss | Work was distributed across five team members, but workload balance was not measured. |
| Confidence in the next sprint | To discuss | Shared staging and CI improvements provide a foundation, while PMS and registration work remain. |

### 2.7 Action items

| # | Action | Owner | Due | Status |
|---|---|---|---|---|
| 1 | Review PR #120 and #113 within one working day and complete staging verification. | Minh / Phuc | Sprint 2, next working day after request | Open |
| 2 | Complete Event schema verification and clarify the remaining PMS deliverables. | Phuc | Sprint 2 | Open |
| 3 | Attach final Sprint 1 stand-up, review and retrospective evidence to issue #72. | Phuc | Sprint 2 | Open |



## Part 3: Sign-off

- Review completed by: Dang Cuu Dang Khoa (20/12/2026), Nguyen Minh Quan (19/12/2026)
- Retrospective completed by: Tran Kiem Phuc (23/12/2026)
- Board and this record match: [x] Yes *(pending final stand-up confirmation)*
- Link to this record posted on the sprint issue: [ ] Yes
