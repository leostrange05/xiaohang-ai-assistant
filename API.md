# API 服务配置说明

更新：2026-12-06。适用于当前 Android 三种接入方式和 `model-service/xiaohang_service` 服务。本文介绍怎样配置、怎样连接，以及哪些功能还没有完成真实调用验收；完整集成记录见 [三种模型接入说明](docs/model-access.md)。

## 1. 当前配置状态

**三种接入方式的代码已实现，真实模型仍需配置。** 本次检查仓库时，没有 `model-service/.env`，当前检查终端也没有 `XH_*` 环境变量；这不代表其他终端或手机已经填写的配置。

| 项目 | 当前状态 |
| --- | --- |
| 手机自主接入 | 已实现；由使用者在手机上填写接口地址、模型 ID 和 API Key |
| 电脑 DeepSeek | 已实现官方接口适配；实际模型 ID、密钥待填写，未完成真实调用验收 |
| 微调 4B | 审查路由已预留；地址、模型 ID、可选密钥均留空，待同学训练并部署后接入 |
| 电脑服务访问令牌 | 控制台首次保存配置时自动生成；也可沿用已有 `.env` 中的值 |
| 隔离执行 | 复用同学的 Docker 执行器，默认关闭；真实 Docker 执行尚未验收 |
| 验证范围 | 已完成自动测试和模拟上游的 HTTP 联调；真实 API、微调模型及真机仍待验收 |

未填写配置时，服务默认是 `mock`。旧 `/v1/generate`、`/v1/debug` 可以返回标明来源的模拟数据，**当前手机使用的 `/v1/agent` 会明确提示 DeepSeek 未配置，不会把模拟回答作为真实结果。**

## 2. 三种接入方式

| 手机显示名称 | 请求经过哪里 | 手机需要填写 | 模型分工 |
| --- | --- | --- | --- |
| 自主接入 | 手机 → 用户指定的模型 API | 接口基础地址、模型 ID、API Key | 所有阶段使用该模型 |
| 云端协作 | 手机 → 电脑 C 服务 → DeepSeek 官方 | 电脑服务基础地址、服务访问令牌 | 所有阶段使用电脑配置的 DeepSeek |
| 混合协作 | 手机 → 电脑 C 服务 → DeepSeek / 微调 4B | 同上；先检查电脑配置 | 只有代码审查使用 4B，其余阶段和调试仍用 DeepSeek |

“云端协作”是应用中的模式名，当前中转程序实际运行在部署者的电脑上。电脑关机、服务停止或手机无法连到它时，这两个协作模式不能使用。自主接入的模型请求不依赖电脑。

| 阶段 | 接口角色 | 云端协作 | 混合协作 |
| --- | --- | --- | --- |
| 需求分析 | `analyst` | DeepSeek | DeepSeek |
| 代码生成 | `generator` | DeepSeek | DeepSeek |
| 代码审查 | `reviewer` | DeepSeek | 微调 4B |
| 代码修改 | `reviser` | DeepSeek | DeepSeek |
| 按需调试 | `debugger` | DeepSeek | DeepSeek |

4B 没有配置时，混合协作不开放；配置后如果审查调用失败，任务会报错停止，不会自动改用 DeepSeek 审查。

## 3. 手机端填写什么

打开应用顶部的 **接入设置**，使用表单填写，**不需要 JSON 文件**。

### 自主接入

| 字段 | 填写说明 |
| --- | --- |
| 接口基础地址 | DeepSeek 官方填 `https://api.deepseek.com`；兼容站点通常提供含 `/v1` 的基础地址，按该站点实际配置填写 |
| 模型 ID | 获取模型列表后从下拉菜单选择，也可以直接手动填写供应商接受的准确型号 |
| API Key | 用户自己的供应商密钥 |
| 兼容站点支持 JSON 输出 | 只有该站点支持 `response_format` 时才勾选；DeepSeek 官方在代码中自动启用 |
| 电脑运行服务地址、令牌 | 模型直连时可不填；需要编译运行代码时才使用 |

先填 **接口基础地址和 API Key**，点击 **获取模型列表**，再点击模型框右侧箭头选择。模型框始终允许手动输入，无需先选定模型即可获取列表。列表刷新不会替用户自动选择第一项，也不会覆盖原来填写的 ID；修改地址或密钥会清空旧列表，需要重新获取。

