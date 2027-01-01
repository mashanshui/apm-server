"""宿主直接分析报告；只做提交时匹配，不证明读取或修改过程。"""

import hashlib
import json
from pathlib import Path
from typing import Annotated, Any, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, ValidationError

from apm_agent_worker.platform import WorkerError, SECTIONS
from apm_agent_worker.redaction import redact
from apm_agent_worker.source import excluded_path, current_snippet, SourceBlocked
import re


# 所有未知项与建议均为有界普通文本，显示层仍需安全转义。
SmallText = Annotated[str, StringConstraints(min_length=1, max_length=1000)]


class StrictModel(BaseModel):
    """拒绝额外字段和隐式数字/布尔转换。"""
    model_config = ConfigDict(extra="forbid", strict=True)


class Candidate(StrictModel):
    """多个候选仍必须引用当前单事件证据。"""
    # 候选的有界标题。
    title: str = Field(min_length=1, max_length=500)
    # 推断和未知边界。
    reason: str = Field(min_length=1, max_length=4000)
    # 当前快照中的片段 ID。
    evidenceRefs: list[Annotated[str, StringConstraints(min_length=1, max_length=64)]] = Field(min_length=1, max_length=20)


class RequestedSource(StrictModel):
    """宿主提供相对位置和实际使用片段，匹配状态由 Python 生成。"""
    # 用户明确项目内的相对路径。
    path: str = Field(min_length=1, max_length=512)
    # 一起始行。
    startLine: int = Field(ge=1)
    # 包含的结束行，跨度另由文件核验校验。
    endLine: int = Field(ge=1, le=1000000)
    # 宿主实际使用的片段，Python 不伪称来自已冻结源码。
    snippet: str = Field(max_length=8192)


class VerifiedCommand(StrictModel):
    """宿主报告的实际命令与退出码，工具负责限量脱敏。"""
    command: str = Field(min_length=1,max_length=1000)  # 已执行命令。
    exitCode: int  # 实际返回值，不能填 null 冒充执行。
    summary: str = Field(max_length=2000)  # 不接收完整原始日志。


class HostVerification(StrictModel):
    """输入仅含宿主命令事实，工具添加自报标记。"""
    status: Literal['PASSED','FAILED','NOT_RUN']  # 命令总体状态。
    commands: list[VerifiedCommand] = Field(max_length=10)  # 有限命令。
    reason: str = Field(max_length=2000)  # 未执行或失败原因。


class HostEdit(StrictModel):
    """修改事实由宿主报告，不携带无法核验的写前/写后摘要。"""
    path: str = Field(min_length=1, max_length=512)  # 当前项目相对文件。
    summary: str = Field(max_length=1000)  # 实际修改的简短说明。


class HostRepair(StrictModel):
    """宿主描述修改结果；Python 不执行或独立验证补丁。"""
    status: Literal['NOT_REQUESTED', 'NOT_APPLICABLE', 'APPLIED', 'PARTIAL', 'CONFLICT', 'FAILED']  # 修改状态。
    files: list[HostEdit] = Field(max_length=20)  # 有界回传，非宿主修改能力上限。
    reason: str = Field(max_length=2000)  # 未修改/失败等必要说明。


class ModelAnalysis(StrictModel):
    """宿主分析、引用、修改和执行自报；工具填充来源和引用核对。"""
    # 宿主直接读取协议版本。
    schemaVersion: int = Field(strict=True, ge=6, le=6)
    # 与事件路径和私有状态一致的类型。
    eventType: Literal["crash", "anr", "jank", "memory-leak"]
    # 必须属于当前事件的证据 UUID。
    evidenceId: UUID
    # 当前事件身份。
    eventId: str = Field(min_length=1, max_length=128)
    # 证据不足可以是正常业务结论。
    conclusion: Literal["ROOT_CAUSE_CANDIDATE", "INSUFFICIENT_EVIDENCE"]
    # 人可读摘要，不宣称修复成功。
    summary: str = Field(min_length=1, max_length=4000)
    # 根因候选最多五个。
    candidates: list[Candidate] = Field(max_length=5)
    # 待受信包装器核验的引用最多二十个。
    sourceRefs: list[RequestedSource] = Field(max_length=20)
    # 不能确定的事项。
    unknowns: list[SmallText] = Field(max_length=20)
    # 风险说明。
    risks: list[SmallText] = Field(max_length=20)
    # 未执行的修复建议。
    fixSuggestions: list[SmallText] = Field(max_length=20)
    # 未执行的验证步骤。
    validationSuggestions: list[SmallText] = Field(max_length=20)
    # 可选实际命令自报，不能填充 execution 或计量事实。
    verification: HostVerification | None = None
    # 实际修改由宿主自报，首次 fetch 必须明确授权。
    repair: HostRepair | None = None


