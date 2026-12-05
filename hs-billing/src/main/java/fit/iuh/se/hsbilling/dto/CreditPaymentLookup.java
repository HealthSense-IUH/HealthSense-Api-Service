package fit.iuh.se.hsbilling.dto;

/**
 * Trạng thái thanh toán đọc trực tiếp từ nhà cung cấp (server gọi API bằng khóa của mình).
 *
 * @param reference mã giao dịch khi có đúng một giao dịch; null nếu không xác định được.
 */
public record CreditPaymentLookup(String status, String paymentLinkId, Long amountPaid, String reference) {
}
