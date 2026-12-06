# 当前前后端接口

本文记录仓库当前实现，供组员联调；接口变更须同步调用方、服务端和示例。电脑协作模式已确定使用 DeepSeek 官方接口，具体模型 ID、密钥及微调 4B 服务待配置；当前流程已通过测试替身联调，尚未完成真实模型验收。

**2026-12-06 集成：** 保留同学最新版的阶段、存储和执行协议，新增三种接入方式及来源字段。配置与启动见 [API.md](../API.md)，实现关系见 [三种模型接入说明](model-access.md#与已有代码怎样拼接)。

## 架构与连接

安卓端在本机调度四个阶段并保存任务。自主接入由手机直接调用模型供应商；云端协作和混合协作通过 HTTP(S) JSON 调用 Python C 服务，再由 C 调用模型。隔离运行始终经过电脑服务，安卓端不直接连接 Docker。接入实现以 [AccessClient.kt](../android-app/app/src/main/java/edu/xiaohang/assistant/connections/AccessClient.kt) 与 [C 服务入口](../model-service/xiaohang_service/app.py) 为准；沿用原 `ModelServiceClient` 接口和 `app.py` 中的角色校验、执行器。

- 使用 `python -m xiaohang_service --port 8765` 监听 `127.0.0.1:8765`；不带端口参数时新版 C 默认 8000。调试版仅允许 `10.0.2.2`、`127.0.0.1`、`localhost` 使用 HTTP；其他地址及发布版须使用 HTTPS。USB 调试可通过 `adb reverse tcp:8765 tcp:8765` 访问本机服务。
- 安卓端设置基础地址，可保留部署路径前缀，不能附带具体接口路径、查询参数或凭据。客户端发送 `Content-Type: application/json; charset=utf-8`，不跟随重定向，连接超时 15 秒、读取超时 90 秒。
- 服务设置 `XH_SERVICE_TOKEN` 后，能力检查和所有 POST 接口要求 `Authorization: Bearer <服务令牌>`；执行接口必须配置令牌并开启 `XH_RUNNER_ENABLED`。手机在新接入设置中加密保存配置；协作模式的供应商密钥只留在电脑，自主接入使用用户手机中保存的 API Key。
- `GET /health` 无需鉴权，返回 `status`、`provider`、`model`、`auth_required`；`GET /v1/capabilities` 返回协议版本、云端/混合配置状态和模型名。配置状态不证明上游模型可用。

## `POST /v1/agent`

请求示例（`context` 是 JSON 对象序列化后的**字符串**，实际任务还会包含 `existing_code`、`examples`、`previous_stages` 等字段）：

```json
{
  "profile": "cloud",
  "role": "analyst",
  "language": "C",
  "instruction": "需求分析",
  "context": "{\"requirement\":\"求数组最大值\",\"language\":\"C\",\"constraints\":\"不使用全局变量\",\"existing_code\":\"\",\"examples\":\"\",\"previous_stages\":{}}"
}
```

当前支持 `analyst`、`generator`、`reviewer`、`reviser` 和 `debugger`；语言为 `C` 或 `Python`。`profile` 为 `cloud` 或 `hybrid`，默认 `cloud`；`hybrid` 只把 `reviewer` 路由到微调 4B，其他角色仍用电脑 DeepSeek。4B 未配置或调用失败时不自动回退。可选 `max_tokens` 默认 2048，仍受服务端输出上限约束。

服务端根据 `role` 选择角色指令，把请求 `instruction` 放入上下文的 `stage_instruction`。上下文包括用户需求、约束和前序成功阶段结果；调试时还包含当前代码、反馈和保留的历史轮次。

成功响应结构示例（仅示意，非实测；`content` 同样是 JSON 序列化后的字符串）：

```json
{
  "success": true,
  "request_id": "example-request-id",
  "role": "analyst",
  "profile": "cloud",
  "provider": "deepseek",
  "source": "model",
  "model": "<实际响应或配置中的模型ID>",
  "content": "{\"goal\":\"求最大值\",\"inputs_outputs\":\"输入数组，输出最大值\",\"constraints\":[\"不使用全局变量\"],\"open_questions\":[],\"schema_version\":1,\"role\":\"analyst\"}",
  "finish_reason": "completed",
  "usage": null,
  "code_executed": false
}
```

各角色输出字段和类型以服务端 `ROLES`、`validate_result` 及安卓端 `validateStage` 为准；四阶段顺序、失败停止和重试由安卓端管理。结果为空、缺字段、非 JSON、明显占位、长度截断或过滤会被识别为失败。此校验不能证明代码正确。

## `POST /v1/execute`

```json
{"language":"Python","code":"print(input())","stdin":"hello\n"}
```

成功执行的响应示例：

```json
{"success":true,"status":"finished","stdout":"hello\n","stderr":"","exit_code":0,"limits":{"timeout_seconds":10,"memory_mb":192,"cpu":0.5,"pids":32,"output_bytes_per_stream":32768,"network":"none"}}
```

`status` 也可能是 `timeout`、`output_limit`；`finished` 表示进程结束，不保证退出码为零。C 编译与运行共用总时限，输入为一次性标准输入；不支持交互终端。限额为配置上限，不是实际资源消耗。

## 错误、存储与模型接入

POST 出错返回非 2xx 状态及 `{"success":false,"request_id":"请求ID","error":{"code":"错误码","message":"说明","retryable":false}}`；未授权是 401，服务未配置是 503，请求校验失败是 422，模型接口失败通常是 502。客户端显示错误，中止当前阶段，可在工作区重试；不把错误当作模型结果。

任务、阶段及可查看的调试对话存于安卓本地 SQLite；只有最近最多 10 轮成功的调试对话会作为模型上下文。清除记忆会清空后续传入的约束、阶段与调试上下文，但已展示的对话仍保留；删除任务则删除关联记录。接入层给阶段原始 JSON 添加 `_xh_meta` 保存实际模式、模型和请求来源。配置与部署方法见 [API.md](../API.md)，当前为非流式 Chat Completions；模型名称、密钥及微调服务需部署者配置，协议不兼容时须明确反馈并适配。
