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

    /** Consumer group for the reply listener. Default {@code <app>.replies.<INSTANCE>}, one group per instance. */
    private String replyConsumerGroup;

    /** Consumer group for the request listener. Default {@code rs.pp.<app without -service>}. */
    private String requestConsumerGroup;

    /** Caps {@code max.block.ms}, so a missing topic or a down broker cannot stall the reply timers for a minute. */
    private Duration producerMaxBlock = Duration.ofSeconds(5);

    private final Retry retry = new Retry();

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
}