class ModelRepair(StrictModel):
    """先分析后修复时挂接到既有主报告下的修改与验证自报。"""
    # 协议版本固定为 6。
    schemaVersion: int = Field(strict=True, ge=6, le=6)
    # 与事件路径和私有状态一致的类型。
    eventType: Literal["crash", "anr", "jank", "memory-leak"]
    # 目标主报告 UUID。
    reportId: UUID
    # 所属事件标识。
    eventId: str = Field(min_length=1, max_length=128)
    # 本次修复与验证简述。
    summary: str = Field(min_length=1, max_length=4000)
    # 实际修改结果，不允许为 NOT_REQUESTED。
    repair: HostRepair
    # 可选验证结果，缺省时由工具补齐 NOT_RUN。
    verification: HostVerification | None = None



def safe_path(value: str) -> None:
    """只接受可公开的普通项目相对路径，不能借报告回传秘密文件。"""
    try:
        if excluded_path(value):
            raise SourceBlocked('SOURCE_PATH_INVALID')
    except SourceBlocked:
        raise WorkerError('REFERENCE_INVALID') from None


def public_text(value: str) -> str:
    """脱敏明确凭据与本机绝对路径，不能识别所有未命名秘密。"""
    return re.sub(r'(?<![A-Za-z0-9_])(?:[A-Za-z]:[\\/]|/)(?:[^\s"<>]+)', '[LOCAL_PATH]', redact(value))


