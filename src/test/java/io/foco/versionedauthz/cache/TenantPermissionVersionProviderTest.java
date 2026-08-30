package io.foco.versionedauthz.cache;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import io.foco.versionedauthz.autoconfigure.AuthzProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TenantPermissionVersionProviderTest {

    private static final UUID TENANT_ID = UUID.randomUUID();

    @Test
    void returnsZeroWhenRedisHasNoTenantVersion() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = valueOperations(redis);
        when(values.get(key())).thenReturn(null);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

        TenantPermissionVersionProvider provider = provider(redis, clock, Duration.ofSeconds(30));

        assertThat(provider.getTenantVersion(TENANT_ID)).isZero();
    }

    @Test
    void refreshesTenantVersionOnlyAfterConfiguredInterval() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = valueOperations(redis);
        when(values.get(key())).thenReturn("7", "8");
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        TenantPermissionVersionProvider provider = provider(redis, clock, Duration.ofSeconds(30));

        assertThat(provider.getTenantVersion(TENANT_ID)).isEqualTo(7L);
        clock.advance(Duration.ofSeconds(30));
        assertThat(provider.getTenantVersion(TENANT_ID)).isEqualTo(7L);
        clock.advance(Duration.ofSeconds(1));
        assertThat(provider.getTenantVersion(TENANT_ID)).isEqualTo(8L);
    }

    private TenantPermissionVersionProvider provider(StringRedisTemplate redis, Clock clock, Duration refreshInterval) {
        AuthzProperties properties = new AuthzProperties(null, null, null, null);
        return new TenantPermissionVersionProvider(redis, clock, refreshInterval, properties);
    }

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> valueOperations(StringRedisTemplate redis) {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        return values;
    }

    private String key() {
        return "authz:tenant:" + TENANT_ID + ":version";
    }

    private static class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
