package com.aifuli.module.supplychain.infrastructure.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** BC-01 封闭刷新载荷；设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#31-封闭载荷和幂等身份。 */
class CatalogRefreshMessageTest {
    private static final String PRICING = """
            {"buyerProductCode":"BPD_TEST","sourceType":"BUYER_PRICING","sourceIdentity":"12",
             "sourceVersion":2,"cause":"PRICING_CHANGED","operatorId":1}
            """;

    @Test
    void acceptsRealPricingIdentityAndIntegerVersion() {
        assertThatCode(() -> CatalogRefreshMessage.parse(PRICING)).doesNotThrowAnyException();
        var message = CatalogRefreshMessage.parse(PRICING);
        assertThat(message.buyerProductCode()).isEqualTo("BPD_TEST");
        assertThat(message.sourceIdentity()).isEqualTo("12");
        assertThat(message.sourceVersion()).isEqualTo(2);
        assertThat(message.operatorId()).isEqualTo(1L);
        assertThat(message.aggregateType()).isEqualTo("BUYER_PRICING_VERSION");
    }

    @Test
    void fieldOrderAndWhitespaceDoNotChangeBusinessProjection() {
        var other = CatalogRefreshMessage.parse("""
                {"operatorId":1,"cause":"PRICING_CHANGED","sourceVersion":2,
                 "sourceIdentity":"12","sourceType":"BUYER_PRICING","buyerProductCode":"BPD_TEST"}
                """);
        assertThat(other.canonicalBytes()).isEqualTo(CatalogRefreshMessage.parse(PRICING).canonicalBytes());
    }

    @Test
    void allSixFieldsBelongToComparisonAndCanonicalBytesHaveNoMutableAlias() {
        var original = CatalogRefreshMessage.parse(PRICING);
        for (String modified : new String[] {PRICING.replace("BPD_TEST", "BPD_OTHER"),
                PRICING.replace("\"12\"", "\"13\""), PRICING.replace("\"sourceVersion\":2", "\"sourceVersion\":3"),
                PRICING.replace("\"operatorId\":1", "\"operatorId\":null")}) {
            assertThat(CatalogRefreshMessage.parse(modified).canonicalBytes()).isNotEqualTo(original.canonicalBytes());
        }
        byte[] bytes = original.canonicalBytes();
        bytes[0] = 0;
        assertThat(original.canonicalBytes()[0]).isEqualTo((byte) '{');
    }

    @Test
    void supportsProductStateAndFreshManagementRequestWithoutInventingOperator() {
        var product = CatalogRefreshMessage.parse("""
                {"buyerProductCode":"BPD_TEST","sourceType":"BUYER_PRODUCT","sourceIdentity":"BPD_TEST",
                 "sourceVersion":0,"cause":"SELECTION_CHANGED","operatorId":null}
                """);
        assertThat(product.aggregateType()).isEqualTo("BUYER_PRODUCT");
        assertThat(product.operatorId()).isNull();
        var request = CatalogRefreshMessage.parse("""
                {"buyerProductCode":"BPD_TEST","sourceType":"REFRESH_REQUEST","sourceIdentity":"REQ_TEST",
                 "sourceVersion":0,"cause":"MANAGEMENT_RECALCULATE","operatorId":null}
                """);
        assertThat(request.aggregateType()).isEqualTo("BUYER_CATALOG_REFRESH_REQUEST");
    }

