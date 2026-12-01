# Milestone 1 · Provider registration and login

An accommodation provider has one account. The receptionist uses it to act for the business. Registration gives that account a permanent ID. Profile, Rooms, and Booking use the same value as the provider ID, so changing contact details or moving the account to another database partition preserves the business’s existing records.

## Reading the final ERD

![Final Provider Portal ERD excerpt. Registration records are on the left, shared account and routing data are in the centre, and login sessions and two separate Redis stores are on the right. Profile has its own database.](./registration-login-final.png)

[Open the full-size excerpt](./registration-login-final.png)

Read the diagram from left to right. Registration creates the account and prepares email activation. Shared Provider Identity data records where to find the account. Login uses that location to check credentials and manage the session. Solid lines show database-enforced relationships. Dashed lines show references by ID. The separate Profile database uses the permanent provider ID for the public profile and logo.

### Main records and how they connect

A **shard** is a database partition that holds a subset of accounts. The ERD shows how these records support the signup and login decisions below.

| What we do | How we do it | Expected result | Pros and cons |
| --- | --- | --- | --- |
| **Resume interrupted signup** | `registration_attempt` and `shard_registration_outcome` share an `attempt_id`. `account_placement.registration_attempt_id` links the saved location to the same signup. | A retry finds the original attempt and can finish it without creating a second account. | **Pro** Recovers an interrupted signup. **Con** Recovery needs to check both the shared database and the selected shard. |
| **Choose where the account lives** | `residence_shard_map` uses `country_code` from `country` to select a `shard`. `account_placement.shard_id` saves that choice. Its `account_id` identifies the `provider_account` on that shard. | Later sign-ins can go straight to the saved account location. | **Pro** Avoids searching every shard. **Con** A popular country can put more load on one shard. |
| **Activate the account by email** | `activation_challenge` belongs to the account through `account_id`. `activation_send` uses `account_id` and `version` to identify the link. `resend_request` uses `account_id` and `send_id` to refer to that account's email send. | A current, unexpired link activates the account once. Password sign-in opens after activation. | **Pro** Confirms access to the registered inbox. **Con** Activation depends on email delivery. |
| **Recognise a returning Google user** | `sso_identity` uses `issuer` and `subject` to record who verified the identity and which Google user it belongs to. Its `account_id` leads to the saved placement. | After signup is complete, Google sign-in returns to the same provider account. | **Pro** The receptionist can use an existing Google identity. **Con** This sign-in path depends on Google being available. |
| **Find the account by email or phone** | `login_directory_entry` uses `identifier_type` (email or phone) and `identifier_value` (the email or full phone number) to find `account_id`. Redis `route_cache` uses the same pair to keep `account_id` and `shard_id` handy. | Both identifiers lead to the same local account, where the portal checks the identifier and password. | **Pro** A cached route saves a directory lookup. **Con** A cache miss needs the directory, and cached routes can become stale. |
| **Share a lockout across email and phone** | `failed_login.account_id` groups failures for the provider. `failed_at` determines which failures fall in the last minute. `provider_account.blocked_until` records when the block ends. | The fifth failure in 60 seconds blocks both identifiers for five minutes. | **Pro** Switching identifiers cannot bypass the limit. **Con** During the block, the receptionist must wait even with the correct password. |
| **Track a session and end it on logout** | `app_session.account_id` links the session to the provider. On logout, the portal records `revoked_at` and uses the same `session_id` to write a `revoked_session` marker in dedicated Redis. | An active session can renew access. Logout ends access and refresh for that session. | **Pro** The saved record preserves logout if writing the Redis marker is interrupted. **Con** Protected requests depend on both Redis and the session database. |

## 2.1 Provider registration

### Sign up with email and password

1. The receptionist enters email, phone, country of residence, company name, address, password, and password confirmation. The form gives immediate feedback. The backend repeats the checks before accepting the request, including requests sent directly to the backend.
2. The shared directory reserves the email and the full international phone used for sign-in. An email already registered in the Provider Portal is rejected, even if its account is on a different shard. The portal selects the shard from the country of residence and saves that location for future sign-ins. Residence, phone calling code, and property location are separate values.
3. The portal saves the account with a password hash and queues the activation email. Password confirmation is discarded once it has been checked. A valid, unexpired link activates the account once. If the link expires, the receptionist can request a replacement. Password sign-in becomes available after activation.

