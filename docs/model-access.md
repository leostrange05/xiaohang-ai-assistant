# 三种模型接入方式与本地集成

更新：2026-12-06。本地 `main` 已整合同学 `0da6d83` 与接入实现 `2352195`；本轮新增的模型列表选择改动尚未提交、推送。此文是当前接入说明，早期 v0.1 接口文档仅作兼容参考。

## 手机端如何选择

应用顶部新增“接入设置”，不需要导入 JSON 文件。原有任务、代码、运行、历史页面继续使用。

| 名称 | 请求路径 | 手机填写什么 | 各阶段模型 |
| --- | --- | --- | --- |
| 自主接入 | 手机 → 用户的模型 API | 接口基础地址、模型 ID、API Key | 用户填写的模型完成四阶段及调试 |
| 云端协作 | 手机 → 电脑 C 服务 → DeepSeek 官方 | 电脑服务基础地址、服务访问令牌 | 电脑配置的 DeepSeek |
| 混合协作 | 手机 → 电脑 C 服务 → DeepSeek / 微调 4B | 同上；先“检查电脑配置” | 只有 `reviewer` 用 4B；分析、生成、修改、调试仍用电脑 DeepSeek |

自主接入的 DeepSeek 基础地址填 `https://api.deepseek.com`，也支持带 `/v1` 的基础地址；模型 ID 按账号当前可用型号填写，不把网页上的产品名称当作 API ID。API Key 是供应商密钥。“电脑服务访问令牌”是 C 自行设置的另一个值，二者不能混用。

