package dev.catopanel.ctl

import dev.catopanel.daemon.ConfigException
import dev.catopanel.daemon.PanelConfig
import dev.catopanel.daemon.security.PanelKey
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

enum class Level(val mark: String) { OK("  ok   "), ADVICE("advice "), PROBLEM("PROBLEM") }
data class Finding(val level: Level, val text: String)

/** What the checks need from the machine. Tests answer instead. */
interface Machine {
    /** What the command prints, or null if it fails or is not there. */
    fun run(vararg command: String): String?
    /** The answer's status, or null if nobody answers. */
    fun get(address: String): Int?
    val root: Path
}

object RealMachine : Machine {
    override val root: Path = Path.of("/")
    override fun run(vararg command: String): String? = try {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        if (process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) text.trim() else null
    } catch (_: IOException) {
        null
    }

    override fun get(address: String): Int? = try {
        (URI(address).toURL().openConnection() as HttpURLConnection).run { connectTimeout = 5_000; readTimeout = 5_000; responseCode }
    } catch (_: IOException) {
        null
    }
}

/** Looks and reports. It never repairs, and it never opens the database in a way that would upgrade it. */
class Doctor(private val config: PanelConfig, private val machine: Machine = RealMachine) {
    private val found = ArrayList<Finding>()
    private fun ok(text: String) { found += Finding(Level.OK, text) }
    private fun advice(text: String) { found += Finding(Level.ADVICE, text) }
    private fun problem(text: String) { found += Finding(Level.PROBLEM, text) }
    private fun at(path: String): Path = machine.root.resolve(path.removePrefix("/"))

    fun run(): List<Finding> {
        libraries()
        programs()
        folders()
        key()
        database()
        service()
        address()
        space()
        ssh()
        return found
    }

    private fun libraries() {
        val known = machine.run("ldconfig", "-p") ?: machine.run("/sbin/ldconfig", "-p") ?: return advice("The installed libraries could not be listed.")
        val missing = LIBRARIES.filterNot { (file, _) -> known.lineSequence().any { it.trim().startsWith("$file ") } }.map { it.second }.distinct()
        if (missing.isEmpty()) ok("The libraries that the game needs are there") else problem("Missing packages: ${missing.joinToString(" ")}. Without them the game or crossplay fails. Install them with apt-get.")
        if (!at("/lib/ld-linux.so.2").toFile().exists() && !at("/usr/lib32/ld-linux.so.2").toFile().exists()) problem("Missing package: lib32gcc-s1. SteamCMD cannot run without it.")
    }

    private fun programs() {
        val steam = at("/var/lib/cato-steam/steamcmd/steamcmd.sh")
        // Only the game's user may run it, so the panel can check no more than this.
        if (steam.isRegularFile()) ok("SteamCMD is installed") else problem("SteamCMD is not at $steam. Run the installer again.")
        val launchers = listOf("cato-launch", "cato-steamcmd").map { at("/usr/lib/catopanel/$it") }
        for (file in launchers) {
            if (!file.isExecutable()) problem("$file is missing. Run the installer again.")
            else if (writableByOthers(file)) problem("$file can be changed by someone other than root. Run: chmod 755 $file")
        }
        val units = listOf("catopanel.service", "catopanel-server@.service", "catopanel-steamcmd@.service").filterNot { at("/etc/systemd/system/$it").isRegularFile() }
        if (units.isEmpty()) ok("The systemd units are installed") else problem("Missing units: ${units.joinToString(", ")}. Run the installer again.")
    }

    private fun folders() {
        val root = config.paths.root
        val wrong = listOf("$root/servers", "$root/launch", "$root/staging", "${config.paths.logs}/servers").map(::at).filterNot { it.isDirectory() && Files.isWritable(it) }
        if (wrong.isEmpty()) ok("The panel can write to its folders")
        else problem("The panel cannot write to ${wrong.joinToString(", ")}. Run doctor as the catopanel user; if that is so already, run the installer again.")
    }

    private fun key() = try {
        val file = Path.of(config.security.keyFile)
        val _ = PanelKey.load(file)
        if (readableByAll(file)) problem("Everyone on this machine can read $file. Run: chmod 640 $file") else ok("The key file is readable and private")
    } catch (e: ConfigException) {
        problem(e.message.orEmpty())
    }

