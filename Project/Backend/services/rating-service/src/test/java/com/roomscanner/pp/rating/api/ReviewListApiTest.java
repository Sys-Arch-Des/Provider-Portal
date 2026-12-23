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
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import com.roomscanner.pp.rating.cp.ReviewListResult;
import com.roomscanner.pp.rating.cp.ReviewListSource;
import com.roomscanner.pp.rating.cp.ReviewPage;
import com.roomscanner.pp.rating.cp.ReviewPage.Review;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * M2-51b: {@code GET /api/v1/ratings/reviews} on a fake CP-03 client that serves two pages (no Kafka, no CP, no Team
 * 14 password). The reviews follow the contract's CP-03 example.
 */
@WebMvcTest(controllers = RatingController.class, properties = "eureka.client.enabled=false")
class ReviewListApiTest {

    private static final String REVIEWS = "/api/v1/ratings/reviews";

    @Autowired
    MockMvc mvc;

    @Autowired
    FakeReviews cp;

    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();

    private static final Review FIRST = new Review("rev-1", "Guest A", 5, "Easy check-in.",
            Instant.parse("2026-11-18T09:00:00Z"));
    private static final Review SECOND = new Review("rev-2", "Guest B", 3, null, Instant.parse("2026-11-17T08:00:00Z"));
    private static final Review THIRD = new Review("rev-3", "Guest C", 4, "Quiet room.",
            Instant.parse("2026-11-10T07:00:00Z"));

    @BeforeEach
    void reset() {
        cp.pages.clear();
        cp.refusals.clear();
        cp.asked.clear();
        cp.closed = false;
        cp.never = false;
    }

