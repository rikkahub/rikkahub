package me.rerere.rikkahub.ui.pages.extensions.workspace

import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.repository.SandboxLockedException
import me.rerere.rikkahub.data.repository.WorkspaceNameTakenException
import me.rerere.workspace.sandbox.SandboxAuthException
import me.rerere.workspace.sandbox.SandboxRedirectException
import me.rerere.workspace.sandbox.SandboxRequestException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class WorkspaceErrorTest {
    private fun Throwable.toError() = toWorkspaceError(R.string.workspace_ssh_editor_connect_failed)

    @Test
    fun `known errors use localized text with their details`() {
        assertEquals(
            WorkspaceError(R.string.workspace_sandbox_error_auth, args = listOf("bad key")),
            SandboxAuthException(401, "bad key").toError(),
        )
        assertEquals(
            WorkspaceError(R.string.workspace_sandbox_error_request, args = listOf(500, "oops")),
            SandboxRequestException(500, "oops").toError(),
        )
        assertEquals(
            WorkspaceError(R.string.workspace_sandbox_error_redirect, args = listOf("HTTP 302")),
            SandboxRedirectException(302, target = null).toError(),
        )
        assertEquals(WorkspaceError(R.string.workspace_sandbox_locked), SandboxLockedException().toError())
        assertEquals(
            WorkspaceError(R.string.workspace_page_name_duplicate),
            WorkspaceNameTakenException("a").toError(),
        )
    }

    @Test
    fun `other errors keep the original message`() {
        assertEquals("timeout", IOException("timeout").toError().detail)
    }
}
