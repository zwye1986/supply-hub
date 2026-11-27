# 仁跃普通直充生产装配与准入 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 按已批准设计实现默认关闭的仁跃显式装配、启动完整性门禁、发布期回调路径精确校验与出站最终地址复核；新单资格与在途恢复分离，资金规则不变，全程不调用真实供应商。

**Architecture:** 新增 `RenyueProductionConfiguration`（`@ConditionalOnProperty` 显式提供唯一 Metadata）与 `RenyueProductionAssemblyCheck`（`SmartInitializingSingleton` 失败关闭：类型/执行器唯一性、依赖、Timer/Outbox 调度链与启用状态）；`AdapterMetadata` 增加默认 no-op 的 `validateCallbackPath` 钩子，仁跃覆写复用 `RenyueCallbackUrl`；`RenyueSupplierAdapter` 注入 `SupplierEndpointPolicy`，发送前分别复核原冻结 base 与最终请求。不改 Composite 分派、DDL、资金、共享回调域名全局策略。

**Tech Stack:** Java 21、Spring Boot 3.5、Maven（JDK21 离线）、JUnit 5 + AssertJ + Mockito、ApplicationContextRunner、Testcontainers mysql:8.4、MockWebServer、MockMvc、Python 标准库 Nginx 合同。

**上位设计：** `docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md`（用户已批准方案A）；回执/ACK 现行合同见 `docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md` §5.1.3（2026-11-25 修订）。

**授权边界：** 仅本地实现与测试；不注册生产供给、不部署、不写共享库/配置、不真实外呼、不灰度交易。未跟踪的 `pi-session-*.html` 保持不动。提交均为中文本地提交，推送须另行授权。

