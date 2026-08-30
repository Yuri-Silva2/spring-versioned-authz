package io.foco.versionedauthz.snapshot.redis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import io.foco.versionedauthz.cache.PermissionSet;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisPermissionSnapshotLoaderTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SetOperations<String, String> setOperations = mock(SetOperations.class);
    private RedisPermissionSnapshotLoader loader;

    @BeforeEach
    void setUp() {
        when(redis.opsForSet()).thenReturn(setOperations);
        loader = new RedisPermissionSnapshotLoader(redis, "custom-authz");
    }

    @Test
    void returnsEmptyPermissionSetWhenUserHasNoRoles() {
        when(setOperations.members(userRolesKey())).thenReturn(Set.of());

        PermissionSet permissions = loader.load(USER_ID, TENANT_ID);

        assertThat(permissions.size()).isZero();
    }

    @Test
    void returnsPermissionsFromSingleRole() {
        when(setOperations.members(userRolesKey())).thenReturn(Set.of("admin"));
        when(setOperations.members(rolePermissionsKey("admin"))).thenReturn(Set.of("ORDER_READ", "ORDER_WRITE"));

        PermissionSet permissions = loader.load(USER_ID, TENANT_ID);

        assertThat(permissions.contains("ORDER_READ")).isTrue();
        assertThat(permissions.contains("ORDER_WRITE")).isTrue();
        assertThat(permissions.size()).isEqualTo(2);
    }

    @Test
    void unionsPermissionsFromMultipleRolesAndEliminatesDuplicates() {
        when(setOperations.members(userRolesKey())).thenReturn(Set.of("admin", "viewer"));
        when(setOperations.members(rolePermissionsKey("admin"))).thenReturn(Set.of("ORDER_READ", "ORDER_WRITE"));
        when(setOperations.members(rolePermissionsKey("viewer"))).thenReturn(Set.of("ORDER_READ", "ORDER_LIST"));

        PermissionSet permissions = loader.load(USER_ID, TENANT_ID);

        assertThat(permissions.contains("ORDER_READ")).isTrue();
        assertThat(permissions.contains("ORDER_WRITE")).isTrue();
        assertThat(permissions.contains("ORDER_LIST")).isTrue();
        assertThat(permissions.size()).isEqualTo(3);
    }

    @Test
    void ignoresRolesWithoutPermissionKey() {
        when(setOperations.members(userRolesKey())).thenReturn(Set.of("missing"));
        when(setOperations.members(rolePermissionsKey("missing"))).thenReturn(null);

        PermissionSet permissions = loader.load(USER_ID, TENANT_ID);

        assertThat(permissions.size()).isZero();
    }

    @Test
    void usesConfiguredKeyPrefix() {
        when(setOperations.members(userRolesKey())).thenReturn(Set.of());

        loader.load(USER_ID, TENANT_ID);

        verify(setOperations).members("custom-authz:tenant:" + TENANT_ID + ":user:" + USER_ID + ":roles");
    }

    private String userRolesKey() {
        return "custom-authz:tenant:" + TENANT_ID + ":user:" + USER_ID + ":roles";
    }

    private String rolePermissionsKey(String roleId) {
        return "custom-authz:tenant:" + TENANT_ID + ":role:" + roleId + ":perms";
    }
}
