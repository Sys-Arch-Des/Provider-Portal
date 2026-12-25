# Team Bi-weekly Meeting – Week 8

 Field | Value |
|---|---|
| **Week** | 8 |
| **Date** | 20 Dec 2026 |
| **Meeting topic** | Team Sprint Retrospective and Review |
| **Place** | Online |

## Attendees

| Student ID | Name | Attendance |
|---|---|---|
| S3988776 | Tran Quang Minh | [x] |
| S3979159 | Dang Cuu Dang Khoa | [x] |
| S3975128 | Nguyen Minh Quan | [x] |
| S3927187 | Tran Kiem Phuc | [x] |
| S3979034 | Khuu Thien Quang | [x] |

## Agenda Details

Sprint 1 closeout and handover: review completed work, current PR/staging status, Sprint 2 carryover, and remaining PMS and retrospective decisions.

## Stand-up Updates

### What you did?

- **Minh:** Monorepo layout and PP Git templates (#51), frontend shell and Style E layout (#53), TypeScript and test runner (#75), Room Service (#54), Rooms page (#55).
- **Khoa:** Run Machine 4 with Kafka, Eureka and API Gateway (#52), tech stack agreement (#77), backend/frontend CI checks and branch protection (#73).
- **Quang:** Account Service directory and shard schemas (#56), including Compose evidence accepted.
- **Quan:** Rating and Discount service schemas (#65), Discount packages and room policies (#66), Promotions page (#67).
- **Phuc:** Some shared service and PMS-related work remains in progress; Sprint 1 stand-up and retrospective tracking (#72).

### What are you doing?

- **Minh:** Supporting review of Khoa's work, including the shared httpClient and booking-related tasks.
- **Khoa:** Reviewing Quang's registration and httpClient PRs, PMS/Event schema work, and PP-07a receiver work.
- **Quang:** M2-07 registration and activation email (#57), M2-09 shared httpClient with session refresh (#59), both awaiting review in Sprint 2. M2-08 registration and sign-in pages (#58) also carries into Sprint 2.
- **Quan:** Continuing review responsibilities for the Promotions and Discount-related work.
- **Phuc:** M2-17 PMS/Event schemas (#68), M2-18 PMS subscription status API (#69), M2-19 Partner sharing page and PMS status card (#70), and M2-21 sprint documentation (#72).

### What is blocking you from completing the tasks?

- **Team 13:**
  - Review queue: #57 and #59 need fresh reviewer approvals after their CI-passing updates; reviewers are expected to review within one working day.
  - Staging/deployment evidence still needs confirmation on the linked tasks; M2-10 (#60) and M2-12 (#62) have follow-up PR #184 open.
  - PMS work is split across #68, #69 and #70. Confirm the disposition and acceptance criteria for the two PMS deliverables; #132 has changes requested.

## Carryover and remaining decisions


- M2-07 · Implement local registration and the activation email #57 and M2-09 · Build the shared httpClient with session refresh #59 moved to Sprint 2 Review. Their updated PRs include the Eureka fix and both CI jobs passed. Fresh approvals and staging verification remain.
- M2-08 · Build the register, activation and sign-in pages #58 moved to Sprint 2 In Progress. Shared controls shipped in Sprint 1. Registration and activation pages, the sign-in layout and browser verification remain.
- M2-17 · Create the PMS and Event service schemas #68 moved to Sprint 2 In Progress for PMS and Event schema verification. M2-20 · Receive and store PP-07a event suggestion requests #71 moved to Sprint 2 Sprint Backlog for the PP-07a receiver and Kafka verification.
- M2-18 · Implement the PMS subscription status API #69, M2-19 · Build the Partner sharing page and the PMS status card #70 and M2-21 · Record Sprint 1 stand-ups, review and retrospective #72 are still In Progress in Sprint 1. Confirm the disposition of the two PMS deliverables and attach the final sprint evidence to M2-21 · Record Sprint 1 stand-ups, review and retrospective #72.
- Account migrations M2-06 · Create the Account Service directory and shard schemas #56 moved to Done after this snapshot. Khoa accepted the Compose evidence. Shared Machine 4 readiness is tracked in M2-48a · Machine 4 readiness #150. The boards and the latest staging CI are linked from the relevant issues.
