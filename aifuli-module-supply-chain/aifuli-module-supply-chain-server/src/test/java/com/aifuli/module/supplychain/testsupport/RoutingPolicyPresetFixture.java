package com.aifuli.module.supplychain.testsupport;

import org.springframework.jdbc.core.JdbcTemplate;
import com.aifuli.module.supplychain.routing.application.RoutingPolicyPublicationService;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 044 变更集预置的标准路由引导策略夹具。
 *
 * <p>Liquibase 变更集 044 在空库引导时预置 {@code STANDARD_PRODUCT_PRIMARY} 活动策略
 * （含受保护全局默认规则 GLOBAL_DEFAULT 的开放区间生效版本）。普通业务集成测试
 * 应读取这条真实已发布默认规则，在同策略下发布完整后继，不能停用后以普通草稿
 * 领取另一策略的默认身份。停用方法仅供明确验证缺失活动策略等配置异常的测试使用。
 *
 * <p>设计见 {@code docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#61-默认可信身份}。
 */
public final class RoutingPolicyPresetFixture {

    /** 044 预置引导策略编码，与变更集 SQL 保持一致。 */
    public static final String PRESET_POLICY_CODE = "STANDARD_PRODUCT_PRIMARY";

    private RoutingPolicyPresetFixture() {
    }

    /**
     * 独占测试库清理后继版本，但保留 Liquibase 044 的真实已发布默认身份。
     * 仅恢复种子时间线，不插入或伪造受保护规则。
     * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#61-默认可信身份。
     */
    public static void resetPresetTimeline(JdbcTemplate jdbc) {
        Long seedVersionId = jdbc.queryForObject("""
                SELECT v.id FROM sc_supplier_routing_policy_version v
                JOIN sc_supplier_routing_policy p ON p.id=v.policy_id
                WHERE p.policy_code=? AND v.version_no=1 AND v.status=10
                """, Long.class, PRESET_POLICY_CODE);
        jdbc.update("DELETE s FROM sc_std_routing_rule_scope s JOIN sc_std_routing_rule r ON r.id=s.rule_id WHERE r.policy_version_id<>?", seedVersionId);
        jdbc.update("DELETE c FROM sc_std_routing_candidate c JOIN sc_std_routing_rule r ON r.id=c.rule_id WHERE r.policy_version_id<>?", seedVersionId);
        jdbc.update("DELETE FROM sc_std_routing_rule WHERE policy_version_id<>?", seedVersionId);
        jdbc.update("DELETE FROM sc_supplier_routing_policy_version WHERE id<>?", seedVersionId);
        jdbc.update("DELETE FROM sc_supplier_routing_policy WHERE policy_code<>?", PRESET_POLICY_CODE);
        jdbc.update("UPDATE sc_supplier_routing_policy_version SET valid_to=NULL WHERE id=?", seedVersionId);
    }

    /** 从真实当前已发布前驱读取默认配置，不在测试中领取或重造保护身份。 */
    public static List<RoutingPolicyPublicationService.RuleDraft> withPublishedDefault(
            JdbcTemplate jdbc, List<RoutingPolicyPublicationService.RuleDraft> rules) {
        var result = new ArrayList<>(rules);
        result.add(jdbc.queryForObject("""
                SELECT r.rule_code,r.rule_name,r.route_mode,r.distributor_mode,r.project_mode,
                       r.product_type_mode,r.supplier_mode,r.product_mode,r.max_supply_price_cents,
                       r.strategy_priority_1,r.strategy_priority_2,r.strategy_priority_3,
                       r.rule_priority,r.status,r.protected_rule
                FROM sc_std_routing_rule r
                JOIN sc_supplier_routing_policy_version v ON v.id=r.policy_version_id
                JOIN sc_supplier_routing_policy p ON p.id=v.policy_id
                WHERE p.policy_code=? AND v.status=10 AND r.rule_code='GLOBAL_DEFAULT'
                ORDER BY v.valid_from DESC,v.id DESC LIMIT 1
                """, (rs, row) -> new RoutingPolicyPublicationService.RuleDraft(
                rs.getString("rule_code"), rs.getString("rule_name"), rs.getString("route_mode"), null,
                rs.getString("distributor_mode"), List.of(), rs.getString("project_mode"), List.of(),
                rs.getString("product_type_mode"), List.of(), rs.getString("supplier_mode"), List.of(),
                rs.getString("product_mode"), List.of(), (Long) rs.getObject("max_supply_price_cents"),
                rs.getString("strategy_priority_1"), rs.getString("strategy_priority_2"), rs.getString("strategy_priority_3"),
                rs.getInt("rule_priority"), rs.getShort("status"), rs.getBoolean("protected_rule"), List.of()),
                PRESET_POLICY_CODE));
        return List.copyOf(result);
    }

    /** 携带真实前驱默认发布完整后继，遵守同策略保护与版本乐观锁。 */
    public static RoutingPolicyPublicationService.SuccessorPublishResult publishSuccessor(
            JdbcTemplate jdbc, RoutingPolicyPublicationService publication,
            List<RoutingPolicyPublicationService.RuleDraft> rules, LocalDateTime effectiveAt) {
        return jdbc.queryForObject("""
                SELECT p.policy_name,v.id,v.version,v.stability_weight,v.price_weight,v.timeliness_weight
                FROM sc_supplier_routing_policy p JOIN sc_supplier_routing_policy_version v ON v.policy_id=p.id
                WHERE p.policy_code=? AND v.status=10 ORDER BY v.valid_from DESC,v.id DESC LIMIT 1
                """, (rs, row) -> publication.publishSuccessorStandardProductRules(
                new RoutingPolicyPublicationService.SuccessorPublishCommand(PRESET_POLICY_CODE,
                        rs.getString("policy_name"), 1L, "fixture", withPublishedDefault(jdbc, rules),
                        rs.getLong("id"), rs.getLong("version"), effectiveAt,
                        rs.getInt("stability_weight"), rs.getInt("price_weight"), rs.getInt("timeliness_weight"))),
                PRESET_POLICY_CODE);
    }

    /** 补齐独占库中范围校验需要的真实 BPD/PLT 身份；不修改已有条目的状态和定价。 */
    public static void includeInProjectCatalog(JdbcTemplate jdbc, List<String> projectCodes, List<String> skuCodes) {
        for (String projectCode : projectCodes) {
            for (String skuCode : skuCodes) {
                jdbc.update("""
                        INSERT INTO sc_buyer_product
                        (buyer_product_code,buyer_id,platform_sku_id,status,version,created_by,updated_by,created_at,updated_at)
                        SELECT CONCAT('BPD_RT_',p.buyer_id,'_',s.id),p.buyer_id,s.id,10,0,1,1,NOW(3),NOW(3)
                        FROM sc_buyer_project p JOIN sc_platform_sku s ON s.sku_code=?
                        WHERE p.project_code=? AND NOT EXISTS
                        (SELECT 1 FROM sc_buyer_product bp WHERE bp.buyer_id=p.buyer_id AND bp.platform_sku_id=s.id)
                        """, skuCode, projectCode);
                jdbc.update("""
                        INSERT INTO sc_project_listing
                        (listing_code,project_id,buyer_product_id,status,version,created_by,updated_by,created_at,updated_at)
                        SELECT CONCAT('PL_RT_',p.id,'_',bp.id),p.id,bp.id,10,0,1,1,NOW(3),NOW(3)
                        FROM sc_buyer_project p JOIN sc_buyer_product bp ON bp.buyer_id=p.buyer_id
                        JOIN sc_platform_sku s ON s.id=bp.platform_sku_id
                        WHERE p.project_code=? AND s.sku_code=? AND NOT EXISTS
                        (SELECT 1 FROM sc_project_listing pl WHERE pl.project_id=p.id AND pl.buyer_product_id=bp.id)
                        """, projectCode, skuCode);
            }
        }
    }

    /**
     * 停用预置引导策略：置 status=20（停用）、active_flag=NULL（满足
     * {@code ck_sc_routing_policy_active} 约束）。预置版本行保持已发布不动，
     * 停用后不再被活动策略查询选中。
     */
    public static void deactivatePresetPolicy(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.update(
                "UPDATE sc_supplier_routing_policy SET status = 20, active_flag = NULL "
                        + "WHERE policy_code = ?",
                PRESET_POLICY_CODE);
    }
}
