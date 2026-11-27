package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** 央视频专用信封，禁止退化为框架CommonResult。 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record YangshipinResponse<T>(int status, String message, T data) {
    public static final int SUCCESS = 200;
    public static <T> YangshipinResponse<T> success(T data) { return new YangshipinResponse<>(SUCCESS, "成功", data); }
    public static YangshipinResponse<Void> success() { return new YangshipinResponse<>(SUCCESS, "成功", null); }
    public static YangshipinResponse<Void> failure(int status, String message) { return new YangshipinResponse<>(status, message, null); }
}
