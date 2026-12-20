# RikkaHub Rust Server 迁移方案

> 设计提案，基于 `7a8a55164`。先支持 Android 连接独立 Rust Server，再用同一套引擎替换本机 Kotlin 后端。迁移期间本地聊天保持可用。

[消息模型与会话历史](message-design.md)说明历史存储与回放。[提供商与模型能力](provider.md)说明协议复用、能力选择和异步任务。[工作区与设备执行](execution.md)说明执行位置、权限和离线恢复。

## 目标架构

Rust 引擎持有会话、生成任务、工具审批和数据。Android 与 CLI 发送命令并订阅状态。客户端断线后，独立服务继续运行，其他已配对设备可以接管同一轮任务。

| 模式 | 接入方式 | 生命周期 |
| --- | --- | --- |
| Embedded | Android 通过 UniFFI 调用 Rust 动态库，不监听端口 | 跟随应用进程，重启后恢复已提交状态 |
| Local | CLI 通过 Unix socket 连接本机 `rikkahubd` | 客户端退出不影响服务 |
| Remote | Android 或 CLI 通过 HTTPS/WSS 连接 `rikkahubd` | 显式开启远程访问，支持设备配对和撤销 |

独立服务和动态库共用 `engine` 与 `protocol`。首版面向个人自托管，各实例使用独立数据目录，不自动同步。移除 Web 客户端、Android 内置 Web 服务和旧 `/api`。

## 代码边界

| 现有入口 | 迁移方式 |
| --- | --- |
| [ChatVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt)、[ChatDrawerVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawerVM.kt) | 详情、列表、搜索统一通过 `ChatBackend` 访问。导航、草稿和缓存按 `serverId + conversationId` 隔离。远程断线时保留草稿，禁止自动切换发送目标 |
| [ChatService](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt)、[ConversationSession](../../app/src/main/java/me/rerere/rikkahub/service/ConversationSession.kt) | 每个会话由一个 Rust 任务串行处理命令。保留队列、审批、停止和删除语义，客户端不能回写整份会话 |
| [ConversationConfig](../../app/src/main/java/me/rerere/rikkahub/data/model/ConversationConfig.kt) | 首次落库绑定配置，后续切换模型、搜索和工作区只影响当前会话 |
| [ChatRequestFactory](../../app/src/main/java/me/rerere/rikkahub/data/ai/ChatRequestFactory.kt)、[AgentLoop](../../ai/src/main/java/me/rerere/ai/agent/AgentLoop.kt) | Rust 负责上下文组装、模型请求、重试、工具调用和压缩。各提供商通过适配器读写通用消息 |
| [ChatToolFactory](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/ChatToolFactory.kt)、[WorkspaceBackend](../../workspace/src/main/java/me/rerere/workspace/WorkspaceBackend.kt) | 按执行主机声明工具能力。文件选择、通知、语音和系统权限留在 Android。远程服务默认不开放手机工具或主机 Shell |

<a id="storage"></a>
## 存储与恢复

每个实例独占一份 SQLite。会话任务在最新状态上处理命令，事务提交后再广播事件、返回回执。

| 数据 | 约束 |
| --- | --- |
| `conversations`、`session_entries`、`messages` | 追加历史并更新活动分支和版本。各分支共享祖先，聊天视图和搜索索引可重建 |
| `commands`、`queue_items` | 按设备和 `commandId` 去重。入队与回执同事务提交，超时后用原 ID 重试 |
| `runs`、`attempts`、`invocations` | 每会话最多一个未结束的 run。分别记录请求尝试、审批和工具执行结果 |
| `files`、`file_refs` | 消息通过 `fileId` 引用附件。回收前检查所有分支、队列、收藏和工具输出 |

- **断线**。按 `epoch + seq` 补发事件。游标过期或服务重启时重新获取快照。取消订阅不停止生成。
- **重启**。恢复已提交消息和待审批项。中断的模型请求等待用户恢复。工具执行前记录意图，结果未知时暂停核对，禁止自动重跑。
- **并发**。过期的分支修改和审批返回冲突。删除会话后拒绝旧任务回调，避免迟到的输出重建会话。

