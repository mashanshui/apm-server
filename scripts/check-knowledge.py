"""只读检查仓库 Markdown 和易漂移的实现约定，使用 Python 3.9+ 标准库。"""

import json
import logging
import re
import subprocess
from pathlib import Path
from urllib.parse import unquote

# 所有路径从脚本所在仓库解析，允许从子工程调用。
ROOT = Path(__file__).resolve().parents[1]
# 文档导航、正式契约和专题的所在目录。
DOCS = ROOT / "docs"
PLATFORM = DOCS / "knowledge-base"
ANDROID = ROOT / "android/docs/knowledge-base"
WEB = ROOT / "frontend/docs/knowledge-base"
BACKEND = ROOT / "backend/docs/knowledge-base"
# 需要检查同级 README 导航的目录。
INDEXES = (PLATFORM, ANDROID, WEB, BACKEND, DOCS / "api",
           DOCS / "operations", DOCS / "client-integration", DOCS / "datasets", DOCS / "validation")


def read(path):
    """读取 UTF-8 文件，缺少必要输入时由入口报告失败。"""
    return path.read_text(encoding="utf-8")


def markdown(path, errors):
    """跳过围栏内容，提取正文及仓库使用的 Markdown 标题锚点。"""
    # 正文保留换行，使跨行链接和报错位置可追溯。
    lines = []
    # 已生成的标题，重名时使用数字后缀。
    anchors = set()
    # 当前围栏的字符与最短长度。
    fence = ""
    for line in read(path).splitlines():
        if fence:
            if re.fullmatch(r"\s*" + fence[0] + "{%d,}" % len(fence) + r"\s*", line):
                fence = ""
            lines.append("")
            continue
        # 开始围栏，支持反引号和波浪号。
        marker = re.match(r"^\s*(`{3,}|~{3,})", line)
        if marker:
            fence = marker[1]
            lines.append("")
            continue
        lines.append(line)
        # 按仓库标题样式忽略标点并将空格转成连字符。
        heading = re.match(r"^#{1,6}\s+(.+)", line)
        if heading:
            # 生成未消歧的标题标识。
            base = re.sub(r"[^\w -]", "", heading[1].strip().lower()).replace(" ", "-")
            # 同一标题再次出现时递增序号。
            slug = base
            # 当前同名序号。
            suffix = 0
            while slug in anchors:
                suffix += 1
                slug = f"{base}-{suffix}"
            anchors.add(slug)
    if fence:
        errors.append(f"{path} 代码围栏未闭合")
    return "\n".join(lines), anchors


def check_links(errors):
    """检查本地行内链接、图片、标题和各目录直系文档覆盖。"""
    # 包含未提交的新文档，以及维护入口。
    files = {p for folder in (DOCS, ANDROID, WEB, BACKEND) for p in folder.rglob("*.md")}
    files.update(folder.parent.parent / "AGENTS.md" for folder in (ANDROID, WEB, BACKEND))
    files.update((ROOT / "AGENTS.md", ROOT / ".agents/skills/knowledge-sync/SKILL.md"))
    # 同一目标只解析一次。
    parsed = {p: markdown(p, errors) for p in files}
    # 记录每个入口实际链接到的文件和本地链接总数。
    indexed = set()
    # 已扫描的本地链接数。
    count = 0
    for path in sorted(files):
        body = parsed[path][0]  # 围栏外正文
        for link in re.finditer(r'\]\(\s*([^\s)]+)(?:\s+"[^"]*")?\s*\)', body):
            url = link[1]  # 原始链接，可包含相对路径及锚点
            if re.match(r"^(?:[\w+.-]+:|//)", url):
                continue
            count += 1
            name, _, fragment = url.partition("#")  # 文件和章节分别解码
            target = (path.parent / unquote(name)).resolve() if name else path
            # 诊断位置使用仓库相对路径和源行号。
            location = f"{path.relative_to(ROOT)}:{body.count(chr(10), 0, link.start()) + 1}"
            if not target.is_relative_to(ROOT) or not target.exists():
                errors.append(f"{location} 本地目标不存在或越界 {url}")
                continue
            if path.name == "README.md" and path.parent == target.parent:
                indexed.add(target)
            if fragment and target.suffix == ".md":
                if target not in parsed:
                    parsed[target] = markdown(target, errors)
                if unquote(fragment) not in parsed[target][1]:
                    errors.append(f"{location} 找不到标题 {url}")
    for folder in INDEXES:
        for page in folder.glob("*.md"):
            if page.name != "README.md" and page not in indexed:
                errors.append(f"{page} 未加入同级 README")
    logging.info("已扫描 %d 篇 Markdown、%d 个本地链接", len(files), count)


