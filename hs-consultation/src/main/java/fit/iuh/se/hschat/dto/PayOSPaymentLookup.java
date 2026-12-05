package fit.iuh.se.hschat.dto;

/**
 * Trạng thái một link thanh toán đọc trực tiếp từ API PayOS (gọi bằng API key của server).
 *
 * @param reference mã giao dịch ngân hàng khi link có đúng một giao dịch; null nếu không có hoặc có nhiều giao dịch.
 */
public record PayOSPaymentLookup(String status, String paymentLinkId, Long amountPaid, String reference) {
}
