package fit.iuh.se.hsnotification.service.impl;

import fit.iuh.se.hsauth.dto.token.PasswordResetTokenClaims;
import fit.iuh.se.hsauth.service.session.AuthSessionService;
import fit.iuh.se.hsauth.service.token.PasswordResetTokenService;
import fit.iuh.se.hsnotification.dto.request.ResetPasswordRequest;
import fit.iuh.se.hsnotification.service.EmailService;
import fit.iuh.se.hsnotification.service.RedisOtpService;
import fit.iuh.se.hsshared.advice.entity.AppException;
import fit.iuh.se.hsshared.advice.entity.enums.ErrorCode;
import fit.iuh.se.hsuser.entity.UserAccount;
import fit.iuh.se.hsuser.entity.enums.AccountStatus;
import fit.iuh.se.hsuser.repository.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PasswordRecoveryServiceImplTest {

    UserAccountRepository users = mock(UserAccountRepository.class);
    RedisOtpService otps = mock(RedisOtpService.class);
    PasswordResetTokenService resetTokens = mock(PasswordResetTokenService.class);
    PasswordEncoder encoder = mock(PasswordEncoder.class);
    AuthSessionService sessions = mock(AuthSessionService.class);
    PasswordRecoveryServiceImpl service;
    UserAccount user;

    @BeforeEach
    void setUp() {
        service = new PasswordRecoveryServiceImpl(users, otps, mock(EmailService.class), resetTokens, encoder, sessions);
        user = UserAccount.builder().id(42L).email("member@example.com").status(AccountStatus.ACTIVE).build();
        when(resetTokens.validatePasswordResetToken("reset-token"))
                .thenReturn(new PasswordResetTokenClaims(42L, "member@example.com", "jti-1"));
        when(users.findById(42L)).thenReturn(Optional.of(user));
        when(encoder.encode("NewPass123@")).thenReturn("hashed");
    }

    private ResetPasswordRequest request() {
        return ResetPasswordRequest.builder().resetToken("reset-token").newPassword("NewPass123@").build();
    }

    @Test
    void resetPasswordRevokesEveryExistingSession() {
        when(otps.markPasswordResetTokenUsed("jti-1")).thenReturn(true);

        service.resetPassword(request());

        assertEquals("hashed", user.getPasswordHash());
        verify(users).save(user);
        verify(sessions).revokeAll(42L);
    }

    @Test
    void reusedResetTokenIsRejectedBeforeChangingAnything() {
        when(otps.markPasswordResetTokenUsed("jti-1")).thenReturn(false);

        AppException error = assertThrows(AppException.class, () -> service.resetPassword(request()));

        assertEquals(ErrorCode.INVALID_TOKEN, error.getErrorCode());
        verify(users, never()).save(any());
        verifyNoInteractions(sessions);
    }
}