def require_current_evidence(evidence: dict[str, Any]) -> None:
    """只接受证据 4 的实际主片段，不能猜测或转换其他版本。"""
    if not isinstance(evidence, dict) or type(evidence.get('schemaVersion')) is not int or evidence.get('schemaVersion') != 4 or any(key in evidence for key in ('source', 'commitSha', 'repositoryId', 'origin')):
        raise WorkerError('EVIDENCE_FORMAT_UNSUPPORTED')
    event = evidence.get('event')  # 资格与归组来自当前不变事实和已发布状态。
    fragments = evidence.get('fragments')  # 实际主片段。
    mapping = evidence.get('mapping')  # 实际处理来源，不能以本机当前 mapping 代替。
    kind = evidence.get("eventType")  # 已发布类型。
    sections = evidence.get("availableSections")  # 可选补充材料。
    if (not isinstance(event, dict) or not isinstance(kind, str) or kind not in SECTIONS
            or not isinstance(sections, list) or any(not isinstance(k, str) or k not in SECTIONS[kind] for k in sections)
            or not isinstance(fragments, list) or not fragments):
        raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
    native = kind == "crash" and event.get("crashKind") == "native"  # 崩溃子类型。
    if kind == "crash" and (event.get("fatal") is not True or event.get("crashKind") not in ("native", "jvm")
                            or not native and "aux-threads" in sections):
        raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
    required, optional = {"crash": ("native-stack", "native-java-stack") if native else ("crash-stack", None),
                          "anr": ("anr-main-stack", "anr-info"), "jank": ("jank-call-tree", None),
                          "memory-leak": ("memory-leak-paths", None)}[kind]
    ids = []  # 只接受单个必需片段和真实的可选片段。
    for item in fragments:
        if (not isinstance(item, dict) or not item.get("id") or item.get("id") not in (required, optional)
                or item["id"] != item.get("kind") or item["id"] in ids or not item.get("content")):
            raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
        ids.append(item["id"])
    if required not in ids:
        raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
    if required != "crash-stack":
        if any(not isinstance(item["content"], dict) for item in fragments):
            raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
        return
    if not isinstance(mapping, dict):
        raise WorkerError("EVIDENCE_FORMAT_UNSUPPORTED")
    fragment = fragments[0]  # 保留完整链、内联和候选，不以截断满足上限。
    if not isinstance(fragment, dict) or fragment.get('id') != 'crash-stack' or fragment.get('kind') != 'crash-stack':
        raise WorkerError('EVIDENCE_FORMAT_UNSUPPORTED')
    content = fragment.get('content')  # raw_chain 为对象，retrace_text 为完整文本。
    if mapping.get('status') == 'symbolicated':
        if event.get('groupingKind') != 'resolved' or fragment.get('format') != 'retrace_text' or not isinstance(content, str) or not content.strip() or not isinstance(mapping.get('symbolId'), str) or not isinstance(mapping.get('revision'), int) or mapping['revision'] < 1 or not isinstance(mapping.get('sha256'), str) or not re.fullmatch('[a-f0-9]{64}', mapping['sha256']) or not isinstance(mapping.get('processedAt'), str):
            raise WorkerError('EVIDENCE_FORMAT_UNSUPPORTED')
    elif mapping.get('status') in {'pending', 'failed'}:
        if event.get('groupingKind') != 'temporary' or fragment.get('format') != 'raw_chain' or not isinstance(content, dict) or content.get('kind') != 'jvm' or content.get('fatal') is not True or not isinstance(content.get('throwableChain'), list) or not content['throwableChain']:
            raise WorkerError('EVIDENCE_FORMAT_UNSUPPORTED')
        for node in content['throwableChain']:
            if not isinstance(node, dict) or not isinstance(node.get('type'), str) or not isinstance(node.get('frames'), list) or not node['frames'] or any(not isinstance(frame, dict) or not isinstance(frame.get('className'), str) or not isinstance(frame.get('methodName'), str) for frame in node['frames']):
                raise WorkerError('EVIDENCE_FORMAT_UNSUPPORTED')
    else:
        raise WorkerError('EVIDENCE_FORMAT_UNSUPPORTED')


def _normalize_repair_and_verification(repair: HostRepair, verification: HostVerification) -> tuple[dict[str, Any], dict[str, Any]]:
    """校验修改文件路径白名单、状态一致性并脱敏全部自由文本。"""
    if len({item.path for item in repair.files}) != len(repair.files) or (repair.status in {'NOT_REQUESTED', 'NOT_APPLICABLE'} and repair.files) or (repair.status in {'APPLIED', 'PARTIAL'} and not repair.files):
        raise WorkerError('FORMAT_INVALID')
    for item in repair.files:
        safe_path(item.path)
    normalized_repair = {
        **repair.model_dump(),
        'reason': public_text(repair.reason),
        'metadataSource': 'HOST_REPORTED',
        'files': [{'path': item.path, 'summary': public_text(item.summary)} for item in repair.files],
    }
    if (verification.status == 'NOT_RUN' and (verification.commands or not verification.reason.strip())) or (verification.status == 'PASSED' and (not verification.commands or any(item.exitCode != 0 for item in verification.commands))) or (verification.status == 'FAILED' and not any(item.exitCode != 0 for item in verification.commands)):
        raise WorkerError('FORMAT_INVALID')
    normalized_verification = {
        **verification.model_dump(),
        'metadataSource': 'HOST_REPORTED',
        'reason': public_text(verification.reason),
        'commands': [{'command': public_text(item.command), 'exitCode': item.exitCode, 'summary': public_text(item.summary)} for item in verification.commands],
    }
    return normalized_repair, normalized_verification