    @Test
    void theFirstPagePassesCpsApprovedFieldsAndCursorThrough() throws Exception {
        cp.pages.put(providerA + "|null", page(List.of(FIRST, SECOND), "page-2"));

        reviews(get(REVIEWS).header("X-Provider-Id", providerA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].reviewId", contains("rev-1", "rev-2")))
                .andExpect(jsonPath("$.items[0].customerName").value("Guest A"))
                .andExpect(jsonPath("$.items[0].overall").value(5))
                .andExpect(jsonPath("$.items[0].comment").value("Easy check-in."))
                .andExpect(jsonPath("$.items[0].createdAt").value("2026-11-18T09:00:00Z"))
                .andExpect(jsonPath("$.items[1].comment").value(nullValue()))
                .andExpect(jsonPath("$.nextCursor").value("page-2"))
                // Only the contract's fields: no statistics or anything else derived from the page.
                .andExpect(jsonPath("$.items[0].*", org.hamcrest.Matchers.hasSize(5)))
                .andExpect(jsonPath("$.count").doesNotExist())
                .andExpect(jsonPath("$.average").doesNotExist());
        assertThat(cp.asked).containsExactly(new Asked(providerA, null, 10));
    }

    @Test
    void theNextPageSendsCpsCursorBackAndTheEmptyLastPageIsA200() throws Exception {
        cp.pages.put(providerA + "|page-2", page(List.of(THIRD), "page-3"));
        cp.pages.put(providerA + "|page-3", page(List.of(), null));

        reviews(get(REVIEWS).param("cursor", "page-2").param("limit", "2").header("X-Provider-Id", providerA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].reviewId", contains("rev-3")))
                .andExpect(jsonPath("$.nextCursor").value("page-3"));
        reviews(get(REVIEWS).param("cursor", "page-3").param("limit", "2").header("X-Provider-Id", providerA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextCursor").value(nullValue()))
                .andExpect(content().string(containsString("\"nextCursor\":null")));
        assertThat(cp.asked).containsExactly(new Asked(providerA, "page-2", 2), new Asked(providerA, "page-3", 2));
    }

    @Test
    void theItemsAreExactlyCpsActiveReviewsWithNothingFilteredOrAdded() throws Exception {
        // CP returns active reviews only (archived ones are excluded at CP, contract CP-03). PP shows the page as is.
        cp.pages.put(providerA + "|null", page(List.of(FIRST, SECOND, THIRD), null));

        reviews(get(REVIEWS).header("X-Provider-Id", providerA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].reviewId", contains("rev-1", "rev-2", "rev-3")));
    }

    @Test
    void anotherProvidersCursorStillOnlyAsksForTheSignedInProvider() throws Exception {
        cp.pages.put(providerB + "|page-2", page(List.of(), null));

        // A cursor taken from A's list, a providerId in the query: the provider is still the header's B.
        reviews(get(REVIEWS).param("cursor", "page-2").param("providerId", providerA.toString())
                .header("X-Provider-Id", providerB))
                .andExpect(status().isOk());
        assertThat(cp.asked).extracting(Asked::provider).containsOnly(providerB);
    }

    @Test
    void cpNotAnsweringIsA503AndNeverAnEmptyList() throws Exception {
        reviews(get(REVIEWS).header("X-Provider-Id", providerA)) // no page set: the fake answers Unavailable
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.retryable").value(true))
                .andExpect(jsonPath("$.error.message").value(RatingController.REVIEWS_UNAVAILABLE))
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test
    void cpRefusingTheCursorIsA400AndAnyOtherRefusalA502WithPpsOwnMessages() throws Exception {
        cp.refusals.put(providerA + "|stale", new ReplyError("VALIDATION_ERROR", "shard 3 cursor decode failed", false));
        cp.refusals.put(providerA + "|null", new ReplyError("REVIEW_TOO_LARGE", "page exceeds 1 MB on shard 3", false));

        reviews(get(REVIEWS).param("cursor", "stale").header("X-Provider-Id", providerA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.message").value("The Customer Portal did not accept this cursor or limit"))
                .andExpect(jsonPath("$.items").doesNotExist());
        reviews(get(REVIEWS).header("X-Provider-Id", providerA))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("REVIEW_TOO_LARGE"))
                .andExpect(jsonPath("$.error.message").value(RatingController.REVIEWS_REFUSED))
                .andExpect(jsonPath("$.error.retryable").value(false))
                .andExpect(jsonPath("$.items").doesNotExist())
                // CP's internal text is logged, never sent to the browser.
                .andExpect(content().string(not(containsString("shard 3"))));
    }

    @Test
    void aBlankCursorIsRefusedAndA512CharacterCursorStillGoesToCp() throws Exception {
        String longest = "c".repeat(512); // the agreed limit, written out: lowering the cap must fail this test
        cp.pages.put(providerA + "|" + longest, page(List.of(), null));

        mvc.perform(get(REVIEWS).param("cursor", "   ").header("X-Provider-Id", providerA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        reviews(get(REVIEWS).param("cursor", longest).header("X-Provider-Id", providerA))
                .andExpect(status().isOk());
        assertThat(cp.asked).extracting(Asked::cursor).containsExactly(longest);
    }

    @Test
    void aClosedClientIsA503ThatSaysReviews() throws Exception {
        cp.closed = true;

        mvc.perform(get(REVIEWS).header("X-Provider-Id", providerA))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.message").value(RatingController.REVIEWS_UNAVAILABLE))
                .andExpect(jsonPath("$.error.retryable").value(true));
    }

    @Test
    void aRequestThatOutlivesTheAsyncTimeoutIsA503ThatSaysReviews() throws Exception {
        cp.never = true;

        MvcResult started = mvc.perform(get(REVIEWS).header("X-Provider-Id", providerA))
                .andExpect(request().asyncStarted()).andReturn();
        RatingControllerTest.timeOut(started);

        mvc.perform(asyncDispatch(started))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.message").value(RatingController.REVIEWS_UNAVAILABLE))
                .andExpect(jsonPath("$.error.retryable").value(true));
    }

    @Test
    void limitsOneAndFiftyAreAcceptedAndAnythingElseIsRefusedBeforeCpIsAsked() throws Exception {
        cp.pages.put(providerA + "|null", page(List.of(), null));

        reviews(get(REVIEWS).param("limit", "1").header("X-Provider-Id", providerA)).andExpect(status().isOk());
        reviews(get(REVIEWS).param("limit", "50").header("X-Provider-Id", providerA)).andExpect(status().isOk());
        for (String bad : List.of("0", "51", "-1", "ten")) {
            mvc.perform(get(REVIEWS).param("limit", bad).header("X-Provider-Id", providerA))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
        mvc.perform(get(REVIEWS).param("cursor", "x".repeat(513)).header("X-Provider-Id", providerA))
                .andExpect(status().isBadRequest());
        mvc.perform(get(REVIEWS))
                .andExpect(status().isUnauthorized());
        assertThat(cp.asked).extracting(Asked::limit).containsExactly(1, 50);
    }

    // ---- Helpers ----

    /** A request that reaches CP answers asynchronously; one refused before CP is synchronous. */
    private ResultActions reviews(MockHttpServletRequestBuilder call) throws Exception {
        MvcResult started = mvc.perform(call).andExpect(request().asyncStarted()).andReturn();
        return mvc.perform(asyncDispatch(started));
    }

    private static ReviewPage page(List<Review> items, String nextCursor) {
        return new ReviewPage(items, nextCursor);
    }

    record Asked(UUID provider, String cursor, int limit) {
    }

    /** Fake CP-03 client: pages and refusals keyed by provider and cursor; records every request. */
    static class FakeReviews implements ReviewListSource {

        final Map<String, ReviewPage> pages = new ConcurrentHashMap<>();
        final Map<String, ReplyError> refusals = new ConcurrentHashMap<>();
        final List<Asked> asked = new CopyOnWriteArrayList<>();
        volatile boolean closed;
        volatile boolean never;

        @Override
        public CompletableFuture<ReviewListResult> fetch(UUID providerId, String cursor, int limit) {
            if (closed) {
                throw new IllegalStateException("client closed");
            }
            asked.add(new Asked(providerId, cursor, limit));
            if (never) {
                return new CompletableFuture<>(); // CP never answers
            }
            String key = providerId + "|" + cursor;
            String correlation = UUID.randomUUID().toString();
            if (refusals.containsKey(key)) {
                return CompletableFuture.completedFuture(new ReviewListResult.Refused(correlation, refusals.get(key)));
            }
            ReviewPage page = pages.get(key);
            return CompletableFuture.completedFuture(page == null
                    ? new ReviewListResult.Unavailable(correlation, "no page set in the test")
                    : new ReviewListResult.Found(correlation, page));
        }
    }

    @TestConfiguration
    static class FakeCp {

        @Bean
        FakeReviews fakeReviews() {
            return new FakeReviews();
        }

        /** The summary is tested in RatingControllerTest; here it only has to exist. */
        @Bean
        RatingStatsSource unusedRatings() {
            return provider -> CompletableFuture.completedFuture(
                    new RatingStatsResult.Unavailable(UUID.randomUUID().toString(), "not used here"));
        }
    }
}
