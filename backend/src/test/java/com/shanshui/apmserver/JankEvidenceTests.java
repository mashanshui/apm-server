package com.shanshui.apmserver;

import com.shanshui.apmserver.jank.api.*;
import com.shanshui.apmserver.jank.internal.application.JankEvidence;
import com.shanshui.apmserver.telemetry.api.StackFrame;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 验证同名、递归和不可靠证据。 */
class JankEvidenceTests {
    /** 保留父路径和每次递归的独立归属。 */
    @Test void resolvesOnlyConsistentPaths() {
        // 三个采样区间。
        var slices = List.of(new JankSampleSlice(0,1,"a",true),new JankSampleSlice(1,2,"b",true),
                new JankSampleSlice(2,3,"c",true));
        // 不同父路径下同一方法。
        var child = new JankCallTreeNode("C","m",1,0,List.of());
        // 递归与普通调用。
        var tree = List.of(new JankCallTreeNode("C","m",1,0,List.of(child)),
                new JankCallTreeNode("B","m",2,0,List.of(child)));
        // 同名帧的不同推断值。
        var yes = new StackFrame("C","m",null,null,true);
        var no = new StackFrame("C","m",null,null,false);
        var parent = new StackFrame("B","m",null,null,false);
        // 反向栈与正向栈在同一路径冲突。
        var raw = new JankAnalysis(3,3,0,3,0,slices,tree,Map.of("a",List.of(yes,yes),
                "b",List.of(parent,no),"c",List.of(yes,parent)),3,3,0,"v",List.of());
        // 仅增强树。
        var result = JankEvidence.enrich(raw);
        assertSame(slices,result.sampleSlices());
        assertEquals(3,result.coveredDurationNs());
        assertEquals(true,result.callTree().getFirst().children().getFirst().applicationFrame());
        assertEquals(false,result.callTree().getLast().applicationFrame());
        assertNull(result.callTree().getLast().children().getFirst().applicationFrame());
        assertNull(JankEvidence.enrich(new JankAnalysis(3,3,0,3,0,slices,tree,Map.of(),3,3,0,"v",List.of()))
                .callTree().getFirst().applicationFrame());
    }
}
