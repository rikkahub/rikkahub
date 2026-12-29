package me.rerere.rikkahub.data.files

import androidx.core.net.toFile
import androidx.core.net.toUri
import me.rerere.ai.ui.UIMessagePart
import me.rerere.document.DocxParser
import me.rerere.document.EpubParser
import me.rerere.document.PdfParser
import me.rerere.document.PptxParser
import java.io.File
import java.security.MessageDigest

private const val MIME_PDF = "application/pdf"
private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
private const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
private const val MIME_EPUB = "application/epub+zip"

/** 附件转成文字的结果 */
sealed interface DocumentContent {
    data class Text(val text: String) : DocumentContent

    /** 读不出文字，[reason] 直接给模型看 */
    data class Unreadable(val reason: String) : DocumentContent
}

/** 附件在对话里的短 ID；只由存储的文件名决定，不随消息增删变化 */
val UIMessagePart.Document.shortId: String
    get() = sha256(url.substringAfterLast('/')).take(8)

/**
 * 把附件转成文字。
 *
 * 历史里的附件在每次请求、每次工具调用后都会重新读取，解析结果存在 [cacheDir] 里，同一个文件只解析一次。
 */
class DocumentReader(cacheDir: File) {
    private val dir = cacheDir.resolve("document_text")

    fun read(document: UIMessagePart.Document): DocumentContent {
        val file = runCatching { document.url.toUri().toFile() }.getOrNull()
            ?: return DocumentContent.Unreadable("[ERROR, invalid file uri: ${document.fileName}]")
        return read(file, document.mime, document.fileName)
    }

    fun read(file: File, mime: String, displayName: String = file.name): DocumentContent {
        if (!file.isFile) return DocumentContent.Unreadable("[ERROR, file not found: $displayName]")
        // 用 runCatching：解析大文件时可能抛 OutOfMemoryError，不能让整个请求跟着失败
        return runCatching {
            when (mime) {
                MIME_PDF -> cached(file, mime) { PdfParser.parserPdf(file) }
                MIME_DOCX -> cached(file, mime) { DocxParser.parse(file) }
                MIME_PPTX -> cached(file, mime) { PptxParser.parse(file) }
                MIME_EPUB -> cached(file, mime) { EpubParser.parse(file) }
                else -> readPlainText(file)
                    ?: return DocumentContent.Unreadable(
                        "[ERROR, this file format cannot be read as text: $displayName]"
                    )
            }
        }.fold(
            onSuccess = { DocumentContent.Text(it) },
            onFailure = { DocumentContent.Unreadable("[ERROR, failed to read file: $displayName]") },
        )
    }

    /** 删除这些附件的解析缓存。附件被删除时要调用，否则正文还会留在磁盘上 */
    fun forget(files: Collection<File>) {
        if (files.isEmpty()) return
        val prefixes = files.mapTo(HashSet()) { it.cachePrefix() }
        dir.listFiles { cache -> cache.name.substringBefore('_') in prefixes }?.forEach { it.delete() }
    }

    /** 二进制文件（xlsx、doc、xls 等没有解析器的格式）返回 null，当文本读出来只会是乱码 */
    private fun readPlainText(file: File): String? {
        val head = file.inputStream().use { input ->
            val buffer = ByteArray(BINARY_CHECK_BYTES)
            buffer.copyOf(input.read(buffer).coerceAtLeast(0))
        }
        // UTF-16 文本里也有大量 0 字节，要先按 BOM 认出来
        val utf16 = head.size >= 2 &&
            ((head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) ||
                (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()))
        return when {
            utf16 -> file.readText(Charsets.UTF_16)
            head.any { it == 0.toByte() } -> null
            else -> file.readText()
        }
    }

    private fun cached(file: File, mime: String, parse: () -> String): String {
        val key = sha256("$VERSION|$mime|${file.absolutePath}|${file.lastModified()}|${file.length()}")
        // 前缀只由附件的文件名决定，删除附件时靠它找到对应的缓存
        val target = dir.resolve("${file.cachePrefix()}_$key.txt")
        runCatching {
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return target.readText()
            }
        }
        val text = parse()
        // 部分解析器失败时不抛异常，而是返回一句错误说明；不缓存，下次还能重试
        if (!text.startsWith("Error parsing ")) runCatching { write(target, text) }
        // 解析期间附件可能已经被删除，那次清理时缓存还没写出来
        if (!file.exists()) forget(listOf(file))
        return text
    }

    private fun File.cachePrefix(): String = sha256(name).take(16)

    private fun write(target: File, text: String) {
        dir.mkdirs()
        // 先写临时文件再重命名，避免并发请求读到写了一半的缓存
        val temp = File.createTempFile("tmp_", ".part", dir)
        try {
            temp.writeText(text)
            temp.renameTo(target)
        } finally {
            temp.delete()
        }
        trim()
    }

    private fun trim() {
        val files = dir.listFiles { file -> file.extension == "txt" } ?: return
        var total = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_TOTAL_BYTES) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private companion object {
        // 解析逻辑变化时递增，让旧缓存失效
        const val VERSION = 1
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
        const val BINARY_CHECK_BYTES = 8 * 1024
    }
}

private fun sha256(input: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(input.toByteArray())
        .joinToString("") { "%02x".format(it) }
