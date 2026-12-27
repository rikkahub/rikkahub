package me.rerere.rikkahub.data.export

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import me.rerere.rikkahub.data.model.MemoryFile

/** 一个记忆库里的全部文件 */
object MemorySerializer : ExportSerializer<List<MemoryFile>> {
    override val type = "memory"

    override fun export(data: List<MemoryFile>): ExportData = ExportData(
        type = type,
        data = ExportSerializer.DefaultJson.encodeToJsonElement(
            MemoryArchive(data.map { MemoryArchiveFile(it.path, it.content, it.updatedAt) })
        ),
    )

    override fun import(context: Context, uri: Uri): Result<List<MemoryFile>> =
        runCatching { decode(readUri(context, uri)) }

    internal fun decode(json: String): List<MemoryFile> {
        val archive = runCatching {
            val exportData = ExportSerializer.DefaultJson.decodeFromString(ExportData.serializer(), json)
            require(exportData.type == type)
            ExportSerializer.DefaultJson.decodeFromJsonElement<MemoryArchive>(exportData.data)
        }.getOrElse { throw IllegalArgumentException("Unsupported format", it) }
        return archive.files.map { MemoryFile(it.path, it.content, it.updatedAt) }
    }
}

@Serializable
private data class MemoryArchive(val files: List<MemoryArchiveFile>)

@Serializable
private data class MemoryArchiveFile(
    val path: String,
    val content: String,
    val updatedAt: Long = 0,
)
