package fit.iuh.se.hsnotification.service.impl;

import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Redis giả bằng một Map để kiểm hành vi đếm, hủy và dùng một lần. */
class RedisOtpServiceImplTest {

    static final String EMAIL = "member@example.com";

    final Map<String, String> store = new HashMap<>();
    RedisOtpServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        doAnswer(inv -> { store.put(inv.getArgument(0), inv.getArgument(1)); return null; })
                .when(ops).set(anyString(), anyString(), any(Duration.class));
        when(ops.get(anyString())).thenAnswer(inv -> store.get(inv.<String>getArgument(0)));
        when(ops.increment(anyString())).thenAnswer(inv -> {
            long next = Long.parseLong(store.getOrDefault(inv.<String>getArgument(0), "0")) + 1;
            store.put(inv.getArgument(0), Long.toString(next));
            return next;
        });
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> store.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);
        when(redis.delete(anyString())).thenAnswer(inv -> store.remove(inv.<String>getArgument(0)) != null);
        when(redis.getExpire(anyString())).thenReturn(60L);

        service = new RedisOtpServiceImpl(redis);
        ReflectionTestUtils.setField(service, "otpTtl", Duration.ofMinutes(5));
        ReflectionTestUtils.setField(service, "resetTokenTtl", Duration.ofMinutes(5));
    }

    private static String wrong(String otp) {
        return otp.equals("000000") ? "000001" : "000000";
    }

    @Test
    void correctOtpWorksOnlyOnce() {
        String otp = service.createForgotPasswordOtp(EMAIL);
        assertTrue(service.verifyForgotPasswordOtp(EMAIL, otp));
        assertFalse(service.verifyForgotPasswordOtp(EMAIL, otp));
    }

    @Test
    void otpIsDiscardedAfterFiveWrongGuesses() {
        String otp = service.createForgotPasswordOtp(EMAIL);
        for (int i = 0; i < RedisOtpServiceImpl.MAX_VERIFY_ATTEMPTS; i++)
            assertFalse(service.verifyForgotPasswordOtp(EMAIL, wrong(otp)));

        assertFalse(service.verifyForgotPasswordOtp(EMAIL, otp), "the real OTP must be burned after 5 misses");
    }

    @Test
    void correctOtpStillWorksOnTheLastAllowedAttempt() {
        String otp = service.createForgotPasswordOtp(EMAIL);
        for (int i = 0; i < RedisOtpServiceImpl.MAX_VERIFY_ATTEMPTS - 1; i++)
            assertFalse(service.verifyForgotPasswordOtp(EMAIL, wrong(otp)));

        assertTrue(service.verifyForgotPasswordOtp(EMAIL, otp));
    }

    @Test
    void newOtpResetsTheWrongGuessCounter() {
        String first = service.createForgotPasswordOtp(EMAIL);
        for (int i = 0; i < RedisOtpServiceImpl.MAX_VERIFY_ATTEMPTS - 1; i++)
            assertFalse(service.verifyForgotPasswordOtp(EMAIL, wrong(first)));

        String second = service.createForgotPasswordOtp(EMAIL);
        for (int i = 0; i < RedisOtpServiceImpl.MAX_VERIFY_ATTEMPTS - 1; i++)
            assertFalse(service.verifyForgotPasswordOtp(EMAIL, wrong(second)));
        assertTrue(service.verifyForgotPasswordOtp(EMAIL, second));
    }

    @Test
    void otpIssuanceIsCappedPerEmail() {
        for (int i = 0; i < RedisOtpServiceImpl.MAX_OTPS_PER_WINDOW; i++)
            service.createForgotPasswordOtp(EMAIL);

        AppException error = assertThrows(AppException.class, () -> service.createForgotPasswordOtp(EMAIL));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, error.getErrorCode());
        assertDoesNotThrow(() -> service.createForgotPasswordOtp("other@example.com"));
    }

    @Test
    void missingOrNullOtpIsRejectedWithoutCounting() {
        assertFalse(service.verifyForgotPasswordOtp(EMAIL, "123456"));
        service.createForgotPasswordOtp(EMAIL);
        assertFalse(service.verifyForgotPasswordOtp(EMAIL, null));
    }

    @Test
    void resetTokenCanBeMarkedUsedOnlyOnce() {
        assertTrue(service.markPasswordResetTokenUsed("jti-1"));
        assertFalse(service.markPasswordResetTokenUsed("jti-1"));
        assertTrue(service.markPasswordResetTokenUsed("jti-2"));
        assertFalse(service.markPasswordResetTokenUsed(null));
        assertFalse(service.markPasswordResetTokenUsed(" "));
    }
}
