package io.foco.versionedauthz;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import io.foco.versionedauthz.cache.PermissionCache;
import io.foco.versionedauthz.autoconfigure.CacheConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

class CacheAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(CacheConfiguration.class));

    @Test
    void createsPermissionCache() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(PermissionCache.class);
        });
    }
}
