package dev.catopanel.host.mods

import dev.catopanel.host.fs.ServerFiles
import kotlinx.serialization.Serializable

/** One rename within the server's folder. */
@Serializable
data class Move(val from: String, val to: String)

/**
 * Changes many files of a server as if it were one step. The new files first come to [WORK], where the game does not
 * look. Then everything is a list of renames, which the caller saves before [apply]. Each rename happens or does not,
 * and never replaces anything, so afterwards the disk itself tells which ones to take back. That also works after a crash.
 */
object Swap {
    const val WORK = "mods-disabled/.work"

    fun apply(files: ServerFiles, moves: List<Move>) {
        for (move in moves) {
            files.makeFolder(move.to.substringBeforeLast('/'))
            files.move(move.from, move.to)
        }
    }

    /** Can be repeated, also when it was interrupted itself. */
    fun undo(files: ServerFiles, moves: List<Move>) {
        for (move in moves.reversed()) {
            if (files.info(move.from) == null && files.info(move.to) != null) {
                files.makeFolder(move.from.substringBeforeLast('/'))
                files.move(move.to, move.from)
            }
        }
    }
}