**路径约定：** `J=aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain`，`T=aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain`。所有 Maven 命令先执行：

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
```

工作目录 `/Users/mac/codespace/supply-hub-Dev-1031`，分支 `Dev-1031`。测试日志写入 `.amp/in/artifacts/`（已被 Git 忽略）。

---

## 文件结构

生产（新增）：

- `J/supplieradapter/metadata/RenyueProductionConfiguration.java`：唯一启用入口，条件注册 `RenyueRechargeV2Metadata`。
- `J/supplieradapter/metadata/RenyueProductionAssemblyCheck.java`：启动完整性检查，固定安全错误信息。

生产（修改）：

- `J/supplieradapter/metadata/AdapterMetadata.java`：新增默认 `validateCallbackPath` 钩子。
- `J/supplieradapter/metadata/RenyueRechargeV2Metadata.java`：覆写钩子，复用 `RenyueCallbackUrl`。
- `J/tradecore/supply/application/ConnectorValidationService.java`：验证期调用钩子。
- `J/supplieradapter/renyue/RenyueSupplierAdapter.java`：注入 `SupplierEndpointPolicy`，出站最终复核。

测试（新增）：

- `T/supplieradapter/metadata/RenyueProductionAssemblyTest.java`：装配/门禁纯测试（ApplicationContextRunner + Mockito 依赖壳）。

测试（修改）：

- `T/supplieradapter/metadata/RenyueMetadataRegistrationContractTest.java`：默认合同改为“装配默认关闭”，保留绕过/重复反例。
- `T/border/fulfillment/RenyueMetadataIntegrationTest.java`：非法 callbackPath 验证拒绝。
- `T/supplieradapter/renyue/RenyueSupplierAdapterContractTest.java`：策略注入与最终地址反例。
- `T/border/fulfillment/RenyueSingleStepIntegrationTest.java`：夹具适配新构造器；资金/恢复回归。

文档（修改）：设计状态、`docs/superpowers/plans/2026-10-15-renyue-qnm-szcard-development-plan.md` 追加 §23、`docs/集成测试.md` 追加本批记录。

---

### Task 0: 设计状态与基线

**Files:**
- Modify: `docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md:3`

- [ ] **Step 1: 更新设计状态行**

将第 3 行：

```markdown
> 日期：2026-11-26；状态：用户已选择方案A，本文提交评审，尚未批准实施。
```

替换为：

```markdown
> 日期：2026-11-26；状态：用户已批准设计（方案A），实施计划见 ../plans/2026-11-26-renyue-production-assembly-plan.md；实施仅限本地，不授权生产注册/部署/真实外呼。
```

- [ ] **Step 2: 确认基线**

Run: `git status --short && git log -1 --format='%h %s'`
Expected: 仅设计文档与本计划为未跟踪/修改，HEAD 为 `b2b8bbf2 对齐卡管仁跃回执比较与失败应答`（或其后本地提交）；`pi-session-*.html` 保持未跟踪。

- [ ] **Step 3: 提交设计批准状态**

```bash
git add docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md docs/superpowers/plans/2026-11-26-renyue-production-assembly-plan.md
git commit -m "批准仁跃生产装配设计并登记实施计划"
```

---

### Task 1: 显式装配入口与启动门禁骨架

**Files:**
- Create: `J/supplieradapter/metadata/RenyueProductionConfiguration.java`
- Create: `J/supplieradapter/metadata/RenyueProductionAssemblyCheck.java`（本任务仅骨架，Task 2/3 补全）
- Create: `T/supplieradapter/metadata/RenyueProductionAssemblyTest.java`
- Modify: `T/supplieradapter/metadata/RenyueMetadataRegistrationContractTest.java`

- [ ] **Step 1: 写失败测试（装配开关与绕过拒绝）**

创建 `T/supplieradapter/metadata/RenyueProductionAssemblyTest.java`：

```java
package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationDispatchHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentTargetSchemaRegistry;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryProperties;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.FrozenCredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandler;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.timer.TimerEngineProperties;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 默认关闭的显式装配与失败关闭门禁；设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#3-装配合同。 */
class RenyueProductionAssemblyTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(RenyueProductionConfiguration.class, RenyueProductionAssemblyCheck.class, Deps.class);

    @Test void defaultAndFalseDoNotRegisterMetadata() {
        runner.run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(RenyueRechargeV2Metadata.class));
        runner.withPropertyValues("aifuli.supply-chain.suppliers.renyue.assembly-enabled=false")
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(RenyueRechargeV2Metadata.class));
    }

    @Test void enabledRegistersExactlyOneMetadataAndPassesCheck() {
        runner.withPropertyValues("aifuli.supply-chain.suppliers.renyue.assembly-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RenyueRechargeV2Metadata.class);
                    assertThat(context.getBean(AdapterMetadataRegistry.class).require(RenyueSupplierAdapter.TYPE))
                            .isInstanceOf(RenyueRechargeV2Metadata.class);
                });
    }

    @Test void bypassRegistrationWhileDisabledFailsStartup() {
        runner.withBean("bypassRenyue", RenyueRechargeV2Metadata.class)
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasMessageContaining("仁跃生产装配未启用但存在绕过注册"));
    }

    @Test void enabledWithoutMetadataFailsStartup() {
        // 直接构造check验证缺失分支，避免Spring壳重复类型干扰。
        var check = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of()), Deps.executors(), Deps.dependencies(),
                Deps.timerHandlers(), Deps.outboxHandlers(), new TimerEngineProperties(), new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(check::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃生产装配不完整");
    }

    @Configuration(proxyBeanMethods = false)
    static class Deps {
        static List<OperationExecutorPort> executors() {
            return List.of(new RenyueSupplierAdapter(mock(com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy.class)));
        }
        static RenyueProductionAssemblyCheck.Dependencies dependencies() {
            return new RenyueProductionAssemblyCheck.Dependencies(mock(SingleStepFulfillmentRunner.class), mock(FulfillmentOperationTicketFactory.class),
                    mock(SingleStepCheckpointCodec.class), mock(FrozenCredentialSetResolver.class),
                    mock(EnvelopeCryptoPort.class), mock(HmacFingerprintPort.class), new FulfillmentTargetSchemaRegistry(),
                    mock(SingleStepCallbackApplicationService.class), mock(MerchantQuotaService.class),
                    mock(SupplyChainDatabaseClock.class), mock(PersistentTimer.class));
        }
        static PersistentTimerHandler handler(String type) {
            var h = mock(PersistentTimerHandler.class); when(h.taskType()).thenReturn(type); return h;
        }
        static PersistentTimerHandlerRegistry timerHandlers() {
            return new PersistentTimerHandlerRegistry(List.of(
                    handler(FulfillmentTimerTaskTypes.OPERATION_EXECUTE), handler(FulfillmentTimerTaskTypes.SINGLE_STEP_QUERY),
                    handler(FulfillmentTimerTaskTypes.SINGLE_STEP_WATCHDOG), handler(FulfillmentTimerTaskTypes.SINGLE_STEP_PREPARATION_WATCHDOG),
                    handler(FulfillmentTimerTaskTypes.SINGLE_STEP_CAPACITY_WAKE)));
        }
        static OutboxDispatchHandlerRegistry outboxHandlers() {
            var dispatch = mock(FulfillmentOperationDispatchHandler.class);
            when(dispatch.targetName()).thenReturn(com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentOutboxCodes.TARGET_FULFILLMENT_OPERATION_WORKER);
            return new OutboxDispatchHandlerRegistry(List.of(dispatch));
        }
        @Bean AdapterMetadataRegistry registry(List<AdapterMetadata> metadata) { return new AdapterMetadataRegistry(metadata); }
        @Bean List<OperationExecutorPort> executorList() { return executors(); }
        @Bean RenyueProductionAssemblyCheck.Dependencies renyueAssemblyDependencies() { return dependencies(); }
        @Bean PersistentTimerHandlerRegistry timerHandlers() { return timerHandlers(); }
        @Bean OutboxDispatchHandlerRegistry outboxHandlers() { return outboxHandlers(); }
        @Bean TimerEngineProperties timerProperties() { return new TimerEngineProperties(); }
        @Bean OutboxDeliveryProperties outboxProperties() { return new OutboxDeliveryProperties(); }
    }
}
```

`Deps` 的 `renyueAssemblyDependencies` Bean 与生产同名；生产侧该 Bean 必须加 `@ConditionalOnMissingBean(RenyueProductionAssemblyCheck.Dependencies.class)`，测试壳提供实例时不重复定义。`Dependencies` 是 Step 3 同步新增的生产记录类型，字段顺序与上面构造一致。

- [ ] **Step 2: 运行确认 RED**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Dtest=RenyueProductionAssemblyTest -Dsurefire.failIfNoSpecifiedTests=false test \
  > .amp/in/artifacts/renyue-assembly-red.log 2>&1; echo "EXIT=$?"
```

Expected: 编译失败（`RenyueProductionConfiguration`/`RenyueProductionAssemblyCheck`/`Dependencies` 不存在）。编译失败单列，不算行为 RED；继续 Step 3 建可编译壳后重跑取得行为 RED。

- [ ] **Step 3: 最小可编译壳**

