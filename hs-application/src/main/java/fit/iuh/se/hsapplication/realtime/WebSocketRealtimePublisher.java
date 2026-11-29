package fit.iuh.se.hsapplication.realtime;

/**
 * Cổng phát sự kiện WebSocket dùng chung trong toàn ứng dụng.
 * Thay vì bắn trực tiếp vào in-memory SimpleBroker của riêng một node,
 * mọi sự kiện đi qua Redis Pub/Sub để Redis fan-out xuống tất cả instance
 * đang giữ kết nối STOMP của client.
 */
public interface WebSocketRealtimePublisher {

    void publish(String destination, Object payload);
}