If registration is interrupted, the portal uses the saved attempt to find the chosen shard. A `CREATED` outcome confirms that the original account was saved, so the portal can finish that signup. If the shard cannot confirm the outcome, the portal keeps the email and phone reserved and checks again.

Two simultaneous clicks on the same link still activate the account once. The portal marks the link used and activates the account in the same database transaction. If a resend request is retried with the same request ID, the portal returns the original acknowledgement without scheduling another email.

| What is validated | What the portal checks |
| --- | --- |
| Required information | All seven fields are present, the residence comes from the selectable country list, and both password entries match. |
| Password | At least eight characters, including an uppercase letter, a digit, and a special character. |
| Email | Fewer than 255 characters and exactly one `@`. The domain has at least two nonempty labels separated by dots. The local part and each domain label allow letters, digits, hyphens, and underscores. The shared directory checks uniqueness using a consistent form. |
| Phone | A valid international calling code followed by 1–12 digits. The portal uses the same full number for signup and password login. |

### Sign up with Google

The portal verifies the Google identity, asks for any missing required non-password details, and saves the account on the selected shard. It can resume an incomplete signup when the same verified Google user returns. The account has no local password and uses Google for future sign-ins. Google signup skips the local email-format rule. The shared email uniqueness check still applies, so an email already claimed by another account stops the signup.

## 2.2 Provider login and sessions

### Find the account and verify the sign-in

The receptionist of an activated local account can enter either the registered email or the full international phone and the same password. Both lead to the same permanent account ID. On the selected shard, Identity confirms that the identifier is still registered to the account, the account is active and accepts password login, the lockout has ended or no block applies, and the password matches.

Failures through email and phone count toward one account-level limit. Five incorrect passwords in 60 seconds block both sign-in methods for five minutes. Attempts during the block leave the deadline fixed. After the deadline, the receptionist can try again.

For a returning Google user, Identity verifies the same Google identity linked during registration and finds the existing account. Successful local and Google sign-ins both create a RoomScanner application session.

### How the routing cache speeds up login

- **Cached route.** `route_cache` uses the identifier type and the same format used at registration. An email such as `Linh@Example.com` uses the key `(EMAIL, linh@example.com)` because email lookup ignores capital letters. A phone with calling code `+61` and number `412345678` uses `(PHONE, +61412345678)`. Redis returns the `account_id` and `shard_id` for that key, so Identity can go straight to one shard and skip the shared directory lookup.
- **Empty cache.** `login_directory_entry` finds the account ID and `account_placement` supplies the saved shard. Identity rebuilds the route for later sign-ins.
- **Changed details.** An identifier edit clears the affected keys. An account move clears both the email and phone routes. If an old route is still present, Identity checks the current identifier on the shard and re-resolves the route when needed. A retired number cannot sign in or add a failed-password count to its old account.

This saves a shared database lookup on repeat logins. The trade-off is keeping cached routes in step with account changes. Every sign-in still requires the credential checks on the account shard.

### Validate, renew, and end access

1. **Sign in.** At Simplex, the portal returns a signed token (JWS) with the application account ID and role. Medium and Ultimo use an encrypted access token (JWE). The Ultimo Google token also includes the verified Google identity. The role identifies the receptionist acting for this provider.
2. **Use a protected feature.** For a request such as approving a booking, the gateway asks Identity to check the access token, its expiry, the dedicated revocation Redis, and the saved session. Booking receives the verified account and role only after those checks pass. Booking then checks provider ownership and whether approval is allowed. If Identity cannot complete validation because revocation Redis is unavailable, the gateway returns **503 Temporary Unavailability** before the request reaches Booking.
3. **Renew access.** At Ultimo, Identity checks the refresh credential against the saved hash, deadline, and logout status. A successful refresh returns a new access token and a replacement refresh credential. Identity saves the new refresh hash and reuses the session ID. The design uses a 15-minute access token and a seven-day absolute refresh deadline.
4. **Log out.** Identity saves `app_session.revoked_at` first, then writes a Redis marker under the same `session_id`. The saved logout still blocks reuse if the marker write is interrupted. All access tokens for that session share the ID, so the marker stays through `latest_access_expires_at`, the expiry of the last access token issued. Sessions on other devices have their own IDs.

