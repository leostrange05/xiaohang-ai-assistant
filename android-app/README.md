# 安卓应用工程

这是成员 A 的安卓前端演示，使用 Kotlin、Jetpack Compose，最低支持 Android 7.0（API 24）。目前提供首页、C/Python 课程示例、任务输入、四阶段示例、代码阅读与复制、报错反馈入口、历史和说明页面。演示内容为固定样例，不会调用模型、执行代码、分析报错或跨重启保存任务。

## 打开与运行

1. 在 Android Studio 选择 **Open**，打开本目录 `android-app`，等待 Gradle 同步。首次同步需联网下载 Gradle 和依赖。
2. 确认安装 JDK 17 和 Android SDK Platform 35、Build Tools 36.0.0；如 Studio 提示 SDK 路径，按本机安装位置选择。
3. 创建并启动安卓模拟器，或连接已开启 USB 调试的真机，选择 `app` 运行。
4. 在首页点击“开始新任务”，或选择课程示例填充表单；输入需求后点击“查看示例流程”。工作区和代码页均明确标注为预置内容，不针对输入生成。

Windows 也可在本目录执行 `./gradlew.bat :app:assembleDebug`；生成的 APK 位于 `app/build/outputs/apk/debug/`。项目包含 Gradle Wrapper 8.7，不要求组员安装全局 Gradle。不要将 `local.properties` 提交到仓库。

## 模块边界

- `ui/`：学习工作台、任务表单、阶段、代码、调试、历史和说明页面；`AssistantViewModel` 暂时使用 `ExampleWorkflow`。
- `workflow/`：面向 B 的临时 `WorkflowGateway`、示例题和固定阶段内容，角色、阶段状态及数据协议需与 B 确认后替换。
- `network/`：面向 C 的临时 HTTPS 客户端；请求和响应字段参考 `docs/interface-draft.md`，具体地址和协议待确认。当前未接入页面，不含 API 密钥。
- 历史存储与调试功能分别等待 D、C 接入；输入目前只存在内存中，不保证进程退出后保留。

网络客户端目前只接受 HTTPS，不允许重定向。若开发环境只有局域网 HTTP，应先与组员约定开发专用配置，不能直接把明文地址或密钥写进正式版本。
