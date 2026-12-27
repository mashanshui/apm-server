package com.shanshui.apmserver.symbol.internal.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** 符号表替换审计记录，只保存版本和摘要。 */
@Entity
@Table(name = "app_symbol_file_audit")
public class SymbolAuditEntity {

    /** 审计记录标识。 */
    @Id
    @Column(name = "audit_id", nullable = false)
    private UUID auditId;
    /** 被替换的符号表记录。 */
    @Column(name = "symbol_id", nullable = false)
    private UUID symbolId;
    /** 所属应用。 */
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
    /** 构建标识。 */
    @Column(name = "build_id", length = 256)
    private String buildId;
    /** 被替换前的版本。 */
    @Column(name = "old_revision")
    private Integer oldRevision;
    /** 被替换前的摘要。 */
    @Column(name = "old_sha256", length = 64)
    private String oldSha256;
    /** 生效后的版本。 */
    @Column(name = "new_revision", nullable = false)
    private int newRevision;
    /** 生效后的摘要。 */
    @Column(name = "new_sha256", nullable = false, length = 64)
    private String newSha256;
    /** 执行操作的用户；构建自动上传时为空。 */
    @Column(name = "changed_by")
    private UUID changedBy;
    /** 操作来源：WEB 或 BUILD_PLUGIN。 */
    @Column(name = "actor_source", nullable = false, length = 16)
    private String actorSource = SymbolFileEntity.UPLOAD_SOURCE_WEB;
    /** 操作时间。 */
    @Column(name = "changed_at", nullable = false)
    private Instant changedAt;

    /** UPSERT 或 DELETE，历史来源不依赖文件继续存在。 */
    @Column(name = "action", nullable = false, length = 16)
    private String action;

    /** JPA 需要的无参构造函数。 */
    protected SymbolAuditEntity() {
    }

    /** 创建符号表替换审计（默认网页来源，changedBy 为空时按构建来源处理）。 */
    public SymbolAuditEntity(UUID auditId, UUID symbolId, UUID appId, String buildId,
                             Integer oldRevision, String oldSha256, int newRevision,
                             String newSha256, UUID changedBy, Instant changedAt, String action) {
        this(auditId, symbolId, appId, buildId, oldRevision, oldSha256, newRevision, newSha256,
                changedBy, changedBy == null ? SymbolFileEntity.UPLOAD_SOURCE_BUILD_PLUGIN : SymbolFileEntity.UPLOAD_SOURCE_WEB,
                changedAt, action);
    }

    /** 创建指定操作来源的符号表审计记录，并校验来源与操作用户互斥约束。 */
    public SymbolAuditEntity(UUID auditId, UUID symbolId, UUID appId, String buildId,
                             Integer oldRevision, String oldSha256, int newRevision,
                             String newSha256, UUID changedBy, String actorSource,
                             Instant changedAt, String action) {
        SymbolFileEntity.validateActorSource(actorSource, changedBy);
        this.auditId = auditId;
        this.symbolId = symbolId;
        this.appId = appId;
        this.buildId = buildId;
        this.oldRevision = oldRevision;
        this.oldSha256 = oldSha256;
        this.newRevision = newRevision;
        this.newSha256 = newSha256;
        this.changedBy = changedBy;
        this.actorSource = actorSource;
        this.changedAt = changedAt;
        this.action = action;
    }

    /** 返回审计操作用户标识；构建自动上传时为空。 */
    public UUID getChangedBy() { return changedBy; }
    /** 返回审计操作来源。 */
    public String getActorSource() { return actorSource; }

    /** 复制当前登记的类型身份，保留历史来源快照。 */
    public void identify(SymbolFileEntity file) {
        var metadata = file.metadata();
        this.symbolType = metadata.type();
        this.appVersion = metadata.appVersion();
        this.nativeAbi = metadata.abi();
        this.elfBuildId = metadata.elfBuildId();
        this.hasFunctionSymbols = metadata.hasFunctionSymbols();
        this.hasDebugInfo = metadata.hasDebugInfo();
        this.hasDebugLine = metadata.hasDebugLine();
    }
}
