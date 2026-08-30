package io.foco.versionedauthz.authorization;

public enum AuthorizationDecisionReason {
    BYPASS_POLICY_ALLOWED,
    PERMISSION_GRANTED,
    PERMISSION_NOT_FOUND
}
