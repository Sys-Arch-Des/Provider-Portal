package com.roomscanner.pp.account;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;

/**
 * The signed-in provider's profile (PP-PROFILE-S01, U01): reads and the country list (M2-28a), edits (M2-28b) and
 * country transfer (M2-28c), which {@link AccountMover} carries out.
 * The directory says which shard holds the account; the profile is then read and written on that shard only.
 */
@Service
final class ProfileService {
    /** Fields the account record stores and the allowed-edit matrix lets both LOCAL and SSO accounts change (design §5.3). */
    private static final List<String> EDITABLE_FIELDS =
            List.of("companyName", "phone", "countryOfResidence", "addressLine", "city", "category");
    private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();
    private static final Logger log = LoggerFactory.getLogger(ProfileService.class);
    private static final int RECOVERY_BATCH_SIZE = 50;
    /** Shorter than the 3 seconds this service waits for an answer, so PostgreSQL ends the wait and not only we do. */
    private static final Duration REQUEST_LOCK_WAIT = Duration.ofMillis(2_500);
    /** The recovery job comes back a minute later, so it does not wait for a change that is still open. */
    private static final Duration RECOVERY_LOCK_WAIT = Duration.ofMillis(100);

    private final JdbcTemplate directory;
    private final TransactionTemplate directoryTx;
    private final Map<String, JdbcTemplate> shards;
    private final Map<String, TransactionTemplate> shardTx;
    private final ObjectMapper json;
    private final AccountMover mover;
    private final ProviderProfileEvents profileEvents;
    private String phoneRecoveryCursor;

    ProfileService(@Qualifier("directoryDataSource") DataSource directory,
                   @Qualifier("shard1DataSource") DataSource shard1,
                   @Qualifier("shard2DataSource") DataSource shard2,
                   ObjectMapper json, AccountMover mover, ProviderProfileEvents profileEvents) {
        this.json = json;
        this.mover = mover;
        this.profileEvents = profileEvents;
        this.directory = new JdbcTemplate(directory);
        directoryTx = new TransactionTemplate(new JdbcTransactionManager(directory));
        shards = Map.of("shard-1", new JdbcTemplate(shard1), "shard-2", new JdbcTemplate(shard2));
        shardTx = Map.of("shard-1", new TransactionTemplate(new JdbcTransactionManager(shard1)),
                "shard-2", new TransactionTemplate(new JdbcTransactionManager(shard2)));
    }

    ProfileView profile(UUID accountId) {
        String destination = destination(accountId);
        JdbcTemplate shard = shard(destination);

        // FENCED rows are still served: reads keep working from the source shard during a move (design §6).
        // STAGED rows are served too: the placement names the destination only after the switch, when the copy is
        // complete, and its guard may stay STAGED until the clean-up or the recovery job sets it to SERVING.
        AccountRow account = shard.query("""
                SELECT a.company_name, a.address, a.country_of_residence, a.email, a.phone, a.auth_method, a.version,
                       a.display_name, a.city, a.category, a.logo::text AS logo
                  FROM provider_account a
                  JOIN shard_account_guard g ON g.account_id = a.account_id
                 WHERE a.account_id = ? AND a.account_status = 'ACTIVE' AND g.mode IN ('SERVING', 'FENCED', 'STAGED')
                """, (rs, row) -> new AccountRow(rs.getString("company_name"), rs.getString("address"),
                        rs.getString("country_of_residence"), rs.getString("email"), rs.getString("phone"),
                        rs.getString("auth_method"), rs.getLong("version"), rs.getString("display_name"),
                        rs.getString("city"), rs.getString("category"), rs.getString("logo")),
                accountId).stream().findFirst().orElseThrow(ProfileFailure::notFound);

        return view(accountId, account, "SSO".equals(account.authMethod()) ? ssoProviderOf(accountId) : null);
    }

