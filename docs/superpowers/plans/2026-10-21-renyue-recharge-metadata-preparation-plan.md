# 仁跃直充元数据准备实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans逐项实施。当前无独立子代理工具，串行实现并逐文件自审，不声称独立审查。用户已确认详细设计并要求实施，不再重复选择执行方式。

**Goal:** 完成无生产注册的仁跃直充Metadata、封闭Schema及真实配置生命周期/HTTP兼容性验收。
**Architecture:** 新类只实现现有AdapterMetadata，不加组件/配置注册；三空对象Schema。复用验证/发布/解析三处映射钩子和凭据守卫，不改公共接口/Composite/数据库/生产开关。
**Tech Stack:** Java21、Maven离线、JUnit5、Spring、Testcontainers MySQL8.4、MockWebServer、ArchUnit。

设计：`docs/superpowers/specs/2026-10-21-renyue-recharge-metadata-preparation-design.md`（用户已确认）。使用既有Dev-1031隔离工作树，保留Timer及官方审阅文档原改动，不提交/推送。

## 文件职责

路径前缀M=`aifuli-module-supply-chain/aifuli-module-supply-chain-server`；J=`M/src/main/java/com/aifuli/module/supplychain`；T=`M/src/test/java/com/aifuli/module/supplychain`（下列相对路径均由此前缀解析）。

- 新增J/supplieradapter/metadata/RenyueRechargeV2Metadata.java：协议身份/能力/凭据/恢复声明、空对象/七行映射校验，无自动注册。
- 新增M/src/main/resources/supply-chain/adapter-schemas/renyue-recharge-v2-{connector,offer,extra}.schema.json：仅空对象。
- 新增T/supplieradapter/metadata/RenyueRechargeV2MetadataTest.java：人工固定七行期望、变异拒绝及Schema/画像。
- 新增T/supplieradapter/metadata/RenyueMetadataRegistrationContractTest.java：真实组件扫描无默认注册、显式注册/重复拒绝/唯一具体执行器。
- 新增T/border/fulfillment/RenyueMetadataIntegrationTest.java：沿用履约隔离库、公开配置命令/验证/发布/解析、真实绑定凭据及漂移注入。
- 扩展T/border/fulfillment/RenyueSingleStepIntegrationTest.java：独立场景重开测试容器装配真实Metadata、原HTTP/回调一次结算；原19项仍用原夹具不改合同。
- 更新设计状态、三家当前进度和docs/集成测试.md，真实证据只在忽略目录保存。

## Task 1：纯合同RED/GREEN

- [x] 写测试，期望精确能力/画像/CREDENTIAL_SET两键/RecoveryContract.initial(600)/RENYUE、三Schema实际加载、仅V1空对象，逐项拒绝非法类型/键/版本。
- [x] 写人工七行期望、重排仍合法/DAO审计字段不入协议元组，缺/多/重复/null/协议字段变异/非空错误表均拒绝。
- [x] 编译所需最小壳采用现有QNM委派（不加注解、无新行为），取得运行期断言失败；编译失败单列，不作RED。
- [x] 运行：`mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Dtest=RenyueRechargeV2MetadataTest -Dsurefire.failIfNoSpecifiedTests=false test`。日志`renyue-metadata-unit-red.log/.exit`。
- [x] 最小实现：
```java
@Override public void validateMappings(List<StatusMappingDefinitionDO> statuses, List<SupplierErrorCodeMapDO> errors) {
    var remaining = new java.util.HashSet<>(mappingTemplates().statusMappings());
    require(statuses != null && statuses.size() == remaining.size() && errors != null && errors.isEmpty());
    for (var row : statuses) {
        require(row != null && row.getTerminalFlag() != null && (row.getTerminalFlag() == 0 || row.getTerminalFlag() == 1));
        require(remaining.remove(new MappingTemplates.StatusMappingTemplate(row.getExternalStatus(), row.getExternalSubStatus(),
                row.getBusinessPhase(), row.getFactType(), row.getTerminalFlag() == 1)));
    }
    require(remaining.isEmpty());
}
```
其余方法严格返回设计§3/4的常量合同；空对象方法核version==1 && config!=null && isObject && isEmpty，固定中文错误，不含配置内容。三Schema使用受支持子集：
```json
{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","properties":{},"additionalProperties":false}
```
- [x] 同命令复跑GREEN；主架构31/华昇4/QNM5/新Metadata4共44项全通过（退出0）。RED新4项均断言失败/0错误；日志`renyue-metadata-unit-{red,green}.log/.exit`。

## Task 2：装配/发布验收

