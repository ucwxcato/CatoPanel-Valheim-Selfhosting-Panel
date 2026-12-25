package dev.catopanel.core.launch

import org.junit.jupiter.api.Assertions.fail

internal val INSTALL = InstallFacts("abc123def456", bepInEx = BepInExState.READY)

internal val VANILLA =
    ServerSettings("Cato's Hall", "Midgard", Secret("correct horse 7"), runner = Runner.VANILLA)

internal fun ready(settings: ServerSettings, install: InstallFacts = INSTALL): CompileResult.Ready =
    when (val result = LaunchCompiler.compile(settings, install)) {
        is CompileResult.Ready -> result
        is CompileResult.Invalid -> fail("Refused: ${result.errors}")
    }

internal fun errors(settings: ServerSettings, install: InstallFacts = INSTALL): Map<String, String> =
    when (val result = LaunchCompiler.compile(settings, install)) {
        is CompileResult.Ready -> emptyMap()
        is CompileResult.Invalid -> result.errors.associate { it.field to it.code }
    }

/** Valid values that would do damage if any step passed them through a shell. */
internal val HOSTILE = listOf(
    "single'quote", "double\"quote", "\$(touch pwned)", "`touch pwned`", "\$HOME", "\${IFS}x", "a; rm -rf x", "a && b | c > d",
    "back\\slash\\n", "trailing\\", "* ? [a-z] {a,b}", "~/x", "a  two  spaces", "#comment", "!history", "%s%n%d",
    "E:LD_PRELOAD=evil.so", "A:-setkey", "Z:", "KEY=value", "þórr ᚦᛟᚱ", "日本語サーバ", "👨‍👩‍👧 family", "e\u0301 combining", "שלום عالم",
)
