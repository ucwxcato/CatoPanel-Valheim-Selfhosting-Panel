package dev.catopanel.core.mods

/** Three numbers, as Thunderstore requires. */
data class ModVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ModVersion> {
    override fun compareTo(other: ModVersion) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val FORM = Regex("""(\d{1,9})\.(\d{1,9})\.(\d{1,9})""")
        fun parse(text: String): ModVersion? = FORM.matchEntire(text)?.destructured?.let { (a, b, c) -> ModVersion(a.toInt(), b.toInt(), c.toInt()) }
    }
}

/** A package on Thunderstore, in one version or, without [version], in whichever is the newest. */
data class ModRef(val namespace: String, val name: String, val version: ModVersion? = null) {
    /** An uploaded mod has no namespace unless its file name tells. */
    val key get() = if (namespace.isEmpty()) name else "$namespace-$name"
    override fun toString() = if (version == null) key else "$key-$version"

    companion object {
        private val PART = Regex("[A-Za-z0-9_]{1,128}")
        private val HOSTS = setOf("thunderstore.io", "valheim.thunderstore.io", "www.thunderstore.io", "new.thunderstore.io")

        fun isName(text: String) = PART.matches(text)

        /** `Author-Mod`, `Author-Mod-1.2.3`, or the address of its page. Null if it is none of them. */
        fun parse(text: String): ModRef? {
            val typed = text.trim()
            return if ("://" in typed) fromAddress(typed) else fromParts(typed.split('-'))
        }

        private fun fromParts(parts: List<String>): ModRef? {
            if (parts.size !in 2..3 || !PART.matches(parts[0]) || !PART.matches(parts[1])) return null
            return ModRef(parts[0], parts[1], if (parts.size == 3) ModVersion.parse(parts[2]) ?: return null else null)
        }

        /** /c/valheim/p/Author/Mod/ and the older /package/Author/Mod/1.2.3/. Only the names in it are used. */
        private fun fromAddress(address: String): ModRef? {
            val (scheme, rest) = address.split("://", limit = 2)
            val host = rest.substringBefore('/')
            if (scheme != "https" && scheme != "http" || host.lowercase() !in HOSTS) return null
            val path = rest.substringAfter('/', "").substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
            val at = path.indexOfFirst { it == "p" || it == "package" }.takeIf { it >= 0 } ?: return null
            val after = path.drop(at + 1).filter { it != "download" && it != "v" && it != "versions" }
            val version = after.getOrNull(2)?.let(ModVersion::parse)
            return fromParts(after.take(2) + listOfNotNull(version?.toString())).takeIf { after.size >= 2 }
        }
    }
}

/** Who has to have a mod, as its author says. */
enum class ClientLabel {
    SERVER, CLIENT, BOTH, UNKNOWN;

    /** Consoles cannot install mods, so with crossplay these keep players out. */
    val mayNeedClient get() = this == BOTH || this == UNKNOWN

    companion object {
        fun of(categories: Collection<String>): ClientLabel {
            val server = "Server-side" in categories
            val client = "Client-side" in categories
            return when { server && client -> BOTH; server -> SERVER; client -> CLIENT; else -> UNKNOWN }
        }
    }
}
