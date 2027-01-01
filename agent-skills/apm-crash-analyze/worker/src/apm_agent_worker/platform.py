"""应用 Agent HTTP 身份，提供稳定请求及有界响应，不输出敏感正文。"""

import json
import re
from typing import Any
from urllib.parse import urlsplit, quote, unquote
from uuid import UUID
import hashlib

import httpx


class WorkerError(RuntimeError):
    """只携带可公开的稳定错误码，不保存请求、凭据或原始服务错误。"""


def base_url(value: str) -> str:
    """平台地址来自本地配置；允许 HTTP 或经 Nginx 的 HTTPS。"""
    # 拒绝 URL 内秘密、查询参数或额外路由，避免认证头发到意外入口。
    parsed = urlsplit(value)
    if parsed.scheme not in {"http", "https"} or not parsed.hostname or "@" in parsed.netloc or parsed.port == 0 or parsed.netloc.endswith(":") \
            or parsed.query or parsed.fragment or not re.fullmatch(r"(?:/[\w~-][\w.~-]*)*/?", parsed.path) or any(c.isspace() or c == "\\" for c in value):
        raise WorkerError("PLATFORM_URL_INVALID")
    return value.rstrip("/")


class SubmissionRejected(WorkerError):
    """服务端明确拒绝正文，允许修正后重新取证。"""


class PlatformClient:
    """只使用配置中的应用 Agent Token。"""

    def __init__(self, url: str, credential: str, transport: httpx.BaseTransport | None = None) -> None:
        """只从受保护进程配置接收秘密，调用者不将它作为 CLI 参数。"""
        if not re.fullmatch(r"apm_qt_[A-Za-z0-9_-]{43}", credential):
            raise WorkerError("AGENT_TOKEN_INVALID")
        # 不加载环境代理，不接受自动重定向到其他认证目标。
        self.client = httpx.Client(base_url=base_url(url), headers={"Authorization": "Bearer " + credential},
                                   timeout=httpx.Timeout(10, connect=5), trust_env=False, follow_redirects=False,
                                   transport=transport)

    def close(self) -> None:
        """关闭连接，不持久化 Cookie 或认证信息。"""
        self.client.close()

    def request(self, method: str, path: str, *, body: dict[str, Any] | None = None,
                headers: dict[str, str] | None = None, limit: int = 1048576, raw: bool = False) -> Any:
        """读取有限响应；错误仅保留服务端稳定码，不暴露消息或完整响应。"""
        try:
            with self.client.stream(method, path, json=body, headers=headers) as response:
                # 最多读取 limit+1 字节，控制面错误也不能无限加载。
                content = bytearray()
                for chunk in response.iter_bytes(chunk_size=16384):
                    content.extend(chunk)
                    if len(content) > limit:
                        raise WorkerError("PLATFORM_RESPONSE_TOO_LARGE")
                # 重定向不是正常成功，拒绝继承认证头。
                if response.status_code >= 300:
                    try:
                        code = json.loads(content).get("code", "PLATFORM_REQUEST_REJECTED")
                    except (ValueError, AttributeError):
                        code = "PLATFORM_REQUEST_REJECTED"
                    # 只在明确的客户端请求错误时解除待传保护。超时及网关失败保留原文。
                    error = SubmissionRejected if method == "POST" and response.status_code in {400, 401, 403, 404, 409, 413, 422} else WorkerError
                    raise error(code if isinstance(code, str) and re.fullmatch(r"[A-Z_]{1,64}", code)
                                else "PLATFORM_REQUEST_REJECTED")
                if raw and hashlib.sha256(content).hexdigest() != response.headers.get("X-Analysis-Evidence-Sha256"):
                    raise WorkerError("EVIDENCE_DIGEST_INVALID")
                return bytes(content) if raw else json.loads(content)
        except httpx.HTTPError:
            raise WorkerError("NETWORK_ERROR") from None
        except (ValueError, UnicodeError):
            raise WorkerError("PLATFORM_RESPONSE_INVALID") from None

    def evidence(self, event: str, section: str | None = None) -> bytes:
        """固定 API 路径，链接参数绝不透传。"""
        # 可选分区由命令行白名单限制。
        suffix = "?section=" + quote(section, safe="") if section else ""
        return self.request("GET", f"api/analysis/v1/crashes/events/{quote(event, safe='')}/evidence{suffix}", raw=True)

    def submit(self, event: str, body: dict) -> dict:
        """提交已落盘的紧凑结果。"""
        return self.request("POST", f"api/analysis/v1/crashes/events/{quote(event, safe='')}/reports", body=body, limit=65536)

    def submit_repair(self, event: str, report_id: str, body: dict) -> dict:
        """向既有主报告幂等追加已落盘的本地修复与验证记录。"""
        return self.request(
            "POST",
            f"api/analysis/v1/crashes/events/{quote(event, safe='')}/reports/{quote(report_id, safe='')}/repairs",
            body=body,
            limit=65536,
        )


def target(url: str, value: str) -> tuple[str | None, str]:
    """严格解析同站点详情链接或单个事件 ID，不接受任意外部地址。"""
    # 仅完整链接才有应用提示，查询和片段完全忽略。
    app = None
    try:
        if "://" in value:
            base, link = urlsplit(url), urlsplit(value)
            # 比较实际端口，显式默认端口与缺省端口等价。
            default = 443 if base.scheme == "https" else 80
            if (link.scheme != base.scheme or link.hostname != base.hostname or link.netloc.endswith(":") or "@" in link.netloc
                    or (link.port if link.port is not None else default) != (base.port or default)
                    or any(ord(c) < 33 or c == "\\" for c in value.split("#")[0].split("?")[0])):
                raise ValueError
            match = re.fullmatch(re.escape(base.path.rstrip("/")) + r"/apps/([0-9a-fA-F-]{36})/crashes/events/([^/]+)", link.path)
            if not match:
                raise ValueError
            app = str(UUID(match[1]))
            if app != match[1].lower():
                raise ValueError
            value = unquote(match[2], errors="strict")
        if not re.fullmatch(r"[\w.~-]{1,128}", value) or value in {".", ".."}:
            raise ValueError
        return app, value
    except ValueError:
        raise WorkerError("INVALID_CRASH_LINK") from None
