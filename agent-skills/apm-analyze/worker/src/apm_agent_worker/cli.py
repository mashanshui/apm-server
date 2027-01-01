"""宿主分析的事件分析命令；配置仅由 Python 读取，不启动独立模型。"""

import argparse
import hashlib
import json
from collections.abc import Sequence
from pathlib import Path

from apm_agent_worker import host
from apm_agent_worker.config import CONFIG_PATH, Configuration, ConfigurationError, load_configuration
from apm_agent_worker.platform import PlatformClient, WorkerError, target, SECTIONS
from apm_agent_worker.source import SourceBlocked
from apm_agent_worker.state import EventState, infer_type


def prerequisites(configuration: Configuration | None = None) -> dict[str, bool]:
    """只报告必要平台配置是否存在，不读取或打印秘密。"""
    # 对文件和成对环境采用相同读取/校验规则。
    current = configuration or load_configuration()
    return {"agent_token_configured": bool(current.credential),
            "platform_url_configured": bool(current.url)}


def main(argv: Sequence[str] | None = None) -> int:
    """取证、主报告提交和追加修复均绑定同事件与私有恢复目录。"""
    # 仅接受当前证据/报告契约，不提供旧执行入口或历史格式渲染。
    parser = argparse.ArgumentParser(description="宿主 Agent 当前代码分析和明确授权修复工具")
    # 动作必须由宿主明确选择。
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("doctor", help="检查本地配置、权限及格式，不访问平台或模型")
    # 各动作共用事件和状态身份。
    for name in ("fetch", "submit", "submit-repair"):
        command = commands.add_parser(name)
        command.add_argument("event")
        command.add_argument("--type", choices=SECTIONS)
        command.add_argument("--state-dir", type=Path, default=Path.home() / ".local/state/apm-analysis")
        if name == "fetch":
            command.add_argument("--project", type=Path, help="明确选择绝对项目路径；默认从宿主当前目录定位")
            command.add_argument("--section", choices=sorted(set.union(*SECTIONS.values())))
            command.add_argument("--repair", action="store_true", help="宿主已取得用户对当前事件的明确修复授权")
        elif name == "submit":
            command.add_argument("--result", type=Path, help="结构化语义结果文件，恢复上传时无需提供")
            command.add_argument("--host", help="非敏感宿主名称，仅作自报标记")
        elif name == "submit-repair":
            command.add_argument("--result", type=Path, help="追加修复与验证结果文件，恢复上传时无需提供")
            command.add_argument("--report", help="目标主报告 UUID；默认复用本事件最近已保存的报告")
            command.add_argument("--host", help="非敏感宿主名称，仅作自报标记")
    # argparse 不接收平台凭据或模型密钥参数。
    arguments = parser.parse_args(argv)
    # 缺少、无效或不安全配置在构造平台/状态/源码前明确拒绝。
    try:
        configuration = load_configuration()
    except ConfigurationError as failure:
        print(json.dumps(failure.diagnostic, ensure_ascii=False))
        return 1
    if arguments.command == "doctor":
        checks = {**prerequisites(configuration), "configSource": configuration.source,
                  "configPath": str(CONFIG_PATH)}
        print(json.dumps(checks, ensure_ascii=False))
        return 0 if all(checks.values()) else 1
    # 生命周期资源必须在异常时释放，但保留恢复记录。
    platform = None
    state = None
    try:
        url = configuration.url
        # 完整链接只作输入校验，不用于发起请求。
        kind = arguments.type  # 仅主报告提交可从唯一匹配的私有状态推断。
        if arguments.command == "submit" and not kind and "://" not in arguments.event:
            kind = infer_type(arguments.state_dir, url, arguments.event)
        app, kind, event = target(url, arguments.event, kind)
        if arguments.command == "fetch" and arguments.section and arguments.section not in SECTIONS[kind]:
            raise WorkerError("INVALID_PARAMETER")
        if arguments.command in ("submit", "submit-repair") and app is not None:
            raise WorkerError("EVENT_ID_REQUIRED")
        state = EventState(arguments.state_dir, url, event, kind)
        # 旧版混合记录可能已丢失主报告原身份。保留文件，禁止用不确定的身份发送正文。
        if (state.data.get("repairPhase") and not state.data.get("repairIdentity")
                and (arguments.command != "fetch" or arguments.section)):
            raise WorkerError("ANALYSIS_CONTEXT_MISMATCH")
        platform = PlatformClient(url, configuration.credential, event_type=kind)
        # 防止换用另一应用的 Token 后将相同事件 ID 的旧结果传错应用。
        identity = hashlib.sha256(configuration.credential.encode()).hexdigest()
        if arguments.command == "fetch" and not arguments.section:
            result = host.fetch(platform, state, event, app, arguments.project, arguments.repair, identity)
        elif arguments.command == "submit-repair":
            # 追加修复允许按显式 --report 或既有本地状态提交；待传重传时不重新读取文件。
            text = None
            if arguments.result:
                if state.data.get("repairPhase") == "REPAIR_PENDING":
                    raise WorkerError("REPAIR_PENDING")
                with arguments.result.open("rb") as source:
                    text = source.read(host.MAX_REPAIR_RESULT_BYTES + 1).decode("utf-8")
            result = host.submit_repair(platform, state, text, event, identity, arguments.report, arguments.host)
        elif state.data.get("identity") != identity or state.data.get("eventId") != event:
            raise WorkerError("ANALYSIS_CONTEXT_MISMATCH")
        elif arguments.command == "fetch":
            if arguments.repair or arguments.project:
                raise WorkerError("SECTION_CONTEXT_FIXED")
            result = host.section(platform, state, arguments.section, app)
        else:
            # 待传时不重新读取结果或工作区。
            text = None
            if arguments.result:
                if state.data.get("phase") == "RESULT_PENDING":
                    raise WorkerError("RESULT_PENDING")
                with arguments.result.open("rb") as source:
                    text = source.read(1048577).decode("utf-8")
            result = host.submit(platform, state, text, arguments.host)
        print(json.dumps(result, ensure_ascii=False))
        return 0
    except Exception as failure:
        # 不回显原始异常、路径、响应正文或敏感配置。
        code = str(failure) if isinstance(failure, (WorkerError, SourceBlocked)) else "WORKER_EXECUTION_FAILED"
        failure_result = {"status": "failed", "code": code}  # 不反射用户提供的链接。
        if isinstance(failure, SourceBlocked) and failure.diagnostic:
            failure_result["sourceLimit"] = failure.diagnostic  # 只包含资源类别、计量与上限。
        print(json.dumps(failure_result, ensure_ascii=False))
        return 1
    finally:
        if state is not None:
            state.close()
        if platform is not None:
            platform.close()
