# 工作区与设备执行

[Rust Server](README.md) 负责调度和保存会话。每次调用绑定拥有资源的执行节点。用户可以从 CLI 接管手机发起的对话，原工作区、剪贴板和语音播放目标仍指向原设备。

## 能力归属

| 类别 | 示例 | 执行规则 |
| --- | --- | --- |
| Server 服务 | 模型请求、记忆、搜索、媒体生成、备份 | 由引擎调度，客户端断线后可继续运行 |
| 节点能力 | 工作区文件、Shell、终端、本地 MCP | 绑定资源所在节点，按节点声明的能力调用 |
| 设备能力 | Phone Use、剪贴板、日历、使用时长、录音、系统 TTS | 由指定设备执行，设备保留最终授权权力 |
| 客户端交互 | AskUser、审批、文件选择、OAuth、通知 | 普通问答可由有权限的客户端接管。设备权限、选文件和登录回调留在目标设备 |

节点是能接收并执行请求的实例。Server 自带本机节点，Android 可主动连接并注册设备节点。SSH 工作区由持有凭据的节点建立连接，命令在 SSH 主机运行，无需在远端安装 RikkaHub。

## 工作区绑定

```rust
struct Workspace {
    id: WorkspaceId,
    node_id: NodeId,
    backend: Backend,
    revision: u64,
}

enum Backend {
    Local { root: RootId },
    AndroidProot { environment: EnvironmentId },
    Ssh { connection: ConnectionId, root: RootId },
}
```

会话引用 `workspaceId`。Server 在调用前固定节点和工作区版本。节点在本地解析根目录、挂载点与凭据引用。修改目标主机、根目录或挂载规则会递增版本，旧审批随之失效。

- **文件**。沿用 [WorkspaceBackend](../../workspace/src/main/java/me/rerere/workspace/WorkspaceBackend.kt) 的两套路径语义。文件浏览器传存储区和相对路径，工具可传环境内绝对路径。节点解析路径别名和符号链接后校验边界。嵌套挂载按最具体目录判断，同级冲突要求审批，无法确认边界时拒绝。
- **命令**。文件写入许可不授予 Shell 权限。单独声明前台命令、后台任务和交互终端能力。后台任务用 `nodeId + taskId` 查询、停止和续读日志。断开终端显示不代表进程已退出。
- **凭据**。已有 SSH 密钥由原设备的 [SecretCipher](../../app/src/main/java/me/rerere/rikkahub/utils/SecretCipher.kt) 保护。导入会话时保留未绑定引用，迁到其他节点需重新配置连接，禁止按同名目录自动关联。

## 注册与授权

Remote 模式下，已配对的 Android 通过现有 WSS 连接上报节点身份、能力和可用工作区，接收定向调用。Embedded 模式通过 UniFFI 回调调用 Android，Local 模式可直接调用本机实现。三种模式共用授权与执行记录。

配对只建立身份。设备默认关闭远程工具，按 Server、能力和资源范围授权。引擎只向模型暴露会话允许且节点可用的工具。执行前节点再次检查当前授权和系统权限。撤销授权后拒绝未开始的调用，对运行中任务请求停止并报告实际状态。

审批界面显示执行设备、工作区、操作和将返回给 Server 的数据范围。审批绑定 `invocationId`、目标、资源版本和参数摘要。任一变化都需重新评估。普通审批可在获授权的客户端完成，设备要求的本机确认不能由另一台设备代答。

## 调用与离线恢复

例如通过远程 Server 向手机工作区的挂载目录写入文件。

1. 引擎在[执行记录](README.md#storage)中保存调用意图和目标。需要审批时先等待决定，批准后向手机发送请求。
2. 手机复核权限，按 `serverId + invocationId` 持久化接收记录，再执行写入。同一 ID 的重复请求只返回已有状态或结果，参数不一致时拒绝。
3. 手机保存执行结果并回传。Server 事务提交后确认接收，按[工具调用顺序](message-design.md#messages)追加一次结果，随后继续生成。

| 中断位置 | 恢复方式 |
| --- | --- |
| 尚未派发，手机离线 | 暂停依赖该调用的生成。原节点恢复后重新校验权限与有效期，用户可取消等待 |
| 已派发，未收到回执 | 重连后先按原 ID 查询。无法确认是否写入时标记结果未知，等待核对，禁止自动重跑 |
| 已写入并保存结果，回传中断 | 手机补传已保存的结果，Server 去重确认 |
| 用户请求停止 | 节点确认停止后才标记已取消。已完成的写入保留实际结果，迟到回执不得重启已结束的生成 |

进度、断线和重连只更新执行状态。切换客户端不会改派调用，Server 重启后也按相同规则核对未决记录。

## 其他 Android 依赖

| 当前入口 | 迁移方式 |
| --- | --- |
| [本地工具](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/local/LocalTools.kt) | 设备工具通过节点调用。JavaScript 在引擎沙箱执行，AskUser 进入可恢复的交互队列 |
| [提示词变量](../../app/src/main/java/me/rerere/rikkahub/data/ai/transformers/PlaceholderTransformer.kt) | 用 `ClientContext` 显式传递语言、时区和经允许的设备信息。按会话时区计算日期，缺失设备信息时不代入服务器信息。已注入内容按原值回放 |
| [附件](../../app/src/main/java/me/rerere/rikkahub/data/files/FilesManager.kt) | Android 读取用户选定的 URI，上传后用 `fileId` 引用。Server 执行文档解析和 OCR，工作区文件按需导入 |
| [Skills](../../app/src/main/java/me/rerere/rikkahub/data/skills/SkillManager.kt) 与 MCP | Server 管理内置和用户 Skills。脚本和本地 MCP 绑定执行节点，加载技能不额外授予工具权限 |
| [账号登录](../../app/src/main/java/me/rerere/rikkahub/data/ai/account/ProviderAccountManager.kt) 与 [MCP OAuth](../../app/src/main/java/me/rerere/rikkahub/data/ai/mcp/McpOAuthCoordinator.kt) | 登录会话绑定发起设备和目标连接。按提供商支持的回调方式完成授权，手机浏览器的 localhost 指向手机。凭据由实际发请求的一端管理 |
| [语音播放](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/local/TextToSpeechTool.kt) 与通知 | 分开选择合成服务和播放设备。客户端订阅生成状态并按本机设置通知，重连补历史时不重复播放或通知 |

## 实施与验收

- **P2**。用模拟节点验证派发前离线、执行后丢回执、重复结果和 Server 重启。一次写入只产生一条工具结果。
- **P3–P4**。先接入手机只读工作区，再开放写入、Shell 和设备工具。覆盖跨设备接管、嵌套挂载、链接越界、审批后撤权及 SSH 断线。
- **P5**。复用同一组用例验证 Embedded 回调。手机进程重启后能恢复已提交结果，无法核对的任务保持未知。
