"""受控 HTTP 传输验证凭据隔离、稳定请求以及错误脱敏。"""

import json

import httpx
import pytest

from apm_agent_worker.platform import PlatformClient, WorkerError


@pytest.mark.parametrize("credential", ["", "application-key", "apm_aw_" + "a" * 43])
def test_wrong_credential_calls_no_transport(credential):
    """错误类型在本地拒绝，不能扩大为 Session 或查询身份。"""
    # 错误凭据不能触发任何平台连接。
    with pytest.raises(WorkerError, match="AGENT_TOKEN_INVALID"):
        PlatformClient("http://localhost:8080", credential)


def test_server_errors_and_redirects_do_not_leak_or_follow():
    """服务错误及重定向仅返回稳定码，不回显服务端消息。"""
    # 不接受外部跳转和响应里的敏感内容。
    def handler(request):
        if request.url.path.endswith("redirect"):
            return httpx.Response(302, headers={"Location": "https://other.invalid/private"})
        return httpx.Response(409, json={"code": "QUERY_TOKEN_INVALID", "message": "private-token"})
    client = PlatformClient("http://localhost:8080", "apm_qt_" + "a" * 43, httpx.MockTransport(handler))
    try:
        with pytest.raises(WorkerError, match="^QUERY_TOKEN_INVALID$"):
            client.request("GET", "expired")
        with pytest.raises(WorkerError, match="^PLATFORM_REQUEST_REJECTED$"):
            client.request("GET", "redirect")
    finally:
        client.close()


@pytest.mark.parametrize("url", ["https://other.invalid", "http://example.org", "https://example.org:8443",
                                "https://user@example.org", "https://example.org/p/..", "https://example.org/p%2f.."])
def test_reject_origin_or_prefix(url):
    """只允许配置站点及前缀。"""
    from apm_agent_worker.platform import target
    with pytest.raises(WorkerError):
        target("https://example.org", url + "/apps/11111111-1111-4111-8111-111111111111/crashes/events/event")


@pytest.mark.parametrize("event", ["..", "%2F", "%5C", "%252f", "a/b", "%2e%2e", "", "x" * 129])
def test_reject_path(event):
    """不接受编码分隔符、越界、空事件或目录穿越。"""
    from apm_agent_worker.platform import target
    with pytest.raises(WorkerError):
        target("https://example.org", "https://example.org/apps/11111111-1111-4111-8111-111111111111/crashes/events/" + event)


def test_link_and_bounded_transport():
    """忽略查询、片段，校验固定请求路径、原文摘要及上限。"""
    from apm_agent_worker.platform import target
    # 配置允许合法部署前缀。
    url = "https://example.org/prefix"
    app = "11111111-1111-4111-8111-111111111111"
    assert target(url, "https://example.org:443/prefix/apps/" + app + "/crashes/events/event?repair=1#secret") == (app, "crash", "event")
    assert target(url, "event", "crash") == (None, "crash", "event")

    def handler(request):
        """仅允许固定证据路径，模拟错误摘要和超限响应。"""
        assert request.url.path == "/prefix/api/analysis/v1/crash/events/event/evidence"
        return httpx.Response(200, content=b"x" * (1048577 if request.url.query else 1))

    # 传输仅在本地执行。
    client = PlatformClient(url, "apm_qt_" + "a" * 43, httpx.MockTransport(handler))
    with pytest.raises(WorkerError, match="DIGEST_INVALID"):
        client.evidence("event")
    with pytest.raises(WorkerError, match="TOO_LARGE"):
        client.evidence("event", "memory")
    client.close()
