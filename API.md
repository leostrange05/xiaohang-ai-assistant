# API 服务配置

更新：2026-12-06。手机现在只有 **基础模式 / 高级模式**；基础模式的模型方案由电脑管理员按手机分配。日常操作使用仓库根目录 `Xiaohang-Desktop-Console.cmd`。

## 1. 手机和电脑各做什么

| 模式 | 手机操作 | 请求路径 | 谁决定模型 |
| --- | --- | --- | --- |
| 基础模式 | 安装 APK → 接入设置 → 扫码绑定电脑 → 保存基础模式 | 手机 → 电脑服务 → 模型 API | 电脑管理员逐台分配 |
| 高级模式 | 填基础地址和 API Key → 获取模型列表或手填型号 → 保存 | 手机 → 用户指定的模型 API | 手机使用者 |

高级模式的模型调用无需电脑；**编译运行 C/Python 代码仍需绑定电脑并启用 Docker 隔离执行**。模型回答本身不代表代码已运行。

电脑管理员可以为每台手机选择：

| 阶段 | 普通 DeepSeek | DeepSeek + 微调 4B 审查 |
| --- | --- | --- |
| 分析 `analyst` | 电脑 DeepSeek | 电脑 DeepSeek |
| 生成 `generator` | 电脑 DeepSeek | 电脑 DeepSeek |
| 审查 `reviewer` | 电脑 DeepSeek | 微调 4B |
| 修改 `reviser` | 电脑 DeepSeek | 电脑 DeepSeek |
| 调试 `debugger` | 电脑 DeepSeek | 电脑 DeepSeek |

手机只显示管理员分配的方案，不能自行选择或通过伪造请求覆盖。4B 未配置时不能新分配此方案；已有方案的模型失效会明确报错，不自动换回 DeepSeek。

## 2. 同一热点下的日常操作

**电脑：**

1. 电脑连接手机热点（也可以与使用 App 的手机连接同一个热点 / Wi-Fi）。
2. 双击 `Xiaohang-Desktop-Console.cmd`。进入“模型配置”，填写 DeepSeek 官方密钥和真实模型 ID，保存。
3. 进入“手机管理”，选择电脑连接热点的网卡地址（一般为 WLAN / Wi-Fi），选择新手机的默认方案、额度，点击“生成配对码”。控制台自动准备本机证书、启动或重启加密 API。
4. 首次若 Windows 防火墙阻止连接，点击“允许热点访问”，在 Windows 管理员提示中确认。规则仅允许本地子网访问 API 的 Python 程序及指定 TCP 端口；控制台仍只在电脑上可用。
5. 手机扫码后，列表显示已绑定台数、设备名称、最近访问、方案和额度。可直接修改方案与额度后保存，也可重置已用次数、停用 / 恢复、解除绑定。

**手机：**

1. 安装新版 APK，打开“接入设置”（“我的”页面也可进入）。
2. 选择基础模式，填写手机名称，点“扫码绑定电脑”，允许相机权限后扫描控制台二维码。
3. 绑定成功自动加密保存连接和独立凭据，以后不用重复扫码。点“刷新授权 / 检查连接”可查看当前方案和剩余额度。
4. 相机不可用时，电脑复制配对文本，手机点“无法扫码？粘贴配对文本”完成同样的绑定。

不需要把地址或共享令牌写死进 APK。二维码携带当前地址与电脑身份；换热点导致电脑 IP 改变时，重新生成并扫码。同一电脑的已授权手机会保留原方案、额度与已用次数，并更新自己的凭据；卸载 App 或电脑删除设备记录后需要重新授权。

**同一热点通常可行，但并非百分之百保证：** 服务需运行、电脑不能睡眠、防火墙需放行；部分热点或 Wi-Fi 会隔离客户端。选错 VMware / 虚拟网卡地址也会失败。连接问题应先检查热点地址和防火墙，不能靠重复扫码解决网络隔离。

## 3. 高级模式填写内容

