# Milestone 1 · Provider registration and login

An accommodation provider has one account. The receptionist uses it to act for the business. Registration gives that account a permanent ID. Profile, Rooms, and Booking use the same value as the provider ID, so changing contact details or moving the account to another database partition preserves the business’s existing records.

## Reading the final ERD

![Final Provider Portal ERD excerpt. Registration records are on the left, shared account and routing data are in the centre, and login sessions and two separate Redis stores are on the right. Profile has its own database.](./registration-login-final.png)

[Open the full-size excerpt](./registration-login-final.png)

An **entity–relationship diagram (ERD)** shows what we store and how the records connect. Read this one from left to right. Registration creates the account and prepares email activation. The Provider Identity service keeps the account’s saved location and uses it to check sign-in details. A **session** is the saved record of a sign-in. The separate Profile database uses the permanent provider ID for the public profile and logo.

- **PK** means primary key, the column or group of columns that identifies one record. A **composite key** uses more than one column together. **UQ** marks a value or group of values that must be unique.
- **FK** means foreign key, a reference that the database checks against a related record. A solid line shows that enforced link. A dashed line shows records connected by a shared ID, such as an account ID used in two different stores.
- **Relationship ends** show how many records can be linked. A circle means zero is allowed, a bar means one, and a fork means many.

### Main records and how they connect

A **shard** is one database partition that holds a subset of provider accounts. The shared login directory connects a sign-in **identifier**, such as an email or phone number, to an account ID. The saved account placement tells us which shard holds that account. **Redis** is a fast store that looks up values by key. One Redis store remembers account locations. A separate one records **revocation**, which means a session has been ended.

| What we do | How we do it | Expected result | Pros and cons |
| --- | --- | --- | --- |
| **Resume interrupted signup** | `registration_attempt` assigns one `attempt_id` to the form submission. `shard_registration_outcome` uses that ID to record whether the account was created. `account_placement.registration_attempt_id` links the saved location to the same signup. | A retry finds the original attempt and can finish it without creating a second account. | **Pro** Recovers an interrupted signup. **Con** Recovery needs to check both the shared database and the selected shard. |
| **Choose where the account lives** | `residence_shard_map` uses `country_code` from `country` to select a `shard`. `account_placement.shard_id` saves that choice. Its `account_id` identifies the `provider_account` on that shard. | Later sign-ins can go straight to the saved account location. | **Pro** Avoids searching every shard. **Con** A popular country can put more load on one shard. |
| **Activate the account by email** | `activation_challenge` tracks the link. `activation_send` refers to it using `(account_id, version)`. The ID tells us whose link it is, and the version tells us which link. `resend_request` uses `(account_id, send_id)` to find a send for that same account. | A current, unexpired link activates the account once. Password sign-in opens after activation. | **Pro** Confirms access to the registered inbox. **Con** Activation depends on email delivery. |
| **Recognise a returning Google user** | `sso_identity` uses `(issuer, subject)`. The issuer identifies Google, and the subject is the stable user ID Google supplies. The saved `account_id` leads to the account placement. | After signup is complete, Google sign-in returns to the same provider account. | **Pro** The receptionist can use an existing Google identity. **Con** This sign-in path depends on Google being available. |
| **Find the account by email or phone** | `login_directory_entry` uses `identifier_type` (email or phone) and `identifier_value` (the email or full phone number) to find `account_id`. Redis `route_cache` uses the same pair to keep `account_id` and `shard_id` handy. | Both identifiers lead to the same local account, where the portal checks the identifier and password. | **Pro** A cached route saves a directory lookup. **Con** A cache miss needs the directory, and cached routes can become stale. |
| **Share a lockout across email and phone** | `failed_login.account_id` groups failures for the provider. `failed_at` determines which failures fall in the last minute. `provider_account.blocked_until` records when the block ends. | The fifth failure in 60 seconds blocks both identifiers for five minutes. | **Pro** Switching identifiers cannot bypass the limit. **Con** During the block, the receptionist must wait even with the correct password. |
| **Track a session and end it on logout** | `app_session.account_id` links the session to the provider. On logout, the portal records `revoked_at` and uses the same `session_id` to write a `revoked_session` marker in dedicated Redis. | An active session can renew access. Logout ends access and refresh for that session. | **Pro** The saved record preserves logout if writing the Redis marker is interrupted. **Con** Protected requests depend on both Redis and the session database. |

## 2.1 Provider registration

### Sign up with email and password

