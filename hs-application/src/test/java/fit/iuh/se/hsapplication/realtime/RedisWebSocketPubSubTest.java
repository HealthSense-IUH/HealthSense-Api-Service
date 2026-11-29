package fit.iuh.se.hsapplication.realtime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RedisWebSocketPubSubTest {

    @Mock
    StringRedisTemplate stringRedisTemplate;

    @Mock
    SimpMessageSendingOperations messagingTemplate;

    ObjectMapper objectMapper;
    RedisWebSocketPublisher publisher;
    RedisWebSocketSubscriber subscriber;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        publisher = new RedisWebSocketPublisher(stringRedisTemplate, messagingTemplate, objectMapper);
        ReflectionTestUtils.setField(publisher, "redisChannel", "ws:broadcast");
        subscriber = new RedisWebSocketSubscriber(messagingTemplate, objectMapper);
    }

    @Test
    void publishSendsEnvelopeToRedisAndSubscriberRelaysToLocalBroker() {
        Map<String, Object> payload = Map.of("type", "NEW_MESSAGE", "sessionId", "1234567890123456789");

        publisher.publish("/topic/consultation-sessions/99", payload);

        ArgumentCaptor<String> envelopeCaptor = ArgumentCaptor.forClass(String.class);
        verify(stringRedisTemplate).convertAndSend(eq("ws:broadcast"), envelopeCaptor.capture());
        verifyNoInteractions(messagingTemplate);

        // Mô phỏng Redis fan-out gói tin này xuống subscriber trên instance
        byte[] rawBytes = envelopeCaptor.getValue().getBytes(StandardCharsets.UTF_8);
        subscriber.onMessage(
                new DefaultMessage("ws:broadcast".getBytes(StandardCharsets.UTF_8), rawBytes),
                null
        );

        ArgumentCaptor<Object> relayedCaptor = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/consultation-sessions/99"), relayedCaptor.capture());

        assertInstanceOf(JsonNode.class, relayedCaptor.getValue());
        JsonNode node = (JsonNode) relayedCaptor.getValue();
        assertEquals("NEW_MESSAGE", node.get("type").asString());
        assertEquals("1234567890123456789", node.get("sessionId").asString());
    }

    @Test
    void publishFallsBackToLocalBrokerWhenRedisFails() {
        Map<String, String> ping = Map.of("type", "PAYMENT_CONFIRMED");
        doThrow(new IllegalStateException("redis unreachable"))
                .when(stringRedisTemplate)
                .convertAndSend(eq("ws:broadcast"), anyString());

        publisher.publish("/queue/notifications/42", ping);

        verify(messagingTemplate).convertAndSend("/queue/notifications/42", ping);
    }

    @Test
    void subscriberIgnoresMalformedPayloadWithoutThrowing() {
        byte[] broken = "not-valid-json".getBytes(StandardCharsets.UTF_8);
        assertDoesNotThrow(() -> subscriber.onMessage(
                new DefaultMessage("ws:broadcast".getBytes(StandardCharsets.UTF_8), broken),
                null
        ));
        verifyNoInteractions(messagingTemplate);
    }
}
