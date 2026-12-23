package com.roomscanner.pp.booking.order;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;

/** The PP-04 example of contract §4.5, the same in PP v0.6 and CP v0.6 §8.5. */
final class OrderFixture {
    static final EnvelopeCodec CODEC = new EnvelopeCodec();

    static final String REQUEST = """
            {
              "messageId": "m-book-1", "correlationId": "order-o-1", "type": "booking.create.request",
              "timestamp": "2026-12-01T15:03:00Z", "attempt": 1,
              "payload": {
                "orderId": "o-1", "quoteId": "q-1", "quoteRequestId": "qr-001",
                "customerId": "c-9", "customerName": "Example Customer", "customerEmail": "customer@example.com",
                "platformId": "platform-14", "providerId": "p-1", "branchId": "br-1", "roomId": "r-3",
                "membership": "PREMIUM", "checkIn": "2027-01-10", "checkOut": "2027-01-12",
                "quantity": 1, "adults": 2, "children": 0,
                "totalAmount": { "amount": 12000, "currency": "USD" },
                "paymentProvider": "PAYPAL", "cpPaymentId": "pay-1", "paymentStatus": "SUCCEEDED",
                "captureReference": "PAYPAL-CAPTURE-ID-1", "merchantReference": "o-1",
                "baseAmount": { "amount": 12000, "currency": "USD" },
                "gatewayAmount": { "amount": 12000, "currency": "USD" },
                "fxQuoteId": null, "fxRate": null, "paidAt": "2026-12-01T15:03:00Z",
                "idempotencyKey": "booking-o-1-v1"
              }
            }
            """;

    private OrderFixture() {
    }

    /** A new copy of the example payload, free to change. */
    static ObjectNode payload() {
        return (ObjectNode) CODEC.decode(REQUEST).payload();
    }

    static OrderRequest request(ObjectNode payload) {
        return OrderRequest.from(CODEC, payload);
    }
}
