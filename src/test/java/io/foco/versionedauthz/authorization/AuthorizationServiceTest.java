package io.foco.versionedauthz.authorization;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.Test;
import io.foco.versionedauthz.autoconfigure.AuthzProperties;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.cache.PermissionCacheKey;
import io.foco.versionedauthz.cache.PermissionSet;
import io.foco.versionedauthz.cache.TenantPermissionVersionProvider;
import io.foco.versionedauthz.snapshot.PermissionSnapshotProvider;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorizationServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    @Test
    void returnsBypassDecisionWithoutLoadingPermissions() {
        AuthorizationService service = new AuthorizationService(
                null,
                null,
                null,
                userId -> true,
                properties()
        );

        AuthorizationDecision decision = service.decide(USER_ID, TENANT_ID, "ORDER_READ");

        assertThat(decision).isEqualTo(new AuthorizationDecision(
                true,
                -1L,
                CacheSource.BYPASS,
                AuthorizationDecisionReason.BYPASS_POLICY_ALLOWED
        ));
    }

    @Test
    void returnsMissThenHitForGrantedPermission() {
        AtomicInteger loads = new AtomicInteger();
        AuthorizationService service = serviceWithPermissions(loads, Set.of("ORDER_READ"));

        AuthorizationDecision first = service.decide(USER_ID, TENANT_ID, "ORDER_READ");
        AuthorizationDecision second = service.decide(USER_ID, TENANT_ID, "ORDER_READ");

        assertThat(first).isEqualTo(new AuthorizationDecision(
                true,
                7L,
                CacheSource.L1_MISS,
                AuthorizationDecisionReason.PERMISSION_GRANTED
        ));
        assertThat(second).isEqualTo(new AuthorizationDecision(
                true,
                7L,
                CacheSource.L1_HIT,
                AuthorizationDecisionReason.PERMISSION_GRANTED
        ));
        assertThat(loads).hasValue(1);
        assertThat(service.can(USER_ID, TENANT_ID, "ORDER_READ")).isTrue();
    }

    @Test
    void returnsDeniedDecisionWhenPermissionIsMissing() {
        AuthorizationService service = serviceWithPermissions(new AtomicInteger(), Set.of("ORDER_READ"));

        AuthorizationDecision decision = service.decide(USER_ID, TENANT_ID, "ORDER_WRITE");

        assertThat(decision).isEqualTo(new AuthorizationDecision(
                false,
                7L,
                CacheSource.L1_MISS,
                AuthorizationDecisionReason.PERMISSION_NOT_FOUND
        ));
        assertThat(service.can(USER_ID, TENANT_ID, "ORDER_WRITE")).isFalse();
    }

    private AuthorizationService serviceWithPermissions(AtomicInteger loads, Set<String> permissions) {
        var cache = new PermissionCache(Caffeine.<PermissionCacheKey, PermissionSet>newBuilder().build());
        var snapshotProvider = new PermissionSnapshotProvider((userId, tenantId) -> {
            loads.incrementAndGet();
            return new PermissionSet(permissions);
        });
        var versionProvider = new TenantPermissionVersionProvider(
                null,
                Clock.systemUTC(),
                Duration.ofMinutes(10),
                properties()
        );
        versionProvider.update(TENANT_ID, 7L);

        return new AuthorizationService(
                cache,
                snapshotProvider,
                versionProvider,
                userId -> false,
                properties()
        );
    }

    private AuthzProperties properties() {
        return new AuthzProperties(null, null, null, null);
    }
}