不需要导入 JSON 文件。

| 字段 | 示例与说明 |
| --- | --- |
| 接口基础地址 | DeepSeek 官方为 `https://api.deepseek.com`；也支持 `/v1` 前缀。不要包含 `/chat/completions` 或 `/models` |
| API Key | 使用者自己的供应商密钥，只发往其填写的地址 |
| 模型 ID | 填地址与密钥后点“获取模型列表”，下拉选择；也始终可以手动填写 |
| JSON 输出选项 | 兼容站点明确支持该参数时才启用；DeepSeek 官方自动使用 JSON 输出并关闭思考模式 |

支持 OpenAI 兼容的非流式 Chat Completions，包括 DeepSeek 和遵循相同协议的中转站。兼容不等于每家站点都已验收；不支持 Responses / Anthropic 等其他协议。获取列表调用 `/models`，不发生成请求；不支持列表、空列表或报错时仍可手填型号。测试调用会实际生成并可能消耗额度。

高级模式使用系统证书验证；扫码电脑的证书策略不会作用于用户自配 API。

## 4. 控制台、API 和本机文件

| 项目 | 位置 / 含义 |
| --- | --- |
| 控制台 | `http://127.0.0.1:18765`，仅本机；启动脚本自动带入会话授权 |
| 手机 API | 配对后为 `https://电脑热点IP:8765`，二维码自动填入；不要填写 18765 |
| 模型配置 | `model-service/.env`，本机保存，Git 忽略 |
| 设备授权 | `model-service/.console/devices.sqlite3`，保存凭据哈希、方案、额度与最近访问，不保存原始手机令牌 |
| 电脑身份 | `.console/tls/server.pem` 与 `server.key`，必须配套保留；删除或更换身份后手机需要重新扫码 |
| 进程与日志 | `.console/`，Git 忽略；日志不记录代码、提示词、原始配对码或手机密钥 |

二维码为高强度随机一次性凭据，5 分钟有效；生成新码、关闭配对窗口、退出控制台都会使相应待用配对码失效。它和复制的配对文本具有同样的授权能力，不应公开录制或发送给无关人员。录屏模式隐藏配对码生成、密钥配置和令牌复制，设备管理和调用记录仍可显示。

连接通过 HTTPS 加密。App 在扫码时记录电脑证书 SHA-256 指纹，之后严格检查该指纹及证书有效期；不要求用户安装根证书，也不会全局忽略证书错误。相机扫码应来自自己信任的电脑控制台。手机凭据与高级模式 API Key 使用 Android Keystore + AES-GCM 保存，不参与应用备份、不写入任务记录。

`XH_SERVICE_TOKEN` 现在是**本机维护令牌**，供控制台测试和旧维护脚本使用，权限高于单台手机；不能发给手机使用者，也不放进二维码或 APK。首次开启设备配对会轮换旧共享令牌，旧手机需重新扫码。更新维护令牌不撤销手机授权；解除手机授权请在设备列表操作。`/_local/*` 还另有独立内部控制令牌。

“最近访问”表示最后一次已认证的请求，不是实时在线检测。默认每台手机 100 次，完整四阶段至少 4 次；模型请求与主动代码执行各计 1 次，进入执行后的失败也计数。未配置模型、鉴权或旧方案拒绝不计入。额度重启后保留；“重置已用”才会清零。另有每个 API 进程的模型调用总上限，见下表。管理员调整模型方案或停用 / 恢复会更新授权版本，旧任务需重新开始；历史和失败重试也会核对前序版本，防止混用。

控制台和 API 是独立进程。停止 API 后仍能管理配置；关闭浏览器标签页不会退出服务。左下“退出控制台”会停止它自己启动的 API，不会终止其他占用端口的程序。取消操作会停止 API，已发往供应商的请求仍可能计费。

## 5. 电脑模型配置项

日常通过界面填写。控制台启动的服务以 `.env` 为准，不采用终端遗留的 `XH_*` 覆盖；修改模型参数需保存后重启。设备方案、停用、额度和解除绑定直接生效，无需重启。

