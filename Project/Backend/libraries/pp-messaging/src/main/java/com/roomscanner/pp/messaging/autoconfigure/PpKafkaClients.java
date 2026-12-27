package com.roomscanner.pp.messaging.autoconfigure;

import java.time.Duration;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.LoggingProducerListener;

/**
 * The library's own String/String Kafka clients, built from the service's {@code spring.kafka.*} settings (broker,
 * SASL, SSL) but independent of its serializers: envelopes are always JSON text, whatever a service configures
 * for its own messages.
 */
public final class PpKafkaClients implements DisposableBean {

    private final DefaultKafkaProducerFactory<String, String> producerFactory;
    private final KafkaTemplate<String, String> template;
    private final DefaultKafkaConsumerFactory<String, String> consumerFactory;

    public PpKafkaClients(KafkaProperties kafka, SslBundles sslBundles, Duration producerMaxBlock) {
        Map<String, Object> producer = kafka.buildProducerProperties(sslBundles);
        producer.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, producerMaxBlock.toMillis());
        this.producerFactory = new DefaultKafkaProducerFactory<>(producer, new StringSerializer(), new StringSerializer());
        this.template = new KafkaTemplate<>(producerFactory);
        // The default listener logs the key and payload of a failed send, and a key can be a customer ID (CP-04).
        LoggingProducerListener<String, String> failures = new LoggingProducerListener<>();
        failures.setIncludeContents(false);
        this.template.setProducerListener(failures);
        this.consumerFactory = new DefaultKafkaConsumerFactory<>(kafka.buildConsumerProperties(sslBundles),
                new StringDeserializer(), new StringDeserializer());
    }

    public KafkaTemplate<String, String> template() {
        return template;
    }

    public ConsumerFactory<String, String> consumerFactory() {
        return consumerFactory;
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}
