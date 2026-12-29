package me.rerere.rikkahub.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.files.DocumentReader
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

/** #2479：FTS 索引损坏时不能删掉整个数据库，只重建索引。 */
@RunWith(AndroidJUnit4::class)
class MessageIndexCorruptionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directory: File
    private lateinit var databaseFile: File
    private lateinit var database: AppDatabase
    private lateinit var repository: ConversationRepository

    @Before
    fun setUp() {
        directory = Files.createTempDirectory(context.cacheDir.toPath(), "fts-corruption-test-").toFile()
        databaseFile = File(directory, "db")
        database = AppDatabaseFactory.create(context, databaseFile.path)
        repository = ConversationRepository(
            conversationDAO = database.conversationDao(),
            messageNodeDAO = database.messageNodeDao(),
            favoriteDAO = database.favoriteDao(),
            database = database,
            filesManager = FilesManager(
                context,
                FilesRepository(database.managedFileDao()),
                AppScope(),
                DocumentReader(context.cacheDir),
            ),
            messageFtsManager = MessageFtsManager(database),
            appScope = AppScope(),
        )
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    @Test
    fun corruptIndexKeepsDatabaseAndRebuildsIndex() = runBlocking {
        val conversation = Conversation.ofId(
            Uuid.random(),
            messages = listOf(MessageNode.of(UIMessage.user("hello corruption"))),
        )
        repository.insertConversation(conversation)
        assertEquals(1, repository.searchMessages("hello").size)

        // 删掉 FTS5 的索引段（10 是结构记录，之后是段数据），查询时 FTS5 会报 SQLITE_CORRUPT_VTAB
        database.openHelper.writableDatabase.execSQL("DELETE FROM message_fts_data WHERE id > 10")

        assertEquals(emptyList<Any>(), repository.searchMessages("hello"))
        assertTrue("database file must not be deleted", databaseFile.exists())
        assertNotNull(repository.getConversationById(conversation.id))

        // 不手动重建：损坏后自动安排的后台重建应当把索引补回来
        withTimeout(10_000) {
            while (repository.searchMessages("hello").size != 1) delay(50)
        }

        // 索引恢复后，保存会话也能正常更新索引
        repository.updateConversation(
            conversation.copy(messageNodes = listOf(MessageNode.of(UIMessage.user("goodbye corruption"))))
        )
        assertEquals(1, repository.searchMessages("goodbye").size)
    }
}
