package com.roomscanner.pp.rating.cp;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Asks CP for one page of a provider's reviews on demand (CP-03, PP-RATING-S01).
 *
 * <p>The request goes on {@code rs.cp.rating.request} as {@code review.list.request}, keyed by providerId, with
 * {@code platformId}, {@code providerId}, {@code cursor} and {@code limit}. pp-messaging matches the reply by
 * correlationId and reply type and resends under D1 (first send plus three resends, 5 s each, same correlationId),
 * exactly as for CP-02. CP returns active reviews only; PP keeps the page and CP's cursor as sent.
 *
 * <p>The cursor is CP's: a later page is the same provider, so the cursor is only ever used with the provider it came
 * from (the API takes the provider from the sign-in, never from the cursor).
 */
@Component
public class ReviewListClient implements ReviewListSource {

    /** Contract §1, {@code PageInput}. */
    public static final int DEFAULT_LIMIT = 10;
    public static final int MAX_LIMIT = 50;

    private static final EnvelopeCodec CODEC = new EnvelopeCodec();
    private static final Logger log = LoggerFactory.getLogger(ReviewListClient.class);

    private final RequestReplyClient requests;
    private final String platformId;

    public ReviewListClient(RequestReplyClient requests, @Value("${rating.cp.platform-id}") String platformId) {
        this.requests = requests;
        this.platformId = platformId;
    }

    @Override
    public CompletableFuture<ReviewListResult> fetch(UUID providerId, String cursor, int limit) {
        return fetch(providerId, cursor, limit, UUID.randomUUID());
    }

    /**
     * Asks under a known correlationId (the {@code rating_request} key in M2-38c).
     *
     * @throws IllegalArgumentException if {@code limit} is not 1 to {@value #MAX_LIMIT}
     * @throws IllegalStateException    if the messaging client is closed or this correlationId is still waiting.
     *                                  Thrown at once, before anything is sent.
     */
    public CompletableFuture<ReviewListResult> fetch(UUID providerId, String cursor, int limit, UUID correlationId) {
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(correlationId, "correlationId");
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be 1 to " + MAX_LIMIT + ", was " + limit);
        }
        String provider = providerId.toString();
        String correlation = correlationId.toString();
        ReviewListRequest request = new ReviewListRequest(platformId, provider, cursor, limit);
        return requests.request(KafkaOperations.CP_03_REVIEW_LIST, provider, request, JsonNode.class, correlation)
                .handle((outcome, failure) -> failure == null
                        ? resultOf(provider, outcome)
                        : unusable(correlation, provider, "reply does not match the CP-03 schema: " + failure, 1));
    }

    private ReviewListResult resultOf(String provider, RequestOutcome<JsonNode> outcome) {
        return switch (outcome) {
            case RequestOutcome.Success<JsonNode> success -> found(provider, success);
            case RequestOutcome.ErrorReply<JsonNode> error when error.error().retryable() -> {
                log.warn("CP-03 for provider {} answered {} (retryable) (correlationId {})",
                        provider, error.error().code(), error.correlationId());
                yield new ReviewListResult.Unavailable(error.correlationId(),
                        "CP answered " + error.error().code() + ", retryable", error.attemptsSent());
            }
            case RequestOutcome.ErrorReply<JsonNode> error -> {
                // The one place CP's own message is kept: the API answers with PP's words only.
                log.info("CP-03 for provider {} refused with {}: {} (correlationId {})",
                        provider, error.error().code(), error.error().message(), error.correlationId());
                yield new ReviewListResult.Refused(error.correlationId(), error.error(), error.attemptsSent());
            }
            case RequestOutcome.Unknown<JsonNode> unknown -> {
                log.warn("CP-03 for provider {} got no reply after {} attempts (correlationId {})",
                        provider, unknown.attemptsSent(), unknown.correlationId());
                yield new ReviewListResult.Unavailable(unknown.correlationId(),
                        "CP did not reply after " + unknown.attemptsSent() + " attempts", unknown.attemptsSent());
            }
        };
    }

    private ReviewListResult found(String provider, RequestOutcome.Success<JsonNode> success) {
        if (success.data() == null || success.data().isNull()) {
            return unusable(success.correlationId(), provider, "reply has no data", success.attemptsSent());
        }
        // Decoded here rather than by pp-messaging, so a reply that does not fit is logged with its real attempt.
        ReviewPage page;
        try {
            page = CODEC.convert(success.data(), ReviewPage.class);
        } catch (InvalidEnvelopeException e) {
            return unusable(success.correlationId(), provider, "reply does not match the CP-03 schema",
                    success.attemptsSent());
        }
        return page.problem()
                .<ReviewListResult>map(problem -> unusable(success.correlationId(), provider, problem,
                        success.attemptsSent()))
                .orElseGet(() -> new ReviewListResult.Found(success.correlationId(), page, success.attemptsSent()));
    }

    private static ReviewListResult unusable(String correlationId, String provider, String reason, int attempts) {
        log.warn("CP-03 reply for provider {} not used: {} (correlationId {})", provider, reason, correlationId);
        return new ReviewListResult.Unavailable(correlationId, reason, attempts);
    }
}
