package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.net.MalformedURLException;
import java.time.Clock;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;

class GoogleSettingsTest {
    private static final String CALLBACK = "https://portal.example.test/api/v1/auth/google/callback";

    @ParameterizedTest
    @ValueSource(strings = {
            "https://portal.example.test/another/path",
            "https://portal.example.test/api/v1/auth/google/callback?next=1",
            "https://portal.example.test/api/v1/auth/google/callback#next",
            "https://user@portal.example.test/api/v1/auth/google/callback",
            "ftp://portal.example.test/api/v1/auth/google/callback",
            "/api/v1/auth/google/callback"})
    void unusableCallbackAddressStopsTheServiceFromStarting(String callback) {
        assertThatIllegalArgumentException().isThrownBy(() -> settings("client", "secret", callback))
                .withMessageStartingWith("Google callback URL must be");
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
            '', secret, https://portal.example.test/api/v1/auth/google/callback
            client, '', https://portal.example.test/api/v1/auth/google/callback
            client, secret, ''
            """)
    void googleSignInStaysOffUntilEverySettingIsThere(String clientId, String clientSecret, String callback) {
        assertThat(settings(clientId, clientSecret, callback).configured()).isFalse();
        assertThat(settings("client", "secret", CALLBACK).configured()).isTrue();
    }

    @Test
    void clientSecretIsLeftOutOfDiagnostics() {
        assertThat(settings("client", "client-secret-value", CALLBACK).toString()).contains("client", CALLBACK)
                .doesNotContain("client-secret-value");
    }

    @Test
    void browserCookieTravelsOnlyOverHttpsWhereThePortalUsesHttps() throws Exception {
        assertThat(startCookie(CALLBACK)).contains("; Secure", "HttpOnly");
        assertThat(startCookie(FakeGoogle.CALLBACK)).doesNotContain("Secure").contains("HttpOnly");
    }

    @Test
    void nobodyIsSentToGoogleWhileSessionsCannotBeCreated() throws Exception {
        var google = service(settings("client", "secret", CALLBACK), new SessionTokens("", "", Clock.systemUTC()));
        assertThatThrownBy(google::start).isInstanceOfSatisfying(RegistrationFailure.class,
                failure -> assertThat(failure.code).isEqualTo("TEMPORARILY_UNAVAILABLE"));
    }

    private static String startCookie(String callback) throws MalformedURLException {
        var settings = settings("client", "secret", callback);
        var google = service(settings, new SessionTokens(TestKeys.random(), TestKeys.random(), Clock.systemUTC()));
        return new GoogleSignInController(google, null, settings).start().getHeaders().getFirst(HttpHeaders.SET_COOKIE);
    }

    private static GoogleSignInService service(GoogleProperties settings, SessionTokens tokens) throws MalformedURLException {
        var secrets = new RegistrationSecrets("", NoOpPasswordEncoder.getInstance());
        return new GoogleSignInService(new GoogleClient(settings, Clock.systemUTC()), tokens, null, null, secrets,
                mock(DataSource.class), Clock.systemUTC());
    }

    private static GoogleProperties settings(String clientId, String clientSecret, String callback) {
        return new GoogleProperties(clientId, clientSecret, callback, "https://accounts.google.com/o/oauth2/v2/auth",
                "https://oauth2.googleapis.com/token", "https://www.googleapis.com/oauth2/v3/certs");
    }
}
