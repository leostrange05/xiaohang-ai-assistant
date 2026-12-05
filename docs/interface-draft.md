# 当前前后端接口

本文记录仓库当前实现，供组员联调；接口变更须同步调用方、服务端和示例。真实模型服务商尚未确定，当前流程已通过测试替身联调，尚未完成真实模型验收。

## 架构与连接

安卓端在本机调度四个阶段、保存任务，通过 HTTP(S) JSON 调用 Python 服务。Python 服务调用模型接口或 Docker；安卓端不直接连接模型供应商或 Docker。入口以 [ModelServiceClient.kt](../android-app/app/src/main/java/edu/xiaohang/assistant/network/ModelServiceClient.kt) 与 [app.py](../model-service/app.py) 为准。

- 服务默认监听 `127.0.0.1:8765`。调试版仅允许 `10.0.2.2`、`127.0.0.1`、`localhost` 使用 HTTP；其他地址及发布版须使用 HTTPS。模拟器调试也可通过 `adb reverse tcp:8765 tcp:8765` 访问本机服务。
- 安卓端设置的是服务根地址，不能附带路径、查询参数或凭据。客户端发送 `Content-Type: application/json; charset=utf-8`，不跟随重定向，连接超时 15 秒、读取超时 90 秒。
- 服务设置 `XH_SERVICE_TOKEN` 后所有接口要求 `Authorization: Bearer <服务令牌>`；执行接口必须配置服务令牌。令牌在安卓端只存在进程内，模型 API 密钥只配置在服务端。
- `GET /health` 返回 `{"ok":true,"model_configured":true}` 等状态，后者只表明配置存在，不证明模型可用。

## `POST /v1/agent`

请求示例（`context` 是 JSON 对象序列化后的**字符串**，实际任务还会包含 `existing_code`、`examples`、`previous_stages` 等字段）：

```json
{
  "role": "analyst",
  "language": "C",
  "instruction": "需求分析",
  "context": "{\"requirement\":\"求数组最大值\",\"language\":\"C\",\"constraints\":\"不使用全局变量\",\"existing_code\":\"\",\"examples\":\"\",\"previous_stages\":{}}"
}
```

当前支持 `analyst`、`generator`、`reviewer`、`reviser` 和 `debugger`；语言为 `C` 或 `Python`。`instruction` 随请求发送，但当前服务端不使用其内容，而根据 `role` 选择服务端角色指令。上下文包括用户需求、约束和前序成功阶段结果；调试时还包含当前代码、反馈和保留的历史轮次。

成功响应示例（`content` 同样是 JSON 序列化后的字符串）：

```json
{
  "success": true,
  "content": "{\"goal\":\"求最大值\",\"inputs_outputs\":\"输入数组，输出最大值\",\"constraints\":[\"不使用全局变量\"],\"open_questions\":[],\"schema_version\":1,\"role\":\"analyst\"}",
  "finish_reason": "stop"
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

POST 出错返回非 2xx 状态及 `{"success":false,"error_message":"说明"}`；如未授权是 401，服务不可用是 503，参数错误通常是 400，模型接口失败通常是 502。客户端显示错误，中止当前阶段，可在工作区重试；不把错误当作模型结果。

任务、阶段及最近调试轮次存于安卓本地 SQLite；上下文清除和记录删除是现有操作。模型接口配置及部署方法见[模型服务说明](../model-service/README.md)，当前非流式，服务端支持兼容 `model`、`messages`、`choices[0].message.content` 的聊天接口。模型名称、密钥及供应商需部署者配置；若微调模型协议、HTTPS 或认证不同，需要在服务端增加适配。
