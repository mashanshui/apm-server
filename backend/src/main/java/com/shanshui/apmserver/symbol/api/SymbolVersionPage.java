package com.shanshui.apmserver.symbol.api;

import java.util.List;
import java.util.UUID;

/** 应用符号表按版本聚合的游标分页结果。 */
public record SymbolVersionPage(
        /** 所属应用标识。 */ UUID appId,
        /** 当前页版本覆盖汇总列表。 */ List<SymbolVersionSummary> items,
        /** 当前应用缺失版本号的历史 mapping 数量。 */ long legacyUnversionedCount,
        /** 下一页不透明游标，无更多数据时为空。 */ String nextCursor) {
}
