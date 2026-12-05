package fit.iuh.se.hsbilling.service;

import fit.iuh.se.hsbilling.config.CreditPaymentConfiguration;
import fit.iuh.se.hsbilling.dto.CreditSource;
import fit.iuh.se.hsbilling.dto.CreditWalletResponse;
import fit.iuh.se.hsbilling.dto.VerifiedCreditPayment;
import fit.iuh.se.hsbilling.entity.enums.CreditOrderStatus;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentProvider;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentStatus;
import fit.iuh.se.hsbilling.event.CreditPurchaseCompleted;
import fit.iuh.se.hsbilling.repository.CreditOrderRepository;
import fit.iuh.se.hsbilling.repository.CreditPaymentAttemptRepository;
import fit.iuh.se.hsoperations.dto.command.NotificationIntent;
import fit.iuh.se.hsoperations.dto.command.OperationalEventCommand;
import fit.iuh.se.hsoperations.entity.enums.BusinessActorType;
import fit.iuh.se.hsoperations.entity.enums.BusinessDomainType;
import fit.iuh.se.hsoperations.entity.enums.BusinessEventType;
import fit.iuh.se.hsoperations.entity.enums.NotificationType;
import fit.iuh.se.hsoperations.event.OperationalEventPublisher;
import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Internal-only settlement boundary. Phase 5 adds verified PAYOS evidence here, not another wallet credit path.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CreditPurchaseCompletionService {
    /** Job đối soát thấy PayOS báo PAID nhưng không tự chốt được (thiếu mã giao dịch, số tiền lệch...). */
    public static final String PAID_NEEDS_MANUAL_REVIEW = "PayOS reports PAID but the payment could not be settled automatically";

    /**
     * Đơn bị job đối soát chuyển sang REQUIRES_REVIEW chỉ vì PayOS báo đã trả mà job chưa tự chốt được.
     * Webhook đã ký đến sau vẫn chốt được đơn đó (completePurchase vẫn đối chiếu số tiền, tiền tệ, mã link),
     * để khách đã trả tiền không bị kẹt. Các lý do review khác (lệch snapshot, trả sau khi đơn đóng) và
     * đơn do job bản cũ treo lại (lý do cũ, admin có thể đã bù tay) không thuộc diện này.
     */
    public static boolean isPaidAwaitingEvidence(CreditOrderStatus orderStatus, CreditPaymentProvider provider,
                                                 CreditPaymentStatus attemptStatus, String lastError) {
        return orderStatus == CreditOrderStatus.REQUIRES_REVIEW
                && provider == CreditPaymentProvider.PAYOS
                && attemptStatus == CreditPaymentStatus.REQUIRES_REVIEW
                && PAID_NEEDS_MANUAL_REVIEW.equals(lastError);
    }

    private final CreditOrderRepository orders;
    private final CreditPaymentAttemptRepository attempts;
    private final ConsultationCreditService credits;
    private final CreditPaymentConfiguration configuration;
    private final ApplicationEventPublisher events;
    private final OperationalEventPublisher operationalEvents;

    @Transactional
    public CreditWalletResponse completePurchase(Long orderId, Long attemptId, VerifiedCreditPayment evidence) {
        if (orderId == null || attemptId == null || evidence == null)
            throw new AppException(ErrorCode.INVALID_CREDIT_PAYMENT);
        var order = orders.findByIdForUpdate(orderId)
                .orElseThrow(() -> new AppException(ErrorCode.CREDIT_ORDER_NOT_FOUND));
        var attempt = attempts.findByIdAndOrderId(attemptId, orderId)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_CREDIT_PAYMENT));
        if (attempt.getProvider() == CreditPaymentProvider.MOCK) configuration.requireMockEnabled();
        boolean validReference = attempt.getProvider() == CreditPaymentProvider.MOCK
                ? Objects.equals(evidence.reference(), "mock:" + attemptId)
                : (attempt.getPaymentLinkId() == null || Objects.equals(evidence.paymentLinkId(), attempt.getPaymentLinkId()))
                && evidence.reference() != null && !evidence.reference().isBlank();
        if (attempt.getProvider() != evidence.provider() || !validReference
                || evidence.amountVnd() != order.getAmountVnd()
                || !Objects.equals(evidence.currency(), order.getCurrency()))
            throw new AppException(ErrorCode.INVALID_CREDIT_PAYMENT);
        if (order.getStatus() == CreditOrderStatus.PAID) {
            if (attempt.getStatus() != CreditPaymentStatus.PAID
                    || !Objects.equals(attempt.getProviderReference(), evidence.reference())
                    || !Objects.equals(attempt.getVerifiedAmountVnd(), evidence.amountVnd())
                    || !Objects.equals(attempt.getVerifiedCurrency(), evidence.currency()))
                throw new AppException(ErrorCode.INVALID_CREDIT_PAYMENT);
            return credits.getWallet(order.getMemberId());
        }
        boolean awaitingEvidence = isPaidAwaitingEvidence(order.getStatus(), attempt.getProvider(),
                attempt.getStatus(), attempt.getLastError());
        boolean payableAttempt = attempt.getStatus() == CreditPaymentStatus.PENDING
                || (attempt.getProvider() == CreditPaymentProvider.PAYOS
                && attempt.getStatus() == CreditPaymentStatus.CREATING);
        if (!awaitingEvidence && (order.getStatus() != CreditOrderStatus.PENDING_PAYMENT || !payableAttempt))
            throw new AppException(ErrorCode.INVALID_CREDIT_PAYMENT);
        CreditOrderStatus previousStatus = order.getStatus();

        // All state below joins the caller's transaction. No HTTP provider call is made while holding locks.
        var wallet = credits.credit(order.getMemberId(), order.getCreditQuantity(),
                new CreditSource(orderId), orderId.toString());
        Instant now = Instant.now();
        order.setStatus(CreditOrderStatus.PAID);
        order.setPaidAt(now);
        attempt.setStatus(CreditPaymentStatus.PAID);
        attempt.setLastError(null);
        // MOCK không có link thanh toán: ràng buộc ck_credit_attempt_provider_state bắt payment_link_id phải NULL.
        if (attempt.getProvider() == CreditPaymentProvider.PAYOS && attempt.getPaymentLinkId() == null)
            attempt.setPaymentLinkId(evidence.paymentLinkId());
        attempt.setPaidAt(now);
        attempt.setProviderReference(evidence.reference());
        attempt.setVerifiedAmountVnd(evidence.amountVnd());
        attempt.setVerifiedCurrency(evidence.currency());
        attempts.saveAndFlush(attempt);
        orders.saveAndFlush(order);
        operationalEvents.record(OperationalEventCommand.builder()
                .domainType(BusinessDomainType.CONSULTATION_CREDIT).domainId(orderId)
                .eventType(BusinessEventType.CONSULTATION_CREDIT_PURCHASED).actorType(BusinessActorType.USER)
                .actorUserId(order.getMemberId()).actorRole("MEMBER").memberId(order.getMemberId())
                .previousState(previousStatus.name()).newState(CreditOrderStatus.PAID.name())
                .idempotencyKey("credit-purchase:audit:" + orderId)
                .metadata(Map.of("quantity", Long.toString(order.getCreditQuantity()), "provider", attempt.getProvider().name()))
                .notifications(List.of(new NotificationIntent(order.getMemberId(), NotificationType.CONSULTATION_CREDIT_PURCHASED,
                        "Consultation credits added", order.getCreditQuantity() + " consultation credits were added to your wallet.",
                        BusinessDomainType.CONSULTATION_CREDIT, orderId, "credit-purchase:notification:" + orderId)))
                .build());
        var event = new CreditPurchaseCompleted(
                orderId,
                order.getMemberId(),
                order.getPackageCode(),
                order.getPackageName(),
                order.getCreditQuantity(),
                order.getAmountVnd(),
                order.getCurrency(),
                attempt.getProvider(),
                now,
                wallet.balance(),
                wallet.reserved(),
                wallet.available()
        );
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    events.publishEvent(event);
                } catch (RuntimeException ex) {
                    log.error("Credit purchase committed but event delivery failed for order {}", orderId, ex);
                }
            }
        });
        return wallet;
    }
}
