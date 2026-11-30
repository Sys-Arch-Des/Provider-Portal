# Milestone 1 · Provider registration and login

An accommodation provider has one account. The receptionist uses it to act for the business. Registration gives that account a permanent ID. Profile, Rooms, and Booking use the same value as the provider ID, so changing contact details or moving the account to another database partition preserves the business’s existing records.

## Reading the final ERD

![Final Provider Portal ERD excerpt. Registration records are on the left, shared account and routing data are in the centre, and login sessions and two separate Redis stores are on the right. Profile has its own database.](./registration-login-final.png)

[Open the full-size excerpt](./registration-login-final.png)

Read the diagram from left to right. Registration creates the account and prepares email activation. Shared Provider Identity data records where to find the account. Login uses that location to check credentials and manage the session. Solid lines show database-enforced relationships. Dashed lines show references by ID. The separate Profile database uses the permanent provider ID for the public profile and logo.

### Main records and how they connect

A **shard** is a database partition that holds a subset of accounts.

| Main tables or records | What they do | Which columns connect them |
| --- | --- | --- |
| `registration_attempt`, `shard_registration_outcome` | Track one signup and record whether it created an account. | Both use the same `attempt_id`. The saved placement also points to the signup through `account_placement.registration_attempt_id`, so a retry can find it again. |
| `country`, `residence_shard_map`, `shard`, `account_placement`, `provider_account` | Use residence to choose where the account is stored and save that location for later sign-ins. | The residence map matches `country_code` to `country.country_code` and points to `shard.shard_id`. The chosen shard is saved in `account_placement.shard_id`. The same `account_id` identifies the placement and the provider account on that shard. |
| `activation_challenge`, `activation_send`, `resend_request` | Store the activation link, track its delivery, and record requests to send it again. | The challenge belongs to the account through `account_id`. A send uses `account_id` and `version` to identify the link. A resend uses `account_id` and `send_id` to identify a send for the same account. |
| `sso_identity` | Connects a verified Google user to their provider account. | `issuer` and `subject` together identify the Google user. `account_id` leads to the account's saved placement. |
| `login_directory_entry`, `route_cache` | The directory makes identifiers unique and finds the account. Routing Redis keeps a quick copy of the route. | `identifier_type` says email or phone, and `identifier_value` holds the email or full international number. The directory links that pair to `account_placement.account_id`. The cache stores `account_id` and `shard_id` under the same pair. |
| `failed_login`, `provider_account` | Count failed passwords across both sign-in identifiers and record when the block ends. | `failed_login.account_id` groups failures from either identifier. `failed_at` tells the portal which failures fall within the last minute. `provider_account.blocked_until` stores the end of the block. |
| `app_session`, `revoked_session` | Track the signed-in session and flag it after logout. | `app_session.account_id` identifies the provider account. Dedicated revocation Redis uses the same `session_id` as `app_session`, so the portal can recognise a revoked session. |

## 2.1 Provider registration

### Sign up with email and password

1. The receptionist enters email, phone, country of residence, company name, address, password, and password confirmation. The form gives immediate feedback. The backend repeats the checks before accepting the request, including requests sent directly to the backend.
2. The shared directory reserves the email and the full international phone used for sign-in. An email already registered in the Provider Portal is rejected, even if its account is on a different shard. The portal selects the shard from the country of residence and saves that location for future sign-ins. Residence, phone calling code, and property location are separate values.
3. The portal saves the account with a password hash and queues the activation email. Password confirmation is discarded once it has been checked. A valid, unexpired link activates the account once. If the link expires, the receptionist can request a replacement. Password sign-in becomes available after activation.

If registration is interrupted, the saved attempt and shard outcome allow the portal to resume the same signup. This protects the identifier reservations until the system knows whether it created the account.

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

The receptionist of an activated local account can enter either the registered email or the full international phone and the same password. Both lead to the same permanent account ID. The routing cache in Redis can supply the saved location. If the cache is empty, the portal looks up the identifier in the shared directory and follows the saved placement to one shard. Identity checks that the identifier is still current, that the account can sign in, and that the password matches.

Failures through email and phone count toward one account-level limit. Five incorrect passwords in 60 seconds block both sign-in methods for five minutes. Attempts during the block leave the deadline fixed. After the deadline, the receptionist can try again. An unavailable login service is reported separately and adds no password failure.

For a returning Google user, Identity verifies the same Google identity linked during registration and finds the existing account. Successful local and Google sign-ins both create a RoomScanner application session.

### Validate, renew, and end access

1. **Sign in.** At Simplex, the portal returns a signed token (JWS) with the application account ID and role. Medium and Ultimo use an encrypted access token (JWE). The Ultimo Google token also includes the verified Google identity. The role identifies the receptionist acting for this provider.
2. **Use a protected feature.** For a request such as approving a booking, the gateway asks Identity to check the access token, its expiry, the dedicated revocation Redis, and the saved session. Identity returns the verified account and role. Booking then checks whether that provider owns the booking and whether approval is allowed.
3. **Renew access.** At Ultimo, a valid, longer-lived refresh credential lets either type of account get a new access token without signing in again. Identity replaces the refresh credential each time it is used. The design uses a 15-minute access token and a seven-day absolute refresh deadline.
4. **Log out.** Identity records revocation in the application session and writes a marker to the dedicated Redis instance. The old access token and the refresh credential for that session are rejected. The marker remains until the last access token issued for that session expires. The routing cache and the revocation store serve different purposes.

If a login destination is unavailable, the gateway’s circuit breaker temporarily skips it and checks for recovery. The gateway can use a healthy destination where available and report temporary unavailability when none can respond.

### Connection to Profile (§2.3)

If a residence edit changes the assigned shard, Identity moves the account and its login and session records, then updates the saved location. The business keeps its permanent provider ID. The public profile and logo remain in Profile’s own database.

## Evidence to show in the demonstration

These are planned checks for the design.

| Demonstrate | Expected result |
| --- | --- |
| Invalid signup through the form and directly to the backend, then a duplicate email | Both entry points reject invalid values. The shared directory rejects the duplicate. |
| Interrupt signup after the account is created, then retry | The original signup resumes and creates one account for the attempt. |
| Sign in before and after email activation, then use both identifiers | Sign-in is blocked before activation. Both identifiers reach the same active account afterward, including with an empty routing cache. |
| Start Google signup with missing details, then return to sign in | Signup prompts for the missing information. Google sign-in reaches the same account and returns an application token with the Google identity, account ID, and role. Password sign-in is refused for that account. |
| Enter three wrong passwords by email and two by phone within one minute | Both identifiers are blocked after the fifth failure. Normal password checks resume after five minutes. |
| Renew and then log out a local session and a Google session | A valid refresh credential renews access. Requests using expired access tokens or credentials from a logged-out session are refused. |
| Make a login destination unavailable and restore it | The gateway fast-fails unavailable destinations, reports temporary unavailability when needed, and resumes routing after recovery. |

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
