package dev.catopanel.host.stats

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.io.path.readText

/** [cpuMicros] only grows: the difference between two readings is the time used in between. */
data class ServerUsage(val cpuMicros: Long, val memoryBytes: Long, val cgroupMemoryBytes: Long)

data class HostUsage(val cores: Int, val load: Double, val memoryTotal: Long, val memoryAvailable: Long, val diskTotal: Long, val diskFree: Long)

/** Null means that it could not be read, which is not the same as zero. */
interface Resources {
    fun server(controlGroup: String): ServerUsage?
    fun host(): HostUsage?
}

class LinuxResources(private val disk: Path, private val cgroups: Path = Path.of("/sys/fs/cgroup"), private val proc: Path = Path.of("/proc")) : Resources {
    override fun server(controlGroup: String): ServerUsage? = reading {
        val folder = cgroups.resolve(controlGroup.removePrefix("/"))
        ServerUsage(
            number(folder.resolve("cpu.stat"), "usage_usec"),
            // memory.current also counts cached files, which the kernel gives back when needed.
            number(folder.resolve("memory.stat"), "anon"),
            folder.resolve("memory.current").readText().trim().toLong(),
        )
    }

    override fun host(): HostUsage? = reading {
        val store = Files.getFileStore(disk)
        HostUsage(
            Runtime.getRuntime().availableProcessors(),
            proc.resolve("loadavg").readText().substringBefore(' ').toDouble(),
            number(proc.resolve("meminfo"), "MemTotal:") * 1024, number(proc.resolve("meminfo"), "MemAvailable:") * 1024,
            store.totalSpace, store.usableSpace,
        )
    }

    private fun number(file: Path, name: String): Long =
        file.readLines().first { it.startsWith("$name ") }.removePrefix(name).trim().substringBefore(' ').toLong()

    private fun <T> reading(block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: NoSuchElementException) {
        null
    } catch (_: NumberFormatException) {
        null
    }
}