| 配置项 | 含义 |
| --- | --- |
| `XH_PROVIDER` | 控制台自动设定；真实模型为 `openai_compatible`，未选型号时为 `mock` 且基础模式不可生成 |
| `XH_API_BASE_URL` | 电脑的 DeepSeek 官方 HTTPS 基础地址，主机必须是 `api.deepseek.com` |
| `XH_MODEL_NAME` / `XH_API_KEY` | 官方模型 ID / 密钥，基础模式不下发给手机 |
| `XH_SERVICE_TOKEN` | 本机维护令牌，由控制台自动生成；与供应商密钥、手机独立凭据不同 |
| `XH_THINKING_MODE` | 建议 `disabled`；还支持 `enabled` / `omit` |
| `XH_JSON_MODE` | DeepSeek 建议 `true`，服务仍会校验返回内容 |
| `XH_REQUEST_TIMEOUT_SECONDS` | 默认 60 秒，上限 300；手机读取超时 90 秒，建议不超过 90 |
| `XH_MAX_OUTPUT_TOKENS` | 配置示例 2048，有效范围 64–8192；与请求上限取较小者 |
| `XH_MAX_REQUESTS` | 每次 API 进程最多尝试的模型调用数，默认 100，失败也计入，重启重置 |
| `XH_MAX_CONCURRENT_REQUESTS` | 模型并发数，默认 2，可设 1–32 |
| `XH_TRUST_ENV` | 默认 `false`；确需继承正确代理时启用，并保留本机 `NO_PROXY` |
| `XH_REVIEW_API_BASE_URL` / `XH_REVIEW_MODEL_NAME` | 4B 推理基础地址 / 型号，必须同时填写或同时留空 |
| `XH_REVIEW_API_KEY` | 4B 推理服务可选密钥 |
| `XH_REVIEW_JSON_MODE` | 4B 服务确实支持 JSON 输出参数时才启用 |
| `XH_RUNNER_ENABLED` | 允许隔离执行，默认 `false`，还需 Docker 与运行镜像 |

电脑本机 4B 推理地址可用 `http://127.0.0.1:端口/v1`；远程推理需 HTTPS。权重放在电脑或推理服务器，**不放进 APK**。此控制台不下载、训练或启动模型。训练完成后先部署推理接口、测试 C/Python 审查质量和严格 JSON 输出，再在“手机管理”分配给对应手机；其余阶段继续用电脑 DeepSeek。训练交接见 [微调说明](docs/code-review-finetuning-handoff.md)，不合适的模型 / 数据必须明确报告，不能强行接入。

## 6. 安装与维护