创建 `J/supplieradapter/metadata/RenyueProductionConfiguration.java`：

```java
package com.aifuli.module.supplychain.supplieradapter.metadata;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仁跃生产装配唯一启用入口：默认关闭，true才显式注册唯一Metadata。
 * 装配不等于供给许可；新单资格仍由发布配置/白名单/额度与独立准入控制。
 * 设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#31-唯一启用入口。
 */
@Configuration(proxyBeanMethods = false)
public class RenyueProductionConfiguration {

    @Bean
    @ConditionalOnProperty(name = "aifuli.supply-chain.suppliers.renyue.assembly-enabled", havingValue = "true", matchIfMissing = false)
    public RenyueRechargeV2Metadata renyueRechargeV2Metadata() {
        return new RenyueRechargeV2Metadata();
    }
}
```

创建 `J/supplieradapter/metadata/RenyueProductionAssemblyCheck.java`（骨架：仅开关/存在性，完整性检查 Task 2/3 补全）：

```java
package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationDispatchHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentTargetSchemaRegistry;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryProperties;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.FrozenCredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.timer.TimerEngineProperties;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 仁跃生产装配失败关闭检查：不查库、不发HTTP、不创建任务；固定安全错误信息。
 * 设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#32-失败关闭。
 */
@Component
public class RenyueProductionAssemblyCheck implements SmartInitializingSingleton {

    /** 单步运行依赖聚合；只证明Bean存在，不证明数据库/配置可用。 */
    public record Dependencies(SingleStepFulfillmentRunner runner, FulfillmentOperationTicketFactory tickets,
                               SingleStepCheckpointCodec codec, FrozenCredentialSetResolver frozenCredentials,
                               EnvelopeCryptoPort envelopeCrypto, HmacFingerprintPort fingerprint,
                               FulfillmentTargetSchemaRegistry targetSchemas, SingleStepCallbackApplicationService callback,
                               MerchantQuotaService merchantQuota, SupplyChainDatabaseClock clock, PersistentTimer timer) { }

    private final boolean enabled;
    private final AdapterMetadataRegistry registry;
    private final List<OperationExecutorPort> executors;
    private final Dependencies dependencies;
    private final PersistentTimerHandlerRegistry timerHandlers;
    private final OutboxDispatchHandlerRegistry outboxHandlers;
    private final TimerEngineProperties timerProperties;
    private final OutboxDeliveryProperties outboxProperties;

    public RenyueProductionAssemblyCheck(
            @Value("${aifuli.supply-chain.suppliers.renyue.assembly-enabled:false}") boolean enabled,
            AdapterMetadataRegistry registry, List<OperationExecutorPort> executors, Dependencies dependencies,
            PersistentTimerHandlerRegistry timerHandlers, OutboxDispatchHandlerRegistry outboxHandlers,
            TimerEngineProperties timerProperties, OutboxDeliveryProperties outboxProperties) {
        this.enabled = enabled;
        this.registry = registry;
        this.executors = executors;
        this.dependencies = dependencies;
        this.timerHandlers = timerHandlers;
        this.outboxHandlers = outboxHandlers;
        this.timerProperties = timerProperties;
        this.outboxProperties = outboxProperties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        long count = registry.all().stream()
                .filter(m -> RenyueSupplierAdapter.TYPE.equals(m.adapterType())).count();
        if (!enabled) {
            if (count > 0) throw new IllegalStateException("仁跃生产装配未启用但存在绕过注册");
            return;
        }
        if (count != 1 || !(registry.require(RenyueSupplierAdapter.TYPE) instanceof RenyueRechargeV2Metadata)) {
            throw new IllegalStateException("仁跃生产装配不完整");
        }
        // 执行器唯一性、依赖与调度链检查在后续任务补全。
    }
}
```

`Dependencies` 需要作为 Spring Bean 注入：在 `RenyueProductionConfiguration` 中追加（无条件，装配关闭时也要能构造检查器；加 `@ConditionalOnMissingBean` 允许测试壳提供同名类型实例）：

```java
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(RenyueProductionAssemblyCheck.Dependencies.class)
    public RenyueProductionAssemblyCheck.Dependencies renyueAssemblyDependencies(
            SingleStepFulfillmentRunner runner, FulfillmentOperationTicketFactory tickets,
            SingleStepCheckpointCodec codec, FrozenCredentialSetResolver frozenCredentials,
            EnvelopeCryptoPort envelopeCrypto, HmacFingerprintPort fingerprint,
            FulfillmentTargetSchemaRegistry targetSchemas, SingleStepCallbackApplicationService callback,
            MerchantQuotaService merchantQuota, SupplyChainDatabaseClock clock, PersistentTimer timer) {
        return new RenyueProductionAssemblyCheck.Dependencies(runner, tickets, codec, frozenCredentials,
                envelopeCrypto, fingerprint, targetSchemas, callback, merchantQuota, clock, timer);
    }
```

并补齐相应 import（与检查器相同包路径）。测试 `Deps` 已提供 `renyueAssemblyDependencies` Bean，条件注解保证不重复定义。

- [ ] **Step 4: 重跑取得行为 RED 并最小实现 GREEN**

Run: 同 Step 2 命令，日志 `.amp/in/artifacts/renyue-assembly-skeleton.log`。
Expected: `enabledRegistersExactlyOneMetadataAndPassesCheck` 等通过；若 `bypassRegistrationWhileDisabledFailsStartup` 因 registry 重复类型先抛 `Duplicate adapter metadata` 而非绕过信息，调整断言为 `hasFailed()` 且失败信息包含 `仁跃` 或 `Duplicate adapter metadata`（两者都是失败关闭，记录实际信息）。本任务目标：四个开关场景行为确定。

