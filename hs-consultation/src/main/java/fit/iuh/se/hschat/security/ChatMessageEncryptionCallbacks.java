package fit.iuh.se.hschat.security;

import fit.iuh.se.hschat.entity.ConsultationMessage;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.mapping.event.AfterConvertCallback;
import org.springframework.data.mongodb.core.mapping.event.BeforeConvertCallback;
import org.springframework.data.mongodb.core.mapping.event.BeforeSaveCallback;
import org.springframework.stereotype.Component;

/** Encrypt the BSON only, keeping the entity plaintext for response mapping and previews. */
@Component
public class ChatMessageEncryptionCallbacks implements BeforeConvertCallback<ConsultationMessage>, BeforeSaveCallback<ConsultationMessage>,
        AfterConvertCallback<ConsultationMessage> {
    private final ChatContentCipher cipher;

    public ChatMessageEncryptionCallbacks(ChatContentCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public ConsultationMessage onBeforeConvert(ConsultationMessage message, String collection) {
        // Allocate before BSON conversion: the driver otherwise assigns IDs after encryption.
        if (message.getId() == null) message.setId(new ObjectId().toHexString());
        return message;
    }

    @Override
    public ConsultationMessage onBeforeSave(ConsultationMessage message, Document document, String collection) {
        document.put("content", cipher.encrypt(message.getContent(), context(message)));
        document.put("content_encryption", "v1");
        return message;
    }

    @Override
    public ConsultationMessage onAfterConvert(ConsultationMessage message, Document document, String collection) {
        if (document.containsKey("content_encryption")) {
            if (!"v1".equals(document.getString("content_encryption"))) {
                throw new IllegalStateException("Unsupported message encryption version");
            }
            String stored = document.getString("content");
            if (stored != null && !stored.startsWith(ChatContentCipher.PREFIX)) {
                throw new IllegalStateException("Invalid encrypted message content");
            }
            message.setContent(cipher.decrypt(stored, context(message)));
        }
        return message;
    }

    private String context(ConsultationMessage message) {
        return "consultation_messages:" + message.getId() + ":" + message.getSessionId() + ":" + message.getSenderId();
    }
}
