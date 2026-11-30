-- AES-GCM ciphertext includes a nonce, authentication tag and Base64 overhead.
ALTER TABLE consultation_sessions ALTER COLUMN last_message_preview TYPE TEXT;
