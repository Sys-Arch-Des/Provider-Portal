package com.roomscanner.pp.messaging.requestreply;

import java.util.concurrent.CompletableFuture;
import org.springframework.kafka.core.KafkaTemplate;

/** {@link EnvelopeSender} over a String/String {@link KafkaTemplate}; the record key is the business ID. */
public final class KafkaEnvelopeSender implements EnvelopeSender {

    private final KafkaTemplate<String, String> template;

    public KafkaEnvelopeSender(KafkaTemplate<String, String> template) {
        this.template = template;
    }

    @Override
    public CompletableFuture<Void> send(String topic, String key, String json) {
        return template.send(topic, key, json).thenApply(result -> null);
    }
}
