# Sprint Review and Retrospective

| Field | Value |
|---|---|
| Project | Provider Portal |
| Sprint | Sprint 1|
| Sprint dates | 14/12/2026 - 20/12/2026|
| Review date | 20/12/2026|
| Facilitator | Tran Kiem Phuc -- Dang Cuu Dang Khoa |
| Attendees | Dang Cuu Dang Khoa --  Khuu Thien Quang -- Nguyen Minh Quan -- Tran Kiem Phuc -- Tran Quang Minh |
| Sprint goal |  Deliver the monorepo foundation, shared infrastructure, core services/schemas, and initial frontend pages while aligning API contracts and CI checks. |
| Goal met? | Partially |

---

## Part 1: Sprint Review



### 1.1 Summary

Sprint 1 delivered the monorepo foundation, infrastructure setup, frontend foundation, Room Service, Account Service schemas, Booking functionality, Rating and Discount schemas, and Promotions features. The team also established CI checks, Kafka messaging and shared backend infrastructure. The main risks were merge conflicts, Eureka CI failures, pending PR reviews, and incomplete staging and deployment verification. These issues were partly resolved through PR #91, the Eureka test fix in PR #138, and updates from the staging branch. Overall, Sprint 1 delivered substantial foundational work, while several registration, HTTP client and PMS-related tasks were carried over to Sprint 2.

### 1.2 Task outcomes


| Task | Title                                                   | Owner | Reviewer | Final status              | Due    | PR                      | Notes                                                                           |
|------|---------------------------------------------------------|-------|----------|---------------------------|--------|-------------------------|---------------------------------------------------------------------------------|
| #51  | M2-01 Monorepo layout and PP Git templates              | Minh  | Quang    | Done                      | 14 Dec | #91 merged              | Replaced earlier PRs #83 and #84.                                               |
| #52  | M2-02 Run Machine 4: Kafka, Eureka and API Gateway      | Khoa  | Quang    | Done                      | 15 Dec | #97 merged              | Infrastructure foundation completed.                                            |
| #53  | M2-03 Frontend shell, Style E tokens and layout         | Minh  | Quang    | Done                      | 15 Dec | #91 merged              | Replaced PR #79.                                                                |
| #75  | M2-23 Frontend to TypeScript + test runner              | Minh  | Khoa     | Done                      | 16 Dec | #91 merged              | Replaced PR #78.                                                                |
| #77  | M2-24 Agree and pin the tech stack and versions         | Khoa  | Everyone | Documentation             | 16 Dec | –                       | Documentation and version agreement.                                            |
| #56  | M2-06 Account Service directory and shard schemas       | Quang | Khoa     | Done                      | 16 Dec | #105 merged             | Compose evidence accepted; Machine 4 checks tracked in #150.                    |
| #59  | M2-09 Shared httpClient with session refresh            | Quang | Phuc     | Review (Sprint 2)         | 16 Dec | #113 open               | Updated from staging; fresh CI passed, review pending.                          |
| #65  | M2-14 Rating and Discount service schemas               | Quan  | Khoa     | Deployment                | 16 Dec | #81, #89 merged         | Rating and Discount moved to Project/Backend/services.                          |
| #68  | M2-17 PMS and Event service schemas                     | Phuc  | Khoa     | Aborted                   | 16 Dec | #181 open               | Aborted; #132 had changes requested.                                            |
| #73  | M2-22 Backend and frontend CI checks, branch protection | Khoa  | Minh     | Deployment                | 16 Dec | –                       | Deployment verification remains.                                                |
| #60  | M2-10 Shared Kafka messaging library (pp-messaging)     | Khoa  | Quan     | Staging                   | 17 Dec | #100 merged, #184 open  | Follow-up work remains.                                                         |
| #54  | M2-04 Room Service: schema, CRUD, room events           | Minh  | Khoa     | Done                      | 18 Dec | #98 merged              | Completed.                                                                      |
| #57  | M2-07 Local registration and activation email           | Quang | Minh     | Review (Sprint 2)         | 18 Dec | #120 open               | Fresh CI passed; review and staging verification pending.                       |
| #66  | M2-15 Discount packages and room policies               | Quan  | Khoa     | Staging                   | 18 Dec | #102, #107 merged       | Staging verification.                                                           |
| #69  | M2-18 PMS subscription status API                       | Phuc  | Khoa     | Aborted                   | 18 Dec | –                       | Aborted.                                                                        |
| #55  | M2-05 Rooms page with Select and Chip                   | Minh  | Phuc     | Done                      | 19 Dec | #103, #131 merged       | Completed.                                                                      |
| #58  | M2-08 Register, activation and sign-in pages            | Quang | Quan     | In Progress (Sprint 2)    | 19 Dec | #115 merged             | Shared controls shipped; remaining pages and browser verification carried over. |
| #62  | M2-12 Sharded Booking schema and ShardRouter            | Khoa  | Minh     | Staging                   | 19 Dec | #74 merged, #184 open   | Follow-up work remains.                                                         |
| #64  | M2-13 Bookings list page with status tabs               | Khoa  | Minh     | Staging                   | 19 Dec | #87 merged              | Completed implementation; staging verification.                                 |
| #67  | M2-16 Promotions page with the end dialog               | Quan  | Phuc     | Staging                   | 19 Dec | #117, #123, #125 merged | Staging verification.                                                           |
| #70  | M2-19 Partner sharing page and PMS status card          | Phuc  | Minh     | Aborted                   | 19 Dec | –                       | Aborted.                                                                        |
| #71  | M2-20 Receive and store PP-07a event suggestions        | Phuc  | Khoa     | Sprint Backlog (Sprint 2) | 19 Dec | –                       | PP-07a receiver and Kafka verification carried over.                            |
| #72  | M2-21 Sprint 1 stand-ups, review and retrospective      | Phuc  | Quan     | In Progress               | 20 Dec | #76 merged, #99 open    | Final sprint evidence still needs to be attached.                               |
| #61  | M2-11 Align the PP API contract with CP v0.6            | Khoa  | –        | Done                      | 19 Dec | Contract #4 merged      | Contract merged.                                                                |




