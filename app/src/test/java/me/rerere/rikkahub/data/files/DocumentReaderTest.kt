package me.rerere.rikkahub.data.files

import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FilterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class DocumentReaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val reader by lazy { DocumentReader(temp.root.resolve("cache")) }
    private val cachedFiles: List<File>
        get() = temp.root.resolve("cache/document_text").listFiles().orEmpty().toList()

    private fun pptx(name: String = "a.pptx"): File = temp.root.resolve(name).also { file ->
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("[Content_Types].xml"))
            it.write("<Types/>".toByteArray())
        }
    }

    private fun readPptx(file: File) = reader.read(
        file,
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    )

    @Test
    fun `plain text is read as is and not cached`() {
        val file = temp.newFile("a.md").apply { writeText("# 标题\n正文") }

        assertEquals(DocumentContent.Text("# 标题\n正文"), reader.read(file, "text/markdown"))
        assertTrue(cachedFiles.isEmpty())
    }

    @Test
    fun `utf-16 text is decoded`() {
        val file = temp.newFile("a.txt").apply { writeText("hello 你好", Charsets.UTF_16) }

        assertEquals(DocumentContent.Text("hello 你好"), reader.read(file, "text/plain"))
    }

    @Test
    fun `binary formats without a parser are not sent as garbage`() {
        val result = reader.read(pptx("a.xlsx"), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")

        assertTrue((result as DocumentContent.Unreadable).reason.contains("cannot be read as text: a.xlsx"))
    }

    private fun charsetOf(bytes: ByteArray) = detectTextCharset(bytes.inputStream())

    @Test
    fun `text is told from binary by content`() {
        assertEquals(Charsets.UTF_8, charsetOf("time,value\r\n0.1,2.5\r\n".toByteArray()))
        assertEquals(Charsets.UTF_8, charsetOf("实验数据".repeat(5_000).toByteArray()))
        assertEquals(Charsets.UTF_8, charsetOf("实验数据".toByteArray(charset("GBK"))))
        assertEquals(Charsets.UTF_8, charsetOf("\u001B[31mred\u001B[0m log".toByteArray()))
        assertEquals(Charsets.UTF_8, charsetOf(ByteArray(0)))
        assertEquals(Charsets.UTF_16, charsetOf("数据".toByteArray(Charsets.UTF_16)))

        assertNull(charsetOf(byteArrayOf(1, 0, 0, 0, 65, 66)))
        // 没有 0 字节的压缩数据
        val compressed = Random(1).nextBytes(8_192).map { if (it == 0.toByte()) 65 else it }.toByteArray()
        assertNull(charsetOf(compressed))
    }

    @Test
    fun `content is detected when the stream returns few bytes at a time`() {
        val slow = object : FilterInputStream(("a".repeat(100) + "\u0000").byteInputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 7))
        }

        assertNull(detectTextCharset(slow))
    }

    @Test
    fun `empty and missing files`() {
        assertEquals(DocumentContent.Text(""), reader.read(temp.newFile("empty.txt"), "text/plain"))
        assertTrue(reader.read(temp.root.resolve("gone.pdf"), "application/pdf") is DocumentContent.Unreadable)
    }

    @Test
    fun `parsed text is reused until the file changes`() {
        val file = pptx()
        readPptx(file)
        // 改掉缓存内容，读到它就说明没有重新解析
        cachedFiles.single().writeText("from cache")
        assertEquals(DocumentContent.Text("from cache"), readPptx(file))

        file.setLastModified(file.lastModified() - 10_000)
        assertNotEquals(DocumentContent.Text("from cache"), readPptx(file))
    }

    @Test
    fun `failed parsing is not cached`() {
        val broken = temp.newFile("a.pdf").apply { writeText("not a pdf") }

        assertTrue(reader.read(broken, "application/pdf") is DocumentContent.Unreadable)
        assertTrue(cachedFiles.isEmpty())
    }

    @Test
    fun `forgetting a deleted file removes only its own cache`() {
        val kept = pptx("kept.pptx")
        val deleted = pptx("deleted.pptx")
        readPptx(kept)
        readPptx(deleted)
        // 文件改动后留下的旧版本缓存也要一起删
        deleted.setLastModified(deleted.lastModified() - 10_000)
        readPptx(deleted)
        assertEquals(3, cachedFiles.size)

        deleted.delete()
        reader.forget(listOf(deleted))

        cachedFiles.single().writeText("from cache")
        assertEquals(DocumentContent.Text("from cache"), readPptx(kept))
    }

    @Test
    fun `short id depends on the stored file only`() {
        val a = UIMessagePart.Document(url = "file:///data/upload/a.pdf", fileName = "x.pdf")

        assertEquals(8, a.shortId.length)
        assertEquals(a.shortId, a.copy(url = "file:///other/upload/a.pdf", fileName = "y.pdf").shortId)
        assertNotEquals(a.shortId, a.copy(url = "file:///data/upload/b.pdf").shortId)
    }
}
