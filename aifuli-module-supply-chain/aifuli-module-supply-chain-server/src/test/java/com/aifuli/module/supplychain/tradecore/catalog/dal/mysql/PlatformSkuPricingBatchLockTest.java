package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingDO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 电影跳过通用价格身份，标准SKU仍按主键升序锁定；见电影定价设计§7。 */
class PlatformSkuPricingBatchLockTest {
    /** 混合批次只能为标准SKU建立或锁定根，不能将电影转换为UNPRICED身份。 */
    @Test
    void mixedBatchSkipsMovieAndKeepsStandardLockOrder() {
        var mapper = mock(PlatformSkuPricingMapper.class);
        when(mapper.selectProductTypeBySkuId(1L)).thenReturn("EQUITY_PRODUCT");
        when(mapper.selectProductTypeBySkuId(2L)).thenReturn("DINING");
        when(mapper.selectProductTypeBySkuId(3L)).thenReturn("MOVIE");
        when(mapper.selectBySkuIdForUpdate(1L)).thenReturn(PlatformSkuPricingDO.builder().platformSkuId(1L).build());
        when(mapper.selectBySkuIdForUpdate(2L)).thenReturn(PlatformSkuPricingDO.builder().platformSkuId(2L).build());
        var roots = PlatformSkuPricingBatchLock.lockOrCreateByIds(mapper, List.of(3L, 2L, 1L, 3L), LocalDateTime.now());
        assertThat(roots.keySet()).containsExactlyInAnyOrder(1L, 2L);
        var order = inOrder(mapper);
        order.verify(mapper).selectBySkuIdForUpdate(1L);
        order.verify(mapper).selectBySkuIdForUpdate(2L);
        verify(mapper, never()).selectBySkuIdForUpdate(3L);
        verify(mapper, never()).insert(any(PlatformSkuPricingDO.class));
    }

    /** 缺失类型必须明确失败，不能将损坏身份当电影跳过或默认为标准商品创建。 */
    @Test
    void missingSkuProductTypeFailsBeforeCreatingRoot() {
        var mapper = mock(PlatformSkuPricingMapper.class);
        assertThatThrownBy(() -> PlatformSkuPricingBatchLock.lockOrCreateByIds(mapper, List.of(1L), LocalDateTime.now()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("product type is missing");
        verify(mapper, never()).selectBySkuIdForUpdate(any());
        verify(mapper, never()).insert(any(PlatformSkuPricingDO.class));
    }
}