- [ ] **Step 5: 更新既有注册合同测试**

修改 `T/supplieradapter/metadata/RenyueMetadataRegistrationContractTest.java`：

1. `defaultComponentDiscoveryDoesNotRegisterRenyueMetadata` 保留（Metadata 类仍无组件注解，默认扫描不注册）。
2. ArchUnit 规则 `noClasses().that().doNotHaveFullyQualifiedName(RenyueRechargeV2Metadata.class.getName()).should().dependOnClassesThat()...` 会把新 `RenyueProductionConfiguration`/`RenyueProductionAssemblyCheck` 判为违规。将豁免集扩为三个生产装配类：

```java
var assemblyClasses = java.util.Set.of(
        RenyueRechargeV2Metadata.class.getName(),
        RenyueProductionConfiguration.class.getName(),
        RenyueProductionAssemblyCheck.class.getName());
com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses()
        .that().doNotHaveFullyQualifiedName(RenyueRechargeV2Metadata.class.getName())
        .and().doNotHaveFullyQualifiedName(RenyueProductionConfiguration.class.getName())
        .and().doNotHaveFullyQualifiedName(RenyueProductionAssemblyCheck.class.getName())
        .should().dependOnClassesThat().haveFullyQualifiedName(RenyueRechargeV2Metadata.class.getName()).check(production);
```

3. 类注释补充：默认合同为“装配默认关闭”，显式注册唯一入口是 `RenyueProductionConfiguration`。

- [ ] **Step 6: 运行两个测试类确认 GREEN**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Dtest=RenyueProductionAssemblyTest,RenyueMetadataRegistrationContractTest -Dsurefire.failIfNoSpecifiedTests=false test \
  > .amp/in/artifacts/renyue-assembly-task1-green.log 2>&1; echo "EXIT=$?"
