package fit.iuh.se.hsapplication.payment;

import fit.iuh.se.hsbilling.dto.CreditPaymentLookup;
import fit.iuh.se.hsbilling.dto.VerifiedCreditPayment;
import fit.iuh.se.hsbilling.entity.CreditPaymentAttempt;
import fit.iuh.se.hsbilling.entity.CreditPurchaseOrder;
import fit.iuh.se.hsbilling.entity.enums.CreditOrderStatus;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentProvider;
import fit.iuh.se.hsbilling.entity.enums.CreditPaymentStatus;
import fit.iuh.se.hsbilling.payment.CreditPaymentGateway;
import fit.iuh.se.hsbilling.repository.CreditOrderRepository;
import fit.iuh.se.hsbilling.repository.CreditPaymentAttemptRepository;
import fit.iuh.se.hsbilling.service.CreditPurchaseCompletionService;
import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CreditPayOSRecoveryJobTest {

    @Mock CreditPaymentAttemptRepository attempts;
    @Mock CreditOrderRepository orders;
    @Mock CreditPaymentGateway gateway;
    @Mock TransactionTemplate transactions;
    @Mock CreditPurchaseCompletionService completion;

    CreditPayOSRecoveryJob job;

    @BeforeEach
    void setUp() {
        job = new CreditPayOSRecoveryJob(attempts, orders, gateway, transactions, completion);
    }

    private void runTransactionsInline() {
        doAnswer(inv -> {
            Consumer<TransactionStatus> cb = inv.getArgument(0);
            cb.accept(null);
            return null;
        }).when(transactions).executeWithoutResult(any());
    }

    private static CreditPaymentAttempt attempt(long id, long orderId, CreditPaymentStatus status, String lastError) {
        return CreditPaymentAttempt.builder().id(id).orderId(orderId).provider(CreditPaymentProvider.PAYOS)
                .status(status).orderCode(9000L + id).lastError(lastError).build();
    }

    private void expiredCandidates(CreditPaymentAttempt... candidates) {
        when(attempts.findTop100ByProviderAndStatusInAndExpiresAtBeforeOrderByExpiresAtAsc(any(), any(), any()))
                .thenReturn(List.of(candidates));
    }

    @Test
    @SuppressWarnings("unchecked")
    void expiresOrphanPendingOrdersWithNoAttempts() {
        CreditPurchaseOrder orphan = CreditPurchaseOrder.builder()
                .id(501L)
                .status(CreditOrderStatus.PENDING_PAYMENT)
                .build();
        expiredCandidates();
        when(orders.findOrphanPendingOrdersCreatedBefore(any(Instant.class))).thenReturn(List.of(orphan));
        when(orders.findByIdForUpdate(501L)).thenReturn(Optional.of(orphan));
        when(attempts.findFirstByOrderIdOrderByAttemptNumberDesc(501L)).thenReturn(Optional.empty());
        runTransactionsInline();

        job.reconcileExpired();

        assertEquals(CreditOrderStatus.EXPIRED, orphan.getStatus());
        verify(orders).saveAndFlush(orphan);
    }

    @Test
    void paidAtPayOSIsSettledWithProviderEvidenceInsteadOfParkedForReview() {
        CreditPaymentAttempt pending = attempt(11L, 101L, CreditPaymentStatus.PENDING, null);
        expiredCandidates(pending);
        when(gateway.lookupPayment(9011L)).thenReturn(new CreditPaymentLookup("PAID", "link-11", 50_000L, "FT123"));

        job.reconcileExpired();

        verify(completion).completePurchase(101L, 11L,
                new VerifiedCreditPayment(CreditPaymentProvider.PAYOS, "FT123", "link-11", 50_000L, "VND"));
        verify(gateway, never()).cancelPaymentLink(anyLong(), anyString());
        verify(transactions, never()).executeWithoutResult(any());
    }

    @Test
    void paidWithoutUsableEvidenceIsParkedForManualReview() {
        CreditPaymentAttempt pending = attempt(12L, 102L, CreditPaymentStatus.PENDING, null);
        CreditPurchaseOrder order = CreditPurchaseOrder.builder().id(102L).status(CreditOrderStatus.PENDING_PAYMENT).build();
        expiredCandidates(pending);
        when(gateway.lookupPayment(9012L)).thenReturn(new CreditPaymentLookup("PAID", "link-12", 50_000L, null));
        when(attempts.findByIdForUpdate(12L)).thenReturn(Optional.of(pending));
        when(orders.findByIdForUpdate(102L)).thenReturn(Optional.of(order));
        runTransactionsInline();

        job.reconcileExpired();

        verifyNoInteractions(completion);
        assertEquals(CreditPaymentStatus.REQUIRES_REVIEW, pending.getStatus());
        assertEquals(CreditOrderStatus.REQUIRES_REVIEW, order.getStatus());
        assertEquals(CreditPurchaseCompletionService.PAID_NEEDS_MANUAL_REVIEW, pending.getLastError());
    }

    @Test
    void settlementRejectedByCompletionFallsBackToManualReview() {
        CreditPaymentAttempt pending = attempt(13L, 103L, CreditPaymentStatus.PENDING, null);
        CreditPurchaseOrder order = CreditPurchaseOrder.builder().id(103L).status(CreditOrderStatus.PENDING_PAYMENT).build();
        expiredCandidates(pending);
        when(gateway.lookupPayment(9013L)).thenReturn(new CreditPaymentLookup("PAID", "link-13", 1L, "FT-LOW"));
        doThrow(new AppException(ErrorCode.INVALID_CREDIT_PAYMENT))
                .when(completion).completePurchase(eq(103L), eq(13L), any());
        when(attempts.findByIdForUpdate(13L)).thenReturn(Optional.of(pending));
        when(orders.findByIdForUpdate(103L)).thenReturn(Optional.of(order));
        runTransactionsInline();

        job.reconcileExpired();

        assertEquals(CreditOrderStatus.REQUIRES_REVIEW, order.getStatus());
        assertEquals(CreditPurchaseCompletionService.PAID_NEEDS_MANUAL_REVIEW, pending.getLastError());
    }

    @Test
    void expiredAtPayOSIsClosedWithoutCallingCancel() {
        CreditPaymentAttempt pending = attempt(14L, 104L, CreditPaymentStatus.PENDING, null);
        CreditPurchaseOrder order = CreditPurchaseOrder.builder().id(104L).status(CreditOrderStatus.PENDING_PAYMENT).build();
        expiredCandidates(pending);
        when(gateway.lookupPayment(9014L)).thenReturn(new CreditPaymentLookup("EXPIRED", "link-14", 0L, null));
        when(attempts.findByIdForUpdate(14L)).thenReturn(Optional.of(pending));
        when(orders.findByIdForUpdate(104L)).thenReturn(Optional.of(order));
        runTransactionsInline();

        job.reconcileExpired();

        verify(gateway, never()).cancelPaymentLink(anyLong(), anyString());
        assertEquals(CreditOrderStatus.EXPIRED, order.getStatus());
        assertEquals(CreditPaymentStatus.EXPIRED, pending.getStatus());
    }
}