1. The receptionist enters email, phone, country of residence, company name, address, password, and password confirmation. The form gives immediate feedback in the browser. The backend, which is the server that processes the signup, repeats the checks before accepting it. This applies to requests sent directly to the server too.
2. The shared directory reserves the email and full international phone used for sign-in. A reservation holds the identifier for this signup while the account is being created. The unique key `(identifier_type, identifier_value)` allows only one signup to claim the same email across the whole portal. The portal selects the shard from the country of residence and saves that location for future sign-ins. Residence, phone calling code, and property location are separate values.
3. The portal saves a password hash, a one-way check value made from the password. On login the server checks the supplied password against that value. The confirmation is discarded after the two password entries match. The portal also saves the instruction to send the activation email. A valid, unexpired link activates the account once. If the link expires, the receptionist can request a replacement. Password sign-in becomes available after activation.

If registration is interrupted, the portal uses the saved attempt to find the chosen shard. The shard saves the account and the `CREATED` outcome together. `CREATED` tells the retry it can finish the original signup with the same account. If the shard cannot confirm the outcome, the portal keeps the email and phone reserved and checks again.

Two simultaneous clicks on the same link still activate the account once. The portal marks the link used and activates the account in one **transaction**, a database operation that saves both changes together. The pair `(account_id, request_id)` identifies a resend request. If it is retried, the portal returns the result recorded for that request without scheduling another email. The database checks both columns of the resend reference together. One account can have many sends, and each resend request must point to a send belonging to that account.

| What is validated | What the portal checks |
| --- | --- |
| Required information | All seven fields are present, the residence comes from the selectable country list, and both password entries match. |
| Password | At least eight characters, including an uppercase letter, a digit, and a special character. |
| Email | Fewer than 255 characters and exactly one `@`. The local part is before the `@`, and the domain is after it. The domain has at least two parts separated by dots, with at least one character in each part. Each part and the local part allow letters, digits, hyphens, and underscores. The directory checks duplicates using the same lowercase form. |
| Phone | A valid international calling code followed by 1–12 digits. The portal uses the same full number for signup and password login. |

### Sign up with Google

Google **single sign-on (SSO)** lets the receptionist prove their identity using Google. The portal verifies the Google sign-in, asks for any missing required non-password details, and saves the account on the selected shard. It can resume an incomplete signup when the same verified Google user returns. This account has no local password. The receptionist uses Google for future sign-ins. The stable `(issuer, subject)` pair still finds the account if their Google email changes. Google signup skips the local email-format rule. The shared email uniqueness check still applies, so an email already claimed by another account stops the signup.

## 2.2 Provider login and sessions

### Find the account and verify the sign-in

The receptionist of an activated local account can enter either the registered email or the full international phone and the same password. Both lead to the same permanent account ID. On the selected shard, Identity confirms that the identifier is still registered to the account, the account is active and accepts password login, sign-in is available under the account’s lockout rules, and the password matches.

A **lockout** is a temporary pause on password sign-in. The portal groups failures by `account_id` and uses `failed_at` to count the previous 60 seconds. The fifth failure sets `blocked_until` to five minutes later. Both email and phone stay blocked until then, even with the correct password. Attempts during the block leave the deadline fixed.

For a returning Google user, Identity verifies the same Google identity linked during registration and finds the existing account. Successful local and Google sign-ins both create a RoomScanner application session.

### How the routing cache speeds up login

- **Cache hit.** Redis has a saved route. `route_cache` stores a `(key, value)` pair. The key is `(identifier_type, identifier_value)`. The identifier value follows the same format as registration, with a lowercase email or the full international phone number including its calling code. The value is `(account_id, shard_id)`, so Identity can skip the shared directory lookup.
- **Cache miss.** Redis has no saved route for that identifier. `login_directory_entry` finds the account ID and `account_placement` supplies the saved shard. Identity then saves the route for later sign-ins.
- **Stale route.** The cached identifier or location is out of date. An identifier change clears its old and new entries. An account move clears both email and phone entries. If a stale route survives, Identity checks the current details and looks up the saved location again as needed. A retired number cannot sign in to its old account or add a password failure there.

This saves a shared database lookup on repeat logins. The trade-off is keeping cached routes in step with account changes. Every sign-in still requires the credential checks on the account shard.

### Validate, renew, and end access