    private fun database() {
        if (!config.database.url.startsWith("jdbc:sqlite:")) return ok("The database is PostgreSQL, which is not checked here")
        val file = Path.of(config.database.url.removePrefix("jdbc:sqlite:").substringBefore('?'))
        if (!file.isRegularFile()) return problem("There is no database yet. Start the panel, or make the first account with create-owner.")
        try {
            DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
                connection.createStatement().use { statement ->
                    val _ = statement.execute("PRAGMA query_only = 1")
                    val state = statement.executeQuery("PRAGMA quick_check(1)").use { if (it.next()) it.getString(1) else "no answer" }
                    if (state == "ok") ok("The database is in order") else problem("The database is damaged: $state. Restore a copy.")
                    val admins = statement.executeQuery("SELECT count(*) FROM grants JOIN users ON users.id = grants.user_id WHERE scope = 'admin' AND disabled_at IS NULL")
                        .use { if (it.next()) it.getInt(1) else 0 }
                    if (admins == 0) problem("No account has full access. Make one with create-owner.")
                }
            }
        } catch (e: SQLException) {
            problem("The database cannot be read: ${e.message}")
        }
    }

    private fun service() {
        val local = "http://${config.server.bind}:${config.server.port}"
        if (machine.get("$local/readyz") == 200) ok("The panel answers at $local") else problem("The panel does not answer at $local. Look at: journalctl -u catopanel -n 50")
        if (machine.run("systemctl", "is-enabled", "catopanel") != "enabled") problem("The panel does not start by itself after a reboot. Run: systemctl enable catopanel")
        if (config.server.allowInsecureBind) advice("allowInsecureBind is on, so the panel can be reached without HTTPS")
    }

    private fun address() {
        val origin = config.server.publicOrigin
        if (URI(origin).host in setOf("localhost", "127.0.0.1")) return advice("People can only use the panel on this machine or through an SSH tunnel, because publicOrigin is $origin")
        // The panel answers readyz only on this machine itself. Not being signed in is an answer only the panel gives.
        when (val status = machine.get("$origin/api/v1/auth/me")) {
            401 -> ok("$origin leads to the panel")
            null -> advice("$origin does not answer from here. If it works in a browser, all is well: some networks cannot reach their own address")
            else -> problem("$origin answers with $status instead of the panel. Look at the proxy's configuration.")
        }
    }

    private fun space() {
        val free = try { Files.getFileStore(at(config.paths.root)).usableSpace } catch (_: IOException) { return }
        val gigabytes = free / 1_000_000_000
        if (gigabytes < config.limits.minFreeDiskGb) problem("Only $gigabytes GB are free. The panel refuses new servers and updates below ${config.limits.minFreeDiskGb} GB.") else ok("$gigabytes GB are free")
        val memory = runCatching { at("/proc/meminfo").readText().lineSequence().first { it.startsWith("MemTotal") }.filter(Char::isDigit).toLong() / 1_000_000 }.getOrNull()
        if (memory != null && memory < 4) advice("This machine has about $memory GB of memory. One Valheim server needs 2 to 4 GB")
    }

    /** Advice only: this machine belongs to its owner. Files that cannot be read are left out. */
    private fun ssh() {
        val included = runCatching { Files.list(at("/etc/ssh/sshd_config.d")).use { all -> all.filter { it.name.endsWith(".conf") }.sorted().toList() } }.getOrDefault(emptyList())
        val lines = (included + listOf(at("/etc/ssh/sshd_config"))).flatMap { runCatching { it.readText().lines() }.getOrDefault(emptyList()) }
            .map { it.trim().split(Regex("\\s+")) }.filter { it.size >= 2 }
        // The first value counts, and the included files come first.
        fun setting(name: String) = lines.firstOrNull { it[0].equals(name, ignoreCase = true) }?.get(1)?.lowercase()
        if (setting("PasswordAuthentication") != "no" && lines.isNotEmpty()) {
            advice(if (setting("PermitRootLogin") == "yes") "SSH lets root sign in with a password. Use keys, and set PasswordAuthentication no" else "SSH accepts passwords. Keys are safer: set PasswordAuthentication no")
        }
    }

    private fun writableByOthers(file: Path) = posix(file).any { it == PosixFilePermission.GROUP_WRITE || it == PosixFilePermission.OTHERS_WRITE }
    private fun readableByAll(file: Path) = PosixFilePermission.OTHERS_READ in posix(file)
    private fun posix(file: Path) = try { Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS) } catch (_: UnsupportedOperationException) { emptySet() }

    private companion object {
        // The last one is easy to miss: without it crossplay seems to start, but never gets a join code.
        val LIBRARIES = listOf("libatomic.so.1" to "libatomic1", "libpulse.so.0" to "libpulse0", "libstdc++.so.6" to "libstdc++6", "libpulse-mainloop-glib.so.0" to "libpulse-mainloop-glib0")
    }
}
