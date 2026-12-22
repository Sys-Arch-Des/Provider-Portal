package com.roomscanner.pp.account;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Reads the signed-in provider's profile (PP-PROFILE-S01, U01) and the country reference list (M2-28a).
 * The directory says which shard holds the account; the profile is then read from that shard only.
 */
@Service
final class ProfileService {
    /** Fields the account record stores and the allowed-edit matrix lets both LOCAL and SSO accounts change (design §5.3). */
    private static final List<String> EDITABLE_FIELDS =
            List.of("companyName", "phone", "countryOfResidence", "addressLine", "city", "category");
    private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();

    private final JdbcTemplate directory;
    private final Map<String, JdbcTemplate> shards;
    private final ObjectMapper json;

    ProfileService(@Qualifier("directoryDataSource") DataSource directory,
                   @Qualifier("shard1DataSource") DataSource shard1,
                   @Qualifier("shard2DataSource") DataSource shard2,
                   ObjectMapper json) {
        this.json = json;
        this.directory = new JdbcTemplate(directory);
        shards = Map.of("shard-1", new JdbcTemplate(shard1), "shard-2", new JdbcTemplate(shard2));
    }

    ProfileView profile(UUID accountId) {
        String destination = directory.query("""
                SELECT s.destination_ref
                  FROM account_placement p
                  JOIN shard s ON s.shard_id = p.shard_id
                 WHERE p.account_id = ? AND p.status = 'PLACED'
                """, (rs, row) -> rs.getString("destination_ref"), accountId).stream().findFirst()
                .orElseThrow(ProfileFailure::notFound);
        JdbcTemplate shard = shards.get(destination);
        if (shard == null) throw ProfileFailure.unavailable();

        // FENCED rows are still served: reads keep working from the source shard during a move (design §6).
        AccountRow account = shard.query("""
                SELECT a.company_name, a.address, a.country_of_residence, a.email, a.phone, a.auth_method, a.version,
                       a.display_name, a.city, a.category, a.logo::text AS logo
                  FROM provider_account a
                  JOIN shard_account_guard g ON g.account_id = a.account_id
                 WHERE a.account_id = ? AND a.account_status = 'ACTIVE' AND g.mode IN ('SERVING', 'FENCED')
                """, (rs, row) -> new AccountRow(rs.getString("company_name"), rs.getString("address"),
                        rs.getString("country_of_residence"), rs.getString("email"), rs.getString("phone"),
                        rs.getString("auth_method"), rs.getLong("version"), rs.getString("display_name"),
                        rs.getString("city"), rs.getString("category"), rs.getString("logo")),
                accountId).stream().findFirst().orElseThrow(ProfileFailure::notFound);

        String ssoProvider = "SSO".equals(account.authMethod())
                ? directory.query("SELECT issuer FROM sso_identity WHERE account_id = ?",
                        (rs, row) -> ssoProvider(rs.getString("issuer")), accountId).stream().findFirst().orElse(null)
                : null;
        Phone phone = split(account.phone());
        // Until the provider sets a public name, guests see the company name (design §3.1).
        String displayName = account.displayName() != null ? account.displayName() : account.companyName();
        return new ProfileView(accountId, account.version(), account.authMethod(), ssoProvider, account.email(),
                account.companyName(), displayName, phone.countryCode(), phone.number(), account.countryOfResidence(),
                account.address(), account.city(), account.category(), logo(account.logo()), EDITABLE_FIELDS);
    }

    private LogoView logo(String stored) {
        if (stored == null) return null;
        try {
            return json.readValue(stored, LogoView.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored logo is not a LogoView", e);
        }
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

        ProfileFailure(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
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
                    "Your profile is temporarily unavailable. Try again.");
        }
    }
}
