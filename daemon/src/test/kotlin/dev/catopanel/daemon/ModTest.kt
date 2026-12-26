package dev.catopanel.daemon

import dev.catopanel.core.access.RolePreset
import dev.catopanel.core.access.Scope
import dev.catopanel.core.launch.LaunchFile
import dev.catopanel.daemon.db.Operations
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.mods.Swap
import dev.catopanel.testkit.FakePackages
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ModTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel

    /** Counts down with every rename of a mod folder. At zero the disk fails, or the panel dies. */
    @Volatile private var movesLeft = Int.MAX_VALUE
    @Volatile private var dies = false
    private class PanelDied : Error()

    @BeforeEach fun open() {
        panel = TestPanel(dir) { files ->
            object : ServerFiles by files {
                override fun move(from: String, to: String) {
                    if (movesLeft-- == 0) if (dies) throw PanelDied() else throw IOException("The disk is gone")
                    files.move(from, to)
                }
            }
        }
        panel.packages.offer("A-Lib-1.0.0")
        panel.packages.offer("A-Lib-1.5.0", categories = listOf("Libraries"))
        panel.packages.offer("A-Boats-1.0.0", "A-Lib-1.5.0", "denikson-BepInExPack_Valheim-5.4.2300", categories = listOf("Server-side", "Client-side"), files = mapOf(
            "plugins/Boats.dll" to "MZ one", "plugins/lang/en.json" to "{}", "config/boats.cfg" to "[A]\n", "README.md" to "hi", "BepInEx/core/x.dll" to "MZ",
        ))
        panel.packages.offer("A-Boats-2.0.0", "A-Lib-1.5.0", files = mapOf("plugins/Boats.dll" to "MZ two", "patchers/Early.dll" to "MZ", "config/boats.cfg" to "[B]\n", "config/new.cfg" to "[C]\n"))
    }
    @AfterEach fun close() = panel.close()

    private val hall = "hall00000001"
    private val root get() = panel.paths.servers.resolve(hall)
    private val plugins get() = root.resolve("game/BepInEx/plugins")
    private suspend fun TestPanel.ready(): Browser {
        server(hall)
        user("Owner", setOf(Scope.ADMIN))
        val owner = signedIn("Owner")
        assertEquals(202, owner.send("POST", "/servers/$hall/install", """{"mode":"pack"}""").status.value)
        assertEquals("SUCCEEDED", finished(hall).state)
        return owner
    }

    private suspend fun Browser.plan(mod: String): JsonElement = send("POST", "/servers/$hall/mods/plan", """{"package":"$mod"}""").also { assertEquals("200 ", it.code()) }.json()
    private suspend fun Browser.install(plan: JsonElement, more: String = "") = send("POST", "/servers/$hall/mods/install", """{"planId":"${plan.text("id")}","hash":"${plan.text("hash")}"$more}""")
    private suspend fun Browser.add(mod: String) = install(plan(mod)).also { assertEquals("200 ", it.code()) }.json()
    private suspend fun Browser.mods() = send("GET", "/servers/$hall/mods").json()
    private fun JsonElement.list(name: String): JsonArray = at(name)!!.jsonArray
    private fun JsonElement.texts(name: String) = list(name).map { it.jsonPrimitive.content }
    private fun JsonElement.mod(name: String) = list("mods").first { it.text("name") == name }
    private fun JsonElement.shown() = list("mods").map { "${it.text("name")} ${it.at("version")?.jsonPrimitive?.content} ${if (it.text("enabled") == "true") "on" else "off"}" }

    /** Every file of the server with its content. */
    private fun disk(): Map<String, String> = Files.walk(root).use { all -> all.filter { it.isRegularFile() }.toList() }.associate { "${root.relativize(it)}".replace('\\', '/') to it.readText() }.toSortedMap()

    @Test
    fun `planning is limited, because each plan downloads`() = panel.test {
        val owner = ready()
        repeat(10) { assertEquals("400 BAD_MOD", owner.send("POST", "/servers/$hall/mods/plan", """{"package":"A-Nothing"}""").code()) }
        assertEquals("429 RATE_LIMITED", owner.send("POST", "/servers/$hall/mods/plan", """{"package":"A-Lib"}""").code())
        now += 61_000
        val _ = owner.plan("A-Lib")
    }

    /** A full disk under the database. Every change must fail before it touches a file. */
    @Test
    fun `when the database cannot be written, no file changes`() = panel.test {
        val owner = ready()
        val _ = owner.add("A-Boats-1.0.0")
        val boats = owner.mods().mod("Boats").text("id")
        val plan = owner.plan("A-Boats-2.0.0")
        val before = disk()
        val launch = paths.launchFile(hall).takeIf { it.exists() }?.readText()
        val config = "game/BepInEx/config/boats.cfg"
        suspend fun readOnly(on: Boolean) = db.query { (connection.connection as java.sql.Connection).createStatement().use { it.execute("PRAGMA query_only = ${if (on) 1 else 0}") } }
        readOnly(true)
        val answers = listOf(
            owner.install(plan),
            owner.send("PUT", "/servers/$hall/mods/$boats/enabled", """{"enabled":false}"""),
            owner.send("DELETE", "/servers/$hall/mods/$boats"),
            owner.send("PUT", "/servers/$hall/files/content?path=$config", """{"text":"x"}""", mapOf("If-Match" to dev.catopanel.host.fs.ServerFiles.sha256("[A]\n".toByteArray()))),
            owner.send("POST", "/servers/$hall/files/delete", """{"path":"$config"}"""),
            owner.send("PUT", "/servers/$hall/lists/BANNED", """{"add":["76561190000000001"]}""", mapOf("If-Match" to "none")),
            owner.send("POST", "/servers/$hall/actions/start"),
        ).map { it.status.value }
        readOnly(false)
        assertTrue(answers.all { it >= 400 }, "$answers")
        assertEquals(before, disk())
        assertEquals(launch, paths.launchFile(hall).takeIf { it.exists() }?.readText())
        assertEquals("STOPPED", live(hall) { true }.state)
        // And everything works again once there is room.
        assertEquals("200 ", owner.send("PUT", "/servers/$hall/mods/$boats/enabled", """{"enabled":false}""").code())
    }

    @Test
    fun `shows what a mod brings, and installs exactly that`() = panel.test {
        val owner = ready()
        val before = disk()
        val plan = owner.plan("https://thunderstore.io/c/valheim/p/A/Boats/")
        assertEquals(listOf("Lib 1.5.0", "Boats 2.0.0"), plan.list("steps").map { "${it.text("name")} ${it.text("version")}" })
        val old = owner.plan("A-Boats-1.0.0")
        assertEquals(before, disk(), "a plan changes nothing")
        assertEquals("409 PLAN_EXPIRED", owner.install(plan).code(), "the newer check replaced it")
        val boats = old.list("steps").last()
        assertEquals(listOf("plugins/Boats.dll", "plugins/lang/en.json", "config/boats.cfg"), boats.texts("files"))
        assertEquals(listOf("BepInEx/core/x.dll"), boats.texts("skipped"))
        assertEquals("BOTH", boats.text("label"))
        assertEquals("Boats", old.list("steps").first().text("neededBy"))
        assertEquals("409 PLAN_CHANGED", owner.send("POST", "/servers/$hall/mods/install", """{"planId":"${old.text("id")}","hash":"other"}""").code())

        val mods = owner.install(old).json()
        assertEquals(listOf("Boats 1.0.0 on", "Lib 1.5.0 on"), mods.shown())
        assertEquals(listOf("Boats"), mods.mod("Lib").texts("neededBy"))
        assertEquals(emptyList<String>(), mods.mod("Boats").texts("problems") + mods.texts("untracked"))
        assertEquals("MZ one", plugins.resolve("A-Boats/Boats.dll").readText())
        assertEquals("MZ A-Lib-1.5.0", plugins.resolve("A-Lib/Lib.dll").readText())
        assertEquals("[A]\n", root.resolve("game/BepInEx/config/boats.cfg").readText())
        assertFalse(root.resolve(Swap.WORK).exists())
        assertEquals(0, Files.list(paths.staging).use { it.count() }, "nothing stays behind")
        assertTrue(audit().any { "mods.install OK Owner A-Boats-1.0.0" in it })
        assertEquals("409 PLAN_EXPIRED", owner.install(old).code())
    }

    @Test
    fun `an update keeps settings and what others put there, and a removal too`() = panel.test {
        val owner = ready()
        owner.add("A-Boats-1.0.0")
        root.resolve("game/BepInEx/config/boats.cfg").writeText("mine")
        plugins.resolve("A-Boats/lang/en.json").writeText("changed")
        plugins.resolve("A-Boats/extra.txt").writeText("added")
        val checked = owner.send("POST", "/servers/$hall/mods/reconcile").json()
        assertEquals("1", checked.mod("Boats").text("changedFiles"))
        assertEquals(listOf("2.0.0", "1.5.0"), owner.send("GET", "/servers/$hall/mods/newest").json().at("versions")!!.let { listOf(it.text("A-Boats"), it.text("A-Lib")) })
        val plan = owner.plan("A-Boats")
        assertEquals(listOf("UPDATE 1.0.0 2.0.0"), plan.list("steps").map { "${it.text("kind")} ${it.text("from")} ${it.text("version")}" })
        val mods = owner.install(plan).json()
        assertTrue(mods.text("note").startsWith("2 files that did not come with the mod"))
        assertEquals("MZ two", plugins.resolve("A-Boats/Boats.dll").readText())
        assertFalse(plugins.resolve("A-Boats/lang").exists())
        assertTrue(root.resolve("game/BepInEx/patchers/A-Boats/Early.dll").exists())
        assertEquals("changed", root.resolve("mods-disabled/kept.files/A-Boats/plugins/lang/en.json").readText())
        assertEquals("added", root.resolve("mods-disabled/kept.files/A-Boats/plugins/extra.txt").readText())
        assertEquals("mine" to "[C]\n", root.resolve("game/BepInEx/config/boats.cfg").readText() to root.resolve("game/BepInEx/config/new.cfg").readText())

        val id = mods.mod("Boats").text("id")
        assertEquals(listOf("Lib 1.5.0 on"), owner.send("DELETE", "/servers/$hall/mods/$id").json().shown())
        assertFalse(plugins.resolve("A-Boats").exists() || root.resolve("game/BepInEx/patchers/A-Boats").exists())
        assertTrue(root.resolve("game/BepInEx/config/boats.cfg").exists())
        val again = owner.add("A-Boats-2.0.0").mod("Boats").text("id")
        owner.send("DELETE", "/servers/$hall/mods/$again?configs=true")
        assertFalse(root.resolve("game/BepInEx/config/boats.cfg").exists() || root.resolve("game/BepInEx/config/new.cfg").exists())
        assertEquals("404 NOT_FOUND", owner.send("DELETE", "/servers/$hall/mods/$again").code())
    }

    @Test
    fun `switching off takes a mod away from the game, and an update leaves it off`() = panel.test {
        val owner = ready()
        val mods = owner.add("A-Boats-1.0.0")
        suspend fun switch(name: String, on: Boolean) = owner.send("PUT", "/servers/$hall/mods/${mods.mod(name).text("id")}/enabled", """{"enabled":$on}""").json()
        val off = switch("Lib", false)
        assertFalse(plugins.resolve("A-Lib").exists())
        assertTrue(root.resolve("mods-disabled/A-Lib/plugins/Lib.dll").exists())
        assertEquals(listOf("Needs Lib, which is off."), off.mod("Boats").texts("problems"))
        assertEquals(listOf("ENABLE Lib", "UPDATE Boats"), owner.plan("A-Boats").list("steps").map { "${it.text("kind")} ${it.text("name")}" })
        switch("Boats", false)
        assertEquals(listOf("Boats 2.0.0 off", "Lib 1.5.0 off"), owner.install(owner.plan("A-Boats"), ""","dependencies":false""").json().shown())
        assertFalse(plugins.resolve("A-Boats").exists())
        assertTrue(root.resolve("mods-disabled/A-Boats/patchers/Early.dll").exists())
        assertEquals(listOf("Boats 2.0.0 on", "Lib 1.5.0 on"), switch("Boats", true).let { switch("Lib", true) }.shown())
        assertTrue(root.resolve("game/BepInEx/patchers/A-Boats/Early.dll").exists())
    }

    @Test
    fun `when the disk fails at any point, the old version is as it was`() = panel.test {
        val owner = ready()
        val mods = owner.add("A-Boats-1.0.0")
        plugins.resolve("A-Boats/extra.txt").writeText("added")
        val before = disk()
        suspend fun failing(what: String, act: suspend () -> String) {
            var step = 0
            while (true) {
                movesLeft = step
                val answer = act()
                movesLeft = Int.MAX_VALUE
                if (answer == "200 ") break
                assertEquals("500 MODS_FAILED", answer, what)
                assertEquals(before, disk(), "$what, step $step")
                assertEquals(listOf("Boats 1.0.0 on", "Lib 1.5.0 on"), owner.mods().shown())
                step++
            }
            assertTrue(step >= 1, what)
        }
        val id = mods.mod("Boats").text("id")
        failing("off") { owner.send("PUT", "/servers/$hall/mods/$id/enabled", """{"enabled":false}""").code() }
        owner.send("PUT", "/servers/$hall/mods/$id/enabled", """{"enabled":true}""")
        failing("update") { owner.install(owner.plan("A-Boats")).code() }
        assertEquals("MZ two", plugins.resolve("A-Boats/Boats.dll").readText())
        assertTrue(audit().any { "mods.install FAILED Owner" in it })
    }

    @Test
    fun `when the panel dies at any point, the next one takes the half change back`() {
        var before: Map<String, String> = emptyMap()
        panel.test { ready().add("A-Boats-1.0.0"); before = disk() }
        for (step in 0..3) {
            panel.test {
                val owner = signedIn("Owner")
                val plan = owner.plan("A-Boats")
                dies = true
                movesLeft = step
                val answer = runCatching { owner.install(plan).status.value }.getOrDefault(500)
                assertEquals(500, answer)
                movesLeft = Int.MAX_VALUE
                dies = false
                assertTrue(db.query { Operations.selectAll().any { it[Operations.finishedAt] == null } }, "step $step was never reached")
            }
            panel.stopPanel()
            panel.test {
                live(hall) { it.operation?.kind != "MODS" }
                assertEquals(before, disk(), "step $step")
                val owner = signedIn("Owner")
                assertEquals(listOf("Boats 1.0.0 on", "Lib 1.5.0 on"), owner.mods().shown())
                assertTrue("nothing was changed" in consoleText(hall))
            }
            panel.stopPanel()
        }
    }

    @Test
    fun `a pack update that fails leaves the old pack working`() = panel.test {
        val owner = ready()
        val before = disk()
        packages.version = "5.4.2400"
        packages.files = FakePackages.pack() + ("BepInExPack_Valheim/BepInEx/core/New.dll" to "new")
        for (step in 0..6) {
            movesLeft = step
            owner.send("POST", "/servers/$hall/install", """{"mode":"pack"}""")
            assertEquals("FAILED", finished(hall).state)
            movesLeft = Int.MAX_VALUE
            assertEquals(before, disk(), "step $step")
            assertEquals("5.4.2360", owner.mods().at("pack")!!.text("version"))
        }
        owner.send("POST", "/servers/$hall/install", """{"mode":"pack"}""")
        assertEquals("SUCCEEDED", finished(hall).state)
        assertEquals("5.4.2400", owner.mods().at("pack")!!.text("version"))
        assertTrue(root.resolve("game/BepInEx/core/New.dll").exists())
    }

    @Test
    fun `an uploaded zip goes the same way`() = panel.test {
        val owner = ready()
        fun zip(vararg files: Pair<String, String>) = dir.resolve("up.zip").also { FakePackages.zip(it, files.map { (name, text) -> ZipArchiveEntry(name) to text.encodeToByteArray() }) }.readBytes()
        suspend fun upload(name: String, bytes: ByteArray) = owner.send("POST", "/servers/$hall/mods/plan/upload?name=$name", bytes)
        packages.problem = "Thunderstore could not be reached."
        val plain = upload("My%20Mod%20(1).zip", zip("My.dll" to "MZ")).json()
        assertTrue(plain.texts("warnings").single().startsWith("This file does not say which version"))
        assertEquals(listOf("My_Mod null on"), owner.install(plain).json().shown())
        assertTrue(plugins.resolve("My_Mod/My.dll").exists())
        packages.problem = null
        assertEquals("my_first_mod", upload("my-first-mod.zip", zip("My.dll" to "MZ")).json().list("steps").single().text("key"), "not a mod by my-first")
        val named = upload("B-Thing-1.0.0.zip", zip("Thing.dll" to "MZ", "manifest.json" to """{"name":"Thing","version_number":"1.0.0","dependencies":["A-Lib-1.0.0"]}""")).json()
        assertEquals(listOf("A-Lib 1.0.0", "B-Thing 1.0.0"), named.list("steps").map { "${it.text("key")} ${it.text("version")}" })
        assertEquals("UPLOAD", owner.install(named).json().mod("Thing").text("source"))

        assertEquals("400 BAD_MOD", upload("x.zip", zip("../../evil.dll" to "MZ")).code())
        assertEquals("400 BAD_MOD", upload("x.zip", "no zip".encodeToByteArray()).code())
        assertEquals("400 BAD_MOD", upload("x.zip", zip("README.md" to "hi")).code())
        assertEquals("400 BAD_MOD", upload("denikson-BepInExPack_Valheim-5.4.1.zip", zip("a.dll" to "MZ")).code())
        assertEquals("400 BAD_MOD", upload("x.zip", zip(*FakePackages.pack().toList().toTypedArray())).code())
        assertEquals(0, Files.list(paths.staging).use { it.count() })
    }

    @Test
    fun `a mod from Hexium stays with Hexium, and what it needs may come from either`() = panel.test {
        val owner = ready()
        hexium.offer("J-C-Harvest-1.0.0", "J-C-Tools-1.0.0", "A-Lib-1.5.0", "denikson-BepInExPack_Valheim-5.4.2300", categories = listOf("Client & Server"))
        hexium.offer("J-C-Tools-1.0.0")
        val plan = owner.plan("https://valheim.hexium.gg/mods/J-C/Harvest")
        assertEquals(setOf("J-C-Harvest HEXIUM", "J-C-Tools HEXIUM", "A-Lib THUNDERSTORE"), plan.list("steps").map { "${it.text("key")} ${it.text("source")}" }.toSet())
        assertEquals(listOf("Lib comes from Thunderstore, because Hexium does not have the version that is needed."), plan.texts("warnings"))
        val mods = owner.install(plan).json()
        assertEquals("HEXIUM" to "BOTH", mods.mod("Harvest").text("source") to mods.mod("Harvest").text("label"))
        assertTrue(plugins.resolve("J-C-Harvest/Harvest.dll").exists())

        // The same name on the other site may be somebody else's mod.
        packages.offer("J-C-Harvest-9.0.0", files = mapOf("Harvest.dll" to "MZ other"))
        hexium.offer("J-C-Harvest-1.1.0")
        assertEquals("1.1.0", owner.send("GET", "/servers/$hall/mods/newest").json().at("versions")!!.text("J-C-Harvest"))
        assertEquals(listOf("1.1.0 HEXIUM"), owner.plan("J-C-Harvest").list("steps").map { "${it.text("version")} ${it.text("source")}" })
        val other = owner.plan("https://thunderstore.io/c/valheim/p/J-C/Harvest/")
        assertTrue(other.texts("warnings").single().startsWith("The Harvest on this server came from Hexium. This replaces it with the one from Thunderstore."))
        assertEquals("THUNDERSTORE", owner.install(other).json().mod("Harvest").text("source"))
    }

    @Test
    fun `a site that is down is not replaced by the other one`() = panel.test {
        val owner = ready()
        suspend fun answer(mod: String) = owner.send("POST", "/servers/$hall/mods/plan", """{"package":"$mod"}""").code()
        hexium.offer("A-Boats-3.0.0")
        hexium.offer("H-Only-1.0.0")
        // A link means that site and no other. A name is looked for on both.
        assertEquals("400 BAD_MOD", answer("https://valheim.hexium.gg/mods/A/Lib"))
        assertEquals("400 BAD_MOD", answer("https://thunderstore.io/c/valheim/p/H/Only/"))
        assertEquals("HEXIUM", owner.plan("H-Only").list("steps").single().text("source"))
        owner.add("H-Only")
        owner.add("A-Lib-1.0.0")
        packages.problem = "Thunderstore could not be reached."
        assertEquals("400 BAD_MOD", answer("A-Boats"))
        val newest = owner.send("GET", "/servers/$hall/mods/newest").json()
        assertEquals("1.0.0" to "Thunderstore could not be reached.", newest.at("versions")!!.text("H-Only") to newest.text("problem"))
    }

    @Test
    fun `explains what cannot be had`() = panel.test {
        val owner = ready()
        packages.offer("A-Lost-1.0.0", "A-Gone-3.0.0", deprecated = true, categories = listOf("Client-side"))
        suspend fun answer(mod: String) = owner.send("POST", "/servers/$hall/mods/plan", """{"package":"$mod"}""").code()
        assertEquals("400 INVALID_INPUT", answer("nonsense"))
        assertEquals("400 INVALID_INPUT", answer("denikson-BepInExPack_Valheim"))
        assertEquals("400 BAD_MOD", answer("A-Nobody"))
        val warnings = owner.plan("A-Lost").texts("warnings")
        assertEquals(3, warnings.size, "$warnings")
        assertTrue("could not be found" in warnings[0] && "deprecated" in warnings[1] && "players' own games" in warnings[2])
        assertEquals(listOf("Needs Gone, which is not installed."), owner.add("A-Lost").mod("Lost").texts("problems"))
        packages.problem = "Thunderstore could not be reached."
        assertEquals("400 BAD_MOD", answer("A-Boats"))
        assertEquals("Thunderstore could not be reached.", owner.send("GET", "/servers/$hall/mods/newest").json().text("problem"))
        assertEquals(listOf("Lost 1.0.0 on"), owner.mods().shown())
    }

    @Test
    fun `sees what others did on the disk, and deletes none of it`() = panel.test {
        val owner = ready()
        owner.add("A-Boats-1.0.0")
        plugins.resolve("Loose.dll").writeText("MZ")
        plugins.resolve("Manual").createDirectories().resolve("m.dll").writeText("MZ")
        root.resolve("mods-disabled/A-Lib").createDirectories()
        Files.move(plugins.resolve("A-Lib"), root.resolve("mods-disabled/A-Lib/plugins"))
        val seen = owner.mods()
        assertEquals(listOf("plugins/Loose.dll", "plugins/Manual"), seen.texts("untracked").sorted())
        assertEquals(listOf("Boats 1.0.0 on", "Lib 1.5.0 off"), seen.shown())
        dev.catopanel.host.fs.deleteTree(plugins.resolve("A-Boats"))
        assertTrue("files are gone" in owner.mods().mod("Boats").texts("problems").first())
        owner.add("A-Boats-1.0.0")
        assertTrue(plugins.resolve("Loose.dll").exists() && plugins.resolve("Manual/m.dll").exists())
        plugins.resolve("A-Other").createDirectories().resolve("mine.dll").writeText("MZ mine")
        packages.offer("A-Other-1.0.0")
        owner.add("A-Other")
        assertEquals("MZ mine", root.resolve("mods-disabled/kept.files/A-Other/plugins/mine.dll").readText())
    }

    @Test
    fun `a running server needs a restart, and without mods nothing of BepInEx is left in its start`() = panel.test {
        val owner = ready()
        owner.add("A-Boats-1.0.0")
        val draft = owner.send("GET", "/servers/$hall/settings").json()
        assertEquals("VANILLA", draft.at("draft")!!.text("runner"))
        owner.send("POST", "/servers/$hall/actions/start")
        live(hall) { it.state == "RUNNING" && it.operation?.finishedAt != null }
        val id = owner.mods().mod("Boats").text("id")
        owner.send("PUT", "/servers/$hall/mods/$id/enabled", """{"enabled":false}""")
        assertTrue(live(hall) { true }.restartRequired)
        val pack = owner.mods().at("pack")!!.text("id")
        assertEquals("409 SERVER_RUNNING", owner.send("DELETE", "/servers/$hall/mods/$pack").code())
        owner.send("POST", "/servers/$hall/actions/stop")
        live(hall) { it.state == "STOPPED" && it.operation?.finishedAt != null }
        assertEquals("200 ", owner.send("DELETE", "/servers/$hall/mods/$pack").code())
        assertFalse(root.resolve("game/start_server_bepinex.sh").exists())
        assertTrue(root.resolve("game/BepInEx/config/BepInEx.cfg").exists() && plugins.resolve("A-Lib/Lib.dll").exists())
        assertEquals(null, live(hall) { true }.packVersion)
        assertFalse(LaunchFile.decode(paths.launchFile(hall).readBytes())!!.env.keys.any { "DOORSTOP" in it || it == "LD_PRELOAD" })
    }

    @Test
    fun `a label can be corrected, with a reason`() = panel.test {
        val owner = ready()
        val id = owner.add("A-Boats-1.0.0").mod("Boats").text("id")
        suspend fun label(body: String) = owner.send("PUT", "/servers/$hall/mods/$id/label", body)
        val changed = label("""{"label":"SERVER","note":"Tried it"}""").json().mod("Boats")
        assertEquals(listOf("SERVER", "SERVER", "Tried it"), listOf("label", "labelOverride", "labelNote").map(changed::text))
        val back = label("{}").json().mod("Boats")
        assertEquals("BOTH" to null, back.text("label") to back.at("labelNote"))
        assertEquals("400 INVALID_INPUT", label("""{"label":"SERVER","note":"${"x".repeat(201)}"}""").code())
    }

    @Test
    fun `only who may manage mods can plan or change, and nobody takes another's plan`() = panel.test {
        val owner = ready()
        user("Viewer", servers = mapOf(hall to RolePreset.VIEWER.scopes + Scope.SERVER_MODS_VIEW))
        user("Keeper", servers = mapOf(hall to setOf(Scope.SERVER_VIEW, Scope.SERVER_FILES_VIEW, Scope.SERVER_FILES_EDIT, Scope.SERVER_SETTINGS_EDIT, Scope.SERVER_INSTALL)))
        user("Modder", servers = mapOf(hall to setOf(Scope.SERVER_VIEW, Scope.SERVER_MODS_VIEW, Scope.SERVER_MODS_MANAGE)))
        val plan = owner.plan("A-Boats")
        val viewer = signedIn("Viewer")
        assertEquals("200 ", viewer.send("GET", "/servers/$hall/mods").code())
        assertEquals("403 FORBIDDEN", viewer.send("POST", "/servers/$hall/mods/plan", """{"package":"A-Boats"}""").code())
        assertEquals("403 FORBIDDEN", signedIn("Keeper").send("GET", "/servers/$hall/mods").code())
        assertEquals("409 PLAN_EXPIRED", signedIn("Modder").install(plan).code())
        now += 16 * 60_000
        assertEquals("409 PLAN_EXPIRED", signedIn("Owner").install(plan).code())
    }
}