def check_migrations(errors):
    """核对空库脚本清单和当前迁移范围，排除历史验收记录。"""
    # 以数据库实际迁移文件为准。
    db = ROOT / "backend/src/main/resources/db"
    # ClickHouse 文件名使用三位版本前缀。
    sql = sorted(p.name for p in (db / "clickhouse").glob("*.sql"))
    # Flyway 版本按数字比较。
    versions = sorted(int(p.name.split("__")[0][1:]) for p in (db / "migration").glob("V*__*.sql"))
    # 按执行顺序比较文件名，防止漏项、乱序或重复。
    setup = read(DOCS / "operations/clickhouse-local.md")
    if not sql or re.findall(r'^\s*"(\d{3}_[^"]+\.sql)",?$', setup, re.M) != sql:
        errors.append("ClickHouse 初始化清单与迁移目录的文件名或顺序不一致")
    if not sql or not versions:
        errors.append("缺少数据库迁移文件")
        return
    if f"001～{sql[-1][:3]}" not in setup:
        errors.append("空库初始化说明缺少当前 ClickHouse 版本范围")
    # 只检查描述当前版本的页面，历史演练保留当时版本。
    for page in [*(DOCS / "operations").glob("*.md"), PLATFORM / "07-部署与运维.md",
                 BACKEND / "00-当前实现与验证边界.md", BACKEND / "03-持久化与数据库迁移.md",
                 BACKEND / "06-测试与质量保障.md", PLATFORM / "02-总体架构与模块.md"]:
        for end in re.findall(r"001～(\d{3})", read(page)):
            if end != sql[-1][:3]:
                errors.append(f"{page} ClickHouse 版本止于 {end}，应核对 {sql[-1]}")
        for end in re.findall(r"(?:Flyway |当前工作树包含 )V1～V(\d+)", read(page)):
            if int(end) != versions[-1]:
                errors.append(f"{page} Flyway 版本止于 V{end}，应核对 V{versions[-1]}")