**Additional item outside the filtered Sprint 1 board:**

| Task | Title | Owner | Reviewer | Final status | Due | PR | Notes |
|---|---|---|---|---|---|---|---|
| #93 | M2-26 Azure VMs and deployment stack (Machines 1–3) | Khoa | Minh | Closed in GitHub | 20 Dec | – | Outside the filtered Sprint 1 board. |

Status counts:


- Done: 7 (#51, #52, #53, #75, #56, #54, #55, #61)
- Staging: 5 (#60, #66, #62, #64, #67)
- Deployment: 2 (#65, #73)
- Documentation: 1 (#77)
- In Progress (including Sprint 2 carryover): 3 ( #69, #58, #72)
- Review (Sprint 2 carryover): 2 (#59, #57)
- Sprint Backlog (Sprint 2 carryover): 1 (#71)
- Sprint 2 carryover total: 5 original sprint cards moved to Sprint 2 (#57, #58, #59, #68, #71; #72 remains ongoing).
- #93: Closed in GitHub and outside the filtered Sprint 1 board.
- Aborted: 2 (#68, #70)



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

- #91 – Monorepo layout, frontend shell and TypeScript/test runner.
- #97 – Machine 4 infrastructure.
- #98 – Room Service.
- #105 – Account Service directory and shard schemas.
- #100 – Shared Kafka messaging library.
- #74 – Sharded Booking schema and ShardRouter.
- #87 – Bookings list page with status tabs.
- #81 and #89 – Rating and Discount service schemas and related repository restructuring.
- #102 and #107 – Discount packages and room policies.
- #103 and #131 – Rooms page.
- #117, #123 and #125 – Promotions page.
- #115 – Registration, activation and sign-in pages (shared controls).
- #76 – Sprint stand-up/review documentation work merged into its feature base.
- Contract #4 – PP API contract alignment.



### PRs still open at review

.
- #181 – PMS and Event service schemas (M2-17), reviewer Khoa.
- #99 – Sprint 1 review and retrospective evidence, related to M2-21.
- #120 – Local registration and activation email (M2-07), reviewer Minh.
- #113 – Shared httpClient with session refresh (M2-09), reviewer Phuc
- #184 – Follow-up work for shared Kafka messaging and Booking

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

- Review completed by: Dang Cuu Dang Khoa (20/12/2026), 
- Retrospective completed by: Tran Kiem Phuc (24/12/2026)
- Board and this record match: [x] Yes *(pending final stand-up confirmation)*
- Link to this record posted on the sprint issue: [ ] Yes
