package fit.iuh.se.hsbilling.payment;

import fit.iuh.se.hsbilling.dto.CreditPaymentLink;
import fit.iuh.se.hsbilling.dto.CreditPaymentLookup;
import java.time.Instant;

public interface CreditPaymentGateway {
    CreditPaymentLink createPaymentLink(Long orderCode, long amountVnd, String description,
            String returnUrl, String cancelUrl, Instant expiresAt);
    CreditPaymentLookup lookupPayment(Long orderCode);
    void cancelPaymentLink(Long orderCode, String reason);
}