    /**
     * PATCH /api/v1/providers/me/profile (M2-28b). Applies the edit only if {@code expectedVersion} is current, and
     * at most once per {@code idempotencyKey}: a repeat with the same body returns the first response.
     *
     * <p>A repeated key is answered from {@code profile_edit} before the directory is touched, so a repeat never
     * reserves, frees or restores a phone number.
     *
     * <p>A new phone number is reserved in the directory before the shard commits, so it can never be claimed by
     * two accounts. After the shard step the reservation is settled against the shard: it replaces the old number
     * only if the shard now holds it, and is released otherwise. If the request stops between the two,
     * {@link #recoverPhoneChanges()} settles it the same way.
     */
    ProfileView update(UUID accountId, long expectedVersion, UUID idempotencyKey, ProfileEdit edit) {
        String destination = destination(accountId);
        shard(destination);
        String targetDestination = edit.countryOfResidence() == null ? null : countryDestination(edit.countryOfResidence());
        String ssoProvider = ssoProviderOf(accountId);
        UUID changeId = UUID.nameUUIDFromBytes((accountId + ":" + idempotencyKey).getBytes(StandardCharsets.US_ASCII));

        // A repeat is answered before the phone is reserved: it must not change the directory or fail on a number
        // that has since moved to another account.
        ProfileView repeat = previousResponse(shard(destination), accountId, idempotencyKey, edit.fingerprint());
        if (repeat != null) return repeat;

        String phone = edit.phone();
        // A Google account's phone is only a contact detail. Claiming it would take the number from a password account.
        OffsetDateTime reservedAt = phone == null || ssoProvider != null ? null
                : directoryTx.execute(status -> reservePhone(accountId, phone, changeId));
        AccountMover.Move move = null;
        try {
            // A country served by another shard moves the whole account there (M2-28c).
            if (edit.countryOfResidence() != null && !destination.equals(targetDestination)) {
                move = mover.begin(accountId, destination, targetDestination, edit.countryOfResidence());
            }
            AccountMover.Move started = move;
            Outcome outcome = shardTx.get(destination).execute(status -> apply(destination, accountId,
                    expectedVersion, idempotencyKey, edit, ssoProvider, started));
            return switch (outcome) {
                case Saved saved -> {
                    // A repeat, or the country did not change after all: nothing was fenced.
                    if (started != null) mover.abandon(started);
                    yield saved.view();
                }
                case Fenced fenced -> mover.complete(started, fenced.snapshot(), target ->
                        save(target, accountId, fenced.current(), edit, idempotencyKey, ssoProvider));
            };
        } catch (RuntimeException e) {
            // Rolls back only a move that did not reach the switch; complete() has usually done so already.
            if (move != null) mover.rollBack(move);
            throw e;
        } finally {
            // Also after a failure. After a move the account's shard is the new one.
            if (reservedAt != null) settlePhoneOrLeaveForRecovery(accountId, changeId, phone, reservedAt);
        }
    }

    /** The stored response of an earlier request with this key, or null; 409 if that request had another body. */
    private ProfileView previousResponse(JdbcTemplate shard, UUID accountId, UUID idempotencyKey, String fingerprint) {
        var previous = shard.query("""
                SELECT request_hash, response::text AS response FROM profile_edit
                 WHERE account_id = ? AND idempotency_key = ?
                """, (rs, row) -> new String[] {rs.getString("request_hash"), rs.getString("response")},
                accountId, idempotencyKey).stream().findFirst();
        if (previous.isEmpty()) return null;
        if (!previous.get()[0].equals(fingerprint)) throw ProfileFailure.idempotencyConflict();
        return read(previous.get()[1], ProfileView.class);
    }

    private void settlePhoneOrLeaveForRecovery(UUID accountId, UUID changeId, String phone, OffsetDateTime reservedAt) {
        try {
            settlePhone(accountId, changeId, phone, reservedAt, REQUEST_LOCK_WAIT);
        } catch (DataAccessException | TransactionException | ProfileFailure e) {
            log.warn("Phone change {} is left for the recovery job", changeId);
        }
    }

