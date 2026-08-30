package io.foco.versionedauthz.authorization;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.cache.PermissionCacheKey;
import io.foco.versionedauthz.cache.PermissionSet;
import io.foco.versionedauthz.cache.TenantPermissionVersionProvider;
import io.foco.versionedauthz.autoconfigure.AuthzProperties;
import io.foco.versionedauthz.observability.AuthzMetrics;
import io.foco.versionedauthz.snapshot.PermissionSnapshotProvider;

import java.util.UUID;

public class AuthorizationService {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationService.class);

    private final PermissionCache cache;
    private final PermissionSnapshotProvider snapshotProvider;
    private final TenantPermissionVersionProvider versionProvider;
    private final AuthorizationBypassPolicy bypassPolicy;
    private final AuthzProperties.Observability observability;
    private final AuthzMetrics metrics;

    public AuthorizationService(
            PermissionCache cache,
            PermissionSnapshotProvider snapshotProvider,
            TenantPermissionVersionProvider versionProvider,
            AuthorizationBypassPolicy bypassPolicy,
            AuthzProperties properties
    ) {
        this(cache, snapshotProvider, versionProvider, bypassPolicy, properties, AuthzMetrics.disabled());
    }

    public AuthorizationService(
            PermissionCache cache,
            PermissionSnapshotProvider snapshotProvider,
            TenantPermissionVersionProvider versionProvider,
            AuthorizationBypassPolicy bypassPolicy,
            AuthzProperties properties,
            AuthzMetrics metrics
    ) {
        this.cache = cache;
        this.snapshotProvider = snapshotProvider;
        this.versionProvider = versionProvider;
        this.bypassPolicy = bypassPolicy;
        this.observability = properties.observability();
        this.metrics = metrics;
    }

    public boolean can(UUID userId, UUID tenantId, String permission) {
        return decide(userId, tenantId, permission).allowed();
    }

    public AuthorizationDecision decide(UUID userId, UUID tenantId, String permission) {
        if (bypassPolicy.shouldBypass(userId)) {
            AuthorizationDecision decision = new AuthorizationDecision(
                    true,
                    -1L,
                    CacheSource.BYPASS,
                    AuthorizationDecisionReason.BYPASS_POLICY_ALLOWED
            );
            logDecision(
                    userId,
                    tenantId,
                    permission,
                    decision
            );
            metrics.recordDecision(decision);
            return decision;
        }

        long version = versionProvider.getTenantVersion(tenantId);

        PermissionCacheKey key =
                new PermissionCacheKey(tenantId, userId, version);

        PermissionCache.LookupResult lookupResult = cache.getWithMetadata(
                key,
                () -> snapshotProvider.load(userId, tenantId)
        );

        PermissionSet permissions = lookupResult.permissionSet();
        boolean allowed = permissions.contains(permission);
        AuthorizationDecision decision = new AuthorizationDecision(
                allowed,
                version,
                lookupResult.cacheHit() ? CacheSource.L1_HIT : CacheSource.L1_MISS,
                allowed
                        ? AuthorizationDecisionReason.PERMISSION_GRANTED
                        : AuthorizationDecisionReason.PERMISSION_NOT_FOUND
        );

        logDecision(
                userId,
                tenantId,
                permission,
                decision
        );
        metrics.recordDecision(decision);

        return decision;
    }

    private void logDecision(
            UUID userId,
            UUID tenantId,
            String permission,
            AuthorizationDecision decision
    ) {
        if (!observability.logDecisions()) {
            return;
        }

        log.info(
                "authz decision userId={} tenantId={} permission={} allowed={} version={} source={} reason={}",
                userId,
                tenantId,
                permission,
                decision.allowed(),
                decision.version(),
                decision.source(),
                decision.reason()
        );
    }
}
