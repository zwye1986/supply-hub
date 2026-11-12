/**
 * 电影只读供给 RPC 的服务端实现，普通接入应用由中台先完成项目 HMAC 认证。
 *
 * <p>MovieBrowseApiImpl 提供八项查询，独立服务令牌由电影安全链校验。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#5-内部-rpc-与安全。</p>
 */
package com.aifuli.module.movie.api;
