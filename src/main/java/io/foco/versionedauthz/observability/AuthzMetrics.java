package io.foco.versionedauthz.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.foco.versionedauthz.authorization.AuthorizationDecision;
import io.foco.versionedauthz.authorization.CacheSource;

public class AuthzMetrics {

    private final MeterRegistry meterRegistry;

    public AuthzMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    private AuthzMetrics() {
        this.meterRegistry = null;
    }

    public static AuthzMetrics disabled() {
        return new AuthzMetrics();
    }

    public void recordDecision(AuthorizationDecision decision) {
        if (meterRegistry == null) {
            return;
        }

        Counter.builder("authz.decisions")
                .tag("result", decision.allowed() ? "allowed" : "denied")
                .tag("source", sourceTag(decision.source()))
                .register(meterRegistry)
                .increment();
    }

    public void recordEventApplied() {
        incrementEvent("applied");
    }

    public void recordEventIgnored() {
        incrementEvent("ignored");
    }

    public void recordCacheInvalidation() {
        if (meterRegistry == null) {
            return;
        }

        Counter.builder("authz.cache.invalidations")
                .register(meterRegistry)
                .increment();
    }

    private void incrementEvent(String outcome) {
        if (meterRegistry == null) {
            return;
        }

        Counter.builder("authz.events")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }

    private String sourceTag(CacheSource source) {
        return switch (source) {
            case BYPASS -> "bypass";
            case L1_HIT -> "hit";
            case L1_MISS -> "miss";
        };
    }
}