- [x] 注册合同测试用ClassPathBeanDefinitionScanner真实包扫描，以AssignableTypeFilter限制实例化Metadata，保留默认组件发现语义；扫描Bean定义不得包含仁跃，显式registerBean后Registry可查且目录一次、两份同type拒绝。单独扫描具体OperationExecutorPort（排除Composite）并断言匹配仁跃实现数为1。
- [x] 集成测试使用一次性MySQL配置夹具（参考既有华昇冻结配置夹具，不创建真实业务订单seed）；测试配置导入SupplierConfigurationCommandService/ConnectorValidationService/ConnectorValidationRecordService/ConnectorPublicationService及必要凭据提供者，不造生产配置。
- [x] 用公开createCredentialSet/createCredentialItem/createConnectorDraft/initializeMappings/validate/publish（以实际签名为准）走真实流程，空配置、完整七行、两键及CREDENTIAL_SET；不伪造VALIDATED。测试只用明确合成env材料，不请求远端。
- [x] 分别注入映射验证前篡改、验证后篡改、发布后漂移；断言拒绝且currentVersion/发布审计/Outbox不多。缺/额外ACTIVE凭据及版本漂移拒绝，禁止两种映射追加。
- [x] 定向verify：`-Dtest=RenyueRechargeV2MetadataTest,SupplyChainModuleArchitectureTest -Dit.test=RenyueMetadataRegistrationContractTest,RenyueMetadataIntegrationTest -Psupply-chain-integration -Dfailsafe.failIfNoSpecifiedTests=true`（其它参数同Task1）。已有守卫直接通过如实记补充验收，不伪称修复；夹具失败先定位。

## Task 3：真实Metadata HTTP兼容性

- [x] 在仁跃原集成类新增独立场景：用原隔离HTTP/合成密钥，按真实Metadata模板替换本场景测试库映射/能力并重开测试容器，不改变旧场景全局Registry；通过真实公开配置流程的验收另由Task2负责，HTTP兼容场景的种子调整明确标识。
- [x] 公开accept→Runner CREATE→原始form成功回调两次，核generation1/recoveryCount0/一次COMMIT1000/无RELEASE/外呼一次。
- [x] 定向运行`-Dit.test=RenyueSingleStepIntegrationTest#productionMetadata*`通过1项，退出0；随后同类全部场景纳入组合。7项配置集成及4项注册合同已定向通过；新增静态无生产依赖防线纳入最终组合。编译重载/错包、将VALIDATE审计误算PUBLISH、重开后丢失回调域名和1000分报价均单列夹具问题，不当作产品RED。

## Task 4：组合验证与交付

- [x] JDK21执行完整供应链单测/架构及下述集成/契约，所有实际类与新XML逐项核对并保全mtime窗口：
```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
 -Psupply-chain-integration \
 '-Dtest=com.aifuli.module.supplychain.**.*Test,!**.*IntegrationTest,!**.*ContractTest' \
 -Dsurefire.failIfNoSpecifiedTests=false \
 -Dit.test=RenyueMetadataIntegrationTest,RenyueMetadataRegistrationContractTest,SupplierConfigurationSchemaIntegrationTest,SupplierConfigurationQueryIntegrationTest,SupplierConfigurationAdminRestContractTest,RenyueSingleStepIntegrationTest,RenyueSupplierAdapterContractTest,SingleStepCallbackRestContractTest,SingleStepCallbackIntegrationTest,SingleStepRecoveryIntegrationTest,SingleStepFrozenConfigurationIntegrationTest,SingleStepCapacityIntegrationTest,MerchantQuotaIntegrationTest,HuashengFrozenConfigurationIntegrationTest \
 -Dfailsafe.failIfNoSpecifiedTests=true verify
```
- [x] 自审仅一个无注册生产类/三个资源，无新Bean/配置开关/共享迁移；git diff --check，现有未提交修改保留。
- [x] 更新设计/计划/三家进度/docs/集成测试.md：RED与夹具失败分别记录、最终计数/类/命令/退出码/报告，完整MySQL未跑/前端未变/无远端/生产新路径关闭/C-04仍PARTIAL。
- [x] 不Git提交，不推送，不部署；报告“本地元数据准备”，不得报告正式准入已完成。

最终证据（2026-10-23 14:28）：`renyue-metadata-regression.log/.exit`退出0、BUILD SUCCESS、26分59秒。253类2509项单测/架构、14类189项集成/契约（含仁跃20、新生命周期7/装配4），失败/错误/跳过均0；逐类核XML四计数及mtime窗口，267份保全至`renyue-metadata-reports/`。未累计定向44项或历史Timer轮次；独立评审工具不可用，逐文件自审已核无生产注册和资金语义不变。