    @Test
    void validatesRegisteredEnvelopeAndRejectsEveryOtherCombination() {
        var message = CatalogRefreshMessage.parse(PRICING);
        message.validateEnvelope("BUYER_PRICING_VERSION", "12", 2L, CatalogRefreshMessage.EVENT_TYPE,
                "LOCAL", CatalogRefreshMessage.TARGET, 1, CatalogRefreshMessage.PROTOCOL);
        assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "13", 2L,
                CatalogRefreshMessage.EVENT_TYPE, "LOCAL", CatalogRefreshMessage.TARGET, 1,
                CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRODUCT", "12", 2L,
                CatalogRefreshMessage.EVENT_TYPE, "LOCAL", CatalogRefreshMessage.TARGET, 1,
                CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "12", 3L,
                CatalogRefreshMessage.EVENT_TYPE, "LOCAL", CatalogRefreshMessage.TARGET, 1,
                CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        for (int version : new int[] {0, 2}) {
            assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "12", 2L,
                    CatalogRefreshMessage.EVENT_TYPE, "LOCAL", CatalogRefreshMessage.TARGET, version,
                    CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        }
        for (String target : new String[] {"other", "BUYER-SELECTION-CATALOG-REFRESH"}) {
            assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "12", 2L,
                    CatalogRefreshMessage.EVENT_TYPE, "LOCAL", target, 1,
                    CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "12", 2L,
                "OTHER", "LOCAL", CatalogRefreshMessage.TARGET, 1,
                CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "12", 2L,
                CatalogRefreshMessage.EVENT_TYPE, "HTTP", CatalogRefreshMessage.TARGET, 1,
                CatalogRefreshMessage.PROTOCOL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> message.validateEnvelope("BUYER_PRICING_VERSION", "12", 2L,
                CatalogRefreshMessage.EVENT_TYPE, "LOCAL", CatalogRefreshMessage.TARGET, 1,
                "LEGACY_JSON_V1")).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "-1", "0", "2.0", "2e0", "\"2\"", "true", "9223372036854775808"})
    void rejectsInvalidPricingVersionToken(String value) {
        assertThatThrownBy(() -> CatalogRefreshMessage.parse(PRICING.replace("\"sourceVersion\":2", "\"sourceVersion\":" + value)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.0", "1e0", "\"1\"", "true", "9223372036854775808"})
    void rejectsInvalidOperatorToken(String value) {
        assertThatThrownBy(() -> CatalogRefreshMessage.parse(PRICING.replace("\"operatorId\":1", "\"operatorId\":" + value)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "\"012\"", "\"0\"", "\"-1\"", "\"+12\"", "\"12 \"", "12", "null", "\"9223372036854775808\""})
    void rejectsNonCanonicalPricingPrimaryKey(String value) {
        assertThatThrownBy(() -> CatalogRefreshMessage.parse(PRICING.replace("\"sourceIdentity\":\"12\"", "\"sourceIdentity\":" + value)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsUnknownMissingDuplicateFieldsAndTrailingJson() {
        for (String malformed : new String[] {PRICING.replace("\"operatorId\":1", "\"operatorId\":1,\"price\":100"),
                PRICING.replace(",\"operatorId\":1", ""),
                PRICING.replace("\"operatorId\":1", "\"operatorId\":1,\"operatorId\":2"), PRICING + "{}", "[]", "null"}) {
            assertThatThrownBy(() -> CatalogRefreshMessage.parse(malformed)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsUnknownOrInconsistentSourceAndCause() {
        for (String malformed : new String[] {PRICING.replace("BUYER_PRICING", "other"),
                PRICING.replace("PRICING_CHANGED", "SELECTION_CHANGED"), PRICING.replace("BUYER_PRICING", "BUYER_PRODUCT"),
                PRICING.replace("\"BUYER_PRICING\"", "null"), PRICING.replace("\"PRICING_CHANGED\"", "null")}) {
            assertThatThrownBy(() -> CatalogRefreshMessage.parse(malformed)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsBlankOversizedAndUnpairedUnicodeCode() {
        for (String code : new String[] {"", " ", "x".repeat(33), "\\ud800"}) {
            assertThatThrownBy(() -> CatalogRefreshMessage.parse(PRICING.replace("BPD_TEST", code)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(CatalogRefreshMessage.parse(PRICING.replace("BPD_TEST", "😀".repeat(32))).buyerProductCode())
                .isEqualTo("😀".repeat(32));
    }

    @Test
    void preservesCauseWhenExistingJsonBudgetRejectsInput() {
        assertThatThrownBy(() -> CatalogRefreshMessage.parse(" ".repeat(1048577) + PRICING))
                .isInstanceOf(IllegalArgumentException.class).hasCauseInstanceOf(RuntimeException.class);
    }
}
