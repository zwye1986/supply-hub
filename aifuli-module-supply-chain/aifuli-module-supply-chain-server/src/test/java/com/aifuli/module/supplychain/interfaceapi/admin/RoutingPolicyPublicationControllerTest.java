package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.security.core.util.SecurityFrameworkUtils;
import com.aifuli.module.supplychain.routing.application.RoutingPolicyPublicationService;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.prepost.PreAuthorize;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

/** 独立草稿的SKU与显式权重接线，保护身份由Publication可信前驱核验而非VO授予。 */
class RoutingPolicyPublicationControllerTest {

    @Test
    void forwardsCompleteSkuSelectionAndExplicitWeightsWithoutInventingCandidates() {
        var service = mock(RoutingPolicyPublicationService.class);
        var controller = new RoutingPolicyAdminController(service);
        var request = request();
        try (var security = mockStatic(SecurityFrameworkUtils.class)) {
            security.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(7L);
            controller.createDraft(request);
        }
        var command = ArgumentCaptor.forClass(RoutingPolicyPublicationService.CreateDraftCommand.class);
        verify(service).createDraft(command.capture());
        assertThat(command.getValue().operatorId()).isEqualTo(7L);
        assertThat(command.getValue().stabilityWeight()).isEqualTo(60);
        assertThat(command.getValue().rules().getFirst().productMode()).isEqualTo("SPECIFIED");
        assertThat(command.getValue().rules().getFirst().skuCodes()).containsExactly("SKU_A", "SKU_B");
        assertThat(command.getValue().rules().getFirst().candidates()).isEmpty();
    }

    @Test
    void validationRequiresAllWeightsButAllowsEmptyDynamicCandidates() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var request = request();
            assertThat(validator.validate(request)).isEmpty();
            request.getWeights().setPrice(null);
            assertThat(validator.validate(request)).anySatisfy(violation ->
                    assertThat(violation.getPropertyPath().toString()).isEqualTo("weights.price"));
            request.setWeights(null);
            assertThat(validator.validate(request)).anySatisfy(violation ->
                    assertThat(violation.getPropertyPath().toString()).isEqualTo("weights"));
        }
    }

    @Test
    void bothHttpMappingsDeclareAdminPermissionExplicitly() throws Exception {
        assertThat(RoutingPolicyAdminController.class.getMethod("createDraft",
                RoutingPolicyAdminController.CreateDraftReqVO.class).getAnnotation(PreAuthorize.class).value())
                .isEqualTo(SupplyChainAdminPermissions.ADMIN_EXPRESSION);
        assertThat(RoutingPolicyAdminController.class.getMethod("publish", Long.class,
                RoutingPolicyAdminController.PublishReqVO.class).getAnnotation(PreAuthorize.class).value())
                .isEqualTo(SupplyChainAdminPermissions.ADMIN_EXPRESSION);
    }

    private static RoutingPolicyAdminController.CreateDraftReqVO request() {
        var request = new RoutingPolicyAdminController.CreateDraftReqVO();
        request.setPolicyCode("STANDARD_PRODUCT_PRIMARY");
        request.setPolicyName("标准商品供给路由");
        request.setVersionName("独立草稿");
        request.setValidFrom(LocalDateTime.of(2026, 11, 10, 10, 0));
        var weights = new RoutingPolicyAdminController.WeightReqVO();
        weights.setStability(60);
        weights.setPrice(20);
        weights.setTimeliness(20);
        request.setWeights(weights);
        var rule = new RoutingPolicyAdminController.RuleReqVO();
        rule.setRuleCode("RR_TEST");
        rule.setRuleName("普通规则");
        rule.setRouteMode("AUTO");
        rule.setDistributorMode("ALL");
        rule.setProjectMode("ALL");
        rule.setProductTypeMode("ALL");
        rule.setSupplierMode("ALL");
        rule.setProductMode("SPECIFIED");
        rule.setSkuCodes(List.of("SKU_A", "SKU_B"));
        rule.setStrategyPriority1("STABLE");
        rule.setStrategyPriority2("PRICE");
        rule.setStrategyPriority3("COMPOSITE");
        rule.setStatus((short) 10);
        rule.setCandidates(List.of());
        request.setRules(List.of(rule));
        return request;
    }
}
