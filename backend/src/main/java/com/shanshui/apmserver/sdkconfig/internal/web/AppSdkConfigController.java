package com.shanshui.apmserver.sdkconfig.internal.web;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.identity.api.AppRoleDeniedException;
import com.shanshui.apmserver.sdkconfig.internal.application.AppSdkConfigService;
import com.shanshui.apmserver.sdkconfig.internal.domain.AppSdkConfigView;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkRemoteConfigPayload;
import com.shanshui.apmserver.sdkconfig.api.SdkConfigValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Web 控制台使用的应用级 SDK 远程配置管理接口。
 */
@RestController
@RequestMapping("/api/v1/apps/{appId}/sdk-config")
public class AppSdkConfigController {

    /** 控制器日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(AppSdkConfigController.class);

    /** 仅用于本接口的严格反序列化器，避免影响其他 API 的 JSON 兼容策略。 */
    private static final ObjectMapper STRICT_REQUEST_MAPPER = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    /** 应用权限控制器。 */
    private final AppAccessControl accessControl;
    /** SDK 配置服务。 */
    private final AppSdkConfigService configService;

    /**
     * 构造管理端配置控制器。
     *
     * @param accessControl 应用访问权限服务
     * @param configService SDK 配置业务服务
     */
    public AppSdkConfigController(AppAccessControl accessControl, AppSdkConfigService configService) {
        this.accessControl = accessControl;
        this.configService = configService;
    }

    /**
     * 读取指定应用的 SDK 远程配置视图。
     *
     * @param appId 应用标识
     * @param authentication 当前登录认证信息
     * @return 配置视图（含当前用户是否可编辑）
     */
    @GetMapping
    public AppSdkConfigView get(@PathVariable UUID appId, Authentication authentication) {
        accessControl.requireView(appId, authentication);
        boolean canEdit = hasEditPermission(appId, authentication);
        log.info("控制台请求读取应用 SDK 配置：appId={}，canEdit={}", appId, canEdit);
        return configService.getForConsole(appId, canEdit);
    }

    /**
     * 保存并发布指定应用的 SDK 远程配置。
     *
     * @param appId 应用标识
     * @param payload 待保存配置载荷
     * @param authentication 当前登录认证信息
     * @return 更新后的配置视图
     */
    @PutMapping
    public AppSdkConfigView update(
            @PathVariable UUID appId,
            @RequestBody JsonNode payload,
            Authentication authentication
    ) {
        accessControl.requireEdit(appId, authentication);
        UUID operatorId = accessControl.requireUserId(authentication);
        log.info("控制台请求更新应用 SDK 配置：appId={}，operatorId={}", appId, operatorId);
        return configService.update(appId, operatorId, parseStrictPayload(payload));
    }

    /**
     * 在保留原始 JSON 类型后解析配置，禁止字符串与小数被静默转换。
     *
     * @param payload 请求中的原始 JSON 对象
     * @return 强类型配置
     */
    private SdkRemoteConfigPayload parseStrictPayload(JsonNode payload) {
        try {
            return STRICT_REQUEST_MAPPER.treeToValue(payload, SdkRemoteConfigPayload.class);
        } catch (JacksonException ex) {
            // 提取字段路径用于前端定位错误，不记录可能含有敏感信息的请求内容。
            String field = ex.getPath().stream()
                    .map(JacksonException.Reference::getPropertyName)
                    .filter(Objects::nonNull)
                    .collect(Collectors.joining("."));
            if (field.isBlank()) {
                field = "config";
            }
            log.warn("SDK 配置请求 JSON 类型或字段无效：field={}", field);
            throw new SdkConfigValidationException("SDK 配置参数校验失败", List.of(
                    new SdkConfigValidationException.FieldError(field, "INVALID_TYPE", field + " 的类型或字段不合法")
            ));
        }
    }

    /**
     * 恢复指定应用 SDK 配置为默认态。
     *
     * @param appId 应用标识
     * @param authentication 当前登录认证信息
     * @return 恢复默认后的配置视图
     */
    @DeleteMapping
    public AppSdkConfigView reset(@PathVariable UUID appId, Authentication authentication) {
        accessControl.requireEdit(appId, authentication);
        UUID operatorId = accessControl.requireUserId(authentication);
        log.info("控制台请求恢复应用 SDK 默认配置：appId={}，operatorId={}", appId, operatorId);
        return configService.resetToDefault(appId, operatorId);
    }

    /** 检查当前用户是否具备应用编辑权限，用于前端切换只读/可编辑视图。 */
    private boolean hasEditPermission(UUID appId, Authentication authentication) {
        try {
            accessControl.requireEdit(appId, authentication);
            return true;
        } catch (AppRoleDeniedException ignored) {
            return false;
        }
    }
}
