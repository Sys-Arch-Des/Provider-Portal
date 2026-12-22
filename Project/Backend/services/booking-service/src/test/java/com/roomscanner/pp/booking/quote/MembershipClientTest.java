package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.ReplyCorrelator;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** CP-04 with the real pp-messaging client and a CP that answers in memory. The broker is not involved. */
class MembershipClientTest {

    private record Sent(String topic, String key, MessageEnvelope<JsonNode> envelope) {}

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    /** What CP answers; null means CP stays silent. */
    private volatile Function<JsonNode, Reply<?>> cp;
    private final RequestReplyClient requests = client(CompletableFuture.completedFuture(null));

    private RequestReplyClient client(CompletableFuture<Void> listenerReady) {
        return new RequestReplyClient((topic, key, json) -> {
            MessageEnvelope<JsonNode> request = codec.decode(json);
            sent.add(new Sent(topic, key, request));
            if (cp != null) {
                correlator.onReply(codec.encode(request.reply("membership.get.response", cp.apply(request.payload()))));
            }
            return CompletableFuture.completedFuture(null);
        }, correlator, codec, RetryPolicy.DEFAULT, listenerReady, Duration.ofSeconds(10));
    }

    @AfterEach
    void close() {
        requests.close();
    }

    private CustomerMembership lookUp() {
        return new MembershipClient(requests).lookUp("customer-9");
    }

    private void cpAnswers(String data) {
        cp = payload -> Reply.ok(json(data));
    }

    private static JsonNode json(String text) {
        try {
            return EnvelopeCodec.defaultMapper().readTree(text);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Test
    void asksCpOnTheContractTopicAndReturnsTheMembershipAsSent() {
        cpAnswers("""
                {"customerId": "customer-9", "membership": "PREMIUM", "premiumUntil": "2027-11-27T02:00:00Z"}""");

        assertThat(lookUp()).isEqualTo(
                new CustomerMembership("customer-9", Tier.PREMIUM, Instant.parse("2027-11-27T02:00:00Z")));
        assertThat(sent).singleElement().satisfies(request -> {
            assertThat(request.topic()).isEqualTo("rs.cp.customer.request");
            assertThat(request.key()).isEqualTo("customer-9");
            assertThat(request.envelope().type()).isEqualTo("membership.get.request");
            assertThat(request.envelope().payload()).isEqualTo(json("{\"customerId\": \"customer-9\"}"));
        });
    }

    @Test
    void aStandardCustomerHasNoPremiumDate() {
        cpAnswers("""
                {"customerId": "customer-9", "membership": "STANDARD", "premiumUntil": null}""");

        assertThat(lookUp()).isEqualTo(new CustomerMembership("customer-9", Tier.STANDARD, null));
    }

    @Test
    void everyLookupAsksCpAgainSoAChangedMembershipIsSeen() {
        cpAnswers("""
                {"customerId": "customer-9", "membership": "STANDARD", "premiumUntil": null}""");
        lookUp();
        cpAnswers("""
                {"customerId": "customer-9", "membership": "PREMIUM", "premiumUntil": "2027-11-27T02:00:00Z"}""");

        assertThat(lookUp().membership()).isEqualTo(Tier.PREMIUM);
        assertThat(sent).hasSize(2);
    }

    @Test
    void anUnknownCustomerIsAFinalRejection() {
        cp = payload -> Reply.failed("CUSTOMER_NOT_FOUND", "No such customer", false);

        assertThatThrownBy(this::lookUp).isInstanceOfSatisfying(QuoteRejected.class,
                rejected -> assertThat(rejected.code()).isEqualTo("CUSTOMER_NOT_FOUND"));
    }

    @Test
    void noReplyEndsAfterOneAttemptOfTwoSecondsAndIsNeverStandard() {
        long start = System.nanoTime();

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class).hasMessageContaining("correlationId");

        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .isBetween(Duration.ofMillis(1900), Duration.ofMillis(3000));
        assertThat(sent).hasSize(1);
    }

    @Test
    void aReplyListenerThatIsNotReadyDoesNotStretchTheTwoSeconds() {
        try (RequestReplyClient starting = client(new CompletableFuture<>())) {
            long start = System.nanoTime();

            assertThatThrownBy(() -> new MembershipClient(starting).lookUp("customer-9")).isInstanceOf(QuoteUnavailable.class);

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(3000));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"customerId\": \"customer-8\", \"membership\": \"PREMIUM\", \"premiumUntil\": \"2027-11-27T02:00:00Z\"}",
            "{\"membership\": \"STANDARD\", \"premiumUntil\": null}",
            "{\"customerId\": \"customer-9\", \"premiumUntil\": null}",
            "{\"customerId\": \"customer-9\", \"membership\": \"GOLD\", \"premiumUntil\": null}",
            "{\"customerId\": \"customer-9\", \"membership\": \"PREMIUM\", \"premiumUntil\": \"next year\"}",
            "null"})
    void aReplyForAnotherCustomerOrOutsideTheContractIsNotUsed(String data) {
        cp = payload -> new Reply<>(json(data), null);

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);
    }

    @Test
    void aReplyOutsideTheContractNamesTheProblemWithoutItsContent() {
        cpAnswers("""
                {"customerId": "customer-9", "membership": "GOLD", "premiumUntil": null}""");

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class)
                .hasMessageContaining("InvalidFormatException").hasMessageNotContaining("GOLD");
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEMPORARILY_UNAVAILABLE", "VALIDATION_ERROR"})
    void anyOtherErrorFromCpIsNotAnAnswerAboutTheCustomer(String code) {
        cp = payload -> Reply.failed(code, "CP text", false);

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class).hasMessageContaining(code)
                .hasMessageNotContaining("customer-9").hasMessageNotContaining("CP text");
    }

    @Test
    void aClosedMessagingClientIsUnavailable() {
        requests.close();

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);
    }
}
