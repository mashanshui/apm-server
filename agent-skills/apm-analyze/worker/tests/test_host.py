"""当前项目分析、分区及原文恢复。"""
import json
from unittest.mock import Mock
import pytest
from apm_agent_worker import host
from apm_agent_worker.platform import SubmissionRejected, WorkerError
from apm_agent_worker.state import EventState
from test_source import workspace
from test_analysis import EVIDENCE, model_result


@pytest.fixture
def state(tmp_path):
    """隔离私有状态。"""
    current = EventState(tmp_path / "state", "http://localhost", "event")
    yield current
    current.close()


def test_pending_recovers_original(state, tmp_path):
    """响应丢失时保留原字节，不允许重复取证覆盖待传结果。"""
    root = workspace(tmp_path)  # 含未提交源码的真实仓库。
    platform = Mock()  # 平台只替换网络边界。
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    current = host.fetch(platform, state, "event", "app", root, False, "identity")
    assert not current["repairAuthorized"]
    platform.submit.side_effect = WorkerError("NETWORK_ERROR")
    with pytest.raises(WorkerError):
        host.submit(platform, state, json.dumps(model_result()), "Codex")
    first = platform.submit.call_args.args[1]  # 原始请求。
    assert json.loads(first["resultJson"])["execution"]["toolVersion"] == "0.7.0"
    with pytest.raises(WorkerError, match="RESULT_PENDING"):
        host.fetch(platform, state, "event", None, root, False, "identity")
    (root / "Example.kt").unlink()
    platform.submit.side_effect = None
    platform.submit.return_value = dict(first, eventType="crash", schemaVersion=6, reportId="saved", appId="app", eventId="event")
    assert host.submit(platform, state, None)["reportId"] == "saved"
    assert platform.submit.call_args.args[1] == first
    assert state.data["phase"] == "DONE" and not state.data["resultJson"]


def test_identity_before_source(state, monkeypatch):
    """跨应用错误在定位项目之前拒绝。"""
    platform = Mock()  # 跨应用返回。
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    monkeypatch.setattr(host, "project_root", lambda _: pytest.fail("不应访问项目"))
    with pytest.raises(WorkerError, match="IDENTITY"):
        host.fetch(platform, state, "event", "other", None, False, "identity")


def test_sections(state, tmp_path):
    """按需取证不能更换主证据、修复权限或幂等键。"""
    platform = Mock()  # 只替换平台传输。
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    host.fetch(platform, state, "event", "app", workspace(tmp_path), True, "identity")
    original = dict(state.data)  # 核对原始上下文。
    for code in ("SECTION_UNAVAILABLE", "EVIDENCE_TOO_LARGE"):
        platform.evidence.side_effect = WorkerError(code)
        assert host.section(platform, state, "fd", None)["limitation"] == code
    platform.evidence.side_effect = None
    for section in ("logcat", "threads", "memory", "fd", "process"):
        platform.evidence.return_value = json.dumps(dict(schemaVersion=4, eventType="crash", appId="app", eventId="event", section=section, content={}))
        assert host.section(platform, state, section, None)["section"] == section
        with pytest.raises(WorkerError):
            host.section(platform, state, section, None)
    assert state.data == {**original, "sections": ["logcat", "threads", "memory", "fd", "process"]}


def test_permission_blocks_submit(state, tmp_path):
    """诊断身份失效时禁止继续提交。"""
    platform = Mock()  # 权限错误不能被当成分区缺失。
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    host.fetch(platform, state, "event", "app", workspace(tmp_path), False, "identity")
    platform.evidence.side_effect = WorkerError("QUERY_TOKEN_INVALID")
    with pytest.raises(WorkerError):
        host.section(platform, state, "fd", None)
    with pytest.raises(WorkerError):
        host.submit(platform, state, json.dumps(model_result()))


def test_definitive_rejection_allows_new_fetch(state, tmp_path):
    """服务端明确拒绝的无效报告不能阻塞后续分析。"""
    root = workspace(tmp_path)  # 隔离项目。
    platform = Mock()  # 模拟确定性拒绝。
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    host.fetch(platform, state, "event", "app", root, False, "identity")
    platform.submit.side_effect = SubmissionRejected("INVALID_ANALYSIS_RESULT")
    with pytest.raises(SubmissionRejected):
        host.submit(platform, state, json.dumps(model_result()))
    assert state.data["phase"] == "REJECTED"
    host.fetch(platform, state, "event", "app", root, False, "identity")
    assert state.data["phase"] == "READY"