当前电脑已有虚拟环境。换电脑或更新依赖时，在仓库 `model-service` 目录的 **Windows PowerShell** 执行：

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-lock.txt
```

不同平台或锁定版本无法解析时使用 `requirements-dev.txt`。随后双击根目录启动脚本即可。更换控制台 / API 端口时，先退出旧控制台，再在同一目录运行：

```powershell
.\start-console.ps1 -Port 18765 -ApiPort 8766
```

手动维护入口仍是 `python -m xiaohang_service --port 8765`，默认仅本机 HTTP，不启用扫码；不要把它当成上述加密配对入口。配对 CLI 还必须传证书 / 私钥路径、`XH_DEVICE_DB` 与维护令牌，通常由控制台自动管理。旧 `python app.py` 及执行器保留，仅供旧协议维护。

Docker 只用于代码编译运行。在“手机管理”展开运行环境，检查或启动 Docker、准备镜像，再在模型配置中开启隔离执行并重启。旧执行器实现和隔离限制保持不变。

## 7. 接口协议（交接给开发者）

| 方法 | 用途 |
| --- | --- |
| `GET /health` | 进程健康，不代表上游模型可用 |
| `POST /v1/pair` | HTTPS；一次性 `code`、手机 `name`、可选 `existing_token`，返回独立 `device_token` 与设备策略 |
| `GET /v1/device` | 手机 Bearer 凭据；返回设备 ID、方案、版本、额度和模型配置状态 |
| `GET /v1/capabilities` | 兼容能力检查；手机凭据还返回 `assigned_profile`、`policy_version`、`device_id` |
| `POST /v1/agent` | 单个阶段；基础模式传 `profile=managed` 与本任务的 `policy_version` |
| `POST /v1/execute` | 编译运行 C/Python；同样使用手机凭据与授权版本，计入设备额度 |
| `POST /v1/generate`、`POST /v1/debug` | 旧维护接口，不向手机凭据开放，防止绕过路由和额度 |
| `GET /docs`、`GET /openapi.json` | 维护接口定义，不包含密钥 |

请求示例：

```json
{
  "profile": "managed",
  "policy_version": 1,
  "role": "reviewer",
  "language": "Python",
  "instruction": "检查代码是否符合要求",
  "context": "{\"requirement\":\"输出整数1\",\"code\":\"print(1)\"}",
  "max_tokens": 2048
}
```

`context` 是 JSON 对象序列化的字符串。服务端按手机凭据读取数据库中的方案，忽略手机提交的 `cloud/hybrid` 选择。授权版本不同返回 409，不继续旧任务。维护令牌仍可显式传 `cloud/hybrid` 做控制台测试。

响应的 `profile` 是实际 `cloud/hybrid`；`provider` 为 `deepseek/finetuned_4b`，并含 `device_id/policy_version`、角色、模型名、结果与用量。`content` 沿用已有角色 JSON 字段，`code_executed=false`。Android 接入层验证来源与策略，记录 `_xh_meta`，原 D 历史模块原样保存；四阶段调度继续复用 B。

电脑控制台的 `/api/pairing`、`/api/grants/{id}` 等管理端点只允许本机、正确 Host/Origin 和控制台会话令牌。手机的 API 端口没有设备管理接口。

## 8. 排错与验证边界

| 提示 | 处理 |
| --- | --- |
| 无法连接 | 检查电脑服务、热点网卡地址、睡眠、防火墙、热点是否隔离设备；换网后重新扫码 |
| 配对码无效 / 已过期 | 电脑重新生成，一码仅供一台手机；核对手机时钟 |
| `certificate_rejected` | 电脑证书改变 / 过期或连接被替换，核对可信电脑后重新扫码，不关闭证书验证 |
| `device_disabled` / `device_revoked` | 管理员恢复设备，或重新生成配对码授权 |
| `policy_changed` | 管理员更换方案，回到新建任务重新跑四阶段 |
| `device_quota_exceeded` | 在电脑为该设备提高额度或重置已用次数 |
| `model_not_configured` / `cloud_not_configured` | 补齐电脑的真实模型配置并重启 |
| `review_model_not_configured` | 4B 未部署，管理员可先分配普通 DeepSeek |
| `request_budget_exhausted` | 本次服务总调用数到上限，核对预算后调整或重启；设备额度不会随之重置 |
| `upstream_auth_failed` / `upstream_quota_exhausted` | 检查电脑供应商账户，不要修改手机凭据 |
| `incomplete_output` / `invalid_stage_output` | 模型截断或阶段 JSON 不合规，核对模型能力、任务长度和输出上限 |
| `runner_disabled` | 开启隔离执行并准备 Docker 镜像 |

本轮使用隔离临时配置、固定上游替身验证二维码解码、真实 HTTPS 配对、四阶段路由、额度、停用、撤销、方案变更与界面操作，未调用付费模型。真实安卓相机 / 热点 / Windows 管理员放行、真实 DeepSeek 与微调 4B 的联调仍需设备和模型就绪后完成。自动测试不能替代这部分验收。

代码仍在主分支工作区；提交、推送由 Apsis 自己完成。`.env`、`.console/`、模型和 APK 不应提交。