1. **Sign in.** An **access token** is a temporary proof of sign-in that the browser sends with requests that require an account. At Simplex, a signed token uses **JSON Web Signature (JWS)** so Identity can check who issued it and whether it was changed. At Medium and Ultimo, **JSON Web Encryption (JWE)** keeps the identity details private. The token carries the account ID and role (receptionist). Ultimo Google sign-in also includes the verified Google identity.
2. **Use a protected feature.** The **gateway** receives requests from the browser and sends them to the right service. Before sending a booking approval, it asks Identity to check the token, dedicated revocation Redis, and the saved session. Booking then checks ownership and whether the booking can be approved. If the session cannot be checked because Redis is unavailable, the gateway returns **503** (temporarily unavailable) before the request reaches Booking.
3. **Renew access.** At Ultimo, a **refresh credential** is a separate secret the browser uses to ask for a new access token. Identity checks that its hash matches `refresh_secret_hash`, the refresh deadline has not passed, and the session is still active. A successful refresh returns a new access token and replaces the refresh credential. This replacement is called **rotation**. Identity saves the new refresh hash and the access token’s expiry under the same `session_id`. Access lasts 15 minutes. The seven-day refresh deadline is measured from the original sign-in.
4. **Log out.** Identity saves `app_session.revoked_at`, the time the session ended. It then writes a **revocation marker** (a logout record) in Redis under the same `session_id`. The saved logout still blocks reuse if the marker write is interrupted. All access tokens for the session share that ID, so Redis keeps the marker through `latest_access_expires_at`, the expiry of the last access token issued. Sessions on other devices have their own IDs.

### What happens when a login instance is unavailable

An **instance** is one running copy of the Identity service. The gateway keeps a **circuit breaker** for each copy to pause requests when that copy repeatedly fails to respond. This pause is called opening the circuit. New logins go to a healthy copy. After a short wait, the gateway sends a **recovery probe**, a test request to see whether the paused copy can serve logins again.

If every login instance is unavailable, the gateway returns **503 Temporary Unavailability**. A wrong password is a separate result. A service timeout leaves `failed_login` unchanged because Identity did not verify the password.

This keeps one unhealthy instance from delaying every login. A recovered instance may wait until the next probe before it receives traffic again. For the demo, the proposed settings are three consecutive availability failures to open a circuit and a first probe after ten seconds.

### Connection to Profile (§2.3)

If a residence edit changes the assigned shard, Identity copies the account and its login and session records to the new shard. Once that copy is ready, Identity updates the saved location so later sign-ins go there. The business keeps its permanent provider ID. The public profile and logo remain in Profile’s own database.

## Where registration and login run

Follow the receptionist from the web app through the gateway to **Provider Identity**. Identity owns registration, activation, login and sessions. Its routing Redis answers “where is this account?” Its dedicated revocation Redis answers “has this session ended?” The separate **Provider Profile** service owns the public profile and logo in its own database. Both services refer to the same business by its permanent provider ID.

[Team container diagram](./pp-c4-l2-system.png) · [Editable container diagram](./pp-c4-l2-system.drawio) · [Inside Provider Identity](./pp-c4-provider-identity-component.png) · [Editable Identity component diagram](./pp-c4-provider-identity-component.drawio)

## Frontend C4 design for registration and sign-in

### Provider access component

![Provider access component diagram showing the receptionist, React UI, hooks, Identity API service, URL Configs, HTTP Utils, and API Gateway.](./pp-c4-frontend-provider-access.png)

[Open the two editable Draw.io pages](./pp-c4-provider-frontend-headless.drawio)

The receptionist uses the Provider Web App to register the business, activate an account, sign in, and manage the current session. The **UI** shows the fields and feedback. A **hook** is React code that manages the state of an interaction and decides what to do next. The registration and sign-in hooks use the **Identity API service** whenever they need the backend.

| Part | What it does |
| --- | --- |
| **Identity API service** | Turns a feature action into a request. It gets the address from URL Configs, passes the request to HTTP Utils, and interprets the returned result for the hook. |
| **URL Configs** | Stores the gateway's base URL and the path for each Identity operation. A path entry is a `(key, value)` pair. The key names the operation, such as `signIn`, and the value is its configured path. The service combines that path with the base URL. |
| **HTTP Utils** | Sends the request to the API Gateway over HTTPS. It handles shared details such as headers, reading JSON response data, and returning the response status. |

**Password sign-in walkthrough.** The receptionist enters an email or phone and a password. The sign-in hook checks the form and asks the Identity API service to send it. The service reads URL Configs and passes the address and request to HTTP Utils. The gateway routes the request to Provider Identity, which finds the account's shard and verifies the credentials. A successful response goes back through the same frontend components. The session hook updates the shared sign-in state, and the UI shows the result. A wrong password or temporary service outage produces different feedback.

