package com.roomscanner.pp.pms.service;



import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.roomscanner.pp.pms.model.PMSPayment;
import com.roomscanner.pp.pms.model.PMSSubscription;
import com.roomscanner.pp.pms.model.PaymentStatus;
import com.roomscanner.pp.pms.model.SubscriptionStatus;
import com.roomscanner.pp.pms.repository.PMSPaymentRepository;
import com.roomscanner.pp.pms.repository.PMSSubscriptionRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

@Service
public class PMSSubscriptionService {
   
    static final long YEARLY_PRICE_MINOR_UNITS = 20_000L; // 200.00 USD in cents
    static final String CURRENCY = "USD";
    static final int TERM_MONTHS = 12;

    private final PMSPaymentRepository paymentRepository;
    private final PMSSubscriptionRepository subscriptionRepository;
    private final Clock clock;

    public PMSSubscriptionService(PMSPaymentRepository paymentRepository,
            PMSSubscriptionRepository subscriptionRepository, Clock clock) {
        this.paymentRepository = paymentRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.clock = clock;
    }
    /** Creates a PENDING payment. No subscription exists until the gateway confirms payment. */
    @Transactional
    public PMSPayment startCheckout(UUID providerId) {
        PMSPayment payment = new PMSPayment(
                UUID.randomUUID(), providerId, YEARLY_PRICE_MINOR_UNITS, CURRENCY,
                "PMS-" + UUID.randomUUID(), // replace with the reference the processor returns
                PaymentStatus.PENDING, clock.instant());
        return paymentRepository.save(payment);
    }
    /**
     * Applies a gateway result. Safe to call more than once for the same payment.
     * Returns the subscription created by a successful payment, if there is one.
     */
    @Transactional
    public Optional<PMSSubscription> handlePaymentResult(String gatewayReference,
                                                         boolean succeeded,
                                                         String failureCode) {
        PMSPayment payment = paymentRepository.findByGatewayReference(gatewayReference)
                .orElseThrow(() -> new NoSuchElementException("Unknown payment reference"));

        if (payment.getStatus() != PaymentStatus.PENDING) {
            // Duplicate callback: return what the first callback created
            return subscriptionRepository.findByPayment_PaymentId(payment.getPaymentId());
        }

        Instant now = clock.instant();
        if (!succeeded) {
            payment.setStatus(PaymentStatus.FAILED);
            payment.setFailureCode(failureCode);
            return Optional.empty();
        }

        payment.setStatus(PaymentStatus.SUCCEEDED);
        payment.setPaidAt(now);

        // Renewals start the day after the current period ends, so paid days are not lost
        LocalDate today = LocalDate.now(clock);
        LocalDate start = currentAndUpcoming(payment.getProviderId(), today).stream()
                .findFirst()
                .map(s -> s.getPeriodEnd().plusDays(1))
                .orElse(today);
        LocalDate end = start.plusMonths(TERM_MONTHS).minusDays(1);

        PMSSubscription subscription = new PMSSubscription(
                UUID.randomUUID(), payment.getProviderId(), payment,
                SubscriptionStatus.ACTIVE, start, end, now, now);
        return Optional.of(subscriptionRepository.save(subscription));
    }
    @Transactional(readOnly = true)
    public Optional<PMSSubscription> getCurrent(UUID providerId) {
        LocalDate today = LocalDate.now(clock);
        return currentAndUpcoming(providerId, today).stream()
                .filter(s -> !s.getPeriodStart().isAfter(today))
                .findFirst();
    }

    @Transactional(readOnly = true)
    public List<PMSSubscription> getHistory(UUID providerId) {
        return subscriptionRepository.findByProviderIdOrderByPeriodStartDesc(providerId);
    }

    /** PP-PMS-S01: a provider is entitled only while a subscription period covers today. */
    @Transactional(readOnly = true)
    public boolean isEntitled(UUID providerId) {
        return getCurrent(providerId).isPresent();
    }

    /** Runs daily; marks lapsed subscriptions as EXPIRED. */
    @Scheduled(cron = "0 5 0 * * *", zone = "UTC")
    @Transactional
    public int expireLapsedSubscriptions() {
        return subscriptionRepository.expireLapsed(LocalDate.now(clock), clock.instant());
    }

    private List<PMSSubscription> currentAndUpcoming(UUID providerId, LocalDate today) {
        return subscriptionRepository
                .findByProviderIdAndStatusAndPeriodEndGreaterThanEqualOrderByPeriodEndDesc(
                        providerId, SubscriptionStatus.ACTIVE, today);
    }
}
