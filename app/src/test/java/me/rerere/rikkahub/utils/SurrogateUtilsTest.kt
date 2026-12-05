package me.rerere.rikkahub.utils

import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SurrogateUtilsTest {

    /** 模拟 SQLite 的 UTF-16 → UTF-8 转换：遇到代理字符就把下一个码元当低位代理拼起来，不做校验 */
    private fun simulateSqliteRoundTrip(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i].code
            if (c in 0xD800..0xDFFF && i + 1 < text.length) {
                val c2 = text[i + 1].code
                val cp = (c2 and 0x3FF) + ((c and 0x3F) shl 10) + (((c and 0x3C0) + 0x40) shl 10)
                out.appendCodePoint(cp)
                i += 2
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
    }

    private fun encode(text: String) = JsonInstant.encodeToString(listOf(text))

    @Test
    fun `lone surrogate swallows backslash and breaks json`() {
        val stored = simulateSqliteRoundTrip(encode("word \"\uD83D\" [action: click]"))
        assert(stored.contains("👜\""))
        assertThrows(SerializationException::class.java) {
            JsonInstant.decodeFromString<List<String>>(stored)
        }
    }

    @Test
    fun `replaceLoneSurrogates keeps json intact through sqlite`() {
        val text = "a\uD83D\" b\uDC5C\\ c😀 d\uD83D"
        val stored = simulateSqliteRoundTrip(encode(text).replaceLoneSurrogates())
        assertEquals(
            listOf("a�\" b�\\ c😀 d�"),
            JsonInstant.decodeFromString<List<String>>(stored)
        )
    }

    @Test
    fun `replaceLoneSurrogates returns same instance when clean`() {
        val text = "hello 👜🐢 世界"
        assertSame(text, text.replaceLoneSurrogates())
    }

    @Test
    fun `splitSqliteMergedSurrogates repairs swallowed quote and backslash`() {
        val stored = simulateSqliteRoundTrip(encode("word \"\uD83D\" end \uD83D"))
        val repaired = stored.splitSqliteMergedSurrogates()
        assertEquals(
            listOf("word \"�\" end �"),
            JsonInstant.decodeFromString<List<String>>(repaired)
        )
    }

    @Test
    fun `splitSqliteMergedSurrogates keeps other emoji`() {
        val text = "😀 世界"
        assertSame(text, text.splitSqliteMergedSurrogates())
    }
}
