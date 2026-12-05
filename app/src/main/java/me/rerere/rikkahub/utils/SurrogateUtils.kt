package me.rerere.rikkahub.utils

/**
 * 把未配对的 UTF-16 代理字符替换成 U+FFFD。
 *
 * SQLite 把 UTF-16 文本转成 UTF-8 时不校验代理对：落单的代理字符会和紧跟的下一个字符拼成一个
 * 补充平面字符，把那个字符吞掉。在 JSON 里被吞掉的是 `\` 或 `"` 时，存进去的 JSON 就坏了，
 * 所以写入数据库前要先替换掉。
 */
fun String.replaceLoneSurrogates(): String {
    var builder: StringBuilder? = null
    var i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            builder?.append(c)?.append(this[i + 1])
            i += 2
            continue
        }
        if (c.isSurrogate()) {
            if (builder == null) builder = StringBuilder(length).append(this, 0, i)
            builder.append('�')
        } else {
            builder?.append(c)
        }
        i++
    }
    return builder?.toString() ?: this
}

/**
 * 还原被 SQLite 吞掉的 JSON 结构字符（原因见 [replaceLoneSurrogates]）。
 *
 * 落单代理字符后面跟着 `"` 或 `\` 时，会被存成低位代理是 0xDC22 / 0xDC5C 的补充平面字符，
 * 这里把它们拆回 U+FFFD 加原字符。正常的 emoji（如 🐢 👜）也会落在这些码位上，
 * 所以只在 JSON 解析失败之后才调用。
 */
fun String.splitSqliteMergedSurrogates(): String {
    var builder: StringBuilder? = null
    var i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            val swallowed = (this[i + 1].code and 0x3FF).toChar()
            if (swallowed == '"' || swallowed == '\\') {
                if (builder == null) builder = StringBuilder(length).append(this, 0, i)
                builder.append('�').append(swallowed)
            } else {
                builder?.append(c)?.append(this[i + 1])
            }
            i += 2
            continue
        }
        builder?.append(c)
        i++
    }
    return builder?.toString() ?: this
}
