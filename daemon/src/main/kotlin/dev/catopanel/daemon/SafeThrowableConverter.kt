package dev.catopanel.daemon

import ch.qos.logback.classic.pattern.ThrowableProxyConverter
import ch.qos.logback.classic.spi.IThrowableProxy
import ch.qos.logback.classic.spi.ThrowableProxy
import java.sql.SQLException

/**
 * Logs where an error happened, but not its message. A database error quotes the values being
 * written and a JSON error quotes the request, so either could put a password in the log.
 */
class SafeThrowableConverter : ThrowableProxyConverter() {
    override fun throwableProxyToString(error: IThrowableProxy): String = buildString {
        var current: IThrowableProxy? = error
        var depth = 0
        while (current != null && depth < 8) {
            append(if (depth == 0) "" else "Caused by: ").append(current.className)
            ((current as? ThrowableProxy)?.throwable as? SQLException)?.let { append(" [SQLSTATE ${it.sqlState}, code ${it.errorCode}]") }
            appendLine(" (message hidden)")
            val frames = current.stackTraceElementProxyArray
            // Our own frames matter most, and they are often far below the library's.
            frames.filterIndexed { i, frame -> i < 12 || "dev.catopanel" in frame.steAsString }.take(40).forEach { append("    ").appendLine(it.steAsString) }
            current = current.cause
            depth++
        }
    }
}
