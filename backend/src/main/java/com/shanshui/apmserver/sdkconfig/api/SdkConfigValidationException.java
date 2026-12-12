package com.shanshui.apmserver.sdkconfig.api;

import java.util.List;

/**
 * SDK 远程配置参数校验异常，携带结构化的字段级错误列表。
 */
public class SdkConfigValidationException extends RuntimeException {

    /** 单个字段校验失败详情。 */
    public record FieldError(String field, String code, String message) {
    }

    /** 字段错误明细列表。 */
    private final List<FieldError> errors;

    /**
     * 构造 SDK 配置校验异常。
     *
     * @param message 顶层错误说明
     * @param errors 字段错误列表
     */
    public SdkConfigValidationException(String message, List<FieldError> errors) {
        super(message);
        this.errors = errors == null ? List.of() : List.copyOf(errors);
    }

    /**
     * 获取字段错误列表。
     *
     * @return 不可变字段错误列表
     */
    public List<FieldError> getErrors() {
        return errors;
    }
}
