package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import org.junit.jupiter.api.Test;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SKU_NOT_SALEABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** SKU 唯一销售状态，父记录仅保留存在、归属与归档保护。 */
class ProductSellabilityServiceTest {

    private final PlatformSkuMapper skuMapper = mock(PlatformSkuMapper.class);
    private final PlatformSpuMapper spuMapper = mock(PlatformSpuMapper.class);
    private final ProductSellabilityService service = new ProductSellabilityService(skuMapper, spuMapper);

    @Test
    void skuOwnsSaleStateButArchivedMissingOrMismatchedParentStillBlocksSales() {
        PlatformSkuDO sku = PlatformSkuDO.builder().id(2L).spuId(1L)
                .status(CatalogEntityStatus.ACTIVE.getCode()).build();
        PlatformSpuDO spu = PlatformSpuDO.builder().id(1L).status(CatalogEntityStatus.ACTIVE.getCode()).build();
        when(skuMapper.selectByCode("SKU_A")).thenReturn(sku);
        when(spuMapper.selectById(1L)).thenReturn(spu);

        assertThat(service.requireSellableByCode("SKU_A").sku()).isSameAs(sku);

        spu.setStatus(CatalogEntityStatus.INACTIVE.getCode());
        assertThat(service.requireSellableByCode("SKU_A").sku()).isSameAs(sku);
        spu.setStatus(CatalogEntityStatus.DRAFT.getCode());
        assertThat(service.isSellable(sku, spu)).isTrue();
        spu.setStatus(CatalogEntityStatus.ARCHIVED.getCode());
        assertThatThrownBy(() -> service.requireSellableByCode("SKU_A"))
                .isInstanceOf(ServiceException.class)
                .extracting(ex -> ((ServiceException) ex).getCode()).isEqualTo(SKU_NOT_SALEABLE.getCode());
        assertThat(service.isSellable(sku, null)).isFalse();
        spu.setStatus(CatalogEntityStatus.ACTIVE.getCode());
        spu.setId(9L);
        assertThat(service.isSellable(sku, spu)).isFalse();
        spu.setId(1L);
        sku.setStatus(CatalogEntityStatus.INACTIVE.getCode());
        assertThat(service.isSellable(sku, spu)).isFalse();
    }
}
