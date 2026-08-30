package io.foco.versionedauthz.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.cache.TenantPermissionVersionProvider;
import io.foco.versionedauthz.autoconfigure.AuthzProperties;
import io.foco.versionedauthz.observability.AuthzMetrics;

public class PermissionVersionChangedListener {

    private static final Logger log = LoggerFactory.getLogger(PermissionVersionChangedListener.class);

    private final TenantPermissionVersionProvider versionProvider;
    private final PermissionCache cache;
    private final AuthzProperties.Observability observability;
    private final AuthzMetrics metrics;

    public PermissionVersionChangedListener(
            TenantPermissionVersionProvider versionProvider,
            PermissionCache cache,
            AuthzProperties properties
    ) {
        this(versionProvider, cache, properties, AuthzMetrics.disabled());
    }

    public PermissionVersionChangedListener(
            TenantPermissionVersionProvider versionProvider,
            PermissionCache cache,
            AuthzProperties properties,
            AuthzMetrics metrics
    ) {
        this.versionProvider = versionProvider;
        this.cache = cache;
        this.observability = properties.observability();
        this.metrics = metrics;
    }

    @RabbitListener(queues = "${authz.rabbit.queue}", containerFactory = "authzRabbitListenerContainerFactory")
    public void onEvent(PermissionVersionChanged event) {
        long localVersion = versionProvider.getTenantVersion(event.tenantId());

        if (event.version() > localVersion) {
            versionProvider.update(event.tenantId(), event.version());
            cache.invalidateTenant(event.tenantId());
            metrics.recordEventApplied();
            metrics.recordCacheInvalidation();
            logEvent("APPLIED", event, localVersion);
            return;
        }

        metrics.recordEventIgnored();
        logEvent("IGNORED", event, localVersion);
    }

    private void logEvent(String action, PermissionVersionChanged event, long localVersion) {
        if (!observability.logEvents()) {
            return;
        }

        log.info(
                "permission version event tenantId={} eventVersion={} localVersion={} outcome={}",
                event.tenantId(),
                event.version(),
                localVersion,
                action
        );
    }
}
