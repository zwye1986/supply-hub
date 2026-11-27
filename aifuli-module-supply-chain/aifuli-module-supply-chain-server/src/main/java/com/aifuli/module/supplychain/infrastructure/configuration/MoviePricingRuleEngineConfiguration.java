package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingEngineLimits;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleEngine;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingScene;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 仅在供应链进程装配电影规则引擎，纯计算包内不读取 Spring 配置。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.5。
 */
@Configuration(proxyBeanMethods = false)
public class MoviePricingRuleEngineConfiguration {
    private static final String PREFIX = "supply-chain.movie.pricing.";

    /** 逐项读取执行限制，未配置的键使用统一默认值。 */
    @Bean
    public PricingRuleEngine moviePricingRuleEngine(Environment environment) {
        var defaults = PricingEngineLimits.DEFAULT;
        var limits = new PricingEngineLimits(
                environment.getProperty(PREFIX + "expression-timeout-ms", Integer.class, defaults.expressionTimeoutMs()),
                environment.getProperty(PREFIX + "max-expression-length", Integer.class, defaults.maxExpressionLength()),
                environment.getProperty(PREFIX + "max-ast-depth", Integer.class, defaults.maxAstDepth()),
                environment.getProperty(PREFIX + "max-rules-per-version", Integer.class, defaults.maxRulesPerVersion()),
                environment.getProperty(PREFIX + "compiled-cache-max-size", Integer.class, defaults.compiledCacheMaxSize()));
        return new PricingRuleEngine(PricingScene.MOVIE, limits);
    }
}
