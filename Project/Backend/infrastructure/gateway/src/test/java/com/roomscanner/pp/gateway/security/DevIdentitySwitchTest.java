package com.roomscanner.pp.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * M2-33b: the test provider replaces the token check only with both the {@code dev} profile and
 * {@code DEV_IDENTITY_ENABLED=true}. The real routes and filters run with the variables a deployment would set, and
 * stub servers stand in for Account Service and Room Service.
 */
class DevIdentitySwitchTest {

    private static final String DEV_PROVIDER = "11111111-1111-1111-1111-111111111111";
    private static final String ACCOUNT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String SPOOFED_ID = "99999999-9999-9999-9999-999999999999";
    private static final String BRANCHES = "/api/v1/branches";

    private static final StubService account = new StubService();
    private static final StubService room = new StubService();

    @DynamicPropertySource
    static void stubsAreTheRegisteredInstances(DynamicPropertyRegistry registry) {
        registry.add("eureka.client.enabled", () -> false);
        registry.add("DEV_PROVIDER_ID", () -> DEV_PROVIDER);
        registry.add("spring.cloud.discovery.client.simple.instances.account-service[0].uri", account::uri);
        registry.add("spring.cloud.discovery.client.simple.instances.room-service[0].uri", room::uri);
    }

    @BeforeEach
    void reset() {
        account.answer(200, "{\"accountId\":\"%s\"}".formatted(ACCOUNT_ID));
        room.answer(200, "[]");
    }

    @AfterAll
    static void stop() {
        account.stop();
        room.stop();
    }

    @Nested
    @ActiveProfiles("dev")
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "DEV_IDENTITY_ENABLED=true")
    class ProfileAndSwitch extends Gateway {

        @Test
        void everyRequestComesFromTheTestProviderWithoutAToken() {
            assertThat(get(BRANCHES, null)).isEqualTo(200);

            assertThat(account.received()).isEmpty();
            assertThat(providersSeenBy(room)).containsExactly(DEV_PROVIDER);
        }
    }

    @Nested
    @ActiveProfiles("dev")
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    class ProfileWithoutTheSwitch extends TokenNeeded {
    }

    /** A staging machine whose .env was copied from a developer's. */
    @Nested
    @ActiveProfiles("staging")
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "DEV_IDENTITY_ENABLED=true")
    class SwitchOnStaging extends TokenNeeded {
    }

    abstract static class TokenNeeded extends Gateway {

        @Test
        void aRequestWithoutATokenGets401AndGoesNowhere() {
            assertThat(get(BRANCHES, null)).isEqualTo(401);

            assertThat(room.received()).isEmpty();
        }

        @Test
        void theServiceSeesTheVerifiedAccountAndNotTheSpoofedOrTestProvider() {
            assertThat(get(BRANCHES, "Bearer good-token")).isEqualTo(200);

            assertThat(providersSeenBy(room)).containsExactly(ACCOUNT_ID);
        }
    }

    /** What holds with any settings. Every request also carries a spoofed provider ID. */
    abstract static class Gateway {

        @Autowired
        private TestRestTemplate rest;

        @ParameterizedTest
        @ValueSource(strings = {"/api/account/register", "/api/account/activate", "/api/v1/auth/login"})
        void registrationActivationAndLoginArePublic(String path) {
            assertThat(get(path, null)).isEqualTo(200);

            assertThat(account.received()).singleElement().satisfies(request -> assertThat(request.path()).isEqualTo(path));
            assertThat(providersSeenBy(account)).doesNotContain(SPOOFED_ID);
        }

        int get(String path, String authorization) {
            rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
            var headers = new HttpHeaders();
            headers.set("X-Provider-Id", SPOOFED_ID);
            if (authorization != null) headers.set("Authorization", authorization);
            return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class).getStatusCode().value();
        }

        static List<String> providersSeenBy(StubService service) {
            assertThat(service.received()).hasSize(1);
            return service.received().getFirst().headers().getAll("X-Provider-Id");
        }
    }
}
