package dev.catopanel.ctl

import dev.catopanel.daemon.ConfigException
import dev.catopanel.daemon.PanelConfig
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.loadConfig
import dev.catopanel.daemon.security.PanelKey
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.service.AdminException
import dev.catopanel.daemon.service.AdminService
import kotlinx.coroutines.runBlocking
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.system.exitProcess

private const val USAGE = """Usage: ctl --config <file> <command>

  create-key               Make the key file that protects stored secrets
  create-owner <name>      Make an account with full access
  reset-password <name>    Set a new password and sign the user out everywhere
  reset-2fa <name>         Turn off two-factor sign-in and sign the user out everywhere
  doctor                   Check this machine and the installation, and change nothing
  backup <new file>        Copy the database to a new file, also while the panel runs
  reserved-ports <folder>  List the ports in PufferPanel's server files, for the installer

Passwords are asked for. Scripts can add --password-stdin to send one on the first line of input.
A password is never a command argument, because other users of this machine can see those."""

fun main(args: Array<String>) {
    // Only problems: this is a tool for people, not a service.
    System.setProperty("LOG_LEVEL", "WARN")
    val fromInput = args.lastOrNull() == "--password-stdin"
    val password = if (fromInput) { { readlnOrNull() ?: throw AdminException("No password was given.") } } else ::askPassword
    exitProcess(run(if (fromInput) args.dropLast(1) else args.toList(), password))
}

/** Returns the exit code. */
fun run(args: List<String>, password: () -> String): Int {
    val command = args.drop(2)
    val named = command.size == 2 && command[0] in setOf("create-owner", "reset-password", "reset-2fa", "backup", "reserved-ports")
    if (args.firstOrNull() != "--config" || !(named || command == listOf("create-key") || command == listOf("doctor"))) {
        System.err.println(USAGE)
        return 64
    }
    try {
        // Works before there is a config, because the installer needs it to make one.
        if (command[0] == "reserved-ports") {
            println(reservedPorts(Path.of(command[1])).joinToString("\n"))
            return 0
        }
        val config = loadConfig(Path.of(args[1]))
        when (command[0]) {
            "create-key" -> createKey(Path.of(config.security.keyFile))
            "doctor" -> return if (report(Doctor(config).run())) 0 else 1
            "backup" -> backup(config, Path.of(command[1]))
            else -> account(config, command[0], command[1], password)
        }
        return 0
    } catch (e: ConfigException) {
        System.err.println(e.message)
        return 78
    } catch (e: AdminException) {
        System.err.println(e.message)
        return 1
    }
}

private fun createKey(file: Path) {
    file.toAbsolutePath().parent?.let(Files::createDirectories)
    // Readable by the owner from the first moment. The installer then hands it to the panel's group.
    val private = if ("posix" in file.fileSystem.supportedFileAttributeViews()) {
        arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    } else emptyArray()
    try {
        // Never replaces a key: everything encrypted with the old one would be lost.
        Files.newByteChannel(file, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), *private).use {
            it.write(java.nio.ByteBuffer.wrap(PanelKey.generate().toByteArray()))
        }
    } catch (_: FileAlreadyExistsException) {
        throw AdminException("$file already exists. It was left as it is.")
    }
    println("Created $file. Keep a copy somewhere safe: without it, stored passwords and two-factor cannot be read.")
}

private fun backup(config: PanelConfig, target: Path) {
    if (!config.database.url.startsWith("jdbc:sqlite:")) throw AdminException("This copies SQLite only. Use pg_dump for PostgreSQL.")
    if (Files.exists(target)) throw AdminException("$target already exists. Choose a new name.")
    try {
        DriverManager.getConnection(config.database.url).use { PanelDatabase.copyTo(it, target.toAbsolutePath()) }
    } catch (e: SQLException) {
        throw AdminException("The copy could not be written: ${e.message}")
    }
    println("Copied the database to $target. Keep it with ${config.security.keyFile}: one is useless without the other.")
}

private fun report(findings: List<Finding>): Boolean {
    for (finding in findings) println("${finding.level.mark}  ${finding.text}")
    val problems = findings.count { it.level == Level.PROBLEM }
    println(if (problems == 0) "\nNothing is wrong." else "\n$problems ${if (problems == 1) "problem" else "problems"} found.")
    return problems == 0
}

private fun account(config: PanelConfig, command: String, name: String, password: () -> String) = PanelDatabase.open(config.database).use { db ->
    val admin = AdminService(db, PasswordHasher())
    runBlocking {
        when (command) {
            "create-owner" -> { admin.createOwner(name, password()); println("Created $name with full access.") }
            "reset-password" -> { admin.resetPassword(name, password()); println("Changed. $name is signed out everywhere.") }
            "reset-2fa" -> { admin.resetTwoFactor(name); println("Two-factor sign-in is off for $name, who is signed out everywhere.") }
        }
    }
}

private fun askPassword(): String {
    val console = System.console() ?: throw AdminException("There is no terminal to ask for the password. Use --password-stdin.")
    val first = String(console.readPassword("New password: ") ?: throw AdminException("Cancelled."))
    if (String(console.readPassword("Again: ") ?: charArrayOf()) != first) throw AdminException("The passwords are not the same.")
    return first
}