    /**
     * Finishes the reservation if the shard holds the reserved number, and releases it otherwise. The number a
     * replayed or refused request reserved is never made current, so an old number cannot come back.
     *
     * <p>A commit can outlast the time this service waits for it, and is then saved after the request has failed. It
     * holds its row lock until then, so {@code FOR SHARE} waits for the final answer: first for the shard, which a
     * move may be changing, then for the account. If that takes too long, the reservation stays for the next run of
     * {@link #recoverPhoneChanges()}.
     *
     * <p>The account stays locked until the directory is updated, so no other change can come between the two. This
     * cannot deadlock: nothing waits for a shard while it holds a lock in the directory.
     */
    private void settlePhone(UUID accountId, UUID changeId, String phone, OffsetDateTime reservedAt, Duration lockWait) {
        // A subquery and not a join: after waiting for the lock, a join would still compare with the old shard.
        String destination = directoryTx.execute(status -> {
            limitLockWait(directory, lockWait);
            return directory.query("""
                    SELECT (SELECT s.destination_ref FROM shard s WHERE s.shard_id = p.shard_id) AS destination_ref
                      FROM account_placement p WHERE p.account_id = ? FOR SHARE
                    """, (rs, row) -> rs.getString("destination_ref"), accountId).stream().findFirst()
                    .orElseThrow(ProfileFailure::notFound);
        });
        JdbcTemplate shard = shard(destination);
        shardTx.get(destination).executeWithoutResult(status -> {
            limitLockWait(shard, lockWait);
            // Without a row, or behind a fence, a move is taking the account to another shard. Only that shard knows
            // which number was saved, so nothing is decided here.
            String saved = shard.query("""
                    SELECT a.phone FROM provider_account a JOIN shard_account_guard g ON g.account_id = a.account_id
                     WHERE a.account_id = ? AND g.mode IN ('SERVING', 'STAGED') FOR SHARE OF a, g
                    """, (rs, row) -> rs.getString("phone"), accountId).stream().findFirst()
                    .orElseThrow(ProfileFailure::migrating);
            directoryTx.executeWithoutResult(settling -> {
                limitLockWait(directory, lockWait);
                if (phone.equals(saved)) finishPhone(accountId, changeId, phone);
                else releasePhone(accountId, changeId, phone, reservedAt);
            });
        });
    }

    /** For the current transaction only. */
    private static void limitLockWait(JdbcTemplate database, Duration wait) {
        database.queryForObject("SELECT set_config('lock_timeout', ?, true)", String.class, wait.toMillis() + "ms");
    }

    private Outcome apply(String destination, UUID accountId, long expectedVersion, UUID idempotencyKey,
                          ProfileEdit edit, String ssoProvider, AccountMover.Move move) {
        JdbcTemplate shard = shards.get(destination);
        LockedAccount locked = shard.query("""
                SELECT a.company_name, a.address, a.country_of_residence, a.email, a.phone, a.auth_method, a.version,
                       a.display_name, a.city, a.category, a.logo::text AS logo, g.mode
                  FROM provider_account a
                  JOIN shard_account_guard g ON g.account_id = a.account_id
                 WHERE a.account_id = ? AND a.account_status = 'ACTIVE'
                   FOR UPDATE OF a, g
                """, (rs, row) -> new LockedAccount(new AccountRow(rs.getString("company_name"),
                        rs.getString("address"), rs.getString("country_of_residence"), rs.getString("email"),
                        rs.getString("phone"), rs.getString("auth_method"), rs.getLong("version"),
                        rs.getString("display_name"), rs.getString("city"), rs.getString("category"),
                        rs.getString("logo")), rs.getString("mode")),
                accountId).stream().findFirst().orElseThrow(() -> AccountMover.missing(shard, accountId));

        // Checked again under the row lock, for a repeat that raced the first request. A repeat is answered
        // before any other check, so a retry after success never fails on the new version.
        String fingerprint = edit.fingerprint();
        ProfileView repeat = previousResponse(shard, accountId, idempotencyKey, fingerprint);
        if (repeat != null) return new Saved(repeat);

        if (!"SERVING".equals(locked.mode())) throw ProfileFailure.migrating();
        AccountRow current = locked.account();
        if (current.version() != expectedVersion) throw ProfileFailure.versionConflict();
        if (move != null && !edit.countryOfResidence().equals(current.countryOfResidence())) {
            // The source stays exactly as it is, so a failed move leaves the original account.
            return new Fenced(current, mover.fence(shard, move));
        }
        ProfileView saved = save(shard, accountId, current, edit, idempotencyKey, ssoProvider);
        // Not in save(): that also writes the new shard's copy during a move, which publishes after the switch.
        profileEvents.publish(shard, accountId);
        return new Saved(saved);
    }

