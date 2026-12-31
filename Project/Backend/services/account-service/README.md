# Account Service

Account Service uses one PostgreSQL directory and two shards. It runs Flyway against the three explicit connections at startup. The directory receives the VN to shard 1 and US to shard 2 mappings, the same country pair as Room Service. Shard 1 is the default.

## Account schema

```mermaid
erDiagram
    REGISTRATION_ATTEMPT ||--o| ACCOUNT_PLACEMENT : reserves
    ACCOUNT_PLACEMENT ||--o{ LOGIN_DIRECTORY_ENTRY : owns
    ACCOUNT_PLACEMENT ||..|| PROVIDER_ACCOUNT : "routes by account ID"
    LOGIN_DIRECTORY_ENTRY {
        text identifier_type PK
        text identifier_value PK
        uuid account_id FK
    }
    PROVIDER_ACCOUNT {
        uuid account_id PK
        text email
        text phone "canonical international number"
        timestamptz created_at
        timestamptz updated_at
        timestamptz activated_at "nullable"
    }
```

The directory enforces global uniqueness and lowercase email identifiers via `login_directory_entry`. The shard stores one complete international phone number. Country of residence determines the account shard and is independent of the phone calling code and Room Service's property-country mapping.

`created_at` and `updated_at` are set by the shard. `activated_at` is recorded with the first activation and preserved on later writes. When upgrading older local shards, the migration uses the migration time for the previously untracked creation and update times. A historical activation time remains unknown until an activation is recorded. A cancelled registration outcome retains the reserved account ID even when no account row exists.

Each shard runs the shared `pp-messaging` migration for `outbox_event` and `inbox_message`. The upgrade removes the empty placeholder outbox from the original Account Service schema. A populated placeholder stops the upgrade and retains its rows for reconciliation.

## Docker Compose

Set `ACCOUNT_DB_USER` and `ACCOUNT_DB_PASSWORD` in `Project/Infra/.env` alongside the shared PostgreSQL settings. Compose and the bootstrap require the account password. Use a distinct, dedicated login for Account Service. The database bootstrap provisions `account_directory`, `account_shard_1`, and `account_shard_2` on a fresh volume.

For an existing development volume, run the additive bootstrap after Compose picks up the environment values. Run these commands from `Project/Infra`.

```sh
docker compose up -d --wait postgres
docker compose exec -T postgres /docker-entrypoint-initdb.d/02-account-databases.sh
docker compose up --build -d account-service
```

Use the configured role's existing password when rerunning the bootstrap. Account Service can also connect to independently hosted databases through the `ACCOUNT_DATABASE_DIRECTORY_*`, `ACCOUNT_DATABASE_SHARD1_*`, and `ACCOUNT_DATABASE_SHARD2_*` variables. Each target takes `URL`, `USERNAME`, and `PASSWORD`.

## Local registration and activation

Set `ACCOUNT_REGISTRATION_KEY` in `Project/Infra/.env` to a stable random key generated with `openssl rand -base64 32`. The service uses it to authenticate retries and encrypt activation tokens awaiting delivery. From `Project/Infra`, run `docker compose up -d --build --wait gateway account-service`. MailHog catches SMTP on port 1025 inside Compose and shows the inbox at `http://localhost:8025`. Activation links open the web portal's `/activate` page, by default on the Vite dev server (`http://localhost:5173`). Start it with `VITE_USE_MOCK_API=false npm run dev` in `Project/Frontend`. Set `ACCOUNT_ACTIVATION_BASE_URL` to the portal's public HTTPS address when using a different environment.

Send requests to the Gateway.

