package io.foco.versionedauthz.snapshot;

import org.springframework.stereotype.Component;
import io.foco.versionedauthz.cache.PermissionSet;

import java.util.UUID;

@Component
public interface PermissionSnapshotLoader {
    PermissionSet load(UUID userId, UUID tenantId);
}