def check_contracts(errors):
    """核对内存采样默认值、事件类型、前端路由和接口索引。"""
    # 从 Kotlin 读取实际周期，避免将示例中的自定义参数当作默认值。
    source = ROOT / "android/performance-metrics/src/main/java/com/shanshui/performance"
    config = read(source / "metrics/MetricsConfig.kt").partition("data class MemoryConfig(")[2]
    # 仅选取内存峰值参数表，排除自定义配置片段。
    guide = read(ANDROID / "16-SDK配置指南.md").partition("### 3.5 `MemoryConfig`")[2].split("### ", 1)[0]
    for field in ("foregroundSamplingIntervalMillis", "backgroundSamplingIntervalMillis"):
        code = re.search(rf"val {field}: Long = ([\d_]+)L", config)  # Kotlin 毫秒值
        documented = re.search(rf"\| `{field}` \| `(\d+)`", guide)  # 参考表毫秒值
        if not code or not documented or int(code[1]) != int(documented[1]):
            errors.append(f"MemoryConfig 默认值与配置指南不一致 {field}")
    # 旧协议只允许作为历史说明，当前样例与有效实现必须一致。
    event = re.search(r'const val EVENT_TYPE = "(\w+)"', read(source / "memory/MemoryReporter.kt"))
    # 发布契约中的 JSON 示例。
    api = read(DOCS / "api/memory-metrics-api.md")
    if not event or event[1] == "memory_sample" or f'"eventType": "{event[1]}"' not in api:
        errors.append("内存上报事件与 API 示例不一致或使用了旧协议")
    # 同时核对跨端共用夹具和服务端校验入口。
    fixture = json.loads(read(DOCS / "fixtures/memory-runtime-peaks.json"))
    # 服务端内存事件校验入口。
    validator = ROOT / "backend/src/main/java/com/shanshui/apmserver/memory/internal/application/MemoryEventValidator.java"
    if event and (not isinstance(fixture, dict) or fixture.get("eventType") != event[1] or f'"{event[1]}"' not in read(validator)):
        errors.append("内存事件类型与跨端夹具或后端校验器不一致")
    if "memory_sample" in read(PLATFORM / "09-实施路线图.md"):
        errors.append("路线图仍引用已停用的 memory_sample")
    # 只检查当前说明，设备实验保留当时的配置。
    for page in (ANDROID / "00-项目概览与能力状态.md", ANDROID / "05-FPS采集与场景汇总.md"):
        if "jank.fps.enabled" in read(page):
            errors.append(f"{page} 引用了已移除的 FPS 嵌套开关")
    # 页面清单与 Vue 路由表逐项核对，排除通配兜底路由。
    routes = set(re.findall(r"""path:\s*['"](/[^'"]*)['"]""", read(ROOT / "frontend/src/router/index.ts")))
    routes.discard("/:pathMatch(.*)*")
    # 路由表第二列为完整路径。
    listed = set(re.findall(r"^\| [^|]+ \| `(/[^`]+)` \|", read(WEB / "03-页面路由与交互.md"), re.M))
    if not routes or routes != listed:
        errors.append(f"前端路由表差异 {sorted(routes ^ listed)}")
    # 只在消费层维护入口，避免重新复制多行 HTTP 路由清单。
    for page in (PLATFORM / "05-查询与Dashboard.md", WEB / "04-API数据模型与状态管理.md"):
        if len(re.findall(r"^(?:GET|PUT|POST|PATCH|DELETE)\s+/api/", read(page), re.M)) > 1:
            errors.append(f"{page} 请改为链接正式 API，避免重复维护接口清单")
    # 检查 API 客户端文件索引，完整 HTTP 契约由 API 文档及控制器测试维护。
    index = read(WEB / "04-API数据模型与状态管理.md")
    for client in (ROOT / "frontend/src/api").glob("*.ts"):
        if not client.name.endswith(".test.ts") and client.name not in index:
            errors.append(f"前端请求入口缺少 {client.name}")
    # 检查直连 requestJson 的前端视图入口，防止绕过 src/api/ 的新页面漏登记。
    for view in (ROOT / "frontend/src/views").iterdir():
        if view.is_file() and not view.name.endswith(".test.ts") and "requestJson(" in read(view):
            if view.name not in index:
                errors.append(f"前端请求入口缺少直连视图 {view.name}")
    # 检查前端 src/config 目录是否在架构文档登记。
    if (ROOT / "frontend/src/config").is_dir() and "src/config" not in read(WEB / "02-架构与代码组织.md"):
        errors.append("前端架构文档缺少 src/config 目录说明")
    # 检查后端顶层业务模块是否全部在工程结构文档登记。
    backend_root = ROOT / "backend/src/main/java/com/shanshui/apmserver"
    backend_arch = read(BACKEND / "01-工程结构与模块边界.md")
    for module in sorted(p.name for p in backend_root.iterdir() if p.is_dir()):
        if not re.search(rf"\b{re.escape(module)}\b", backend_arch):
            errors.append(f"后端工程结构文档缺少顶层模块 {module}")
    # 检查 Android ServiceConfig.DEFAULT_BASE_URL 与配置指南一致（跳过注释行）。
    sdk_config = read(ROOT / "android/performance-sdk/src/main/java/com/shanshui/performance/PerformanceConfig.kt")
    default_url = re.search(r'^\s*const val DEFAULT_BASE_URL = "([^"]+)"', sdk_config, re.M)
    service_guide = read(ANDROID / "16-SDK配置指南.md").partition("### 3.1 `ServiceConfig`")[2].split("### ", 1)[0]
    documented_url = re.search(r"\| `baseUrl` \| `([^`]+)` \|", service_guide)
    if not default_url or not documented_url or default_url[1] != documented_url[1]:
        errors.append("ServiceConfig.DEFAULT_BASE_URL 与 Android SDK 配置指南不一致")
    logging.info("已完成前后端入口、后端模块及 Android 配置协议核对")