自主接入现支持 **获取模型列表 → 下拉选择**，模型框同时保留手动填写。填写地址和 API Key 后即可获取列表，不必先填写模型 ID；请求直接发往供应商的 `/models`。修改地址或密钥会清空旧列表，刷新不会覆盖原来的模型 ID。列表不支持、为空或请求失败时可继续手填；获取列表不触发生成，最终可用性由“测试调用”确认。详细操作见 [API.md](../API.md#自主接入)。

自主接入也支持 OpenAI 兼容的中转地址，保留 `/v1` 等路径前缀，自动拼接 `/chat/completions`。不要填写完整的聊天接口路径。普通兼容站点默认不发送 DeepSeek 专有参数；确实支持 `response_format` 时才勾选 JSON 输出。这里只支持非流式 Chat Completions，不支持 Responses、Anthropic 等其他协议；具体中转站仍需单独验证。

DeepSeek 官方直连会发送 `thinking.type=disabled`、`response_format.type=json_object`，仅接收最终 `content`。截断、空答案、格式不合规均报错，不自动重试。参考 [DeepSeek Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion/)、[思考模式](https://api-docs.deepseek.com/guides/thinking_mode/)、[JSON 输出](https://api-docs.deepseek.com/guides/json_mode/)。

“检查电脑配置”只检查配置是否存在，不证明模型可用；“测试调用”会真的调用一次当前模型并可能消耗额度。混合协作未配置 4B 时暂不可选；若服务运行中失效，会停止并报错，不会悄悄改用 DeepSeek 审查。

配置通过 Android Keystore + AES-GCM 加密保存到不参与备份的私有目录，密钥不写入任务记录。每次任务使用一份配置快照；运行中不能通过新设置切换模式。“本任务来源”显示每阶段的模式和模型，旧历史记录没有来源时明确提示。模型名优先使用上游响应中的 ID，缺失时记录请求配置的 ID，不表示已独立验证模型身份。

自主接入的模型调用不需要电脑；**编译运行代码仍需电脑的隔离执行服务**。API 请求只产生模型回答，不等于代码已运行或通过测试。

## 电脑端使用新版 C 入口

三模式使用 `python -m xiaohang_service`。同学原来的 `app.py`、Docker 执行器和原测试均保留；`python app.py` 是旧独立入口，没有三模式能力声明与来源字段，不能作为本版手机协作模式的服务。两个入口不能同时占用一个端口。

在仓库 `model-service` 目录的 **Windows PowerShell** 中执行；已有虚拟环境、依赖时跳过对应步骤：

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-lock.txt
if (!(Test-Path -LiteralPath '.env')) { Copy-Item -LiteralPath '.env.example' -Destination '.env' }
```

在本机编辑 `.env`，设定以下字段。尖括号内容必须替换；真实密钥不发聊天、不提交 Git。默认示例保持 mock 和空密钥，不会自动产生真实调用。

```dotenv
XH_PROVIDER=openai_compatible
XH_API_BASE_URL=https://api.deepseek.com
XH_MODEL_NAME=<账号可用的模型ID>
XH_API_KEY=<DeepSeek官方密钥>
XH_SERVICE_TOKEN=<自行生成的电脑服务访问令牌>
XH_THINKING_MODE=disabled
XH_JSON_MODE=true
XH_MAX_OUTPUT_TOKENS=2048
XH_REQUEST_TIMEOUT_SECONDS=60
XH_MAX_REQUESTS=100
XH_MAX_CONCURRENT_REQUESTS=2
XH_TRUST_ENV=false

XH_REVIEW_API_BASE_URL=
XH_REVIEW_MODEL_NAME=
XH_REVIEW_API_KEY=
XH_REVIEW_JSON_MODE=false
XH_RUNNER_ENABLED=false
```

`XH_API_BASE_URL` 是基础地址，区别于旧入口的完整地址 `XH_MODEL_URL`；新版读取 `XH_API_KEY`，不读取旧名 `XH_MODEL_API_KEY`。环境变量优先于 `.env`，不要让旧终端变量覆盖刚编辑的设置。修改配置后重启服务。

```powershell
.\.venv\Scripts\python.exe -m xiaohang_service --port 8765
```

显式使用 8765 与安卓现有默认值一致；不带参数时 C 模块仍默认 8000。`/health` 只证明进程可达；`/v1/capabilities` 需要服务令牌，返回配置状态。`/docs` 提供接口定义。云端/混合协作只接受电脑配置的 DeepSeek 官方地址，手机不能覆盖上游地址、密钥或模型 ID。

默认不继承系统代理，避免机器中遗留的代理变量影响服务。确需代理时单独为服务终端正确设置代理和 `NO_PROXY=localhost,127.0.0.1,::1`，再启用 `XH_TRUST_ENV=true`。4B 在本机部署时不要把其请求送到外部代理。

模拟器调试版填写 `http://10.0.2.2:8765`。USB 真机调试可在电脑运行 `adb reverse tcp:8765 tcp:8765`，手机填 `http://127.0.0.1:8765`。跨网络使用可达的 HTTPS 地址；仅处于同一 Wi-Fi 或安装 Tailscale 不会绕过应用的 HTTPS 要求。调试版仅允许 `127.0.0.1`、`localhost`、`10.0.2.2` 的 HTTP，发布版只允许 HTTPS。

## 同学训练完 4B 后

当前审查参数保持空白，没有启动模型下载、训练或推理。训练交接继续参考 [微调交接文档](code-review-finetuning-handoff.md)。模型权重部署在电脑或服务器上，不塞入 APK。

1. 先部署兼容 Chat Completions 的推理服务，再填写 `XH_REVIEW_API_BASE_URL`、`XH_REVIEW_MODEL_NAME`，有鉴权再填写 `XH_REVIEW_API_KEY`。地址与模型 ID 必须同时填写。电脑本机可用 `http://127.0.0.1:<端口>/v1`，远程使用 HTTPS。
2. 确认返回严格的审查对象：`{"issues":[{"location":"位置","evidence":"依据","reason":"原因","suggestion":"建议"}]}`；无问题时 `issues` 是空数组。只支持对应能力时启用 `XH_REVIEW_JSON_MODE`。
3. 用真实 C/Python 样例检查正确性、误报、输出完整度和耗时，不能以接口返回 200 代替模型质量验收。如果微调模型、训练数据或输出协议不适合，应明确报告并调整，不能强行接入。
4. 手机重新“检查电脑配置”，再选混合协作；按阶段核对来源。4B 只承接 `reviewer`，不承担另外三个阶段或 `debugger`。

## 与已有代码怎样拼接

`connections/` 是新增的 Android 接入层，通过现有 `ModelServiceClient` 接口接到同学的 `RealWorkflow`。复用其阶段结果、失败中断、历史 SQLite、代码展示与执行页面。`MainActivity` 加设置入口，`AssistantViewModel` 只替换客户端创建处、去掉自主接入不需要的电脑地址前置检查并记录调试来源。

服务新增 `agent_access.py` 桥接层，复用同学 `app.py` 的角色字段、结果校验和 `sandbox.py` 的隔离执行。原文件保留；旧 C 的 `/v1/generate`、`/v1/debug` 和 Android v0.1 客户端保留为兼容代码，不再用于当前四阶段主流程。

| 接口 | 用途与约定 |
| --- | --- |
| `GET /v1/capabilities` | `protocol=xiaohang-access-v1`，报告 `cloud_configured`、`hybrid_configured`、模型名及 `runner_enabled`，不返回密钥 |
| `POST /v1/agent` | 请求 `role`、`language`、`instruction`、JSON 字符串 `context`、`profile=cloud/hybrid`、可选 `max_tokens` |
| 协作响应 | 统一 `success/request_id/role/source/model/content/finish_reason/usage/code_executed/profile/provider`；`content` 为已有阶段 JSON；`code_executed=false` |
| 来源入库 | 接入层把 `_xh_meta` 加入阶段原始 JSON，已有 `TaskStore` 原样保存，不改数据库结构 |
| `POST /v1/execute` | 沿用现有语言、代码、stdin 请求和执行结果；另需 `XH_RUNNER_ENABLED=true`、服务令牌及 Docker 镜像 |

4B 与 DeepSeek 共用电脑服务的请求总数、并发和超时限制。额度统计是每个服务进程级别，重启会重置；不替代供应商预算。默认不自动重试，用户重试才会产生新调用。电脑服务不保存任务历史，历史仍在手机。

需要运行代码时，按 [原执行器说明](../model-service/README.md#隔离执行) 准备 Docker 和镜像，再开启 `XH_RUNNER_ENABLED`。`/v1/execute` 复用原有隔离约束；三个模式都只在用户主动点击运行时执行。

## 本地验证及未验收项

此前三模式集成验证：后端 **80 项通过、2 项跳过**（实际 Docker 集成），服务及新增测试 Ruff 通过。安卓 **34 项通过**，含 1 项通过本机 HTTP 调用实际 Python 服务的跨语言测试；模型供应商使用固定测试替身，未产生真实 API 请求。Debug APK 构建成功；`lintDebug` 为 0 错误、5 个原有发布/依赖相关警告；Release Manifest 已检查为禁止明文传输。

本次模型列表增量验证：新增 8 项测试，安卓共 **41 项通过、1 项跳过**（未启动 Python fixture 的跨语言测试）。覆盖 GET 路径与密钥、无需预选模型、保留手填型号、不兼容和空列表、无效条目、错误脱敏及拒绝重定向。Debug APK 已重新构建并核对包含新功能，静态检查仍为 0 错误、5 警告；本次没有重新运行未修改的后端，也未执行真实账号查询或真机交互测试。

验证覆盖三种路由、4B 仅审查、前序上下文传递、失败中断、无隐式回退、密钥只发对应端点、来源字段、错误/截断/超时、重定向拒绝与加密数据篡改检测。尚未验证真实 DeepSeek 账户调用、任一真实中转站、微调模型、真机界面/Keystore/历史重启，以及真实 Docker 执行。当前没有已连接安卓设备，Docker 引擎未完成可用性验证。

常规测试：在 `model-service` 运行 `.\.venv\Scripts\python.exe -m pytest -q`；在 `android-app` 运行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。后者默认跳过需显式启动 fixture 的跨语言测试。执行它时，在服务目录设置 `$env:PYTHONPATH=(Get-Location).Path`，运行 `.\.venv\Scripts\python.exe tests\serve_access_fixture.py`，把输出的回环 URL 设置到运行 Gradle 的终端 `$env:XH_CONTRACT_URL`，再执行测试。fixture 不连接模型，用完按 Ctrl+C 停止。

不要提交 `.env`、实验日志、个人部署参数、模型权重或 APK。上述本地文件仍保留，已加入相应忽略规则；最终提交与推送由 Apsis 自行完成。
