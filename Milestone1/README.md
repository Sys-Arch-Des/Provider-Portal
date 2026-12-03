# Milestone 1 · Provider Portal (Squad 7)

Submission: 4 Dec 2026, 18:00. Everything required by M1-D01, M1-D02 and ARCH-D01 to ARCH-D03 is collected here. Diagram files are named `<Subject><Kind><Side>` in CamelCase; each has a `.drawio` source (one tab) and a `.png` export.

## Diagrams (exact set required by §2.1)

| Requirement | File | Owner |
|---|---|---|
| Data model (M1-D01, M1-P01) | `Diagrams/ProviderPortalDataModel` | Squad (merged) |
| Backend container diagram (ARCH-D01) | `Diagrams/ProviderPortalContainerBackend` | Squad (merged) |
| Frontend container diagram (ARCH-D01) | `Diagrams/ProviderPortalContainerFrontend` | Squad (merged) |
| Backend component 1 (ARCH-D02): Booking Service, talks to CP and the payment sandbox | `Diagrams/BookingComponentBackend` | Dang Cuu Dang Khoa |
| Backend component 2 (ARCH-D02): Provider Identity (Account Service), talks to CP and Google SSO | `Diagrams/ProviderIdentityComponentBackend` | Khuu Thien Quang |
| Frontend component 1 (ARCH-D03, headless): business component | `Diagrams/ProviderAccessComponentFrontend` | Khuu Thien Quang |
| Frontend component 2 (ARCH-D03, headless): its headless component | `Diagrams/HeadlessAuthFormComponentFrontend` | Khuu Thien Quang |

The container diagrams and the data model are single-tab copies of `Documents/diagrams/merged/merged.drawio`. The Booking component comes from `Documents/search-and-booking/diagrams/backend/dense/backend-dense.drawio`. The Identity and frontend component diagrams come from the `KhuuThienQuang` branch (`Documents/registration-login/diagrams/`).

## Documents

| Requirement | File | Status |
|---|---|---|
| Design report (M1-D01) | `DesignReport.docx` | Local copy of 04/12 00:38; the OneDrive copy is the master. Placeholders remain for C4 L1, frontend containers (§3.2), Room, PMS and Event components, and the rooms and PMS/events frontend components |
| Project Charter (M1-D02, TW-E04) | `ProjectCharter.docx` | Filled; team agreement and submission still to do. It says Team 14 for PP, while the contracts say Team 13 |
| API contract (M1-D02) | `ApiContractProviderPortal.md` | PP v0.5, aligned with CP v0.5; joint approval with CP pending (requests R1–R9) |
| Meeting / stand-up minutes (TW-S04) | `MeetingMinutes/` | 23/11, 26/11, 01/12 |

## Still missing

- [ ] Presentation slides with feature traces and the six quality attributes (S17, M1-P02, M1-P03)
- [ ] Contribution declaration with GitHub proof (S22, TW-E01)
- [ ] Sprint review and retrospective record (S19, TW-S05); the week 5 retrospective is issue #44 on the board
- [ ] Stand-up minutes in did / do / blocks format for every member, at least 2 per week (S5, S20)
- [ ] CP team approval of the API contract (S16)
