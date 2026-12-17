package com.shanshui.apmserver.anr.internal.domain;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** 归组只依赖已脱敏关键帧和身份范围，判定来源不进入输入。 */
class AnrGroupTests {
    /** 固定应用。 */
    private static final UUID APP = new UUID(0, 1);

    /** 验证行号、框架、截断和顺序。 */
    @Test void normalized() {
        // 两种采集来源常见格式。
        var first = AnrGroup.base(APP, "a", "1", 1, "b", "at java.lang.Object.wait(Native Method)\n at a.b(A:1)\nc.d(B:2)\nat broken(");
        assertThat(first.summary()).isEqualTo("a.b");
        assertThat(first.fingerprint()).matches("[0-9a-f]{64}");
        assertThat(first).isEqualTo(AnrGroup.base(APP, "b", "1", 1, "b", "a.b(X:3)\nat c.d(Y:4)"))
                .isNotEqualTo(AnrGroup.base(APP, "b", "1", 1, "b", "c.d(Y:4)\na.b(X:3)"))
                .isNotEqualTo(AnrGroup.base(new UUID(0, 2), "b", "1", 1, "b", "a.b(X:3)\nc.d(Y:4)"));
        assertThat(AnrGroup.base(APP, "a", null, null, null, null))
                .isEqualTo(AnrGroup.base(APP, "a", null, null, null, "android.os.Looper.loop(A:2)"))
                .isNotEqualTo(AnrGroup.base(APP, "b", null, null, null, null));
    }
}