    /** Writes the edit and its stored response on the shard that holds, or is about to hold, the account. */
    private ProfileView save(JdbcTemplate shard, UUID accountId, AccountRow current, ProfileEdit edit,
                             UUID idempotencyKey, String ssoProvider) {
        String fingerprint = edit.fingerprint();
        AccountRow updated = new AccountRow(
                or(edit.companyName(), current.companyName()), or(edit.addressLine(), current.address()),
                or(edit.countryOfResidence(), current.countryOfResidence()), current.email(),
                or(edit.phone(), current.phone()), current.authMethod(), current.version() + 1,
                current.displayName(), or(edit.city(), current.city()), or(edit.category(), current.category()),
                current.logo());
        shard.update("""
                UPDATE provider_account
                   SET company_name = ?, address = ?, country_of_residence = ?, phone = ?, city = ?, category = ?,
                       version = ?
                 WHERE account_id = ?
                """, updated.companyName(), updated.address(), updated.countryOfResidence(), updated.phone(),
                updated.city(), updated.category(), updated.version(), accountId);
        ProfileView view = view(accountId, updated, "SSO".equals(updated.authMethod()) ? ssoProvider : null);
        shard.update("""
                INSERT INTO profile_edit (account_id, idempotency_key, request_hash, response)
                VALUES (?, ?, ?, CAST(? AS jsonb))
                """, accountId, idempotencyKey, fingerprint, write(view));
        return view;
    }

