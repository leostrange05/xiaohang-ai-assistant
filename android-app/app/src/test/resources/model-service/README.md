# C 接口的模拟响应样本

`generate.json` 与 `debug.json` 于 2026-12-05 通过本仓库 FastAPI `TestClient`、显式 `provider="mock"` 和 `_env_file=None` 生成。只将随机 `request_id` 固定为 `contract-generate` / `contract-debug`，没有调用模型或执行代码。

生成请求为 `role=generator`、`language=Python`、`instruction="Write a function"`、`context="original context"`、`constraints=["Use standard library"]`；调试请求为 `language=Python`、`code="    print(values[1])\n"`、`error_message="IndentationError: unexpected indent"`。其余参数使用服务默认值。

网络测试用本机 HTTP 服务器返回这些样本，同时检查客户端提交的字段与鉴权。修改服务响应协议时，应从实际模拟服务重新生成样本并检查差异；不能只修改样本让客户端测试通过。真实供应商和真机连接仍需单独验证。
