package fit.iuh.se.hsapplication.realtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Đăng ký listener lắng nghe kênh Redis Pub/Sub chung để mỗi instance
 * tự động nhận mọi sự kiện WebSocket được phát ra từ bất kỳ node nào.
 */
@Configuration(proxyBeanMethods = false)
public class RedisWebSocketPubSubConfig {

    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    public RedisMessageListenerContainer webSocketRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            RedisWebSocketSubscriber subscriber,
            @Value("${app.websocket.redis-channel:ws:broadcast}") String redisChannel) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new ChannelTopic(redisChannel));
        return container;
    }
}
