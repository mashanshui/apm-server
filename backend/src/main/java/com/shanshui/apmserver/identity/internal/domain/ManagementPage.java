package com.shanshui.apmserver.identity.internal.domain;

import com.shanshui.apmserver.identity.api.InvalidAppInputException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import java.util.List;

/** 管理列表使用从一开始的页码。 */
public record ManagementPage<T>(List<T> items, int page, int size, long totalItems, int totalPages) {
    /** 限制分页及 JPA 可表示的偏移。 */
    public static PageRequest request(int page, int size) {
        if (page < 1 || size < 1 || size > 100 || (long) (page - 1) * size > Integer.MAX_VALUE) {
            throw new InvalidAppInputException("page", "INVALID_PAGE", "页码至少为 1，每页 1 至 100 条");
        }
        return PageRequest.of(page - 1, size);
    }

    /** 返回稳定分页结构。 */
    public static <T> ManagementPage<T> of(Page<T> page) {
        return new ManagementPage<>(page.getContent(), page.getNumber() + 1, page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    /** 按文字匹配关键词，转义 SQL 通配符。 */
    public static String pattern(String query) {
        // 关键词最长与邮箱字段相同。
        String text = query == null ? "" : query.strip();
        if (text.length() > 320) throw new InvalidAppInputException("query", "INVALID_QUERY", "关键词过长");
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
}
