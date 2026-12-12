package com.shanshui.apmserver.sdkconfig.internal.web;

import com.shanshui.apmserver.identity.api.AppKeyAuthentication;
import com.shanshui.apmserver.identity.api.AuthenticatedApp;
import com.shanshui.apmserver.identity.api.PackageNameMismatchException;
import com.shanshui.apmserver.sdkconfig.internal.application.AppSdkConfigService;
import com.shanshui.apmserver.sdkconfig.internal.domain.ClientSdkConfigResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 面向 Android SDK 的远程配置只读拉取接口。
 */
@RestController
@RequestMapping("/ingest/v1")
public class ClientSdkConfigController {

    /** 控制器日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(ClientSdkConfigController.class);

    /** App Key 认证服务。 */
    private final AppKeyAuthentication authenticator;
    /** SDK 配置业务服务。 */
    private final AppSdkConfigService configService;

    /**
     * 构造客户端配置拉取控制器。
     *
     * @param authenticator App Key 认证服务
     * @param configService SDK 配置服务
     */
    public ClientSdkConfigController(
            AppKeyAuthentication authenticator,
            AppSdkConfigService configService
    ) {
        this.authenticator = authenticator;
        this.configService = configService;
    }

    /**
     * 校验 App Key 与包名后返回最新配置，支持 ETag / If-None-Match 304 协商。
     *
     * @param appKey 请求头 X-App-Key
     * @param packageName 请求头 X-Package-Name
     * @param ifNoneMatch 请求头 If-None-Match
     * @return 200 配置载荷或 304 Not Modified
     */
    @GetMapping("/sdk-config")
    public ResponseEntity<ClientSdkConfigResponse> fetch(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Package-Name", required = false) String packageName,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        AuthenticatedApp app = authenticator.authenticate(appKey);
        if (packageName == null || !app.packageName().equals(packageName.trim())) {
            log.warn("客户端拉取 SDK 配置包名不匹配：appId={}", app.appId());
            throw new PackageNameMismatchException();
        }
        ClientSdkConfigResponse response = configService.getForClient(app.appId());
        String etag = formatEtag(response.version());
        if (matchesIfNoneMatch(ifNoneMatch, etag, response.version())) {
            log.info("客户端拉取 SDK 配置命中 304：appId={}，version={}", app.appId(), response.version());
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .cacheControl(CacheControl.noCache())
                    .eTag(etag)
                    .build();
        }
        log.info("客户端拉取 SDK 配置返回 200：appId={}，version={}，customized={}",
                app.appId(), response.version(), response.customized());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .eTag(etag)
                .body(response);
    }

    /** 生成标准双引号包裹的 ETag 值。 */
    private String formatEtag(long version) {
        return "\"" + version + "\"";
    }

    /** 判断 If-None-Match 是否匹配当前版本（支持逗号分隔多值、强弱 ETag 及裸数字）。 */
    private boolean matchesIfNoneMatch(String header, String currentEtag, long currentVersion) {
        if (header == null || header.isBlank()) {
            return false;
        }
        String rawVersion = Long.toString(currentVersion);
        for (String candidate : header.split(",")) {
            String trimmed = candidate.trim();
            if ("*".equals(trimmed)
                    || currentEtag.equals(trimmed)
                    || ("W/" + currentEtag).equals(trimmed)
                    || rawVersion.equals(trimmed)) {
                return true;
            }
        }
        return false;
    }
}
