package io.foco.versionedauthz.authorization;

import java.util.UUID;

@FunctionalInterface
public interface AuthorizationBypassPolicy {

    boolean shouldBypass(UUID userId);
}
