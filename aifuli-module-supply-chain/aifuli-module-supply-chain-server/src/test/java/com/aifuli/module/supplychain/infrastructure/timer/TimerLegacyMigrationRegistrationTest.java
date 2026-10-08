package com.aifuli.module.supplychain.infrastructure.timer;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证新项目默认组件扫描保留真实 Timer，但不注册历史迁移入口。
 * <p>仅保护默认装配边界，不替代完整进程启动或引擎恢复验证。
 * 设计：docs/superpowers/specs/2026-10-08-greenfield-business-closure-design.md#4-首片-nf-01默认启动不执行旧迁移</p>
 */
class TimerLegacyMigrationRegistrationTest {

    @Test
    void defaultComponentScanIncludesTimerButNotLegacyMigrationRunner() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("supply-chain-test",
                Map.of("aifuli.supply-chain.enabled", "true")));
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(true);
        scanner.setEnvironment(environment);

        assertThat(scanner.findCandidateComponents("com.aifuli.module.supplychain.infrastructure.timer"))
                .extracting(candidate -> candidate.getBeanClassName())
                .contains(DatabasePersistentTimer.class.getName())
                .doesNotContain(TimerLegacyMigrationRunner.class.getName());
    }
}
