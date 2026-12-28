package com.roomscanner.pp.messaging.autoconfigure;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under {@code pp.messaging}. Broker address and login come from the service's {@code spring.kafka.*}. */
@ConfigurationProperties("pp.messaging")
public class PpMessagingProperties {

    /** Reply topics this service waits on when it asks other services (CP-02..04 replies, PP-xx replies). */
    private List<String> replyTopics = new ArrayList<>();

    /** Consumer group for the reply listener. Default {@code rs.pp.<app>.replies.<INSTANCE>}, one group per instance (the broker only allows groups starting with {@code rs.pp.}). */
    private String replyConsumerGroup;

    /** Consumer group for the request listener. Default {@code rs.pp.<app without -service>}. */
    private String requestConsumerGroup;

    /** Caps {@code max.block.ms}, so a missing topic or a down broker cannot stall the reply timers for a minute. */
    private Duration producerMaxBlock = Duration.ofSeconds(5);

    private final Retry retry = new Retry();

    private final Outbox outbox = new Outbox();

    public List<String> getReplyTopics() {
        return replyTopics;
    }

    public void setReplyTopics(List<String> replyTopics) {
        this.replyTopics = replyTopics;
    }

    public String getReplyConsumerGroup() {
        return replyConsumerGroup;
    }

    public void setReplyConsumerGroup(String replyConsumerGroup) {
        this.replyConsumerGroup = replyConsumerGroup;
    }

    public String getRequestConsumerGroup() {
        return requestConsumerGroup;
    }

    public void setRequestConsumerGroup(String requestConsumerGroup) {
        this.requestConsumerGroup = requestConsumerGroup;
    }

    public Duration getProducerMaxBlock() {
        return producerMaxBlock;
    }

    public void setProducerMaxBlock(Duration producerMaxBlock) {
        this.producerMaxBlock = producerMaxBlock;
    }

    public Retry getRetry() {
        return retry;
    }

    public Outbox getOutbox() {
        return outbox;
    }

    /** Decision D1: the first send plus {@code maxResends} resends, one per {@code replyTimeout}. */
    public static class Retry {

        private int maxResends = 3;
        private Duration replyTimeout = Duration.ofSeconds(5);
        /** How long the first request waits for the reply listener to be positioned before it sends anyway. */
        private Duration readyTimeout = Duration.ofSeconds(10);

        public int getMaxResends() {
            return maxResends;
        }

        public void setMaxResends(int maxResends) {
            this.maxResends = maxResends;
        }

        public Duration getReplyTimeout() {
            return replyTimeout;
        }

        public void setReplyTimeout(Duration replyTimeout) {
            this.replyTimeout = replyTimeout;
        }

        public Duration getReadyTimeout() {
            return readyTimeout;
        }

        public void setReadyTimeout(Duration readyTimeout) {
            this.readyTimeout = readyTimeout;
        }
    }

    /**
     * Outbox, inbox and relay. {@code enabled} is for a service with ONE database. A sharded service leaves it off and
     * declares an {@code OutboxShards} bean instead (see the README); the other settings apply to both.
     */
    public static class Outbox {

        /** Off by default: a routing DataSource must not get a relay of its own. Not used by a sharded service. */
        private boolean enabled;
        /** Create the library's tables on start. */
        private boolean migrateSchema = true;
        private Duration pollInterval = Duration.ofMillis(500);
        private int batchSize = 100;
        private int publishedRetentionDays = 30;

        /** How long one run waits for the broker's acknowledgements before marking the rows failed. */
        private Duration sendTimeout = Duration.ofSeconds(10);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isMigrateSchema() {
            return migrateSchema;
        }

        public void setMigrateSchema(boolean migrateSchema) {
            this.migrateSchema = migrateSchema;
        }

        public Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getPublishedRetentionDays() {
            return publishedRetentionDays;
        }

        public void setPublishedRetentionDays(int days) {
            if (days < 0) {
                throw new IllegalArgumentException("published-retention-days must be non-negative");
            }
            this.publishedRetentionDays = days;
        }

        public Duration getSendTimeout() {
            return sendTimeout;
        }

        public void setSendTimeout(Duration sendTimeout) {
            this.sendTimeout = sendTimeout;
        }
    }
}
