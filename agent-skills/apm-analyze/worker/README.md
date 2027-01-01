# AI分析工具 0.7.0

从当前 Git 项目调用安装目录的 scripts/apm_analysis.py。配置见[安装说明](../README.md)。

```sh
python3 "$SKILL/scripts/apm_analysis.py" doctor
python3 "$SKILL/scripts/apm_analysis.py" fetch "$URL"
python3 "$SKILL/scripts/apm_analysis.py" fetch "$EVENT_ID" --type "$EVENT_TYPE" --section threads
python3 "$SKILL/scripts/apm_analysis.py" submit "$EVENT_ID" --type "$EVENT_TYPE" --result "$RESULT_FILE" --host "$HOST_NAME"
python3 "$SKILL/scripts/apm_analysis.py" submit-repair "$EVENT_ID" --type "$EVENT_TYPE" --result "$REPAIR_FILE" --host "$HOST_NAME"
```

doctor 仅检查本地配置。fetch 默认只读，支持显式绝对路径 --project，只有用户明确要求一步到位修复才加 --repair。主证据为版本 4，按 referenceDoc 阅读专项指引，两个示例中的 crash 均替换为实际 eventType。提交时引用只核对当前位置。诊断按 availableSections 选择。每份证据、分区和主报告上限各为 1 MiB，单条追加修复记录上限为 256 KiB，提交信封最多 2 MiB。

## 报告格式

以下为材料不足时的结构示例，标识和内容必须来自本次分析。禁止包含凭据和本机绝对路径。

```json
{
  "schemaVersion": 6,
  "eventType": "crash",
  "eventId": "<本次事件 ID>",
  "evidenceId": "<本次证据 UUID>",
  "conclusion": "INSUFFICIENT_EVIDENCE",
  "summary": "缺少触发条件，无法确认调用路径。",
  "candidates": [],
  "sourceRefs": [],
  "unknowns": ["缺少触发时输入"],
  "risks": [],
  "fixSuggestions": [],
  "validationSuggestions": ["用空输入复现"]
}
```

- 有根因候选时填 ROOT_CAUSE_CANDIDATE，candidates 至少一项，每项含 title、reason、evidenceRefs（仅用本次 fragmentIds）。证据不足时 unknowns 至少一项。
- sourceRefs 每项含 path、startLine、endLine、snippet。使用 Git 根相对路径、一开始计数的闭区间和实际使用的 LF 拼接片段，不追加额外换行。最多 20 项，每项最多 200 行和 8192 字节。
- 可选 repair 含 status、files、reason。状态为 NOT_REQUESTED、NOT_APPLICABLE、APPLIED、PARTIAL、CONFLICT 或 FAILED。files 每项含 path、summary。仅分析时省略 repair，不得声称已改动。
- 可选 verification 含 status、commands、reason。状态为 PASSED、FAILED 或 NOT_RUN。commands 每项含 command、exitCode、summary，未执行时给出原因。不要上传完整日志。
- 工具填入宿主自报标记、摘要、当前位置核对、execution 和未知用量。宿主自报不代表独立验证。

## 追加修复格式

先分析后修复时使用 `submit-repair` 向既有主报告挂接修复与验证记录（单份主报告最多挂接 20 条，原主报告保持不可变）：

```json
{
  "schemaVersion": 6,
  "eventType": "crash",
  "reportId": "<目标主报告 UUID>",
  "eventId": "<本次事件 ID>",
  "summary": "已替换非空断言并通过单元测试。",
  "repair": {
    "status": "APPLIED",
    "files": [{"path": "android/app/src/main/java/Example.kt", "summary": "改为安全调用"}],
    "reason": "按确认方案完成最小修改"
  },
  "verification": {
    "status": "PASSED",
    "commands": [{"command": "./gradlew test", "exitCode": 0, "summary": "3 passed"}],
    "reason": "本地单元测试通过"
  }
}
```

- `repair.status` 不允许为 `NOT_REQUESTED`；`--report` 可省略（默认使用本事件本地状态中最近已保存的 `reportId`）。

## 重传

默认私有状态位于 ~/.local/state/apm-analysis，可用 --state-dir 指定项目外的专用目录。相同平台、类型和事件 ID 共享文件锁。仅 submit 可在本地唯一匹配时省略 --type。主报告响应未知时执行 `submit "$EVENT_ID" --type "$EVENT_TYPE"`（不带 `--result`）按原文重传；追加修复响应未知时执行 `submit-repair "$EVENT_ID" --type "$EVENT_TYPE"`（不带 `--result`）按原幂等键重传。确认成功前不得覆盖 `RESULT_PENDING` 或 `REPAIR_PENDING`。接口明确拒绝时先检查错误码与配置，不要反复提交无效内容。