| Request | Body and headers | Result |
| --- | --- | --- |
| `POST /api/account/register` | JSON with `companyName`, `address`, `countryOfResidence` (ISO alpha-2), `email`, `phone` (with `+` and calling code), `password`, and `confirmPassword`. Set `Idempotency-Key` to a random UUID v4 and reuse it for retries of the same form. | `202` with `accountId` and `status`. The account initially has status `PENDING_ACTIVATION`. |
| `POST /api/account/activate` | JSON with `accountId`, `version`, and `token` from the email link. For manual testing, open the link from MailHog and select **Turn on account**. | `200` with status `ACTIVE` or `ALREADY_ACTIVE`. An expired link returns `410`. The page offers a new link when the link has expired. `GET /api/account/activate` still serves a plain HTML page for links sent before the portal had its own. |
| `POST /api/account/resend-activation` | JSON with `accountId` and either the original `registrationKey` or the email's `version` and `token`. Send a new UUID v4 `Idempotency-Key` for each resend and keep it on retries. | `202` with `status` and `sendId`. A still-valid link can be sent again. An expired link is replaced. New resends within one minute return `429`. |

Validation returns `400` with `{ "error": { "code", "message", "retryable", "fieldErrors": [{ "field", "message" }] } }`. An email or phone already claimed in the directory returns `409` with the field in conflict.

The directory commits the identifier reservations and shard placement first. The shard commits the pending account, the registration outcome, and the queued email together. A retry can finish the same placement if a write is interrupted. Every minute a recovery task checks reservations at least 15 minutes old. A committed shard account completes its directory placement. A cancellation recorded on the shard releases the email and phone and fences delayed creates. If a shard is unreachable, its reservations remain in place for a later run. A retry of a cancelled attempt returns `409 REGISTRATION_ATTEMPT_EXPIRED`. Use a new key to start again.

The email is sent with no database transaction open, so a slow mail server does not use up the connections of a shard. While one request sends an email, `activation_send.sending_until` keeps the others from sending it too: the same request again waits up to 5 seconds for the result, then gets a retryable `503`. The claim ends after one minute if its sender stops.

If SMTP fails, the API returns a retryable `503`. Retrying the same request reuses the queued challenge. The recovery task also processes pending initial emails for placed accounts while the link remains valid, up to three total send attempts. An ambiguous SMTP result can deliver the same link twice. The link requires confirmation, expires after 24 hours, and activates the account once.

### Real email

MailHog keeps every email on the machine. To send real email through a provider that asks for a sign-in, set these in `Project/Infra/.env` on that machine, then run `docker compose up -d account-service` from `Project/Infra`. The password is a secret: keep it only in `.env`, which Git ignores.

| Setting | Value | Example for Resend |
| --- | --- | --- |
| `ACCOUNT_SMTP_HOST` | The provider's SMTP server | `smtp.resend.com` |
| `ACCOUNT_SMTP_PORT` | A STARTTLS port. Port 465 (encrypted from the first byte) does not work. | `587`, or `2587` where the host blocks 587 |
| `ACCOUNT_SMTP_USERNAME` | The SMTP user name | `resend` |
| `ACCOUNT_SMTP_PASSWORD` | The SMTP password | The Resend API key |
| `ACCOUNT_SMTP_STARTTLS` | `true`. Nothing is sent, the password included, unless the connection is encrypted first. The service does not start with a user name or password and any other value here. | `true` |
| `ACCOUNT_MAIL_FROM` | A sender address on a domain that the provider has verified | |
| `ACCOUNT_ACTIVATION_BASE_URL` | The web portal's public HTTPS address. With the default, the link in the email opens `localhost`. | |

From then on every registration emails a real person, so register only addresses you own when testing. If the email does not arrive, look in the `account-service` log for `Activation email for account ... was not sent`. `MailAuthenticationException` means that the user name or password was refused. `MailSendException` means that the server could not be reached, the encryption failed, or the server refused the sender or recipient. The root cause after it tells these apart, for example `ConnectException` or `SocketTimeoutException` for a blocked port and `SMTPSendFailedException` when the server answered but refused the email.

## Profile, logo and countries (M2-28a, M2-28b, M2-28c, M2-28d)

