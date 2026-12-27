package me.rerere.rikkahub.data.repository

import java.io.IOException

// 会直接显示给用户的错误, 界面按类型换成对应语言的文案

class WorkspaceNameTakenException(name: String) :
    IllegalArgumentException("Workspace name already exists: $name")

/** 已经创建了 sandbox, 不能改只在创建时生效的设置 */
class SandboxLockedException :
    IllegalArgumentException("Reset the sandbox before changing its service, template or pause behavior")

class SandboxApiKeyMissingException : IOException("Sandbox API key is missing")

/** 已保存的凭据解密失败 */
class WorkspaceCredentialsException(cause: Throwable) : IOException(
    "Saved credentials cannot be decrypted (for example after restoring a backup on another device). " +
        "Re-enter them in the workspace settings.",
    cause,
)
