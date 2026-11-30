package fit.iuh.se.hschat.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** Authenticated encryption for persisted chat content; never log plaintext or keys. */
@Component
public class ChatContentCipher {
    static final String PREFIX = "hs-chat:v1:";
    private static final int NONCE_BYTES = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public ChatContentCipher(@Value("${app.chat.encryption-key}") String encodedKey) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("CHAT_ENCRYPTION_KEY must be Base64 encoding of 32 random bytes");
        }
        if (decoded.length != 32) {
            throw new IllegalArgumentException("CHAT_ENCRYPTION_KEY must encode exactly 32 bytes");
        }
        key = new SecretKeySpec(decoded, "AES");
        java.util.Arrays.fill(decoded, (byte) 0);
    }

    public String encrypt(String plaintext, String context) {
        if (plaintext == null) return null;
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, nonce, context);
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer
                    .allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Unable to encrypt chat content", exception);
        }
    }

    /** Unmarked values are legacy plaintext. Marked ciphertext must authenticate successfully. */
    public String decrypt(String stored, String context) {
        if (stored == null || !stored.startsWith("hs-chat:")) return stored;
        if (!stored.startsWith(PREFIX)) throw new IllegalStateException("Unsupported chat encryption version");
        try {
            byte[] payload = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (payload.length < NONCE_BYTES + 16) throw new IllegalArgumentException("Invalid payload");
            byte[] nonce = java.util.Arrays.copyOf(payload, NONCE_BYTES);
            byte[] plaintext = cipher(Cipher.DECRYPT_MODE, nonce, context)
                    .doFinal(payload, NONCE_BYTES, payload.length - NONCE_BYTES);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("Unable to decrypt chat content", exception);
        }
    }

    private Cipher cipher(int mode, byte[] nonce, String context) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
