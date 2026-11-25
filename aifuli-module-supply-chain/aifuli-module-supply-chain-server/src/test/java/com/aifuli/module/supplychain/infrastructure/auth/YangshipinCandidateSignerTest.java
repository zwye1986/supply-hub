package com.aifuli.module.supplychain.infrastructure.auth;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class YangshipinCandidateSignerTest {
    @Test
    void reproducesDocumentFormulaOnOriginalBytes() throws Exception {
        String secret = "test-secret";
        byte[] body = "{\"order_no\":\"001\"}\n".getBytes(StandardCharsets.UTF_8);
        String canonical = "a=2&z= ";
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(
                (secret + canonical + new String(body, StandardCharsets.UTF_8) + "1700000000")
                        .getBytes(StandardCharsets.UTF_8)));
        assertThat(YangshipinCandidateSigner.sign(secret, "z=+&a=2", body, 1700000000L)).isEqualTo(expected);
        assertThat(YangshipinCandidateSigner.matches(expected, expected)).isTrue();
        assertThat(YangshipinCandidateSigner.matches(expected, "0".repeat(32))).isFalse();
    }

    @Test
    void rejectsDuplicateQueryKeysInsteadOfGuessing() {
        assertThatThrownBy(() -> YangshipinCandidateSigner.canonicalQuery("a=1&a=2"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
