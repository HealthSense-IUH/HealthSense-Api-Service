package fit.iuh.se.hsapplication.realtime;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Bắn sự kiện WebSocket lên kênh Redis Pub/Sub để Redis phát tán đồng loạt
 * xuống mọi instance Core Service. Nếu Redis gặp sự cố tạm thời, tự động
 * fallback bắn trực tiếp xuống broker cục bộ để không mất tin ở node hiện tại.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class RedisWebSocketPublisher implements WebSocketRealtimePublisher {

    StringRedisTemplate stringRedisTemplate;
    SimpMessageSendingOperations localMessagingTemplate;
    ObjectMapper objectMapper;

    @NonFinal
    @Value("${app.websocket.redis-channel:ws:broadcast}")
    String redisChannel;

    @Override
    public void publish(String destination, Object payload) {
        try {
            String payloadJson = objectMapper.writeValueAsString(payload);
            String envelopeJson = objectMapper.writeValueAsString(
                    new WebSocketBroadcastEnvelope(destination, payloadJson)
            );
            stringRedisTemplate.convertAndSend(redisChannel, envelopeJson);
        } catch (RuntimeException exception) {
            log.warn(
                    "Redis WebSocket publish failed for destination={}, falling back to local broker: {}",
                    destination,
                    exception.getMessage()
            );
            localMessagingTemplate.convertAndSend(destination, payload);
        }
    }
}