## 实施顺序

| 阶段 | 交付与验收 |
| --- | --- |
| P0 行为基线 | 固化 Kotlin 发送、分支、审批、重试和配置测试。用同一段历史验证 OpenAI、Claude、Google 的请求格式 |
| W 移除 Web | 先迁出 [Web 包中的业务异常](../../app/src/main/java/me/rerere/rikkahub/web/Exceptions.kt)，再移除设置、启动服务、旧路由、`web-ui/`、`:web` 与 CI 前端构建步骤。验证旧版升级后不再监听端口 |
| P1 Android 接口 | 接入 `KotlinLocalBackend`。用两个存在相同会话 ID 的后端验证主机隔离 |
| P2 独立服务 | 用模拟 Provider 和两个 CLI 验证发送、停止、审批、去重与重连，再接入真实模型 |
| P3 Android 远程接入 | 支持配对、主机切换、分页、流式聊天和附件。验证手机发起、CLI 接管、手机重连 |
| P4 功能与数据对齐 | 补齐提供商、变换器、记忆、搜索、MCP、Skills 和工作区。用旧库副本验证导入与回放 |
| P5 Android 内嵌 | 通过 UniFFI 接入独立新库，在 arm64-v8a 和 x86_64 上验证前后台切换、进程重建、取消和性能 |
| P6 默认切换 | 先自愿迁移，再逐步扩大范围。确认恢复演练通过且其他模块不再依赖旧实现后，才移除对应 Kotlin 代码 |

W 可在 P0 后独立完成。P1 与 P2 可并行，二者完成后接入 P3。P4 和 P5 均通过后才能默认切换。

<a id="migration"></a>
## 存量数据迁移

远程复制只导出用户选择的会话和关联资源，原库继续可用。本机替换按以下顺序执行，Room 与 Rust 不共用数据库文件。

1. **备份与预检**。用 [BackupManager](../../app/src/main/java/me/rerere/rikkahub/data/sync/BackupManager.kt) 创建本机恢复点，先在副本上试导入。远程导出使用配置白名单，排除密钥、账户令牌和设备授权。
2. **停写与导出**。处理队列和审批，等待任务结束并刷新活跃会话。归档包含版本清单、配置、会话、历史条目、消息、执行记录、关联关系和附件。直接核对原始节点表，防止常规读取跳过损坏记录。
3. **隔离导入**。按[旧消息转换规则](message-design.md#message-import)保留所有候选与选中路径。对比节点数、消息数、配置、收藏和附件摘要。存在未解释的差异时停止切换。
4. **切换与回滚**。在暂存目录验证新库，再切换默认后端。首次写入前可恢复原指针。写入后先冻结并备份新库，优先回退到兼容该库的 Rust 版本。只有反向导出核对无损后才能切回 Kotlin。

<a id="verification"></a>
## 验收与发布门槛

- 同一命令重试只产生一条输入。两台设备同时审批同一工具时只有一个决定生效。
- 重连或重启后，分支、消息、用量和待办一致。删除后的会话不会被后台任务恢复。
- 通过[消息与历史专项验收](message-design.md#verification)、备份恢复和双 ABI 测试。出现数据丢失、重复执行、越权或跨主机串数据时暂停迁移。

在仓库根目录运行现有 Kotlin 回归测试。移除 Web 前仍需满足前端构建依赖。

```bash
./gradlew :ai:testDebugUnitTest --tests '*AgentLoopTest' --tests '*StreamTraceReplayTest'
./gradlew :ai:testDebugUnitTest --tests '*ProviderMessageGroupingTest' --tests '*MessageToolMigrationTest' --tests '*NoticesTest' --tests '*MessageContextLimitTest'
./gradlew :app:testGithubDebugUnitTest --tests '*Conversation*Test' --tests '*PendingRestoreTest'
./gradlew assembleGithubDebug
```
