package io.foco.versionedauthz.snapshot.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import io.foco.versionedauthz.cache.PermissionSet;
import io.foco.versionedauthz.snapshot.PermissionSnapshotLoader;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class RedisPermissionSnapshotLoader implements PermissionSnapshotLoader {

    private final StringRedisTemplate redis;
    private final String keyPrefix;

    public RedisPermissionSnapshotLoader(StringRedisTemplate redis, String keyPrefix) {
        this.redis = redis;
        this.keyPrefix = keyPrefix;
    }

    @Override
    public PermissionSet load(UUID userId, UUID tenantId) {
        Set<String> roles = redis.opsForSet().members(userRolesKey(userId, tenantId));
        if (roles == null || roles.isEmpty()) {
            return new PermissionSet(Set.of());
        }

        Set<String> permissions = new HashSet<>();
        for (String roleId : roles) {
            Set<String> rolePermissions = redis.opsForSet().members(rolePermissionsKey(roleId, tenantId));
            if (rolePermissions != null) {
                permissions.addAll(rolePermissions);
            }
        }

        return new PermissionSet(permissions);
    }

    private String userRolesKey(UUID userId, UUID tenantId) {
        return keyPrefix + ":tenant:" + tenantId + ":user:" + userId + ":roles";
    }

    private String rolePermissionsKey(String roleId, UUID tenantId) {
        return keyPrefix + ":tenant:" + tenantId + ":role:" + roleId + ":perms";
    }
}
