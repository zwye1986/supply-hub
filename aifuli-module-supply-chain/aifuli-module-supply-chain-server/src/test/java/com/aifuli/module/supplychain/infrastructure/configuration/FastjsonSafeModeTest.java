package com.aifuli.module.supplychain.infrastructure.configuration;

import com.alibaba.fastjson.parser.ParserConfig;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FastjsonSafeModeTest {

    @Test
    void applicationClasspathEnablesSafeMode() {
        assertThat(ParserConfig.getGlobalInstance().isSafeMode()).isTrue();
    }
}