def test_submit_repair_appends_and_recovers_pending(state, tmp_path):
    """先分析后修复自动关联原报告、支持断网原字节重传并拒绝未请求状态。"""
    root = workspace(tmp_path)
    platform = Mock()
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    host.fetch(platform, state, "event", "app", root, False, "identity")
    report_id = "11111111-1111-4111-8111-111111111111"
    platform.submit.side_effect = lambda _event, body: dict(body, eventType="crash", schemaVersion=6, reportId=report_id, appId="app", eventId="event")
    assert host.submit(platform, state, json.dumps(model_result()), "Antigravity")["reportId"] == report_id

    repair_payload = repair_input(report_id)  # 与主报告关联的宿主输入。
    # 首次提交网络中断后应保留 REPAIR_PENDING 且阻止覆盖或重新 fetch。
    platform.submit_repair.side_effect = WorkerError("NETWORK_ERROR")
    with pytest.raises(WorkerError, match="NETWORK_ERROR"):
        host.submit_repair(platform, state, json.dumps(repair_payload), "event", "identity", None, "Antigravity")
    first_envelope = platform.submit_repair.call_args.args[2]
    assert "[LOCAL_PATH]" in json.loads(first_envelope["resultJson"])["summary"]
    with pytest.raises(WorkerError, match="REPAIR_PENDING"):
        host.fetch(platform, state, "event", None, root, False, "identity")
    with pytest.raises(WorkerError, match="REPAIR_PENDING"):
        host.submit_repair(platform, state, json.dumps(repair_payload), "event", "identity")

    # 无 --result 重传按原幂等键与原字节恢复成功。
    platform.submit_repair.side_effect = None
    platform.submit_repair.return_value = {
        "eventType": "crash", "schemaVersion": 6,
        "repairId": "22222222-2222-4222-8222-222222222222",
        "reportId": report_id,
        "eventId": "event",
        "resultSha256": first_envelope["resultSha256"],
    }
    receipt = host.submit_repair(platform, state, None, "event", "identity")
    assert receipt["repairId"] == "22222222-2222-4222-8222-222222222222"
    assert platform.submit_repair.call_args.args[2] == first_envelope
    assert state.data["repairPhase"] == "DONE" and state.data["repairResultJson"] is None

    # 拒绝 NOT_REQUESTED 和非法路径。
    bad_status = {**repair_payload, "repair": {"status": "NOT_REQUESTED", "files": [], "reason": "仅分析"}}
    with pytest.raises(WorkerError, match="FORMAT_INVALID"):
        host.submit_repair(platform, state, json.dumps(bad_status), "event", "identity")
    bad_path = {**repair_payload, "repair": {"status": "APPLIED", "files": [{"path": "../secret", "summary": "x"}], "reason": "x"}}
    with pytest.raises(WorkerError, match="REFERENCE_INVALID"):
        host.submit_repair(platform, state, json.dumps(bad_path), "event", "identity")


def repair_input(report_id):
    """生成指定报告的合法追加修复输入。"""
    return {
        "schemaVersion": 6, "eventType": "crash",
        "reportId": report_id,
        "eventId": "event",
        "summary": "改为安全调用 /Users/secret/path",
        "repair": {
            "status": "APPLIED",
            "files": [{"path": "Example.kt", "summary": "替换空指针断言"}],
            "reason": "执行最小修复",
        },
        "verification": {
            "status": "PASSED",
            "commands": [{"command": "./gradlew test", "exitCode": 0, "summary": "ok"}],
            "reason": "单测通过",
        },
    }


def test_rejected_explicit_repair_preserves_pending_main(state, tmp_path):
    """另一身份显式挂接被拒绝后，原主报告仍由原身份按原字节恢复。"""
    platform = Mock()  # 只模拟网络。
    platform.evidence.return_value = json.dumps(EVIDENCE).encode()
    host.fetch(platform, state, "event", "app", workspace(tmp_path), False, "A")
    platform.submit.side_effect = WorkerError("NETWORK_ERROR")
    with pytest.raises(WorkerError, match="NETWORK_ERROR"):
        host.submit(platform, state, json.dumps(model_result()))
    original = platform.submit.call_args.args[1]  # 主报告的完整待传信封。
    target = "11111111-1111-4111-8111-111111111111"  # 另一应用指定的目标。
    platform.submit_repair.side_effect = SubmissionRejected("REPORT_NOT_FOUND")
    with pytest.raises(SubmissionRejected):
        host.submit_repair(platform, state, json.dumps(repair_input(target)), "event", "B", target)
    assert state.data["identity"] == "A" and "reportId" not in state.data
    assert state.data["phase"] == "RESULT_PENDING"
    platform.submit.side_effect = None
    platform.submit.return_value = dict(original, eventType="crash", schemaVersion=6, reportId="saved", appId="app", eventId="event")
    assert host.submit(platform, state, None)["reportId"] == "saved"
    assert platform.submit.call_args.args[1] == original


def test_explicit_repair_retry_is_bound_to_its_own_context(state):
    """重传只允许原修复身份和目标，成功后仍保留默认主报告。"""
    platform = Mock()  # 网络中断后再返回成功回执。
    main = "11111111-1111-4111-8111-111111111111"  # 最近成功的主报告。
    target = "22222222-2222-4222-8222-222222222222"  # 单次显式指定的目标。
    state.save(identity="A", eventId="event", eventType="crash", schemaVersion=6, reportId=main, phase="DONE")
    platform.submit_repair.side_effect = WorkerError("NETWORK_ERROR")
    with pytest.raises(WorkerError, match="NETWORK_ERROR"):
        host.submit_repair(platform, state, json.dumps(repair_input(target)), "event", "B", target)
    original = platform.submit_repair.call_args.args[2]  # 修复记录的原始请求。
    with pytest.raises(WorkerError, match="ANALYSIS_CONTEXT_MISMATCH"):
        host.submit_repair(platform, state, None, "event", "A")
    with pytest.raises(WorkerError, match="ANALYSIS_CONTEXT_MISMATCH"):
        host.submit_repair(platform, state, None, "event", "B", main)
    assert platform.submit_repair.call_count == 1
    platform.submit_repair.side_effect = None
    platform.submit_repair.return_value = dict(original, eventType="crash", schemaVersion=6, reportId=target, repairId="saved", eventId="event")
    host.submit_repair(platform, state, None, "event", "B")
    assert platform.submit_repair.call_args.args == ("event", target, original)
    assert state.data["identity"] == "A" and state.data["reportId"] == main
