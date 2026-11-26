package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.common.enums.UserTypeEnum;
import com.aifuli.framework.security.core.LoginUser;
import com.aifuli.framework.security.core.util.SecurityFrameworkUtils;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentCaseAdminService;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 设计 §6.4、§8：真实方法授权代理，ADMIN 身份和核实/动账权限独立。 */
class FulfillmentCaseAdminContractTest {
    AnnotationConfigApplicationContext context;
    FulfillmentCaseAdminController controller;
    FulfillmentCaseAdminService service;
    Permissions permissions;
    MockHttpServletResponse response;
    @BeforeEach void setup() {
        context = new AnnotationConfigApplicationContext(Config.class);
        controller = context.getBean(FulfillmentCaseAdminController.class);
        service = context.getBean(FulfillmentCaseAdminService.class);
        permissions = context.getBean(Permissions.class);
        response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), response));
    }
    @AfterEach void stop() {
        SecurityContextHolder.clearContext(); RequestContextHolder.resetRequestAttributes(); context.close();
    }
    void login(UserTypeEnum type) {
        var user = new LoginUser(); user.setId(7L); user.setUserType(type.getValue());
        SecurityFrameworkUtils.setLoginUser(user, new MockHttpServletRequest());
    }
    @Test void deniedPermissionCannotReadOrWrite() {
        login(UserTypeEnum.ADMIN);
        assertThatThrownBy(() -> controller.getCase("case")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }
    @Test void memberWithPermissionStillCannotUseInternalCaseCommands() {
        login(UserTypeEnum.MEMBER); permissions.allowed = true;
        assertThatThrownBy(() -> controller.getCase("case")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }
    @Test void authenticatedAdminUsesServerActorAndNoStore() {
        login(UserTypeEnum.ADMIN); permissions.allowed = true;
        controller.submitVerify("case", new FulfillmentCaseAdminController.VerifySubmitRequest("action", 2L, 3L, "reason"));
        verify(service).submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand("case", "action", 2L, 3L, "reason", 7L));
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }
    @Test void queryPermissionCannotSubmitOriginalOrderVerification() {
        login(UserTypeEnum.ADMIN);
        permissions.specific = java.util.Set.of("supply-chain:fulfillment-case:query");
        assertThatThrownBy(() -> controller.submitVerify("case",
                new FulfillmentCaseAdminController.VerifySubmitRequest("action", 2L, 3L, "核对退款")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }
    @Test void cardshopActionResponseKeepsFlatExactStringsAndUnknownAmounts() {
        login(UserTypeEnum.ADMIN); permissions.specific = java.util.Set.of("supply-chain:fulfillment-case:query");
        var status = new com.aifuli.module.supplychain.border.fulfillment.application.cardshop.CardshopCaseService.SupplierStatus(
                "FAILED_FINAL", "REFUND_PENDING", "10300", null, "9007199254740993", null, false, "PAY-1", null);
        var action = new FulfillmentCaseAdminService.CaseActionView("action", "VERIFY_ORIGIN", "SUCCEEDED",
                null, "FAILED_FINAL", null, null, 2L, 3L, "退款未到账", null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, status);
        when(service.getAction("case", "action")).thenReturn(action);
        var body = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()
                .valueToTree(controller.getAction("case", "action")).path("data");
        assertThat(body.path("chargedAmountFen").isTextual()).isTrue();
        assertThat(body.path("chargedAmountFen").textValue()).isEqualTo("10300");
        assertThat(body.path("supplierObservedVersion").textValue()).isEqualTo("9007199254740993");
        assertThat(body.path("refundedAmountFen").isNull()).isTrue();
        assertThat(body.path("canVerifyOriginalOrder").booleanValue()).isFalse();
        assertThat(body.has("cardshop")).isFalse();
        assertThat(body.has("cardSecret")).isFalse();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }
    @Test void retryTakeHasIndependentPermissionAndRequiredReason() throws Exception {
        var method = java.util.Arrays.stream(FulfillmentCaseAdminController.class.getDeclaredMethods())
                .filter(candidate -> java.util.Arrays.stream(candidate.getAnnotationsByType(org.springframework.web.bind.annotation.PostMapping.class))
                        .anyMatch(mapping -> java.util.Arrays.asList(mapping.value()).contains("/{caseNo}/retry-take")))
                .findFirst();
        assertThat(method).as("受控原单取卡必须有独立HTTP入口").isPresent();
        assertThat(method.orElseThrow().getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class).value())
                .contains("supply-chain:fulfillment-case:retry-take");
        var reason = java.util.Arrays.stream(method.orElseThrow().getParameterTypes()[1].getRecordComponents())
                .filter(component -> component.getName().equals("reason")).findFirst().orElseThrow();
        assertThat(reason.getAccessor().getDeclaringClass().getDeclaredField("reason")
                .getAnnotation(jakarta.validation.constraints.NotBlank.class)).isNotNull();
    }
    @Test void queryVerifyAndFailurePermissionsCannotAuthorizeTake() {
        login(UserTypeEnum.ADMIN);
        for (String permission : java.util.List.of("supply-chain:fulfillment-case:query", "supply-chain:fulfillment-case:verify",
                "supply-chain:fulfillment-case:confirm-failure")) {
            permissions.specific = java.util.Set.of(permission);
            assertThatThrownBy(() -> controller.retryTake("case", new FulfillmentCaseAdminController.RetryTakeRequest(
                    "take", "verify", 2L, 3L, "恢复原单取卡"))).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(service);
    }
    @Test void takePermissionRequiresAdminAndUsesAuthenticatedActor() {
        permissions.specific = java.util.Set.of("supply-chain:fulfillment-case:retry-take");
        var request = new FulfillmentCaseAdminController.RetryTakeRequest("take", "verify", 2L, 3L, "恢复原单取卡");
        login(UserTypeEnum.MEMBER);
        assertThatThrownBy(() -> controller.retryTake("case", request)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
        login(UserTypeEnum.ADMIN);
        controller.retryTake("case", request);
        verify(service).retryTake(new FulfillmentCaseAdminService.RetryTakeCommand("case", "take", "verify", 2L, 3L, "恢复原单取卡", 7L));
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }
    @Test void adminPermissionCanSubmitTake() {
        login(UserTypeEnum.ADMIN); permissions.specific = java.util.Set.of("supply-chain:admin");
        controller.retryTake("case", new FulfillmentCaseAdminController.RetryTakeRequest("take", "verify", 2L, 3L, "恢复原单取卡"));
        verify(service).retryTake(any());
    }
    @Test void takeRequestRejectsMissingEvidenceReasonAndVersions() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var violations = factory.getValidator().validate(new FulfillmentCaseAdminController.RetryTakeRequest("", "", null, null, " "));
            assertThat(violations).extracting(violation -> violation.getPropertyPath().toString())
                    .containsExactlyInAnyOrder("actionNo", "verifyActionNo", "expectedCaseVersion", "expectedGeneration", "reason");
        }
    }

    @Test void offlineCommandsDoNotRequireVerificationAndHaveIndependentPermissions() {
        login(UserTypeEnum.ADMIN);
        var failure = new FulfillmentCaseAdminController.ManualFailureRequest("failure", 2L, 3L, "线下已核实");
        var same = new FulfillmentCaseAdminController.RefulfillRequest("same", 2L, 3L, "重新采购",
                FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER);
        var reroute = new FulfillmentCaseAdminController.RefulfillRequest("route", 2L, 3L, "按当前规则采购",
                FulfillmentCaseAdminService.RefulfillMode.REROUTE);
        permissions.specific = java.util.Set.of("supply-chain:fulfillment-case:manual-failure");
        controller.manualFailure("case", failure);
        assertThatThrownBy(() -> controller.refulfill("case", same)).isInstanceOf(AccessDeniedException.class);
        permissions.specific = java.util.Set.of("supply-chain:fulfillment-case:refulfill-same-supplier");
        controller.refulfill("case", same);
        assertThatThrownBy(() -> controller.refulfill("case", reroute)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.manualFailure("case", failure)).isInstanceOf(AccessDeniedException.class);
        permissions.specific = java.util.Set.of("supply-chain:fulfillment-case:refulfill-reroute");
        controller.refulfill("case", reroute);
        assertThatThrownBy(() -> controller.refulfill("case", same)).isInstanceOf(AccessDeniedException.class);
        verify(service).manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand("case", "failure", 2L, 3L, "线下已核实", 7L));
        verify(service).refulfill(new FulfillmentCaseAdminService.RefulfillCommand("case", "same", 2L, 3L, "重新采购", 7L,
                FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER));
        verify(service).refulfill(new FulfillmentCaseAdminService.RefulfillCommand("case", "route", 2L, 3L, "按当前规则采购", 7L,
                FulfillmentCaseAdminService.RefulfillMode.REROUTE));
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(failure)).isEmpty();
            assertThat(factory.getValidator().validate(same)).isEmpty();
            assertThat(factory.getValidator().validate(new FulfillmentCaseAdminController.ManualFailureRequest("", -1L, null, " ")))
                    .extracting(v -> v.getPropertyPath().toString())
                    .containsExactlyInAnyOrder("actionNo", "expectedCaseVersion", "expectedGeneration", "reason");
        }
    }

    @Test void memberCannotIssueOfflineCommandsEvenWithPermissions() {
        login(UserTypeEnum.MEMBER); permissions.allowed = true;
        assertThatThrownBy(() -> controller.manualFailure("case",
                new FulfillmentCaseAdminController.ManualFailureRequest("failure", 2L, 3L, "线下已核实")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.refulfill("case", new FulfillmentCaseAdminController.RefulfillRequest("same", 2L, 3L, "重新采购",
                FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER))).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(service);
    }
    public static class Permissions {
        boolean allowed;
        java.util.Set<String> specific = java.util.Set.of();
        public boolean hasAnyPermissions(String... permissions) {
            return allowed || java.util.Arrays.stream(permissions).anyMatch(specific::contains);
        }
    }
    @Configuration(proxyBeanMethods = false) @EnableMethodSecurity
    static class Config {
        @Bean FulfillmentCaseAdminService service() { return mock(FulfillmentCaseAdminService.class); }
        @Bean FulfillmentCaseAdminController controller(FulfillmentCaseAdminService service) { return new FulfillmentCaseAdminController(service); }
        @Bean(name = "ss") Permissions permissions() { return new Permissions(); }
    }
}
