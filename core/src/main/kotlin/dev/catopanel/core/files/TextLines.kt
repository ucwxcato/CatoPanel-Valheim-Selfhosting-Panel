package dev.catopanel.core.files

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** One line with its own ending, because files written by both a mod and its author often mix them. */
data class TextLine(val text: String, val ending: String)

/** Splits so that joining gives back exactly the same text. A last line without an ending has an empty one. */
fun splitLines(text: String): List<TextLine> = buildList {
    var start = 0
    while (start < text.length) {
        val at = text.indexOf('\n', start)
        if (at < 0) {
            add(TextLine(text.substring(start), ""))
            break
        }
        val crlf = at > start && text[at - 1] == '\r'
        add(TextLine(text.substring(start, if (crlf) at - 1 else at), if (crlf) "\r\n" else "\n"))
        start = at + 1
    }
}

fun joinLines(lines: List<TextLine>): String = buildString { for (line in lines) append(line.text).append(line.ending) }

/** What most lines end with, for a new line. */
fun usualEnding(lines: List<TextLine>): String = if (lines.count { it.ending == "\r\n" } > lines.count { it.ending == "\n" }) "\r\n" else "\n"

const val BOM = '\uFEFF'

/** Null if the bytes are not UTF-8 text. Such a file must not be edited as text, or saving it would damage it. */
fun decodeText(bytes: ByteArray): String? {
    if (0.toByte() in bytes) return null
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
