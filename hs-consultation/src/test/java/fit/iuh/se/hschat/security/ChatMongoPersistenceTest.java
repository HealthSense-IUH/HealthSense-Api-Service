package fit.iuh.se.hschat.security;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import fit.iuh.se.hschat.entity.ConsultationMessage;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.support.PersistenceExceptionTranslator;
import org.springframework.data.mapping.callback.EntityCallbacks;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatMongoPersistenceTest {
    @Test
    @SuppressWarnings("unchecked")
    void templateAssignsIdBeforeEncryptionAndReturnsPlaintextEntity() throws Exception {
        MongoDatabaseFactory factory = mock(MongoDatabaseFactory.class);
        MongoDatabase database = mock(MongoDatabase.class);
        MongoCollection<Document> collection = mock(MongoCollection.class);
        when(factory.getMongoDatabase()).thenReturn(database);
        when(factory.getExceptionTranslator()).thenReturn(mock(PersistenceExceptionTranslator.class));
        when(database.getCollection(anyString(), eq(Document.class))).thenReturn(collection);
        when(collection.withWriteConcern(any())).thenReturn(collection);

        MongoMappingContext context = new MongoMappingContext();
        MongoCustomConversions conversions = MongoCustomConversions.create(adapter -> {});
        context.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
        context.afterPropertiesSet();
        MappingMongoConverter converter = new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, context);
        converter.setCustomConversions(conversions);
        converter.afterPropertiesSet();
        MongoTemplate template = new MongoTemplate(factory, converter);
        ChatContentCipher cipher = new ChatContentCipher(Base64.getEncoder().encodeToString(new byte[32]));
        ChatMessageEncryptionCallbacks callbacks = new ChatMessageEncryptionCallbacks(cipher);
        template.setEntityCallbacks(EntityCallbacks.create(callbacks));

        ConsultationMessage message = ConsultationMessage.builder()
                .sessionId(10L).senderId(20L).content("Tin nhắn riêng tư").build();
        // MongoRepository.save delegates new entities to insert, existing entities to save.
        ConsultationMessage saved = template.insert(message);
        ArgumentCaptor<Document> stored = ArgumentCaptor.forClass(Document.class);
        verify(collection).insertOne(stored.capture());
        assertNotNull(saved.getId());
        assertEquals("Tin nhắn riêng tư", saved.getContent());
        assertNotEquals(saved.getContent(), stored.getValue().getString("content"));

        ConsultationMessage loaded = converter.read(ConsultationMessage.class, stored.getValue());
        callbacks.onAfterConvert(loaded, stored.getValue(), "consultation_messages");
        assertEquals(saved.getId(), loaded.getId());
        assertEquals(saved.getContent(), loaded.getContent());

        template.save(loaded);
        ArgumentCaptor<Document> replacement = ArgumentCaptor.forClass(Document.class);
        verify(collection).replaceOne(any(org.bson.conversions.Bson.class), replacement.capture(),
                any(com.mongodb.client.model.ReplaceOptions.class));
        assertNotEquals(stored.getValue().getString("content"), replacement.getValue().getString("content"));
        ConsultationMessage reloaded = converter.read(ConsultationMessage.class, replacement.getValue());
        callbacks.onAfterConvert(reloaded, replacement.getValue(), "consultation_messages");
        assertEquals(saved.getContent(), reloaded.getContent());
    }
}
