# 模型与隔离执行服务

**新版接入入口：** 在 Windows PowerShell / 本目录执行 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\start-console.ps1` 打开电脑控制台，生成 HTTPS 配对码，手机扫码后由电脑逐台分配模型。高级模式可直接使用自己的 API。配置与协议见 [电脑控制台](../docs/local-console.md) 和 [接口说明](../docs/interface-draft.md)。下面保留同学原标准库入口 `python app.py` 和隔离执行器的旧用法；旧入口不提供扫码或设备授权。新版复用原执行器，需要 `XH_RUNNER_ENABLED=true` 才开放执行。

Python 标准库实现的本地服务，接收安卓端的角色请求，调用可配置的 OpenAI 兼容聊天接口；模型 API 密钥只放在服务端。默认监听 `127.0.0.1:8765`，不包含模型密钥或任何默认真实模型。

## 启动

需要 Python 3.10+。在当前目录的 PowerShell 会话中设置以下环境变量，再运行 `python app.py`：

```powershell
$env:XH_MODEL_URL = 'https://服务商的完整聊天接口地址/v1/chat/completions'
$env:XH_MODEL_NAME = '模型名称'
# 在本机安全地设置 XH_MODEL_API_KEY，不要提交或发送给其他人。
# 需要隔离执行时，还需设置一个自行生成的 XH_SERVICE_TOKEN。
python app.py
```

`XH_MODEL_URL` 必须是完整的 HTTPS 聊天接口 URL；服务商需支持 `model`、`messages` 请求和 `choices[0].message.content` 响应。请根据服务商文档核对具体地址、模型名、费用及限额。`XH_MODEL_API_KEY` 和 `XH_SERVICE_TOKEN` 在服务启动前通过本机安全方式设置，不写入源码或 APK。

如果只需先验证隔离执行，可以不设置模型相关变量，在启动服务前运行 `$env:XH_SERVICE_TOKEN = Read-Host '输入自设服务访问令牌'`。应用中的服务访问令牌需与之相同；此时模型阶段会明确提示未配置，但可按[安卓说明](../android-app/README.md)运行预置课程代码。不要把令牌、模型密钥或服务环境变量文件提交到仓库。

可用 `XH_MAX_TOKENS` 设置每次请求的最大输出 token（默认 2048，允许 128–8192），`XH_MAX_MODEL_CALLS` 设置单次服务进程最多调用次数（默认 100，允许 1–10000；失败请求也计数，重启进程后重置）。服务同时最多处理两个模型请求；这些限制不能替代服务商侧的预算和额度设置。

默认仅本机访问。安卓模拟器的调试版可以通过 `http://10.0.2.2:8765` 访问宿主机回环服务；真机或其他机器应使用经 HTTPS 反向代理保护的服务地址。若设置 `XH_HOST` 为非回环地址，服务要求配置 `XH_SERVICE_TOKEN`；请勿将未经保护的本服务或 Docker 守护进程暴露到公网。

## 隔离执行

启动 Docker Desktop，然后在仓库根目录构建一次镜像：

```powershell
docker build -t xiaohang-runner:local model-service/runner
```

构建镜像需要下载基础镜像和 C 编译器。启动服务前还须设置 `XH_SERVICE_TOKEN`；在安卓“我的”页面填入相同的**服务访问令牌**。令牌仅在应用进程内保存，不是模型 API 密钥。未配置令牌时执行接口保持关闭；模型请求在仅本机监听时可以不使用令牌。

用户主动点击运行后，服务以一次性容器执行 C 或 Python，不挂载宿主目录、不联网、非 root、只读根文件系统，并限制 CPU、内存、进程数、临时空间、输出量和总时间。C 的编译和运行共用时间限制；程序输入通过一次性标准输入提供，不支持交互式会话。容器属于课程演示级隔离，不等同于抵御所有恶意代码的虚拟机；不要作为公开的多用户代码执行服务部署。

## 接口与验证

- `GET /health`：服务状态和模型配置是否存在，不返回密钥。
- `POST /v1/agent`：角色、语言、指令、任务上下文；返回结构化角色结果和模型结束原因。
- `POST /v1/execute`：语言、代码及标准输入；返回输出、退出码、状态和限制。
- `XH_SERVICE_TOKEN` 已设置时，所有接口均需 `Authorization: Bearer <令牌>`；执行接口无令牌配置时拒绝使用。

正常请求调用真实配置的模型，不自动回退到模拟结果。测试使用测试替身，不代表模型效果或真实调用已验证。

```powershell
python -m unittest discover -s tests -p test_service.py -v
$env:XH_RUN_DOCKER_TESTS = '1'
python -m unittest discover -s tests -p test_service.py -v
```

第二次测试需要已运行的 Docker 和已构建的镜像，覆盖 C/Python 执行、编译错误、超时、输出上限和网络隔离。
