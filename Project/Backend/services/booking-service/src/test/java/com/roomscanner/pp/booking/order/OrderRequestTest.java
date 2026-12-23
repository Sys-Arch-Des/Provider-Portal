package com.roomscanner.pp.booking.order;

import static com.roomscanner.pp.booking.order.OrderFixture.payload;
import static com.roomscanner.pp.booking.order.OrderFixture.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class OrderRequestTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void readsTheContractExample() {
        var order = request(payload());
        assertThat(order.orderId()).isEqualTo("o-1");
        assertThat(order.checkOut()).isEqualTo(LocalDate.of(2027, 1, 12));
        assertThat(order.totalAmount()).isEqualTo(new Money(12000, "USD"));
        assertThat(order.captureReference()).isEqualTo("PAYPAL-CAPTURE-ID-1");
        assertThat(order.paidAt()).isEqualTo(Instant.parse("2026-12-01T15:03:00Z"));
        assertThat(order.fxRate()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"orderId", "quoteId", "quoteRequestId", "customerId", "platformId", "providerId", "branchId",
            "roomId", "membership", "checkIn", "checkOut", "quantity", "adults", "children", "totalAmount",
            "paymentProvider", "cpPaymentId", "paymentStatus", "captureReference", "merchantReference", "baseAmount",
            "gatewayAmount", "paidAt", "idempotencyKey"})
    void aMissingOrNullRequiredFieldIsRefused(String field) {
        var missing = payload();
        missing.remove(field);
        assertRefused(missing);
        var empty = payload();
        empty.putNull(field);
        assertRefused(empty);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "orderId          | 9",
            "orderId          | `\"  \"`",
            "customerId       | `\"a\\u0000b\"`",
            "checkIn          | [2027,1,10]",
            "checkIn          | `\"tomorrow\"`",
            "quantity         | 1.5",
            "adults           | `\"2\"`",
            "children         | 4294967296",
            "totalAmount      | 12000",
            "totalAmount      | `{\"amount\": 12000.5, \"currency\": \"USD\"}`",
            "baseAmount       | `{\"amount\": \"12000\", \"currency\": \"USD\"}`",
            "gatewayAmount    | `{\"amount\": 12000}`",
            "gatewayAmount    | `{\"amount\": 9223372036854775808, \"currency\": \"VND\"}`",
            "paidAt           | 1796137380",
            "paidAt           | `\"yesterday\"`",
            "customerName     | 7",
            "fxRate           | `\"free\"`"})
    void aCoercedOrUnreadableValueIsRefused(String field, String json) throws Exception {
        assertRefused(changed(field, json));
    }

    @Test
    void oddDisplayDataIsAdjustedInsteadOfBlockingAPaidOrder() {
        var blank = request(payload().put("customerName", "").put("customerEmail", " "));
        assertThat(blank.customerName()).isNull();
        assertThat(blank.customerEmail()).isNull();
        var tooLong = request(payload().put("customerName", "😀".repeat(201)).put("customerEmail", "e".repeat(321)));
        assertThat(tooLong.customerName()).isEqualTo("😀".repeat(200));
        assertThat(tooLong.customerEmail()).isNull();
        assertThat(request(payload().put("customerName", "A\0nn")).customerName()).isEqualTo("Ann");
        assertThat(tooLong.requestHash()).isEqualTo(request(payload()).requestHash());
    }

    @Test
    void idsMustFitTheirColumns() {
        assertRefused(payload().put("orderId", "o".repeat(129)));
        assertRefused(payload().put("platformId", "p".repeat(65)));
        assertThat(request(payload().put("orderId", "o".repeat(128))).orderId()).hasSize(128);
    }

    /** These orders are readable, so they must reach a stored decision: CP does not return the money without one. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "quantity      | 0",
            "checkOut      | `\"2027-01-10\"`",
            "paymentStatus | `\"FAILED\"`",
            "membership    | `\"GOLD\"`",
            "totalAmount   | `{\"amount\": -1, \"currency\": \"USD\"}`"})
    void aReadableButWrongValueIsLeftToTheDecision(String field, String json) throws Exception {
        assertThat(request(changed(field, json))).isNotNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "quoteId           | `\"q-2\"`",
            "quoteRequestId    | `\"qr-002\"`",
            "providerId        | `\"p-2\"`",
            "branchId          | `\"br-2\"`",
            "roomId            | `\"r-4\"`",
            "membership        | `\"STANDARD\"`",
            "checkIn           | `\"2027-01-09\"`",
            "checkOut          | `\"2027-01-13\"`",
            "quantity          | 2",
            "adults            | 1",
            "children          | 1",
            "totalAmount       | `{\"amount\": 1, \"currency\": \"USD\"}`",
            "totalAmount       | `{\"amount\": 12000, \"currency\": \"VND\"}`",
            "paymentProvider   | `\"VNPAY\"`",
            "cpPaymentId       | `\"pay-2\"`",
            "paymentStatus     | `\"CAPTURED_HELD\"`",
            "captureReference  | `\"other\"`",
            "merchantReference | `\"o-2\"`",
            "baseAmount        | `{\"amount\": 1, \"currency\": \"USD\"}`",
            "gatewayAmount     | `{\"amount\": 1, \"currency\": \"USD\"}`",
            "fxQuoteId         | `\"fx-1\"`",
            "fxRate            | 25000.5",
            "paidAt            | `\"2026-12-01T15:04:00Z\"`",
            "idempotencyKey    | `\"booking-o-1-v2\"`"})
    void everyBusinessFieldChangesTheHash(String field, String json) throws Exception {
        assertThat(request(changed(field, json)).requestHash()).isNotEqualTo(request(payload()).requestHash());
    }

    @Test
    void theHashIgnoresDisplayDataAndTheWayARateIsWritten() throws Exception {
        String hash = request(payload()).requestHash();
        assertThat(request(payload().put("customerName", "New Name").putNull("customerEmail")).requestHash()).isEqualTo(hash);
        assertThat(request(changed("fxRate", "\"25000.50\"")).requestHash())
                .isEqualTo(request(changed("fxRate", "25000.5")).requestHash());
        assertThat(request(changed("fxRate", "25000.5")).fxRate()).isEqualByComparingTo(new BigDecimal("25000.5"));
    }

    /** Pinned: a different value for the same order would turn every resend after a deployment into a conflict. */
    @Test
    void theHashOfTheContractExampleStaysTheSame() {
        assertThat(request(payload()).requestHash()).isEqualTo("6d5af4035a8106878ecbf68948614e7aadec865e4077554dfe4973580f2c2ddb");
    }

    private static ObjectNode changed(String field, String json) throws Exception {
        JsonNode value = JSON.readTree(json);
        return payload().set(field, value);
    }

    private static void assertRefused(ObjectNode payload) {
        assertThatIllegalArgumentException().isThrownBy(() -> request(payload));
    }
}
