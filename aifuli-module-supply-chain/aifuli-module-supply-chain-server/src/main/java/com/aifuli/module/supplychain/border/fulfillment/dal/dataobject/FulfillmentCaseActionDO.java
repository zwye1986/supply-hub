package com.aifuli.module.supplychain.border.fulfillment.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 履约异常 Case 人工核实、失败关单、原单取卡及重新采购的命令与证据审计，对应 {@code sc_fulfillment_case_action}。
 *
 * <p>职责：保存人工核实原单、失败关单与原单取卡命令的 actionNo 幂等、请求指纹、真实操作人、
 * 预期与实际代次、执行状态、受保护核实证据与完成摘要；同一 Case 同时只允许一个活动意图
 * （数据库唯一约束 uk_sc_case_action_active）。
 *
 * <p>原单取卡设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#143-前向迁移审计及验收。
 * <p>线下处置设计：docs/superpowers/specs/2026-11-13-manual-failure-and-refulfillment-design.md#7-审计复用现有表不依赖日志文件保留期。
 * <p>设计：docs/superpowers/specs/2026-10-13-huasheng-error-classification-and-failure-closure-design.md#62-核实不是恢复购买、#63-失败确认的证据与幂等。
 */
@TableName("sc_fulfillment_case_action")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FulfillmentCaseActionDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 命令稳定审计编号，运营提交并用于幂等重放。 */
    private String actionNo;
    private String caseNo;
    private Long caseId;
    private Long bOrderId;
    private String operationNo;
    /** 命令类型：VERIFY_ORIGIN核实原单，CONFIRM_FAILURE证据式失败关单，RETRY_TAKE原单取卡，OFFLINE_CONFIRM_FAILURE线下确认失败，REFULFILL_SAME_SUPPLIER原供应商重采，REFULFILL_REROUTE重路由采购。 */
    private String commandType;
    /** 活动意图标记：1 受理或执行中，NULL 已终结；同一 Case 同时只允许一个活动意图。 */
    private Boolean activeIntentFlag;
    private byte[] requestFingerprint;
    /** 提交命令的真实管理端操作人用户ID，取自登录态不可由客户端传入。 */
    private Long actorId;
    /** 运营提交命令的处理原因原文，旧命令未留存时为NULL。 */
    private String requestReason;
    /** 失败确认或原单取卡引用的核实命令编号，仅CONFIRM_FAILURE与RETRY_TAKE使用。 */
    private String verifyActionNo;
    private Long expectedCaseVersion;
    private Long expectedGeneration;
    private Long actualCaseVersion;
    private Long actualGeneration;
    /** 执行状态：RECEIVED/STARTED/SUCCEEDED/FAILED/UNKNOWN。 */
    private String executionStatus;
    /** 查询已开始标记：1 已开始外呼；Timer 重投或进程恢复见此标记后不得再次外呼。 */
    private Boolean queryStartedFlag;
    /** 取卡已开始标记：1已认领原单取卡；Timer重投不得再次外呼，旧行NULL。 */
    private Boolean takeStartedFlag;
    /** 命令执行租约截止时间；到期无完整结果则终结为UNKNOWN，Asia/Shanghai。 */
    private LocalDateTime leaseUntil;
    /** 受保护命令结果证据的显式schema版本。 */
    private Integer evidenceSchemaVersion;
    /** 受保护命令结果证据的密钥版本。 */
    private String evidenceKeyVersion;
    /** 受保护命令结果证据密文，按命令类型区分AAD并绑定actionNo、caseNo、operationNo、连接器与供给版本、generation。 */
    private byte[] evidenceCiphertext;
    /** 核实结论稳定原因码，如 HUASHENG_NOT_CREATED、HUASHENG_SUPPLIER_CANCELLED。 */
    private String verifyConclusion;
    /** 核实观察到的供应商原始主状态，脱敏保真。 */
    private String externalSupplierStatus;
    /** 本命令累计的未建单有效查询次数。 */
    private Integer validNotCreatedCount;
    /** 核实结果可用于失败确认或原单取卡的截止时间，Asia/Shanghai。 */
    private LocalDateTime freshUntil;
    private String completionSummary;
    /** 本次重新采购创建的目标尝试主键；人工失败为空。 */
    private Long targetBOrderId;
    /** 目标履约操作号；人工失败为空。 */
    private String targetOperationNo;
    /** 重路由产生的轮次主键；固定供应商为空。 */
    private Long targetRoutingRoundId;
    /** 处置结论来源：新人工命令为OFFLINE；旧命令不回填。 */
    private String resolutionSource;
    /** 本地处置快照schema版本，首版为1。 */
    private Integer resolutionSnapshotSchemaVersion;
    /** 脱敏的身份、前后状态及资金快照，金额为整数分。 */
    private String resolutionSnapshotJson;
    /** 人工命令本地完成时间，Asia/Shanghai。 */
    private LocalDateTime completedAt;
    /** 命令受理时间，Asia/Shanghai。 */
    private LocalDateTime createdAt;
    /** 命令最后更新时间，Asia/Shanghai。 */
    private LocalDateTime updatedAt;
    @Version
    private Long version;
}
