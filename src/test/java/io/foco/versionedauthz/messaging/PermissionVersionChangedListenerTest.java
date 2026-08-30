package io.foco.versionedauthz.messaging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import io.foco.versionedauthz.autoconfigure.AuthzProperties;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.cache.PermissionCacheKey;
import io.foco.versionedauthz.cache.PermissionSet;
import io.foco.versionedauthz.cache.TenantPermissionVersionProvider;
import io.foco.versionedauthz.observability.AuthzMetrics;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class PermissionVersionChangedListenerTest {

    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID OTHER_TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();

    @Test
    void appliesNewerVersionInvalidatesCacheAndLogsOutcome() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PermissionCache cache = cache();
        AtomicInteger cacheLoads = populate(cache);
        PermissionVersionChangedListener listener = listener(1L, true, cache, new AuthzMetrics(registry));
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            listener.onEvent(new PermissionVersionChanged(TENANT_ID, 2L));

            cache.get(cacheKey(), () -> {
                cacheLoads.incrementAndGet();
                return new PermissionSet(Set.of("ORDER_READ"));
            });

            assertThat(cacheLoads).hasValue(2);
            assertThat(registry.find("authz.events").tag("outcome", "applied").counter().count()).isEqualTo(1.0);
            assertThat(registry.find("authz.cache.invalidations").counter().count()).isEqualTo(1.0);
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getFormattedMessage())
                    .contains("permission version event")
                    .contains("tenantId=" + TENANT_ID)
                    .contains("eventVersion=2")
                    .contains("localVersion=1")
                    .contains("outcome=APPLIED");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void ignoresSameVersionWithoutInvalidatingCache() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PermissionCache cache = cache();
        AtomicInteger cacheLoads = populate(cache);

        listener(2L, false, cache, new AuthzMetrics(registry))
                .onEvent(new PermissionVersionChanged(TENANT_ID, 2L));

        cache.get(cacheKey(), () -> {
            cacheLoads.incrementAndGet();
            return new PermissionSet(Set.of("ORDER_READ"));
        });
        assertThat(cacheLoads).hasValue(1);
        assertThat(registry.find("authz.events").tag("outcome", "ignored").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("authz.cache.invalidations").counters()).isEmpty();
    }

    @Test
    void ignoresOlderVersionWithoutInvalidatingCache() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PermissionCache cache = cache();
        AtomicInteger cacheLoads = populate(cache);

        listener(3L, false, cache, new AuthzMetrics(registry))
                .onEvent(new PermissionVersionChanged(TENANT_ID, 2L));

        cache.get(cacheKey(), () -> {
            cacheLoads.incrementAndGet();
            return new PermissionSet(Set.of("ORDER_READ"));
        });
        assertThat(cacheLoads).hasValue(1);
        assertThat(registry.find("authz.events").tag("outcome", "ignored").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("authz.cache.invalidations").counters()).isEmpty();
    }

    @Test
    void ignoresOutOfOrderAndDuplicateEventsAfterApplyingNewerVersion() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PermissionVersionChangedListener listener = listener(11L, false, cache(), new AuthzMetrics(registry));

        listener.onEvent(new PermissionVersionChanged(TENANT_ID, 12L));
        listener.onEvent(new PermissionVersionChanged(TENANT_ID, 11L));
        listener.onEvent(new PermissionVersionChanged(TENANT_ID, 12L));

        assertThat(registry.find("authz.events").tag("outcome", "applied").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("authz.events").tag("outcome", "ignored").counter().count()).isEqualTo(2.0);
        assertThat(registry.find("authz.cache.invalidations").counter().count()).isEqualTo(1.0);
    }

    @Test
    void invalidatingOneTenantDoesNotEvictAnotherTenantCacheEntry() {
        PermissionCache cache = cache();
        AtomicInteger tenantALoads = populate(cache, TENANT_ID);
        AtomicInteger tenantBLoads = populate(cache, OTHER_TENANT_ID);

        listener(1L, false, cache, AuthzMetrics.disabled())
                .onEvent(new PermissionVersionChanged(TENANT_ID, 2L));

        cache.get(cacheKey(TENANT_ID), () -> {
            tenantALoads.incrementAndGet();
            return new PermissionSet(Set.of("ORDER_READ"));
        });
        cache.get(cacheKey(OTHER_TENANT_ID), () -> {
            tenantBLoads.incrementAndGet();
            return new PermissionSet(Set.of("ORDER_READ"));
        });
        assertThat(tenantALoads).hasValue(2);
        assertThat(tenantBLoads).hasValue(1);
    }

    private PermissionVersionChangedListener listener(
            long localVersion,
            boolean logEvents,
            PermissionCache cache,
            AuthzMetrics metrics
    ) {
        var properties = new AuthzProperties(null, null, null, new AuthzProperties.Observability(false, logEvents, true));
        var versionProvider = new TenantPermissionVersionProvider(
                null,
                Clock.systemUTC(),
                Duration.ofMinutes(10),
                properties
        );
        versionProvider.update(TENANT_ID, localVersion);
        return new PermissionVersionChangedListener(versionProvider, cache, properties, metrics);
    }

    private PermissionCache cache() {
        return new PermissionCache(Caffeine.<PermissionCacheKey, PermissionSet>newBuilder().build());
    }

    private AtomicInteger populate(PermissionCache cache) {
        return populate(cache, TENANT_ID);
    }

    private AtomicInteger populate(PermissionCache cache, UUID tenantId) {
        AtomicInteger cacheLoads = new AtomicInteger();
        cache.get(cacheKey(tenantId), () -> {
            cacheLoads.incrementAndGet();
            return new PermissionSet(Set.of("ORDER_READ"));
        });
        return cacheLoads;
    }

    private PermissionCacheKey cacheKey() {
        return cacheKey(TENANT_ID);
    }

    private PermissionCacheKey cacheKey(UUID tenantId) {
        return new PermissionCacheKey(tenantId, USER_ID, 1L);
    }

    private ListAppender<ILoggingEvent> attachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(PermissionVersionChangedListener.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private void detachAppender(ListAppender<ILoggingEvent> appender) {
        Logger logger = (Logger) LoggerFactory.getLogger(PermissionVersionChangedListener.class);
        logger.detachAppender(appender);
        appender.stop();
    }
}
