package dev.catopanel.daemon.servers

import dev.catopanel.core.mods.ModSite
import dev.catopanel.daemon.PanelConfig
import dev.catopanel.host.HostPaths
import dev.catopanel.host.fs.SafeRoot
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.mods.Hexium
import dev.catopanel.host.mods.PackageSource
import dev.catopanel.host.mods.PackageVersion
import dev.catopanel.host.mods.SiteOff
import dev.catopanel.host.mods.Thunderstore
import dev.catopanel.host.stats.LinuxResources
import dev.catopanel.host.stats.Resources
import dev.catopanel.host.supervisor.Supervisor
import dev.catopanel.host.supervisor.SystemdSupervisor
import java.io.IOException
import java.net.DatagramSocket
import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.io.path.readText

/** Everything the panel does outside its own database. Tests replace all of it. All calls block. */
class HostSystem(
    val paths: HostPaths,
    val supervisor: Supervisor,
    val resources: Resources,
    /** Thunderstore. BepInEx itself always comes from here. */
    val packages: PackageSource,
    val files: (serverId: String) -> ServerFiles,
    val portBusy: (Int) -> Boolean = ::udpPortBusy,
    val bootId: () -> String? = ::readBootId,
    val minFreeDiskBytes: Long = 5_000_000_000,
    val logRotations: Int = 5,
    val reservedPorts: () -> Set<Int> = { emptySet() },
    private val hexium: PackageSource = TurnedOff(ModSite.HEXIUM),
) {
    fun packages(site: ModSite) = when (site) { ModSite.THUNDERSTORE -> packages; ModSite.HEXIUM -> hexium }

    companion object {
        fun linux(config: PanelConfig): HostSystem {
            val paths = HostPaths(Path.of(config.paths.root), Path.of(config.paths.logs))
            return HostSystem(
                paths, SystemdSupervisor(), LinuxResources(paths.root), if (config.thunderstore.enabled) Thunderstore() else TurnedOff(ModSite.THUNDERSTORE),
                { SafeRoot(paths.servers, it, paths.staging) },
                minFreeDiskBytes = config.limits.minFreeDiskGb * 1_000_000_000L, logRotations = config.retention.consoleRotations,
                reservedPorts = { readReservedPorts(Path.of(config.paths.reservedPorts)) },
                hexium = if (config.hexium.enabled) Hexium() else TurnedOff(ModSite.HEXIUM),
            )
        }
    }
}

private class TurnedOff(private val site: ModSite) : PackageSource {
    private fun off(): Nothing = throw SiteOff(site)
    override fun newest(namespace: String, name: String): PackageVersion = off()
    override fun version(namespace: String, name: String, version: String): PackageVersion = off()
    override fun download(version: PackageVersion, target: Path, maxBytes: Long) = off()
}

private fun udpPortBusy(port: Int): Boolean = try {
    DatagramSocket(port).close()
    false
} catch (_: IOException) {
    true
}

fun readReservedPorts(file: Path): Set<Int> = try {
    file.readLines().mapNotNull { it.substringBefore('#').trim().toIntOrNull() }.toSet()
} catch (_: IOException) {
    emptySet()
}

private fun readBootId(): String? = try {
    Path.of("/proc/sys/kernel/random/boot_id").readText().trim()
} catch (_: IOException) {
    null
}
