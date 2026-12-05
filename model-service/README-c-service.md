# 模型服务（C）

> 本文保留 C 的早期 v0.1 接口与独立测试方法。当前三模式主流程使用 `/v1/agent` 和 `/v1/capabilities`，启动与配置见 [三种模型接入说明](../docs/model-access.md)。只有旧 `/v1/generate`、`/v1/debug` 支持下文 mock 演示；协作主流程未配置真实模型时会明确失败。

负责人：Apsis。Python + FastAPI 的初步实现，提供单阶段模型调用和结构化报错诊断。**默认使用固定模拟结果，可在 A、B、D 尚未完成时独立运行。** 已有通用 Chat Completions 适配器，真实供应商配置及调用验证待完成。

- [C 的计划与当前进展](../docs/c-work-plan.md)
- [HTTP 接口 v0.1](../docs/model-service-api.md)：给 A、B 对接用，仍需组内确认。
- [调试验收案例](examples/debug-evaluation.md)：真实模型接入后逐项填写。

## 1. 本机运行（Windows PowerShell）

要求 Python 3.11 或以上；当前在 Windows、Python 3.13.12 验证。服务本身无需 Android SDK、GPU 或 NPU。

在仓库的 `model-service` 目录执行；本机已有 `.venv` 时跳过创建和安装步骤：

```powershell
Set-Location 'D:\buaa_study\5--third_year_1\ANZHUO\xiaohang-ai-assistant\model-service'
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-lock.txt
.\.venv\Scripts\python.exe -m xiaohang_service
```

默认只监听本机 `127.0.0.1:8000`。按 `Ctrl+C` 停止。无 `.env` 时即可运行模拟模式，不访问外部模型。

- 浏览器打开 `http://127.0.0.1:8000/docs` 可查看、填写及发送接口请求。
- `http://127.0.0.1:8000/health` 检查服务进程及模式；**不代表上游模型可用**。
- `http://127.0.0.1:8000/openapi.json` 提供机器可读接口定义。

在另一个 PowerShell 中进入相同目录，完成两次 HTTP 请求：

```powershell
.\.venv\Scripts\python.exe -X utf8 -m xiaohang_service.smoke
```

程序应显示 `/v1/generate 200`、`/v1/debug 200`，响应中有 `source: mock` 和 `[模拟]`。这些响应只用于联调，不证明真实模型效果。`-X utf8` 避免部分 Windows 终端重定向输出时中文乱码。

## 2. Linux / 服务器运行

在服务器终端进入该服务器上的 `xiaohang-ai-assistant/model-service` 目录执行；路径按实际克隆位置填写：

```bash
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements-lock.txt
.venv/bin/python -m xiaohang_service
```

这是安装方式说明，尚未在用户服务器实测。如果目标平台无法解析当前锁定依赖，可用 `requirements-dev.txt` 安装兼容版本，再运行测试；仅运行服务可安装 `requirements.txt`。锁定文件包含本次验证的运行及开发依赖。

## 3. 配置真实 API

仅在 `.env` 尚不存在时，将 `.env.example` 复制为 `.env`；不要覆盖已有配置。在本机文件中填写密钥，**不要把密钥发到聊天、写入 APK 或提交 Git**。

```dotenv
XH_PROVIDER=openai_compatible
XH_API_BASE_URL=https://供应商域名/实际版本前缀
XH_MODEL_NAME=供应商提供的模型名
XH_API_KEY=仅在本地填写
XH_SERVICE_TOKEN=给组内客户端使用的独立访问令牌
```

上面的地址和名称是占位，不能直接调用。服务在基础地址后追加 `/chat/completions`，因此不要把完整接口路径填进 `XH_API_BASE_URL`。目前发送非流式 `messages`、`model`、`max_tokens`、`temperature`；供应商不支持这些字段或结束标志时，需要调整适配器。没有承诺兼容所有 API。

