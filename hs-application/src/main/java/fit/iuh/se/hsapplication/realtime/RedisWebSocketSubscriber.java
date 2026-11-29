package fit.iuh.se.hsapplication.realtime;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;

/**
 * Nhận sự kiện fan-out từ kênh Redis Pub/Sub rồi đẩy xuống STOMP SimpleBroker
 * cục bộ để gửi tới các client WebSocket đang kết nối vào instance này.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class RedisWebSocketSubscriber implements MessageListener {

    SimpMessageSendingOperations messagingTemplate;
    ObjectMapper objectMapper;

    @Override
    public void onMessage(@NonNull Message message, @Nullable byte[] pattern) {
        try {
            String raw = new String(message.getBody(), StandardCharsets.UTF_8);
            WebSocketBroadcastEnvelope envelope = objectMapper.readValue(raw, WebSocketBroadcastEnvelope.class);
            if (envelope == null
                    || envelope.destination() == null
                    || envelope.destination().isBlank()
                    || envelope.payloadJson() == null) {
                log.warn("Ignored invalid WebSocket broadcast envelope from Redis");
                return;
            }
            JsonNode payloadNode = objectMapper.readTree(envelope.payloadJson());
            messagingTemplate.convertAndSend(envelope.destination(), payloadNode);
        } catch (RuntimeException exception) {
            log.warn("Failed to relay WebSocket broadcast from Redis: {}", exception.getMessage());
        }
    }
}
