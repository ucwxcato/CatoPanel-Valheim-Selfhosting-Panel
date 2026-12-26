package dev.catopanel.testkit

import dev.catopanel.core.files.FileRefusal
import dev.catopanel.core.files.FileRefusal.FIXED
import dev.catopanel.core.files.FileRefusal.HIDDEN
import dev.catopanel.core.files.FileRefusal.NEEDS_MODS
import dev.catopanel.core.files.FileRefusal.NOT_ALLOWED
import dev.catopanel.core.files.FileRefusal.STOP_FIRST

/**
 * What may write to a path: first someone who may only edit files, with the server on and off, then someone who may
 * also manage mods. The policy itself, the browser and SFTP are all held to this one table.
 */
val POLICY_TABLE: Map<String, List<FileRefusal?>> = mapOf(
    "game/BepInEx/config/a.cfg" to listOf(null, null, null, null),
    "game/BepInEx/config/sub/a.YAML" to listOf(null, null, null, null),
    "game/BepInEx/config/a.dll" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/config/a.cfg.dll" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/config/cfg" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/config/a.txt." to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/config/a.cfg.filepart" to listOf(null, null, null, null),
    "game/BepInEx/config/a.dll.filepart" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/config/.filepart" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "save/worlds_local/Midgard.db.part" to listOf(STOP_FIRST, null, STOP_FIRST, null),
    "save/adminlist.txt.filepart" to listOf(NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED),
    "save.part" to listOf(HIDDEN, HIDDEN, HIDDEN, HIDDEN),
    "game/BepInEx/config" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/configs/a.cfg" to listOf(NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
    "game/bepinex/config/a.cfg" to listOf(NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
    "game/BepInEx/plugins/x/a.dll" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/plugins/x/readme.txt" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/patchers/a.dll" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "game/BepInEx/core/a.dll" to listOf(NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
    "game/valheim_server.x86_64" to listOf(NEEDS_MODS, NEEDS_MODS, STOP_FIRST, null),
    "mods-disabled/x/a.dll" to listOf(NEEDS_MODS, NEEDS_MODS, null, null),
    "save/worlds_local/Midgard.db" to listOf(STOP_FIRST, null, STOP_FIRST, null),
    "save/other.txt" to listOf(STOP_FIRST, null, STOP_FIRST, null),
    "save/adminlist.txt" to listOf(NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED, NOT_ALLOWED),
    "game" to listOf(FIXED, FIXED, FIXED, FIXED),
    "save" to listOf(FIXED, FIXED, FIXED, FIXED),
    "home/x" to listOf(HIDDEN, HIDDEN, HIDDEN, HIDDEN),
    ".lock" to listOf(HIDDEN, HIDDEN, HIDDEN, HIDDEN),
    "Game/x" to listOf(HIDDEN, HIDDEN, HIDDEN, HIDDEN),
    "games/x" to listOf(HIDDEN, HIDDEN, HIDDEN, HIDDEN),
)