Send requests to the Gateway. The account comes from the `X-Provider-Id` header that the Gateway sets from the access token. For local development it can be `DEV_PROVIDER_ID` instead, which needs both the `dev` profile and `DEV_IDENTITY_ENABLED=true`. The service never reads it from the path or body. The one exception is the public logo image, which listings load with a plain `<img>`.

| Request | Result |
| --- | --- |
| `GET /api/v1/providers/me/profile` | `200` with `accountId`, `version`, `authType`, `ssoProvider`, `email`, `companyName`, `phoneCountryCode`, `phoneNumber`, `countryOfResidence`, `addressLine`, `city`, `category`, `displayName`, `logo` (`{ url, width, height, sizeBytes }`) and `editableFields`, read from the shard the directory names. Registration does not collect `city`, `category` or `logo`, so they are `null` until the provider sets them; `displayName` falls back to `companyName`. No or malformed header: `401 UNAUTHENTICATED`. Unknown, not yet active or moved-away account: `404 PROFILE_NOT_FOUND`. Database down: retryable `503 TEMPORARILY_UNAVAILABLE`. |
| `PATCH /api/v1/providers/me/profile` | Edits any of `companyName`, `phoneCountryCode` + `phoneNumber` (sent together), `countryOfResidence`, `addressLine`, `city`, `category`. Send `If-Match` with the `version` from GET and an `Idempotency-Key` UUID, and keep the key on retries. `200` with the saved profile and the next `version`. A repeat with the same key and body returns the first response without saving again; a different body under that key is `409 IDEMPOTENCY_CONFLICT`. Other errors: no `If-Match` `428 VERSION_REQUIRED`; stale version `409 VERSION_CONFLICT`; invalid value `400 VALIDATION_ERROR` with `fieldErrors`; a read-only field such as `email` `403 FIELD_NOT_EDITABLE`; a phone held by another account `409 PHONE_ALREADY_USED`; account being moved `423 ACCOUNT_MIGRATING` (retryable); a failed move `503 TEMPORARILY_UNAVAILABLE` (retryable) with the account unchanged. A country served by another shard moves the account there before the `200` (see below). |
| `PUT /api/v1/providers/me/logo` | Multipart, field `file`: a JPEG, PNG or WebP up to 5 MB. `200` with `{ url, width, height, sizeBytes }` of the stored logo, which `GET .../profile` then returns as `logo`. The profile `version` does not change. Errors: no file or a multipart body that can't be read `400 VALIDATION_ERROR`; over 5 MB `413 IMAGE_TOO_LARGE` (also over the 6 MB multipart limit); not a JPEG, PNG or WebP by its content `415 UNSUPPORTED_IMAGE_TYPE`; damaged, over 50 megapixels, a JPEG with more than 20 scans or more than 1,000 `APP1`/`APP2` metadata segments, or an animated WebP `422 IMAGE_UNREADABLE`; account being moved `423 ACCOUNT_MIGRATING`; busy or database down `503 TEMPORARILY_UNAVAILABLE` (both retryable). Every refusal or failure keeps the current logo. |
| `GET /api/v1/providers/{accountId}/logo/{logoId}.webp` | The stored WebP, `image/webp`, cached for a year (`public, immutable`): each upload gets a new ID. No sign-in needed. An unknown or replaced logo is `404`. |
| `GET /api/v1/reference/countries` | `200` with `[{ "code", "name", "dialCode" }]` from the directory's country table, sorted by name. No sign-in needed. Cached for one hour. |

A repeated `Idempotency-Key` is answered from the stored response before the directory is touched, so a repeat never reserves, frees or restores a phone number. A new phone number of a password account is reserved in the directory before the shard saves it, so two accounts can never claim it. After the shard step, the reservation replaces the old number for phone sign-in only if the shard now holds the reserved number; otherwise it is released. If a request stops in between, a task that runs every minute finishes reservations older than five minutes when the shard holds the number, and releases them when it does not. The account row stays locked from that check until the directory is updated, so no other change can come between the two. While a move is taking the account to another shard, the reservation stays for a later run. A retry with the same key renews the reservation, so neither the first request nor the task can release it under the retry.

