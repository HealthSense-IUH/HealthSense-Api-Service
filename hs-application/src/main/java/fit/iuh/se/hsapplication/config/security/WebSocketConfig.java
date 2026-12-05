package fit.iuh.se.hsapplication.config.security;

import fit.iuh.se.hsapplication.dto.auth.UserAuthentication;
import fit.iuh.se.hschat.repository.ConsultationParticipantRepository;
import fit.iuh.se.hsuser.entity.enums.UserRole;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

@Configuration(proxyBeanMethods = false)
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    JwtDecoder jwtDecoder;
    ConsultationParticipantRepository participantRepository;

    @NonFinal
    @Value("${app.websocket.endpoint}")
    String endpoint;

    @NonFinal
    @Value("${app.websocket.allowed-origin-patterns}")
    String allowedOriginPatterns;

    @NonFinal
    @Value("${app.websocket.application-destination-prefix}")
    String applicationDestinationPrefix;

    @NonFinal
    @Value("${app.websocket.topic-prefix}")
    String topicPrefix;

    @NonFinal
    @Value("${app.websocket.queue-prefix}")
    String queuePrefix;

    @NonFinal
    @Value("${app.websocket.bearer-prefix}")
    String bearerPrefix;

    @NonFinal
    @Value("${app.websocket.access-token-type:access}")
    String accessTokenType;

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint(endpoint)
                .setAllowedOriginPatterns(splitCsv(allowedOriginPatterns))
                .withSockJS();
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker(topicPrefix, queuePrefix);
        registry.setApplicationDestinationPrefixes(applicationDestinationPrefix);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null || accessor.getCommand() == null)
                    return message;

                switch (accessor.getCommand()) {
                    // STOMP 1.2 cho phép mở kết nối bằng cả CONNECT lẫn STOMP: cả hai đều phải có access token.
                    case CONNECT, STOMP -> accessor.setUser(authenticate(accessor));
                    case SUBSCRIBE -> authorizeSubscribe(accessor);
                    // Server không có @MessageMapping; mọi tin realtime do server phát sau khi lưu qua REST.
                    // SEND từ client đi thẳng vào broker nên phải chặn, nếu không client tự phát tin giả lên topic.
                    case SEND -> throw new AccessDeniedException("Clients may not send messages over WebSocket");
                    default -> {
                        // UNSUBSCRIBE, DISCONNECT, ACK, NACK... không mở thêm quyền đọc hay ghi.
                    }
                }
                return message;
            }
        });
    }

    private UsernamePasswordAuthenticationToken authenticate(StompHeaderAccessor accessor) {
        String authorizationHeader = accessor.getFirstNativeHeader(HttpHeaders.AUTHORIZATION);
        if (authorizationHeader == null || !authorizationHeader.startsWith(bearerPrefix))
            throw new AccessDeniedException("Missing access token");

        try {
            Jwt jwt = jwtDecoder.decode(authorizationHeader.substring(bearerPrefix.length()));
            String tokenType = jwt.getClaimAsString("type");
            if (!accessTokenType.equals(tokenType))
                throw new AccessDeniedException("JWT is not an access token");

            UserRole role = UserRole.valueOf(jwt.getClaimAsString("role"));
            UserAuthentication principal = new UserAuthentication(
                    Long.valueOf(Objects.requireNonNull(jwt.getSubject())),
                    jwt.getClaimAsString("email"),
                    role
            );

            return new UsernamePasswordAuthenticationToken(
                    principal,
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))
            );
        } catch (JwtException | IllegalArgumentException exception) {
            throw new AccessDeniedException("Invalid access token", exception);
        }
    }

    /**
     * Mặc định từ chối. Chỉ cho subscribe đúng ba dạng đích server thực sự phát:
     * - topic phiên tư vấn mà người dùng đang tham gia,
     * - queue thông báo của chính mình,
     * - topic thông báo theo đúng vai của mình.
     * So khớp chính xác (không wildcard) vì SimpleBroker coi '*' và '**' trong đích subscribe là pattern.
     */
    private void authorizeSubscribe(StompHeaderAccessor accessor) {
        UserAuthentication user = extractCurrentUser(accessor);
        String destination = accessor.getDestination();
        if (destination == null)
            throw new AccessDeniedException("Missing subscription destination");

        String sessionTopicPrefix = topicPrefix + "/consultation-sessions/";
        if (destination.startsWith(sessionTopicPrefix)) {
            long sessionId = parseId(destination.substring(sessionTopicPrefix.length()));
            if (!participantRepository.existsBySessionIdAndUserIdAndActiveTrue(sessionId, user.getUserId()))
                throw new AccessDeniedException("You are not allowed to subscribe to this consultation session");
            return;
        }

        if (destination.equals(queuePrefix + "/notifications/" + user.getUserId()))
            return;

        if (destination.equals(topicPrefix + "/notifications/roles/" + user.getRole().name()))
            return;

        throw new AccessDeniedException("Subscription destination is not allowed");
    }

    private UserAuthentication extractCurrentUser(StompHeaderAccessor accessor) {
        if (!(accessor.getUser() instanceof UsernamePasswordAuthenticationToken authentication)
                || !(authentication.getPrincipal() instanceof UserAuthentication user))
            throw new AccessDeniedException("Missing websocket authentication");

        return user;
    }

    /** Chỉ nhận chuỗi toàn chữ số: chặn wildcard, đường dẫn con và dấu '+'/'-' mà Long.valueOf chấp nhận. */
    private long parseId(String value) {
        if (value.isEmpty() || value.length() > 19 || !value.chars().allMatch(c -> c >= '0' && c <= '9'))
            throw new AccessDeniedException("Invalid consultation session topic");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new AccessDeniedException("Invalid consultation session topic", exception);
        }
    }

    private String[] splitCsv(String value) {
        return Stream.of(value.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toArray(String[]::new);
    }
}
