package com.roomscanner.pp.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.roomscanner.pp.gateway.error.ErrorResponses;
import com.roomscanner.pp.gateway.ratelimit.RateLimits;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class ProviderHeaderFiltersTest {

    private static final String DEV_ID = "11111111-1111-1111-1111-111111111111";
    private static final String CLIENT_ID = "99999999-9999-9999-9999-999999999999";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(StripProviderHeaderFilter.class, DevProviderHeaderFilter.class);

    private final ApplicationContextRunner devIdentityRunner = withProfiles("dev")
            .withPropertyValues("pp.gateway.dev-identity-enabled=true");

    @Test
    void aClientSentProviderIdNeverReachesTheService() {
        var reached = run(new StripProviderHeaderFilter(),
                request().header("X-Provider-Id", CLIENT_ID).header("Accept", "application/json"));

        assertThat(reached.getRequest().getHeaders().containsKey("X-Provider-Id")).isFalse();
        assertThat(reached.getRequest().getHeaders().getFirst("Accept")).isEqualTo("application/json");
    }

    @Test
    void everyCopyOfTheHeaderIsDropped() {
        var reached = run(new StripProviderHeaderFilter(), request().header("x-provider-id", CLIENT_ID, DEV_ID));

        assertThat(reached.getRequest().getHeaders().containsKey("X-Provider-Id")).isFalse();
    }

    @Test
    void withDevIdentityOnTheConfiguredProviderReplacesWhatTheClientSent() {
        devIdentityRunner.withPropertyValues("pp.gateway.dev-provider-id=" + DEV_ID)
                .run(context -> {
                    var dev = context.getBean(DevProviderHeaderFilter.class);
                    var strip = context.getBean(StripProviderHeaderFilter.class);
                    assertThat(dev.getOrder()).isGreaterThan(strip.getOrder());

                    var afterStrip = run(strip, request().header("X-Provider-Id", CLIENT_ID));
                    var reached = run(dev, request().headers(afterStrip.getRequest().getHeaders()));
                    assertThat(reached.getRequest().getHeaders().get("X-Provider-Id")).containsExactly(DEV_ID);
                });
    }

    /** Exactly one of the two filters is there, so a request is never left both unchecked and without a provider. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "dev         | true  | true",
            "dev         | false | false",
            "dev         | ''    | false",
            "dev         | yes   | false",
            "''          | true  | false",
            "''          | false | false",
            "staging     | true  | false"})
    void theTestProviderReplacesTheSessionCheckOnlyWithTheDevProfileAndTheSwitch(String profile, String enabled, boolean devIdentity) {
        withProfiles(profile).withUserConfiguration(SessionCheckFilter.class)
                .withBean(SessionClient.class, () -> mock(SessionClient.class))
                .withBean(RateLimits.class, () -> mock(RateLimits.class))
                .withBean(ErrorResponses.class, () -> mock(ErrorResponses.class))
                .withPropertyValues("pp.gateway.dev-provider-id=" + DEV_ID, "pp.gateway.dev-identity-enabled=" + enabled)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBeansOfType(DevProviderHeaderFilter.class)).hasSize(devIdentity ? 1 : 0);
                    assertThat(context.getBeansOfType(SessionCheckFilter.class)).hasSize(devIdentity ? 0 : 1);
                });
    }

    @Test
    void devIdentityNeedsAValidUuid() {
        assertThatThrownBy(() -> new DevProviderHeaderFilter("not-a-uuid")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DevProviderHeaderFilter("")).isInstanceOf(IllegalStateException.class);
        devIdentityRunner.run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner withProfiles(String... profiles) {
        return contextRunner.withInitializer(context -> context.getEnvironment()
                .setActiveProfiles(Stream.of(profiles).filter(profile -> !profile.isEmpty()).toArray(String[]::new)));
    }

    private static MockServerHttpRequest.BaseBuilder<?> request() {
        return MockServerHttpRequest.get("/api/v1/bookings");
    }

    /** Runs one filter and returns the exchange the next step in the chain received. */
    private static ServerWebExchange run(GlobalFilter filter, MockServerHttpRequest.BaseBuilder<?> request) {
        var received = new AtomicReference<ServerWebExchange>();
        GatewayFilterChain chain = exchange -> {
            received.set(exchange);
            return Mono.empty();
        };
        filter.filter(MockServerWebExchange.from(request), chain).block();
        return received.get();
    }
}