```

Expected: EXIT=0，两类全部通过。

- [ ] **Step 7: 提交**

```bash
git add aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionConfiguration.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionAssemblyCheck.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionAssemblyTest.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueMetadataRegistrationContractTest.java
git commit -m "新增仁跃默认关闭显式装配与启动门禁骨架"
```

---

### Task 2: 执行器唯一性与依赖完整性

**Files:**
- Modify: `J/supplieradapter/metadata/RenyueProductionAssemblyCheck.java`
- Modify: `T/supplieradapter/metadata/RenyueProductionAssemblyTest.java`

- [ ] **Step 1: 写失败测试**

在 `RenyueProductionAssemblyTest` 追加（直接构造 check，避免 Spring 壳干扰）：

```java
    private RenyueProductionAssemblyCheck check(List<OperationExecutorPort> executors,
            RenyueProductionAssemblyCheck.Dependencies deps) {
        return new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                executors, deps, Deps.timerHandlers(), Deps.outboxHandlers(),
                new TimerEngineProperties(), new OutboxDeliveryProperties());
    }

    @Test void missingExecutorFailsStartup() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(List.of(), Deps.dependencies()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃执行器装配不完整");
    }

    @Test void duplicateExecutorFailsStartup() {
        var policy = mock(com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(List.of(new RenyueSupplierAdapter(policy), new RenyueSupplierAdapter(policy)),
                        Deps.dependencies()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃执行器装配不完整");
    }

    @Test void wrongTypeExecutorFailsStartup() {
        var wrong = mock(OperationExecutorPort.class);
        when(wrong.supports(RenyueSupplierAdapter.TYPE)).thenReturn(true);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(List.of(wrong), Deps.dependencies()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃执行器装配不完整");
    }

    @Test void compositeIsExcludedFromUniqueness() {
        var policy = mock(com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy.class);
        var concrete = new RenyueSupplierAdapter(policy);
        var composite = new CompositeOperationExecutor(List.of(concrete));
        org.assertj.core.api.Assertions.assertThatCode(
                () -> check(List.of(composite, concrete), Deps.dependencies()).afterSingletonsInstantiated())
                .doesNotThrowAnyException();
    }

    @Test void missingDependencyFailsStartup() {
        var broken = new RenyueProductionAssemblyCheck.Dependencies(null, Deps.dependencies().tickets(),
                Deps.dependencies().codec(), Deps.dependencies().frozenCredentials(), Deps.dependencies().envelopeCrypto(),
                Deps.dependencies().fingerprint(), Deps.dependencies().targetSchemas(), Deps.dependencies().callback(),
                Deps.dependencies().merchantQuota(), Deps.dependencies().clock(), Deps.dependencies().timer());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(Deps.executors(), broken).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃运行依赖不完整");
    }
```

- [ ] **Step 2: 运行确认 RED**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Dtest=RenyueProductionAssemblyTest -Dsurefire.failIfNoSpecifiedTests=false test \
  > .amp/in/artifacts/renyue-assembly-task2-red.log 2>&1; echo "EXIT=$?"
```

Expected: 新增 5 项失败（骨架未检查执行器/依赖），原 4 项通过。

- [ ] **Step 3: 最小实现**

在 `afterSingletonsInstantiated()` 的 `count` 检查之后追加：

```java
        var concrete = executors.stream()
                .filter(java.util.Objects::nonNull)
                .filter(e -> !(e instanceof CompositeOperationExecutor))
                .filter(e -> e.supports(RenyueSupplierAdapter.TYPE))
                .toList();
        if (concrete.size() != 1 || !(concrete.get(0) instanceof RenyueSupplierAdapter)) {
            throw new IllegalStateException("仁跃执行器装配不完整");
        }
        if (dependencies == null || dependencies.runner() == null || dependencies.tickets() == null
                || dependencies.codec() == null || dependencies.frozenCredentials() == null
                || dependencies.envelopeCrypto() == null || dependencies.fingerprint() == null
                || dependencies.targetSchemas() == null || dependencies.callback() == null
                || dependencies.merchantQuota() == null || dependencies.clock() == null || dependencies.timer() == null) {
            throw new IllegalStateException("仁跃运行依赖不完整");
        }
```

- [ ] **Step 4: 运行确认 GREEN**

Run: 同 Step 2，日志 `.amp/in/artifacts/renyue-assembly-task2-green.log`。Expected: EXIT=0，全部通过。

- [ ] **Step 5: 提交**

```bash
git add aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionAssemblyCheck.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionAssemblyTest.java
git commit -m "补齐仁跃执行器唯一性与运行依赖启动检查"
```

---

### Task 3: Timer/Outbox 调度链与启用状态

**Files:**
- Modify: `J/supplieradapter/metadata/RenyueProductionAssemblyCheck.java`
- Modify: `T/supplieradapter/metadata/RenyueProductionAssemblyTest.java`

- [ ] **Step 1: 写失败测试**

追加：

```java
    @Test void missingTimerHandlerFailsStartup() {
        var partial = new PersistentTimerHandlerRegistry(List.of(
                Deps.handler(FulfillmentTimerTaskTypes.OPERATION_EXECUTE)));
        var c = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), partial, Deps.outboxHandlers(),
                new TimerEngineProperties(), new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(c::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void missingOutboxDispatchHandlerFailsStartup() {
        var c = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), Deps.timerHandlers(),
                new OutboxDispatchHandlerRegistry(List.of()),
                new TimerEngineProperties(), new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(c::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃首次执行调度链不完整");
    }

    @Test void disabledTimerOrOutboxFailsStartup() {
        var timerOff = new TimerEngineProperties(); timerOff.setEnabled(false);
        var c1 = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), Deps.timerHandlers(), Deps.outboxHandlers(),
                timerOff, new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(c1::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃调度引擎未启用");
        var outboxOff = new OutboxDeliveryProperties(); outboxOff.setEnabled(false);
        var c2 = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), Deps.timerHandlers(), Deps.outboxHandlers(),
                new TimerEngineProperties(), outboxOff);
        org.assertj.core.api.Assertions.assertThatThrownBy(c2::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃调度引擎未启用");
    }
```

`Deps.handler` 需改为 `static`（当前为 private static，已满足；若可见性不足则提升为包内 static）。

- [ ] **Step 2: 运行确认 RED**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Dtest=RenyueProductionAssemblyTest -Dsurefire.failIfNoSpecifiedTests=false test \
  > .amp/in/artifacts/renyue-assembly-task3-red.log 2>&1; echo "EXIT=$?"
```

Expected: 新增 3 项失败，其余通过。

- [ ] **Step 3: 最小实现**

在依赖检查之后追加：

```java
        for (String taskType : List.of(
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.OPERATION_EXECUTE,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_QUERY,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_WATCHDOG,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_PREPARATION_WATCHDOG,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_CAPACITY_WAKE)) {
            timerHandlers.require(taskType);
        }
        var dispatch = outboxHandlers.find(
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentOutboxCodes.TARGET_FULFILLMENT_OPERATION_WORKER);
        if (!(dispatch instanceof FulfillmentOperationDispatchHandler)) {
            throw new IllegalStateException("仁跃首次执行调度链不完整");
        }
        if (!timerProperties.isEnabled() || !outboxProperties.isEnabled()) {
            throw new IllegalStateException("仁跃调度引擎未启用");
        }
```

- [ ] **Step 4: 运行确认 GREEN**

Run: 同 Step 2，日志 `.amp/in/artifacts/renyue-assembly-task3-green.log`。Expected: EXIT=0。

- [ ] **Step 5: 提交**

```bash
git add aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionAssemblyCheck.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueProductionAssemblyTest.java
git commit -m "补齐仁跃Timer与Outbox调度链启用检查"
```

---

### Task 4: 发布期回调路径精确校验

**Files:**
- Modify: `J/supplieradapter/metadata/AdapterMetadata.java`
- Modify: `J/supplieradapter/metadata/RenyueRechargeV2Metadata.java`
- Modify: `J/tradecore/supply/application/ConnectorValidationService.java`
- Modify: `T/border/fulfillment/RenyueMetadataIntegrationTest.java`

- [ ] **Step 1: 写失败测试（真实 MySQL）**

在 `RenyueMetadataIntegrationTest` 追加：

```java
    @Test void invalidCallbackPathCannotValidateOrPublish() {
        var identity = credentials(Set.of("merchantKey", "privateKey"));
        for (String path : List.of("/callbacks/suppliers/renyue/999", "/api/renyue/recharge/callback",
                "/callbacks/suppliers/renyue/{connectorVersionId}/extra", "")) {
            var draft = context.getBean(SupplierConfigurationCommandService.class).createConnectorDraft(
                    new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                            identity.supplier(), "PRIMARY", RenyueSupplierAdapter.TYPE, "https://renyue.example.com",
                            "fixture", null, "V2", path, 1000, 2000, null, null, "{}", 1L, "SYNTHETIC", "{}"));
            context.getBean(SupplierConfigurationCommandService.class).initializeMappings(draft.connectorVersionId(), 1L);
            assertThatThrownBy(() -> validate(draft)).isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForObject("SELECT status FROM sc_supplier_connector_version WHERE id=?", Short.class,
                    draft.connectorVersionId())).isZero();
        }
    }

    @Test void concretePathMatchingOwnVersionValidates() {
        var identity = credentials(Set.of("merchantKey", "privateKey"));
        var configuration = context.getBean(SupplierConfigurationCommandService.class);
        var draft = configuration.createConnectorDraft(new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                identity.supplier(), "PRIMARY", RenyueSupplierAdapter.TYPE, "https://renyue.example.com", "fixture",
                null, "V2", "/callbacks/suppliers/renyue/{connectorVersionId}", 1000, 2000, null, null, "{}", 1L, "SYNTHETIC", "{}"));
        configuration.initializeMappings(draft.connectorVersionId(), 1L);
        // 先按模板验证通过，再把路径改为与自身版本一致的具体路径，仍应可验证。
        jdbc.update("UPDATE sc_supplier_connector_version SET callback_path=? WHERE id=?",
                "/callbacks/suppliers/renyue/" + draft.connectorVersionId(), draft.connectorVersionId());
        validate(draft);
    }
