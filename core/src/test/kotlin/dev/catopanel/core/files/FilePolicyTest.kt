package dev.catopanel.core.files

import dev.catopanel.core.access.Scope
import dev.catopanel.core.access.Scope.SERVER_FILES_EDIT
import dev.catopanel.core.access.Scope.SERVER_FILES_VIEW
import dev.catopanel.core.access.Scope.SERVER_LISTS_EDIT
import dev.catopanel.core.access.Scope.SERVER_LISTS_VIEW
import dev.catopanel.core.access.Scope.SERVER_MODS_MANAGE
import dev.catopanel.core.files.FileRefusal.FIXED
import dev.catopanel.core.files.FileRefusal.HIDDEN
import dev.catopanel.core.files.FileRefusal.NEEDS_MODS
import dev.catopanel.core.files.FileRefusal.NOT_ALLOWED
import dev.catopanel.core.files.FileRefusal.STOP_FIRST
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FilePolicyTest {
    private val files = setOf(SERVER_FILES_VIEW, SERVER_FILES_EDIT)
    private val lists = setOf(SERVER_LISTS_VIEW, SERVER_LISTS_EDIT)
    private val mods = files + SERVER_MODS_MANAGE
    private fun change(scopes: Set<Scope>, path: String, off: Boolean = true, folder: Boolean = false, start: String? = null) =
        FilePolicy(scopes::contains, off).change(path, folder, start?.toByteArray(Charsets.ISO_8859_1))

    /** Path, then what may change it: files alone and everything, each with the server on and off. */
    private val table = listOf(
        listOf("game/BepInEx/config/a.cfg", null, null, null, null),
        listOf("game/BepInEx/config/sub/a.YAML", null, null, null, null),
        listOf("game/BepInEx/config/a.dll", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/config/a.cfg.dll", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/config/cfg", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/config/a.txt.", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/config", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/configs/a.cfg", NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
        listOf("game/bepinex/config/a.cfg", NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
        listOf("game/BepInEx/plugins/x/a.dll", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/plugins/x/readme.txt", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/patchers/a.dll", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("game/BepInEx/core/a.dll", NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
        listOf("game/valheim_server.x86_64", NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
        listOf("mods-disabled/x/a.dll", NEEDS_MODS, NEEDS_MODS, null, null),
        listOf("save/worlds_local/Midgard.db", STOP_FIRST, null, STOP_FIRST, null),
        listOf("save/other.txt", STOP_FIRST, null, STOP_FIRST, null),
        listOf("save/adminlist.txt", NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED),
        listOf("game", FIXED, FIXED, FIXED, FIXED),
        listOf("save", FIXED, FIXED, FIXED, FIXED),
        listOf("home/x", HIDDEN, HIDDEN, HIDDEN, HIDDEN),
        listOf(".lock", HIDDEN, HIDDEN, HIDDEN, HIDDEN),
        listOf("Game/x", HIDDEN, HIDDEN, HIDDEN, HIDDEN),
        listOf("games/x", HIDDEN, HIDDEN, HIDDEN, HIDDEN),
    )

    @Test
    fun `every area asks for the right permission`() {
        for (row in table) {
            val path = row[0] as String
            assertEquals(row.drop(1), listOf(change(files, path, off = false), change(files, path), change(mods, path, off = false), change(mods, path)), path)
        }
        for (path in table.map { it[0] as String }) {
            val nobody = change(setOf(SERVER_FILES_VIEW, SERVER_MODS_MANAGE), path)
            assertEquals(true, nobody != null, "without the right to edit files: $path")
        }
    }

    @Test
    fun `lists have their own permissions`() {
        assertEquals(null, change(lists, "save/bannedlist.txt", off = false))
        assertEquals(STOP_FIRST, change(files + lists, "save/bannedlist.txt", off = false, folder = true))
        assertEquals(NOT_ALLOWED, FilePolicy(files::contains, true).read("save/adminlist.txt"))
        assertEquals(null, FilePolicy(lists::contains, true).read("save/permittedlist.txt"))
        assertEquals(NOT_ALLOWED, FilePolicy(lists::contains, true).read("save/worlds_local"))
        assertEquals(HIDDEN, FilePolicy({ true }, true).read("home/.config"))
    }

    @Test
    fun `a program is a program, whatever its name is`() {
        for (start in listOf("\u007fELF\u0002", "MZ\u0090", "#!/bin/sh")) {
            for (path in listOf("game/BepInEx/config/a.txt", "save/worlds_local/a.db")) {
                assertEquals(NEEDS_MODS, change(files, path, start = start))
                assertEquals(null, change(mods, path, start = start))
            }
        }
        assertEquals(null, change(files, "game/BepInEx/config/a.txt", start = "# an ordinary comment"))
    }
}
