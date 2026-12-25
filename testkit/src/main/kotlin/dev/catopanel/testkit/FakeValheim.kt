package dev.catopanel.testkit

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** The fake game binary. Its options are documented at the top of the script. */
object FakeValheim {
    const val BINARY = "valheim_server.x86_64"

    /** Puts the fake where a real install has the game. Linux only. */
    fun installInto(gameDir: Path): Path {
        Files.createDirectories(gameDir)
        val target = gameDir.resolve(BINARY)
        val source = checkNotNull(javaClass.getResourceAsStream("/fake-valheim.sh")) { "Fake server is not on the classpath" }
        source.use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-xr-x"))
        return target
    }
}
