package io.foco.versionedauthz.snapshot;

import org.springframework.stereotype.Component;
import io.foco.versionedauthz.cache.PermissionSet;

import java.util.UUID;

@Component
public class PermissionSnapshotProvider {

    private final PermissionSnapshotLoader loader;

    public PermissionSnapshotProvider(PermissionSnapshotLoader loader) {
        this.loader = loader;
    }

    public PermissionSet load(UUID userId, UUID tenantId) {
        return loader.load(userId, tenantId);
    }
}
