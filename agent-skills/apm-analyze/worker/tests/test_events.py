"""多事件路由、私有状态和主片段边界。"""
import json
from unittest.mock import Mock

import pytest

from apm_agent_worker import host
from apm_agent_worker.platform import WorkerError, target
from apm_agent_worker.state import EventState, infer_type
from test_analysis import EVIDENCE, model_result
from test_source import workspace

# 合成应用及事件地址。
APP = "11111111-1111-4111-8111-111111111111"
URL = "https://example.org"
PREFIX = f"{URL}/apps/{APP}/"


@pytest.mark.parametrize("kind,route,fragment", [
    ("crash", "crashes/events", "native-stack"), ("anr", "anrs/events", "anr-main-stack"),
    ("jank", "janks/events", "jank-call-tree"), ("memory-leak", "memory-leaks/reports", "memory-leak-paths"),
])
def test_routes_and_recovery(tmp_path, kind, route, fragment):
    """从同源链接取证，拒绝错误类型，并按原文重传。"""
    link = PREFIX + route + "/" + APP  # 详情链接。
    assert target(URL, link) == (APP, kind, APP)
    assert target(URL, APP, kind) == (None, kind, APP)
    with pytest.raises(WorkerError):
        target(URL, link, "anr" if kind != "anr" else "jank")
    if kind != "memory-leak":
        issue = PREFIX + route.split("/")[0] + "/issues/hash"  # 问题样本。
        assert target(URL, issue + "?repair=1&eventId=sample#other") == (APP, kind, "sample")
        for query in ("", "?eventId=a&eventId=b", "?eventId=%2F", "?eventId="):
            with pytest.raises(WorkerError):
                target(URL, issue + query)
    state = EventState(tmp_path / "private", URL, APP, kind)  # 独立状态。
    try:
        facts = dict(appId=APP, eventId=APP)  # 最小事件元信息。
        if kind == "crash":
            facts.update(crashKind="native", fatal=True)
        platform = Mock()  # 替换网络。
        platform.evidence.return_value = json.dumps(dict(EVIDENCE, eventType=kind, event=facts,
            fragments=[dict(id=fragment, kind=fragment, content={"paths": []})])).encode()
        result = host.fetch(platform, state, APP, APP, workspace(tmp_path), False, "token")
        assert result["fragmentIds"] == [fragment] and result["referenceDoc"] == f"references/{kind}.md"
        report = dict(model_result(), eventType=kind, eventId=APP)  # 仅真实片段可提交。
        with pytest.raises(WorkerError, match="REFERENCE_INVALID"):
            host.submit(platform, state, json.dumps(report))
        report["candidates"][0]["evidenceRefs"] = [fragment]
        platform.submit.side_effect = WorkerError("NETWORK_ERROR")
        with pytest.raises(WorkerError, match="NETWORK_ERROR"):
            host.submit(platform, state, json.dumps(report))
        first = platform.submit.call_args.args[1]  # 首次提交原文。
        platform.submit.side_effect = None
        platform.submit.return_value = dict(first, schemaVersion=6, eventType=kind, eventId=APP, appId=APP, reportId="saved")
        host.submit(platform, state, None)
        assert platform.submit.call_args.args[1] == first
    finally:
        state.close()


def test_unique_submit_only(tmp_path):
    """仅存在单份匹配状态时可推断，重复 ID 的主报告与修复状态互不覆盖。"""
    with pytest.raises(WorkerError, match="EVENT_TYPE_REQUIRED"):
        target(URL, "event")
    with pytest.raises(WorkerError):
        target(URL, "event", "memory-leak")
    for kind in ("anr", "jank"):
        state = EventState(tmp_path, URL, "event", kind)  # 故意复用 ID。
        try:
            assert not state.data
            state.save(phase="RESULT_PENDING", repairPhase="REPAIR_PENDING", resultJson=kind)
        finally:
            state.close()
        if kind == "anr":
            assert infer_type(tmp_path, URL, "event") == "anr"
    with pytest.raises(WorkerError, match="EVENT_TYPE_REQUIRED"):
        infer_type(tmp_path, URL, "event")
