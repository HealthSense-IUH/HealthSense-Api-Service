package fit.iuh.se.hsapplication.config;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * Khóa phân tán ShedLock trên Redis cho toàn bộ @Scheduled job:
 * khi triển khai nhiều instance HealthSense-Core-Service cùng lúc, chỉ 1 node
 * được giữ khóa và thực thi mỗi chu kỳ, tránh chạy trùng dispatch/recovery/ETL.
 */
@Configuration(proxyBeanMethods = false)
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class ShedLockConfig {

    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    public LockProvider lockProvider(
            RedisConnectionFactory connectionFactory,
            @Value("${app.shedlock.environment:healthsense}") String environment) {
        return new RedisLockProvider(connectionFactory, environment);
    }
}
