package fit.iuh.se.hsnotification.service;

public interface RedisOtpService {

    String createForgotPasswordOtp(String email);

    boolean verifyForgotPasswordOtp(String email, String otp);

    /** Đánh dấu reset token (theo jti) đã dùng. Trả về false nếu token đã được dùng trước đó. */
    boolean markPasswordResetTokenUsed(String tokenId);
}
