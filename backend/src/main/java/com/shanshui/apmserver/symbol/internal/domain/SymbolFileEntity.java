package com.shanshui.apmserver.symbol.internal.domain;

import com.shanshui.apmserver.symbol.api.SymbolFileMetadata;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 应用构建当前生效的 mapping 元数据。 */
@Entity
@Table(name = "app_symbol_file")
public class SymbolFileEntity {

    /** 网页用户手动上传来源标识。 */
    public static final String UPLOAD_SOURCE_WEB = "WEB";
    /** 构建插件自动上传来源标识。 */
    public static final String UPLOAD_SOURCE_BUILD_PLUGIN = "BUILD_PLUGIN";

    /** 符号表记录标识。 */
    @Id
    @Column(name = "symbol_id", nullable = false)
    private UUID symbolId;
    /** 所属应用标识。 */
    @Column(name = "app_id", nullable = false)
    private UUID appId;
    /** 文件类型；历史登记默认为 mapping。 */
    @Column(name = "symbol_type", nullable = false, length = 16)
    private String symbolType = "MAPPING";
    /** 登记所属版本；历史无版本记录保持为空。 */
    @Column(name = "app_version", length = 128)
    private String appVersion;
    /** SO 模块 ABI，mapping 不适用。 */
    @Column(name = "native_abi", length = 16)
    private String nativeAbi;
    /** 完整 ELF Build ID，mapping 不适用。 */
    @Column(name = "elf_build_id", length = 128)
    private String elfBuildId;
    /** 是否检测到已定义函数符号，mapping 不适用。 */
    @Column(name = "has_function_symbols")
    private Boolean hasFunctionSymbols;
    /** 是否检测到调试信息，mapping 不适用。 */
    @Column(name = "has_debug_info")
    private Boolean hasDebugInfo;
    /** 是否检测到调试行信息，mapping 不适用。 */
    @Column(name = "has_debug_line")
    private Boolean hasDebugLine;
    /** 精确匹配的构建标识。 */
    @Column(name = "build_id", length = 256)
    private String buildId;
    /** 当前替换版本，从一开始递增。 */
    @Column(nullable = false)
    private int revision;
    /** 服务端生成的不可变存储键。 */
    @Column(name = "storage_key", nullable = false, unique = true, length = 160)
    private String storageKey;
    /** 用户上传时提供的原始文件名。 */
    @Column(name = "original_filename", nullable = false, length = 255)
    private String originalFilename;
    /** 文件字节数。 */
    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;
    /** 小写 SHA-256 摘要。 */
    @Column(nullable = false, length = 64)
    private String sha256;
    /** 最后一次上传或替换的用户；构建自动上传时为空。 */
    @Column(name = "uploaded_by")
    private UUID uploadedBy;
    /** 上传来源：WEB 或 BUILD_PLUGIN。 */
    @Column(name = "upload_source", nullable = false, length = 16)
    private String uploadSource = UPLOAD_SOURCE_WEB;
    /** 首次上传时间。 */
    @Column(name = "uploaded_at", nullable = false)
    private Instant uploadedAt;
    /** 当前版本更新时间。 */
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** 软删除时间；历史身份与审计保持存在。 */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** 是否已退出活动集合。 */
    public Instant getDeletedAt() { return deletedAt; }

    /** JPA 需要的无参构造函数。 */
    protected SymbolFileEntity() {
    }

    /** 创建首次注册的符号表记录（默认网页来源，uploadedBy 为空时按构建来源处理）。 */
    public SymbolFileEntity(UUID symbolId, UUID appId, String buildId, int revision,
                            String storageKey, String originalFilename, long sizeBytes,
                            String sha256, UUID uploadedBy, Instant uploadedAt, Instant updatedAt) {
        this(symbolId, appId, buildId, revision, storageKey, originalFilename, sizeBytes, sha256,
                uploadedBy, uploadedBy == null ? UPLOAD_SOURCE_BUILD_PLUGIN : UPLOAD_SOURCE_WEB, uploadedAt, updatedAt);
    }

