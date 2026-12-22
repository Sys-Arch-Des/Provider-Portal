package com.roomscanner.pp.rating.api;

import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The provider's own ratings (PP-RATING-S01/M01), reached through the Gateway on {@code /api/v1/ratings/**}.
 *
 * <p>The provider comes only from the {@value #PROVIDER_HEADER} header that the Gateway sets from the sign-in
 * (M2-33a); no query or body parameter can ask for another provider. Reviews and statistics stay at CP: the summary
 * comes from {@link RatingStatsSource}, which answers from the M2-38c cache or asks CP-02, and CP's figures are
 * returned as they are.
 */
@RestController
@RequestMapping("/api/v1/ratings")
public class RatingController {

    static final String PROVIDER_HEADER = "X-Provider-Id";

    private final RatingStatsSource ratings;

    public RatingController(RatingStatsSource ratings) {
        this.ratings = ratings;
    }

    /**
     * {@code 200} with the statistics, also when the provider has no ratings yet ({@code count: 0},
     * {@code average: null}). A failure is never shown as "no ratings" (contract §8, rule 3):
     * <ul>
     *   <li>{@code 503 TEMPORARILY_UNAVAILABLE} ({@code retryable: true}): CP did not answer after the D1 resends,
     *       answered with a retryable error, or sent a reply that does not fit the request;</li>
     *   <li>{@code 502} with CP's own code ({@code retryable: false}): CP refused the request.</li>
     * </ul>
     */
    @GetMapping("/summary")
    public CompletableFuture<ResponseEntity<?>> summary(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return ratings.fetch(providerId).thenApply(RatingController::toResponse);
    }

    private static ResponseEntity<?> toResponse(RatingStatsResult result) {
        return switch (result) {
            case RatingStatsResult.Found found -> ResponseEntity.ok(RatingSummaryResponse.from(found.statistics()));
            case RatingStatsResult.Unavailable unavailable -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ErrorResponse.of(unavailable.code().name(),
                            "Ratings could not be loaded from the Customer Portal; try again", true));
            case RatingStatsResult.Refused refused -> ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(ErrorResponse.of(refused.error().code(), refused.error().message(), false));
        };
    }
}