```

`callback_path` 列允许 NULL/空串，草稿创建不会提前拒绝；四个非法路径分支均断言验证期抛 `IllegalStateException` 且版本保持草稿。

- [ ] **Step 2: 运行确认 RED**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration \
  -Dtest=NoSuchTestClass -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RenyueMetadataIntegrationTest -Dfailsafe.failIfNoSpecifiedTests=true verify \
  > .amp/in/artifacts/renyue-callbackpath-red.log 2>&1; echo "EXIT=$?"
```

Expected: `invalidCallbackPathCannotValidateOrPublish` 失败（当前验证不检查 callbackPath，非法路径可通过验证）；其余既有场景通过。`callback_path` 列允许 NULL/空串，草稿创建不会提前拒绝，空路径分支按验证期拒绝断言。

- [ ] **Step 3: 最小实现**

`AdapterMetadata.java` 在 `validateExtraConfig` 之后追加：

```java
    /**
     * 发布验证期的回调路径合同；默认不约束，封闭单步适配器覆写。
     * 设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#41-发布边界。
     */
    default void validateCallbackPath(Long connectorVersionId, String callbackPath) {}
```

`RenyueRechargeV2Metadata.java` 追加覆写（复用既有生成器，不复制 URL 规则）：

```java
    @Override public void validateCallbackPath(Long connectorVersionId, String callbackPath) {
        // generate同时校验模板/具体路径与版本一致性；base用固定合成origin，仅验证路径合同。
        com.aifuli.module.supplychain.border.fulfillment.application.singlestep.RenyueCallbackUrl
                .generate("https://callback.invalid", callbackPath, connectorVersionId);
    }
```

`ConnectorValidationService.validate` 在 `endpointPolicy.validate(version.getBaseUrl());` 之后追加：

```java
        metadata.validateCallbackPath(version.getId(), version.getCallbackPath());
```

- [ ] **Step 4: 运行确认 GREEN**

Run: 同 Step 2，日志 `.amp/in/artifacts/renyue-callbackpath-green.log`。Expected: EXIT=0，全部通过（含既有 7 项生命周期）。

- [ ] **Step 5: 提交**

```bash
git add aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/metadata/AdapterMetadata.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/metadata/RenyueRechargeV2Metadata.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/supply/application/ConnectorValidationService.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/border/fulfillment/RenyueMetadataIntegrationTest.java
git commit -m "仁跃发布验证精确校验回调路径"
```

---

### Task 5: 出站最终地址复核

**Files:**
- Modify: `J/supplieradapter/renyue/RenyueSupplierAdapter.java`
- Modify: `T/supplieradapter/renyue/RenyueSupplierAdapterContractTest.java`
- Modify: `T/border/fulfillment/RenyueSingleStepIntegrationTest.java`（夹具构造器）

- [ ] **Step 1: 写失败测试**

`RenyueSupplierAdapterContractTest`：

1. 增加字段与构造辅助（替换所有 `new RenyueSupplierAdapter()`）：

```java
    private com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy policy() {
        var env = new org.springframework.mock.env.MockEnvironment()
                .withProperty("aifuli.supply-chain.connector.allowed-hosts", "localhost,127.0.0.1");
        return new com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy(env) {
            @Override public void validate(String rawUrl) {
                // 隔离夹具：loopback允许，其余沿用生产策略语义拒绝。
                var host = java.net.URI.create(rawUrl).getHost();
                if (!"localhost".equals(host) && !"127.0.0.1".equals(host)) super.validate(rawUrl);
            }
        };
    }
    private RenyueSupplierAdapter adapter() { return new RenyueSupplierAdapter(policy()); }
```

将测试内全部 `new RenyueSupplierAdapter()` 替换为 `adapter()`。

2. 追加反例：

