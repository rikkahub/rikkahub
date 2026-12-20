# 提供商与模型能力

[迁移方案](README.md)中的 Rust 引擎按能力调用服务。提供商可以复用多个协议，同一协议也可以服务多个提供商。用户添加兼容端点时只需配置地址、凭据和模型。

## 职责划分

| 概念 | 职责 |
| --- | --- |
| `Provider` | 一份连接配置，持有实例 ID、端点、凭据引用、服务和模型目录。同一厂商的两个账号分别注册 |
| `Service` | 一种可独立调用的能力，如聊天、向量化、重排、搜索、图像生成、视频生成、语音合成或识别。每种能力有自己的 Rust 接口 |
| `Protocol` | 实现具体 API 的请求编码、响应解析和错误映射。例如 Chat Completions 和 Responses 分别实现 `Chat` |
| `Model` | 声明远端模型 ID、支持的服务，以及各服务下的输入输出类型、限制和可选功能。独立搜索等服务可以无需模型 |

例如，一个网关可以让模型 A 走 Chat Completions，模型 B 走 Messages，另有一个视频生成端点。三者共享连接配置，分别处理流式聊天和视频任务。

## Rust 类型示例

以下只展开聊天和视频两种服务。注册表根据配置构建运行时对象，持久化配置只保存 ID 和参数。

```rust
struct Provider {
    id: ProviderId,
    connection: ConnectionConfig,
    chat: HashMap<ChatApi, Arc<dyn Chat>>,
    video: Option<Arc<dyn VideoGeneration>>,
    models: HashMap<ModelId, Model>,
}

struct Model {
    remote_id: String,
    chat: Option<ChatSpec>,
    video: Option<VideoSpec>,
}

struct ChatSpec {
    api: ChatApi,
    input: HashSet<Modality>,
    output: HashSet<Modality>,
    features: HashSet<ChatFeature>,
}

enum ChatApi { ChatCompletions, Responses, Messages, GenerateContent }
enum ChatFeature { Reasoning, ToolCalling, WebSearch, ImageGeneration, StructuredOutput }

#[async_trait]
trait Chat: Send + Sync {
    async fn stream(&self, request: ChatRequest) -> Result<ChatStream>;
}

#[async_trait]
trait VideoGeneration: Send + Sync {
    async fn submit(&self, request: VideoRequest) -> Result<JobId>;
    async fn status(&self, id: &JobId) -> Result<JobStatus>;
}
```

会话保存 `providerId + modelId`。加载配置时将服务的默认协议填入未指定协议的模型，并校验对应实现已注册。发送前，引擎检查模型声明、协议实现和当前授权，向客户端返回实际可用的能力。显式请求的功能不可用时返回 `unsupported_capability`，指出缺失项，不自动换模型或改用外部服务。

## 生成参数

通用参数表达用户意图。协议和厂商特有参数按命名空间保存在 `providerOptions` 中，适配器读取后反序列化为各自的 Rust 类型。以下示例假设通过 OpenRouter 使用 Responses 协议。

```json
{
  "temperature": 0.7,
  "reasoning": "high",
  "providerOptions": {
    "openai-responses": { "verbosity": "low" },
    "openrouter": { "allow_fallbacks": false }
  }
}
```

切换到同一网关的 Chat Completions 模型时，保留但不发送 `verbosity`，网关路由设置仍生效。切换到其他厂商时停用 `openrouter` 命名空间。命名空间只用于存储，适配器负责映射到实际请求字段。

- **合并**。按提供商默认值 → 模型默认值 → 助手 → 会话 → 单次请求逐字段覆盖，数组整体替换。通用参数与特有参数映射到同一字段且取值冲突时，发送前提示冲突。
- **自定义字段**。按连接和协议保存额外请求头与 JSON 字段。禁止覆盖认证、模型、消息、工具定义及已生成的参数。凭据只通过服务端引用配置。
- **客户端**。Server 按当前模型返回参数描述，包括键名、类型、可选值、范围和默认值。Android 和 CLI 据此生成控件或命令选项。Server 在发送前校验参数，对无法映射的显式设置返回具体字段和原因。

## 独立服务与聊天内置功能

同名能力可以有不同的执行方。以“联网搜索”为例，用户可以在会话中选择执行方式。

| 方式 | 调用与历史 |
| --- | --- |
| 模型内置搜索 | 适配器在聊天请求中启用搜索。提供商执行，搜索记录和引用按返回顺序保存在 `AssistantMessage` 的内容块及元数据中 |
| 引擎提供搜索工具 | 模型发出 `ToolCall`，引擎按审批策略调用选定的 `WebSearch` 服务，追加配对的 `ToolResultMessage` |
| 直接搜索 | 客户端直接调用搜索服务，结果默认不进入聊天历史 |

图像生成也可同时支持独立调用和聊天内置调用。能接收图片只代表输入类型包含图片，不能据此推断能生成图片。回放时遵守[消息与工具调用规则](message-design.md#messages)，已由提供商执行的操作不得在本地重复执行。

## 异步任务

视频生成可能需要数分钟。引擎在提交前记录本地任务 ID 和目标，拿到远端 `JobId` 后持久化，随后轮询状态。客户端断线不影响任务，服务重启后凭原 ID 继续查询。

- 提交超时且无法确认是否受理时，标记结果未知，等待核对，避免重复计费。
- 仅在提供商支持时开放远端取消。停止订阅进度不会取消任务。
- 成功后将产物归档为 `fileId`。独立任务保留在任务记录中，作为工具调用时按 `invocationId` 写入一次结果。

## 新增提供商

| 差异 | 接入方式 |
| --- | --- |
| 仅地址、请求头、凭据和模型列表不同 | 添加配置，复用已有协议 |
| 个别参数不支持或字段名不同 | 在对应协议下增加有类型的兼容选项，允许按模型覆盖 |
| 需要特殊认证、路由或请求转换 | 在厂商模块组合认证和协议适配器，复用通用编解码 |
| 消息格式、流事件或任务生命周期无法复用 | 为对应服务实现新协议，其他服务沿用已有实现 |

验收时用同一网关的两个模型验证协议选择，用同一搜索问题验证两种执行方的历史差异，再模拟视频提交超时和重启，确认没有重复提交或写入结果。
