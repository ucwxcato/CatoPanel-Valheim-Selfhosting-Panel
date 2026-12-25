package dev.catopanel.core.launch

/**
 * The file `deploy/bin/cato-launch` reads: records ending in NUL, so no value is ever parsed by a shell.
 * `E:NAME=value`, then `A:argument`, then `Z:`. Without the last record, a cut-off file could start
 * the server with arguments missing.
 */
object LaunchFile {
    private const val END = "Z:"
    private val ENV_RECORD = Regex("E:[A-Za-z_][A-Za-z0-9_]*=.*", RegexOption.DOT_MATCHES_ALL)

    fun encode(spec: LaunchSpec): ByteArray {
        val records = spec.env.map { (name, value) -> "E:$name=$value" } + spec.argv.map { "A:$it" } + END
        require(records.none { '\u0000' in it }) { "A launch value contains NUL" }
        require(records.take(spec.env.size).all(ENV_RECORD::matches)) { "Invalid environment variable name" }
        return records.joinToString("") { it + '\u0000' }.encodeToByteArray(throwOnInvalidSequence = true)
    }

    /** Null if the file is damaged. Accepts exactly what the launcher accepts. */
    fun decode(bytes: ByteArray): LaunchSpec? {
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return null
        }
        if (!text.endsWith("$END\u0000")) return null
        val records = text.dropLast(1).split('\u0000').dropLast(1)
        val env = records.filter { it.startsWith("E:") }
        val argv = records.filter { it.startsWith("A:") }.map { it.drop(2) }
        if (env.size + argv.size != records.size || !env.all(ENV_RECORD::matches)) return null
        if (argv.firstOrNull() != LaunchCompiler.BINARY) return null
        return LaunchSpec(argv, env.associate { it.drop(2).substringBefore('=') to it.substringAfter('=') })
    }
}