获取列表会向填写的基础地址发送 `GET /models`，只携带该 API Key，不经过电脑 C 服务、不触发代码生成。例如 DeepSeek 官方基础地址对应 `https://api.deepseek.com/models`，带 `/v1` 的兼容地址对应 `/v1/models`。按 [DeepSeek 模型列表协议](https://api-docs.deepseek.com/api/list-models/) 读取 `data` 数组中的 `id`，保留供应商顺序并去重。

接口不支持列表（404/405）、返回空列表、鉴权失败或网络异常时，会给出提示，仍能手动填写。模型列表仅代表供应商返回的条目，不保证每项都支持对话生成；选好后可用“测试调用”验证。列表不会长期缓存，重新打开设置需重新获取；已保存的模型 ID 不受影响。

客户端会在基础地址后拼接 `/chat/completions`，不要重复填写完整接口路径。例如 `https://example.com/gateway/v1` 会请求 `https://example.com/gateway/v1/chat/completions`。地址中不能附带账号、密码、查询参数或片段。

当前只支持 OpenAI 兼容的非流式 Chat Completions。DeepSeek 官方请求会附带 `thinking.type=disabled` 和 JSON 输出参数；普通中转站默认不附带 DeepSeek 专有参数。兼容中转站的代码路径已预留，但不保证每个中转站都兼容，具体站点需要实测。

### 云端协作、混合协作

手机只需要连接电脑的 C 服务，不填写、选择或覆盖电脑的上游 DeepSeek / 4B 参数。

| 连接场景 | 手机填写的电脑服务基础地址 |
| --- | --- |
| Android 模拟器访问本机电脑 | `http://10.0.2.2:8765`，限调试版 |
| USB 真机通过 `adb reverse` 访问电脑 | `http://127.0.0.1:8765`，限调试版 |
| 真机 Wi-Fi、跨网络、发布版 | 部署好的、手机可达的 HTTPS 服务地址 |

USB 方案先在**电脑 PowerShell** 执行 `adb reverse tcp:8765 tcp:8765`；需设备连接并已授权 USB 调试，重连后可能要重新执行。普通情况下，手机的 `127.0.0.1` 指手机自身，不是电脑。

调试版只放行 `127.0.0.1`、`localhost`、`10.0.2.2` 的 HTTP，发布版只允许 HTTPS。同一 Wi-Fi 或 Tailscale 只解决网络可达性，不能替代当前客户端要求的 HTTPS。C 服务默认只监听电脑回环地址；远程访问需要配置 HTTPS 反向代理及相应网络入口，单纯改手机地址不够。

“检查电脑配置”不调用模型，只检查连接和配置状态；“测试调用”会发送一次真实模型请求，可能消耗 API 额度。模型调用成功仅代表收到符合格式的回答，不能证明生成代码正确。

## 4. 电脑端怎样配置并启动

### 推荐：本机控制台

Windows 双击仓库根目录的 **`Xiaohang-Desktop-Console.cmd`**。当前电脑已经有虚拟环境；首次换到其他电脑时仍需按下面的命令安装依赖。控制台使用现有 Python 环境，不需要另外安装 Node.js 或前端依赖。

1. **模型配置**：填写 DeepSeek 官方 API Key，点击“获取模型列表”，选择或手动填写准确模型 ID，然后“保存配置”。密钥输入框不回显旧值，留空会保留；明确勾选“清除”才会删除。
2. **服务概览**：点击“启动服务”，再点 DeepSeek 的“测试连接”。测试会发送真实模型请求；“已配置”只表示字段齐全，实际测试通过才会显示“上次测试通过”。完整流程测试会运行分析、生成、审查、修改四个阶段，不自动执行代码。
3. **手机与运行环境**：USB 接入并授权调试后，检测设备、连接手机服务、安装当前 APK、打开 App。手机填写页面上的本机地址和“复制访问令牌”取得的令牌。断开 USB 后需重新连接或改用 HTTPS 网络入口。
4. **调用记录**：查看各阶段的模式、实际模型、耗时和状态。启用录屏模式会隐藏配置入口、令牌复制、设备序列号及详细输出。

控制台地址为 `http://127.0.0.1:18765`，手机 API 地址仍为 `http://127.0.0.1:8765`（USB 转发）。**不要把 18765 填到手机中**。启动脚本会自动打开带本机会话授权的页面；只有裸网址无法操作时，重新双击启动脚本即可。重复启动会复用已运行的控制台。

控制台和 API 是两个进程：停止 API 后仍可编辑配置。浏览器标签页关闭不代表服务退出；页面左下“退出控制台”会停止自己启动的 API。取消操作也会停止 API；已经到达供应商的模型请求仍可能计费。控制台不会终止端口上原有的其他进程，不会下载、训练或启动 4B 模型。

控制台管理的服务以 `model-service/.env` 为准，主动忽略启动终端中残留的 `XH_*` 参数；使用系统代理需在运行设置中明确开启。设置修改后点击“重启”生效。手动 CLI 的环境变量优先级见下一节。

4B 地址与模型 ID 仍留空。训练完成并另行部署后，再在控制台填写二者及可选密钥；仍然只替换审查，其他阶段继续使用电脑 DeepSeek。

Docker 相关操作集中在“手机与运行环境”：启动 Desktop、检查引擎/镜像、准备镜像、隔离执行 C/Python。还需在模型配置的运行设置中开启“允许手机请求 Docker 隔离执行”并保存、重启。检测不到设备或引擎未就绪时会提示，控制台不把未完成的环境准备标为成功。

“网络监听（高级）”只控制 API 监听范围，**不会自动建立 HTTPS 网关**。当前手机对局域网/Tailscale 远程地址要求 HTTPS；面板展示的网卡 HTTP 地址是网关的转发目标，不能直接填到手机。USB 调试连接无需调整网络监听或部署网关。本机控制台始终仅允许回环访问。

### 手动启动（仍保留）

使用 **Python 3.11+，Windows PowerShell**。从仓库根目录 `xiaohang-ai-assistant` 开始执行；已有虚拟环境和依赖时跳过前两项安装操作：

```powershell
Set-Location .\model-service
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-lock.txt
if (!(Test-Path -LiteralPath '.env')) {
    Copy-Item -LiteralPath '.env.example' -Destination '.env'
}
```

在本机编辑 `model-service/.env`。下面是 **DeepSeek 协作模式的配置模板，不是已经生效的配置**；把尖括号占位内容替换成实际值：

```dotenv
XH_PROVIDER=openai_compatible
XH_API_BASE_URL=https://api.deepseek.com
XH_MODEL_NAME=<实际可用的DeepSeek模型ID>
XH_API_KEY=<DeepSeek官方API密钥>
XH_SERVICE_TOKEN=<自行设置的电脑服务访问令牌>

XH_THINKING_MODE=disabled
XH_JSON_MODE=true
XH_REQUEST_TIMEOUT_SECONDS=60
XH_MAX_OUTPUT_TOKENS=2048
XH_MAX_REQUESTS=100
XH_MAX_CONCURRENT_REQUESTS=2
XH_TRUST_ENV=false

XH_REVIEW_API_BASE_URL=
XH_REVIEW_MODEL_NAME=
XH_REVIEW_API_KEY=
XH_REVIEW_JSON_MODE=false
XH_RUNNER_ENABLED=false
```

然后在同一个 `model-service` 目录启动：

```powershell
.\.venv\Scripts\python.exe -m xiaohang_service --port 8765
```

保持终端及电脑运行，按 Ctrl+C 停止。修改 `.env` 后重启服务才会生效。进程环境变量优先于 `.env`；旧终端中残留的同名变量可能覆盖文件配置。`.env` 由服务程序读取，不会自动把其中变量导入 PowerShell。

**新版入口是 `python -m xiaohang_service`。** 同学原来的 `python app.py` 已保留，但没有三模式能力声明和完整来源字段，不能作为当前手机协作模式的服务入口。新版模块不带 `--port` 时默认 8000；这里明确使用 8765，与安卓原有默认地址一致。

## 5. 配置项的含义

除端口和监听地址外，以下配置都在电脑的 `.env` 中；也可以通过同名环境变量提供。

| 配置项 | 含义与当前约定 |
| --- | --- |
| `XH_PROVIDER` | 默认 `mock`；接真实模型填 `openai_compatible` |
| `XH_API_BASE_URL` | DeepSeek 基础地址，不包含 `/chat/completions`；协作模式要求 HTTPS 且主机为 `api.deepseek.com` |
| `XH_MODEL_NAME` | 电脑所用的 DeepSeek 模型 ID；由部署者设置 |
| `XH_API_KEY` | 电脑调用 DeepSeek 的密钥，不下发给手机 |
| `XH_SERVICE_TOKEN` | 手机调用 C 服务时的访问令牌，与供应商 API Key 是两种凭据 |
| `XH_THINKING_MODE` | 代码默认 `omit`，不发送该扩展；DeepSeek 配置按上面填 `disabled`，还支持 `enabled` |
| `XH_JSON_MODE` | 默认 `false`；上述 DeepSeek 配置设为 `true`，发送 JSON 输出参数，服务仍会校验内容 |
| `XH_REQUEST_TIMEOUT_SECONDS` | 默认 60 秒，允许大于 0 且不超过 300；手机请求读取超时当前为 90 秒，调大电脑值不会同步改变手机 |
| `XH_MAX_OUTPUT_TOKENS` | 服务输出上限；示例文件为 2048，完全不配置时代码默认 1024；有效范围 64–8192 |
| `XH_MAX_REQUESTS` | 默认每个服务进程最多尝试 100 次模型调用，失败调用也计数；重启重置 |
| `XH_MAX_CONCURRENT_REQUESTS` | 默认最多同时处理 2 次模型调用，允许 1–32 |
| `XH_TRUST_ENV` | 默认 `false`，不继承系统代理；确需代理且环境正确时才改成 `true` |
| `XH_REVIEW_API_BASE_URL` | 微调 4B 的推理服务基础地址，当前留空 |
| `XH_REVIEW_MODEL_NAME` | 4B 推理服务接受的模型 ID，当前留空；不一定等于训练仓库名称 |
| `XH_REVIEW_API_KEY` | 4B 推理服务自己的可选鉴权密钥，与 DeepSeek 密钥无关 |
| `XH_REVIEW_JSON_MODE` | 默认 `false`，确认 4B 服务支持 JSON 输出参数后才启用 |
| `XH_RUNNER_ENABLED` | 默认 `false`；设为 `true` 且配置服务令牌后开放隔离执行入口，仍需 Docker 和镜像可用 |

实际输出上限取请求 `max_tokens` 和服务端上限的较小值；当前手机正常阶段请求 2048，设置页测试请求 512。DeepSeek 与 4B 共用电脑的请求次数、并发及超时限制。没有自动付费重试；用户重试仍会产生新请求。

新版读取的是 `XH_API_BASE_URL`、`XH_API_KEY`；旧 `app.py` 的 `XH_MODEL_URL`（完整聊天接口地址）、`XH_MODEL_API_KEY` 不会被当作新版的对应配置。

需要使用代理时，为服务所在终端单独配置有效代理，保留 `NO_PROXY=localhost,127.0.0.1,::1`，避免本机 4B 请求经过外部代理。当前默认关闭环境代理，防止遗留代理设置导致连接失败。

## 6. 常用 HTTP 接口

下列地址相对于电脑 C 服务根地址，例如 `http://127.0.0.1:8765`。

| 方法与路径 | 用途 |
| --- | --- |
| `GET /health` | 检查进程、配置的供应商模式及是否要求令牌；不代表上游模型可用 |
| `GET /v1/capabilities` | 返回 `protocol=xiaohang-access-v1`、云端/混合配置状态、模型名和运行器开关，不返回密钥 |
| `POST /v1/agent` | 一次分析、生成、审查、修改或调试调用；四阶段调度在 Android 端 |
| `POST /v1/execute` | 用户主动请求编译/运行 C 或 Python，通过已有 Docker 执行器处理 |
| `GET /docs`、`GET /openapi.json` | 交互式说明、机器可读接口定义 |
| `POST /v1/generate`、`POST /v1/debug` | 保留的 C v0.1 接口，当前手机主流程不使用；见 [旧接口说明](docs/model-service-api.md) |

配置 `XH_SERVICE_TOKEN` 后，`/v1/capabilities` 和业务 POST 接口要求 `Authorization: Bearer <服务访问令牌>`。`/health`、`/docs`、`/openapi.json` 不要求鉴权。未配置令牌时只允许通过默认入口在本机监听，执行接口仍拒绝使用；对外监听必须设置令牌。控制台使用的 `/_local/*` 接口由独立内部令牌保护，手机令牌无权读取或操作；正常业务不要调用它们。

`/v1/agent` 请求示例：

```json
{
  "profile": "cloud",
  "role": "reviewer",
  "language": "Python",
  "instruction": "检查生成代码是否符合要求",
  "context": "{\"requirement\":\"输出整数1\",\"previous_stages\":{\"generator\":{\"code\":\"print(1)\"}}}",
  "max_tokens": 2048
}
```

`profile` 只能是 `cloud` 或 `hybrid`；`custom` 由手机直连处理，不发送给 C。`context` 是 **JSON 对象序列化成的字符串**，包含需求、前序阶段等上下文。语言仅支持 `C` / `Python`。客户端不能在请求中另加模型地址、密钥或型号来覆盖电脑配置。

成功响应包含 `request_id`、`role`、`profile`、`provider`、`source`、`model`、`content`、`finish_reason`、`usage` 和 `code_executed` 等字段。`provider` 为 `deepseek` 或 `finetuned_4b`；`content` 是角色结果 JSON 字符串，正常结束统一为 `completed`，模型接口的 `code_executed` 固定为 `false`。手机把来源附在阶段结果中，交给原有历史模块保存。

## 7. 4B 训练完成后如何接入

模型权重放在电脑或推理服务器上，**不放进 APK**。先部署提供 Chat Completions 的推理服务，再填写 `XH_REVIEW_API_BASE_URL` 和 `XH_REVIEW_MODEL_NAME`，两者必须同时填写或同时留空。本机可以使用 `http://127.0.0.1:<推理端口>/v1`，远程服务需 HTTPS；有鉴权时再填写 `XH_REVIEW_API_KEY`。

审查模型应返回 `{"issues":[]}`，或包含 `location`、`evidence`、`reason`、`suggestion` 字符串的意见对象数组。必须评估 C/Python 审查质量、误报、格式和耗时；如果模型或训练数据不适合，应明确报告并调整，不能只因微调成功就强行接入。训练方案见 [交接文档](docs/code-review-finetuning-handoff.md)。

部署后重启 C 服务，在手机“检查电脑配置”，再测试并选择混合协作。配置检查成功不等于推理服务可用，也不等于模型质量合格。

## 8. 检查服务与常见错误

服务启动后，在电脑另一个 PowerShell 中检查回环端口：

```powershell
curl.exe --noproxy "*" --max-time 10 http://127.0.0.1:8765/health
```

随后用手机“检查电脑配置”核对服务令牌和能力。想测试真实模型时，再主动点击“测试调用”；这一步可能消耗额度。

| 表现 / 错误码 | 核对位置 |
| --- | --- |
| 无法连接 | 服务是否仍运行、8765/8000 是否一致、手机使用的地址是否正确、HTTPS 或 USB 转发是否就绪 |
| `unauthorized` | 手机的服务访问令牌是否等于电脑 `XH_SERVICE_TOKEN`；不是 DeepSeek API Key |
| `cloud_not_configured` | `XH_PROVIDER`、官方 HTTPS 地址、模型 ID、API Key 是否配置，并已重启 |
| `review_model_not_configured` | 4B 尚未配置；先用云端协作，部署后再启用混合协作 |
| `upstream_auth_failed` / `upstream_quota_exhausted` | 电脑的模型密钥、模型权限、账户额度；不要通过修改手机服务令牌解决 |
| `wrong_route` / `service_version` | 可能启动了旧 `app.py`，应使用新版 C 入口 |
| `incomplete_output` / `invalid_stage_output` | 输出截断或角色 JSON 不合规；缩短任务，核对模型能力及输出限制 |
| `request_budget_exhausted` | 本次服务进程已达到调用次数上限；先核对调用量与预算，再调整或重启 |
| `runner_disabled` / `runner_token_required` | 检查运行器开关和服务令牌；还需准备 Docker 镜像 |

真实供应商密钥、服务令牌仅放在本机配置，`.env` 已被 Git 忽略。手机接入配置使用 Android Keystore + AES-GCM 加密保存；协作模式不会把电脑供应商密钥下发到手机。本文没有写入任何真实凭据。
