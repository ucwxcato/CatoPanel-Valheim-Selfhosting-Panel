package dev.catopanel.core.mods

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModsTest {
    private fun ref(text: String) = checkNotNull(ModRef.parse(text)) { text }

    @Test
    fun `reads names and addresses, and nothing else`() {
        val plain = ModRef("ValheimModding", "Jotunn")
        for (text in listOf("ValheimModding-Jotunn", " ValheimModding-Jotunn ", "https://thunderstore.io/c/valheim/p/ValheimModding/Jotunn/", "https://valheim.thunderstore.io/package/ValheimModding/Jotunn", "https://thunderstore.io/c/valheim/p/ValheimModding/Jotunn/versions/?x=1#y")) assertEquals(plain, ref(text), text)
        val exact = plain.copy(version = ModVersion(2, 20, 0))
        for (text in listOf("ValheimModding-Jotunn-2.20.0", "https://thunderstore.io/package/ValheimModding/Jotunn/2.20.0/", "https://thunderstore.io/package/download/ValheimModding/Jotunn/2.20.0/", "https://thunderstore.io/c/valheim/p/ValheimModding/Jotunn/v/2.20.0/")) assertEquals(exact, ref(text), text)
        for (text in listOf("", "Jotunn", "a-b-c", "a-b-1.0", "a-b-1.0.0-x", "../a-b", "a/b-c", "https://evil.example/package/a/b/", "https://thunderstore.io.evil.example/package/a/b/", "file:///package/a/b", "https://thunderstore.io/package/a", "https://thunderstore.io/package/../x/", "a-b-99999999999.0.0")) assertNull(ModRef.parse(text), text)
        assertTrue(ModVersion(1, 10, 0) > ModVersion(1, 9, 9))
    }

    /** Taken from real packages, 2026-12-26. */
    @Test
    fun `finds the place of every file, however the author packed it`() {
        fun layout(vararg files: String) = modLayout(files.toSet())
        val about = arrayOf("manifest.json", "README.md", "icon.png", "CHANGELOG.md")
        assertEquals(listOf("plugins/Jotunn.dll", "plugins/Jotunn.xml"), layout(*about, "plugins/Jotunn.dll", "plugins/Jotunn.xml").targets.values.toList())
        // Seasons: its translations lie beside its DLL.
        val seasons = layout(*about, "Recoloring settings.md", "Seasons.dll", "Seasons.English.json")
        assertEquals(listOf("plugins/Seasons.dll", "plugins/Seasons.English.json"), seasons.targets.values.toList())
        assertEquals(emptyList<String>(), seasons.skipped)
        assertEquals(
            mapOf("BetterArchery/plugins/BetterArchery.dll" to "plugins/BetterArchery.dll", "BetterArchery/plugins/SFX/exhale/1.wav" to "plugins/SFX/exhale/1.wav"),
            layout("manifest.json", "BetterArchery/plugins/BetterArchery.dll", "BetterArchery/plugins/SFX/exhale/1.wav").targets,
        )
        assertEquals(listOf("config/HookGenPatcher.cfg", "patchers/BepInEx.MonoMod.HookGenPatcher/MonoMod.dll"), layout("config/HookGenPatcher.cfg", "patchers/BepInEx.MonoMod.HookGenPatcher/MonoMod.dll").targets.values.toList())
        assertEquals(listOf("plugins/Warfare.dll", "config/TherzieTranslations/Warfare/a.yml"), layout("Warfare.dll", "config/TherzieTranslations/Warfare/a.yml").targets.values.toList())
        assertEquals(listOf("plugins/a/b.dll", "config/c.cfg"), layout("BepInEx/plugins/a/b.dll", "BepInEx/config/c.cfg").targets.values.toList())
        assertEquals(listOf("plugins/a.dll", "plugins/data/b.txt"), layout("Mod/a.dll", "Mod/data/b.txt").targets.values.toList())
        assertEquals(listOf("BepInEx/core/evil.dll", "core/x.dll"), layout("BepInEx/core/evil.dll", "core/x.dll", "a.dll").skipped)
        // Two files for one place: the first stays, the other is named.
        assertEquals(listOf("x/plugins/A.dll"), layout("plugins/a.dll", "x/plugins/A.dll").skipped)
    }

    @Test
    fun `labels come from the author's categories`() {
        assertEquals(listOf(ClientLabel.SERVER, ClientLabel.CLIENT, ClientLabel.BOTH, ClientLabel.UNKNOWN), listOf(listOf("Server-side"), listOf("Mods", "Client-side"), listOf("Server-side", "Client-side"), listOf("Libraries")).map(ClientLabel::of))
    }

    private val store = mapOf(
        "A-Top-1.0.0" to listOf("A-Lib-1.2.0", "A-Mid-1.0.0", "denikson-BepInExPack_Valheim-5.4.2300"),
        "A-Mid-1.0.0" to listOf("A-Lib-1.5.0"),
        "A-Lib-1.2.0" to emptyList(), "A-Lib-1.5.0" to emptyList(),
        "A-Loop-1.0.0" to listOf("A-Pool-1.0.0"), "A-Pool-1.0.0" to listOf("A-Loop-1.0.0"),
        "A-Lost-1.0.0" to listOf("A-Gone-1.0.0"),
    )
    private fun offer(ref: ModRef) = store["$ref"]?.let { OfferedMod(ref, it.map(::ref)) }
    private fun held(vararg mods: HeldMod) = (mods.toList() + HeldMod("denikson-BepInExPack_Valheim", ModVersion(5, 4, 2360), true)).associateBy { it.key }
    private fun mod(ref: String, enabled: Boolean = true, vararg needs: String) = ref(ref).let { HeldMod(it.key, it.version, enabled, needs.map(::ref)) }
    private fun plan(ref: String, held: Map<String, HeldMod> = held()) = resolveMods(checkNotNull(offer(ref(ref))), held, ::offer).let { it.steps.map { step -> "${step.kind} ${step.ref}" } to it.problems }

    @Test
    fun `takes what is needed, once, in the highest version asked for`() {
        assertEquals(listOf("INSTALL A-Mid-1.0.0", "INSTALL A-Lib-1.5.0", "INSTALL A-Top-1.0.0") to emptyList<String>(), plan("A-Top-1.0.0"))
        assertEquals(listOf("INSTALL A-Pool-1.0.0", "INSTALL A-Loop-1.0.0"), plan("A-Loop-1.0.0").first)
        assertEquals(listOf("INSTALL A-Lost-1.0.0") to listOf("Lost needs Gone 1.0.0, which could not be found on Thunderstore."), plan("A-Lost-1.0.0"))
    }

    @Test
    fun `leaves alone what is there and good enough`() {
        assertEquals(listOf("INSTALL A-Mid-1.0.0"), plan("A-Mid-1.0.0", held(mod("A-Lib-2.0.0"))).first)
        assertEquals(listOf("UPDATE A-Lib-1.5.0", "INSTALL A-Mid-1.0.0"), plan("A-Mid-1.0.0", held(mod("A-Lib-1.4.9"))).first)
        assertEquals(listOf("ENABLE A-Lib-1.5.0", "INSTALL A-Mid-1.0.0"), plan("A-Mid-1.0.0", held(mod("A-Lib-1.5.0", false))).first)
        // What a mod already there needs, and has lost.
        assertEquals(listOf("INSTALL A-Lib-1.5.0", "ENABLE A-Mid-1.0.0", "INSTALL A-Top-1.0.0").toSet(), plan("A-Top-1.0.0", held(mod("A-Mid-1.0.0", false, "A-Lib-1.5.0"))).first.toSet())
    }

    @Test
    fun `BepInEx is never installed as a mod`() {
        assertEquals(listOf("BepInEx is not installed on this server, so no mod is loaded."), plan("A-Top-1.0.0", emptyMap()).second)
        val old = mapOf("denikson-BepInExPack_Valheim" to HeldMod("denikson-BepInExPack_Valheim", ModVersion(5, 4, 2200), true))
        assertEquals(listOf("Top was made for BepInEx 5.4.2300 or newer, and this server has 5.4.2200. Update BepInEx."), plan("A-Top-1.0.0", old).second)
    }

    @Test
    fun `says what an installed mod lacks`() {
        val mid = mod("A-Mid-1.0.0", true, "A-Lib-1.5.0")
        assertEquals(listOf("Needs Lib, which is not installed."), modProblems(mid, held()))
        assertEquals(listOf("Needs Lib, which is off."), modProblems(mid, held(mod("A-Lib-1.5.0", false))))
        assertEquals(listOf("Needs Lib 1.5.0 or newer. This server has 1.4.0."), modProblems(mid, held(mod("A-Lib-1.4.0"))))
        assertEquals(emptyList<String>(), modProblems(mid, held(mod("A-Lib-1.5.1"))))
        assertEquals(emptyList<String>(), modProblems(mid.copy(enabled = false), held()))
    }
}
