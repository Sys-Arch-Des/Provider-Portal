package com.roomscanner.pp.rating.api;

import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import com.roomscanner.pp.rating.cp.ReviewListClient;
import com.roomscanner.pp.rating.cp.ReviewListResult;
import com.roomscanner.pp.rating.cp.ReviewListSource;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The provider's own ratings (PP-RATING-S01/M01), reached through the Gateway on {@code /api/v1/ratings/**}.
 *
 * <p>The provider comes only from the {@value #PROVIDER_HEADER} header that the Gateway sets from the sign-in
 * (M2-33a); no query or body parameter can ask for another provider. Reviews and statistics stay at CP: the summary
 * comes from {@link RatingStatsSource}, which answers from the M2-38c cache or asks CP-02, and the review list asks
 * CP-03 through {@link ReviewListSource}; CP's answer is returned as it is.
 */
@RestController
@RequestMapping("/api/v1/ratings")
public class RatingController {

    static final String PROVIDER_HEADER = "X-Provider-Id";

    /** PP's own words for a CP refusal. CP's message is CP's internal text: it is logged, never sent to the browser. */
    static final String RATINGS_REFUSED = "The Customer Portal refused the request for ratings";
    static final String REVIEWS_REFUSED = "The Customer Portal refused the request for reviews";
    static final String RATINGS_UNAVAILABLE = "Ratings could not be loaded from the Customer Portal; try again";
    static final String REVIEWS_UNAVAILABLE = "Reviews could not be loaded from the Customer Portal; try again";

    private static final Logger log = LoggerFactory.getLogger(RatingController.class);

    /** CP's cursors are opaque but short; a longer one cannot be CP's and is refused before CP is asked. */
    static final int MAX_CURSOR_LENGTH = 512;

    private final RatingStatsSource ratings;
    private final ReviewListSource reviews;

    public RatingController(RatingStatsSource ratings, ReviewListSource reviews) {
        this.ratings = ratings;
        this.reviews = reviews;
    }

    /**
     * {@code 200} with the statistics, also when the provider has no ratings yet ({@code count: 0},
     * {@code average: null}). A failure is never shown as "no ratings" (contract §8, rule 3):
     * <ul>
     *   <li>{@code 503 TEMPORARILY_UNAVAILABLE} ({@code retryable: true}): CP did not answer after the D1 resends,
     *       answered with a retryable error, or sent a reply that does not fit the request;</li>
     *   <li>{@code 502} with CP's own code and PP's message ({@code retryable: false}): CP refused the request; CP's
     *       message is only logged.</li>
     * </ul>
     */
    @GetMapping("/summary")
    public CompletableFuture<ResponseEntity<?>> summary(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return ratings.fetch(providerId).thenApply(RatingController::toResponse);
    }

    /**
     * One page of the provider's reviews, newest first as CP orders them (M2-51b, CP-03). {@code cursor} is CP's
     * {@code nextCursor} from the previous page, absent for the first page; {@code limit} is 1 to 50, default 10.
     * The cursor always goes to CP together with the signed-in provider, so it can never open another provider's list.
     * <ul>
     *   <li>{@code 200} with the page; an empty last page is {@code items: []}, {@code nextCursor: null};</li>
     *   <li>{@code 400 VALIDATION_ERROR}: a limit outside 1 to 50, a cursor longer than CP's, or CP refusing the cursor
     *       or limit (for example a cursor from an older list);</li>
     *   <li>{@code 503 TEMPORARILY_UNAVAILABLE}: CP did not answer after the D1 resends or sent an unusable page;</li>
     *   <li>{@code 502} with CP's code and PP's message: any other refusal (for example {@code REVIEW_TOO_LARGE});
     *       CP's message is only logged.</li>
     * </ul>
     * A failure is never shown as an empty list.
     */
    @GetMapping("/reviews")
    public CompletableFuture<ResponseEntity<?>> reviews(
            @RequestHeader(PROVIDER_HEADER) UUID providerId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "" + ReviewListClient.DEFAULT_LIMIT) int limit) {
        if (limit < 1 || limit > ReviewListClient.MAX_LIMIT) {
            throw new InvalidQuery("limit must be 1 to " + ReviewListClient.MAX_LIMIT);
        }
        if (cursor != null && (cursor.isBlank() || cursor.length() > MAX_CURSOR_LENGTH)) {
            throw new InvalidQuery("cursor is not valid");
        }
        return reviews.fetch(providerId, cursor, limit).thenApply(RatingController::toReviewResponse);
    }

    private static ResponseEntity<?> toReviewResponse(ReviewListResult result) {
        return switch (result) {
            case ReviewListResult.Found found -> ResponseEntity.ok(ReviewListResponse.from(found.page()));
            case ReviewListResult.Unavailable unavailable -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ErrorResponse.of(unavailable.code().name(), REVIEWS_UNAVAILABLE, true));
            case ReviewListResult.Refused refused when ErrorCode.VALIDATION_ERROR.name().equals(refused.error().code()) -> {
                logRefusal("CP-03", refused.correlationId(), refused.error().code(), refused.error().message());
                yield badRequest("The Customer Portal did not accept this cursor or limit");
            }
            case ReviewListResult.Refused refused -> {
                logRefusal("CP-03", refused.correlationId(), refused.error().code(), refused.error().message());
                yield ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                        .body(ErrorResponse.of(refused.error().code(), REVIEWS_REFUSED, false));
            }
        };
    }

    /** A query refused before CP is asked; {@link ApiExceptionHandler} answers {@code 400 VALIDATION_ERROR}. */
    static final class InvalidQuery extends RuntimeException {
        InvalidQuery(String message) {
            super(message);
        }
    }

    private static ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.badRequest().body(ErrorResponse.of(ErrorCode.VALIDATION_ERROR.name(), message, false));
    }

    private static ResponseEntity<?> toResponse(RatingStatsResult result) {
        return switch (result) {
            case RatingStatsResult.Found found -> ResponseEntity.ok(RatingSummaryResponse.from(found.statistics()));
            case RatingStatsResult.Unavailable unavailable -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ErrorResponse.of(unavailable.code().name(), RATINGS_UNAVAILABLE, true));
            case RatingStatsResult.Refused refused -> {
                logRefusal("CP-02", refused.correlationId(), refused.error().code(), refused.error().message());
                yield ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                        .body(ErrorResponse.of(refused.error().code(), RATINGS_REFUSED, false));
            }
        };
    }

    private static void logRefusal(String operation, String correlationId, String code, String cpMessage) {
        log.info("{} refused with {}: {} (correlationId {})", operation, code, cpMessage, correlationId);
    }
}
