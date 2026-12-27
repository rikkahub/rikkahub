package me.rerere.rikkahub.data.model

import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.WorkspaceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.uuid.Uuid

class AssistantWorkspacesTest {
    private val local = workspace("local", WorkspaceType.LOCAL)
    private val otherLocal = workspace("other", WorkspaceType.LOCAL)
    private val sshA = workspace("a", WorkspaceType.SSH)
    private val sshB = workspace("b", WorkspaceType.SSH)
    private val sandbox = workspace("sandbox", WorkspaceType.SANDBOX)
    private val all = listOf(local, otherLocal, sshA, sshB, sandbox)

    private fun workspace(name: String, type: WorkspaceType) = Uuid.random().toString().let { id ->
        WorkspaceEntity(id = id, name = name, root = id, createdAt = 0, updatedAt = 0, type = type.name)
    }

    private fun WorkspaceEntity.uuid() = Uuid.parse(id)

    @Test
    fun `local workspace becomes primary when added after remotes`() {
        val remoteOnly = Assistant().withBoundWorkspaces(listOf(sshA, sshB))
        assertEquals(sshA.uuid(), remoteOnly.workspaceId)
        assertEquals(setOf(sshB.uuid()), remoteOnly.extraWorkspaceIds)

        val withLocal = remoteOnly.withBoundWorkspaces(remoteOnly.boundWorkspaces(all) + local)
        assertEquals(local.uuid(), withLocal.workspaceId)
        assertEquals(setOf(sshA.uuid(), sshB.uuid()), withLocal.extraWorkspaceIds)
    }

    @Test
    fun `at most one local workspace is kept`() {
        val assistant = Assistant().withBoundWorkspaces(listOf(local, sshA, otherLocal))
        assertEquals(listOf(local, sshA), assistant.boundWorkspaces(all))
    }

    @Test
    fun `sandboxes coexist with local and ssh workspaces`() {
        val assistant = Assistant().withBoundWorkspaces(listOf(sandbox, sshA, local))
        assertEquals(local.uuid(), assistant.workspaceId)
        assertEquals(setOf(sandbox, sshA, local), assistant.boundWorkspaces(all).toSet())
    }

    @Test
    fun `adding a remote keeps the existing primary`() {
        // 只绑定了 SSH 的旧数据
        val assistant = Assistant(workspaceId = sshB.uuid())
        val updated = assistant.withBoundWorkspaces(assistant.boundWorkspaces(all) + sshA)
        assertEquals(listOf(sshB, sshA), updated.boundWorkspaces(all))
    }

    @Test
    fun `removing the primary promotes the next workspace`() {
        val assistant = Assistant().withBoundWorkspaces(listOf(local, sshA, sshB))

        assertEquals(listOf(sshA, sshB), assistant.withoutWorkspace(local.uuid()).boundWorkspaces(all))
        assertEquals(listOf(local, sshB), assistant.withoutWorkspace(sshA.uuid()).boundWorkspaces(all))
        assertSame(assistant, assistant.withoutWorkspace(Uuid.random()))
        assertNull(Assistant(workspaceId = local.uuid()).withoutWorkspace(local.uuid()).workspaceId)
    }
}
