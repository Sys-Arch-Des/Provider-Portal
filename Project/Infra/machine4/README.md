# PP Eureka and Gateway on Machine 4

Draft Compose file for the two Provider Portal platform services on Team 14's Machine 4 (the Kafka VM, reachable only on the squad tailnet). Ports follow `deploy/machine4/team13.md` in Customer-Portal: **Gateway 8081**, **Eureka 8762**.

| File | Use |
|---|---|
| `pp-compose.yml` | The two services, as their own Compose project `pp-machine4`. Pulls the images by tag |
| `pp-compose.build.yml` | Local test only: builds the images from source instead |
| `.env.example` | The variables to set; copy to `.env` (git-ignored) |

## Run it

```bash
cd Project/Infra
cp machine4/.env.example machine4/.env      # fill in: tailnet IP, image tag, PP Eureka login
docker compose -f machine4/pp-compose.yml --env-file machine4/.env up -d
```

Local test on one machine (no registry needed): set `MACHINE4_TAILNET_IP=127.0.0.1`, `PP_IMAGE_PREFIX=pp-machine4-test`, `PP_IMAGE_TAG=local`, then add `-f machine4/pp-compose.build.yml` and `--build`.

## Security

- Both ports are published on the VM's **Tailscale address** (`tailscale ip -4`) only, never on `0.0.0.0`. Compose refuses to start without that address.
- The Eureka login (`PP_EUREKA_USERNAME`, `PP_EUREKA_PASSWORD`) comes from `.env` on the VM, with owner-only permissions (`chmod 600`). It is never in this file, an image or Git. Use letters and digits only (it travels inside a URL); `openssl rand -hex 32` makes a good password. `docker compose config` prints the login in full, so do not paste its output anywhere.
- Each container is limited to **512 MB** (1 GB together). Machine 4 has 4 GB shared with Kafka, Caddy, Redis and CP's own services, and a JVM sizes its heap from the container limit, not from the host.
- Run a pinned image tag (a commit SHA), never `latest`.
- The `dev` Spring profile (which trusts a fixed `X-Provider-Id`) is not set here and must stay off.

## Needs from Machine 4

- Our ports bind to the Tailscale address, which does not exist yet when Docker restarts containers at boot. Team 14 set `net.ipv4.ip_nonlocal_bind=1` for Kafka for the same reason (see their README). If that setting is rolled back, both containers fail to start in the morning. Not tested here.
- Services on the other VMs register with `EUREKA_URL=http://<user>:<password>@machine4:8762/eureka` (the login the same as in `.env`).

## What was checked

On one machine with Docker (images built from source, test login): Eureka answers 401 without a login or with a wrong password and 200 with the right one; the Gateway registers itself; with no service registered the Gateway answers 503 `TEMPORARILY_UNAVAILABLE` with `Retry-After`; both ports listen on the given address only; the login does not appear in either container's logs.

## Not done yet

- **No image is published.** Nothing builds `discovery` and `gateway` into `ghcr.io` yet, so Machine 4 cannot pull them. Until a workflow does, build the images for the VM's CPU: Machine 4 is x86-64, so from an Apple-silicon Mac use `docker build --platform linux/amd64 -f infrastructure/<service>/Dockerfile` from `Project/Backend` (a Mac-built image fails there with `exec format error`). Building on the VM itself runs Maven on the same 4 GB host. A new ghcr package may be private even in a public repo; then the VM needs `docker login ghcr.io` with a read token. The path `ghcr.io/sys-arch-des/provider-portal` is a placeholder until a workflow publishes it.
- **Not run on Machine 4.** The real change is a PR to Customer-Portal `deploy/machine4/` (issue #52), which Team 14's operator has to agree on; this file is the draft for it. Team 14's own CP Gateway (8080) and CP Eureka (8761) are planned in their M2-47 and edit the same VM.
- **Services on the Azure VMs.** Each service registers in this Eureka with the address it announces. On the Azure VMs that must be the VM's tailnet address, not a container address, or the Gateway cannot reach it. Set with the instance IP/hostname settings of each service in the M2-26 compose files.
- **Kafka is not used** by these two services; the `pp` Kafka login is needed only by the services that publish or consume.
