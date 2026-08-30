package io.foco.versionedauthz.authorization;

public record AuthorizationDecision(
        boolean allowed,
        long version,
        CacheSource source,
        AuthorizationDecisionReason reason
) {
}