    /** 创建指定上传来源的首次注册符号表记录，并校验来源与用户标识互斥约束。 */
    public SymbolFileEntity(UUID symbolId, UUID appId, String buildId, int revision,
                            String storageKey, String originalFilename, long sizeBytes,
                            String sha256, UUID uploadedBy, String uploadSource,
                            Instant uploadedAt, Instant updatedAt) {
        validateActorSource(uploadSource, uploadedBy);
        this.symbolId = symbolId;
        this.appId = appId;
        this.buildId = buildId;
        this.revision = revision;
        this.storageKey = storageKey;
        this.originalFilename = originalFilename;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.uploadedBy = uploadedBy;
        this.uploadSource = uploadSource;
        this.uploadedAt = uploadedAt;
        this.updatedAt = updatedAt;
    }

    /** 校验上传来源与操作用户标识的互斥关系。 */
    public static void validateActorSource(String source, UUID actorUserId) {
        if (UPLOAD_SOURCE_WEB.equals(source)) {
            if (actorUserId == null) {
                throw new IllegalArgumentException("WEB 来源必须关联真实操作用户");
            }
            return;
        }
        if (UPLOAD_SOURCE_BUILD_PLUGIN.equals(source)) {
            if (actorUserId != null) {
                throw new IllegalArgumentException("BUILD_PLUGIN 来源不得写入操作用户标识");
            }
            return;
        }
        throw new IllegalArgumentException("不支持的符号表上传来源: " + source);
    }

    /** 为新登记设置不可变版本及文件类型身份。 */
    public void identify(String type, String version, String abi, String elfId,
                         Boolean functions, Boolean debug, Boolean lines) {
        this.symbolType = type;
        this.appVersion = version;
        this.nativeAbi = abi;
        this.elfBuildId = elfId;
        this.hasFunctionSymbols = functions;
        this.hasDebugInfo = debug;
        this.hasDebugLine = lines;
    }

    /** 返回登记版本；旧记录为空。 */
    public String getAppVersion() { return appVersion; }
    /** 返回文件类型。 */
    public String getSymbolType() { return symbolType; }

    /** 以新版本替换当前记录（仅允许网页管理员操作，替换后来源切换为 WEB）。 */
    public void replace(String newStorageKey, String newOriginalFilename, long newSizeBytes,
                        String newSha256, UUID newUploadedBy, Instant newUpdatedAt) {
        validateActorSource(UPLOAD_SOURCE_WEB, newUploadedBy);
        this.revision++;
        this.storageKey = newStorageKey;
        this.originalFilename = newOriginalFilename;
        this.sizeBytes = newSizeBytes;
        this.sha256 = newSha256;
        this.uploadedBy = newUploadedBy;
        this.uploadSource = UPLOAD_SOURCE_WEB;
        this.updatedAt = newUpdatedAt;
    }

    /** 返回当前符号表的网页元数据。 */
    public SymbolFileMetadata metadata() {
        // 旧无版本登记不能被误标为版本默认范围。
        String scope = "MAPPING".equals(symbolType) && appVersion != null
                ? buildId == null ? "default" : "build" : null;
        return new SymbolFileMetadata(symbolId, appId, symbolType, appVersion, scope, buildId, nativeAbi,
                elfBuildId, hasFunctionSymbols, hasDebugInfo, hasDebugLine, revision, originalFilename,
                sizeBytes, sha256, uploadedBy, uploadSource, uploadedAt, updatedAt);
    }

    /** 返回符号表记录标识。 */
    public UUID getSymbolId() { return symbolId; }
    /** 返回所属应用标识。 */
    public UUID getAppId() { return appId; }
    /** 返回构建标识。 */
    public String getBuildId() { return buildId; }
    /** 返回当前版本。 */
    public int getRevision() { return revision; }
    /** 返回服务端存储键。 */
    public String getStorageKey() { return storageKey; }
    /** 返回原始文件名。 */
    public String getOriginalFilename() { return originalFilename; }
    /** 返回文件大小。 */
    public long getSizeBytes() { return sizeBytes; }
    /** 返回 SHA-256。 */
    public String getSha256() { return sha256; }
    /** 返回上传用户；构建自动上传时为空。 */
    public UUID getUploadedBy() { return uploadedBy; }
    /** 返回上传来源。 */
    public String getUploadSource() { return uploadSource; }
    /** 返回首次上传时间。 */
    public Instant getUploadedAt() { return uploadedAt; }
    /** 返回更新时间。 */
    public Instant getUpdatedAt() { return updatedAt; }
}
