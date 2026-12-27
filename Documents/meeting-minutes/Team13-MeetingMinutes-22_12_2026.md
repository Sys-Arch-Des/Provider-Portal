# Team Bi-weekly Meeting – Week 9

| Field | Value |
|---|---|
| **Week** | 9 |
| **Date** | 22 Dec 2026 |
| **Meeting topic** | Team weekly Meeting |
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
- Confirming the end of Azure hosting
- Confirming the end of the PMS feature
- Sprint 2 progress (21–27 Dec)
## Decisions
- **Azure is stopped (confirmed).** Provider Portal will run on the team's own three Macs. The Azure tasks #93 and #104 are closed.
- **PMS is stopped (confirmed).** This covers the PMS feature (2.9) and the shared PMS with Squad 1. Tran Kiem Phuc continues with Regional events (2.10)
## What you did?
 **Dang Cuu Dang Khoa:** Finished PP-08 (quote and ten-minute hold) with membership, discount and Kafka (M2-37a to c, M2-47a to c)
- **Tran Quang Minh:** Finished the Profile page against Figma, with Password and sign-in (#136, PR #192)
- **Khuu Thien Quang:** Merged the shared HTTP client (M2-09) and local registration with the activation email (M2-07)
- **Nguyen Minh Quan:** Finished rating statistics, reviews, and retries and cache (M2-38a to c), the rating summary and review list APIs (M2-51a, b), and the discount room ownership check (#106)
- **Tran Kiem Phuc:** Wrote the first version of the Event database schema (Event part of M2-17)

## What are you doing?
- **Dang Cuu Dang Khoa:** PP-04 order and payment checks (M2-45a, PR #210 in review), then creating the booking (M2-45b) and sending its result to the Customer Portal (M2-45c)
- **Tran Quang Minh:** Profile API and profile edits (M2-28a, b, in review), and connecting the Profile page to the Account Service (#137)
- **Khuu Thien Quang:** Register and sign-in pages (M2-08), and credential lookup, lockout and session tokens (M2-32a to c), all in review
- **Nguyen Minh Quan:** Next is the Reviews page (M2-39a, b and M2-51c, d)
- **Tran Kiem Phuc:** Finishing the Event schema, then the event list (M2-42a), the event adapter for Search (M2-44b) and sprint records (M2-43)


## What is blocking you from completing the tasks?

- **Dang Cuu Dang Khoa:** M2-45b waits for the review of PR #210. The live PP-08 test waits for the Customer Portal's membership reply (Sys-Arch-Des/Customer-Portal#59)
- **Tran Quang Minh:** Changes requested on PR #204
- **Khuu Thien Quang:** Changes requested on PR #190. PR #207 waits for PR #193 to merge
- **Nguyen Minh Quan:** None
- **Tran Kiem Phuc:** The PMS pull requests #132 and #181 are still open and need closing
