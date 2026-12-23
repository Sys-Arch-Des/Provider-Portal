package com.roomscanner.pp.rating.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roomscanner.pp.messaging.ReplyError;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.rating.cp.RatingStatistics;
import com.roomscanner.pp.rating.cp.RatingStatistics.Metric;
import com.roomscanner.pp.rating.cp.RatingStatistics.PresetOption;
import com.roomscanner.pp.rating.cp.RatingStatistics.Subcategory;
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import com.roomscanner.pp.rating.cp.ReviewListResult;
import com.roomscanner.pp.rating.cp.ReviewListSource;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * M2-51a: {@code GET /api/v1/ratings/summary} on a fake CP-02 client (no Kafka, no CP, no Team 14 password).
 * The figures in the fake follow the contract's CP-02 example.
 */
@WebMvcTest(controllers = RatingController.class, properties = "eureka.client.enabled=false")
class RatingControllerTest {

    private static final String SUMMARY = "/api/v1/ratings/summary";

    @Autowired
    MockMvc mvc;

    @Autowired
    FakeRatings cp;

    @Autowired
    WebMvcProperties mvcSettings;

    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();

    @BeforeEach
    void reset() {
        cp.answers.clear();
        cp.asked.clear();
        cp.closed = false;
    }

    @Test
    void showsOverallAndTheThreeTopicsWithPresetPercentagesExactlyAsCpSentThem() throws Exception {
        cp.answers.put(providerA, found(statsOf(providerA)));

        summary(providerA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.providerId").value(providerA.toString()))
                .andExpect(jsonPath("$.overall.average").value(4.25))
                .andExpect(jsonPath("$.overall.count").value(12))
                .andExpect(jsonPath("$.subcategories.SERVICE.average").value(4.5))
                .andExpect(jsonPath("$.subcategories.SERVICE.count").value(12))
                .andExpect(jsonPath("$.subcategories.FRIENDLINESS.average").value(4.0))
                .andExpect(jsonPath("$.subcategories.ROOM.average").value(3.75))
                .andExpect(jsonPath("$.subcategories.SERVICE.presetOptions[0].optionId").value("SERVICE_FAST_CHECKIN"))
                .andExpect(jsonPath("$.subcategories.SERVICE.presetOptions[0].label").value("Fast check-in"))
                .andExpect(jsonPath("$.subcategories.SERVICE.presetOptions[0].starGroup").value("4-5"))
                .andExpect(jsonPath("$.subcategories.SERVICE.presetOptions[0].count").value(4))
                // CP's percentage uses CP's denominator (D8): 4 of 12 is shown as CP's 33.3, not recalculated.
                .andExpect(jsonPath("$.subcategories.SERVICE.presetOptions[0].percentage").value(33.3))
                .andExpect(jsonPath("$.subcategories.SERVICE.presetOptions[1].percentage").value(8.4));
        assertThat(cp.asked).containsExactly(providerA);
    }

    @Test
    void aProviderOnlyEverGetsItsOwnFigures() throws Exception {
        cp.answers.put(providerA, found(statsOf(providerA)));
        cp.answers.put(providerB, found(noRatings(providerB)));

        // Another provider's ID in the query is ignored: only the Gateway's header picks the provider.
        summary(get(SUMMARY).param("providerId", providerA.toString()).header("X-Provider-Id", providerB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.providerId").value(providerB.toString()))
                .andExpect(jsonPath("$.overall.count").value(0));
        assertThat(cp.asked).containsExactly(providerB);
    }

    @Test
    void noRatingsYetIsA200WithCountZeroAndANullAverage() throws Exception {
        cp.answers.put(providerA, found(noRatings(providerA)));

        summary(providerA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overall.count").value(0))
                .andExpect(jsonPath("$.overall.average").value(nullValue()))
                .andExpect(content().string(containsString("\"overall\":{\"average\":null,\"count\":0}")))
                .andExpect(jsonPath("$.subcategories.ROOM.count").value(0))
                .andExpect(jsonPath("$.subcategories.ROOM.average").value(nullValue()))
                .andExpect(jsonPath("$.subcategories.ROOM.presetOptions").isEmpty());
    }

    @Test
    void cpNotAnsweringIsA503AndNeverShownAsNoRatings() throws Exception {
        cp.answers.put(providerA, CompletableFuture.completedFuture(
                new RatingStatsResult.Unavailable(UUID.randomUUID().toString(), "CP did not reply after 4 attempts")));

        summary(providerA)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.retryable").value(true))
                .andExpect(jsonPath("$.error.message").value(RatingController.RATINGS_UNAVAILABLE))
                .andExpect(jsonPath("$.overall").doesNotExist());
    }

    @Test
    void cpRefusingIsA502WithCpsCodeButPpsOwnMessage() throws Exception {
        cp.answers.put(providerA, CompletableFuture.completedFuture(new RatingStatsResult.Refused(
                UUID.randomUUID().toString(), new ReplyError("VALIDATION_ERROR", "metrics must not be empty", false))));

        summary(providerA)
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.message").value(RatingController.RATINGS_REFUSED))
                .andExpect(jsonPath("$.error.retryable").value(false))
                // CP's internal text is logged, never sent to the browser.
                .andExpect(content().string(not(containsString("metrics must not be empty"))));
    }

    @Test
    void aClosedClientIsA503() throws Exception {
        cp.closed = true;

        mvc.perform(get(SUMMARY).header("X-Provider-Id", providerA))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.message").value(RatingController.RATINGS_UNAVAILABLE))
                .andExpect(jsonPath("$.error.retryable").value(true));
    }

    @Test
    void theAsyncTimeoutOutlastsD1sFourAttempts() {
        // A shorter timeout would answer 503 while CP's reply to the last resend is still on its way.
        Duration d1 = RetryPolicy.DEFAULT.replyTimeout().multipliedBy(RetryPolicy.DEFAULT.maxAttempts());
        assertThat(mvcSettings.getAsync().getRequestTimeout()).isGreaterThan(d1);
    }

    @Test
    void aRequestThatOutlivesTheAsyncTimeoutIsA503() throws Exception {
        cp.answers.put(providerA, new CompletableFuture<>()); // CP never answers

        MvcResult started = mvc.perform(get(SUMMARY).header("X-Provider-Id", providerA))
                .andExpect(request().asyncStarted()).andReturn();
        timeOut(started);

        mvc.perform(asyncDispatch(started))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.message").value(RatingController.RATINGS_UNAVAILABLE))
                .andExpect(jsonPath("$.error.retryable").value(true));
    }

    @Test
    void withoutAValidProviderHeaderCpIsNotAsked() throws Exception {
        mvc.perform(get(SUMMARY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mvc.perform(get(SUMMARY).header("X-Provider-Id", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        assertThat(cp.asked).isEmpty();
    }

    @Test
    void theTopicsComeInTheOrderOfTheScreen() throws Exception {
        cp.answers.put(providerA, found(statsOf(providerA)));

        summary(providerA).andExpect(jsonPath("$.subcategories.*.average", contains(4.5, 4.0, 3.75)));
    }

    // ---- Helpers ----

    private ResultActions summary(UUID provider) throws Exception {
        return summary(get(SUMMARY).header("X-Provider-Id", provider));
    }

    /** The controller answers asynchronously (CP-02 can take up to four 5 s attempts), so dispatch the result. */
    private ResultActions summary(MockHttpServletRequestBuilder call) throws Exception {
        MvcResult started = mvc.perform(call).andExpect(request().asyncStarted()).andReturn();
        return mvc.perform(asyncDispatch(started));
    }

    /** What the servlet container does when {@code spring.mvc.async.request-timeout} runs out. */
    static void timeOut(MvcResult started) throws Exception {
        MockAsyncContext async = (MockAsyncContext) started.getRequest().getAsyncContext();
        for (AsyncListener listener : async.getListeners()) {
            listener.onTimeout(new AsyncEvent(async));
        }
    }

    private static CompletableFuture<RatingStatsResult> found(RatingStatistics statistics) {
        return CompletableFuture.completedFuture(new RatingStatsResult.Found(UUID.randomUUID().toString(), statistics));
    }

    /** CP sends the subcategories in any order; the API puts them in the screen's order. */
    private static RatingStatistics statsOf(UUID provider) {
        return new RatingStatistics(provider.toString(), new Metric(new BigDecimal("4.25"), 12), Map.of(
                "ROOM", new Subcategory(new BigDecimal("3.75"), 12, List.of()),
                "SERVICE", new Subcategory(new BigDecimal("4.5"), 12, List.of(
                        new PresetOption("SERVICE_FAST_CHECKIN", "Fast check-in", "4-5", 4, new BigDecimal("33.3")),
                        new PresetOption("SERVICE_SLOW_REPLY", "Slow replies", "1-2", 1, new BigDecimal("8.4")))),
                "FRIENDLINESS", new Subcategory(new BigDecimal("4.0"), 12, List.of())));
    }

    private static RatingStatistics noRatings(UUID provider) {
        Subcategory none = new Subcategory(null, 0, List.of());
        return new RatingStatistics(provider.toString(), new Metric(null, 0),
                Map.of("SERVICE", none, "FRIENDLINESS", none, "ROOM", none));
    }

    /** Fake CP-02 client: answers per provider and records who was asked. */
    static class FakeRatings implements RatingStatsSource {

        final Map<UUID, CompletableFuture<RatingStatsResult>> answers = new ConcurrentHashMap<>();
        final List<UUID> asked = new CopyOnWriteArrayList<>();
        volatile boolean closed;

        @Override
        public CompletableFuture<RatingStatsResult> fetch(UUID providerId) {
            if (closed) {
                throw new IllegalStateException("client closed");
            }
            asked.add(providerId);
            return answers.getOrDefault(providerId, CompletableFuture.completedFuture(
                    new RatingStatsResult.Unavailable(UUID.randomUUID().toString(), "no answer set in the test")));
        }
    }

    @TestConfiguration
    static class FakeCp {

        @Bean
        FakeRatings fakeRatings() {
            return new FakeRatings();
        }

        /** The review list is tested in ReviewListApiTest; here it only has to exist. */
        @Bean
        ReviewListSource unusedReviews() {
            return (provider, cursor, limit) -> CompletableFuture.completedFuture(
                    new ReviewListResult.Unavailable(UUID.randomUUID().toString(), "not used here"));
        }
    }
}
