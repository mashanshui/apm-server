#!/usr/bin/env python3
"""用隔离后端和模拟器验收真实 KOOM 报告的重试及重启恢复。"""

import hashlib
import http.client
import json
import os
from pathlib import Path
import subprocess
import sys
import threading
from email import policy
from email.parser import BytesParser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit


# 归档目录比活动变更目录深一层，定位平台仓库根目录。
ROOT = Path(__file__).resolve().parents[5]
# 本验收只操作单独的测试包及显式指定的模拟器。
DEVICE = os.environ.get("APM_KOOM_DEVICE", "emulator-5554")
PACKAGE = "com.shanshui.performance.leaktest"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "com.shanshui.performance.KoomArtifactInstrumentedTest"
QUEUE = "no_backup/performance-memory-leak-reporter/events"
MAX_REQUEST_BYTES = 3 * 1024 * 1024


def progress(message):
    """输出不含凭据和原始设备报告的执行进度。"""
    print(message, file=sys.stderr, flush=True)


def command(arguments, *, env=None, timeout=120):
    """执行有界命令，失败时只报告命令类别与退出码。"""
    result = subprocess.run(arguments, cwd=ROOT, env=env, capture_output=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"命令失败：{Path(arguments[0]).name}，退出码={result.returncode}")
    return result.stdout


def adb(*arguments, timeout=60):
    """仅访问验收指定设备。"""
    return command(["adb", "-s", DEVICE, *arguments], timeout=timeout)


def run_instrumentation(method, arguments=()):
    """运行单个设备测试并检查 Android 测试框架的实际结果。"""
    output = adb("shell", "am", "instrument", "-w", "-r", *arguments,
                 "-e", "class", TEST_CLASS + "#" + method, RUNNER, timeout=180)
    if b"OK (1 test)" not in output:
        # 仪器日志只包含断言和堆栈，不包含网络密钥或报告内容。
        progress(output.decode("utf-8", errors="replace")[-4000:])
        raise RuntimeError("设备测试未通过：" + method)


class Proxy(BaseHTTPRequestHandler):
    """只转发验收报告；首次接收成功后模拟响应丢失。"""

    # 线程间只保存本次合成事件的内存状态，不落盘报告或凭据。
    config = None
    entries = []
    failure = None
    lock = threading.Lock()

    def log_message(self, format_string, *arguments):
        """关闭包含请求细节的默认 HTTP 访问日志。"""

    def do_POST(self):
        """校验两个 multipart 部件，转发后注入一次可重试响应。"""
        try:
            with self.lock:
                self.forward_report()
        except Exception as failure:
            self.__class__.failure = str(failure)
            progress("报告代理校验失败：" + str(failure))
            self.respond(500, b'{}')

    def forward_report(self):
        """验证请求并在真实后端执行 accepted/duplicate 两次接收。"""
        assert self.path == "/ingest/v1/memory-reports", "上传路径不匹配"
        assert self.headers.get("X-App-Key") == self.config["appKey"], "App Key 未传递"
        assert not self.headers.get("Content-Encoding"), "报告不应额外压缩"
        length = int(self.headers.get("Content-Length", "0"))
        assert 0 < length <= MAX_REQUEST_BYTES, "报告请求大小不符合边界"
        body = self.rfile.read(length)
        content_type = self.headers.get("Content-Type", "")
        message = BytesParser(policy=policy.default).parsebytes(
            b"Content-Type: " + content_type.encode("ascii") + b"\r\nMIME-Version: 1.0\r\n\r\n" + body
        )
        assert message.is_multipart(), "请求不是 multipart"
        parts = {}
        for part in message.iter_parts():
            name = part.get_param("name", header="content-disposition")
            assert name in {"metadata", "report"} and name not in parts, "存在多余或重复部件"
            assert part.get_content_type() == "application/json", "报告部件类型不是 JSON"
            parts[name] = part.get_payload(decode=True)
        assert set(parts) == {"metadata", "report"}, "请求没有且仅有 metadata 和 report"
        metadata = json.loads(parts["metadata"])
        report = json.loads(parts["report"])
        assert report["runningInfo"]["dumpReason"] == "activity_retained", "转储原因不匹配"
        assert any(path.get("gcRoot") and "TestMemoryLeakActivity" in json.dumps(path.get("path", []))
                   for path in report["gcPaths"]), "报告缺少测试 Activity 引用链"
        assert metadata["packageName"] == PACKAGE, "报告包名不匹配"
        assert len(self.entries) < 2, "出现多余的重试请求"
        if self.entries:
            assert parts == self.entries[0]["parts"], "重试内容或身份发生变化"

        origin = urlsplit(self.config["origin"])
        connection = http.client.HTTPConnection(origin.hostname, origin.port, timeout=30)
        try:
            connection.request("POST", self.path, body=body, headers={
                "Content-Type": content_type, "X-App-Key": self.config["appKey"]
            })
            response = connection.getresponse()
            response_body = response.read()
            assert response.status == 200, f"隔离后端拒绝报告，HTTP={response.status}"
            result = json.loads(response_body)
            expected = "accepted" if not self.entries else "duplicate"
            assert result.get("status") == expected, "隔离后端确认状态不匹配"
            assert result.get("eventId") == metadata["eventId"], "服务端确认的事件身份不匹配"
            assert result.get("attachmentStatus") == "absent", "服务端发现意外的 HPROF"
            self.entries.append({"parts": parts, "metadata": metadata, "status": expected})
            if expected == "accepted":
                # 服务端已接收，客户端看到 503，必须持久化原事件并稍后重试。
                self.respond(503, b'{"retryable":true}', retry_after="20")
            else:
                self.respond(200, response_body)
        finally:
            connection.close()

    def respond(self, status, body, retry_after=None):
        """返回有界响应，并在需要时提供固定重试间隔。"""
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        if retry_after is not None:
            self.send_header("Retry-After", retry_after)
        self.end_headers()
        self.wfile.write(body)