    /**
     * Returns the time of the reservation this request must finish or release, or null if the account already has the
     * number. A retry renews the time of the reservation it reuses, so the first request can no longer release it.
     */
    private OffsetDateTime reservePhone(UUID accountId, String phone, UUID changeId) {
        var inserted = directory.query("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state, change_id)
                VALUES ('PHONE', ?, ?, 'RESERVED', ?)
                ON CONFLICT (identifier_type, identifier_value) DO NOTHING RETURNING reserved_at
                """, (rs, row) -> rs.getObject("reserved_at", OffsetDateTime.class), phone, accountId, changeId);
        if (!inserted.isEmpty()) return inserted.getFirst();
        var holder = directory.query("""
                SELECT account_id, state, change_id FROM login_directory_entry
                 WHERE identifier_type = 'PHONE' AND identifier_value = ? FOR UPDATE
                """, (rs, row) -> new PhoneHolder(rs.getObject("account_id", UUID.class), rs.getString("state"),
                        rs.getObject("change_id", UUID.class)), phone).stream().findFirst()
                .orElseThrow(ProfileFailure::editInProgress);
        if (!holder.accountId().equals(accountId)) throw ProfileFailure.phoneAlreadyUsed();
        if ("CURRENT".equals(holder.state())) return null;
        if (!changeId.equals(holder.changeId())) throw ProfileFailure.editInProgress();
        return directory.queryForObject("""
                UPDATE login_directory_entry SET reserved_at = now()
                 WHERE identifier_type = 'PHONE' AND identifier_value = ? RETURNING reserved_at
                """, OffsetDateTime.class, phone);
    }

    /**
     * Frees only this number: a request reusing a key shares its change ID with the first request. The time must be
     * the one that was read, so a reservation that a retry has renewed since then stays.
     */
    private void releasePhone(UUID accountId, UUID changeId, String phone, OffsetDateTime reservedAt) {
        directory.update("""
                DELETE FROM login_directory_entry
                 WHERE identifier_type = 'PHONE' AND identifier_value = ? AND account_id = ? AND change_id = ?
                   AND state = 'RESERVED' AND reserved_at = ?
                """, phone, accountId, changeId, reservedAt);
    }

    /** Makes the reserved number the account's sign-in phone and frees the old one. Safe to run twice. */
    private void finishPhone(UUID accountId, UUID changeId, String phone) {
        boolean open = !directory.query("""
                SELECT 1 FROM login_directory_entry
                 WHERE identifier_type = 'PHONE' AND identifier_value = ? AND account_id = ? AND change_id = ?
                   AND state = 'RESERVED' FOR UPDATE
                """, (rs, row) -> 1, phone, accountId, changeId).isEmpty();
        if (!open) return;
        directory.update("""
                DELETE FROM login_directory_entry
                 WHERE identifier_type = 'PHONE' AND account_id = ? AND state = 'CURRENT' AND identifier_value <> ?
                """, accountId, phone);
        directory.update("""
                UPDATE login_directory_entry SET state = 'CURRENT', change_id = NULL
                 WHERE identifier_type = 'PHONE' AND identifier_value = ?
                """, phone);
    }

    /**
     * Every minute: a phone reservation older than five minutes belongs to a request that stopped. If the shard
     * saved that number, the switch is finished; otherwise the number is released. Each run goes on after the last
     * number of a full batch, so reservations that cannot be settled yet do not block the others.
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    synchronized void recoverPhoneChanges() {
        List<OpenChange> open;
        try {
            open = directory.query("""
                    SELECT account_id, change_id, identifier_value, reserved_at FROM login_directory_entry
                     WHERE identifier_type = 'PHONE' AND state = 'RESERVED' AND change_id IS NOT NULL
                       AND reserved_at <= now() - interval '5 minutes'
                       AND (CAST(? AS text) IS NULL OR identifier_value > ?)
                     ORDER BY identifier_value LIMIT ?
                    """, (rs, row) -> new OpenChange(rs.getObject("account_id", UUID.class),
                            rs.getObject("change_id", UUID.class), rs.getString("identifier_value"),
                            rs.getObject("reserved_at", OffsetDateTime.class)),
                    phoneRecoveryCursor, phoneRecoveryCursor, RECOVERY_BATCH_SIZE);
        } catch (DataAccessException e) {
            log.warn("Phone change recovery could not read the directory");
            return;
        }
        phoneRecoveryCursor = open.size() == RECOVERY_BATCH_SIZE ? open.getLast().phone() : null;
        for (OpenChange change : open) {
            try {
                settlePhone(change.accountId(), change.changeId(), change.phone(), change.reservedAt(), RECOVERY_LOCK_WAIT);
            } catch (DataAccessException | TransactionException | ProfileFailure e) {
                log.warn("Phone change {} is still pending", change.changeId());
            }
        }
    }

    private String destination(UUID accountId) {
        return directory.query("""
                SELECT s.destination_ref
                  FROM account_placement p
                  JOIN shard s ON s.shard_id = p.shard_id
                 WHERE p.account_id = ? AND p.status = 'PLACED'
                """, (rs, row) -> rs.getString("destination_ref"), accountId).stream().findFirst()
                .orElseThrow(ProfileFailure::notFound);
    }

    /** The shard a country of residence maps to, as registration resolves it. */
    private String countryDestination(String country) {
        return directory.query("""
                SELECT s.destination_ref
                  FROM country c
                  LEFT JOIN residence_shard_map m ON m.country_code = c.country_code
                  LEFT JOIN shard s ON s.shard_id = m.shard_id OR (m.shard_id IS NULL AND s.is_default)
                 WHERE c.country_code = ?
                """, (rs, row) -> rs.getString("destination_ref"), country).stream().findFirst()
                .orElseThrow(() -> ProfileFailure.validation(List.of(new FieldError("countryOfResidence",
                        "Choose a country of residence from the list."))));
    }

    private JdbcTemplate shard(String destination) {
        JdbcTemplate shard = destination == null ? null : shards.get(destination);
        if (shard == null) throw ProfileFailure.unavailable();
        return shard;
    }

    private String ssoProviderOf(UUID accountId) {
        return directory.query("SELECT issuer FROM sso_identity WHERE account_id = ?",
                (rs, row) -> ssoProvider(rs.getString("issuer")), accountId).stream().findFirst().orElse(null);
    }

    private ProfileView view(UUID accountId, AccountRow account, String ssoProvider) {
        Phone phone = split(account.phone());
        // Until the provider sets a public name, guests see the company name (design §3.1).
        String displayName = account.displayName() != null ? account.displayName() : account.companyName();
        return new ProfileView(accountId, account.version(), account.authMethod(), ssoProvider, account.email(),
                account.companyName(), displayName, phone.countryCode(), phone.number(), account.countryOfResidence(),
                account.address(), account.city(), account.category(), logo(account.logo()), EDITABLE_FIELDS);
    }

    private LogoView logo(String stored) {
        return stored == null ? null : read(stored, LogoView.class);
    }

    private <T> T read(String stored, Class<T> type) {
        try {
            return json.readValue(stored, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored JSON is not a " + type.getSimpleName(), e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot store the profile response", e);
        }
    }

    private static String or(String edited, String current) {
        return edited != null ? edited : current;
    }

    List<CountryView> countries() {
        return directory.query("SELECT country_code, display_name FROM country ORDER BY display_name, country_code",
                (rs, row) -> {
                    String code = rs.getString("country_code");
                    int callingCode = PHONES.getCountryCodeForRegion(code);
                    return new CountryView(code, rs.getString("display_name"), callingCode == 0 ? null : "+" + callingCode);
                });
    }

    /** Maps the stored OIDC issuer to the provider name the page shows; an unknown issuer is null. */
    static String ssoProvider(String issuer) {
        if (issuer == null) return null;
        String value = issuer.toLowerCase(Locale.ROOT);
        if (value.contains("accounts.google.com")) return "GOOGLE";
        if (value.contains("login.microsoftonline.com")) return "MICROSOFT";
        if (value.contains("facebook.com")) return "FACEBOOK";
        return null;
    }

    /**
     * Splits a stored E.164 number into "+84" and "905123456" for the page's two phone inputs. The digits after the
     * dialling code are kept exactly as stored, so the page shows the number the directory uses for sign-in, even for
     * an account saved before registration normalised numbers.
     */
    static Phone split(String e164) {
        try {
            String code = "+" + PHONES.parse(e164, null).getCountryCode();
            if (e164.startsWith(code)) return new Phone(code, e164.substring(code.length()));
        } catch (NumberParseException e) {
            // falls through: shown as stored
        }
        return new Phone("", e164.startsWith("+") ? e164.substring(1) : e164);
    }

    record Phone(String countryCode, String number) {}

    private record AccountRow(String companyName, String address, String countryOfResidence, String email,
                              String phone, String authMethod, long version, String displayName, String city,
                              String category, String logo) {}

    private record LockedAccount(AccountRow account, String mode) {}

    private sealed interface Outcome permits Saved, Fenced {}

    private record Saved(ProfileView view) implements Outcome {}

    /** The account is fenced for a move; the edit is applied on the destination. */
    private record Fenced(AccountRow current, AccountMover.Snapshot snapshot) implements Outcome {}
    private record PhoneHolder(UUID accountId, String state, UUID changeId) {}
    private record OpenChange(UUID accountId, UUID changeId, String phone, OffsetDateTime reservedAt) {}

    /** GET /api/v1/providers/me/profile. city, category and logo are null until the provider sets them. */
    record ProfileView(UUID accountId, long version, String authType, String ssoProvider, String email,
                       String companyName, String displayName, String phoneCountryCode, String phoneNumber,
                       String countryOfResidence, String addressLine, String city, String category, LogoView logo,
                       List<String> editableFields) {}

    /** Stored in provider_account.logo; written by the logo upload (M2-28d). */
    record LogoView(String url, int width, int height, long sizeBytes) {}

    /** GET /api/v1/reference/countries */
    record CountryView(String code, String name, String dialCode) {}

    static final class ProfileFailure extends RuntimeException {
        final HttpStatus status;
        final String code;
        final boolean retryable;
        final List<FieldError> fieldErrors;

        ProfileFailure(HttpStatus status, String code, String message) {
            this(status, code, message, false, List.of());
        }

        ProfileFailure(HttpStatus status, String code, String message, boolean retryable, List<FieldError> fieldErrors) {
            super(message);
            this.status = status;
            this.code = code;
            this.retryable = retryable;
            this.fieldErrors = List.copyOf(fieldErrors);
        }

        static ProfileFailure unauthenticated() {
            return new ProfileFailure(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in to view your profile.");
        }

        /** Also used for an account that is not active, so the response never says whether an ID exists. */
        static ProfileFailure notFound() {
            return new ProfileFailure(HttpStatus.NOT_FOUND, "PROFILE_NOT_FOUND", "No profile was found for this account.");
        }

        static ProfileFailure unavailable() {
            return new ProfileFailure(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE",
                    "Your profile is temporarily unavailable. Try again.", true, List.of());
        }

        static ProfileFailure validation(List<FieldError> errors) {
            return new ProfileFailure(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Check the highlighted fields.",
                    false, errors);
        }

        static ProfileFailure notEditable(List<FieldError> errors) {
            return new ProfileFailure(HttpStatus.FORBIDDEN, "FIELD_NOT_EDITABLE",
                    "One of these fields cannot be changed for your account.", false, errors);
        }

        static ProfileFailure versionRequired() {
            return new ProfileFailure(HttpStatus.PRECONDITION_REQUIRED, "VERSION_REQUIRED",
                    "Send the profile version you edited in If-Match.");
        }

        static ProfileFailure versionConflict() {
            return new ProfileFailure(HttpStatus.CONFLICT, "VERSION_CONFLICT",
                    "Your profile was changed somewhere else. Reload to see the latest version.");
        }

        static ProfileFailure idempotencyConflict() {
            return new ProfileFailure(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This Idempotency-Key was already used for a different edit.");
        }

        static ProfileFailure phoneAlreadyUsed() {
            return new ProfileFailure(HttpStatus.CONFLICT, "PHONE_ALREADY_USED",
                    "This phone number is used by another account.", false,
                    List.of(new FieldError("phone", "This phone number is used by another account.")));
        }

        /** Another edit of this account is switching to the same number right now. */
        static ProfileFailure editInProgress() {
            return new ProfileFailure(HttpStatus.CONFLICT, "EDIT_IN_PROGRESS",
                    "Another change to this profile is still being saved. Try again.", true, List.of());
        }

        static ProfileFailure migrating() {
            return new ProfileFailure(HttpStatus.LOCKED, "ACCOUNT_MIGRATING",
                    "Your account is being moved to its new region. Try again in a few seconds.", true, List.of());
        }

        /** Logo upload (M2-28d): the same codes and messages as the frontend's own checks. */
        static ProfileFailure imageTooLarge() {
            return new ProfileFailure(HttpStatus.PAYLOAD_TOO_LARGE, "IMAGE_TOO_LARGE", "The image must be 5 MB or smaller.");
        }

        static ProfileFailure unsupportedImage() {
            return new ProfileFailure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_IMAGE_TYPE",
                    "Use a JPEG, PNG or WebP image.");
        }

        static ProfileFailure unreadableImage() {
            return new ProfileFailure(HttpStatus.UNPROCESSABLE_ENTITY, "IMAGE_UNREADABLE",
                    "The image could not be read. Use a JPEG, PNG or WebP image.");
        }

        static ProfileFailure imageTooManyPixels() {
            return new ProfileFailure(HttpStatus.UNPROCESSABLE_ENTITY, "IMAGE_UNREADABLE",
                    "The image is too large to process. Use one under 50 megapixels.");
        }

        static ProfileFailure tooManyJpegSegments() {
            return new ProfileFailure(HttpStatus.UNPROCESSABLE_ENTITY, "IMAGE_UNREADABLE",
                    "The JPEG has too many metadata segments to process. Save it again without its metadata, "
                            + "or use a PNG.");
        }

        static ProfileFailure tooManyJpegScans() {
            return new ProfileFailure(HttpStatus.UNPROCESSABLE_ENTITY, "IMAGE_UNREADABLE",
                    "The JPEG has too many scans to process. Save it again as a standard JPEG, or use a PNG.");
        }

        static ProfileFailure animatedImage() {
            return new ProfileFailure(HttpStatus.UNPROCESSABLE_ENTITY, "IMAGE_UNREADABLE",
                    "Animated images are not supported. Use a still JPEG, PNG or WebP image.");
        }

        static ProfileFailure logoBusy() {
            return new ProfileFailure(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE",
                    "Logo uploads are busy right now. Try again.", true, List.of());
        }

        static ProfileFailure logoMissing() {
            return validation(List.of(new FieldError("file", "Choose an image to upload.")));
        }

    }
}
