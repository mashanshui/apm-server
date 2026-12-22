package com.shanshui.apmserver.symbol.api;

import java.time.Instant;
import java.util.List;

/** 单个应用版本的符号表覆盖汇总。 */
public record SymbolVersionSummary(
        /** 应用版本原值。 */ String appVersion,
        /** 该版本是否已上传默认 mapping。 */ boolean hasDefaultMapping,
        /** 该版本构建专用 mapping 数量。 */ int buildMappingCount,
        /** 该版本全部活动 mapping 数量（含默认与专用）。 */ int mappingCount,
        /** 该版本活动 SO 符号文件数量。 */ int nativeSoCount,
        /** 该版本已覆盖的去重 ABI 列表（按固定字典序排列）。 */ List<String> nativeAbis,
        /** 该版本最近一次符号文件更新时间。 */ Instant latestUpdatedAt) {
}
