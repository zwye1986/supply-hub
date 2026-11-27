package com.aifuli.module.supplychain.border.fulfillment.application.singlestep;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;

/** 严格生成新单回调；设计：docs/superpowers/specs/2026-10-23-renyue-independent-callback-routing-design.md#3-地址生成合同。 */
class RenyueCallbackUrlTest {
    private static final String TEMPLATE = "/callbacks/suppliers/renyue/{connectorVersionId}";

    @Test void acceptsOnlyOriginAndTemplateOrMatchingCanonicalVersion() {
        for (String base : new String[]{"https://supplyhubtest.qihaofu.cn", "https://supplyhubtest.qihaofu.cn/",
                "https://callback.invalid:443", "https://CALLBACK.invalid:65535/", "https://127.0.0.1:1", "https://[::1]:8443"}) {
            String origin = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
            for (long id : new long[]{1, 123, Long.MAX_VALUE}) {
                String path = "/callbacks/suppliers/renyue/" + id;
                assertThat(RenyueCallbackUrl.generate(base, TEMPLATE, id)).isEqualTo(origin + path);
                assertThat(RenyueCallbackUrl.generate(base, path, id)).isEqualTo(origin + path);
            }
        }
    }

    @ParameterizedTest @ValueSource(strings = {"", "http://callback.invalid", "//callback.invalid", "https:callback.invalid",
            "https:///callback.invalid", "https://", "https://user@callback.invalid", "https://user:pass@callback.invalid",
            "https://callback.invalid?", "https://callback.invalid#", "https://callback.invalid/api", "https://callback.invalid//",
            " https://callback.invalid", "https://callback.invalid ", "https://callback.invalid\n", "https://callback.invalid\t",
            "https://call\\back.invalid", "https://回调.invalid", "https://bad_host.invalid", "https://callback.invalid:",
            "https://callback.invalid:0", "https://callback.invalid:65536", "https://callback.invalid:-1", "https://callback.invalid:port",
            "https://callback.invalid/%2f", "https://callback.invalid/api/renyue/recharge/callback"})
    void rejectsInvalidOriginsWithoutEchoingInput(String base) {
        assertThatThrownBy(() -> RenyueCallbackUrl.generate(base, TEMPLATE, 123L))
                .isInstanceOf(IllegalStateException.class).hasMessage("仁跃回调地址配置不符合契约");
    }

    @ParameterizedTest @ValueSource(strings = {"", "callbacks/suppliers/renyue/123", "/api/renyue/recharge/callback",
            "/callbacks/suppliers/renyue/124", "/callbacks/suppliers/renyue/0123", "/callbacks/suppliers/renyue/+123",
            "/callbacks/suppliers/renyue/123/", "/callbacks/suppliers/renyue/123/extra", "/callbacks/suppliers/renyue/123?x=1",
            "/callbacks/suppliers/renyue/123#x", "/callbacks/suppliers/renyue/%31%32%33", "/callbacks/suppliers/renyue/{connectorId}",
            "/callbacks/suppliers/other/123", "/callbacks/suppliers/renyue/../123", "/callbacks/suppliers/renyue/123\n"})
    void rejectsEveryOtherPath(String path) {
        assertThatThrownBy(() -> RenyueCallbackUrl.generate("https://callback.invalid", path, 123L))
                .isInstanceOf(IllegalStateException.class).hasMessage("仁跃回调地址配置不符合契约");
    }

    @Test void rejectsNullsAndNonpositiveVersions() {
        for (Long id : new Long[]{null, 0L, -1L}) {
            assertThatThrownBy(() -> RenyueCallbackUrl.generate("https://callback.invalid", TEMPLATE, id))
                    .isInstanceOf(IllegalStateException.class).hasMessage("仁跃回调地址配置不符合契约");
        }
        assertThatThrownBy(() -> RenyueCallbackUrl.generate(null, TEMPLATE, 123L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> RenyueCallbackUrl.generate("https://callback.invalid", null, 123L)).isInstanceOf(IllegalStateException.class);
    }
}
