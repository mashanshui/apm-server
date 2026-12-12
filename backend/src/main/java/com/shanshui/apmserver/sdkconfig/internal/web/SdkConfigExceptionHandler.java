package com.shanshui.apmserver.sdkconfig.internal.web;

import com.shanshui.apmserver.platform.api.ApiErrorResponse;
import com.shanshui.apmserver.sdkconfig.api.SdkConfigValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/**
 * SDK 远程配置模块专用异常处理器，将字段校验错误映射为标准 400 响应。
 */
@RestControllerAdvice(basePackageClasses = {AppSdkConfigController.class, ClientSdkConfigController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SdkConfigExceptionHandler {

    /** 异常处理器日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(SdkConfigExceptionHandler.class);

    /**
     * 处理 SDK 配置参数校验异常。
     *
     * @param ex 校验异常
     * @return HTTP 400 标准错误响应
     */
    @ExceptionHandler(SdkConfigValidationException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(SdkConfigValidationException ex) {
        log.warn("返回 SDK 配置参数校验失败响应：errorCount={}", ex.getErrors().size());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiErrorResponse("INVALID_SDK_CONFIG", ex.getMessage(), false, null, ex.getErrors(), Instant.now()));
    }
}
