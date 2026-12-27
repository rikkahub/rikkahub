package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class WorkspaceTargetsTest {
    private val local = bound("local", WorkspaceType.LOCAL, "/workspace")
    private val prod = bound("prod", WorkspaceType.SSH, "/srv/app")
    private val trusted = bound("trusted", WorkspaceType.SSH, "/home/me", approvals = """{"workspace_shell":false}""")

    private fun bound(name: String, type: WorkspaceType, dir: String, approvals: String = "{}") = BoundWorkspace(
        entity = WorkspaceEntity(
            id = Uuid.random().toString(),
            name = name,
            root = name,
            createdAt = 0,
            updatedAt = 0,
            type = type.name,
            toolApprovals = approvals,
        ),
        layout = WorkspaceLayout(workspaceDir = dir, writableRoots = listOf(dir)),
    )

    private fun input(workspace: String? = null): JsonObject = buildJsonObject {
        workspace?.let { put("workspace", it) }
        put("command", "ls")
    }

    @Test
    fun `single workspace needs no parameter`() {
        val targets = WorkspaceTargets(listOf(prod), selectable = false)

        assertSame(prod, targets.resolve(input()))
        assertEquals(listOf("command"), targets.required("command"))
        assertTrue(buildJsonObject { targets.putWorkspaceProperty(this) }.isEmpty())
    }

    @Test
    fun `single workspace rejects the name of an unbound workspace`() {
        val targets = WorkspaceTargets(listOf(local), selectable = false)

        assertThrows(IllegalStateException::class.java) { targets.resolve(input(prod.label)) }
    }

    @Test
    fun `multiple workspaces are selected by name`() {
        val targets = WorkspaceTargets(listOf(local, prod), selectable = true)
        val property = buildJsonObject { targets.putWorkspaceProperty(this) }.getValue("workspace").jsonObject

        assertSame(prod, targets.resolve(input(prod.label)))
        assertEquals(listOf("workspace", "command"), targets.required("command"))
        assertEquals(
            listOf(local.label, prod.label),
            property.getValue("enum").jsonArray.map { it.jsonPrimitive.content }
        )
        assertThrows(IllegalStateException::class.java) { targets.resolve(input()) }
        assertThrows(IllegalStateException::class.java) { targets.resolve(input("unknown")) }
    }

    @Test
    fun `approval follows the selected workspace`() {
        val targets = WorkspaceTargets(listOf(prod, trusted), selectable = true)

        assertTrue(targets.needsApproval("workspace_shell", input(prod.label)))
        assertFalse(targets.needsApproval("workspace_shell", input(trusted.label)))
        assertTrue(targets.needsApproval("workspace_shell", input(trusted.label)) { it === trusted })
        assertFalse(targets.needsApproval("workspace_shell", input("unknown")))
    }

    @Test
    fun `reused name does not route old calls to another workspace`() {
        val oldLabel = prod.label
        // prod 改名后, 另一台免审批的机器用了它原来的名称
        val renamed = prod.copy(entity = prod.entity.copy(name = "prod-old"))
        val successor = trusted.copy(entity = trusted.entity.copy(name = "prod"))

        val multiple = WorkspaceTargets(listOf(renamed, successor), selectable = true)
        val single = WorkspaceTargets(listOf(successor), selectable = false)

        assertNotEquals(oldLabel, successor.label)
        assertThrows(IllegalStateException::class.java) { multiple.resolve(input(oldLabel)) }
        assertThrows(IllegalStateException::class.java) { single.resolve(input(oldLabel)) }
        assertThrows(IllegalStateException::class.java) { multiple.resolve(input("prod")) }
    }

    @Test
    fun `display name drops only the id suffix`() {
        assertEquals("prod", workspaceNameOfLabel(prod.label))
        assertEquals("issue #42", workspaceNameOfLabel("issue #42"))
    }
}
