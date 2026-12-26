package dev.catopanel.daemon

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import dev.catopanel.host.fs.ServerFiles
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val HALL = "hall00000001"
private const val STEAM = "76561190000000001"
private const val CONFIG = "game/BepInEx/config"

class FilesTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel
    private val root get() = panel.paths.servers.resolve(HALL)

    @BeforeEach
    fun open() {
        panel = TestPanel(dir)
        for (folder in listOf(CONFIG, "game/BepInEx/plugins", "save/worlds_local", "mods-disabled", "home")) root.resolve(folder).createDirectories()
        root.resolve("$CONFIG/a.cfg").writeText("[Main]\r\n\r\n## How many\n# Setting type: Int32\r\n# Default value: 3\r\nCount = 3\r\nHook = https://example.com/secret-hook\r\n")
        root.resolve("save/worlds_local/Midgard.db").writeText("world")
        root.resolve("game/BepInEx/plugins/mod.dll").writeText("MZ code")
        root.resolve("home/secret").writeText("hidden")
    }

    @AfterEach
    fun close() = panel.close()

    private suspend fun TestPanel.owner(): Browser {
        server(HALL, "The hall")
        user("Owner", setOf(Scope.ADMIN))
        return signedIn("Owner")
    }
    private suspend fun TestPanel.someone(name: String, vararg scopes: Scope): Browser {
        user(name, servers = mapOf(HALL to scopes.toSet()))
        return signedIn(name)
    }
    private fun body(vararg fields: Pair<String, Any?>): String = JsonObject(fields.associate { (name, value) ->
        name to when (value) { null -> JsonNull; is JsonElement -> value; is Boolean -> JsonPrimitive(value); else -> JsonPrimitive("$value") }
    }).toString()
    private suspend fun Browser.get(path: String) = send("GET", "/servers/$HALL/$path")
    private suspend fun Browser.save(path: String, text: String, hash: String) = send("PUT", "/servers/$HALL/files/content?path=$path", body("text" to text), mapOf("If-Match" to hash))
    private suspend fun Browser.upload(path: String, content: ByteArray, more: String = "") = send("POST", "/servers/$HALL/files/upload?path=$path$more", content)
    private suspend fun Browser.move(from: String, to: String) = send("POST", "/servers/$HALL/files/move", body("from" to from, "to" to to)).code()
    private suspend fun Browser.delete(path: String) = send("POST", "/servers/$HALL/files/delete", body("path" to path)).code()
    private suspend fun Browser.list(kind: String, hash: String, vararg fields: Pair<String, Any?>): HttpResponse = send("PUT", "/servers/$HALL/lists/$kind", body(*fields), mapOf("If-Match" to hash))
    private suspend fun Browser.lists(): Map<String, JsonElement> = (get("lists").json().at("lists") as JsonArray).associateBy { it.text("kind") }
    private fun names(json: JsonElement, list: String = "entries", field: String = "name") = (json.at(list) as JsonArray).map { it.text(field) }
    private fun hash(path: String) = ServerFiles.sha256(root.resolve(path).readBytes())
    private fun valid(schema: String, json: JsonElement) = assertEquals(emptyList<String>(), OpenApi.errors(schema, json.toString()))
    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> for ((name, text) in files) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
    }.toByteArray()
    private fun staged() = Files.list(panel.paths.staging).use { it.toList() }

    @Test
    fun `shows the folders of the server and nothing else`() = panel.test {
        val owner = owner()
        val top = owner.get("files").json()
        valid("Folder", top)
        assertEquals(listOf("game", "save", "mods-disabled"), names(top))
        val folder = owner.get("files?path=$CONFIG").json()
        valid("Folder", folder)
        assertEquals(listOf("a.cfg"), names(folder))
        for (path in listOf("home", "home/secret", "game/../home", "/etc", "..", "game/none", ".lock")) {
            assertTrue(owner.get("files?path=$path").status.value >= 400, path)
            assertTrue(owner.get("files/content?path=$path").status.value >= 400, path)
            assertTrue(owner.get("files/download?path=$path").status.value >= 400, path)
            if (path != "game/none") assertTrue(owner.save(path, "x", "none").status.value >= 400, path)
        }
    }

    @Test
    fun `saves only what was not changed by someone else, and keeps the old text`() = panel.test {
        val owner = owner()
        val file = owner.get("files/content?path=$CONFIG/a.cfg").json()
        valid("FileContent", file)
        assertEquals(root.resolve("$CONFIG/a.cfg").readText(), file.text("text"))
        val saved = owner.save("$CONFIG/a.cfg", "one\r\n", file.text("hash"))
        assertEquals("one\r\n", saved.json().text("text"))
        assertEquals("409 CHANGED_ON_DISK", owner.save("$CONFIG/a.cfg", "two", file.text("hash")).code())
        assertEquals("409 CHANGED_ON_DISK", owner.save("$CONFIG/a.cfg", "two", "none").code())
        assertEquals("200 ", owner.save("$CONFIG/new.yml", "a: 1", "none").code())
        assertEquals("428 VERSION_REQUIRED", owner.send("PUT", "/servers/$HALL/files/content?path=$CONFIG/a.cfg", body("text" to "x")).code())
        assertEquals("404 NOT_FOUND", owner.save("$CONFIG/none/new.yml", "a", "none").code())

        val versions = owner.get("files/versions?path=$CONFIG/a.cfg").json()
        valid("FileVersions", versions)
        val old = owner.get("files/versions/${names(versions, "versions", "id").single()}").json()
        assertEquals(file.text("text"), old.text("text"))
        repeat(14) { owner.save("$CONFIG/a.cfg", "round $it", hash("$CONFIG/a.cfg")) }
        assertEquals(10, names(owner.get("files/versions?path=$CONFIG/a.cfg").json(), "versions", "id").size)
        assertEquals(emptyList<Path>(), staged())
        assertTrue("files.save OK Owner $CONFIG/new.yml" in audit())
    }

    @Test
    fun `files that are not text are never offered as text`() = panel.test {
        val owner = owner()
        Files.write(root.resolve("$CONFIG/latin.txt"), byteArrayOf('a'.code.toByte(), 0xE9.toByte()))
        Files.write(root.resolve("$CONFIG/big.txt"), ByteArray(5 * 1024 * 1024 + 1) { 'a'.code.toByte() })
        assertEquals("NOT_TEXT", owner.get("files/content?path=$CONFIG/latin.txt").json().run { assertNull(at("text")); text("noText") })
        assertEquals("TOO_LARGE", owner.get("files/content?path=$CONFIG/big.txt").json().run { assertNull(at("text")); text("noText") })
    }

    @Test
    fun `nobody gets code in without the right to manage mods, by no route`() = panel.test {
        owner()
        val editor = someone("Editor", Scope.SERVER_FILES_VIEW, Scope.SERVER_FILES_EDIT)
        val program = "MZ evil".toByteArray()
        assertEquals("204 ", editor.upload("$CONFIG/fine.txt", "fine".toByteArray()).code())
        val before = root.resolve("game/BepInEx/plugins/mod.dll").readBytes()
        val tries = mapOf<String, suspend () -> String>(
            "upload a library" to { editor.upload("game/BepInEx/plugins/x.dll", program).code() },
            "replace a library" to { editor.upload("game/BepInEx/plugins/mod.dll", program, "&replace=true").code() },
            "upload a program with a harmless name" to { editor.upload("$CONFIG/x.txt", program).code() },
            "write a script" to { editor.save("$CONFIG/x.txt", "#!/bin/sh\n", "none").code() },
            "rename to a library" to { editor.move("$CONFIG/fine.txt", "$CONFIG/fine.dll") },
            "move to the plugins" to { editor.move("$CONFIG/fine.txt", "game/BepInEx/plugins/fine.txt") },
            "swap the whole folder" to { editor.move("$CONFIG", "game/BepInEx/other") },
            "take a library out" to { editor.move("game/BepInEx/plugins/mod.dll", "$CONFIG/mod.txt") },
            "delete a library" to { editor.delete("game/BepInEx/plugins/mod.dll") },
            "make a folder" to { editor.send("POST", "/servers/$HALL/files/mkdir", body("path" to "game/BepInEx/plugins/x")).code() },
        )
        assertEquals(tries.mapValues { "403 NEEDS_MODS" }, tries.mapValues { it.value() })
        assertEquals(tries.size, audit().count { "DENIED Editor" in it }, "each try is on record")
        assertEquals("204 ", editor.upload("save/worlds_local/pack.zip", zip("a.cfg" to "x", "b/evil.txt" to "MZ")).code())
        for (to in listOf(CONFIG, "game/BepInEx/plugins")) {
            assertEquals("403 NEEDS_MODS", editor.send("POST", "/servers/$HALL/files/extract", body("path" to "save/worlds_local/pack.zip", "to" to "$to/new")).code())
        }
        assertFalse(root.resolve("$CONFIG/new").exists(), "nothing is unpacked if one file is refused")
        assertArrayEquals(before, root.resolve("game/BepInEx/plugins/mod.dll").readBytes())
        assertEquals(emptyList<Path>(), staged())
    }

    @Test
    fun `a folder that holds something forbidden cannot be moved or deleted`() = panel.test {
        owner()
        val editor = someone("Editor", Scope.SERVER_FILES_VIEW, Scope.SERVER_FILES_EDIT)
        root.resolve("$CONFIG/sub/deep").createDirectories().resolve("x.dll").writeText("MZ")
        assertEquals("403 NEEDS_MODS", editor.delete("$CONFIG/sub"))
        assertEquals("403 NEEDS_MODS", editor.move("$CONFIG/sub", "$CONFIG/other"))
        Files.delete(root.resolve("$CONFIG/sub/deep/x.dll"))
        assertEquals("204 ", editor.move("$CONFIG/sub", "$CONFIG/other"))
        assertEquals(listOf("0", "1"), editor.get("files/count?path=$CONFIG/other").json().run { listOf(text("files"), text("folders")) })
        assertEquals("204 ", editor.delete("$CONFIG/other"))
        assertEquals("409 FIXED_FOLDER", editor.delete("save"))
    }

    @Test
    fun `worlds are left alone while the server runs, and configs ask for a restart`() = panel.test {
        val owner = owner()
        assertEquals("202 ", owner.send("POST", "/servers/$HALL/actions/start").code())
        live(HALL) { it.state == "RUNNING" && it.operation?.finishedAt != null }
        assertEquals("409 SERVER_RUNNING", owner.upload("save/worlds_local/Midgard.db", "other".toByteArray(), "&replace=true").code())
        assertEquals("409 SERVER_RUNNING", owner.delete("save/worlds_local"))
        assertEquals("409 SERVER_RUNNING", owner.move("save/worlds_local/Midgard.db", "$CONFIG/x.txt"))
        assertEquals("200 ", owner.get("files/download?path=save/worlds_local/Midgard.db").code())
        assertFalse(services.monitor.get(HALL).detail.value!!.restartRequired)
        assertEquals("200 ", owner.save("$CONFIG/a.cfg", "x", hash("$CONFIG/a.cfg")).code())
        live(HALL) { it.restartRequired }
        owner.send("POST", "/servers/$HALL/actions/restart")
        live(HALL) { !it.restartRequired && it.state == "RUNNING" && it.operation?.finishedAt != null }
        owner.send("POST", "/servers/$HALL/actions/stop")
        live(HALL) { it.state == "STOPPED" && it.operation?.finishedAt != null }
        assertEquals("204 ", owner.upload("save/worlds_local/Midgard.db", "other".toByteArray(), "&replace=true").code())
        assertEquals("other", root.resolve("save/worlds_local/Midgard.db").readText())
    }

    @Test
    fun `uploads, downloads and unpacks`() = panel.test {
        val owner = owner()
        val content = ByteArray(3_000_000) { (it * 31).toByte() }
        assertEquals("204 ", owner.upload("mods-disabled/big.bin", content).code())
        assertEquals("409 EXISTS", owner.upload("mods-disabled/big.bin", content).code())
        val download = owner.get("files/download?path=mods-disabled/big.bin")
        assertArrayEquals(content, download.bodyAsBytes())
        assertTrue("attachment" in download.headers["Content-Disposition"]!!)
        val unzipped = ZipInputStream(ByteArrayInputStream(owner.get("files/download?path=save").bodyAsBytes())).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readAllBytes().decodeToString() } }
        assertEquals(mapOf("worlds_local/" to "", "worlds_local/Midgard.db" to "world"), unzipped)

        owner.upload("mods-disabled/mod.zip", zip("a.dll" to "MZ", "sub\\b.txt" to "b"))
        suspend fun extract(path: String, to: String) = owner.send("POST", "/servers/$HALL/files/extract", body("path" to path, "to" to to)).code()
        assertEquals("204 ", extract("mods-disabled/mod.zip", "mods-disabled/mod"))
        assertEquals("b", root.resolve("mods-disabled/mod/sub/b.txt").readText())
        assertEquals("409 EXISTS", extract("mods-disabled/mod.zip", "mods-disabled/mod"))
        owner.upload("mods-disabled/bad.zip", zip("fine.txt" to "x", "../../../evil.txt" to "x"))
        assertEquals("400 BAD_ARCHIVE", extract("mods-disabled/bad.zip", "mods-disabled/bad"))
        assertEquals("400 BAD_ARCHIVE", extract("mods-disabled/big.bin", "mods-disabled/bad"))
        assertFalse(root.resolve("mods-disabled/bad").exists())
        freeDisk = 1_000
        assertEquals("409 DISK_FULL", owner.upload("mods-disabled/more.bin", content).code())
        assertEquals(emptyList<Path>(), staged())
    }

    @Test
    fun `a config is changed value by value, and values stay out of the activity log`() = panel.test {
        val owner = owner()
        val before = root.resolve("$CONFIG/a.cfg").readText()
        val config = owner.get("configs?path=$CONFIG/a.cfg").json()
        valid("ConfigFile", config)
        suspend fun change(key: String, value: String, hash: String) = owner.send("PUT", "/servers/$HALL/configs?path=$CONFIG/a.cfg", """{"changes":[{"section":"Main","key":"$key","value":"$value"}]}""", mapOf("If-Match" to hash))
        val bad = change("Count", "many", config.text("hash"))
        assertEquals(setOf("Main/Count"), (bad.json().at("fieldErrors") as JsonObject).keys)
        assertEquals("200 ", change("Count", "5", config.text("hash")).code())
        assertEquals(before.replace("Count = 3", "Count = 5"), root.resolve("$CONFIG/a.cfg").readText())
        assertEquals("409 CHANGED_ON_DISK", change("Count", "6", config.text("hash")).code())
        assertEquals("200 ", change("Hook", "https://example.com/other-hook", hash("$CONFIG/a.cfg")).code())
        assertTrue("Main / Hook" in auditText())
        assertFalse("-hook" in auditText())
    }

    @Test
    fun `lists change by one line, and the first permitted player needs a yes`() = panel.test {
        val owner = owner()
        val moderator = "Moderator".also { user(it, servers = mapOf(HALL to RolePreset.MODERATOR.scopes)) }.let { signedIn(it) }
        root.resolve("save/bannedlist.txt").writeText("// banned\r\n$STEAM\r\nastrid\r\n")
        val lists = moderator.get("lists").json()
        valid("PlayerLists", lists)
        val banned = moderator.lists().getValue("banned")
        assertEquals("400 INVALID_INPUT", moderator.list("banned", banned.text("hash"), "add" to "steam_$STEAM").code())
        assertEquals("200 ", moderator.list("banned", banned.text("hash"), "add" to " V_other ").code())
        assertEquals("// banned\r\n$STEAM\r\nastrid\r\nV_other\r\n", root.resolve("save/bannedlist.txt").readText())
        assertEquals("409 CHANGED_ON_DISK", moderator.list("banned", banned.text("hash"), "add" to "V_x").code())

        assertEquals("200 ", moderator.list("admin", "none", "add" to "Steam_$STEAM").code())
        val admin = (moderator.lists().getValue("admin").at("entries") as JsonArray).single()
        assertEquals("""["banned"]""", admin.at("alsoOn").toString())
        assertEquals("200 ", moderator.list("banned", hash("save/bannedlist.txt"), "remove" to "Steam_$STEAM").code())
        assertEquals("// banned\r\nastrid\r\nV_other\r\n", root.resolve("save/bannedlist.txt").readText())

        assertEquals("409 LOCKS_OUT", moderator.list("permitted", "none", "add" to "V_x").code())
        assertEquals("409 LOCKS_OUT", owner.save("save/permittedlist.txt", "V_x\n", "none").code())
        assertEquals("409 LOCKS_OUT", owner.upload("save/permittedlist.txt", "V_x\n".toByteArray()).code())
        assertFalse(root.resolve("save/permittedlist.txt").exists())
        assertEquals("200 ", moderator.list("permitted", "none", "add" to "V_x", "confirmLockout" to true).code())
        assertEquals("403 FORBIDDEN", moderator.get("files").code())
        assertTrue("lists.change OK Moderator save/bannedlist.txt" in audit())
    }
}
