package dev.catopanel.core.logs

enum class LogLevel { INFO, WARNING, ERROR }

/** Turns raw bytes of one console line into text that is safe to store and send. */
object ConsoleText {
    const val MAX_BYTES = 16 * 1024

    private val COLOUR = Regex("\u001B\\[[0-9;]*m")
    private val SEQUENCE = Regex("\u001B(?:\\[[0-?]*[ -/]*[@-~]|][^\u0007\u001B]*(?:\u0007|\u001B\\\\)?|[ -/]*[0-~])?")
    private val ERROR = Regex("""^(?:\[(?:Error|Fatal) *:|(?:[A-Za-z]+\.)*[A-Za-z]*Exception\b)""")
    private val WARNING = Regex("""^\[Warning *:""")

    /** Keeps colour codes and tabs. Drops every other control character, and what a carriage return overwrote. */
    fun clean(bytes: ByteArray): String {
        val whole = bytes.decodeToString(0, minOf(bytes.size, MAX_BYTES)).removePrefix("\uFEFF").trimEnd('\r', '\n')
        val shown = whole.substringAfterLast('\r')
        val text = SEQUENCE.replace(shown) { if (COLOUR.matches(it.value)) it.value else "" }
            .filter { it == '\u001B' || it == '\t' || !it.isISOControl() }
        return if (bytes.size > MAX_BYTES) "$text …" else text
    }

    fun withoutColour(text: String) = COLOUR.replace(text, "")

    fun level(text: String): LogLevel = withoutColour(text).let {
        when {
            ERROR.containsMatchIn(it) -> LogLevel.ERROR
            WARNING.containsMatchIn(it) -> LogLevel.WARNING
            else -> LogLevel.INFO
        }
    }
}
