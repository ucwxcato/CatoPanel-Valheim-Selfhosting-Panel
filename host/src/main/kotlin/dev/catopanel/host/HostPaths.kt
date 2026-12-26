package dev.catopanel.host

import java.nio.file.Path

/** Where everything about the servers lives. The units and launchers in `deploy/` have the same paths written in them. */
data class HostPaths(val root: Path = Path.of("/srv/catopanel"), val logRoot: Path = Path.of("/var/log/catopanel")) {
    val servers: Path get() = root.resolve("servers")

    /** The game user cannot enter it. On the same filesystem as [servers], so files can be renamed into place. */
    val staging: Path get() = root.resolve("staging")
    fun launchFile(id: String): Path = root.resolve("launch").resolve("$id.launch")
    fun logs(id: String): Path = logRoot.resolve("servers").resolve(id)
}