def check_doc_hygiene(errors):
    """检查文档目录是否意外被 Git 跟踪了本地编辑器配置或二进制构建产物。"""
    # 仅在 Git 工作区执行只读索引检查，脱离 Git 时跳过。
    result = subprocess.run(
        ["git", "ls-files", "docs", "backend/docs", "frontend/docs", "android/docs"],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        logging.warning("无法读取 Git 跟踪清单，跳过文档目录卫生检查")
        return
    # 禁止提交到文档目录的二进制制品扩展名。
    forbidden_suffixes = (".aar", ".jar", ".apk")
    # 逐条核对文档目录下的已跟踪文件路径。
    tracked = [line.strip() for line in result.stdout.splitlines() if line.strip()]
    for rel in tracked:
        parts = Path(rel).parts
        if ".obsidian" in parts:
            errors.append(f"文档目录不应跟踪本地 Obsidian 配置 {rel}")
        if rel.lower().endswith(forbidden_suffixes):
            errors.append(f"文档目录不应跟踪二进制构建产物 {rel}")
    logging.info("已完成 %d 个文档跟踪文件的目录卫生检查", len(tracked))


def check_decisions(errors):
    """检查已被替代的决策是否指向有效的后继编号。"""
    # 保留各决策的标题和状态行。
    adr = read(PLATFORM / "10-架构决策记录.md")
    # 提取分领域的独立决策段落。
    decisions = re.findall(r"^## (ADR-[A-Z0-9-]+)：(.*)\n+([^\n]*)", adr, re.M)
    ids = {item[0] for item in decisions}  # 领域决策编号
    if not ids or len(ids) != len(decisions) or not {"ADR-MEMORY-001", "ADR-MEMORY-002"} <= ids:
        errors.append("ADR 编号缺失或重复，请核对内存峰值决策及各领域编号")
    for number, title, status in decisions:
        successor = re.search(r"被\s*(ADR-[A-Z0-9-]+)\s*替代", status)  # 继任决策
        if number == "ADR-MEMORY-001" and (not successor or successor[1] != "ADR-MEMORY-002"):
            errors.append("旧内存采样决策应指向 ADR-MEMORY-002")
        if "已被替代" in title or successor:
            if "已被替代" not in title or not successor or successor[1] not in ids - {number}:
                errors.append(f"{number} 替代状态或后继编号不一致")


def main():
    """汇总检查结果，校验失败时返回非零退出码。"""
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    errors = []  # 一次列出全部可定位问题
    for check in (check_links, check_migrations, check_contracts, check_decisions, check_doc_hygiene):
        try:
            check(errors)
        except (OSError, UnicodeError, ValueError) as failure:
            errors.append(f"{check.__name__} 无法完成检查 {failure}")
    for message in errors:
        logging.error("%s", message)
    if errors:
        return 1
    logging.info("文档导航、链接、迁移、内存配置与协议、前端入口及 ADR 校验通过")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