**DeepSeek 官方是首版优先验证的供应商（2026-12-05 确认）。** 官方基础地址为 `https://api.deepseek.com`，使用 OpenAI 格式的 Chat Completions。模型名必须填账户实际可用的准确 ID；当前官方文档列出 `deepseek-flash`、`deepseek-v4-pro`，不是本项目强制的默认型号。[官方入口](https://api-docs.deepseek.com/)

在本地 `.env` 中按下面的配置补齐；密钥和模型名仍需实际填写，不能把占位说明直接用于调用：

```dotenv
XH_PROVIDER=openai_compatible
XH_API_BASE_URL=https://api.deepseek.com
XH_MODEL_NAME=填写账户可用的准确模型ID
XH_API_KEY=仅在本地填写真实密钥
XH_THINKING_MODE=disabled
XH_JSON_MODE=true
```

初次联调建议显式关闭思考模式，让有限的输出预算优先用于最终答案；这不是审查质量已验证最佳的配置。官方目前默认开启思考模式，`reasoning_content` 与最终 `content` 分开返回；本服务只把最终答案交给下一阶段，只有思考内容时会报空结果。JSON 模式也可能返回全空格，已有检查会拒绝这种结果。[思考模式](https://api-docs.deepseek.com/guides/thinking_mode/)、[JSON 输出说明](https://api-docs.deepseek.com/guides/json_mode/)

**后续接中转站：** 使用中转站提供的基础地址、它自己的 Key 和模型 ID，例如基础地址 `https://relay.example/gateway/v1` 会请求 `/gateway/v1/chat/completions`。不要把 DeepSeek 官方 Key 默认发送给中转站。只有对方明确支持相应扩展时才启用 `XH_THINKING_MODE` 或 `XH_JSON_MODE`；通用模式默认不发送这两种扩展字段。只支持 Responses、Anthropic Messages、特殊签名或不同响应格式的站点需要另写适配，不能因为宣传“支持 OpenAI”就保证全部功能可用。

目前已用模拟 HTTP 上游验证官方基础路径、带前缀的中转路径、鉴权、思考开关、最终答案解析、缓存用量扩展、JSON 调试、空白输出及错误处理。**这不是使用真实 DeepSeek 账户完成的实连结果；手机直连和三种来源切换也尚未实现。**

保存后重启服务。验证真实 API 时使用：

```powershell
.\.venv\Scripts\python.exe -X utf8 -m xiaohang_service.smoke --allow-real
```

这会发送两次真实模型请求，可能计费；脚本从同一 `.env` 读取服务令牌。此后再按调试验收案例检查结果质量，HTTP 200 只代表协议及格式通过。

| 配置 | 默认值 | 作用 |
| --- | --- | --- |
| `XH_PROVIDER` | `mock` | `mock` 或 `openai_compatible`；真实调用失败不会回退到模拟模式 |
| `XH_API_BASE_URL` / `XH_MODEL_NAME` | 空 | 真实模式必须配置 |
| `XH_API_KEY` | 空 | 服务端上游凭据；无鉴权的自建端点可留空 |
| `XH_SERVICE_TOKEN` | 空 | 客户端访问本服务的独立令牌；配置后两个 POST 接口均要求 Bearer 鉴权 |
| `XH_REQUEST_TIMEOUT_SECONDS` | `60` | 一次模型调用的总超时，最大 300 秒 |
| `XH_MAX_OUTPUT_TOKENS` | `1024` | 服务端输出上限；实际取请求值与此值的较小者 |
| `XH_MAX_REQUESTS` | `100` | 当前进程允许的模型调用尝试数，失败尝试也计入 |
| `XH_MAX_CONCURRENT_REQUESTS` | `2` | 同时处理模型请求数；超出立即返回忙碌，不排队 |
| `XH_TRUST_ENV` | `false` | 是否采用 HTTPX 支持的代理及证书环境配置 |
| `XH_JSON_MODE` | `false` | 调试请求是否额外发送 `response_format: json_object`；须确认供应商支持 |
| `XH_THINKING_MODE` | `omit` | `omit` 不发送扩展字段；`disabled/enabled` 显式发送 `thinking.type`，仅用于确认支持该字段的供应商 |

环境变量优先于 `.env`。默认不继承系统代理，避免旧的 `HTTP_PROXY/HTTPS_PROXY` 影响模型调用。如果供应商需要代理，请在**启动服务的终端进程**中设置有效代理及 `XH_TRUST_ENV=true`；无需更改全局 Git 配置。`pip` 安装依赖的代理不受该配置控制。

次数和并发限制只在单个进程内有效，重启会清零；不是账户金额上限。初版按默认单进程运行，实际费用还要结合供应商预算、输入长度和 token 用量控制。服务不会自动重试，客户端也应避免无上限重试。

## 4. 给 A、B 联调

A 的网络层连接本服务，B 决定角色、指令、上下文和调用顺序。先使用 `source=mock` 的结果完成界面和流程，再切换真实模型。

需要跨设备联调时，在本地配置 `XH_SERVICE_TOKEN` 后执行：

```powershell
.\.venv\Scripts\python.exe -m xiaohang_service --host 0.0.0.0 --port 8000
```

客户端填写运行服务的电脑在组内网络上的实际 IP；`0.0.0.0` 是监听地址，不是客户端访问地址。程序会拒绝未设令牌的对外监听。模拟器或真机的网络可达性、Android 开发环境的 HTTP 配置由 A 联调；默认命令只适合本机访问。该启动方式适用于受控组内网络，公网部署另需 HTTPS 和部署配置。

客户端请求头：`Authorization: Bearer <XH_SERVICE_TOKEN>`，不要使用供应商密钥。接口错误时保存 `request_id` 便于定位；不要把错误对象当作下一阶段输入。

## 5. 测试与结构

在 `model-service` 目录的 PowerShell 执行：

```powershell
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m ruff check .
.\.venv\Scripts\python.exe -m ruff format --check .
```

测试使用内存中的模拟上游，禁止真实网络调用，不产生模型费用。2026-12-01：44 项通过，Ruff 检查通过，本地带令牌的模拟 HTTP 请求通过。当前测试依赖有一条 Starlette 对 HTTPX TestClient 的弃用提示，不影响本次测试；后续升级依赖时一并调整。

```text
xiaohang_service/
  app.py          路由、服务鉴权、统一业务错误、请求 ID
  config.py       环境配置与启动校验
  schemas.py      请求、响应、调试结构
  providers.py    固定模拟输出、Chat Completions 适配
  prompts.py      通用阶段约束和 C 的调试提示词
  service.py     次数/并发/超时控制、结果校验
  __main__.py     启动入口
  smoke.py        独立 HTTP 联调脚本
tests/            不调用真实模型的自动测试
examples/         请求 JSON 与待执行的真实调试验收案例
```

当前不执行用户代码，不判断代码实际通过测试，不实现 Android 四阶段调度或历史存储。真实供应商适配、模型质量、手机联调和服务器部署仍待验证。