### What happens when a login instance is unavailable

The gateway keeps a **circuit breaker** for each Identity login instance. Repeated timeouts or other availability failures open that instance’s circuit, so the gateway skips it and sends new logins to a healthy instance. After a short wait, the gateway makes a test request. A successful probe returns the instance to regular traffic.

If every login instance is unavailable, the gateway returns **503 Temporary Unavailability**. A wrong password is a separate result. A service timeout leaves `failed_login` unchanged because Identity did not verify the password.

This keeps one unhealthy instance from delaying every login. A recovered instance may wait until the next probe before it receives traffic again. For the demo, the proposed settings are three consecutive availability failures to open a circuit and a first probe after ten seconds.

### Connection to Profile (§2.3)

If a residence edit changes the assigned shard, Identity moves the account and its login and session records, then updates the saved location. The business keeps its permanent provider ID. The public profile and logo remain in Profile’s own database.

## Evidence to show in the demonstration

These are planned checks for the design.

| Demonstrate | Expected result |
| --- | --- |
| Invalid signup through the form and directly to the backend, then a duplicate email | Both entry points reject invalid values. The shared directory rejects the duplicate. |
| Interrupt signup after the account is created, then retry | The original signup resumes and creates one account for the attempt. |
| Sign in before and after email activation, then use both identifiers | Sign-in is blocked before activation. Both identifiers reach the same active account afterward. |
| Try a cached route, clear the cache, then retry with an outdated phone route | A cache hit skips the directory lookup. A miss rebuilds the route from the saved placement. An old phone number cannot sign in to the original account. |
| Start Google signup with missing details, then return to sign in | Signup prompts for the missing information. Google sign-in reaches the same account and returns an application token with the Google identity, account ID, and role. Password sign-in is refused for that account. |
| Enter three wrong passwords by email and two by phone within one minute | Both identifiers are blocked after the fifth failure. Normal password checks resume after five minutes. |
| Renew and then log out a local session and a Google session | A valid refresh credential renews access. After logout, both still-unexpired access tokens for that session and its refresh credential are refused. |
| Interrupt the logout marker write, then separately take revocation Redis offline | The saved session still records logout if the marker write is interrupted. If validation cannot use Redis, the gateway stops the protected request with 503. |
| Make one login instance unavailable, then all instances, then restore one | The gateway can use a healthy instance, returns 503 with no healthy instance, and resumes routing after a successful probe. An outage adds no password failure. |

## Design choices and trade-offs

The shared directory and account shards use PostgreSQL. The directory enforces unique identifiers, while saved placement sends login directly to the right shard. Redis speeds up the routing lookup and provides a separate revocation check.

| Quality | Advantages | Limitations |
| --- | --- | --- |
| Maintainability | Identity owns signup and sign-in rules. Explicit account and session states help explain failures. | Registration uses several records that must stay in step. Changes to identifier formats need to be applied consistently across the directory, shard, and cache. |
| Extensibility | New shards can accept new accounts. Permanent provider IDs let other features keep their references when accounts move. | Multiple sign-in bindings per account would require a model change. New account-owned records must be accounted for when moving a shard record. |
| Resilience | A saved attempt helps recover interrupted signup. Durable logout still applies if writing the Redis marker is interrupted. | Signup and cold login depend on the shared directory. A revocation-store outage can block protected requests. |
| Scalability | Login queries one shard. Cached routes reduce demand on the shared directory. | The directory grows with the whole portal. A popular country can concentrate accounts on one shard. |
| Security | The portal stores a password hash for local accounts. Email and phone share a lockout, so switching identifiers cannot reset it. | Resending activation emails requires managing encryption keys. Pending registration temporarily holds a password hash before the account is created. |
| Performance | Warm routes avoid a directory lookup. Failed attempts are indexed by account and time. | Cold login adds a directory lookup. Protected requests include checks against Redis and the saved session. |

[Milestone 1 rubric](https://rmit.instructure.com/courses/181252/assignments/1300956) · [Provider Portal SRS v1.3](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) · [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)
