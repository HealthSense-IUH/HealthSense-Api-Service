package fit.iuh.se.hsapplication.realtime;

/**
 * Khung gói tin phát qua Redis Pub/Sub: giữ nguyên destination STOMP
 * và chuỗi JSON đã được serialize theo cấu hình Jackson chuẩn của ứng dụng.
 */
public record WebSocketBroadcastEnvelope(
        String destination,
        String payloadJson
) {
}
