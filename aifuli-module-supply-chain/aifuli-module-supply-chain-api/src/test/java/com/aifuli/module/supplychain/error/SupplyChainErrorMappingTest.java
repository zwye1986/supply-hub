package com.aifuli.module.supplychain.error;

import com.aifuli.framework.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Set;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.BRAND_LEGACY_API_DEPRECATED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.INSTORE_CREDENTIAL_REVOKED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.INSTORE_ENTRY_URL_UNAVAILABLE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.INSTORE_MEMBER_PROFILE_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.INSTORE_MEMBER_PROFILE_UNAVAILABLE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_WRITE_NOT_OPEN;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_OPENING_ALREADY_DONE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 稳定错误目录与 RetryDirective 映射单测。
 *
 * <p>详见 {@code docs/superpowers/specs/2026-08-07-supply-chain-phase1-detailed-design.md#17-测试与发版门禁}。</p>
 */
class SupplyChainErrorMappingTest {

    /** dev既有商品/分类错误码保持原值，额度新合同不得覆盖。
     * 设计：docs/superpowers/specs/2026-10-31-dev-merge-compatibility-design.md#5-自动合并后的错误码冲突。
     */
    @org.junit.jupiter.api.Test
    void merchantQuotaCodesDoNotShadowDevProductContracts() {
        assertErrorContract(SupplyChainErrorCodeConstants.MERCHANT_QUOTA_NOT_FOUND, 1_050_001_203,
                "商户额度不存在", RetryDirective.DO_NOT_RETRY);
        assertErrorContract(SupplyChainErrorCodeConstants.MERCHANT_QUOTA_VERSION_CONFLICT, 1_050_001_204,
                "商户额度已存在或版本已变化，请刷新后重新确认", RetryDirective.DO_NOT_RETRY);
        assertErrorContract(SupplyChainErrorCodeConstants.MERCHANT_QUOTA_PARAMETER_INVALID, 1_050_001_205,
                "商户额度管理参数不正确", RetryDirective.DO_NOT_RETRY);
    }

    @Test
    void productTypeDisableRejectionHasExplicitFrontendMessageAndConditionalRetry() {
        assertErrorContract(SupplyChainErrorCodeConstants.PRODUCT_TYPE_DISABLE_FORBIDDEN_HAS_PRODUCTS,
                1_050_001_186, "该商品类型下已存在平台商品，无法禁用。",
                RetryDirective.RETRY_SAME_KEY_AFTER_CONDITION_CHANGE);
    }

    @Test
    void externalSkuConflictHasFrontendBusinessCodeAndDoesNotRetry() {
        assertErrorContract(SupplyChainErrorCodeConstants.SUPPLIER_OFFER_EXTERNAL_SKU_CONFLICT, 1_050_001_183,
                "供应商商品编码「{}」已被{}占用，下架商品仍占用编码，请核对后修改。", RetryDirective.DO_NOT_RETRY);
    }

    @Test
    void supplierSalePriceRejectionHasStableCodeAndDoesNotRetry() throws Exception {
        ErrorCode code = java.util.Arrays.stream(SupplyChainErrorCodeConstants.class.getFields())
                .filter(field -> field.getName().equals("SUPPLIER_OFFER_SUGGESTED_SALE_PRICE_INVALID"))
                .map(field -> { try { return (ErrorCode) field.get(null); }
                    catch (IllegalAccessException ex) { throw new AssertionError(ex); } })
                .findFirst().orElse(null);
        assertThat(code).isNotNull();
        assertThat(code.getCode()).isEqualTo(1_050_001_178);
        assertThat(code.getMsg()).isEqualTo("折扣模式要求SKU销售建议价大于0，请先在商品中心配置");
        assertThat(SupplyChainErrorCodeConstants.retryDirective(code.getCode())).isEqualTo(RetryDirective.DO_NOT_RETRY);
    }

    @ParameterizedTest
    @CsvSource({
            "1050001001,DO_NOT_RETRY",
            "1050001002,DO_NOT_RETRY",
            "1050001003,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001005,DO_NOT_RETRY",
            "1050001006,DO_NOT_RETRY",
            "1050001007,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001010,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001011,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001012,QUERY_BY_BUSINESS_KEY",
            "1050001013,QUERY_BY_BUSINESS_KEY",
            "1050001014,QUERY_BY_BUSINESS_KEY",
            "1050001015,MANUAL",
            "1050001017,RETRY_SAME_KEY",
            "1050001020,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001021,DO_NOT_RETRY",
            "1050001023,DO_NOT_RETRY",
            "1050001024,QUERY_BY_BUSINESS_KEY",
            "1050001025,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001026,DO_NOT_RETRY",
            "1050001027,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001028,DO_NOT_RETRY",
            "1050001029,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001030,DO_NOT_RETRY",
            "1050001031,QUERY_BY_BUSINESS_KEY",
            "1050001032,QUERY_BY_BUSINESS_KEY",
            "1050001033,MANUAL",
            "1050001034,QUERY_BY_BUSINESS_KEY",
            "1050001035,QUERY_BY_BUSINESS_KEY",
            "1050001036,DO_NOT_RETRY",
            "1050001037,DO_NOT_RETRY",
            "1050001038,DO_NOT_RETRY",
            "1050001039,DO_NOT_RETRY",
            "1050001040,MANUAL",
            "1050001041,QUERY_BY_BUSINESS_KEY",
            "1050001042,MANUAL",
            "1050001043,DO_NOT_RETRY",
            "1050001044,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001045,RETRY_SAME_KEY",
            "1050001046,RETRY_SAME_KEY",
            "1050001047,DO_NOT_RETRY",
            "1050001048,DO_NOT_RETRY",
            "1050001049,DO_NOT_RETRY",
            "1050001050,DO_NOT_RETRY",
            "1050001051,DO_NOT_RETRY",
            "1050001052,DO_NOT_RETRY",
            "1050001053,DO_NOT_RETRY",
            "1050001054,DO_NOT_RETRY",
            "1050001055,DO_NOT_RETRY",
            "1050001056,DO_NOT_RETRY",
            "1050001057,DO_NOT_RETRY",
            "1050001058,DO_NOT_RETRY",
            "1050001059,DO_NOT_RETRY",
            "1050001060,DO_NOT_RETRY",
            "1050001061,DO_NOT_RETRY",
            "1050001062,DO_NOT_RETRY",
            "1050001063,DO_NOT_RETRY",
            "1050001064,DO_NOT_RETRY",
            "1050001065,DO_NOT_RETRY",
            "1050001066,DO_NOT_RETRY",
            "1050001067,DO_NOT_RETRY",
            "1050001068,DO_NOT_RETRY",
            "1050001069,DO_NOT_RETRY",
            "1050001070,DO_NOT_RETRY",
            "1050001071,DO_NOT_RETRY",
            "1050001072,DO_NOT_RETRY",
            "1050001073,DO_NOT_RETRY",
            "1050001074,DO_NOT_RETRY",
            "1050001075,DO_NOT_RETRY",
            "1050001076,DO_NOT_RETRY",
            "1050001107,DO_NOT_RETRY",
            "1050001108,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001109,DO_NOT_RETRY",
            "1050001110,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE",
            "1050001111,DO_NOT_RETRY",
            "1050001116,DO_NOT_RETRY",
            "1050001117,DO_NOT_RETRY",
            "1050001118,DO_NOT_RETRY",
            "1050001119,DO_NOT_RETRY",
            "1050001120,DO_NOT_RETRY",
            "1050001121,DO_NOT_RETRY",
            "1050001122,DO_NOT_RETRY",
            "1050001123,DO_NOT_RETRY",
            "1050001124,DO_NOT_RETRY",
            "1050001125,DO_NOT_RETRY",
            "1050001126,DO_NOT_RETRY",
            "1050001127,DO_NOT_RETRY",
            "1050001128,DO_NOT_RETRY",
            "1050001129,DO_NOT_RETRY",
            "1050001130,DO_NOT_RETRY",
            "1050001131,DO_NOT_RETRY",
            "1050001132,DO_NOT_RETRY",
            "1050001133,DO_NOT_RETRY",
            "1050001161,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE"
    })
    void mapsStableErrorCodesToRetryDirectives(int code, RetryDirective expected) {
        assertThat(SupplyChainErrorCodeConstants.retryDirective(code)).isEqualTo(expected);
    }

    @Test
    void enumNotOpenAliasesSupplierEnumNotOpen() {
        assertThat(SupplyChainErrorCodeConstants.ENUM_NOT_OPEN)
                .isSameAs(SupplyChainErrorCodeConstants.SUPPLIER_ENUM_NOT_OPEN);
        assertThat(SupplyChainErrorCodeConstants.ENUM_NOT_OPEN.getCode()).isEqualTo(1_050_001_052);
        assertThat(SupplyChainErrorCodeConstants.ENUM_NOT_OPEN.getMsg()).isEqualTo("未知枚举值");
    }

    @Test
    void unknownCodeDefaultsToDoNotRetry() {
        assertThat(SupplyChainErrorCodeConstants.retryDirective(9_999_999))
                .isEqualTo(RetryDirective.DO_NOT_RETRY);
    }

    @Test
    void preservesInstoreMemberEntryErrorContracts() {
        assertErrorContract(INSTORE_CREDENTIAL_REVOKED, 1_050_001_043,
                "到店购入口凭证已撤销", RetryDirective.DO_NOT_RETRY);
        assertErrorContract(INSTORE_MEMBER_PROFILE_INVALID, 1_050_001_044,
                "到店购会员资料无效", RetryDirective.RETRY_SAME_KEY_AFTER_CONDITION_CHANGE);
        assertErrorContract(INSTORE_MEMBER_PROFILE_UNAVAILABLE, 1_050_001_045,
                "到店购会员资料暂时不可用", RetryDirective.RETRY_SAME_KEY);
        assertErrorContract(INSTORE_ENTRY_URL_UNAVAILABLE, 1_050_001_046,
                "到店购入口地址暂时不可用", RetryDirective.RETRY_SAME_KEY);
        assertErrorContract(SUPPLIER_OPENING_ALREADY_DONE, 1_050_001_050,
                "供应商期初已入账，禁止再改余额字段", RetryDirective.DO_NOT_RETRY);
    }

    /**
     * 旧品牌创建接口终止写入后，调用方必须迁移到新接口，不能重试旧请求。
     * 设计见 {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#45-存量主数据接口治理m1masterdataadmincontroller}。
     */
    @Test
    void preservesBrandLegacyApiRetirementContract() {
        assertErrorContract(BRAND_LEGACY_API_DEPRECATED, 1_050_001_106,
                "品牌旧接口已废弃，请使用 POST /supply-chain/brands", RetryDirective.DO_NOT_RETRY);
    }

    /**
     * 写入口开放后，120 号错误码仅保留稳定目录语义，不再从写路径抛出。
     * 设计见 {@code docs/superpowers/specs/2026-09-21-routing-rule-admin-write-design.md#7-稳定错误码}。
     */
    @Test
    void preservesRoutingRuleWriteNotOpenRetirementMessage() {
        assertThat(ROUTING_RULE_WRITE_NOT_OPEN.getMsg())
                .isEqualTo("路由规则写入口已开放，本错误码不再使用");
    }

    @Test
    void preservesBuyerSelectionCatalogErrorContracts() {
        assertErrorContract(SupplyChainErrorCodeConstants.BUYER_CATALOG_CODE_CONFLICT, 1_050_001_171,
                "分销商品受理目录编码或归属冲突", RetryDirective.DO_NOT_RETRY);
        assertErrorContract(SupplyChainErrorCodeConstants.BUYER_CATALOG_AUTO_MANAGED, 1_050_001_172,
                "页面选品自动目录不接受手工商业价格发布", RetryDirective.DO_NOT_RETRY);
        assertErrorContract(SupplyChainErrorCodeConstants.BUYER_CATALOG_NOT_READY, 1_050_001_173,
                "自动受理目录尚未具备真实发布资格", RetryDirective.RETRY_SAME_KEY_AFTER_CONDITION_CHANGE);
        assertErrorContract(SupplyChainErrorCodeConstants.BUYER_CATALOG_RETIRED, 1_050_001_174,
                "受理目录已退役，不能恢复或重新创建", RetryDirective.DO_NOT_RETRY);
        assertErrorContract(SupplyChainErrorCodeConstants.BUYER_CATALOG_IDENTITY_RACE, 1_050_001_175,
                "受理目录身份竞争未收敛，请稍后重试", RetryDirective.RETRY_SAME_KEY);
        assertErrorContract(SupplyChainErrorCodeConstants.BUYER_CATALOG_REFRESH_FAILED, 1_050_001_176,
                "受理目录刷新失败，将由后台扫描自动重试", RetryDirective.RETRY_SAME_KEY);
    }

    @ParameterizedTest
    @CsvSource({
            "MOVIE_PRICING_BASE_FORMULA_NOT_FOUND,1050001195,项目电影商品尚未配置基础公式,DO_NOT_RETRY",
            "MOVIE_PRICING_EXECUTION_FAILED,1050001196,电影定价规则执行失败：{},DO_NOT_RETRY",
            "MOVIE_PRICING_UNAVAILABLE,1050001197,电影商品当前定价不可用：{},DO_NOT_RETRY",
            "MOVIE_PRICING_AREA_NOT_FOUND,1050001198,所选座位价格区在排期分区中不存在,DO_NOT_RETRY",
            "MOVIE_PRICING_TEMPLATE_NOT_FOUND,1050001199,电影定价模板不存在,DO_NOT_RETRY",
            "MOVIE_PRICING_SCOPE_INVALID,1050001200,电影定价模板归属或服务商品不匹配,DO_NOT_RETRY",
            "MOVIE_PRICING_VERSION_CONFLICT,1050001201,电影定价模板已变化，请刷新后重试,DO_NOT_RETRY",
            "MOVIE_PRICING_RULE_INVALID,1050001202,电影定价规则不合法：{},DO_NOT_RETRY",
            "MOVIE_PRICING_USE_TEMPLATE,1050001187,电影商品请使用电影定价模板，不支持标准商品定价或L2/L3调价,DO_NOT_RETRY",
            "MOVIE_PRICING_VERSION_INVALID,1050001188,电影模板版本缺失、未发布或内容不完整,DO_NOT_RETRY",
            "MOVIE_PRICING_PRODUCT_NOT_SELECTED,1050001189,采购商或项目尚未开通该电影服务商品,DO_NOT_RETRY",
            "MOVIE_PRICING_TYPE_CHANGE_BLOCKED,1050001190,商品已有供给或选品引用，不能在电影与非电影类型之间切换,RETRY_SAME_KEY_AFTER_CONDITION_CHANGE"
    })
    void moviePricingErrorsHaveExplicitRetryContracts(String fieldName, int expectedCode, String expectedMessage,
                                                       RetryDirective expectedDirective) throws Exception {
        ErrorCode code = (ErrorCode) SupplyChainErrorCodeConstants.class.getField(fieldName).get(null);
        assertErrorContract(code, expectedCode, expectedMessage, expectedDirective);
        assertThat(SupplyChainErrorCodeConstants.RETRY_DIRECTIVES)
                .containsEntry(expectedCode, expectedDirective);
    }

    @Test
    void nonDeprecatedNonAliasErrorCodesAreUniqueAndDoNotCollideWithMoviePricing() throws Exception {
        java.util.Map<Integer, String> codeOwners = new java.util.HashMap<>();
        for (Field field : SupplyChainErrorCodeConstants.class.getFields()) {
            if (!ErrorCode.class.equals(field.getType())) {
                continue;
            }
            if (field.isAnnotationPresent(Deprecated.class) || "ENUM_NOT_OPEN".equals(field.getName())) {
                continue;
            }
            ErrorCode errorCode = (ErrorCode) field.get(null);
            String previous = codeOwners.putIfAbsent(errorCode.getCode(), field.getName());
            assertThat(previous)
                    .withFailMessage("错误码 %s 同时被 %s 与 %s 占用", errorCode.getCode(), previous, field.getName())
                    .isNull();
        }
        assertThat(SupplyChainErrorCodeConstants.retryDirective(
                SupplyChainErrorCodeConstants.PRODUCT_TYPE_DISABLE_FORBIDDEN_HAS_PRODUCTS.getCode()))
                .isEqualTo(RetryDirective.RETRY_SAME_KEY_AFTER_CONDITION_CHANGE);
        assertThat(SupplyChainErrorCodeConstants.retryDirective(
                SupplyChainErrorCodeConstants.MOVIE_PRICING_RULE_INVALID.getCode()))
                .isEqualTo(RetryDirective.DO_NOT_RETRY);
    }

    @Test
    void everyDeclaredErrorCodeHasRetryDirective() throws Exception {
        Set<Integer> declared = new HashSet<>();
        for (Field field : SupplyChainErrorCodeConstants.class.getFields()) {
            if (ErrorCode.class.equals(field.getType())) {
                ErrorCode errorCode = (ErrorCode) field.get(null);
                declared.add(errorCode.getCode());
                assertThat(SupplyChainErrorCodeConstants.RETRY_DIRECTIVES)
                        .containsKey(errorCode.getCode());
            }
        }
        assertThat(declared).hasSameSizeAs(SupplyChainErrorCodeConstants.RETRY_DIRECTIVES.keySet());
        assertThat(declared).containsExactlyInAnyOrderElementsOf(
                SupplyChainErrorCodeConstants.RETRY_DIRECTIVES.keySet());
    }

    private static void assertErrorContract(ErrorCode errorCode, int expectedCode, String expectedMessage,
                                            RetryDirective expectedDirective) {
        assertThat(errorCode.getCode()).isEqualTo(expectedCode);
        assertThat(errorCode.getMsg()).isEqualTo(expectedMessage);
        assertThat(SupplyChainErrorCodeConstants.retryDirective(errorCode.getCode()))
                .isEqualTo(expectedDirective);
    }
}