```java
    @Test void baseUrlWithDirectoryIsRejectedBeforeHttp() throws Exception {
        try (var ticket = ticketWithBase(false, server.url("/legacy").toString())) {
            assertThatThrownBy(() -> adapter().execute(ticket, System.nanoTime() + 5_000_000_000L))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(server.getRequestCount()).isZero();
    }

    @Test void hostOutsideAllowlistIsRejectedBeforeHttp() throws Exception {
        try (var ticket = ticketWithBase(false, "https://renyue.example.com")) {
            assertThatThrownBy(() -> adapter().execute(ticket, System.nanoTime() + 5_000_000_000L))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(server.getRequestCount()).isZero();
    }

    /** 与ticket(boolean)相同字段，仅替换baseUrl；OperationTicket无toBuilder，显式重建。 */
    private OperationTicket ticketWithBase(boolean query, String baseUrl) throws Exception {
        return OperationTicket.builder().operationNo("OP-synthetic").billno(BILL).adapterType(RenyueSupplierAdapter.TYPE)
                .operationKind(query ? FulfillmentOperationKind.QUERY_ORDER : FulfillmentOperationKind.FULFILL)
                .adapterStepCode(query ? AdapterStepCode.QUERY_ORDER : AdapterStepCode.SEND).connectorVersionId(5L).offerVersionId(6L)
                .quantity(1).merchantAccount("SyntheticMerchant").externalSkuCode("SKU+甲").rechargeAccount("13800000000")
                .callbackUrl("https://callback.invalid/a?x=+&b=甲").baseUrl(baseUrl)
                .settlementUnitPriceMinorUnits(884L).currency("CNY").checkpointPayload(JSON.writeValueAsBytes(frozen()))
                .resolvedCredentialMaterial(ResolvedCredentialMaterial.takeOwnership(Set.of("merchantKey", "privateKey"), Map.of(
                        "merchantKey", KEY.toCharArray(), "privateKey", Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()).toCharArray()))).build();
    }
```

- [ ] **Step 2: 运行确认 RED**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration \
  -Dtest=NoSuchTestClass -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RenyueSupplierAdapterContractTest -Dfailsafe.failIfNoSpecifiedTests=true verify \
  > .amp/in/artifacts/renyue-endpoint-red.log 2>&1; echo "EXIT=$?"
```

Expected: 编译失败（构造器不匹配）单列；建壳后两新反例失败（当前不复核地址，`baseUrlWithDirectory` 会实际发出请求）。

- [ ] **Step 3: 最小实现**

`RenyueSupplierAdapter`：

1. 增加字段与构造器（保留 `@Component`，Spring 注入唯一 `SupplierEndpointPolicy`）：

```java
    private final com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy endpointPolicy;

    public RenyueSupplierAdapter(com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy endpointPolicy) {
        this.endpointPolicy = java.util.Objects.requireNonNull(endpointPolicy, "endpointPolicy is required");
    }
```

2. 在 `var url = ...build();` 之后、`var request = ...` 之前插入最终复核：

```java
        // 出站最终复核：原冻结base必须是HTTPS origin，最终请求与其同scheme/host/port；
        // 不静默裁剪目录，不跟随重定向。设计：2026-11-26-renyue-production-assembly-design.md#42。
        requireOriginBase(ticket.baseUrl());
        endpointPolicy.validate(ticket.baseUrl());
        endpointPolicy.validate(url.toString());
        var baseUri = java.net.URI.create(ticket.baseUrl());
        if (!url.scheme().equalsIgnoreCase(baseUri.getScheme())
                || !url.host().equalsIgnoreCase(baseUri.getHost())
                || url.port() != effectivePort(baseUri)) {
            throw new IllegalArgumentException("仁跃出站地址与原冻结配置不一致");
        }
```

3. 追加私有方法：

```java
    private static void requireOriginBase(String baseUrl) {
        try {
            var uri = new java.net.URI(baseUrl).parseServerAuthority();
            var path = uri.getRawPath();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !(path == null || path.isEmpty() || "/".equals(path))) {
                throw new IllegalArgumentException("仁跃出站地址必须是HTTPS origin");
            }
        } catch (java.net.URISyntaxException invalid) {
            throw new IllegalArgumentException("仁跃出站地址必须是HTTPS origin");
        }
    }

    private static int effectivePort(java.net.URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }
```

注意：`HttpUrl.port()` 对 https 默认返回 443，与 `effectivePort` 对齐。异常不携带原 URL/配置正文。

4. 更新类注释：生产装配由 `RenyueProductionConfiguration` 控制，Adapter 常驻但无 Metadata 时不可被路由。

- [ ] **Step 4: 更新集成夹具**

`RenyueSingleStepIntegrationTest.Config`：

```java
        @Bean @Primary OperationExecutorPort renyueExecutor() {
            return new RenyueSupplierAdapter(loopbackTestOnly());
        }
```

`loopbackTestOnly()` 已是 `@Bean` 方法，`proxyBeanMethods=false` 下直接调用会新建实例——改为注入：

```java
        @Bean @Primary OperationExecutorPort renyueExecutor(SupplierEndpointPolicy policy) {
            return new RenyueSupplierAdapter(policy);
        }
```

并删除/保留 `loopbackTestOnly` Bean 定义不变（它仍提供 `@Primary` 策略）。检查该测试其它 `new RenyueSupplierAdapter()` 调用点并同样注入。

- [ ] **Step 5: 运行确认 GREEN**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration \
  -Dtest=NoSuchTestClass -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RenyueSupplierAdapterContractTest,RenyueSingleStepIntegrationTest -Dfailsafe.failIfNoSpecifiedTests=true verify \
  > .amp/in/artifacts/renyue-endpoint-green.log 2>&1; echo "EXIT=$?"
```

Expected: EXIT=0；协议 26+2 项、仁跃闭环 23 项全部通过，资金断言不变。

- [ ] **Step 6: 提交**

