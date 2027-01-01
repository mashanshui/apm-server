"""单事件取证、补充诊断、主报告提交与挂接修复记录幂等回传，源码编辑由宿主负责。"""

import hashlib
import json
from pathlib import Path
from uuid import UUID, uuid4

from apm_agent_worker.analysis import validated, validated_repair, public_text, require_current_evidence
from apm_agent_worker.platform import PlatformClient, WorkerError, SubmissionRejected
from apm_agent_worker.source import project_root
from apm_agent_worker.state import EventState

# 单条追加修复记录正文字节上限（256 KiB）。
MAX_REPAIR_RESULT_BYTES = 262144


def _build_execution(host_name: str | None) -> dict:
    """构造宿主自报执行来源信息，不伪造平台独立验证。"""
    if host_name is not None and (not host_name.strip() or len(host_name) > 100):
        raise WorkerError("FORMAT_INVALID")
    return {
        "mode": "HOST_AGENT",
        "host": public_text(host_name) if host_name else None,
        "hostVersion": None,
        "toolVersion": "0.7.0",
        "providerId": None,
        "modelId": None,
        "metadataSource": "HOST_REPORTED" if host_name else "UNKNOWN",
    }


def fetch(platform: PlatformClient, state: EventState, event: str, app: str | None,
          project: Path | None, repair: bool, identity: str) -> dict:
    """先核对平台响应，再定位项目；每次成功获取主证据开启一次独立分析。"""
    if state.data.get("phase") == "RESULT_PENDING":
        raise WorkerError("RESULT_PENDING")
    if state.data.get("repairPhase") == "REPAIR_PENDING":
        raise WorkerError("REPAIR_PENDING")
    # 仅保存已校验的证据及身份。
    raw = platform.evidence(event)
    evidence = json.loads(raw)
    require_current_evidence(evidence)
    facts = evidence["event"]
    if evidence["eventType"] != state.event_type or facts.get("eventId") != event or not facts.get("appId") or (app and facts["appId"] != app):
        raise WorkerError("EVENT_IDENTITY_MISMATCH")
    if str(UUID(evidence["evidenceId"])) != evidence["evidenceId"]:
        raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
    # 根目录是宿主授权的唯一项目。
    result = dict(eventId=event, eventType=state.event_type, evidence=evidence,
                  fragmentIds=[item["id"] for item in evidence["fragments"]],
                  availableSections=evidence["availableSections"], referenceDoc=f"references/{state.event_type}.md", projectRoot=str(project_root(project)),
                  sourceMode="HOST_DIRECT", repairAuthorized=repair)
    state.data = {}
    state.save(**result, identity=identity, phase="READY", appId=facts["appId"], sections=[],
               idempotencyKey=str(uuid4()), evidenceId=evidence["evidenceId"], evidenceSha256=hashlib.sha256(raw).hexdigest())
    return result


def section(platform: PlatformClient, state: EventState, name: str, app: str | None) -> dict:
    """分区只成功获取一次；鉴权或归属失败后禁止继续本次分析。"""
    # 不保存分区原文。
    data = state.data
    if data.get("phase") != "READY" or name in data["sections"]:
        raise WorkerError("SECTION_NOT_AVAILABLE")
    try:
        if name == "aux-threads" and data["evidence"]["event"].get("crashKind") != "native":
            raise WorkerError("INVALID_PARAMETER")
        if app and app != data["appId"]:
            raise WorkerError("EVENT_IDENTITY_MISMATCH")
        part = json.loads(platform.evidence(data["eventId"], name))
        if not isinstance(part, dict) or part.get("schemaVersion") != 4 or part.get("eventType") != state.event_type or part.get("section") != name or any(part.get(k) != data[k] for k in ("appId", "eventId")):
            raise WorkerError("EVENT_IDENTITY_MISMATCH")
    except WorkerError as failure:
        if str(failure) in {"SECTION_UNAVAILABLE", "EVIDENCE_TOO_LARGE", "PLATFORM_RESPONSE_TOO_LARGE"}:
            return {"section": name, "limitation": str(failure)}
        state.save(phase="BLOCKED")
        raise
    state.save(sections=data["sections"] + [name])
    return part


def upload(platform: PlatformClient, state: EventState) -> dict:
    """使用已保存的原文重传主报告，收到匹配的回执后清除正文。"""
    # 请求信封不含本地路径和凭据。
    data = state.data
    body = {key: data[key] for key in ("idempotencyKey", "evidenceId", "evidenceSha256", "resultJson", "resultSha256")}
    if hashlib.sha256(body["resultJson"].encode()).hexdigest() != body["resultSha256"]:
        raise WorkerError("STATE_INVALID")
    try:
        receipt = platform.submit(data["eventId"], body)
    except SubmissionRejected:
        # 明确拒绝的原文不再自动重传，新一轮取证可以替换它。
        state.save(phase="REJECTED", resultJson=None)
        raise
    if not isinstance(receipt, dict) or receipt.get("schemaVersion") != 6 or receipt.get("eventType") != state.event_type or not receipt.get("reportId") or any(
            receipt.get(key) != data[key] for key in ("appId", "eventId", "resultSha256", "evidenceId", "evidenceSha256")):
        raise WorkerError("REPORT_RECEIPT_INVALID")
    state.save(phase="DONE", resultJson=None, evidence=None, reportId=receipt["reportId"])
    return {"status": "succeeded", "reportId": receipt["reportId"], "eventId": data["eventId"]}


