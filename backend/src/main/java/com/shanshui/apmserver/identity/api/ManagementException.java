package com.shanshui.apmserver.identity.api;

/** 仅暴露固定的管理失败原因，不携带请求数据。 */
public class ManagementException extends RuntimeException {
    /** 管理接口业务错误。 */
    public enum Reason {
        USER_EMAIL_CONFLICT, USER_NOT_FOUND, SELF_DISABLE_NOT_ALLOWED,
        USER_DISABLED, APP_MEMBER_CONFLICT, APP_MEMBER_NOT_FOUND,
        SELF_MEMBER_OPERATION_NOT_ALLOWED, LAST_ACTIVE_OWNER_REQUIRED
    }

    /** 公开错误标识。 */
    public final Reason reason;

    /** 保留稳定的错误码和提示。 */
    public ManagementException(Reason reason) {
        super(switch (reason) {
            case USER_EMAIL_CONFLICT -> "该邮箱已注册";
            case USER_NOT_FOUND -> "用户不存在";
            case SELF_DISABLE_NOT_ALLOWED -> "不能停用自己";
            case USER_DISABLED -> "账号已停用";
            case APP_MEMBER_CONFLICT -> "用户已是应用成员";
            case APP_MEMBER_NOT_FOUND -> "应用成员不存在";
            case SELF_MEMBER_OPERATION_NOT_ALLOWED -> "不能修改自己的角色或移除自己";
            case LAST_ACTIVE_OWNER_REQUIRED -> "必须保留至少一名活跃的应用所有者";
        });
        this.reason = reason;
    }
}
