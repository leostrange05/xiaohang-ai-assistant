# 本机代码审查基线

本目录用于评估第 3 阶段“代码审查”。同学负责微调，Apsis 负责部署；此处使用尚未经本项目微调的模型。Android 内部模块方案尚未实施，本目录提供电脑上独立运行的模型 API。

## 当前部署方式

- 模型：`Qwen/Qwen3-4B-Instruct-2507` 的 Unsloth `Q4_K_M` GGUF 量化版本，约 2.5GB。
- 运行器：llama.cpp `b13004`，Windows x64 Vulkan；本机指定 `Vulkan1`（RTX 5070 Ti Laptop）。
- 原始 BF16 下载过慢，本轮改用量化版以先完成部署和效果验证。结果不能等同于 BF16 模型表现。
- 下载地址、文件大小、发布者和 SHA256 见 `deployment.json`。ModelScope 下载文件与 Hugging Face 发布文件的 SHA256 对齐。
- 权重位于工作区 `local-models`，运行器位于 `local-runtime`，不在 Git 仓库内。
- 只监听 `127.0.0.1:18081`；当前没有开放手机访问。上下文上限 8192 token，单请求运行。

## 启动和停止

Windows PowerShell，进入仓库 `model-service` 目录。运行器和权重下载完毕后：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\start-local-qwen.ps1
```

后台启动，模型加载需要等待。聊天页面：`http://127.0.0.1:18081`；API 基础地址：`http://127.0.0.1:18081/v1`；模型名：`Qwen/Qwen3-4B-Instruct-2507`。接口为 Chat Completions，单独的本机模型服务无需供应商密钥。

停止并释放显存：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\stop-local-qwen.ps1
```

脚本记录并核对进程 ID、启动时间和可执行文件后停止。没有配置系统开机自启。

## 评估方法

```powershell
.\.venv\Scripts\python.exe -X utf8 -m local_review.evaluate --metadata local_review/deployment.json --output local_review/results/review-new-run.json
```

需要本项目原有 Python 开发依赖及 Java 17。不要覆盖旧结果，选择新的输出文件名。

`cases.json` 有 12 个手工构造的短代码样例：8 个带已知缺陷，4 个正确对照。先执行这些固定样例和断言验证标签，再将需求与带行号的代码交给模型。正确答案、测试断言和缺陷标签不会传给模型。

模型只进行静态审查，它生成的内容不会执行。程序检查 HTTP、JSON 格式及“是否有问题”的粗略一致性；具体问题是否找对、建议是否合理、是否误报，需要另行阅读原始结果核对。固定样例通过断言只支持这些样例的已知标签，不证明任意输入均正确。

默认使用 `temperature=0.7`、`top_p=0.8`、服务端 `top_k=20`、`min_p=0`、`seed=42`，输出上限 1536 token。记录响应原文、结束原因、token 数与耗时，不隐藏截断或格式失败。评估集很小且覆盖典型错误，不能据此宣称真实项目审查准确率。

后续比较微调效果时，保持同一组独立测试案例、提示词、采样参数及部署精度。训练集不得包含这些测试样例或其简单改写。
