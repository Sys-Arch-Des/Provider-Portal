package com.roomscanner.pp.rating.cp;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Asks CP for a provider's rating statistics on demand (CP-02, PP-RATING-S01/M01/U01).
 *
 * <p>The request goes on {@code rs.cp.rating.request} as {@code rating.stats.request}, keyed by providerId, for
 * Overall, Service, Friendliness and Room. pp-messaging matches the reply by correlationId and reply type and resends
 * under decision D1 (first send plus three resends, 5 s each, same correlationId). This class then checks that the
 * reply is about the provider asked for and keeps CP's figures unchanged.
 *
 * <p>The APIs do not call this class directly: {@code CachedRatingStats} (M2-38c) puts the cache and the request log
 * in front of it.
 */
@Component
public class RatingStatsClient implements RatingStatsSource {

    /** PP always asks for every figure the Reviews page shows. */
    public static final List<RatingMetric> ALL_METRICS = List.of(RatingMetric.values());

    private static final EnvelopeCodec CODEC = new EnvelopeCodec();
    private static final Logger log = LoggerFactory.getLogger(RatingStatsClient.class);

    private final RequestReplyClient requests;
    private final String platformId;

    public RatingStatsClient(RequestReplyClient requests, @Value("${rating.cp.platform-id}") String platformId) {
        this.requests = requests;
        this.platformId = platformId;
    }

    /**
     * Asks under a new correlationId.
     *
     * @throws IllegalStateException if the messaging client is already closed (the service is shutting down)
     */
    @Override
    public CompletableFuture<RatingStatsResult> fetch(UUID providerId) {
        return fetch(providerId, UUID.randomUUID());
    }

    /**
     * Asks under a known correlationId (the {@code rating_request} key), so the caller can log the request before it
     * goes out. The future never completes exceptionally: a missing or unusable reply is
     * {@link RatingStatsResult.Unavailable}.
     *
     * @throws IllegalStateException if the messaging client is already closed, or a request with this correlationId
     *                               is still waiting for its reply. Thrown at once, before anything is sent.
     */
    public CompletableFuture<RatingStatsResult> fetch(UUID providerId, UUID correlationId) {
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(correlationId, "correlationId");
        String provider = providerId.toString();
        String correlation = correlationId.toString();
        RatingStatsRequest request = new RatingStatsRequest(platformId, provider, ALL_METRICS);
        return requests.request(KafkaOperations.CP_02_RATING_STATS, provider, request, JsonNode.class,
                        correlation)
                .handle((outcome, failure) -> failure == null
                        ? resultOf(provider, outcome)
                        : unusable(correlation, provider, "reply does not match the CP-02 schema: " + failure, 1));
    }

    private RatingStatsResult resultOf(String provider, RequestOutcome<JsonNode> outcome) {
        return switch (outcome) {
            case RequestOutcome.Success<JsonNode> success -> found(provider, success);
            case RequestOutcome.ErrorReply<JsonNode> error when error.error().retryable() -> {
                // For example TEMPORARILY_UNAVAILABLE when CP cannot read its review shard: asking later may work.
                log.warn("CP-02 for provider {} answered {} (retryable) (correlationId {})",
                        provider, error.error().code(), error.correlationId());
                yield new RatingStatsResult.Unavailable(error.correlationId(),
                        "CP answered " + error.error().code() + ", retryable", error.attemptsSent());
            }
            case RequestOutcome.ErrorReply<JsonNode> error -> {
                // The one place CP's own message is kept: the API answers with PP's words only.
                log.info("CP-02 for provider {} refused with {}: {} (correlationId {})",
                        provider, error.error().code(), error.error().message(), error.correlationId());
                yield new RatingStatsResult.Refused(error.correlationId(), error.error(), error.attemptsSent());
            }
            case RequestOutcome.Unknown<JsonNode> unknown -> {
                log.warn("CP-02 for provider {} got no reply after {} attempts (correlationId {})",
                        provider, unknown.attemptsSent(), unknown.correlationId());
                yield new RatingStatsResult.Unavailable(unknown.correlationId(),
                        "CP did not reply after " + unknown.attemptsSent() + " attempts", unknown.attemptsSent());
            }
        };
    }

    private RatingStatsResult found(String provider, RequestOutcome.Success<JsonNode> success) {
        if (success.data() == null || success.data().isNull()) {
            return unusable(success.correlationId(), provider, "reply has no data", success.attemptsSent());
        }
        // Decoded here rather than by pp-messaging, so a reply that does not fit is logged with its real attempt.
        RatingStatistics statistics;
        try {
            statistics = CODEC.convert(success.data(), RatingStatistics.class);
        } catch (InvalidEnvelopeException e) {
            return unusable(success.correlationId(), provider, "reply does not match the CP-02 schema",
                    success.attemptsSent());
        }
        return statistics.problemFor(provider, ALL_METRICS)
                .<RatingStatsResult>map(problem -> unusable(success.correlationId(), provider, problem,
                        success.attemptsSent()))
                .orElseGet(() -> new RatingStatsResult.Found(success.correlationId(), statistics, success.attemptsSent()));
    }

    private static RatingStatsResult unusable(String correlationId, String provider, String reason, int attempts) {
        log.warn("CP-02 reply for provider {} not used: {} (correlationId {})", provider, reason, correlationId);
        return new RatingStatsResult.Unavailable(correlationId, reason, attempts);
    }
}
