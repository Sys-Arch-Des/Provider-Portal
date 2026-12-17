package com.roomscanner.pp.pms;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.roomscanner.pp.pms.model.PMSPayment;
import com.roomscanner.pp.pms.model.PMSSubscription;
import com.roomscanner.pp.pms.model.SubscriptionStatus;
import com.roomscanner.pp.pms.service.PMSSubscriptionService;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
@RestController
@RequestMapping("/pms/subscriptions")
public class PMSSubscriptionController {
    //Set by the API gateway after it verifies the token; clients must not be able to send it
    static final String PROVIDER_HEADER = "X-Provider-Id";

    private final PMSSubscriptionService service;

    public PMSSubscriptionController(PMSSubscriptionService service) {
        this.service = service;
    }

    @GetMapping("/current")
    public ResponseEntity<SubscriptionResponse> current(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return service.getCurrent(providerId)
                .map(s -> ResponseEntity.ok(SubscriptionResponse.from(s)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping
    public List<SubscriptionResponse> history(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return service.getHistory(providerId).stream()
                .map(SubscriptionResponse::from)
                .toList();
    }

    @PostMapping("/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public CheckoutResponse checkout(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        PMSPayment payment = service.startCheckout(providerId);
        return new CheckoutResponse(payment.getPaymentId(), payment.getGatewayReference(),
                payment.getAmount(), payment.getCurrency());
    }

    public record SubscriptionResponse(UUID subscriptionId, SubscriptionStatus status,
                                       LocalDate periodStart, LocalDate periodEnd) {
        static SubscriptionResponse from(PMSSubscription s) {
            return new SubscriptionResponse(s.getSubscriptionId(), s.getStatus(),
                    s.getPeriodStart(), s.getPeriodEnd());
        }
    }

    /** Amount is in minor units. The frontend redirects to the hosted checkout using gatewayReference. */
    public record CheckoutResponse(UUID paymentId, String gatewayReference, long amount, String currency) {}
}
