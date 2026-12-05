package fit.iuh.se.hsapplication.config.security;

import fit.iuh.se.hsapplication.dto.auth.UserAuthentication;
import fit.iuh.se.hschat.repository.ConsultationParticipantRepository;
import fit.iuh.se.hsuser.entity.enums.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Gác quyền subscribe kênh thông báo realtime:
 * chỉ được nghe queue của chính mình và topic đúng vai của mình.
 */
@ExtendWith(MockitoExtension.class)
class WebSocketConfigSubscribeAuthorizationTest {

    @Mock
    JwtDecoder jwtDecoder;

    @Mock
    ConsultationParticipantRepository participantRepository;

    ChannelInterceptor interceptor;

    @BeforeEach
    void setUp() {
        WebSocketConfig config = new WebSocketConfig(jwtDecoder, participantRepository);
        ReflectionTestUtils.setField(config, "topicPrefix", "/topic");
        ReflectionTestUtils.setField(config, "queuePrefix", "/queue");
        ReflectionTestUtils.setField(config, "bearerPrefix", "Bearer ");
        ReflectionTestUtils.setField(config, "accessTokenType", "access");

        ChannelRegistration registration = mock(ChannelRegistration.class);
        config.configureClientInboundChannel(registration);
        ArgumentCaptor<ChannelInterceptor> captor = ArgumentCaptor.forClass(ChannelInterceptor.class);
        verify(registration).interceptors(captor.capture());
        interceptor = captor.getValue();
    }

    private Message<byte[]> subscribeAs(Long userId, UserRole role, String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination(destination);
        accessor.setUser(new UsernamePasswordAuthenticationToken(
                new UserAuthentication(userId, "user@test.dev", role), null, List.of()));
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void allowsSubscribingToOwnNotificationQueue() {
        Message<byte[]> message = subscribeAs(42L, UserRole.MEMBER, "/queue/notifications/42");
        assertThatCode(() -> interceptor.preSend(message, null)).doesNotThrowAnyException();
    }

    @Test
    void rejectsSubscribingToAnotherUsersNotificationQueue() {
        Message<byte[]> message = subscribeAs(42L, UserRole.MEMBER, "/queue/notifications/99");
        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void allowsSubscribingToOwnRoleTopic() {
        Message<byte[]> message = subscribeAs(7L, UserRole.DOCTOR, "/topic/notifications/roles/DOCTOR");
        assertThatCode(() -> interceptor.preSend(message, null)).doesNotThrowAnyException();
    }

    @Test
    void rejectsSubscribingToAnotherRolesTopic() {
        Message<byte[]> message = subscribeAs(7L, UserRole.MEMBER, "/topic/notifications/roles/ADMIN");
        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsNotificationSubscribeWithoutAuthentication() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/queue/notifications/42");
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ---- Kết nối: cả CONNECT và STOMP đều phải có access token hợp lệ ----

    private Message<byte[]> connectFrame(StompCommand command, String authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (authorization != null) accessor.setNativeHeader("Authorization", authorization);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void rejectsStompVerbConnectWithoutToken() {
        Message<byte[]> message = connectFrame(StompCommand.STOMP, null);
        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsConnectWithInvalidToken() {
        when(jwtDecoder.decode("bad")).thenThrow(new JwtException("bad signature"));
        Message<byte[]> message = connectFrame(StompCommand.CONNECT, "Bearer bad");
        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsRefreshTokenOnConnect() {
        when(jwtDecoder.decode("refresh")).thenReturn(Jwt.withTokenValue("refresh").header("alg", "RS256")
                .subject("42").claim("type", "refresh").claim("role", "MEMBER").build());
        Message<byte[]> message = connectFrame(StompCommand.CONNECT, "Bearer refresh");
        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void stompVerbWithValidTokenAuthenticatesTheSession() {
        when(jwtDecoder.decode("good")).thenReturn(Jwt.withTokenValue("good").header("alg", "RS256")
                .subject("42").claim("type", "access").claim("role", "MEMBER").claim("email", "m@test.dev").build());
        Message<byte[]> message = connectFrame(StompCommand.STOMP, "Bearer good");

        interceptor.preSend(message, null);

        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
        assertThat(accessor.getUser()).isInstanceOfSatisfying(UsernamePasswordAuthenticationToken.class,
                auth -> assertThat(auth.getPrincipal()).isInstanceOfSatisfying(UserAuthentication.class,
                        user -> assertThat(user.getUserId()).isEqualTo(42L)));
    }

    // ---- Client không được phát tin lên broker ----

    @Test
    void rejectsClientSendEvenWhenAuthenticated() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination("/topic/consultation-sessions/123");
        accessor.setUser(new UsernamePasswordAuthenticationToken(
                new UserAuthentication(7L, "doctor@test.dev", UserRole.DOCTOR), null, List.of()));
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage("forged".getBytes(), accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    // ---- Subscribe: mặc định từ chối, không wildcard ----

    @Test
    void allowsParticipantToSubscribeToOwnConsultationSession() {
        when(participantRepository.existsBySessionIdAndUserIdAndActiveTrue(123L, 42L)).thenReturn(true);
        Message<byte[]> message = subscribeAs(42L, UserRole.MEMBER, "/topic/consultation-sessions/123");
        assertThatCode(() -> interceptor.preSend(message, null)).doesNotThrowAnyException();
    }

    @Test
    void rejectsNonParticipantConsultationSubscribe() {
        when(participantRepository.existsBySessionIdAndUserIdAndActiveTrue(123L, 42L)).thenReturn(false);
        Message<byte[]> message = subscribeAs(42L, UserRole.MEMBER, "/topic/consultation-sessions/123");
        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsWildcardAndUnknownDestinations() {
        for (String destination : List.of("/topic/**", "/topic/*", "/queue/**", "/topic/consultation-sessions/**",
                "/topic/consultation-sessions/*", "/topic/consultation-sessions/123/**",
                "/topic/consultation-sessions/+123", "/queue/notifications/*", "/queue/notifications/42/**",
                "/topic/notifications/roles/*", "/topic/other", "/user/queue/x")) {
            Message<byte[]> message = subscribeAs(42L, UserRole.MEMBER, destination);
            assertThatThrownBy(() -> interceptor.preSend(message, null))
                    .as(destination)
                    .isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(participantRepository);
    }

    @Test
    void rejectsConsultationSubscribeWithoutAuthentication() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/consultation-sessions/123");
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, null))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(participantRepository);
    }
}
