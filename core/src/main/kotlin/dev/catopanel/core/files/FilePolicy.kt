package dev.catopanel.core.files

import dev.catopanel.core.access.Scope
import dev.catopanel.core.lists.ListKind

/** What a path is, by what a change there can do. */
enum class FileArea {
    /** Not shown at all: home, locks and whatever else is not the user's business. */
    HIDDEN,

    /** `game`, `save` and `mods-disabled` themselves. They cannot be changed. */
    TOP,
    CONFIG,
    LIST,
    WORLD,

    /** A file here can run as code, sooner or later. */
    CODE,
}

enum class FileRefusal(val message: String) {
    HIDDEN("There is nothing here."),
    FIXED("This folder is part of every server and stays as it is."),
    NOT_ALLOWED("You do not have permission for this."),
    NEEDS_MODS("This can run as code, so it needs the permission to manage mods."),
    STOP_FIRST("Stop the server first."),
}

/**
 * The rules for the file browser and SFTP. Both ask here for every single file, with the name it will have in the
 * end and with what is in it. [can] must read current grants, never remembered ones.
 *
 * @param off the server is stopped and nothing is being installed
 */
class FilePolicy(private val can: (Scope) -> Boolean, private val off: Boolean) {
    fun read(path: String): FileRefusal? = when (areaOf(path)) {
        FileArea.HIDDEN -> FileRefusal.HIDDEN
        FileArea.LIST -> FileRefusal.NOT_ALLOWED.unless(can(Scope.SERVER_LISTS_VIEW))
        else -> FileRefusal.NOT_ALLOWED.unless(can(Scope.SERVER_FILES_VIEW))
    }

    /**
     * May [path] be created, written, replaced, renamed or deleted? A move asks for both names, and a folder for
     * everything inside it. [start] is the beginning of the content the file will have, or has when it moves.
     */
    fun change(path: String, folder: Boolean = false, start: ByteArray? = null): FileRefusal? {
        val area = areaOf(path, folder)
        return when (area) {
            FileArea.HIDDEN -> FileRefusal.HIDDEN
            FileArea.TOP -> FileRefusal.FIXED
            FileArea.LIST -> FileRefusal.NOT_ALLOWED.unless(can(Scope.SERVER_LISTS_EDIT))
            else -> when {
                !can(Scope.SERVER_FILES_EDIT) -> FileRefusal.NOT_ALLOWED
                (area == FileArea.CODE || start != null && isProgram(start)) && !can(Scope.SERVER_MODS_MANAGE) -> FileRefusal.NEEDS_MODS
                !off && (area == FileArea.WORLD || area == FileArea.CODE && !changeableWhileOn(path)) -> FileRefusal.STOP_FIRST
                else -> null
            }
        }
    }

    private fun FileRefusal.unless(allowed: Boolean) = if (allowed) null else this

    companion object {
        val TOP = listOf("game", "save", "mods-disabled")
        private const val CONFIG = "game/BepInEx/config"
        private val CONFIG_TYPES = setOf("cfg", "json", "yaml", "yml", "toml", "txt", "ini", "xml", "md")
        private val LISTS = ListKind.entries.map { "save/${it.fileName}" }

        /** Mods are read once at the start, so replacing them meanwhile is safe. The game's own files are not. */
        private val WHILE_ON = listOf("game/BepInEx/plugins", "game/BepInEx/patchers", CONFIG, "mods-disabled")

        // Linux tells upper from lower case, so "bepinex/config" is another folder and falls under CODE.
        fun areaOf(path: String, folder: Boolean = false): FileArea = if (folder) place(path, true) else place(finalName(path), false)

        /**
         * SFTP apps upload `a.cfg` as `a.cfg.filepart` and rename it at the end. It counts as what it will be, so
         * it can be uploaded by the same people, and `x.dll.filepart` still counts as code.
         */
        private fun finalName(path: String): String {
            val short = PARTIAL.firstOrNull { path.endsWith(it) }?.let(path::removeSuffix) ?: return path
            return if ('/' in short && !short.endsWith('/')) short else path
        }

        /** Part of a file, left by an app that will go on with it. */
        fun isPartial(path: String) = PARTIAL.any { path.endsWith(it) }
        private val PARTIAL = listOf(".filepart", ".part")

        private fun place(path: String, folder: Boolean): FileArea = when {
            path in TOP -> FileArea.TOP
            path.substringBefore('/') !in TOP -> FileArea.HIDDEN
            path in LISTS && !folder -> FileArea.LIST
            path.startsWith("save/") -> FileArea.WORLD
            path.startsWith("$CONFIG/") && (folder || extension(path) in CONFIG_TYPES) -> FileArea.CONFIG
            else -> FileArea.CODE
        }

        /** A change here is used only after a restart. */
        fun needsRestart(path: String) = WHILE_ON.take(2).any { path == it || path.startsWith("$it/") }

        private fun extension(path: String) = path.substringAfterLast('/').let { if ('.' in it) it.substringAfterLast('.').lowercase() else "" }
        private fun changeableWhileOn(path: String) = WHILE_ON.any { path == it || path.startsWith("$it/") }

        /** ELF, Windows programs and libraries, and scripts, whatever the file is called. */
        fun isProgram(start: ByteArray): Boolean = PROGRAMS.any { magic -> start.size >= magic.size && magic.indices.all { start[it] == magic[it] } }
        private val PROGRAMS = listOf(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()), "MZ".encodeToByteArray(), "#!".encodeToByteArray())
    }
}
