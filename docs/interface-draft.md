# 当前前后端接口

本文记录仓库当前实现，供组员联调；接口变更须同步调用方、服务端和示例。电脑协作模式已确定使用 DeepSeek 官方接口，具体模型 ID、密钥及微调 4B 服务待配置；当前流程已通过测试替身联调，尚未完成真实模型验收。

**2026-12-06 集成：** 保留同学的阶段、存储和执行协议；手机采用基础 / 高级模式。基础模式新增扫码授权与按设备分配模型。配置与启动见 [电脑控制台](local-console.md)，实现关系见 [接入说明](model-access.md)。

## 架构与连接

安卓端调度四阶段并保存任务。高级模式直接调用用户配置的模型；基础模式经扫码确认的 HTTPS 连接电脑，由电脑按该设备的授权选择模型。隔离运行始终经过电脑，App 不直接连接 Docker。接入实现以 [AccessClient.kt](../android-app/app/src/main/java/edu/xiaohang/assistant/connections/AccessClient.kt) 与 [C 服务入口](../model-service/xiaohang_service/app.py) 为准；沿用原 `ModelServiceClient` 接口、角色校验和执行器。

- 日常通过 `model-service/start-console.ps1` 启动控制台（操作见 [电脑控制台](local-console.md)），生成一次性二维码并启动 HTTPS API；手机无需手填基础地址。本机另有根目录的 `Xiaohang-Desktop-Console.cmd` 快捷入口，仅本地保留。`python -m xiaohang_service --port 8765` 保留作本机维护入口，单独运行它不会开启扫码。
- 安卓端设置基础地址，可保留部署路径前缀，不能附带具体接口路径、查询参数或凭据。客户端发送 `Content-Type: application/json; charset=utf-8`，不跟随重定向，连接超时 15 秒、读取超时 90 秒。
- `POST /v1/pair` 使用一次性 code/name 配对，返回独立手机凭据；后续业务用 `Authorization: Bearer <device_token>`。`GET /v1/device` 返回方案、版本、额度。`XH_SERVICE_TOKEN` 为本机维护令牌，不放入 APK 或配对码。执行接口还需 `XH_RUNNER_ENABLED`。
- `GET /health` 无需鉴权，返回 `status`、`provider`、`model`、`auth_required`；`GET /v1/capabilities` 返回协议版本、云端/混合配置状态和模型名。配置状态不证明上游模型可用。

## `POST /v1/agent`

请求示例（`context` 是 JSON 对象序列化后的**字符串**，实际任务还会包含 `existing_code`、`examples`、`previous_stages` 等字段）：

```json
{
  "profile": "managed",
  "policy_version": 1,
  "role": "analyst",
  "language": "C",
  "instruction": "需求分析",
  "context": "{\"requirement\":\"求数组最大值\",\"language\":\"C\",\"constraints\":\"不使用全局变量\",\"existing_code\":\"\",\"examples\":\"\",\"previous_stages\":{}}"
}
```

支持 `analyst`、`generator`、`reviewer`、`reviser`、`debugger`；语言为 C/Python。基础模式传 `profile=managed` 与任务开始时的 `policy_version`。服务端强制采用设备授权中的 `cloud/hybrid`，手机伪造 profile 不能覆盖；授权变更返回 409。维护令牌仍可显式传 cloud/hybrid 做测试。hybrid 仅 reviewer 使用 4B，其余角色为 DeepSeek；失效不回退。`max_tokens` 默认 2048，仍受服务端上限约束。

服务端根据 `role` 选择角色指令，把请求 `instruction` 放入上下文的 `stage_instruction`。上下文包括用户需求、约束和前序成功阶段结果；调试时还包含当前代码、反馈和保留的历史轮次。

成功响应结构示例（仅示意，非实测；`content` 同样是 JSON 序列化后的字符串）：

```json
{
  "success": true,
  "request_id": "example-request-id",
  "role": "analyst",
  "profile": "cloud",
  "provider": "deepseek",
  "device_id": "example-device-id",
  "policy_version": 1,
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
{"language":"Python","code":"print(input())","stdin":"hello\n","policy_version":1}
```

成功执行的响应示例：

```json
{"success":true,"status":"finished","stdout":"hello\n","stderr":"","exit_code":0,"limits":{"timeout_seconds":10,"memory_mb":192,"cpu":0.5,"pids":32,"output_bytes_per_stream":32768,"network":"none"}}
```

`status` 也可能是 `timeout`、`output_limit`；`finished` 表示进程结束，不保证退出码为零。C 编译与运行共用总时限，输入为一次性标准输入；不支持交互终端。限额为配置上限，不是实际资源消耗。

## 错误、存储与模型接入

POST 出错返回非 2xx 状态及 `{"success":false,"request_id":"请求ID","error":{"code":"错误码","message":"说明","retryable":false}}`；未授权是 401，服务未配置是 503，请求校验失败是 422，模型接口失败通常是 502。客户端显示错误，中止当前阶段，可在工作区重试；不把错误当作模型结果。

设备停用为 403、撤销为 401、额度用完为 429；模型方案变更为 409，应新建任务重跑四阶段，不能沿用旧方案的前序结果。手机凭据不允许调用旧 `/v1/generate`、`/v1/debug` 或管理接口。

任务、阶段及可查看的调试对话存于安卓本地 SQLite；只有最近最多 10 轮成功的调试对话会作为模型上下文。清除记忆会清空后续传入的约束、阶段与调试上下文，但已展示的对话仍保留；删除任务则删除关联记录。接入层给阶段原始 JSON 添加 `_xh_meta` 保存实际模式、模型和请求来源。配置与部署方法见 [电脑控制台](local-console.md)，当前为非流式 Chat Completions；模型名称、密钥及微调服务需部署者配置，协议不兼容时须明确反馈并适配。
### 学习功能对接约定

安卓端的预期输出对照在本地完成，不增加服务端判题接口。点击“带入运行结果并调试”后，实际选中的代码作为现有 `context.current_code`，运行状态、标准输入、标准输出、错误输出和用户填写的预期输出以可编辑文本写入现有 `context.feedback`；学生确认发送后才调用 `debugger`。长内容会截取，模型不能假定这些内容完整或声称自己执行过代码。

“解释报错／检查边界／分步提示／解释代码”只是填入现有 `feedback` 的快捷提问，不增加角色或要求后端修改协议；模型是否遵守分步提示需真实联调。运行使用既有 `/v1/execute`。课程示例、历史搜索和代码版本对照均在本地实现，不需要新增接口。
