package me.rerere.rikkahub.data.db.migrations

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker
import me.rerere.rikkahub.data.model.conversationPreview
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.replaceLoneSurrogates
import me.rerere.rikkahub.utils.splitSqliteMergedSurrogates

private const val TAG = "Migration_34_35"

// 往前最多看几个节点找有文字的消息；再往前还找不到就留空，下次保存会话时会重新计算
private const val LOOKBACK_NODES = 8

/**
 * 会话表新增 preview 列（最后一条消息摘要），并给已有会话补上。
 *
 * 之后每次保存会话都会重新计算，这里只处理升级前就存在的会话。
 * 每个会话只按 (conversation_id, node_index) 索引倒序取最后几个节点，不读整段对话。
 */
val Migration_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Log.i(TAG, "migrate: start migrate from 34 to 35 (conversation preview)")
        DatabaseMigrationTracker.onMigrationStart(34, 35)
        try {
            db.execSQL("ALTER TABLE `ConversationEntity` ADD COLUMN `preview` TEXT NOT NULL DEFAULT ''")

            val ids = db.query("SELECT id FROM ConversationEntity").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            var filled = 0
            ids.forEach { id ->
                val preview = runCatching { previewOf(db, id) }
                    .onFailure { Log.w(TAG, "migrate: skip conversation $id", it) }
                    .getOrNull()
                    .orEmpty()
                if (preview.isNotEmpty()) {
                    db.execSQL("UPDATE ConversationEntity SET preview = ? WHERE id = ?", arrayOf(preview, id))
                    filled++
                }
            }
            Log.i(TAG, "migrate: migrate from 34 to 35 success ($filled/${ids.size} previews)")
        } finally {
            DatabaseMigrationTracker.onMigrationEnd()
        }
    }

    private fun previewOf(db: SupportSQLiteDatabase, conversationId: String): String {
        // 最新的节点在前，每个节点取当前选中的那条消息
        val messages = db.query(
            "SELECT messages, select_index FROM message_node WHERE conversation_id = ? " +
                "ORDER BY node_index DESC LIMIT $LOOKBACK_NODES",
            arrayOf(conversationId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    decodeMessages(cursor.getString(0))?.getOrNull(cursor.getInt(1))?.let(::add)
                }
            }
        }
        return conversationPreview(messages.asSequence()).replaceLoneSurrogates()
    }

    private fun decodeMessages(json: String): List<UIMessage>? =
        runCatching { JsonInstant.decodeFromString<List<UIMessage>>(json) }.getOrNull()
            // 旧版本写入的落单代理字符可能吞掉了引号或反斜杠，还原后再试一次
            ?: runCatching { JsonInstant.decodeFromString<List<UIMessage>>(json.splitSqliteMergedSurrogates()) }
                .getOrNull()
}
