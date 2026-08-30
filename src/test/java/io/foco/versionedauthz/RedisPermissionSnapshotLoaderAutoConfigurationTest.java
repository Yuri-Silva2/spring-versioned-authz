package io.foco.versionedauthz;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.foco.versionedauthz.autoconfigure.AuthzAutoConfiguration;
import io.foco.versionedauthz.autoconfigure.CacheConfiguration;
import io.foco.versionedauthz.cache.PermissionSet;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.observability.AuthzMetrics;
import io.foco.versionedauthz.messaging.PermissionVersionChangedListener;
import io.foco.versionedauthz.authorization.AuthorizationBypassPolicy;
import io.foco.versionedauthz.authorization.AuthorizationService;
import io.foco.versionedauthz.snapshot.PermissionSnapshotLoader;
import io.foco.versionedauthz.snapshot.redis.RedisPermissionSnapshotLoader;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RedisPermissionSnapshotLoaderAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CacheConfiguration.class, AuthzAutoConfiguration.class))
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withBean(ConnectionFactory.class, () -> mock(ConnectionFactory.class));

    private final ApplicationContextRunner coreContextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CacheConfiguration.class, AuthzAutoConfiguration.class))
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class));

    @Test
    void createsRedisLoaderWhenRedisExistsAndNoCustomLoaderIsProvided() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(PermissionSnapshotLoader.class);
            assertThat(context).hasSingleBean(RedisPermissionSnapshotLoader.class);
        });
    }

    @Test
    void doesNotCreateRedisLoaderWhenConsumerProvidesCustomLoader() {
        contextRunner.withUserConfiguration(CustomLoaderConfiguration.class).run(context -> {
            assertThat(context).hasSingleBean(PermissionSnapshotLoader.class);
            assertThat(context).doesNotHaveBean(RedisPermissionSnapshotLoader.class);
            assertThat(context.getBean(PermissionSnapshotLoader.class)).isInstanceOf(CustomPermissionSnapshotLoader.class);
        });
    }

    @Test
    void keepsAuthorizationAvailableWhenMetricsAreEnabledWithoutMeterRegistry() {
        contextRunner.withPropertyValues("authz.observability.metrics-enabled=true").run(context -> {
            assertThat(context).hasSingleBean(io.foco.versionedauthz.authorization.AuthorizationService.class);
            assertThat(context).doesNotHaveBean(AuthzMetrics.class);
        });
    }

    @Test
    void createsMetricsWhenEnabledAndMeterRegistryExists() {
        contextRunner
                .withPropertyValues("authz.observability.metrics-enabled=true")
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> assertThat(context).hasSingleBean(AuthzMetrics.class));
    }

    @Test
    void registersPermissionVersionChangedListenerWhenQueueIsConfigured() {
        contextRunner
                .withPropertyValues("authz.rabbit.queue=authz.events.queue")
                .run(context -> assertThat(context).hasSingleBean(PermissionVersionChangedListener.class));
    }

    @Test
    void keepsCoreAuthorizationAvailableWhenRabbitIsDisabled() {
        coreContextRunner
                .withPropertyValues("authz.rabbit.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(AuthorizationService.class);
                    assertThat(context).doesNotHaveBean("authzRabbitListenerContainerFactory");
                    assertThat(context).doesNotHaveBean(PermissionVersionChangedListener.class);
                });
    }

    @Test
    void keepsCoreAuthorizationAvailableWithoutConnectionFactory() {
        coreContextRunner.run(context -> {
            assertThat(context).hasSingleBean(AuthorizationService.class);
            assertThat(context).doesNotHaveBean("authzRabbitListenerContainerFactory");
            assertThat(context).doesNotHaveBean(PermissionVersionChangedListener.class);
        });
    }

    @Test
    void createsDefaultBypassPolicyThatDoesNotBypass() {
        contextRunner.run(context -> assertThat(context.getBean(AuthorizationBypassPolicy.class)
                .shouldBypass(java.util.UUID.randomUUID())).isFalse());
    }

    @Test
    void usesConsumerBypassPolicyWhenProvided() {
        contextRunner.withUserConfiguration(CustomBypassPolicyConfiguration.class).run(context ->
                assertThat(context.getBean(AuthorizationBypassPolicy.class)
                        .shouldBypass(java.util.UUID.randomUUID())).isTrue()
        );
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomLoaderConfiguration {

        @Bean
        PermissionSnapshotLoader permissionSnapshotLoader() {
            return new CustomPermissionSnapshotLoader();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomBypassPolicyConfiguration {

        @Bean
        AuthorizationBypassPolicy authorizationBypassPolicy() {
            return userId -> true;
        }
    }

    static class CustomPermissionSnapshotLoader implements PermissionSnapshotLoader {

        @Override
        public PermissionSet load(java.util.UUID userId, java.util.UUID tenantId) {
            return new PermissionSet(Set.of());
        }
    }
}
