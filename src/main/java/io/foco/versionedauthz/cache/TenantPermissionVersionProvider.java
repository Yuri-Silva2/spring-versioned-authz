package io.foco.versionedauthz.cache;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import io.foco.versionedauthz.autoconfigure.AuthzProperties;

public class TenantPermissionVersionProvider {

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Duration refreshInterval;
    private final Map<UUID, Entry> localCache = new ConcurrentHashMap<>();
    private final AuthzProperties properties;

    public TenantPermissionVersionProvider(StringRedisTemplate redis, Clock clock, Duration refreshInterval, AuthzProperties properties) {
        this.redis = redis;
        this.clock = clock;
        this.refreshInterval = (refreshInterval == null) ? Duration.ofSeconds(30) : refreshInterval;
        this.properties = properties;
    }

    public long getTenantVersion(UUID tenantId) {
        var now = Instant.now(clock);

        Entry current = localCache.get(tenantId);
        if (current == null) {
            long loaded = loadFromRedis(tenantId);
            localCache.put(tenantId, new Entry(loaded, now));
            return loaded;
        }

        if (!refreshInterval.isZero() && !refreshInterval.isNegative()) {
            if (now.isAfter(current.loadedAt().plus(refreshInterval))) {
                long loaded = loadFromRedis(tenantId);
                Entry updated = new Entry(loaded, now);
                localCache.put(tenantId, updated);
                return loaded;
            }
        }

        return current.version();
    }

    public void update(UUID tenantId, long version) {
        localCache.put(tenantId, new Entry(version, Instant.now(clock)));
    }

    private long loadFromRedis(UUID tenantId) {
        String key = properties.redis().keyPrefix()
                + ":tenant:"
                + tenantId
                + ":version";

        String value = redis.opsForValue().get(key);

        return value == null ? 0L : Long.parseLong(value);
    }

    private record Entry(long version, Instant loadedAt) {
    }
}