**Logo upload (M2-28d).** `LogoImages` checks the type by the file's first bytes, not its name or the type the browser sent. It refuses an image over 50 megapixels, a JPEG with more than 20 scans (a crafted progressive JPEG can repeat a tiny scan and keep the decoder busy for minutes; every scan header in the file is counted, wherever it is, because the decoder reads on past segments that a walk by their lengths would trust), a JPEG with more than 1,000 `APP1` or `APP2` segments (the decoder's time grows with the square of their number, and an empty one is 4 bytes) and an animated WebP before decoding them, turns a JPEG upright from its EXIF orientation, and draws the image again, so no EXIF, GPS or ICC data is kept. The result is a lossy WebP (quality 0.85) that fits in 256 x 256: a wide or tall logo keeps its proportions and transparency, is never cropped, and a smaller one is not enlarged. Images are decoded already shrunk to about four times that size, so thin lines stay whole, and at most two uploads are processed at once; the next waits 3 seconds and then gets the retryable `503`. The WebP is stored on the account's shard in `provider_logo`, one row per account. The new row, the removal of the old one and `provider_account.logo` are saved in one transaction, so a failed upload keeps the current logo. The processing is adapted from room-service's `ImageProcessor`, which stores room photos in MinIO instead.

**Country transfer (M2-28c).** When `countryOfResidence` maps to another shard, the PATCH moves the whole account there and then returns the saved profile. Every row with the account's ID is copied: the account (with `blocked_until`), its logo, activation links and sends, resends, sessions, failed sign-ins, the registration outcome and stored edits. The steps are recorded in `account_move` in the directory:

1. `REQUESTED`: only one unfinished move per account; another request gets `423 ACCOUNT_MIGRATING`.
2. `FENCED`: the source guard stops edits, sign-in, refresh and logout, and the rows are read in the same transaction. Reads of the profile and the session check keep working, so the Gateway still lets an open session load every page. Sign-in with the correct password gets the same `401` as a wrong one, so a move does not reveal the account.
3. `COPIED`: the rows and the edit are saved on the destination behind a `STAGED` guard.
4. `SWITCHED`: `account_placement` names the destination, so email and phone sign-in and the profile go there. The provider ID and the login directory entries do not change. This is the commit point.
5. `CLEANED`: the saved email route is deleted, the destination serves the account, and the source keeps only a `MOVED` guard and drops the account's profile events it has not sent yet. Only then the destination publishes the profile for Search, so a waiting old event cannot follow the new one on Kafka. If the source is down, the account works on the destination at once and Search gets the new details when the source is back.

A failure before the switch deletes the staged copy (its guard becomes `RETIRED`) and serves the source again, unchanged, with any newly reserved phone released. A failure after the switch still returns `200`; only the clean-up is left, and the profile is read from the destination while its guard is still `STAGED`. The clean-up locks the account row before the guard on each shard, in the same order as an edit, and a refresh or logout locks the guard before its session, so none of them can deadlock. An edit or a logo upload that read the old shard just before the switch gets the retryable `423 ACCOUNT_MIGRATING`. Every minute, a task finishes a switched move, or rolls back an unswitched one, when its last step is more than a minute old. A new shard table with an `account_id` column must be added to `AccountMover.ACCOUNT_TABLES`; `AccountMoveTest` fails until it is.

## Profile events for Search (`pp.profile.events`, M2-67)

Search shows a provider's name, category and logo. The Account Service publishes them as `provider.profile.updated`, key `providerId`: `{ providerId, name, category, logoUrl, version }`. The event never has an email, phone number, address or password.