Registration uses the same request path for signup, activation and resend. When the receptionist chooses Google, the app starts the flow through the gateway and the browser opens Google. The browser then returns through the configured backend address. An incomplete account goes to the registration form to collect missing details. Successful password or Google sign-in reaches the same session hook. The session controls use that hook for logout, and the hook uses the Identity API service for refresh and logout.

### Headless Auth Form component

![Headless Auth Form component diagram showing registration and sign-in supplying their own fields, layout, validation and actions to a shared form, field and submit button.](./pp-c4-frontend-headless-auth-form.png)

**Headless** means the form shares behavior while each feature chooses what the user sees. Registration supplies its own fields, layout, validation and signup action. Sign-in supplies its own identifier and password fields, layout and sign-in action. Both use **Headless Field** for input and error behavior, and **Headless Submit Button** for the submit action and pending state. The form calls the action it was given. The feature hook and Identity API service then handle any server request.

This design keeps form feedback and submit behavior consistent while letting the registration and sign-in screens look different. It also gives both features one place to configure API addresses and one helper to send requests. The trade-off is that changes to the shared form or HTTP helper can affect both flows, so both should be checked after a shared change. In the demonstration, submit each form, check its own validation feedback, and trace a valid request through URL Configs and HTTP Utils to the gateway.

## How registration and sign-in work in practice

The examples follow Linh, a receptionist registering her business and using the portal. They describe the expected behaviour of the design. The account numbers, session IDs and times are examples.

### 2.1 · From signup to an active account

| Feature | What happens | Expected result |
| --- | --- | --- |
| Required fields and country · PP-REG-S01, S04 | Linh enters the company name, address, country of residence, email, international phone number, password and password confirmation. Her phone’s calling code can belong to a different country from her residence. | If a field is missing or the passwords differ, the form identifies what to correct. The selected residence determines where the portal saves the account. |
| Form and server checks · PP-REG-M01, M02, M03 | Linh submits a value outside one of the limits below. The same value could also reach the server through a request that bypasses the form. | Both the form and the server explain the error. The portal only creates an account once the details pass validation. |
| One account per email · PP-REG-S02, U03 | Two signups use the same email but select residences assigned to different account databases. The portal checks the shared directory before saving either account. | Only one signup can reserve that email. The portal records which database holds the account. If the accepted signup is interrupted, a retry finds the original account there. |
| Email activation · PP-REG-S03 | Linh tries to sign in before opening her activation email. She requests another email, then clicks the current link twice. | Password sign-in becomes available after the first valid click. Clicking again has no further effect. If the same resend request reaches the portal twice, it refers to the original delivery. |
| Google registration · PP-REG-U01, U02 | Linh starts with Google, leaves before entering her address and returns with the same Google identity. | She can complete the missing details and keep one account. The portal keeps Google’s stable user ID and issuer so it can recognise her again. This path skips the portal’s local email-format check, still checks for a duplicate email and gives the account Google-only sign-in. |

**Which inputs pass validation?** These rules apply both in the registration form and when a request goes directly to the server. Each example changes one condition at a time.

| Field | Accepted example | Examples rejected and why |
| --- | --- | --- |
| Password | `Abcdef1!` has eight characters, an uppercase letter, a digit and a special character. | `Abcde1!` is too short. `abcdef1!` lacks an uppercase letter, `Abcdefg!` lacks a digit and `Abcdef12` lacks a special character. |
| Email | An otherwise valid address of 254 characters passes. One example uses 63 letters before the @ and three domain parts of 63, 63 and 62 letters, separated by dots. | Adding one letter makes the address 255 characters, which is too long. The course rules also reject two @ signs, a domain with no dot, an empty domain part, or a plus sign before the @. |
| Phone | A valid calling code such as +84 followed by 12 digits passes the length check. | A thirteenth digit after the code exceeds the limit. An unassigned calling code or a letter among the digits also fails. |

### 2.2 · From sign-in to the end of a session

