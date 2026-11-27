package com.aifuli.module.movie.api;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.framework.common.pojo.CommonResult;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.ArrayList;
import java.util.List;

import static com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR;

/**
 * 电影浏览 HTTP 的唯一异常终结边界，内部配置及供应商异常消息不进入对外响应。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#5-内部-rpc-与安全
 */
@RestControllerAdvice(assignableTypes = MovieBrowseApiImpl.class)
public class MovieBrowseExceptionHandler {
    /** 不记录正文、内部账号、供应商密钥或原始第三方异常消息。 */
    private static final Logger LOG = LoggerFactory.getLogger(MovieBrowseExceptionHandler.class);

    /** 预期的参数/不可见主数据拒绝只记录单行 WARN，不打印异常堆栈。 */
    @ExceptionHandler(ServiceException.class)
    public CommonResult<?> businessFailure(ServiceException failure) {
        LOG.warn("[movieBrowse][电影供给查询被拒绝] code={}", failure.getCode());
        return CommonResult.error(failure.getCode(), failure.getMessage());
    }

    /** 字段和 JSON 错误统一返回稳定参数错误，禁止将非法原文拼到响应。 */
    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class,
            HttpMessageNotReadableException.class})
    public CommonResult<?> invalidRequest(Exception failure) {
        LOG.warn("[movieBrowse][电影供给查询参数无效] errorType={}", failure.getClass().getSimpleName());
        return CommonResult.error(BAD_REQUEST);
    }

    /**
     * 系统故障保留有界的安全因果链类型及栈位置，不把配置 RPC 响应或 SQL 参数打入日志。
     * 延续电影任务的安全异常渲染边界，原异常由本入口终结而非逐层输出。
     */
    @ExceptionHandler(Exception.class)
    public CommonResult<?> systemFailure(Exception failure) {
        List<String> causes = new ArrayList<>();
        Throwable current = failure;
        while (current != null && causes.size() < 10) {
            String location = current.getStackTrace().length == 0 ? "unknown" : current.getStackTrace()[0].toString();
            causes.add(current.getClass().getName() + "@" + location);
            current = current.getCause();
        }
        LOG.error("[movieBrowse][电影供给查询失败] causes={}", causes);
        return CommonResult.error(INTERNAL_SERVER_ERROR);
    }
}