| When | Where |
|---|---|
| The account is activated, or created with Google | `AccountShard` |
| The profile is edited | `ProfileService` |
| A logo is uploaded | `ProfileLogos` |
| The account moved to another shard, after the switch | `AccountMover.finish`; a move that is undone publishes nothing |
| An active account was never published, such as one from before M2-67 | `ProviderProfileEvents.publishMissing`, every minute (`account.profile-events.publish-missing-interval`) |

- **Saved together:** `ProviderProfileEvents.publish` writes the event to the shard's `outbox_event` in the transaction of the change. If one cannot be saved, neither is. A relay per shard then sends it to Kafka, so an edit does not wait for Kafka and Kafka may be down.
- **`version`** is `provider_account.event_version`. It rises by one with every event and moves with the account, so Search can ignore repeated and older events also after a change of country. It is not the profile `version`, which a logo upload does not change. 0 means not published yet.
- **`logoUrl`** starts with `ACCOUNT_PUBLIC_BASE_URL`, the Gateway as customers' browsers reach it (default `http://localhost:8080`; Compose uses `GATEWAY_PORT`). Set it before the first start: a new value applies only to later events.
- **To repair a wrong `ACCOUNT_PUBLIC_BASE_URL`:** restart the Account Service with the right value. Events saved before the restart still have the wrong address, so wait until every shard has sent them (`SELECT count(*) FROM outbox_event WHERE topic = 'pp.profile.events' AND published_at IS NULL` gives 0) and Search has read them (the group `rs.pp.search.profile-events` has no lag). Then correct the stored addresses in the Search database of every country, with the wrong and the right value and no slash at the end:

  ```sql
  UPDATE search_provider_profile SET logo_url = replace(logo_url, 'http://wrong', 'https://right') WHERE logo_url LIKE 'http://wrong/%';
  UPDATE search_listing SET logo_url = replace(logo_url, 'http://wrong', 'https://right') WHERE logo_url LIKE 'http://wrong/%';
  ```

  Kafka keeps the wrong address until the provider's next event, so run this again if a Search database is filled again from the topic. Do not set `event_version` back to 0: Search ignores a version it already has.
- **An old event can still arrive second after a move** in two rare cases: the source is sending it at the moment it is dropped, or the source fails right after the switch and the provider edits the profile again before the clean-up. A running Search ignores it because of its version. A new Search group would read the old details until the provider's next event.

## Local verification

Run the module's tests from `Project/Backend` with Java 21 and Docker. The tests use disposable PostgreSQL 17 databases and exercise the service startup path.

```sh
./mvnw -B -pl services/account-service -am verify
```

`ProfileMoveRegressionTest` (M2-49b) checks a change of country of residence from the outside, over HTTP only. It plays the Gateway: it signs in, checks the token at `/api/v1/auth/session`, and calls the profile as the provider the session names. Each case runs for a same-shard move (VN to TH, a test-only country on shard 1) and a cross-shard move (VN to US). After the move it checks a fresh profile read that keeps every other field (display name and logo included), the same provider ID, email and phone sign-in, a session opened before the move, a wrong password, a repeated edit (made after the move, and made before it), a new phone and the next edit. `setUp` checks that TH and VN are on shard 1 and US on shard 2, so each move is the kind its name says. Sign-in uses the routing Redis of the suite's own container, so a stale route after a move fails the suite instead of falling back to the directory. It does not replace the live Gateway check.

