package com.roomscanner.pp.messaging.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PpMessagingAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class, PpMessagingAutoConfiguration.class))
            .withPropertyValues("spring.kafka.bootstrap-servers=localhost:1");

    @Test
    void aServiceWithKafkaGetsTheClientAndTheResponder() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(RequestReplyClient.class).hasSingleBean(RequestResponder.class);
            assertThat(context.getBean(PpMessagingProperties.class).getRetry().getMaxResends()).isEqualTo(3);
        });
    }

    @Test
    void retrySettingsAreBoundFromTheProperties() {
        runner.withPropertyValues("pp.messaging.retry.max-resends=1", "pp.messaging.retry.reply-timeout=2s").run(context -> {
            PpMessagingProperties properties = context.getBean(PpMessagingProperties.class);
            assertThat(properties.getRetry().getMaxResends()).isEqualTo(1);
            assertThat(properties.getRetry().getReplyTimeout()).hasSeconds(2);
        });
    }

    @Test
    void everyDefaultConsumerGroupStartsWithRsPpBecauseTheBrokerAllowsNoOther() {
        assertThat(PpMessagingAutoConfiguration.defaultRequestGroup("booking-service")).isEqualTo("rs.pp.booking");
        assertThat(PpMessagingAutoConfiguration.defaultReplyGroup("booking-service", "2")).isEqualTo("rs.pp.booking.replies.2");
        assertThat(PpMessagingAutoConfiguration.defaultReplyGroup("search-service", "")).startsWith("rs.pp.search.replies.");
    }

    @Test
    void aServiceWithoutKafkaPropertiesGetsNothing() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PpMessagingAutoConfiguration.class))
                .run(context -> assertThat(context).doesNotHaveBean(RequestReplyClient.class));
    }

    @Test
    void aServiceCanReplaceTheResponder() {
        RequestResponder own = new RequestResponder((topic, key, json) -> null, new EnvelopeCodec());
        runner.withBean(RequestResponder.class, () -> own)
                .run(context -> assertThat(context.getBean(RequestResponder.class)).isSameAs(own));
    }
}
