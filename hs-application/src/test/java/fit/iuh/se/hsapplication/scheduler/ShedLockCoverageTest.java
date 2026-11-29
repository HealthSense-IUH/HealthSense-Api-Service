package fit.iuh.se.hsapplication.scheduler;

import fit.iuh.se.hsapplication.config.ShedLockConfig;
import fit.iuh.se.hsapplication.payment.CreditPayOSRecoveryJob;
import fit.iuh.se.hsapplication.realtime.RedisWebSocketPubSubConfig;
import fit.iuh.se.hshealthrecord.job.HealthStatisticsEtlJob;
import fit.iuh.se.hshealthrecord.job.StuckHealthRecordRecoveryJob;
import fit.iuh.se.hsoperations.service.impl.NotificationProjectionRetryScheduler;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ShedLockCoverageTest {

    private static final List<Class<?>> SCHEDULED_CLASSES = List.of(
            CreditPayOSRecoveryJob.class,
            ConsultationDispatchScheduler.class,
            ConsultationLifecycleScheduler.class,
            ConsultationPaymentExpirationScheduler.class,
            QueueContinuationScheduler.class,
            QueueFinalSummaryScheduler.class,
            HealthStatisticsEtlJob.class,
            StuckHealthRecordRecoveryJob.class,
            NotificationProjectionRetryScheduler.class
    );

    @Test
    void everyScheduledMethodHasUniqueSchedulerLock() {
        Set<String> lockNames = new HashSet<>();
        int scheduledCount = 0;

        for (Class<?> clazz : SCHEDULED_CLASSES) {
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.isAnnotationPresent(Scheduled.class)) {
                    scheduledCount++;
                    SchedulerLock lock = method.getAnnotation(SchedulerLock.class);
                    assertNotNull(lock, () -> "Missing @SchedulerLock on " + clazz.getSimpleName() + "." + method.getName());
                    assertFalse(lock.name().isBlank(), () -> "Blank @SchedulerLock name on " + clazz.getSimpleName() + "." + method.getName());
                    assertTrue(lockNames.add(lock.name()), () -> "Duplicate @SchedulerLock name: " + lock.name());
                }
            }
        }

        assertEquals(10, scheduledCount, "Expected all 10 scheduled jobs across modules to be locked");
    }

    @Test
    void shedLockConfigCreatesRedisLockProviderAndEnablesAnnotation() throws NoSuchMethodException {
        assertNotNull(ShedLockConfig.class.getAnnotation(EnableSchedulerLock.class));

        // User @Configuration beans must NOT guard auto-configured RedisConnectionFactory with @ConditionalOnBean,
        // otherwise Spring evaluates them before RedisAutoConfiguration and skips creating the bean.
        Method lockProviderMethod = ShedLockConfig.class.getDeclaredMethod(
                "lockProvider", RedisConnectionFactory.class, String.class);
        assertNull(lockProviderMethod.getAnnotation(ConditionalOnBean.class));

        for (Method m : RedisWebSocketPubSubConfig.class.getDeclaredMethods()) {
            assertNull(m.getAnnotation(ConditionalOnBean.class),
                    () -> "User @Configuration bean must not use @ConditionalOnBean: " + m.getName());
        }

        ShedLockConfig config = new ShedLockConfig();
        LockProvider provider = config.lockProvider(mock(RedisConnectionFactory.class), "healthsense");
        assertInstanceOf(RedisLockProvider.class, provider);
    }
}