```bash
git add aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/supplieradapter/renyue/RenyueSupplierAdapter.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/supplieradapter/renyue/RenyueSupplierAdapterContractTest.java \
  aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/border/fulfillment/RenyueSingleStepIntegrationTest.java
git commit -m "仁跃出站前复核原冻结地址与最终请求"
```

---

### Task 6: 组合门禁、文档与交付

**Files:**
- Modify: `docs/superpowers/plans/2026-10-15-renyue-qnm-szcard-development-plan.md`（追加 §23）
- Modify: `docs/集成测试.md`（追加本批记录）

- [ ] **Step 1: 全量供应链单测/架构 + 所选集成/契约**

Run:

```bash
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration \
  '-Dtest=com.aifuli.module.supplychain.**.*Test,!**.*IntegrationTest,!**.*ContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RenyueProductionAssemblyTest,RenyueMetadataRegistrationContractTest,RenyueMetadataIntegrationTest,RenyueSingleStepIntegrationTest,RenyueSupplierAdapterContractTest,SingleStepCallbackRestContractTest,SingleStepCallbackIntegrationTest,SingleStepRecoveryIntegrationTest,RechargeFrequencyTimerIntegrationTest,SingleStepHttpCallFactoryContractTest,QnmSupplierAdapterContractTest,HuashengHttpContractTest,HuashengCallbackRestContractTest,ConnectorPublicationIntegrationTest,ConnectorCredentialSetIntegrationTest \
  -Dfailsafe.failIfNoSpecifiedTests=true verify \
  > .amp/in/artifacts/renyue-assembly-combined.log 2>&1; echo "EXIT=$?"
```

Expected: EXIT=0、BUILD SUCCESS；按日志实际执行类统计单测/架构与集成/契约数量，失败/错误/跳过均 0。注意 `RenyueProductionAssemblyTest`/`RenyueMetadataRegistrationContractTest` 是 Surefire 单测，`-Dtest` 通配已含 `*Test`，会被收集；`-Dit.test` 中重复列出无害。若 `ConnectorPublicationIntegrationTest`/`ConnectorCredentialSetIntegrationTest` 因新钩子出现既有夹具失败，先修夹具（补合法 callbackPath），不放宽生产校验。

- [ ] **Step 2: 共享/网关与 Nginx 合同回归**

Run:

```bash
mvn -o -B -ntp -pl aifuli-framework/aifuli-common,aifuli-framework/aifuli-spring-boot-starter-web,aifuli-gateway \
  -Dtest=ApiAccessLogPathUtilsTest,RenyueCallbackLoggingTest,GlobalExceptionHandlerStandardOrderTest,SupplierCredentialAccessLogTest,RenyueCallbackRouteContractTest,StandardOrderRouteContractTest,GatewayTracePropagationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test \
  > .amp/in/artifacts/renyue-assembly-shared.log 2>&1; echo "EXIT=$?"
python3 script/test/test_renyue_callback_nginx.py --static-only \
  > .amp/in/artifacts/renyue-assembly-nginx-static.log 2>&1; echo "EXIT=$?"
```

Expected: 两个 EXIT=0。本批未改共享代码，此步为回归确认；不重复历史计数。

- [ ] **Step 3: 更新文档**

1. `docs/superpowers/plans/2026-10-15-renyue-qnm-szcard-development-plan.md` 末尾追加 `## 23. 仁跃生产装配与准入本地实施（2026-11-26）`，记录：设计批准、Task 1～5 交付、Step 1/2 实际计数与日志路径、未执行项（完整生产容器启动、远端部署、公网回调、独立向量、重投实测、正式额度/SKU、灰度）。
2. `docs/集成测试.md` 末尾追加 `### 仁跃生产装配与准入本地实施（2026-11-26）`：RED/GREEN 日志、实际命令、数量、夹具修正、边界（C-04 第20～22及24仍 PARTIAL，到店两项延期，生产新路径关闭，未提交推送/部署/真实外呼）。
3. 本计划各 Task checkbox 勾选。

- [ ] **Step 4: 静态检查与提交**

Run: `git diff --check && git status --short`
Expected: 无空白错误；仅本批文件与既有未跟踪会话文件。

```bash
git add docs/superpowers/plans/2026-10-15-renyue-qnm-szcard-development-plan.md docs/集成测试.md docs/superpowers/plans/2026-11-26-renyue-production-assembly-plan.md
git commit -m "记录仁跃生产装配本地实施与验证边界"
```

- [ ] **Step 5: 交付汇报**

向用户报告：本地提交列表、实际测试计数、未执行项；明确生产准入仍缺独立向量/重投/正式额度/远端验收，不申请推送（除非用户另行授权）。

---

## 自审记录

- 设计覆盖：§3.1→Task 1；§3.2→Task 1/2/3；§3.3 第1～4项→Task 2，第5～7项→Task 3，共享回调域名不全局拒启→Task 1 测试不检查该属性＋Task 4 受理期既有校验；§4.1 callbackPath→Task 4；§4.2→Task 5；§4.3 既有合同由 Task 6 回归覆盖；§5 停新单/在途分离为运维合同，无代码改动，Task 6 文档记录；§6 测试设计→各 Task；§7 完成判据→Task 6。
- 类型一致性：`Dependencies` 记录字段顺序在 Task 1 定义、Task 2 测试引用一致；`RenyueSupplierAdapter(SupplierEndpointPolicy)` 构造器在 Task 5 定义并同步两处夹具。
- 无占位符；所有命令含预期输出；提交均为中文本地提交。
