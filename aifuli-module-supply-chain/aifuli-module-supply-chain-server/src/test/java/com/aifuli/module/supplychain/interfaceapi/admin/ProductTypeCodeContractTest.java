package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.module.supplychain.infrastructure.identity.ScopedBusinessCodeService;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductTypeAdminService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProductTypeDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductTypeMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 真实控制器及应用服务的编码 HTTP 契约：缺省短号、兼容手填、历史长编号读写。
 * 数据库占号与并发由独占 MySQL 集成测试验证。
 * 设计见 {@code docs/superpowers/specs/2026-10-25-product-type-short-code-design.md#3-接口与前端}。
 */
class ProductTypeCodeContractTest {
    private final ProductTypeMapper types = mock(ProductTypeMapper.class);
    private final ScopedBusinessCodeService codes = mock(ScopedBusinessCodeService.class);
    private final SupplyChainDatabaseClock clock = mock(SupplyChainDatabaseClock.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(clock.now()).thenReturn(LocalDateTime.of(2026, 10, 25, 12, 0));
        var service = new ProductTypeAdminService(types, mock(PlatformSpuMapper.class), mock(PlatformSkuMapper.class),
                codes, clock);
        mvc = MockMvcBuilders.standaloneSetup(new ProductTypeAdminController(service)).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"typeCode\":null", ",\"typeCode\":\"\"", ",\"typeCode\":\"  \""})
    void absentNullOrBlankCodeReturnsSixCharacterString(String codeField) throws Exception {
        when(codes.allocateRoot(ScopedBusinessCodeService.Kind.PT, null, null))
                .thenReturn(new ScopedBusinessCodeService.Allocation("PT_001", 1));
        mvc.perform(post("/supply-chain/product-types").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"typeName\":\"新类型\",\"iconUrl\":\"https://example.com/icon.png\"" + codeField + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value("PT_001"));
        var inserted = ArgumentCaptor.forClass(ProductTypeDO.class);
        verify(types).insert(inserted.capture());
        assertThat(inserted.getValue().getTypeCode()).isEqualTo("PT_001");
    }

    @Test
    void manuallySpecifiedCodeRetainsExistingNormalizationContract() throws Exception {
        mvc.perform(post("/supply-chain/product-types").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"typeCode":" legacy_type ","typeName":"兼容类型","iconUrl":"https://example.com/icon.png"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value("LEGACY_TYPE"));
        verifyNoInteractions(codes);
    }

    @Test
    void historicalLongCodeRemainsTheIdentityForDetailAndEdit() throws Exception {
        String oldCode = "PT_01JAAAAAAAAAAAAAAAAAAAAAAA";
        ProductTypeDO oldType = ProductTypeDO.builder().id(1L).typeCode(oldCode).typeName("旧类型")
                .status(CatalogEntityStatus.ACTIVE.getCode()).version(0L).build();
        when(types.selectByCode(oldCode)).thenReturn(oldType);
        when(types.selectByCodeForUpdate(oldCode)).thenReturn(oldType);
        when(types.updateById(any(ProductTypeDO.class))).thenReturn(1);
        mvc.perform(get("/supply-chain/product-types/{code}", oldCode))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.typeCode").value(oldCode));
        mvc.perform(put("/supply-chain/product-types/{code}", oldCode).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"typeName\":\"旧类型新名称\",\"iconUrl\":\"https://example.com/new.png\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        var updated = ArgumentCaptor.forClass(ProductTypeDO.class);
        verify(types).updateById(updated.capture());
        assertThat(updated.getValue().getTypeCode()).isEqualTo(oldCode);
        assertThat(updated.getValue().getTypeName()).isEqualTo("旧类型新名称");
        verifyNoInteractions(codes);
    }
}