| Feature | What happens | Expected result |
| --- | --- | --- |
| Sign in by email or phone · PP-LOGIN-S01, U03, U04 | Linh can enter either her registered email or her full international phone number with the same password. | Both lead to the same account. Even with a saved location, the portal refuses a wrong password or a phone number that no longer belongs to that account. The example below follows three sign-ins. |
| Proof of sign-in · PP-LOGIN-S02, M01, U01 | After a successful sign-in, the portal gives the browser an access token. Simplex specifies a signed token (JWS). Medium and Ultimo use an encrypted token (JWE). | Both password and Google sign-in return the application account ID and role inside the token. Google sign-in also includes the identity verified by Google. |
| Temporary lockout · PP-LOGIN-M02 | Within 60 seconds, Linh enters the wrong password three times by email and twice by phone. All five attempts belong to one account. | The fifth failure blocks both ways of signing in for five minutes. Even the correct password is refused during that period. Password checks resume when it ends. |
| Access expires · PP-LOGIN-M03, U02 | Linh signs in at 10:00. At 10:15 her access token expires while she is still signed in. Her browser requests a replacement using its refresh credential. | The expired token can no longer open a protected feature. A valid refresh gives the browser a new access token and a replacement refresh credential for the same session. A previously used refresh credential or one past its seven-day deadline is refused. The same rules apply after Google sign-in. |
| Logout · PP-LOGIN-M03, M04, U02 | Linh renews access early, then signs out while both access tokens are still within their lifetimes. The portal records the logout in the session database and marks that session ID in a dedicated Redis store. | Both access tokens and the current refresh credential stop working. The marker lasts until the last access token expires. The saved logout still applies if the marker write fails. If the portal cannot check that Redis store, it pauses the protected operation and returns 503 (temporarily unavailable). |
| Login service outage · PP-LOGIN-U06 | One running copy of the login service stops responding. The gateway temporarily skips that copy and periodically checks whether it has recovered. | Another healthy copy can handle Linh’s sign-in. If all copies are down, she receives a temporary-unavailability response (503). A recovered copy can serve requests again. A timeout does not count as a wrong password. |

**How does the portal find Linh’s account?** Suppose her account number is A17 and her account is stored in database partition B. A partition is also called a *shard*. The shared directory tells the portal which account owns an email or phone number. The account’s saved location tells it which partition to visit. Redis remembers this information separately for each email and phone number.

| How Linh signs in | How the portal finds her account |
| --- | --- |
| She uses her email. Redis has no saved location for it yet. | The portal looks up her email in the shared directory, finds account A17, and reads its saved location, partition B. Redis remembers that location under her email. |
| She uses her phone. Redis has a location for her email only. | Her phone number has its own entry. The portal looks up the number, finds the same A17 account in partition B, and saves that location under her phone number too. |
| She uses her email again while its saved location is available. | Redis already links her email to A17 in partition B. The portal can go straight there and skip the shared directory lookup. |

All three sign-ins visit just **one account partition**, B. Each time, the portal checks there that the email or phone still belongs to Linh’s account and that her password is correct. Remembering the location saves a lookup on repeat visits.

**What information does the sign-in token carry?** The browser receives an encrypted token and sends it with requests that require sign-in. The table illustrates what the portal can read after decrypting a local or Google token.

| After sign-in | Application account | Application role | Session | Additional verified identity |
| --- | --- | --- | --- | --- |
| Local password | A17 | receptionist | S41 | Local account |
| Google | A28 | receptionist | S52 | Google issuer `https://accounts.google.com` and subject `demo-user-28` |

## Design choices and trade-offs

The shared directory and account shards use **PostgreSQL**, the database that keeps the saved records and checks rules such as identifier uniqueness. Redis provides quick lookups for saved routes and revocation markers. An **index** on `(account_id, failed_at)` helps PostgreSQL find the recent password failures for one account quickly.

| Quality | Advantages | Limitations |
| --- | --- | --- |
| Maintainability (ease of changing the design) | Identity owns signup and sign-in rules. Saved account and session states help explain what happened. | Signup records must stay in step. Changing the email or phone format affects the directory, account database, and cache. |
| Extensibility (room for new features) | New shards can accept new accounts. Other features keep their provider references when accounts move. | Linking several Google or other sign-in identities to one account would require a model change. New account records must be included in moves. |
| Resilience (ability to recover) | A saved attempt helps recover interrupted signup. The saved logout still applies if writing the Redis marker is interrupted. | Signup and login with an empty cache depend on the directory. A revocation-store outage can pause protected requests. |
| Scalability (ability to handle more demand) | Login queries one shard. Repeat sign-ins with a saved route reduce demand on the directory. | The directory grows with the whole portal. A popular country can concentrate accounts on one shard. |
| Security (protecting access) | Local passwords are stored as one-way check values. Email and phone share one lockout. | Resending activation emails requires protecting the key used to read the stored email. Pending signup temporarily holds a password hash. |
| Performance (how quickly requests are handled) | A cache hit saves a directory lookup. An index makes recent password failures easier to find. | A cache miss adds a directory lookup. Protected requests check both Redis and the saved session. |

[Milestone 1 rubric](https://rmit.instructure.com/courses/181252/assignments/1300956) · [Provider Portal Software Requirements Specification (SRS v1.3)](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) · [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)
