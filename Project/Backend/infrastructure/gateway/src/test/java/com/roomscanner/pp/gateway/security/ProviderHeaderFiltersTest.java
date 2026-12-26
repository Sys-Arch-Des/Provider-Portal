package com.roomscanner.pp.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.roomscanner.pp.gateway.error.ErrorResponses;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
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

    private final ApplicationContextRunner devProfileRunner =
            contextRunner.withInitializer(context -> context.getEnvironment().setActiveProfiles("dev"));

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
    void withoutTheDevProfileNoFilterSetsTheHeader() {
        contextRunner.withPropertyValues("pp.gateway.dev-provider-id=" + DEV_ID).run(context ->
                assertThat(context).hasSingleBean(StripProviderHeaderFilter.class).doesNotHaveBean(DevProviderHeaderFilter.class));
    }

    @Test
    void withTheDevProfileTheConfiguredProviderReplacesWhatTheClientSent() {
        devProfileRunner.withPropertyValues("pp.gateway.dev-provider-id=" + DEV_ID)
                .run(context -> {
                    var dev = context.getBean(DevProviderHeaderFilter.class);
                    var strip = context.getBean(StripProviderHeaderFilter.class);
                    assertThat(dev.getOrder()).isGreaterThan(strip.getOrder());

                    var afterStrip = run(strip, request().header("X-Provider-Id", CLIENT_ID));
                    var reached = run(dev, request().headers(afterStrip.getRequest().getHeaders()));
                    assertThat(reached.getRequest().getHeaders().get("X-Provider-Id")).containsExactly(DEV_ID);
                });
    }

    /** With the dev profile there is no login, so the test provider is used instead of a token. */
    @Test
    void theSessionCheckRunsUnlessTheDevProfileIsActive() {
        var checked = contextRunner.withUserConfiguration(SessionCheckFilter.class)
                .withBean(SessionClient.class, () -> mock(SessionClient.class))
                .withBean(ErrorResponses.class, () -> mock(ErrorResponses.class))
                .withPropertyValues("pp.gateway.dev-provider-id=" + DEV_ID);

        checked.run(context -> assertThat(context).hasSingleBean(SessionCheckFilter.class));
        checked.withInitializer(context -> context.getEnvironment().setActiveProfiles("dev"))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SessionCheckFilter.class));
    }

    @Test
    void theDevProfileNeedsAValidUuid() {
        assertThatThrownBy(() -> new DevProviderHeaderFilter("not-a-uuid")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DevProviderHeaderFilter("")).isInstanceOf(IllegalStateException.class);
        devProfileRunner.run(context -> assertThat(context).hasFailed());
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
