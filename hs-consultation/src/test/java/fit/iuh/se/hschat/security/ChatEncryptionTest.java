package fit.iuh.se.hschat.security;

import fit.iuh.se.hschat.entity.ConsultationMessage;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class ChatEncryptionTest {
    private final ChatContentCipher cipher = new ChatContentCipher(key((byte) 1));
    private final ChatMessageEncryptionCallbacks callbacks = new ChatMessageEncryptionCallbacks(cipher);
    private final String text = "Bác sĩ ơi, hôm nay tôi thấy tim đập nhanh 🫀";

    @Test
    void encryptsVietnameseWithFreshNoncesAndAuthenticatesContext() {
        String encrypted = cipher.encrypt(text, "message:1");
        assertFalse(encrypted.contains(text));
        assertNotEquals(encrypted, cipher.encrypt(text, "message:1"));
        assertEquals(text, cipher.decrypt(encrypted, "message:1"));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(encrypted, "message:2"));
        assertThrows(IllegalStateException.class,
                () -> new ChatContentCipher(key((byte) 2)).decrypt(encrypted, "message:1"));
    }

    @Test
    void rejectsTamperedOrMalformedCiphertextAndInvalidKeys() {
        String encrypted = cipher.encrypt(text, "message:1");
        byte[] payload = Base64.getDecoder().decode(encrypted.substring(ChatContentCipher.PREFIX.length()));
        payload[payload.length - 1] ^= 1;
        String tampered = ChatContentCipher.PREFIX + Base64.getEncoder().encodeToString(payload);
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(tampered, "message:1"));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt("hs-chat:v1:bad", "message:1"));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt("hs-chat:v2:data", "message:1"));
        assertThrows(IllegalArgumentException.class, () -> new ChatContentCipher("not-base64!"));
        assertThrows(IllegalArgumentException.class, () -> new ChatContentCipher(""));
    }

    @Test
    void legacyNullAndEmptyValuesRemainReadable() {
        assertEquals(text, cipher.decrypt(text, "context"));
        assertNull(cipher.encrypt(null, "context"));
        assertNull(cipher.decrypt(null, "context"));
        assertEquals("", cipher.decrypt(cipher.encrypt("", "context"), "context"));
    }

    @Test
    void bsonIsEncryptedButSaveResponseStaysPlaintextAndHistoryIsDecrypted() {
        ConsultationMessage original = message(text);
        Document document = new Document("content", text);
        assertSame(original, callbacks.onBeforeSave(original, document, "consultation_messages"));
        assertEquals(text, original.getContent());
        assertNotEquals(text, document.getString("content"));
        assertEquals("v1", document.getString("content_encryption"));

        ConsultationMessage loaded = message(document.getString("content"));
        callbacks.onAfterConvert(loaded, document, "consultation_messages");
        assertEquals(text, loaded.getContent());

        // A save after reading must encrypt once, rather than double-encrypting.
        callbacks.onBeforeSave(loaded, document, "consultation_messages");
        callbacks.onAfterConvert(message(document.getString("content")), document, "consultation_messages");
        assertEquals(text, cipher.decrypt(document.getString("content"), "consultation_messages:abc:10:20"));
    }

    @Test
    void legacyMessageCanContainEncryptionPrefixWithoutBeingMistakenForCiphertext() {
        ConsultationMessage legacy = message("hs-chat:v1:just a user message");
        callbacks.onAfterConvert(legacy, new Document("content", legacy.getContent()), "consultation_messages");
        assertEquals("hs-chat:v1:just a user message", legacy.getContent());
    }

    @Test
    void rejectsRelocatedMessageAndMarkedPlaintext() {
        Document document = new Document();
        callbacks.onBeforeSave(message(text), document, "consultation_messages");
        ConsultationMessage relocated = message(document.getString("content"));
        relocated.setSessionId(999L);
        assertThrows(IllegalStateException.class,
                () -> callbacks.onAfterConvert(relocated, document, "consultation_messages"));
        document.put("content", text);
        assertThrows(IllegalStateException.class,
                () -> callbacks.onAfterConvert(message(text), document, "consultation_messages"));
    }

    @Test
    void previewConverterProtectsUnicodePreviewAndReadsLegacyPreview() {
        ChatPreviewConverter converter = new ChatPreviewConverter(cipher);
        String preview = "🫀".repeat(120);
        String stored = converter.convertToDatabaseColumn(preview);
        assertTrue(stored.length() > 500); // PostgreSQL column must be TEXT.
        assertEquals(preview, converter.convertToEntityAttribute(stored));
        assertEquals(text, converter.convertToEntityAttribute(text));
        assertNull(converter.convertToDatabaseColumn(null));
        assertNull(converter.convertToEntityAttribute(null));
    }

    private ConsultationMessage message(String content) {
        return ConsultationMessage.builder().id("abc").sessionId(10L).senderId(20L).content(content).build();
    }

    private static String key(byte value) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, value);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
