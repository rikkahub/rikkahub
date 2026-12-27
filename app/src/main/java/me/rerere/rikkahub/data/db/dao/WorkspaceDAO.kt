package me.rerere.rikkahub.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity

@Dao
interface WorkspaceDAO {
    @Query("SELECT * FROM workspaces ORDER BY updated_at DESC")
    fun listFlow(): Flow<List<WorkspaceEntity>>

    @Query("SELECT * FROM workspaces WHERE id = :id")
    suspend fun getById(id: String): WorkspaceEntity?

    /** 只用于新建。修改已有工作区时按列更新, 整行写回会覆盖同时写入的 sandbox_id, 或恢复刚删除的记录 */
    @Insert
    suspend fun insert(workspace: WorkspaceEntity)

    @Query("UPDATE workspaces SET name = :name, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateName(id: String, name: String, updatedAt: Long): Int

    @Query("UPDATE workspaces SET name = :name, ssh_config = :config, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateSsh(id: String, name: String, config: String, updatedAt: Long): Int

    @Query("UPDATE workspaces SET storage_mounts = :mounts, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateStorageMounts(id: String, mounts: String, updatedAt: Long): Int

    @Query("UPDATE workspaces SET tool_approvals = :approvals, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateToolApprovals(id: String, approvals: String, updatedAt: Long): Int

    @Query("SELECT * FROM workspaces")
    suspend fun getAll(): List<WorkspaceEntity>

    @Query("UPDATE workspaces SET shell_status = :shellStatus, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateShellStatus(id: String, shellStatus: String, updatedAt: Long): Int

    @Query("UPDATE workspaces SET shell_compatibility_mode = :enabled, updated_at = :updatedAt WHERE id = :id")
    suspend fun setShellCompatibilityMode(id: String, enabled: Boolean, updatedAt: Long): Int

    // 下面几个在 SandboxSessions 的锁内同步调用, 必须在 IO 线程上
    @Query("SELECT sandbox_id FROM workspaces WHERE id = :id")
    fun getSandboxId(id: String): String?

    @Query("UPDATE workspaces SET sandbox_id = :sandboxId WHERE id = :id")
    fun setSandboxId(id: String, sandboxId: String?): Int

    @Query("SELECT sandbox_config FROM workspaces WHERE id = :id")
    fun getSandboxConfig(id: String): String?

    @Query("UPDATE workspaces SET name = :name, sandbox_config = :config, updated_at = :updatedAt WHERE id = :id")
    fun updateSandbox(id: String, name: String, config: String, updatedAt: Long): Int

    @Query("DELETE FROM workspaces WHERE id = :id")
    fun deleteByIdBlocking(id: String): Int

    @Query("DELETE FROM workspaces WHERE id = :id")
    suspend fun deleteById(id: String): Int
}
