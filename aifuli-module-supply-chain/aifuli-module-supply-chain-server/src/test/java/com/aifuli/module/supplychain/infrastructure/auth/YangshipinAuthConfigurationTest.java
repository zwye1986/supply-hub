package com.aifuli.module.supplychain.infrastructure.auth;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class YangshipinAuthConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(YangshipinAuthConfiguration.class);

    @Test
    void noFilterOrAuthenticatedProjectFallbackByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(YangshipinAuthFilter.class);
            assertThat(context.getBean(YangshipinAuthProperties.class).isEnabled()).isFalse();
        });
        assertThatThrownBy(YangshipinCallContextHolder::require).isInstanceOf(SecurityException.class);
    }

    @Test
    void invalidEnabledConfigurationFailsClosed() {
        runner.withPropertyValues("aifuli.supply-chain.yangshipin.auth.enabled=true",
                        "aifuli.supply-chain.yangshipin.auth.timestamp-skew-seconds=0")
                .run(context -> assertThat(context).hasFailed());
    }
}
