package dev.catopanel.host

import dev.catopanel.host.fs.SafeRoot
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/** Replaces one file over and over until it is killed. */
fun main(args: Array<String>) {
    val dir = Path.of(args[0])
    val files = SafeRoot(dir.resolve("servers"), "abc123def456", dir.resolve("staging"))
    var round = 0
    while (true) {
        val prepared = Files.createTempFile(dir.resolve("staging"), "p", "")
        prepared.writeText("${round++ % 10}".repeat(3_000_000))
        files.moveIn(prepared, "game/a.cfg")
        if (round == 1) print("started")
    }
}
