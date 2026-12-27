package com.roomscanner.pp.messaging.requestreply;

import java.util.concurrent.CompletableFuture;

/** Publishes one encoded envelope. The future completes when the broker acknowledges the write. */
@FunctionalInterface
public interface EnvelopeSender {

    CompletableFuture<Void> send(String topic, String key, String json);
}
