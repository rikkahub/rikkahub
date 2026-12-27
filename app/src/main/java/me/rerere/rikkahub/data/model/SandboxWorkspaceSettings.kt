package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable

/** 和 sandbox 通信用的协议; 接入协议不同的服务时在这里增加 */
@Serializable
enum class SandboxProvider {
    E2B,
}

/** 服务商预设, 决定地址、默认模板和鉴权方式 */
@Serializable
enum class SandboxService(val defaultTemplate: String) {
    E2B("base"),

    /** 千问AI平台, 模板要用户自己在控制台创建 */
    QWEN(""),
    CUSTOM(""),
}

/** 云沙箱工作区的持久化配置, 以 JSON 存在 workspaces.sandbox_config 列; API Key 只存密文, 规则同 [SshWorkspaceSettings] */
@Serializable
data class SandboxWorkspaceSettings(
    val provider: SandboxProvider = SandboxProvider.E2B,
    val service: SandboxService,
    val apiUrl: String,
    /** 千问AI平台的为空, 使用服务端返回的 */
    val domain: String,
    val template: String,
    /** 工作目录, 绝对路径 */
    val workspaceDir: String,
    /** 闲置多久后暂停 */
    val idleMinutes: Int = DEFAULT_SANDBOX_IDLE_MINUTES,
    /** 闲置后暂停并保留文件; 为 false 时直接终止 */
    val autoPause: Boolean = true,
    val encryptedApiKey: String? = null,
)

/** 云沙箱工作区编辑表单。[apiKey] 为明文, 编辑已有工作区时留空表示沿用已保存的值 */
data class SandboxWorkspaceDraft(
    val name: String,
    val service: SandboxService,
    val apiUrl: String,
    val domain: String,
    val template: String,
    val workspaceDir: String,
    val idleMinutes: Int,
    val autoPause: Boolean,
    val apiKey: String,
)

const val DEFAULT_SANDBOX_IDLE_MINUTES = 5
const val DEFAULT_SANDBOX_DIR = "/home/user"

const val E2B_API_URL = "https://api.e2b.app"
const val E2B_DOMAIN = "e2b.app"

/** 沙箱只在北京地域提供, 域名由创建接口返回 */
const val QWEN_SANDBOX_API_URL = "https://cn-beijing.maas.qianwenaiapi.com/api/v1/agentstudio/sandbox"

/** 千问AI平台的超时时间不能短于 5 分钟 */
const val QWEN_MIN_IDLE_MINUTES = 5