def submit(platform: PlatformClient, state: EventState, text: str | None, host: str | None = None) -> dict:
    """首次提交主报告核验引用和修复授权，重传不重复读取或执行。"""
    if state.data.get("phase") == "RESULT_PENDING" and text is None:
        return upload(platform, state)
    if state.data.get("phase") != "READY" or not text:
        raise WorkerError("ANALYSIS_NOT_READY")
    if len(text.encode()) > 1048576:
        raise WorkerError("FORMAT_INVALID")
    execution = _build_execution(host)
    output = validated(text, state.data["evidence"], Path(state.data["projectRoot"]), state.data["eventId"], state.data["repairAuthorized"])
    output["execution"] = execution
    output["usage"] = dict.fromkeys(("inputTokens", "outputTokens", "cacheReadTokens", "cacheWriteTokens", "cost"))
    raw = json.dumps(output, ensure_ascii=False, separators=(",", ":"))  # 先保存原字节，再请求平台确认。
    if len(raw.encode()) > 1048576:
        raise WorkerError("FORMAT_INVALID")
    # 原文替换证据缓存，避免恢复文件同时保存两份大正文。
    state.save(phase="RESULT_PENDING", evidence=None, resultJson=raw, resultSha256=hashlib.sha256(raw.encode()).hexdigest())
    return upload(platform, state)


def upload_repair(platform: PlatformClient, state: EventState) -> dict:
    """使用已保存的原字节重传追加修复记录，收到匹配回执后清除正文缓存。"""
    data = state.data
    body = {
        "idempotencyKey": data["repairIdempotencyKey"],
        "resultJson": data["repairResultJson"],
        "resultSha256": data["repairResultSha256"],
    }
    if hashlib.sha256(body["resultJson"].encode()).hexdigest() != body["resultSha256"]:
        raise WorkerError("STATE_INVALID")
    try:
        receipt = platform.submit_repair(data["repairEventId"], data["repairReportId"], body)
    except SubmissionRejected:
        # 明确拒绝的修复记录释放待传锁，允许修正后重新提交。
        state.save(repairPhase="REJECTED", repairResultJson=None)
        raise
    if (not isinstance(receipt, dict) or receipt.get("schemaVersion") != 6
            or receipt.get("eventType") != state.event_type or not receipt.get("repairId")
            or receipt.get("reportId") != data["repairReportId"]
            or receipt.get("eventId") != data["repairEventId"]
            or receipt.get("resultSha256") != data["repairResultSha256"]):
        raise WorkerError("REPORT_RECEIPT_INVALID")
    state.save(repairPhase="DONE", repairResultJson=None, lastRepairId=receipt["repairId"])
    return {
        "status": "succeeded",
        "repairId": receipt["repairId"],
        "reportId": receipt["reportId"],
        "eventId": data["repairEventId"],
    }


def submit_repair(platform: PlatformClient, state: EventState, text: str | None, event_id: str,
                  identity: str, report_id: str | None = None, host: str | None = None) -> dict:
    """向既有主报告幂等追加修复与验证记录；无正文时按原幂等键恢复待传记录。"""
    if state.data.get("repairPhase") == "REPAIR_PENDING":
        if text is not None:
            raise WorkerError("REPAIR_PENDING")
        # 重传绑定原修复身份、事件和报告，不能改投其他目标。
        if (state.data.get("repairIdentity") != identity
                or state.data.get("repairEventId") != event_id
                or (report_id is not None and report_id.lower() != state.data.get("repairReportId"))):
            raise WorkerError("ANALYSIS_CONTEXT_MISMATCH")
        return upload_repair(platform, state)
    if not text:
        raise WorkerError("REPAIR_NOT_READY")
    if len(text.encode()) > MAX_REPAIR_RESULT_BYTES:
        raise WorkerError("FORMAT_INVALID")
    # 优先使用显式 --report，否则复用本事件最近已确认的主报告标识。
    if report_id is not None:
        try:
            normalized_report_id = str(UUID(report_id))
        except ValueError:
            raise WorkerError("FORMAT_INVALID") from None
        if normalized_report_id != report_id.lower():
            raise WorkerError("FORMAT_INVALID")
        target_report_id = normalized_report_id
    else:
        if state.data.get("identity") != identity or state.data.get("eventId") != event_id:
            raise WorkerError("ANALYSIS_CONTEXT_MISMATCH")
        target_report_id = state.data.get("reportId")
        if not target_report_id:
            raise WorkerError("REPORT_ID_REQUIRED")
    execution = _build_execution(host)
    output = validated_repair(text, target_report_id, event_id, state.event_type)
    output["execution"] = execution
    raw = json.dumps(output, ensure_ascii=False, separators=(",", ":"))
    if len(raw.encode()) > MAX_REPAIR_RESULT_BYTES:
        raise WorkerError("FORMAT_INVALID")
    # 显式目标可能来自另一应用，修复成功或失败都不能改写主报告上下文。
    state.save(
        repairIdentity=identity,
        repairEventId=event_id,
        repairPhase="REPAIR_PENDING",
        repairReportId=target_report_id,
        repairIdempotencyKey=str(uuid4()),
        repairResultJson=raw,
        repairResultSha256=hashlib.sha256(raw.encode()).hexdigest(),
    )
    return upload_repair(platform, state)
