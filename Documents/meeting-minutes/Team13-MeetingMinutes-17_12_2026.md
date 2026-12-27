# Team Deployment and Kafka Discussion – Week 8

| Field | Value |
|---|---|
| **Week** | 8 |
| **Date** | 17 Dec 2026 |
| **Meeting topic** | Team Deployment and Kafka Discussion |
| **Place** | Online |

## Attendees

| Student ID | Name | Attendance |
|---|---|---|
| S3988776 | Tran Quang Minh | Present |
| S3979159 | Dang Cuu Dang Khoa | Present |
| S3975128 | Nguyen Minh Quan | Present |
| S3927187 | Tran Kiem Phuc | Present |
| S3979034 | Khuu Thien Quang | Present |

## Agenda Details

Set up Kafka config, connect to the Squad Tailscale server, and deliberate on using Azure versus self-hosting for the 3-member deployment setup (Khoa, Phuc, Quan).

## Stand-up Updates

### What you did?

- **Khoa, Phuc, Quan:** Deliberated on whether to adopt Azure cloud services or self-host the deployment infrastructure.
- Agreed on the machine allocation layout across 4 machines (3 self-hosted + 1 shared from the other team).
- Config Kafka according to the agreed contract

### What are you doing?

- **Khoa, Phuc, Quan:** Configuring Kafka and connecting via Tailscale to the Squad Tailscale server.
- Setting up the self-hosted deployment topology:
  - **DEP-U02:** Use Machines 1 and 2 for the team's backend microservices (databases and/or caches may optionally be hosted on those backend machines).
  - **DEP-U03:** Use Machine 3 for the team's frontend, separately from its backend machines.
  - **DEP-U04:** Use Machine 4 (shared from the other team) for Kafka, the API Gateway, and Service Registry (Eureka).

### What is blocking you from completing the tasks?

- Coordinating shared Machine 4 access and readiness with the other team.

## Carryover and remaining decisions

- **Decision – Self-hosting over Azure:** The team decided not to adopt Azure cloud services and will self-host instead across 3 dedicated machines (2 backend, 1 frontend), plus Machine 4 shared from the other team.
- **Deployment rules confirmed:**
  - **DEP-U02:** Machines 1 and 2 host backend microservices (with optional databases/caches).
  - **DEP-U03:** Machine 3 hosts the frontend separately from the backend machines.
  - **DEP-U04:** Machine 4 (shared) hosts Kafka, the API Gateway, and Service Registry.