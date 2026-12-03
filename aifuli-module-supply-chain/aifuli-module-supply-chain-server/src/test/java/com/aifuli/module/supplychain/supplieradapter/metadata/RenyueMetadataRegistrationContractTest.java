package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.qnm.QnmHttpExecutor;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.type.filter.AssignableTypeFilter;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 默认组件发现与隔离显式注册合同；设计：docs/superpowers/specs/2026-10-21-renyue-recharge-metadata-preparation-design.md#51-纯逻辑与装配合同。 */
class RenyueMetadataRegistrationContractTest {
    private static final String ROOT = "com.aifuli.module.supplychain";

    @Test void defaultComponentDiscoveryDoesNotRegisterRenyueMetadata() {
        try (var context = metadataContext()) {
            context.refresh();
            var registry = registry(context);
            assertThat(registry.all()).extracting(AdapterMetadata::adapterType).doesNotContain(RenyueSupplierAdapter.TYPE);
            assertThatThrownBy(() -> registry.require(RenyueSupplierAdapter.TYPE)).isInstanceOf(IllegalArgumentException.class);
            assertThat(context.getBeansOfType(RenyueRechargeV2Metadata.class)).isEmpty();
            // 同时防止生产@Configuration/@Bean/@Import绕过本测试的窄组件实例化壳。
            var production = new com.tngtech.archunit.core.importer.ClassFileImporter()
                    .withImportOption(new com.tngtech.archunit.core.importer.ImportOption.DoNotIncludeTests()).importPackages(ROOT);
            com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses()
                    .that().doNotHaveFullyQualifiedName(RenyueRechargeV2Metadata.class.getName())
                    .and().doNotHaveFullyQualifiedName(RenyueProductionConfiguration.class.getName())
                    .and().doNotHaveFullyQualifiedName(RenyueProductionAssemblyCheck.class.getName())
                    .should().dependOnClassesThat().haveFullyQualifiedName(RenyueRechargeV2Metadata.class.getName()).check(production);
        }
    }
    @Test void testOnlyExplicitRegistrationAppearsExactlyOnce() {
        try (var context = metadataContext()) {
            context.registerBean("isolatedRenyue", RenyueRechargeV2Metadata.class); context.refresh();
            var registry = registry(context);
            assertThat(registry.require(RenyueSupplierAdapter.TYPE)).isSameAs(context.getBean("isolatedRenyue"));
            assertThat(registry.all().stream().filter(value -> value.adapterType().equals(RenyueSupplierAdapter.TYPE))).hasSize(1);
        }
    }
    @Test void duplicateExplicitMetadataIsRejectedByExistingRegistry() {
        assertThatThrownBy(() -> new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata(), new RenyueRechargeV2Metadata())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Duplicate adapter metadata");
    }
    @Test void discoveredConcreteExecutorsContainExactlyOneRenyueDelegate() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var scanner = new ClassPathBeanDefinitionScanner(context);
            var assignable = new AssignableTypeFilter(OperationExecutorPort.class);
            scanner.addExcludeFilter((reader, factory) -> !assignable.match(reader, factory)
                    || reader.getClassMetadata().getClassName().equals(CompositeOperationExecutor.class.getName()));
            scanner.scan(ROOT);
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(SupplierEndpointPolicy.class, () -> org.mockito.Mockito.mock(SupplierEndpointPolicy.class));
            context.registerBean(SupplierCallEvidenceService.class, () -> org.mockito.Mockito.mock(SupplierCallEvidenceService.class));
            context.registerBean(QnmHttpExecutor.class, () -> new QnmHttpExecutor()); context.refresh();
            var delegates = new ArrayList<>(context.getBeansOfType(OperationExecutorPort.class).values());
            assertThat(delegates.stream().filter(value -> value.supports(SzCardEquityV1Metadata.TYPE))).hasSize(1);
            assertThat(delegates.stream().filter(value -> value.supports(RenyueSupplierAdapter.TYPE)))
                    .singleElement().isInstanceOf(RenyueSupplierAdapter.class);
            assertThat(new CompositeOperationExecutor(delegates).supports(RenyueSupplierAdapter.TYPE)).isTrue();
        }
    }
    private static AnnotationConfigApplicationContext metadataContext() {
        var context = new AnnotationConfigApplicationContext();
        var scanner = new ClassPathBeanDefinitionScanner(context);
        var assignable = new AssignableTypeFilter(AdapterMetadata.class);
        scanner.addExcludeFilter((reader, factory) -> !assignable.match(reader, factory));
        scanner.scan(ROOT); return context;
    }
    private static AdapterMetadataRegistry registry(AnnotationConfigApplicationContext context) {
        return new AdapterMetadataRegistry(new ArrayList<>(context.getBeansOfType(AdapterMetadata.class).values()));
    }
}
