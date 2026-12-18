"""检查必跑回归并生成不含原始请求正文的 JUnit 摘要。"""
from pathlib import Path
from xml.etree import ElementTree as xml

# 本次执行必须确认的关键场景。
required = {"HealthOverviewTests", "MemoryMetricsTests", "NativeSymbolizerProcessTests", "HealthReporterTest",
            "AnrClickHouseHttpTests.healthBatchPreservesValidSiblings"}
# 汇总输出。
out = Path("backend/build/health-reports")
out.mkdir(parents=True, exist_ok=True)
# 每个文件对应一个测试类。
summary = xml.Element("testsuites")
# 所有未执行用例。
skipped = []
for folder in ("backend/build/test-results/test", "android/performance-crash/build/test-results/testDebugUnitTest",
               "android/performance-sdk/build/test-results/testDebugUnitTest"):
    # 限定当前任务目录，避免混入设备报告。
    files = list(Path(folder).glob("TEST-*.xml"))
    if not files:
        raise SystemExit(f"缺少测试结果 {folder}")
    for path in files:
        # 不导出主机名和日志。
        suite = xml.parse(path).getroot()
        name = suite.attrib["name"].split(".")[-1]
        result = xml.SubElement(summary, "testsuite", name=name)
        for case in suite.findall("testcase"):
            # 仅记录执行状态。
            label = name + "." + case.attrib["name"].split("(")[0]
            item = xml.SubElement(result, "testcase", name=label, time=case.attrib.get("time", "0"))
            if case.find("skipped") is not None:
                skipped.append(label)
                xml.SubElement(item, "skipped")
            elif case.find("failure") is not None or case.find("error") is not None:
                raise SystemExit(f"回归失败 {label}")
            else:
                required.discard(label)
                required.discard(name)
xml.ElementTree(summary).write(out / "junit.xml", encoding="utf-8")
(out / "skipped.txt").write_text("\n".join(skipped), encoding="utf-8")
if required or any(s.startswith(("HealthOverviewTests.", "MemoryMetricsTests.", "NativeSymbolizerProcessTests.",
                                "HealthReporterTest.")) for s in skipped):
    raise SystemExit(f"必跑回归缺失或被跳过 {sorted(required)}")
print(f"回归报告汇总成功，跳过 {len(skipped)} 项")
