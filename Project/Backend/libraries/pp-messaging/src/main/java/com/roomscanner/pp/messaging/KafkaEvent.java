package com.roomscanner.pp.messaging;

/**
 * One-way message of the contract's operation index: stored durably by the receiver, no business reply.
 *
 * @param id    contract ID, e.g. {@code CP-01}
 * @param topic topic the event is published to
 * @param type  envelope {@code type}
 */
public record KafkaEvent(String id, String topic, String type) {

    public KafkaEvent {
        if (isBlank(id) || isBlank(topic) || isBlank(type)) {
            throw new IllegalArgumentException("KafkaEvent id, topic and type are required");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
