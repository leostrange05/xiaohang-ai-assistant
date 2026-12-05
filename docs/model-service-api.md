# C 的 HTTP 接口 v0.1

> 兼容接口文档。当前 Android 主流程使用 [三种模型接入协议](model-access.md#与已有代码怎样拼接)，不再调用本文两个旧接口。本文“不执行代码”仅指模型接口；新版另桥接同学的 `/v1/execute`，需显式启用。

2026-12-01：已在 C 的初步服务中实现，供 A/B/D 并行开发和确认。启动步骤见 [模型服务说明](../model-service/README.md)。所有 POST 请求使用 `Content-Type: application/json`；无流式返回。

## 公共约定

- 本机默认基础地址 `http://127.0.0.1:8000`；跨设备使用服务主机的可达地址。
- 配置 `XH_SERVICE_TOKEN` 后，两个 POST 接口需要 `Authorization: Bearer <服务令牌>`；它与供应商密钥不同。
- 服务端生成 `X-Request-ID`，业务响应体的 `request_id` 与它相同。
- `source` 必须展示或保留：`mock` 是固定模拟数据，`model` 是真实上游响应。
- 本服务不执行代码，`code_executed` 固定为 `false`。成功只说明请求及格式检查通过，不证明代码正确。
- 服务不保存任务或对话；上下文由 B 显式传入，历史由 D 保存。

`GET /health` 无需鉴权，返回 `status`、`provider`、`model`、`auth_required`，仅用于进程检查。`/docs` 和 `/openapi.json` 也无需鉴权，提供完整字段、长度限制和类型定义。

## POST /v1/generate：一次阶段调用

请求示例：

```json
{
  "role": "generator",
  "language": "Python",
  "instruction": "根据需求分析结果生成完整代码和解释。",
  "context": "分析结果：输入为整数列表，输出最大值；空列表要给出明确处理。",
  "constraints": ["不使用第三方库"],
  "max_tokens": 1024,
  "temperature": 0.2
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `role` | 是 | `analyst/generator/reviewer/reviser/debugger`；结构化调试优先用 `/v1/debug` |
| `language` | 是 | 1–40 字符 |
| `instruction` | 是 | 当前阶段的任务，1–8000 字符；B 负责角色专属指令 |
| `context` | 否 | 上一步或相关步骤的有效结果，最多 24000 字符；默认空，保留原始空白 |
| `constraints` | 否 | 最多 20 项，每项 1–500 字符；默认空列表 |
| `max_tokens` | 否 | 64–8192，默认 1024；实际仍受服务端上限约束 |
| `temperature` | 否 | 0–1，默认 0.2 |

成功示例（固定模拟结果）：

```json
{
  "success": true,
  "request_id": "服务生成的请求ID",
  "role": "generator",
  "source": "mock",
  "model": "mock-v1",
  "content": "[模拟] 已接收 generator 阶段请求。这是固定联调响应，未调用真实模型。",
  "finish_reason": "completed",
  "usage": null,
  "code_executed": false
}
```

`content` 是文本，可包含 Markdown 代码块和解释；初版不另行提取代码字段。`usage` 在上游提供有效统计时包含 `prompt_tokens/completion_tokens/total_tokens`，否则为 `null`，不能把 `null` 当零费用。`model` 记录当前配置的模型名，供应商别名不一定对应固定权重版本。

`finish_reason=completed` 表示本服务已检查上游结束标志和非空内容，不等于完整满足需求。缺少代码块、占位内容、缺失解释等语义检查由 B 结合阶段要求补充。

## POST /v1/debug：结构化调试

请求示例：

```json
{
  "language": "Python",
  "code": "values = [1]\nprint(values[1])",
  "error_message": "IndexError: list index out of range",
  "test_output": "",
  "requirements": "输出列表中的第一个元素",
  "constraints": ["尽量小改动"],
  "max_tokens": 1024,
  "temperature": 0.2
}
```

`language`、非空 `code` 必填；`error_message` 和 `test_output` 至少一个非空。代码最多 24000 字符，错误及测试输出各最多 12000，需求最多 8000。代码、错误和测试输出保留原始空白，防止丢失缩进等证据。其余限制同上。

成功响应包含单阶段响应的全部字段，`role=debugger`，另有 `feedback`：

```json
{
  "diagnosis": "[模拟] 这是固定联调数据，尚未调用模型诊断代码。",
  "evidence": ["[模拟] 本模式只验证请求和响应链路，不判断代码错误。"],
  "suggestions": ["[模拟] 配置真实 API 后重新验证调试能力。"],
  "verification_steps": ["[模拟] 用已知错误及测试用例核对真实模型结果。"],
  "suggested_code": null
}
```

`content` 是同一 `feedback` 对象的 JSON 字符串，用于与通用阶段记录兼容；页面直接读取 `feedback` 即可。`diagnosis` 最多 16000 字符，三个列表均为非空字符串数组（各最多 20 项，每项最多 500 字符）。`suggested_code` 是可选的完整建议代码，最多 32000 字符；它是建议，不是已验证修复。

服务接受严格 JSON 或单个外层 JSON 代码围栏；字段缺失/类型错误返回失败，不用占位值补成成功。

## 失败与重试

以下业务错误使用非 2xx 状态和统一结构：

```json
{
  "success": false,
  "request_id": "服务生成的请求ID",
  "error": {
    "code": "upstream_timeout",
    "message": "模型服务响应超时。",
    "retryable": true
  }
}
```

| HTTP | `error.code` | 可重试 | 含义 |
| --- | --- | --- | --- |
| 401 | `unauthorized` | 否 | 本服务令牌缺失或错误 |
| 422 | `invalid_request` | 否 | 字段、类型、长度或证据不满足要求 |
| 429 | `request_budget_exhausted` | 否 | 当前服务进程的调用尝试数已满，需 C 处理 |
| 503 | `service_busy` | 是 | 并发已满，等待后再试 |
| 503 | `upstream_rate_limited` | 是 | 供应商限流，退避后再试 |
| 504 | `upstream_timeout` | 是 | 网络或总调用时间超限 |
| 502 | `upstream_unreachable` / `upstream_unavailable` | 是 | 连接失败或供应商服务故障 |
| 502 | `upstream_auth_failed` | 否 | 供应商鉴权失败，需 C 检查密钥或权限 |
| 502 | `upstream_quota_exhausted` | 否 | 供应商返回 HTTP 402，需 C 检查余额或额度 |
| 502 | `upstream_request_rejected` | 否 | 请求被供应商拒绝，需核对模型及字段 |
| 502 | `invalid_upstream_response` | 是 | 上游响应无法解析 |
| 502 | `empty_output` / `incomplete_output` | 是 | 空结果、长度截断或非正常结束；宜缩短输入或调整输出上限 |
| 502 | `invalid_debug_output` | 是 | 调试 JSON 缺字段或格式无效 |
| 502 | `model_refused` | 否 | 上游以内容过滤标志结束，未给可用结果 |
| 500 | `internal_error` | 否 | 未预期的内部错误，提供请求 ID 给 C 定位 |

`retryable=true` 只表示可以在处理原因后尝试，不授权无限自动重试。C 无自动重试；B 应限制次数，保留已成功阶段，失败时中止依赖阶段。上游错误原文和密钥不会返回给客户端。

框架级 404/405、反向代理错误、连接断开等不保证使用上述 JSON 结构；A 的网络层仍需处理非 JSON 响应和无响应。上游当前只把 `finish_reason=stop` 识别为正常完成，其他协议需在 C1 适配。
