package fit.iuh.se.hschat.security.persistence;

import fit.iuh.se.hschat.security.ChatContentCipher;
import fit.iuh.se.hschat.security.ChatPreviewConverter;
import jakarta.persistence.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.orm.jpa.hibernate.SpringBeanContainer;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChatPreviewPersistenceTest {
    @Test
    void hibernateUsesSpringConverterForEncryptedWritesAndPlaintextReads() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Config.class)) {
            EntityManagerFactory factory = context.getBean(EntityManagerFactory.class);
            try (EntityManager manager = factory.createEntityManager()) {
                manager.getTransaction().begin();
                PreviewRow row = new PreviewRow();
                row.id = 1L;
                row.preview = "Bác sĩ ơi 🫀";
                manager.persist(row);
                manager.flush();
                String stored = (String) manager.createNativeQuery("select preview from chat_preview_test", String.class)
                        .getSingleResult();
                assertTrue(stored.startsWith("hs-chat:v1:"));
                assertFalse(stored.contains(row.preview));
                manager.clear();
                assertEquals(row.preview, manager.find(PreviewRow.class, 1L).preview);
                manager.createNativeQuery("insert into chat_preview_test (id, preview) values (2, 'legacy text')")
                        .executeUpdate();
                assertEquals("legacy text", manager.find(PreviewRow.class, 2L).preview);
                manager.getTransaction().rollback();
            }
        }
    }

    @Entity(name = "ChatPreviewTestRow")
    @Table(name = "chat_preview_test")
    public static class PreviewRow {
        @Id Long id;
        @Convert(converter = ChatPreviewConverter.class)
        @Column(columnDefinition = "text")
        String preview;
    }

    @Configuration(proxyBeanMethods = false)
    @Import(ChatPreviewConverter.class)
    static class Config {
        @Bean ChatContentCipher cipher() {
            return new ChatContentCipher(Base64.getEncoder().encodeToString(new byte[32]));
        }

        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(ConfigurableListableBeanFactory beanFactory) {
            LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(new DriverManagerDataSource("jdbc:h2:mem:chat_preview;DB_CLOSE_DELAY=-1", "sa", ""));
            factory.setPackagesToScan("fit.iuh.se.hschat.security.persistence");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop",
                    "hibernate.resource.beans.container", new SpringBeanContainer(beanFactory)));
            return factory;
        }
    }
}
