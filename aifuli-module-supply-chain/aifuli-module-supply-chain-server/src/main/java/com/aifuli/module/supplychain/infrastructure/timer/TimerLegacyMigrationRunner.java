package com.aifuli.module.supplychain.infrastructure.timer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * 保留的旧 Timer 存量迁移与切换核验历史入口，不属于新项目默认组件。
 * <p>
 * 原有职责是回填 sc_timer_task 至 sc_timer_schedule_identity，并核验源表与账本双向一致性。
 * ApplicationRunner 的执行排序并非 Timer 引擎的前置屏障，不应据此保证引擎启动前完成迁移。
 * 新项目不自动装配或暴露此入口；未来若需要历史升级，须另行设计迁移与切换流程，而非重新注册组件。
 * 设计：docs/superpowers/specs/2026-10-08-greenfield-business-closure-design.md#4-首片-nf-01默认启动不执行旧迁移
 */
@Slf4j
@RequiredArgsConstructor
public class TimerLegacyMigrationRunner implements ApplicationRunner {

    private final TimerLegacyMigrationService migrationService;

    @Override
    public void run(ApplicationArguments args) {
        log.info("启动执行：旧 Timer 账本迁移与切换一致性核验");
        int count = migrationService.backfillLegacyTasks();
        log.info("旧 Timer 账本回填完成，处理记录数={}", count);
        migrationService.verifyMigrationAndSwitchIntegrity();
        log.info("旧 Timer 启动切换一致性核验成功通过");
    }
}
