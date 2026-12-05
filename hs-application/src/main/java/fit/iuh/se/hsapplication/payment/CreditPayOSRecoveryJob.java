package fit.iuh.se.hsapplication.payment;

import fit.iuh.se.hsbilling.dto.CreditPaymentLookup;
import fit.iuh.se.hsbilling.dto.VerifiedCreditPayment;
import fit.iuh.se.hsbilling.entity.CreditPaymentAttempt;
import fit.iuh.se.hsbilling.entity.enums.CreditOrderStatus;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentProvider;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentStatus;
import fit.iuh.se.hsbilling.payment.CreditPaymentGateway;
import fit.iuh.se.hsbilling.repository.CreditOrderRepository;
import fit.iuh.se.hsbilling.repository.CreditPaymentAttemptRepository;
import fit.iuh.se.hsbilling.service.CreditPurchaseCompletionService;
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
    private static final String PAYOS_CURRENCY = "VND";

    private final CreditPaymentAttemptRepository attempts;
    private final CreditOrderRepository orders;
    private final CreditPaymentGateway gateway;
    private final TransactionTemplate transactions;
    private final CreditPurchaseCompletionService completion;

    @Scheduled(fixedDelayString = "${app.billing.payos.recovery-delay-ms:60000}")
    @SchedulerLock(name = "creditPayosRecovery", lockAtLeastFor = "PT30S", lockAtMostFor = "PT5M")
    public void reconcileExpired() {
        Instant now = Instant.now();
        var candidates = attempts.findTop100ByProviderAndStatusInAndExpiresAtBeforeOrderByExpiresAtAsc(
                CreditPaymentProvider.PAYOS,
                List.of(CreditPaymentStatus.CREATING, CreditPaymentStatus.PENDING), now);
        for (var attempt : candidates) reconcile(attempt);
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

    private void reconcile(CreditPaymentAttempt attempt) {
        try {
            CreditPaymentLookup payment = gateway.lookupPayment(attempt.getOrderCode());
            String providerStatus = payment.status();
            if ("PAID".equalsIgnoreCase(providerStatus)) {
                settlePaid(attempt, payment);
                return;
            }
            if ("CANCELLED".equalsIgnoreCase(providerStatus)) {
                close(attempt.getId(), CreditPaymentStatus.CANCELLED, CreditOrderStatus.CANCELLED, null);
                return;
            }
            // Link đã hết hạn phía PayOS thì không cần (và có thể không được) hủy nữa.
            if (!"EXPIRED".equalsIgnoreCase(providerStatus))
                gateway.cancelPaymentLink(attempt.getOrderCode(), "Credit checkout expired");
            close(attempt.getId(), CreditPaymentStatus.EXPIRED, CreditOrderStatus.EXPIRED, null);
        } catch (RuntimeException exception) {
            log.warn("Unable to reconcile expired credit payment attempt {}", attempt.getId(), exception);
        }
    }

    /**
     * PayOS báo đã thanh toán: cộng credit ngay bằng dữ liệu đọc từ API PayOS (server tự gọi bằng API key,
     * nên tin được như webhook đã ký). completePurchase vẫn đối chiếu số tiền, tiền tệ và mã link với đơn.
     * Không chốt được thì để REQUIRES_REVIEW; webhook hợp lệ đến sau vẫn chốt được đơn đó.
     */
    private void settlePaid(CreditPaymentAttempt attempt, CreditPaymentLookup payment) {
        if (payment.reference() != null && !payment.reference().isBlank() && payment.amountPaid() != null) {
            try {
                completion.completePurchase(attempt.getOrderId(), attempt.getId(), new VerifiedCreditPayment(
                        CreditPaymentProvider.PAYOS, payment.reference(), payment.paymentLinkId(),
                        payment.amountPaid(), PAYOS_CURRENCY));
                return;
            } catch (RuntimeException exception) {
                log.warn("PayOS reports credit payment attempt {} as PAID but it could not be settled automatically",
                        attempt.getId(), exception);
            }
        }
        close(attempt.getId(), CreditPaymentStatus.REQUIRES_REVIEW, CreditOrderStatus.REQUIRES_REVIEW,
                CreditPurchaseCompletionService.PAID_NEEDS_MANUAL_REVIEW);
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
