package com.shanshui.apmserver.symbol.internal.application;

import com.shanshui.apmserver.crash.api.CrashSymbolicationWork;
import com.shanshui.apmserver.symbol.api.SymbolStoreUnavailableException;
import com.shanshui.apmserver.symbol.api.SymbolValidationException;
import com.shanshui.apmserver.symbol.api.SymbolVersionPage;
import com.shanshui.apmserver.symbol.api.SymbolVersionProgress;
import com.shanshui.apmserver.symbol.api.SymbolVersionSummary;
import com.shanshui.apmserver.symbol.internal.persistence.SymbolVersionQueryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 符号表按应用版本聚合分页与按版本双进度查询服务。 */
@Service
public class SymbolVersionService {

    /** 只记录查询规模与安全状态，不输出敏感内容。 */
    private static final Logger log = LoggerFactory.getLogger(SymbolVersionService.class);
    /** 版本总览分页默认大小。 */
    private static final int DEFAULT_PAGE_SIZE = 50;
    /** 版本总览分页最大大小。 */
    private static final int MAX_PAGE_SIZE = 200;
    /** 支持筛选的符号类型集合。 */
    private static final Set<String> VALID_TYPES = Set.of("", "MAPPING", "NATIVE_SO");
    /** 支持筛选的 Android ABI 集合。 */
    private static final Set<String> VALID_ABIS = Set.of("armeabi-v7a", "arm64-v8a", "x86", "x86_64");

    /** 版本聚合数据库查询仓库。 */
    private final SymbolVersionQueryRepository versionQueryRepository;
    /** 后台符号化按版本进度只读边界。 */
    private final CrashSymbolicationWork symbolicationWork;

    /** 注入版本查询与后台进度依赖。 */
    public SymbolVersionService(SymbolVersionQueryRepository versionQueryRepository,
                                CrashSymbolicationWork symbolicationWork) {
        this.versionQueryRepository = versionQueryRepository;
        this.symbolicationWork = symbolicationWork;
    }

    /**
     * 查询应用按版本聚合的符号表覆盖总览，全部过滤、聚合、排序与分页在数据库完成。
     *
     * @param appId 应用标识
     * @param appVersion 可选精确应用版本
     * @param type 可选符号类型（MAPPING 或 NATIVE_SO）
     * @param abi 可选 CPU 架构
     * @param cursor 可选不透明游标
     * @param limit 可选每页大小（默认 50，最大 200）
     * @return 当前页版本摘要、旧无版本记录数及下一页游标
     */
    public SymbolVersionPage listVersions(UUID appId,
                                          String appVersion,
                                          String type,
                                          String abi,
                                          String cursor,
                                          Integer limit) {
        /** 校验符号类型、版本与 ABI 组合约束。 */
        String selectedType = type == null ? "" : type;
        if (!VALID_TYPES.contains(selectedType)) {
            throw new SymbolValidationException("SYMBOL_TYPE_MISMATCH", "符号类型无效", 400);
        }
        if (appVersion != null) {
            SymbolManagementService.validateIdentity(appVersion, "appVersion", 128);
        }
        if (abi != null && !VALID_ABIS.contains(abi)) {
            throw new SymbolValidationException("INVALID_ABI", "ABI 无效", 400);
        }
        if ("MAPPING".equals(selectedType) && abi != null) {
            throw new SymbolValidationException("SYMBOL_TYPE_MISMATCH", "ABI 筛选不适用于 mapping 类型", 400);
        }
        int pageSize = limit == null ? DEFAULT_PAGE_SIZE : limit;
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new SymbolValidationException("INVALID_LIMIT", "分页大小无效", 400);
        }

        /** 游标绑定应用与完整筛选摘要，筛选变化时拒绝复用旧游标。 */
        String binding = encodeBinding(appId, selectedType, appVersion, abi);
        CursorPosition position = cursor == null ? null : decodeCursor(cursor, binding);

