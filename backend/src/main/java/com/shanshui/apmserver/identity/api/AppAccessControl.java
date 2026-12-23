package com.shanshui.apmserver.identity.api;

import org.springframework.security.core.Authentication;

import java.util.UUID;

/** 为其他业务模块提供统一的应用查看权限检查。 */
public interface AppAccessControl {

    void requireView(UUID appId, Authentication authentication);

    /** 要求当前用户具备应用 Owner 或 Admin 写权限。 */
    void requireEdit(UUID appId, Authentication authentication);

    /** 返回当前已认证用户标识，供跨模块审计记录使用。 */
    UUID requireUserId(Authentication authentication);

    /** 要求 Owner、Admin 或 Developer 创建单事件分析，Viewer 只读。 */
    void requireAnalysis(java.util.UUID appId, Authentication authentication);

    /** 要求应用内具备问题处理权限。 */
    void requireIssueManage(UUID appId, Authentication authentication);
}
