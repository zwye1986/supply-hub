/**
 * 电影 RPC 数据传输对象。金额使用人民币元 BigDecimal，不传播商城积分或供应商凭证。
 *
 * <p>MovieBrowseDTO 声明查询参数和展示字段，固定 ISO 时间合同，隐藏供应商成本与私有标识。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#2-对外-http-合同。</p>
 */
package com.aifuli.module.movie.api.dto;
