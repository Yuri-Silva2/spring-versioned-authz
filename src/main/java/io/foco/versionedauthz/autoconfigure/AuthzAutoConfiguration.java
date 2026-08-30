package io.foco.versionedauthz.autoconfigure;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import io.foco.versionedauthz.snapshot.PermissionSnapshotLoader;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import io.micrometer.core.instrument.MeterRegistry;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.cache.TenantPermissionVersionProvider;
import io.foco.versionedauthz.authorization.AuthorizationBypassPolicy;
import io.foco.versionedauthz.authorization.AuthorizationService;
import io.foco.versionedauthz.messaging.PermissionVersionChangedListener;
import io.foco.versionedauthz.snapshot.PermissionSnapshotProvider;
import io.foco.versionedauthz.snapshot.redis.RedisPermissionSnapshotLoader;
import io.foco.versionedauthz.observability.AuthzMetrics;

import java.time.Clock;

@AutoConfiguration(after = CacheConfiguration.class)
@EnableConfigurationProperties(AuthzProperties.class)
public class AuthzAutoConfiguration {

    @Bean
    @ConditionalOnClass(MeterRegistry.class)
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnProperty(prefix = "authz.observability", name = "metrics-enabled", havingValue = "true")
    @ConditionalOnMissingBean(AuthzMetrics.class)
    public AuthzMetrics authzMetrics(MeterRegistry meterRegistry) {
        return new AuthzMetrics(meterRegistry);
    }

    @Bean
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean(PermissionSnapshotLoader.class)
    public PermissionSnapshotLoader redisPermissionSnapshotLoader(
            StringRedisTemplate redis,
            AuthzProperties properties
    ) {
        return new RedisPermissionSnapshotLoader(redis, properties.redis().keyPrefix());
    }

    @Bean
    @ConditionalOnMissingBean
    public PermissionSnapshotProvider permissionSnapshotProvider(PermissionSnapshotLoader loader) {
        return new PermissionSnapshotProvider(loader);
    }

    @Bean
    @ConditionalOnMissingBean
    public Clock authzClock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean
    public TenantPermissionVersionProvider tenantPermissionVersionProvider(
            StringRedisTemplate redis,
            Clock authzClock,
            AuthzProperties properties
    ) {
        return new TenantPermissionVersionProvider(redis, authzClock, properties.cache().versionRefreshInterval(), properties);
    }

    @Bean
    @ConditionalOnMissingBean(AuthorizationBypassPolicy.class)
    public AuthorizationBypassPolicy authorizationBypassPolicy() {
        return userId -> false;
    }

    @Bean(name = "authz")
    public AuthorizationService authorizationService(
            PermissionCache cache,
            PermissionSnapshotProvider snapshotProvider,
            TenantPermissionVersionProvider versionProvider,
            AuthorizationBypassPolicy bypassPolicy,
            AuthzProperties properties,
            ObjectProvider<AuthzMetrics> metrics
    ) {
        return new AuthorizationService(
                cache,
                snapshotProvider,
                versionProvider,
                bypassPolicy,
                properties,
                metrics.getIfAvailable(AuthzMetrics::disabled)
        );
    }

    @Bean(name = "authzRabbitListenerContainerFactory")
    @ConditionalOnBean(ConnectionFactory.class)
    @ConditionalOnProperty(prefix = "authz.rabbit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SimpleRabbitListenerContainerFactory authzRabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            JacksonJsonMessageConverter converter
    ) {
        var factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(converter);

        // recomendável para idempotência / ordering por consumer
        factory.setPrefetchCount(20);
        factory.setConcurrentConsumers(1);
        factory.setMaxConcurrentConsumers(4);

        // se usar DLQ, deixe a infra do broker fazer o dead-lettering
        factory.setDefaultRequeueRejected(false);

        return factory;
    }

    @Bean
    @ConditionalOnProperty(prefix = "authz.rabbit", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnProperty(prefix = "authz.rabbit", name = "queue")
    @ConditionalOnBean({ConnectionFactory.class, TenantPermissionVersionProvider.class, PermissionCache.class})
    @ConditionalOnMissingBean
    public PermissionVersionChangedListener permissionVersionChangedListener(
            TenantPermissionVersionProvider versionProvider,
            PermissionCache cache,
            AuthzProperties properties,
            ObjectProvider<AuthzMetrics> metrics
    ) {
        return new PermissionVersionChangedListener(
                versionProvider,
                cache,
                properties,
                metrics.getIfAvailable(AuthzMetrics::disabled)
        );
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ConnectionFactory.class)
    @ConditionalOnBean(ConnectionFactory.class)
    @ConditionalOnProperty(prefix = "authz.rabbit", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class RabbitInfrastructureConfiguration {

        @Bean
        TopicExchange authzExchange(AuthzProperties properties) {
            return new TopicExchange(properties.rabbit().exchange(), true, false);
        }

        @Bean
        @ConditionalOnProperty(prefix = "authz.rabbit", name = "queue")
        Queue authzQueue(AuthzProperties properties) {
            return QueueBuilder.durable(properties.rabbit().queue()).build();
        }

        @Bean
        @ConditionalOnProperty(prefix = "authz.rabbit", name = "queue")
        Binding authzBinding(Queue authzQueue, TopicExchange authzExchange, AuthzProperties properties) {
            return BindingBuilder.bind(authzQueue).to(authzExchange).with(properties.rabbit().routingKey());
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        JacksonJsonMessageConverter jacksonJsonMessageConverter(JsonMapper jsonMapper) {
            return new JacksonJsonMessageConverter(jsonMapper);
        }
    }
}
