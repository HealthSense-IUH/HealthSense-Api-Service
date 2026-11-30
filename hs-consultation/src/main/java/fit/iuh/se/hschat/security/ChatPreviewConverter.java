package fit.iuh.se.hschat.security;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import org.springframework.stereotype.Component;

/** Hibernate obtains this converter from Spring so it shares the configured chat key. */
@Component
@Converter
public class ChatPreviewConverter implements AttributeConverter<String, String> {
    private final ChatContentCipher cipher;

    public ChatPreviewConverter(ChatContentCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public String convertToDatabaseColumn(String value) {
        return cipher.encrypt(value, "consultation_sessions:last_message_preview");
    }

    @Override
    public String convertToEntityAttribute(String value) {
        return cipher.decrypt(value, "consultation_sessions:last_message_preview");
    }
}
