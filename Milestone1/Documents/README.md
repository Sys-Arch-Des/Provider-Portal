# Milestone 1 · Provider Portal · Squad 7 · Team 13

Submission: 4 Dec 2026, 18:00. Everything required by M1-D01, M1-D02 and ARCH-D01 to ARCH-D03 is in this folder. The partner subsystem is the Customer Portal (Team 14).

- `Documents/` — the design report, Project Charter, API contracts, teamwork contributions and meeting minutes.
- `Diagrams/` — every diagram, grouped by C4 level. Each group has a `drawio/` folder (sources) and a `png/` folder (exports). Files are named `<Subject><Kind><Side>`.

## Required diagram set (§2.1)

| Requirement | File |
|---|---|
| Data model (M1-D01, M1-P01) | `Diagrams/01-DataModel/png/ProviderPortalDataModel.png` |
| Backend container diagram (ARCH-D01) | `Diagrams/03-Containers/png/ProviderPortalContainerBackend.png` |
| Frontend container diagram (ARCH-D01) | `Diagrams/03-Containers/png/ProviderPortalContainerFrontend.png` |
| Backend component 1 (ARCH-D02): Booking Service, talks to the Customer Portal and through it the payment sandbox | `Diagrams/04-BackendComponents/png/BookingComponentBackend.png` |
| Backend component 2 (ARCH-D02): Provider Identity (Account Service), talks to the Customer Portal and Google SSO | `Diagrams/04-BackendComponents/png/ProviderIdentityComponentBackend.png` |
| Frontend component 1 (ARCH-D03, headless): business component | `Diagrams/05-FrontendComponents/png/ProviderAccessComponentFrontend.png` |
| Frontend component 2 (ARCH-D03, headless): its headless component | `Diagrams/05-FrontendComponents/png/HeadlessAuthFormComponentFrontend.png` |

The matching `.drawio` source of each file is in the `drawio/` folder next to its `png/` folder.

## All diagrams

| Folder | Contents |
|---|---|
| `01-DataModel` | Full Provider Portal data model, data-ownership service map, and the Booking, Rating/Discount, Profile and Room data models |
| `02-SystemContext` | System context (C4 Level 1) |
| `03-Containers` | Backend and frontend container diagrams (C4 Level 2) |
| `04-BackendComponents` | Shared service pattern, and the Identity, Room, Search, Booking, Rating, Discount, PMS and Event components (C4 Level 3) |
| `05-FrontendComponents` | Provider Access, Headless Auth Form, Room, Search, Booking, Rating/Discount and PMS/Event components |
| `06-Workflows` | Booking workflow traced through the containers |
| `07-SourceFiles` | `ProviderPortalAllDiagrams.drawio` (every squad diagram in one file), `PmsEventAllDiagrams.drawio` (source of the PMS and Event diagrams, which have PNG exports only) and the dense Search/Booking backend container view |

## Documents

| Requirement | File |
|---|---|
| Design report (M1-D01) | `DesignReport.docx` — final version 1.0, with full-size diagrams in Appendix A |
| Project Charter (M1-D02, TW-E04) | `ProjectCharter.docx` |
| API contract (M1-D02) | `API Contract provider portal.md` (PP v0.5.1) and the partner's `API Contract customer portal.md` (CP v0.5); joint approval pending (requests R1–R9) |
| Contribution declaration (TW-E01) | `TeamworkContributions.xlsx` |
| Meeting and stand-up minutes (TW-S04) | `MeetingMinutes/` — 23/11, 26/11, 01/12 and 04/12/2026 |
| GitHub task records and retrospective | Project board `github.com/orgs/Sys-Arch-Des/projects/2` (tasks, Documentation and Retrospective columns) |
