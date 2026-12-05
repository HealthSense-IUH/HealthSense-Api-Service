package fit.iuh.se.hsnotification.service.impl;

import fit.iuh.se.hsnotification.service.RedisOtpService;
import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;

/**
 * OTP quên mật khẩu. Giới hạn theo email (không phụ thuộc IP, vì IP có thể giả qua header proxy):
 * - mỗi OTP chỉ được nhập sai {@value #MAX_VERIFY_ATTEMPTS} lần, sau đó bị hủy;
 * - mỗi email chỉ được cấp {@value #MAX_OTPS_PER_WINDOW} OTP mỗi giờ.
 * Nhờ vậy kẻ dò mã chỉ có tối đa 25 lần đoán / giờ / email trên 1.000.000 khả năng.
 */
@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class RedisOtpServiceImpl implements RedisOtpService {

    static final int MAX_VERIFY_ATTEMPTS = 5;
    static final int MAX_OTPS_PER_WINDOW = 5;
    static final Duration OTP_ISSUE_WINDOW = Duration.ofHours(1);

    private static final String FORGOT_PASSWORD_OTP_PREFIX = "notification:forgot-password:otp:";
    private static final String OTP_ATTEMPTS_PREFIX = "notification:forgot-password:otp-attempts:";
    private static final String OTP_ISSUED_PREFIX = "notification:forgot-password:otp-issued:";
    private static final String USED_RESET_TOKEN_PREFIX = "notification:forgot-password:used-reset-token:";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    StringRedisTemplate redisTemplate;

    @NonFinal
    @Value("${app.notification.otp.ttl}")
    Duration otpTtl;

    @NonFinal
    @Value("${app.notification.reset-token.ttl}")
    Duration resetTokenTtl;

    @Override
    public String createForgotPasswordOtp(String email) {
        if (incrementWithin(OTP_ISSUED_PREFIX + email, OTP_ISSUE_WINDOW) > MAX_OTPS_PER_WINDOW)
            throw AppException.of(ErrorCode.TOO_MANY_REQUESTS, "detail.otp-too-many-requests");

        String otp = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        redisTemplate.opsForValue().set(key(email), otp, otpTtl);
        redisTemplate.delete(attemptsKey(email));
        return otp;
    }

    @Override
    public boolean verifyForgotPasswordOtp(String email, String otp) {
        String redisKey = key(email);
        String storedOtp = redisTemplate.opsForValue().get(redisKey);
        if (storedOtp == null || otp == null) return false;

        // Đếm trước khi so: mỗi lần thử đều tốn một lượt, kể cả khi gửi song song.
        long attempts = incrementWithin(attemptsKey(email), otpTtl);
        if (attempts > MAX_VERIFY_ATTEMPTS) {
            discardOtp(email);
            return false;
        }

        if (MessageDigest.isEqual(storedOtp.getBytes(StandardCharsets.UTF_8), otp.getBytes(StandardCharsets.UTF_8))) {
            // Chỉ request xóa được khóa mới được dùng OTP: hai request đúng cùng lúc thì một cái bị từ chối.
            boolean consumed = Boolean.TRUE.equals(redisTemplate.delete(redisKey));
            redisTemplate.delete(attemptsKey(email));
            return consumed;
        }

        if (attempts >= MAX_VERIFY_ATTEMPTS) discardOtp(email);
        return false;
    }

    @Override
    public boolean markPasswordResetTokenUsed(String tokenId) {
        if (tokenId == null || tokenId.isBlank()) return false;
        return Boolean.TRUE.equals(redisTemplate.opsForValue()
                .setIfAbsent(USED_RESET_TOKEN_PREFIX + tokenId, "1", resetTokenTtl));
    }

    private long incrementWithin(String counterKey, Duration window) {
        Long count = redisTemplate.opsForValue().increment(counterKey);
        // Gắn TTL cả khi lần trước tăng xong mà chưa kịp đặt TTL, để bộ đếm không sống mãi.
        if (count == null || count == 1 || Long.valueOf(-1L).equals(redisTemplate.getExpire(counterKey)))
            redisTemplate.expire(counterKey, window);
        return count == null ? Long.MAX_VALUE : count;
    }

    private void discardOtp(String email) {
        redisTemplate.delete(key(email));
        redisTemplate.delete(attemptsKey(email));
    }

    private String key(String email) {
        return FORGOT_PASSWORD_OTP_PREFIX + email;
    }

    private String attemptsKey(String email) {
        return OTP_ATTEMPTS_PREFIX + email;
    }
}
