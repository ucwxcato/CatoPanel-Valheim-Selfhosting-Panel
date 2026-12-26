package dev.catopanel.core.mods

/** Three numbers. Hexium also has versions like 1.0.0-beta.2, which the panel does not handle. */
data class ModVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ModVersion> {
    override fun compareTo(other: ModVersion) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val FORM = Regex("""(\d{1,9})\.(\d{1,9})\.(\d{1,9})""")
        fun parse(text: String): ModVersion? = FORM.matchEntire(text)?.destructured?.let { (a, b, c) -> ModVersion(a.toInt(), b.toInt(), c.toInt()) }
    }
}

/** Where mods come from. The two are run by different people, so the same name on both need not be the same mod. */
enum class ModSite(val title: String, internal val hosts: Set<String>, internal val pages: Set<String>) {
    THUNDERSTORE("Thunderstore", setOf("thunderstore.io", "valheim.thunderstore.io", "www.thunderstore.io", "new.thunderstore.io"), setOf("p", "package")),
    HEXIUM("Hexium", setOf("valheim.hexium.gg", "hexium.gg", "www.hexium.gg"), setOf("mods"));

    companion object {
        /** The site of an address, or null for a plain name. */
        fun of(text: String): ModSite? {
            val (scheme, rest) = text.trim().split("://", limit = 2).takeIf { it.size == 2 } ?: return null
            val host = rest.substringBefore('/').lowercase()
            return if (scheme == "https" || scheme == "http") entries.firstOrNull { host in it.hosts } else null
        }
    }
}

/** A package on a mod site, in one version or, without [version], in whichever is the newest. */
data class ModRef(val namespace: String, val name: String, val version: ModVersion? = null) {
    /** An uploaded mod has no namespace unless its file name tells. */
    val key get() = if (namespace.isEmpty()) name else "$namespace-$name"
    override fun toString() = if (version == null) key else "$key-$version"

    companion object {
        private val PART = Regex("[A-Za-z0-9_]{1,128}")
        /** Hexium has authors like `JC-Modding` and `Kurios.ZeuS`. Names of mods have no hyphen on either site, so a key can still be read. */
        private val AUTHOR = Regex("(?=.{1,128}$)[A-Za-z0-9_]+([-.][A-Za-z0-9_]+)*")

        fun isName(text: String) = PART.matches(text)
        fun isAuthor(text: String) = AUTHOR.matches(text)

        /** `Author-Mod`, `Author-Mod-1.2.3`, or the address of its page. Null if it is none of them. */
        fun parse(text: String): ModRef? {
            val typed = text.trim()
            return if ("://" in typed) fromAddress(typed) else fromParts(typed.split('-'))
        }

        private fun fromParts(parts: List<String>): ModRef? {
            val version = parts.last().let(ModVersion::parse)
            val names = if (version == null) parts else parts.dropLast(1)
            if (names.size < 2) return null
            // Else `Author-Mod-1.0.0-beta` would be a mod called beta.
            if (names.any { ModVersion.parse(it) != null }) return null
            val author = names.dropLast(1).joinToString("-")
            return if (isAuthor(author) && isName(names.last())) ModRef(author, names.last(), version) else null
        }

        /** /c/valheim/p/Author/Mod/, the older /package/Author/Mod/1.2.3/, and /mods/Author/Mod on Hexium. Only the names in it are used. */
        private fun fromAddress(address: String): ModRef? {
            val site = ModSite.of(address) ?: return null
            val path = address.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
            val at = path.indexOfFirst { it in site.pages }.takeIf { it >= 0 } ?: return null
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
            // Hexium's "Client (& Server)" is for mods that a server may have too, so nobody is told that it is useless there.
            val both = "Client & Server" in categories || "Client (& Server)" in categories
            val server = both || "Server-side" in categories || "Server-only" in categories
            val client = both || "Client-side" in categories || "Client-only" in categories
            return when { server && client -> BOTH; server -> SERVER; client -> CLIENT; else -> UNKNOWN }
        }
    }
}