        try {
            List<SymbolVersionSummary> rows = versionQueryRepository.findVersionPage(
                    appId,
                    appVersion,
                    selectedType.isEmpty() ? null : selectedType,
                    abi,
                    position == null ? null : position.afterUpdatedAt(),
                    position == null ? null : position.afterVersion(),
                    pageSize + 1);
            boolean hasMore = rows.size() > pageSize;
            List<SymbolVersionSummary> page = hasMore ? List.copyOf(rows.subList(0, pageSize)) : List.copyOf(rows);
            long legacyCount = versionQueryRepository.countLegacyUnversioned(appId);
            String nextCursor = hasMore ? encodeCursor(binding, page.getLast()) : null;
            log.info("符号版本总览查询完成：返回版本数={} 旧无版本数={} 仍有下一页={}", page.size(), legacyCount, hasMore);
            return new SymbolVersionPage(appId, page, legacyCount, nextCursor);
        } catch (DataAccessException failure) {
            log.warn("符号版本总览查询失败：数据库不可用");
            throw new SymbolStoreUnavailableException(failure);
        }
    }

    /**
     * 按应用版本一次性读取 JVM 与 Native 后台符号化进展，不扫描遥测表。
     *
     * @param appId 应用标识
     * @param appVersion 必填应用版本原值
     * @return 该版本的 JVM 与 Native 进展汇总
     */
    public SymbolVersionProgress progress(UUID appId, String appVersion) {
        SymbolManagementService.validateIdentity(appVersion, "appVersion", 128);
        try {
            CrashSymbolicationWork.Progress jvm = symbolicationWork.progress(appId, appVersion);
            CrashSymbolicationWork.NativeProgress nativeProgress = symbolicationWork.nativeProgress(appId, appVersion);
            log.info("按版本查询符号化进度完成：jvmState={} nativeState={}", jvm.state(), nativeProgress.state());
            return new SymbolVersionProgress(appVersion, jvm, nativeProgress);
        } catch (DataAccessException failure) {
            log.warn("按版本查询符号化进度失败：数据库不可用");
            throw new SymbolStoreUnavailableException(failure);
        }
    }

    /** 生成绑定当前应用与全部筛选条件的 Base64URL 前缀。 */
    private String encodeBinding(UUID appId, String selectedType, String appVersion, String abi) {
        String raw = Arrays.stream(new String[]{appId.toString(), selectedType, appVersion, abi})
                .map(value -> value == null ? "-" : value.length() + ":" + value)
                .collect(Collectors.joining("|"));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** 将末行时间（微秒精度）和版本号编码为下一页游标。 */
    private String encodeCursor(String binding, SymbolVersionSummary last) {
        Instant updatedAt = last.latestUpdatedAt();
        long epochSeconds = updatedAt.getEpochSecond();
        int micros = updatedAt.getNano() / 1_000;
        String payload = epochSeconds + ":" + micros + ":" + last.appVersion();
        String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return binding + "." + encodedPayload;
    }

    /** 校验并解码键集游标，绑定不一致或格式非法统一返回 INVALID_CURSOR。 */
    private CursorPosition decodeCursor(String cursor, String expectedBinding) {
        try {
            int separator = cursor.indexOf('.');
            if (separator <= 0 || separator != cursor.lastIndexOf('.') || !expectedBinding.equals(cursor.substring(0, separator))) {
                throw new IllegalArgumentException();
            }
            byte[] decoded = Base64.getUrlDecoder().decode(cursor.substring(separator + 1));
            String payload = new String(decoded, StandardCharsets.UTF_8);
            String[] parts = payload.split(":", 3);
            if (parts.length != 3) {
                throw new IllegalArgumentException();
            }
            long epochSeconds = Long.parseLong(parts[0]);
            int micros = Integer.parseInt(parts[1]);
            if (micros < 0 || micros > 999_999) {
                throw new IllegalArgumentException();
            }
            String afterVersion = SymbolManagementService.validateIdentity(parts[2], "appVersion", 128);
            return new CursorPosition(Instant.ofEpochSecond(epochSeconds, micros * 1_000L), afterVersion);
        } catch (RuntimeException invalid) {
            throw new SymbolValidationException("INVALID_CURSOR", "游标与筛选不一致或已失效", 400);
        }
    }

    /** 解码后的键集游标位置。 */
    private record CursorPosition(
            /** 游标末行最近更新时间。 */ Instant afterUpdatedAt,
            /** 游标末行应用版本。 */ String afterVersion) {
    }
}
