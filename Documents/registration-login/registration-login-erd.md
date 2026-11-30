# Provider registration and login ERD

**Milestone 1 · Provider Portal §§2.1–2.2**

[Read the Milestone 1 report](./milestone-1-report.md) for the registration and login walkthrough, validation rules, and planned demonstrations.

![Final Provider Portal ERD excerpt showing registration, shared Identity data, and login and sessions, with Profile in its own database.](./registration-login-final.png)

[Open the full-size excerpt](./registration-login-final.png) · [Editable full ERD (.drawio)](./pp-erd-full.drawio)

- **Registration** tracks the signup attempt, activation link, and delivery records.
- **Shared Provider Identity** stores the account, its saved shard, and the directory linking sign-in identifiers to the permanent account ID.
- **Login and sessions** shows failed-login records, application sessions, and separate Redis stores for routing and revocation.
- **Profile** uses the same provider ID and owns the public profile and logo in a separate database.

Solid lines show enforced foreign keys. Dashed lines show references by ID. The marks at each end show how many records can be related.

[Provider Portal SRS v1.3](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) · [Partner API contract](../api-contract.md)
