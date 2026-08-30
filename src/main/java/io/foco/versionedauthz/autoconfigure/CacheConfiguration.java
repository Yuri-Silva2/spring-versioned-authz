package io.foco.versionedauthz.autoconfigure;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.jspecify.annotations.NonNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.cache.PermissionCacheKey;
import io.foco.versionedauthz.cache.PermissionSet;

@Configuration
@EnableConfigurationProperties(AuthzProperties.class)
public class CacheConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Cache<@NonNull PermissionCacheKey, @NonNull PermissionSet> permissionCaffeineCache(AuthzProperties properties) {
        return Caffeine.newBuilder()
                .expireAfterWrite(properties.cache().l1Ttl())
                .maximumSize(100_000)
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(PermissionCache.class)
    PermissionCache permissionCache(Cache<@NonNull PermissionCacheKey, @NonNull PermissionSet> cache) {
        return new PermissionCache(cache);
    }
}
