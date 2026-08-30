package io.foco.versionedauthz.autoconfigure;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class AuthzPropertiesTest {

    @Test
    void appliesDocumentedDefaults() {
        AuthzProperties properties = new AuthzProperties(null, null, null, null);

        assertThat(properties.cache().l1Ttl()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.cache().versionRefreshInterval()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.redis().keyPrefix()).isEqualTo("authz");
        assertThat(properties.rabbit().enabled()).isTrue();
        assertThat(properties.rabbit().exchange()).isEqualTo("authz.events");
        assertThat(properties.rabbit().queue()).isNull();
        assertThat(properties.rabbit().routingKey()).isEqualTo("authz.#");
        assertThat(properties.observability().logDecisions()).isFalse();
        assertThat(properties.observability().logEvents()).isFalse();
        assertThat(properties.observability().metricsEnabled()).isFalse();
    }
}
