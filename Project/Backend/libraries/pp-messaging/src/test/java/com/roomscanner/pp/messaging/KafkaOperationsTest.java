package com.roomscanner.pp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class KafkaOperationsTest {

    // Literal copy of CP KafkaOperations @7641ac2 (contract v0.6 §3): not built from Topics, so a drift in either fails.
    private static final List<KafkaOperation> GOLDEN_REQUEST_REPLY = List.of(
            new KafkaOperation("PP-01", "rs.pp.search.request", "provider.search.request",
                    "rs.pp.search.response", "provider.search.response"),
            new KafkaOperation("PP-02", "rs.pp.rooms.request", "room.list.request",
                    "rs.pp.rooms.response", "room.list.response"),
            new KafkaOperation("PP-03", "rs.pp.rooms.request", "room.get.request",
                    "rs.pp.rooms.response", "room.get.response"),
            new KafkaOperation("PP-08", "rs.pp.booking.request", "booking.quote.request",
                    "rs.pp.booking.response", "booking.quote.response"),
            new KafkaOperation("PP-10", "rs.pp.booking.request", "booking.quote.release.request",
                    "rs.pp.booking.response", "booking.quote.release.response"),
            new KafkaOperation("PP-04", "rs.pp.booking.request", "booking.create.request",
                    "rs.pp.booking.response", "booking.create.response"),
            new KafkaOperation("PP-05", "rs.pp.booking.request", "booking.cancel.request",
                    "rs.pp.booking.response", "booking.cancel.response"),
            new KafkaOperation("PP-06a", "rs.pp.booking.request", "booking.list.request",
                    "rs.pp.booking.response", "booking.list.response"),
            new KafkaOperation("PP-06b", "rs.pp.booking.request", "booking.lookup.request",
                    "rs.pp.booking.response", "booking.lookup.response"),
            new KafkaOperation("PP-07a", "rs.cp.event.favorite.request", "event.suggestions.request",
                    "rs.cp.event.favorite.response", "event.suggestions.response"),
            new KafkaOperation("CP-02", "rs.cp.rating.request", "rating.stats.request",
                    "rs.cp.rating.response", "rating.stats.response"),
            new KafkaOperation("CP-03", "rs.cp.rating.request", "review.list.request",
                    "rs.cp.rating.response", "review.list.response"),
            new KafkaOperation("CP-04", "rs.cp.customer.request", "membership.get.request",
                    "rs.cp.customer.response", "membership.get.response"),
            new KafkaOperation("PP-09", "rs.cp.payment.command.request", "payment.operation.request",
                    "rs.pp.payment.command.response", "payment.operation.acknowledged"));

    private static final List<KafkaEvent> GOLDEN_EVENTS = List.of(
            new KafkaEvent("CP-01", "rs.pp.booking.outcome", "booking.outcome.changed"),
            new KafkaEvent("CP-05", "rs.pp.payment.command.result", "payment.operation.result"));

    @Test
    void requestReplyOperationsMatchTheContractIndexExactly() {
        assertThat(KafkaOperations.REQUEST_REPLY).containsExactlyElementsOf(GOLDEN_REQUEST_REPLY);
    }

    @Test
    void eventsMatchTheContractIndexExactly() {
        assertThat(KafkaOperations.EVENTS).containsExactlyElementsOf(GOLDEN_EVENTS);
    }

    @Test
    void paymentOperationIsAcknowledgedOnPpPaymentResponseTopic() {
        KafkaOperation payment = KafkaOperations.PP_09_PAYMENT_OPERATION;

        assertThat(payment.replyTopic()).isEqualTo("rs.pp.payment.command.response");
        assertThat(payment.replyType()).isEqualTo("payment.operation.acknowledged");
    }

    @Test
    void idsAndRequestTypesAreUnique() {
        assertThat(KafkaOperations.REQUEST_REPLY).extracting(KafkaOperation::id).doesNotHaveDuplicates();
        assertThat(KafkaOperations.REQUEST_REPLY).extracting(KafkaOperation::requestType).doesNotHaveDuplicates();
        assertThat(KafkaOperations.EVENTS).extracting(KafkaEvent::id).doesNotHaveDuplicates();
    }

    @Test
    void looksUpAnOperationById() {
        assertThat(KafkaOperations.byId("PP-06b")).contains(KafkaOperations.PP_06B_LOOKUP_ORDER);
        assertThat(KafkaOperations.byId("PP-99")).isEmpty();
    }

    @Test
    void looksUpAnOperationByRequestType() {
        assertThat(KafkaOperations.byRequestType("booking.quote.release.request"))
                .contains(KafkaOperations.PP_10_RELEASE_QUOTE);
        assertThat(KafkaOperations.byRequestType("booking.quote.response")).isEmpty();
    }

    @Test
    void refusesAnOperationWithBlankFieldsOrTheSameTopicBothWays() {
        assertThatThrownBy(() -> new KafkaOperation("X-01", "rs.x.request", "x.request", " ", "x.response"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KafkaOperation("X-01", "rs.x", "x.request", "rs.x", "x.response"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("different topics");
    }

    @Test
    void refusesAnEventWithBlankFields() {
        assertThatThrownBy(() -> new KafkaEvent("X-01", "rs.x.event", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
