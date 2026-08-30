package io.foco.versionedauthz.authorization;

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
import io.foco.versionedauthz.snapshot.PermissionSnapshotProvider;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorizationObservabilityTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    @Test
    void doesNotLogDecisionWhenDecisionLoggingIsDisabled() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            service(false, AuthzMetrics.disabled(), Set.of("ORDER_READ"), false)
                    .decide(USER_ID, TENANT_ID, "ORDER_READ");

            assertThat(appender.list).isEmpty();
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void logsStructuredDecisionWhenDecisionLoggingIsEnabled() {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            service(true, AuthzMetrics.disabled(), Set.of("ORDER_READ"), false)
                    .decide(USER_ID, TENANT_ID, "ORDER_READ");

            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getFormattedMessage())
                    .contains("authz decision")
                    .contains("userId=" + USER_ID)
                    .contains("tenantId=" + TENANT_ID)
                    .contains("permission=ORDER_READ")
                    .contains("allowed=true")
                    .contains("version=7")
                    .contains("source=L1_MISS")
                    .contains("reason=PERMISSION_GRANTED");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void recordsAllowedDeniedHitMissAndBypassWithLowCardinalityTags() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuthzMetrics metrics = new AuthzMetrics(registry);
        AuthorizationService service = service(false, metrics, Set.of("ORDER_READ"), false);

        service.decide(USER_ID, TENANT_ID, "ORDER_READ");
        service.decide(USER_ID, TENANT_ID, "ORDER_WRITE");
        service(false, metrics, Set.of(), true).decide(USER_ID, TENANT_ID, "ORDER_READ");

        assertThat(counter(registry, "allowed", "miss")).isEqualTo(1.0);
        assertThat(counter(registry, "denied", "hit")).isEqualTo(1.0);
        assertThat(counter(registry, "allowed", "bypass")).isEqualTo(1.0);
    }

    @Test
    void disabledMetricsDoNotRegisterCounters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        service(false, AuthzMetrics.disabled(), Set.of("ORDER_READ"), false)
                .decide(USER_ID, TENANT_ID, "ORDER_READ");

        assertThat(registry.find("authz.decisions").counters()).isEmpty();
    }

    private AuthorizationService service(
            boolean logDecisions,
            AuthzMetrics metrics,
            Set<String> permissions,
            boolean bypass
    ) {
        if (bypass) {
            return new AuthorizationService(null, null, null, userId -> true, properties(logDecisions), metrics);
        }

        var cache = new PermissionCache(Caffeine.<PermissionCacheKey, PermissionSet>newBuilder().build());
        var snapshotProvider = new PermissionSnapshotProvider((userId, tenantId) -> new PermissionSet(permissions));
        var versionProvider = new TenantPermissionVersionProvider(
                null,
                Clock.systemUTC(),
                Duration.ofMinutes(10),
                properties(logDecisions)
        );
        versionProvider.update(TENANT_ID, 7L);
        return new AuthorizationService(cache, snapshotProvider, versionProvider, userId -> false, properties(logDecisions), metrics);
    }

    private AuthzProperties properties(boolean logDecisions) {
        return new AuthzProperties(null, null, null, new AuthzProperties.Observability(logDecisions, false, true));
    }

    private double counter(SimpleMeterRegistry registry, String result, String source) {
        return registry.find("authz.decisions")
                .tags("result", result, "source", source)
                .counter()
                .count();
    }

    private ListAppender<ILoggingEvent> attachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(AuthorizationService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private void detachAppender(ListAppender<ILoggingEvent> appender) {
        Logger logger = (Logger) LoggerFactory.getLogger(AuthorizationService.class);
        logger.detachAppender(appender);
        appender.stop();
    }
}
