package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.MovieLxV1Metadata;
import com.aifuli.module.supplychain.supplieradapter.metadata.StatusMappingDefinitionMapper;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierErrorCodeMapMapper;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierConfigurationQueryService;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.CredentialSetDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialItemMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSetMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSlotMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 原报错路径的真实查询服务与 HTTP 序列化回归；只替代数据库边界，不 mock 查询投影。
 * 设计见 docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#84-lx-配置适配器与管理契约2026-11-04。
 */
class MovieLxConfigurationAdminContractTest {

    /** 复现既有连接器与版本主键，版本是否缺凭据快照不应令非秘密详情查询失败。 */
    @Test
    void existingLxVersionReturnsSafeDetailDirectoryAndEmptyMappingContract() throws Exception {
        var connectors = mock(SupplierConnectorMapper.class);
        var versions = mock(SupplierConnectorVersionMapper.class);
        var sets = mock(CredentialSetMapper.class);
        var connector = SupplierConnectorDO.builder().id(3L).connectorNo("CON_MOVIE_LX_DEFAULT")
                .connectorCode("lx-default").adapterType(MovieLxV1Metadata.TYPE).currentVersionId(3L).build();
        when(connectors.selectByNo(connector.getConnectorNo())).thenReturn(connector);
        when(connectors.selectById(3L)).thenReturn(connector);
        when(versions.selectById(3L)).thenReturn(SupplierConnectorVersionDO.builder()
                .id(3L).connectorId(3L).versionNo(1).status((short) 10).credentialSetId(1L)
                .adapterConfigSchemaVersion(1).adapterConfigJson("{}")
                .baseUrl("https://api.yinglexing.com").protocolVersion("v1").build());
        when(sets.selectById(1L)).thenReturn(CredentialSetDO.builder().id(1L).setCode("LX_TEST").build());
        var service = new SupplierConfigurationQueryService(new AdapterMetadataRegistry(List.of(new MovieLxV1Metadata())),
                mock(SupplierMapper.class), connectors, versions, mock(SupplierConnectorCapabilityMapper.class),
                mock(StatusMappingDefinitionMapper.class), mock(SupplierErrorCodeMapMapper.class), sets,
                mock(CredentialItemMapper.class), mock(CredentialSlotMapper.class));
        var controller = new SupplierConfigurationAdminController(null, service, null, null, null, null);
        var json = new ObjectMapper();
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json)).build();
        // /admin-api 为应用统一前缀，standalone MockMvc 使用控制器内部映射路径。
        String detail = mvc.perform(get("/supply-chain/supplier-config/connectors/CON_MOVIE_LX_DEFAULT/versions/3"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var response = json.readTree(detail);
        assertThat(response.path("code").asInt()).isZero();
        assertThat(response.path("data").path("adapterType").asText()).isEqualTo(MovieLxV1Metadata.TYPE);
        assertThat(response.path("data").path("credentialBindingMode").asText()).isEqualTo("CREDENTIAL_SET");
        assertThat(response.path("data").path("credentialSetCode").asText()).isEqualTo("LX_TEST");
        assertThat(detail).doesNotContain("secretRef", "secretValue", "credentialItemSnapshot");
        var directory = json.readTree(mvc.perform(get("/supply-chain/supplier-config/adapter-types"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data").get(0);
        assertThat(directory.path("adapterType").asText()).isEqualTo(MovieLxV1Metadata.TYPE);
        assertThat(directory.path("capabilities").isEmpty()).isTrue();
        assertThat(directory.path("credentialKeys").get(0).asText()).isEqualTo(MovieLxV1Metadata.APP_SECRET);
        var mappings = service.getMappings(3L);
        assertThat(mappings.statusMappings()).isEmpty();
        assertThat(mappings.errorCodeMappings()).isEmpty();
        assertThat(mappings.statusAppendAllowed()).isFalse();
        assertThat(mappings.errorAppendAllowed()).isFalse();
        assertThat(mappings.mappingDescription()).contains("仅支持", "采集");
    }

    /** 空能力可提交到服务端判定；缺失能力字段仍属于非法请求。 */
    @Test
    void validationRequestAllowsExplicitEmptyCapabilitiesButRejectsMissingField() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var request = new SupplierConfigurationAdminController.ValidateConnectorReqVO();
            request.setConnectorVersionId(3L);
            request.setValidMinutes(5);
            request.setReason("验证 LX 采集账号配置");
            assertThat(factory.getValidator().validate(request)).extracting(value -> value.getPropertyPath().toString())
                    .containsExactly("capabilities");
            request.setCapabilities(Set.of());
            assertThat(factory.getValidator().validate(request)).isEmpty();
        }
    }
}
