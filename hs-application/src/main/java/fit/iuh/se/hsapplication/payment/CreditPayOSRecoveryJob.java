package fit.iuh.se.hsapplication.payment;

import fit.iuh.se.hsbilling.entity.enums.CreditOrderStatus;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentProvider;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentStatus;
import fit.iuh.se.hsbilling.payment.CreditPaymentGateway;
import fit.iuh.se.hsbilling.repository.CreditOrderRepository;
import fit.iuh.se.hsbilling.repository.CreditPaymentAttemptRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class CreditPayOSRecoveryJob {
    private static final Duration ORPHAN_PENDING_ORDER_TTL = Duration.ofHours(1);

    private final CreditPaymentAttemptRepository attempts;
    private final CreditOrderRepository orders;
    private final CreditPaymentGateway gateway;
    private final TransactionTemplate transactions;

    @Scheduled(fixedDelayString = "${app.billing.payos.recovery-delay-ms:60000}")
    @SchedulerLock(name = "creditPayosRecovery", lockAtLeastFor = "PT30S", lockAtMostFor = "PT5M")
    public void reconcileExpired() {
        Instant now = Instant.now();
        var candidates = attempts.findTop100ByProviderAndStatusInAndExpiresAtBeforeOrderByExpiresAtAsc(
                CreditPaymentProvider.PAYOS,
                List.of(CreditPaymentStatus.CREATING, CreditPaymentStatus.PENDING), now);
        for (var attempt : candidates) reconcile(attempt.getId(), attempt.getOrderCode());
        expireOrphanPendingOrders(now.minus(ORPHAN_PENDING_ORDER_TTL));
    }

    private void expireOrphanPendingOrders(Instant cutoff) {
        var orphanOrders = orders.findOrphanPendingOrdersCreatedBefore(cutoff);
        for (var orphan : orphanOrders) {
            try {
                transactions.executeWithoutResult(status -> orders.findByIdForUpdate(orphan.getId()).ifPresent(locked -> {
                    if (locked.getStatus() == CreditOrderStatus.PENDING_PAYMENT
                            && attempts.findFirstByOrderIdOrderByAttemptNumberDesc(locked.getId()).isEmpty()) {
                        locked.setStatus(CreditOrderStatus.EXPIRED);
                        orders.saveAndFlush(locked);
                    }
                }));
            } catch (RuntimeException exception) {
                log.warn("Unable to expire orphan pending credit order {}", orphan.getId(), exception);
            }
        }
    }

    private void reconcile(Long attemptId, Long orderCode) {
        try {
            String providerStatus = gateway.getPaymentStatus(orderCode);
            if ("PAID".equalsIgnoreCase(providerStatus)) {
                close(attemptId, CreditPaymentStatus.REQUIRES_REVIEW, CreditOrderStatus.REQUIRES_REVIEW,
                        "PayOS reports PAID but no verified webhook evidence was stored");
                return;
            }
            if ("CANCELLED".equalsIgnoreCase(providerStatus)) {
                close(attemptId, CreditPaymentStatus.CANCELLED, CreditOrderStatus.CANCELLED, null);
                return;
            }
            gateway.cancelPaymentLink(orderCode, "Credit checkout expired");
            close(attemptId, CreditPaymentStatus.EXPIRED, CreditOrderStatus.EXPIRED, null);
        } catch (RuntimeException exception) {
            log.warn("Unable to reconcile expired credit payment attempt {}", attemptId, exception);
        }
    }

    private void close(Long attemptId, CreditPaymentStatus attemptStatus, CreditOrderStatus orderStatus, String error) {
        transactions.executeWithoutResult(status -> attempts.findByIdForUpdate(attemptId).ifPresent(attempt -> {
            if (attempt.getStatus() == CreditPaymentStatus.PAID) return;
            var order = orders.findByIdForUpdate(attempt.getOrderId()).orElse(null);
            if (order == null || order.getStatus() == CreditOrderStatus.PAID) return;
            attempt.setStatus(attemptStatus);
            attempt.setLastError(error);
            order.setStatus(orderStatus);
            attempts.saveAndFlush(attempt);
            orders.saveAndFlush(order);
        }));
    }
}
