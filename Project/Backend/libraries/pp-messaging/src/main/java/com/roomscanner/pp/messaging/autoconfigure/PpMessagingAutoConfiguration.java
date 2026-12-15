package com.roomscanner.pp.messaging.autoconfigure;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.messaging.requestreply.KafkaEnvelopeSender;
import com.roomscanner.pp.messaging.requestreply.ReplyCorrelator;
import com.roomscanner.pp.messaging.requestreply.ReplyListener;
import com.roomscanner.pp.messaging.requestreply.RequestListener;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Request/reply beans for every PP service that has spring-kafka. A service registers its answers on the
 * {@link RequestResponder} bean ({@code responder.on(KafkaOperations.PP_02_LIST_ROOMS, payload -> ...)}) and asks
 * with the {@link RequestReplyClient} bean. Every bean can be replaced by defining your own.
 */
@AutoConfiguration(after = KafkaAutoConfiguration.class)
@ConditionalOnClass(KafkaTemplate.class)
@ConditionalOnBean(KafkaProperties.class)
@EnableConfigurationProperties(PpMessagingProperties.class)
public class PpMessagingAutoConfiguration {

    private static final String APPLICATION_NAME = "${spring.application.name:pp-service}";

    @Bean
    @ConditionalOnMissingBean
    PpKafkaClients ppKafkaClients(KafkaProperties kafka, ObjectProvider<SslBundles> sslBundles,
                                  PpMessagingProperties properties) {
        return new PpKafkaClients(kafka, sslBundles.getIfAvailable(), properties.getProducerMaxBlock());
    }

    @Bean
    @ConditionalOnMissingBean
    EnvelopeCodec envelopeCodec() {
        return new EnvelopeCodec();
    }

    @Bean
    @ConditionalOnMissingBean
    EnvelopeSender envelopeSender(PpKafkaClients kafka) {
        return new KafkaEnvelopeSender(kafka.template());
    }

    @Bean
    @ConditionalOnMissingBean
    ReplyCorrelator replyCorrelator(EnvelopeCodec codec) {
        return new ReplyCorrelator(codec);
    }

    @Bean
    @ConditionalOnMissingBean
    ReplyListener ppReplyListener(PpKafkaClients kafka, ReplyCorrelator correlator, PpMessagingProperties properties,
                                  @Value(APPLICATION_NAME) String applicationName,
                                  @Value("${INSTANCE:}") String instance) {
        String groupId = properties.getReplyConsumerGroup();
        if (groupId == null) {
            groupId = defaultReplyGroup(applicationName, instance);
        }
        return new ReplyListener(kafka.consumerFactory(), properties.getReplyTopics(), groupId, correlator);
    }

    @Bean
    @ConditionalOnMissingBean
    RequestReplyClient requestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                                          PpMessagingProperties properties, ReplyListener replyListener) {
        RetryPolicy policy = new RetryPolicy(properties.getRetry().getMaxResends(), properties.getRetry().getReplyTimeout());
        return new RequestReplyClient(sender, correlator, codec, policy, replyListener.ready(),
                properties.getRetry().getReadyTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    RequestResponder requestResponder(EnvelopeSender sender, EnvelopeCodec codec) {
        return new RequestResponder(sender, codec);
    }

    @Bean
    @ConditionalOnMissingBean
    RequestListener ppRequestListener(PpKafkaClients kafka, RequestResponder responder, PpMessagingProperties properties,
                                      @Value(APPLICATION_NAME) String applicationName) {
        String groupId = properties.getRequestConsumerGroup();
        if (groupId == null) {
            groupId = defaultRequestGroup(applicationName);
        }
        return new RequestListener(kafka.consumerFactory(), responder, groupId);
    }

    /**
     * One group per instance: {@code rs.pp.<app>.replies.<INSTANCE>}, stable when INSTANCE is set (Compose or Eureka
     * instance number), random if not. The {@code rs.pp.} prefix is required: on Machine 4 the broker lets the
     * {@code pp} user read only consumer groups that start with it.
     */
    static String defaultReplyGroup(String applicationName, String instance) {
        return defaultRequestGroup(applicationName) + ".replies." + (instance.isBlank() ? UUID.randomUUID() : instance);
    }

    /** One group per service, shared by its instances: {@code rs.pp.<app without -service>}. */
    static String defaultRequestGroup(String applicationName) {
        return "rs.pp." + applicationName.replaceFirst("-service$", "");
    }
}
