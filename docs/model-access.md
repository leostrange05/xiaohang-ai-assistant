# 基础 / 高级模式与电脑授权

更新：2026-12-06。本轮基于主分支 `9568b0f`，工作区修改由 Apsis 自行提交、推送。日常配置与操作见 [电脑控制台](local-console.md)，协议见 [接口说明](interface-draft.md)。

## 用户路径

手机“接入设置”和“我的”共用一个入口，仅显示基础 / 高级两种模式。

- 基础模式：扫描电脑一次性二维码，自动保存地址、电脑证书指纹和独立凭据。模型方案由电脑按手机分配，手机只读显示；不把共享令牌或供应商密钥放进 APK。
- 高级模式：用户填写 OpenAI 兼容基础地址 / API Key，可获取模型列表后下拉选择或手填型号。模型请求从手机直接发出，不经过电脑。高级模式需要执行代码时仍可绑定电脑。
- 电脑可分配 `cloud`（全部 DeepSeek）或 `hybrid`（仅 reviewer 用 4B，其他阶段和 debugger 继续 DeepSeek）。4B 未配置时不能新分配；运行失败不自动换模型。

DeepSeek 官方基础地址 `https://api.deepseek.com`；支持 `/v1` 前缀。非官方兼容站点只使用通用 Chat Completions 参数；JSON 参数需确认支持。官方接口自动关闭思考并请求 JSON。不同中转站仍需实际账号测试。

## 代码边界

- Android `connections/` 实现模式、模型列表、二维码扫描 / 粘贴、证书校验、加密存储、策略检查与来源标记。扫描使用 JourneyApps ZXing，最低 API 24；相机非必需，保留粘贴入口。
- `AssistantApp` 只新增可选设置页面与入口回调，原设置页仍保留作旧入口兼容。原任务、四阶段调度、历史数据库和运行器逻辑继续复用，不重写同学模块。
- `AccessClientFactory` 为任务建立配置快照，基础模式首次请求加载设备策略；同一流程缓存版本。前序结果中的 `_xh_meta` 也参与版本检查，防止失败重试 / 历史恢复时混用方案。
- `xiaohang_service/devices.py` 通过 SQLite 原子事务管理一次性配对码和独立设备授权。原始凭据不落库；设备方案 / 额度 / 停用直接生效。
- API `authorize` 识别维护令牌和设备令牌；配对与设备请求必须 HTTPS。手机凭据不能调用旧 generate/debug 或管理端点。
- 服务端强制将请求 profile 设为该设备分配的值，检查 policy_version，原子预占额度，再交给已有角色接口。审查才可能使用 4B。
- 控制台 `runtime.py` 管理子进程、二维码、证书、设备管理和本地网络放行操作；`tls.py` 保存稳定的本机证书身份。既有启动 / 停止 / 取消、模型配置、ADB、Docker 功能保留。

没有改动同学的 `model-service/app.py`、`sandbox.py`、`runner/`、原测试、Android `workflow/` 与 `data/`。阶段结果仍由原校验器检查，`_xh_meta` 由历史模块原样保存。

## 配对与策略约定

二维码包含 type/version、HTTPS base_url、certificate_sha256、随机 code、expires_at。默认有效期 5 分钟、一次使用；生成新码或关闭窗口会作废旧码。再次扫描同一证书身份的电脑时可带现有设备凭据，更新地址和令牌但保留授权与额度。

App 每次电脑连接都核对精确证书指纹与有效期，重定向拒绝；此校验只作用于扫码电脑，用户 API 仍使用系统证书验证。自定义信任管理器经过错误证书 / 过期证书 / 真实 HTTPS 测试，针对性抑制通用 lint 提示，不是忽略证书校验。

基础模式请求 `profile=managed`、`policy_version`；响应返回实际 `profile=cloud/hybrid`、`device_id/policy_version` 与来源。管理员变更方案后旧任务返回 409，需要从新任务重跑四阶段。高级模式无需调用设备策略接口即可生成。

手机额度跨服务重启保存，模型请求和代码执行各计 1 次；进入处理后的失败也计入，无自动重试。模型调用还受原有进程总额度与并发限制。额度不替代供应商账单控制。

## 同学完成 4B 微调后

训练方案见 [微调交接](code-review-finetuning-handoff.md)。模型权重部署在电脑 / 推理服务器，不塞入 APK。

1. 部署支持 Chat Completions 的推理接口，再在控制台填 4B 基础地址、型号和可选密钥。
2. 模型应返回 `{"issues":[]}` 或含 location/evidence/reason/suggestion 字符串的意见数组。
3. 实测 C/Python 正确性、误报、输出格式和耗时；模型或训练数据不合适必须明确报告和调整，不能强行接入。
4. 保存配置、重启、测试审查调用后，在“手机管理”给目标手机分配 4B 方案。其余阶段继续用电脑 DeepSeek。

## 自动验证

在 `model-service` 的 Windows PowerShell：

```powershell
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m ruff check xiaohang_service xiaohang_console tests/test_device_pairing.py tests/serve_pairing_fixture.py
```

在 `android-app`，准备 JDK 17、Android SDK 与现有 Gradle 环境：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

默认跳过 2 项需 Python 服务的跨端测试。运行它们时，在两个 **model-service PowerShell 终端** 分别启动：

```powershell
$env:PYTHONPATH = (Get-Location).Path
.\.venv\Scripts\python.exe tests\serve_access_fixture.py
```

```powershell
$env:PYTHONPATH = (Get-Location).Path
.\.venv\Scripts\python.exe tests\serve_pairing_fixture.py --metadata .console\pairing-fixture.json
```

在 Gradle 终端设置 `XH_CONTRACT_URL` 为第一个脚本打印的 HTTP 地址，`XH_PAIRING_FIXTURE` 为第二个脚本元数据文件的**绝对路径**，再运行 `:app:testDebugUnitTest --rerun-tasks`。测试使用本机临时 HTTPS 身份、固定模型替身，包含真实 QR 解码、配对、完整四阶段、管理员换方案后旧任务拒绝、新任务采用新策略；不会连接真实模型。使用完在两个 fixture 终端 Ctrl+C 关闭。

已进行浏览器管理操作检查、服务与安卓自动验证、APK 构建及 lint。真机相机 / 热点、系统管理员放行、真实模型 / 中转站与 Docker 真执行仍需实际环境验收。不要提交 `.env`、`.console/`、模型或 APK。
