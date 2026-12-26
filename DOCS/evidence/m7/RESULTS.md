# M7 results

Measured on 2026-12-26 on Windows and on `cato-test` (Ubuntu 24.04, WSL2). Nothing ran on `cato-host`.

| Gate | Result | Proof |
|---|---|---|
| Real game with a real mod | Valheim 1.0.32, BepInEx pack 5.4.2360, Jotunn 2.30.3, all installed by the panel. The log shows `Loading [Jotunn 2.30.3]` and `Chainloader startup complete` | `SystemTest` with `CATO_LIVE_TESTS=1` |
| Mod turned off | The next start loads BepInEx without Jotunn | Same test |
| Back to no mods | No line of BepInEx in the log. The process has no `DOORSTOP_*` and no `LD_PRELOAD`; `LD_LIBRARY_PATH` is `./linux64`, the game's own. Removing the pack then works | Same test, from `/proc/<pid>/environ` |
| Disk fails | At every single rename of turning off, updating and a pack update up to its seventh rename: all files and records as before | `ModTest` |
| Panel dies | At each of the first four renames of an update: the next panel takes it back and says so | `ModTest` |
| Exactly what was shown | Refused: another hash, an old plan, someone else's plan, a plan made before other mods changed | `ModTest` |
| Bad archives | Paths that lead outside, damaged files, archives without a mod and BepInEx itself are refused, and nothing stays in staging | `ModTest`, `PackageTest`, `ArchiveCheckTest` |
| Thunderstore | Recorded answers; live: Jotunn, an older version and a name that does not exist | `PackageTest` |
| Screens | Install, review, update, off, label, check, remove, refused file, read-only; desktop and 360 px | `mods.spec.ts` |

## Found on the way

- The M6 test in which a mod swaps folders for links was weaker than it claimed: its attacking thread died within moments, because the panel made the folder again. It now keeps going for the whole 3 seconds. `SafeRoot` needed no change and passed 12 of 12 runs.
- The system tests asked the panel up to 300 times a minute, which is its limit. They now ask less often.

## Limits of these tests

- One real mod was run. The layouts of eleven others were taken from their real archives as file lists, but those mods were not run.
- No player joined a server with mods that players need as well.
- A power cut in the middle of a change was not tested, only a failing disk and a dying panel.
