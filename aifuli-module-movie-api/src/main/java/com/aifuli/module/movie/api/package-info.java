/**
 * 电影领域 RPC 契约。消费者必须显式注册实际使用的 Feign 接口；本包不包含服务实现。
 *
 * <p>MovieBrowseApi 提供城市、影片、影院及场次八项只读查询。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#5-内部-rpc-与安全。</p>
 */
package com.aifuli.module.movie.api;
