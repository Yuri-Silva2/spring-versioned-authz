package io.foco.versionedauthz.messaging;

import java.util.UUID;

public record PermissionVersionChanged(
        UUID tenantId,
        long version
) {
}