def validated(text: str, evidence: dict[str, Any], project: Path, event_id: str, repair_authorized: bool = False) -> dict[str, Any]:
    """绑定事件与证据；片段仅提交时检查，修改和验证均明确宿主自报。"""
    require_current_evidence(evidence)
    try:
        result = ModelAnalysis.model_validate_json(text)
    except ValidationError:
        raise WorkerError('FORMAT_INVALID') from None
    if result.eventType != evidence['eventType'] or str(result.evidenceId) != evidence['evidenceId'] or result.eventId != event_id or event_id != evidence['event'].get('eventId'):
        raise WorkerError('REFERENCE_INVALID')
    fragments = {item['id'] for item in evidence['fragments']}  # 服务端冻结的真实片段集合。
    if any(not set(item.evidenceRefs) <= fragments for item in result.candidates):
        raise WorkerError('REFERENCE_INVALID')
    if (result.conclusion == 'ROOT_CAUSE_CANDIDATE' and not result.candidates) or (result.conclusion == 'INSUFFICIENT_EVIDENCE' and not result.unknowns):
        raise WorkerError('REFERENCE_INVALID')
    output = result.model_dump(mode='json')  # 固定 ID 及语义由严格 Schema 校验。
    references = []  # 宿主片段与提交时位置检查分别保存。
    for ref in result.sourceRefs:
        safe_path(ref.path)
        if ref.endLine < ref.startLine or ref.endLine - ref.startLine >= 200 or len(ref.snippet.encode()) > 8192 or len(ref.snippet.split('\n')) != ref.endLine - ref.startLine + 1:
            raise WorkerError('REFERENCE_INVALID')
        snippet = redact(ref.snippet)  # 原片段不进入公开诊断，显示只使用脱敏文本。
        current = current_snippet(project, ref.path, ref.startLine, ref.endLine)  # 只检查当前引用范围。
        check = 'UNAVAILABLE' if current is None else ('CURRENT_MATCH' if redact(current) == snippet else 'CURRENT_DIFFERENT')
        references.append({**ref.model_dump(), 'snippet': snippet, 'snippetSha256': hashlib.sha256(snippet.encode()).hexdigest(),
                           'metadataSource': 'HOST_REPORTED', 'currentCheck': check})
    output['sourceRefs'] = references
    repair = result.repair or HostRepair(status='NOT_APPLICABLE' if repair_authorized else 'NOT_REQUESTED', files=[], reason='宿主未报告修改' if repair_authorized else '仅分析')
    if not repair_authorized and (repair.status != 'NOT_REQUESTED' or repair.files):
        raise WorkerError('REPAIR_NOT_AUTHORIZED')
    verification = result.verification or HostVerification(status='NOT_RUN', commands=[], reason='宿主未报告执行验证')
    output['repair'], output['verification'] = _normalize_repair_and_verification(repair, verification)
    # 所有自由文本递归脱敏，结构标识和源码片段保留各自语义。
    def clean(value):
        """仅清理语义文本，不能重新解释宿主授权或执行命令。"""
        if isinstance(value, str):
            return public_text(value)
        if isinstance(value, list):
            return [clean(item) for item in value]
        if isinstance(value, dict):
            return {key: clean(item) for key, item in value.items()}
        return value
    for key in ('summary', 'candidates', 'unknowns', 'risks', 'fixSuggestions', 'validationSuggestions'):
        output[key] = clean(output[key])
    return output


def validated_repair(text: str, report_id: str, event_id: str, event_type: str) -> dict[str, Any]:
    """校验挂接到既有主报告下的追加修复记录并执行路径检查与脱敏。"""
    try:
        result = ModelRepair.model_validate_json(text)
    except ValidationError:
        raise WorkerError('FORMAT_INVALID') from None
    if result.eventType != event_type or str(result.reportId) != report_id or result.eventId != event_id:
        raise WorkerError('REFERENCE_INVALID')
    if result.repair.status == 'NOT_REQUESTED':
        raise WorkerError('FORMAT_INVALID')
    verification = result.verification or HostVerification(status='NOT_RUN', commands=[], reason='宿主未报告执行验证')
    normalized_repair, normalized_verification = _normalize_repair_and_verification(result.repair, verification)
    return {
        'schemaVersion': result.schemaVersion, 'eventType': result.eventType,
        'reportId': str(result.reportId),
        'eventId': result.eventId,
        'summary': public_text(result.summary),
        'repair': normalized_repair,
        'verification': normalized_verification,
    }
