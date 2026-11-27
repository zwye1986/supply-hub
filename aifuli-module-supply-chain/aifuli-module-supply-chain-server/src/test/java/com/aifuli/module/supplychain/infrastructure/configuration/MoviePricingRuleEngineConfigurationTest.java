package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 验证供应链配置前缀及缺省装配，直接调用工厂即可核对实际编译行为。 */
class MoviePricingRuleEngineConfigurationTest {
    /** 只覆盖一个限制仍继承其余默认值，非法超时在装配时直接被拒绝。 */
    @Test
    void readsMoviePricingLimitsFromEnvironment() {
        var configuration = new MoviePricingRuleEngineConfiguration();
        var environment = new MockEnvironment();
        var rules = List.of(new PricingRule("TEST", 1, "true", "marketPrice", "1", Map.of()));
        assertDoesNotThrow(() -> configuration.moviePricingRuleEngine(environment).compileDraft(rules));
        environment.setProperty("supply-chain.movie.pricing.max-expression-length", "4");
        assertThrows(PricingRuleException.class, () -> configuration.moviePricingRuleEngine(environment).compileDraft(rules));
        environment.setProperty("supply-chain.movie.pricing.expression-timeout-ms", "0");
        assertThrows(IllegalArgumentException.class, () -> configuration.moviePricingRuleEngine(environment));
    }
}