`SignInAfterCountryMoveTest` (#293) checks which shard a sign-in reaches after a real cross-shard move, from VN to US and from US to VN. Email and phone sign-in run without a saved email route, and with the old route saved again after the move. The new session must be on the new shard and none on the old one, and an email sign-in must save the new route.

## Local credential lookup

Registration and the internal `CredentialLookup` service share email and phone validation and canonicalization. They strip surrounding whitespace, lowercase email with the root locale, and store the phone as its canonical E.164 number, so `+840914000001` registers and signs in as `+84914000001`. Both use the same configured shard registry and Spring Security PBKDF2 encoder. The encoder retains the stored hash format from #120.

`LoginRouteResolver` accepts a canonical identifier and returns one account ID and configured destination, or an empty result. The directory resolver requires a current identifier and placed account. `RedisLoginRouteResolver` wraps it for email. Phone always uses the directory.

**Email routing.** The shared cache Redis (`ACCOUNT_ROUTING_REDIS_*`) holds `pp:route:email:<email>` with the value `<accountId>|<destination>` for five minutes. A saved route skips the directory. When there is no usable route, the directory finds the account and the route is saved. An email without a placed account is not saved. A saved route only selects the shard, and the shard still checks the email and password. If Redis refuses connections, sign-in reads the directory at once. If Redis does not answer, a sign-in waits for it for about half a second. After any failure, sign-ins skip Redis for five seconds, and then one of them tries it again. The service stays healthy in all these cases.

A saved route can be up to five minutes old, so after a country transfer it could still name the previous shard. Two steps prevent that. The transfer deletes the route right after the switch, and the recovery task does so again when it finishes a transfer; a Redis failure is only logged. A sign-in that read the directory just before the switch can still save the old route afterwards, so when the chosen shard rejects an email sign-in, the directory is read once more. Only if it names a different route is that shard asked, and the new route is saved. Shards are never tried in turn.

The selected shard checks identifier ownership, the serving guard and active local account state. Each valid attempt that reaches a credential outcome makes one password comparison. Eligible accounts use their stored hash. Generic rejections use a dummy hash. A checked wrong password for an eligible account carries its internal route for the account-level lockout below.

A fenced account returns a generic rejection without attributing a password failure. This keeps account state out of the credential result. Storage errors propagate separately as availability failures. The account move and availability policies are tracked in [#153](https://github.com/Sys-Arch-Des/Provider-Portal/issues/153) and [#165](https://github.com/Sys-Arch-Des/Provider-Portal/issues/165). HTTP and session handling are described below. See [credential lookup #158](https://github.com/Sys-Arch-Des/Provider-Portal/issues/158) and [Redis email routing #164](https://github.com/Sys-Arch-Des/Provider-Portal/issues/164).

## Sign-in lockout

Five wrong passwords within 60 seconds block password sign-in for that account for five minutes. Failures through email and phone count together, because `failed_login` stores the account ID. Each decision locks the account row, so concurrent failures trigger one block. The fifth failure sets `blocked_until`. Attempts during the block are not counted and do not move its end, and the correct password is refused too. Sign-in works again when the five minutes end, and no manual step is needed. A successful sign-in does not clear earlier failures. Sessions that are already open keep working, so a stranger who guesses passwords cannot sign the provider out.

An unknown account, a wrong password, a blocked account and an account that cannot use password sign-in return the same `401 SIGN_IN_REJECTED` body and headers. The message always mentions the five-minute wait, so it does not reveal a block or whether the account exists. Response time still differs, because a checked wrong password also writes to the shard. In the review of #207, the median on local PostgreSQL was 26.2 ms for an unknown account, 27.5 ms for a pending one, 28.8 ms for a blocked one and 32.2 ms for a wrong password on an active one. Repeated requests can therefore show that an account is active or blocked. A database outage returns `503` and adds no failure.

## Sessions

| Request | Input | Result |
| --- | --- | --- |
| `POST /api/v1/auth/login` | JSON with `identifier` (email or international phone) and `password` | `200` with `tokenType`, `accessToken`, `accessExpiresAt`, `refreshToken` and `refreshExpiresAt` |
| `POST /api/v1/auth/refresh` | JSON with `refreshToken` | `200` with a new pair in the same format. The old refresh token and the old access token stop working. |
| `POST /api/v1/auth/logout` | JSON with `refreshToken` | `204`. Both tokens of the session stop working. A repeated logout also returns `204`. |
| `GET /api/v1/auth/session` | `Authorization: Bearer <accessToken>` | `200` with `accountId`, `role`, `sessionId` and `expiresAt` for a usable access token |

A missing, expired, altered or revoked token returns `401 INVALID_SESSION`. When a store cannot be checked, the result is a retryable `503 TEMPORARILY_UNAVAILABLE`. While the account is being moved between shards, `/session` keeps working, and `/refresh` and `/logout` return that `503`. Errors use the same envelope as registration.

**Tokens.** Both tokens are JWEs with `alg` `dir` and `enc` `A256GCM`. Access lasts 15 minutes, or until the refresh deadline if that is sooner. The refresh deadline is seven days after sign-in and does not move. The access token has the claims `iss`, `sub` (account ID), `role`, `sid`, `jti`, `iat` and `exp`. An account created with Google also has `idp_iss` and `idp_sub`, Google's issuer and user ID, before and after a refresh. `ACCOUNT_ACCESS_TOKEN_KEY` and `ACCOUNT_REFRESH_TOKEN_KEY` must be two different 32-byte Base64 keys. Whoever holds a key can also create tokens with it, so share only the access key, and only with a service that must read access tokens. There is one active key of each kind, so changing it ends all sessions.

**Rotation.** A refresh token works once. `app_session` stores only the SHA-256 hash of its ID. Using a rotated token again ends the whole session, because someone holds a copy. A client must therefore send one refresh at a time. If a refresh response is lost, the provider signs in again.

**Clean-up.** Every hour, `SessionCleanup` deletes sessions whose refresh deadline passed more than 30 days ago, and failed sign-ins older than 30 days. A session that was signed out keeps its refresh deadline, so it is deleted at the same time. The 30 days are only there to look into a problem.

**Revocation.** The dedicated Redis (`ACCOUNT_REVOCATION_REDIS_*`) holds `pp:revoked:session:<sid>` after logout or reuse, and `pp:revoked:access:<jti>` for an access token replaced by a refresh. Each marker expires with the access token it blocks. An access token is valid only if neither key exists, `app_session.revoked_at` is empty, and it was issued with the session's current refresh token. Both tokens of a pair have the same ID, and `app_session` holds its hash. So a replaced access token is refused also when Redis has lost its marker. Versions from before this rule (#308) issue pairs with two IDs, so stop every old copy before the first new one starts. A session that was open gets one `401`, and a refresh continues it.

- Logout saves `revoked_at` first and then writes the marker. If Redis fails, the response is `503`, the saved logout still applies, and a repeated logout writes the marker.
- Reuse of a rotated token saves `revoked_at` first too. The response is `401` even if Redis fails, because the saved revocation already ends the session.
- Refresh writes the marker before its database commit. If Redis fails, nothing changes and the same refresh token can be retried.

Redis calls time out after 300 ms, because a refresh waits for Redis while it holds a database connection.

Redis is not part of the service health check, so registration and activation keep working when it is down.

## Google sign-in

| Request | Input | Result |
| --- | --- | --- |
| `POST /api/v1/auth/google/start` | None | `200` with `authorizationUrl` and a cookie for this browser. The web app sends the browser to that address. |
| `GET /api/v1/auth/google/callback` | Google's `state` with `code` or `error`, and the cookie | `302` to `/sign-in/google` on the web app, with `#code=<code>` or `#error=<error code>` |
| `POST /api/v1/auth/google/session` | JSON with `code`, and the cookie | `200` with the same body as `/login`. For a new user, `202` with `registrationToken`, `email` and `expiresAt`. |
| `POST /api/v1/auth/google/registration` | JSON with `registrationToken`, `companyName`, `address`, `countryOfResidence` and `phone`, under the same rules as password registration. Any other field, such as `password` or `email`, is refused. | `200` with the same body as `/login`. The account is active at once. |

```mermaid
sequenceDiagram
    participant B as Browser (web app)
    participant A as Account Service
    participant G as Google
    B->>A: POST /google/start
    A-->>B: Google address, cookie
    B->>G: Sign in
    G-->>B: Redirect to /google/callback
    B->>A: Google's code, state, cookie
    A->>G: Exchange the code (server to server)
    G-->>A: ID token
    A-->>B: Redirect to /sign-in/google#code
    B->>A: POST /google/session with code, cookie
    alt The Google account has a provider account
        A-->>B: 200, access and refresh tokens
    else New user
        A-->>B: 202, registration token and verified email
        B->>A: POST /google/registration with the token and business details
        A-->>B: 200, access and refresh tokens
    end
```

| Error code | Meaning |
| --- | --- |
| `GOOGLE_SIGN_IN_CANCELLED` | The user cancelled at Google. |
| `GOOGLE_SIGN_IN_EXPIRED` | The attempt, code or registration token is too old, was already used, or belongs to another browser. Start again. |
| `GOOGLE_SIGN_IN_FAILED` | Google's ID token was refused, or a new user has no email that Google verified. |
| `GOOGLE_SIGN_IN_UNAVAILABLE` | Google sign-in is not set up, or Google cannot be reached. |
| `GOOGLE_EMAIL_IN_USE` | `409`: an account with this email already exists, with a password or another Google account. |
| `IDEMPOTENCY_CONFLICT` | `409` from `/registration`: other details for this registration are already being saved. Continue with Google again to finish with those. |

Errors use `401`, `409` or `503`, and `400` with `fieldErrors` for invalid details. After a `503` the same request can be sent again while its code or registration token is valid.

**Browser binding.** The cookie holds one random secret for ten minutes (`HttpOnly`, `SameSite=Lax`, and `Secure` when the callback uses HTTPS). The state, nonce and PKCE verifier are derived from it, so the service stores nothing until Google confirms the user. Starting again in another tab replaces the cookie, and only the latest attempt can finish.

**ID token.** It is accepted only with Google's RS256 signature, a Google issuer, our client ID as audience, the nonce of this attempt and an expiry that has not passed. As in the library's default, clocks may differ by up to 60 seconds.

**Account.** The account is found by issuer and subject in `sso_identity`. An account with the same email is never opened or linked.

**Registration.** When Google confirms a new user, the service opens a `registration_attempt` that holds only the verified email. The token for its form lasts 30 minutes, and only its hash is stored. Each new return from Google replaces the token. A form that is never sent is deleted after those 30 minutes.

Sending the form saves the details with the attempt and reserves the shard, the email and the Google identity in one directory transaction. The shard then creates the active account, without a password or an activation email, and the directory completes the registration and drops the saved details. If a write is interrupted, sending the same form or returning through Google finishes the same account. Otherwise the recovery task described under registration finishes it, or releases the email and the Google identity. For two minutes after the account is created, sending the same form again only signs in, in case the first answer was lost. After that the token returns `GOOGLE_SIGN_IN_EXPIRED`, so it cannot open a session long after a logout. `completed_at` holds the time.

**Phone.** The phone of a Google account is a contact detail. It is checked like any other phone but never claimed for sign-in, at registration or in a later profile edit, so it does not block another account from using that number.

**One-time code.** The code lasts one minute and works once, only in the browser that started. It is used up before the shard is asked, so a slow shard holds no directory connection. If signing in then fails, the code is saved again with its old expiry and can be sent again. The directory table `sso_sign_in_code` stores its hash, so the requests can reach different copies of the service. It travels after `#`, which browsers do not send to servers. No token appears in an address.

**Setup.** Set `ACCOUNT_GOOGLE_CLIENT_ID`, `ACCOUNT_GOOGLE_CLIENT_SECRET` and `ACCOUNT_GOOGLE_CALLBACK_URL` in `Project/Infra/.env`. The callback must be on the web app's own address, because the cookie and the way back to the web app depend on it. With any of the three blank, Google sign-in returns `503` and password sign-in still works.