def main():
    """编译隔离样例并验证持久化、真实 HTTP 接收和进程恢复。"""
    Proxy.config = json.load(sys.stdin)
    server = ThreadingHTTPServer(("127.0.0.1", 0), Proxy)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        environment = os.environ.copy()
        for key, value in {
            "appKey": Proxy.config["appKey"], "baseUrl": f"http://127.0.0.1:{port}",
            "leakAcceptance": "true", "testBuildType": "debug",
        }.items():
            environment["ORG_GRADLE_PROJECT_performance." + key] = value
        progress("正在构建隔离 Leak 验收包")
        command(["bash", "android/gradlew", "-p", "android", ":app:assembleDebug",
                 ":app:assembleDebugAndroidTest", "--offline", "--console=plain"], env=environment, timeout=300)
        adb("install", "-r", "android/app/build/outputs/apk/debug/app-debug.apk")
        adb("install", "-r", "android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")
        adb("shell", "pm", "clear", PACKAGE)
        adb("reverse", f"tcp:{port}", f"tcp:{port}")
        progress("正在触发真实 Activity 泄漏并注入首次确认失败")
        run_instrumentation("leakProducesPersistentReportArtifact", ("-e", "expectRetry", "true"))
        assert not Proxy.failure, "首次上传代理失败"
        assert len(Proxy.entries) == 1, "未观察到首次真实上传"
        original = Proxy.entries[0]
        metadata = original["metadata"]
        event_id = metadata["eventId"]
        process_id = metadata["processId"]
        adb("shell", "am", "force-stop", PACKAGE)
        record = json.loads(adb("exec-out", "run-as", PACKAGE, "cat", f"{QUEUE}/{event_id}/record.json"))
        persisted_report = adb("exec-out", "run-as", PACKAGE, "cat", f"{QUEUE}/{event_id}/report.json")
        assert record["attempts"] > 0, "可重试状态未落盘"
        assert record["metadata"]["eventId"] == event_id, "落盘事件身份改变"
        assert persisted_report == original["parts"]["report"], "落盘 JSON 与真实上传不一致"
        progress("正在启动新进程恢复原事件并确认清理")
        run_instrumentation("restartRecoversPendingReport", (
            "-e", "verifyRestored", "true", "-e", "expectedEventId", event_id,
            "-e", "previousProcessId", process_id,
        ))
        assert not Proxy.failure, "恢复上传代理失败"
        assert len(Proxy.entries) == 2, "未观察到恢复后的上传"
        remaining = adb("exec-out", "run-as", PACKAGE, "ls", QUEUE).decode("utf-8").splitlines()
        assert event_id not in remaining, "服务端确认后队列项仍存在"
        summary = {
            "eventId": event_id,
            "statuses": [entry["status"] for entry in Proxy.entries],
            "parts": sorted(original["parts"]),
            "reportBytes": len(persisted_report),
            "reportSha256": hashlib.sha256(persisted_report).hexdigest(),
            "samePayload": True,
            "newProcess": True,
            "queueRemoved": True,
        }
        print(json.dumps(summary, ensure_ascii=False), flush=True)
        progress("真实报告接收、重启补传和确认清理均已通过")
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)
        subprocess.run(["adb", "-s", DEVICE, "reverse", "--remove", f"tcp:{port}"], capture_output=True)
        subprocess.run(["adb", "-s", DEVICE, "shell", "am", "force-stop", PACKAGE], capture_output=True)


if __name__ == "__main__":
    main()
