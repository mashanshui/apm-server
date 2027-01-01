"""宿主入口不要求独立模型或 Docker，诊断不输出秘密。"""

import pytest
from apm_agent_worker.cli import main, prerequisites


def test_help_has_material_commands_and_no_independent_model(capsys):
    """只暴露当前宿主流程，不误导用户调用旧 run/probe。"""
    with pytest.raises(SystemExit) as info:
        main(["--help"])
    assert info.value.code == 0
    output = capsys.readouterr().out  # 当前入口不包含工具源码读取/编辑。
    assert "fetch" in output and "submit-repair" in output
    assert all(name not in output for name in ("search", "revert", "apply"))
    with pytest.raises(SystemExit):
        main(["run", "11111111-1111-4111-8111-111111111111"])


def test_missing_config_is_not_ready(monkeypatch, capsys, tmp_path):
    """缺少平台凭据时不声称分析可执行。"""
    monkeypatch.setattr("apm_agent_worker.config.CONFIG_PATH", tmp_path / "missing")
    monkeypatch.delenv("APM_AGENT_TOKEN", raising=False)
    monkeypatch.delenv("APM_ANALYSIS_URL", raising=False)
    assert main(["doctor"]) == 1
    assert '"agent_token_configured": false' in capsys.readouterr().out


def test_no_deepseek_or_docker_required(monkeypatch):
    """宿主配置自身模型，不继承旧强制执行器前提。"""
    monkeypatch.setenv("APM_AGENT_TOKEN", "apm_qt_" + "A" * 43)
    monkeypatch.setenv("APM_ANALYSIS_URL", "http://localhost:8080")
    monkeypatch.delenv("DEEPSEEK_API_KEY", raising=False)
    assert all(prerequisites().values())


def test_credential_never_appears_in_diagnostic(monkeypatch, capsys):
    """诊断只表示存在性，不打印凭据或旧模型密钥。"""
    credential = "apm_qt_" + "B" * 43  # 合成凭据，不关联实际应用。
    monkeypatch.setenv("APM_AGENT_TOKEN", credential)
    monkeypatch.setenv("APM_ANALYSIS_URL", "http://localhost:8080")
    assert main(["doctor"]) == 0
    assert credential not in capsys.readouterr().out


@pytest.mark.parametrize('arguments', [
    ['fetch', '--project', '/synthetic/mapping.json'],
    ['fetch', '11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222', '--project', '/synthetic/mapping.json'],
])
def test_invalid_or_ambiguous_task_never_constructs_platform(arguments, monkeypatch):
    """缺失或多个事件输入在联网前拒绝。"""
    from apm_agent_worker import cli
    # 构造控制面即失败，证明参数拒绝发生在任何权限或网络动作之前。
    monkeypatch.setattr(cli, 'PlatformClient', lambda *args: pytest.fail('unexpected platform access'))
    with pytest.raises(SystemExit) as info:
        cli.main(arguments)
    assert info.value.code == 2


@pytest.mark.parametrize("command", ["submit", "submit-repair"])
def test_ambiguous_saved_identity_never_uploads(command, tmp_path, monkeypatch, capsys):
    """旧版混合状态无法证明原身份，拒绝发送并保留待传文件。"""
    from apm_agent_worker.state import EventState
    from unittest.mock import Mock

    url = "http://localhost:8080"  # 模拟平台。
    monkeypatch.setenv("APM_AGENT_TOKEN", "apm_qt_" + "B" * 43)
    monkeypatch.setenv("APM_ANALYSIS_URL", url)
    client = Mock()  # 检查身份失败时不触及网络。
    monkeypatch.setattr("apm_agent_worker.cli.PlatformClient", client)
    state = EventState(tmp_path, url, "event")  # 模拟旧版混合状态。
    try:
        state.save(eventId="event", phase="RESULT_PENDING", repairPhase="REJECTED", resultJson="pending")
        original = state.path.read_bytes()  # 原始待传内容。
    finally:
        state.close()
    assert main([command, "event", "--type", "crash", "--state-dir", str(tmp_path)]) == 1
    assert "ANALYSIS_CONTEXT_MISMATCH" in capsys.readouterr().out
    client.assert_not_called()
    assert state.path.read_bytes() == original
