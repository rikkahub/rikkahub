# 迁移到 rikkahub-core

> 设计提案。App 先支持连接独立的 Rust Server，再用同一套引擎替换本机 Kotlin 后端。迁移期间本地聊天保持可用。

引擎、协议和服务在 [rikkahub-core](https://github.com/rikkahub/rikkahub-core) 中开发，本仓库只负责 Android 客户端。本文只说明 App 侧的改动，整体设计见[架构](https://github.com/rikkahub/rikkahub-core/blob/master/docs/architecture.md)，阶段划分与发布门槛见[路线图](https://github.com/rikkahub/rikkahub-core/blob/master/docs/roadmap.md)。

## 接入方式

App 通过 Maven Central 上的 AAR `rikkahub-core-android` 使用 Rust 代码，并固定版本号。协议类型由 UniFFI 生成，不在 Kotlin 中重复定义。本地联调时从 `mavenLocal()` 读取。

| 阶段 | App 侧改动 |
| --- | --- |
| P1 | 用 `ChatBackend` 隔离界面与后端，现有实现改为 `KotlinLocalBackend` |
| P3 | 通过 AAR 连接远程 Server，增加配对、主机切换和设备页 |
| P5 | 通过 AAR 内嵌引擎，使用独立新库 |
| P6 | 默认使用 Rust 引擎，确认无依赖后移除 Kotlin 引擎 |

## 代码边界

| 现有入口 | 迁移方式 |
| --- | --- |
| [ChatVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt)、[ChatDrawerVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawerVM.kt) | 详情、列表、搜索统一通过 `ChatBackend` 访问。导航、草稿和缓存按 `serverId + conversationId` 隔离。远程断线时保留草稿，禁止自动切换发送目标 |
| [ChatService](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt)、[ConversationSession](../../app/src/main/java/me/rerere/rikkahub/service/ConversationSession.kt) | 每个会话由一个 Rust 任务串行处理命令。保留队列、审批、停止和删除语义，客户端不能回写整份会话 |
| [历史](../../app/src/main/java/me/rerere/rikkahub/ui/pages/history/HistoryVM.kt)、[搜索](../../app/src/main/java/me/rerere/rikkahub/ui/pages/search/SearchVM.kt)、[首页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/home/HomeVM.kt)、[悬浮窗](../../app/src/main/java/me/rerere/rikkahub/ui/floating/ChatFloatingWindows.kt)、[前台服务](../../app/src/main/java/me/rerere/rikkahub/service/ChatGenerationForegroundService.kt) | 目前直接调用 `ChatService` 或 `ConversationRepository`，同样改走 `ChatBackend`。接口不暴露 `Job`、`McpManager` 等本机对象 |
| [ConversationConfig](../../app/src/main/java/me/rerere/rikkahub/data/model/ConversationConfig.kt) | 首次落库绑定配置，后续切换模型、搜索和工作区只影响当前会话 |
| [ChatRequestFactory](../../app/src/main/java/me/rerere/rikkahub/data/ai/ChatRequestFactory.kt)、[AgentLoop](../../ai/src/main/java/me/rerere/ai/agent/AgentLoop.kt) | Rust 负责上下文组装、模型请求、重试、工具调用和压缩。各提供商通过适配器读写通用消息 |
| [ChatToolFactory](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/ChatToolFactory.kt)、[WorkspaceBackend](../../workspace/src/main/java/me/rerere/workspace/WorkspaceBackend.kt) | 按执行主机声明工具能力。文件选择、通知、语音和系统权限留在 Android。远程服务默认不开放手机工具或主机 Shell |

<a id="remove-web"></a>
## 移除 Web

P0 之后可独立完成。新的 Web 端在迁移完成后基于新协议单独开发，不沿用现有 `web-ui`。

1. 先迁出 [Web 包中的业务异常](../../app/src/main/java/me/rerere/rikkahub/web/Exceptions.kt)。
2. 移除设置、启动服务、旧路由、`web-ui/`、`:web` 与 CI 前端构建步骤。
3. 更新各语言 README 和 `AGENTS.md` 中的 Web 说明。
4. 验证旧版升级后不再监听端口。

<a id="migration"></a>
## 存量数据迁移

远程复制只导出用户选择的会话和关联资源，原库继续可用。本机替换按以下顺序执行，Room 与 Rust 不共用数据库文件。

1. **备份与预检**。用 [BackupManager](../../app/src/main/java/me/rerere/rikkahub/data/sync/BackupManager.kt) 创建本机恢复点，先在副本上试导入。远程导出使用配置白名单，排除密钥、账户令牌和设备授权。
2. **停写与导出**。处理队列和审批，等待任务结束并刷新活跃会话。归档包含版本清单、配置、会话、历史条目、消息、执行记录、关联关系和附件。直接核对原始节点表，防止常规读取跳过损坏记录。
3. **隔离导入**。按[旧消息转换规则](https://github.com/rikkahub/rikkahub-core/blob/master/docs/message-design.md#message-import)保留所有候选与选中路径。对比节点数、消息数、配置、收藏和附件摘要。存在未解释的差异时停止切换。
4. **切换与回滚**。在暂存目录验证新库，再切换默认后端。首次写入前可恢复原指针。写入后按单向迁移处理，出现问题时冻结并备份新库，回退到兼容该库的 Rust 版本。旧格式无法完整表达新的分支和请求边界，因此不承诺切回 Kotlin。用户仍可恢复切换前的备份，但会丢失之后的内容，操作前需明确提示。

## 回归测试

在仓库根目录运行现有 Kotlin 回归测试。移除 Web 前仍需满足前端构建依赖。

```bash
./gradlew :ai:testDebugUnitTest --tests '*AgentLoopTest' --tests '*StreamTraceReplayTest'
./gradlew :ai:testDebugUnitTest --tests '*ProviderMessageGroupingTest' --tests '*MessageToolMigrationTest' --tests '*NoticesTest' --tests '*MessageContextLimitTest'
./gradlew :app:testGithubDebugUnitTest --tests '*Conversation*Test' --tests '*PendingRestoreTest'
./gradlew assembleGithubDebug
```
