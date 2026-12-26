# M8 results

Measured on 2026-12-26 on Windows, on `cato-test`, and on a fresh Ubuntu 24.04.5 (WSL2, systemd 255) that had never seen CatoPanel. Nothing ran on `cato-host`.

## Following the guide on a clean machine

| Step | Result |
|---|---|
| Install, account, Caddy | 44 s. Second run of the installer: "Nothing. Everything is as it should be." |
| Create a server in the browser, over HTTPS | Valheim 1.0.32 and the newest BepInEx installed, started, world made, *Running*. The machine was switched off in the middle of the download by accident; after it was back, the install went on by itself |
| Joinable | The game answers Steam's server query on its query port. No player joined |
| Invite a sub-admin | Link made, account created in a second browser as Operator |
| Reboot | The panel and the game came back by themselves; the game answered within about 48 s |
| Upgrade 0.1.0 to 0.1.1 while the game runs | 4 s. Same game process; 136 server queries, none missed. The database was copied before it was changed |
| Old version on the newer database | Refused, exit 78 |
| Rollback | Old program and old database back. Same game process; 102 queries, none missed |
| Remove | Program gone; worlds, accounts and settings kept |
| `ss -ltnp` | 8420 on loopback only |
| `systemd-analyze security` | Panel 3.5 (OK), game server 4.8 (OK) |

Version 0.1.1 was a test build whose only difference was one harmless migration. It is not in the repository.

## Load

`SystemTest` on `cato-test`: a pretend game wrote 102,000 lines a minute for ten minutes, with ten viewers, one of them reading very slowly.

| Measure | Result |
|---|---|
| Lines received | Nine viewers each got the same 1,022,161 lines, in order, none missing. The slow one skipped ahead and held nobody up |
| Panel memory | 326 to 350 MB, level from start to end |
| Panel processor | 5% of one core |
| Slowest of 20 answers during the load | 62 ms |

Ordinary use needs about 200 MB.

## All checks

| Check | Result |
|---|---|
| `gradlew check` on Windows | Passed |
| Linux gates with `CATO_LIVE_TESTS=1` | 17 of 17 system tests, including real Valheim 1.0.32 with pack 5.4.2360 and Jotunn 2.30.3 |
| `test-cato-launch.sh` | 106 passed |
| Browser tests | 78 passed; 69 on the built files with the real security headers |

## Accessibility and small screens

`everywhere.spec.ts` opens every page and the two most used dialogs, on desktop and at 360 px. It checks with axe (WCAG 2.2 AA), that nothing scrolls sideways, and on the phone that everything to tap is at least 44 px high. One fault was found and fixed: the handle that resizes the console did not tell its position.

A program finds only a part of all accessibility problems. No screen reader was used.

## Failure table

Every row of plan section 13 has a test that passes, or a measurement here.

| Failure | Proof |
|---|---|
| Panel crashes while servers run | `SystemTest`: killing the panel leaves the server alone |
| Child process outlives the server | `SystemTest`: a clean stop saves, and also ends processes the game left behind |
| Server ignores SIGINT | `SystemTest`: a server that ignores the stop is killed in the end |
| Crash loop | `SystemTest`: a crash loop ends, and a start by hand gives it a new chance |
| Stop pressed during backoff | `SystemTest`: a stop while it waits to start again keeps it down |
| Host reboot | Real reboot, above; `SystemTest` for the stopped servers |
| Two admins act at once | `LifecycleTest`: of two people who act at once, one is refused |
| Port taken by another process | `LifecycleTest`: says why a start did not work |
| Preset placed after modifiers | `core/launch`: rules go reset, preset, modifiers, keys |
| Quotes, `$()`, newlines in names | `SystemTest`: the process runs with exactly what was applied; `core/launch` for refused text |
| Preview goes stale before apply | `SettingsTest`: a preview goes stale when anything it showed has changed |
| Server crashes after apply | `SystemTest`: same test as for quotes |
| Launch file missing or damaged | `test-cato-launch.sh`; `LifecycleTest`: says why a start did not work |
| SteamCMD interrupted, disk full or lock held | `SystemTest`: an install that was cut off; `LifecycleTest`: a full disk; `SteamCmdTest`: the failures seen in M0 |
| SteamCMD exits 0 with partial files | `SteamCmdTest`: an exit code of 0 is not enough |
| Game update breaks BepInEx | Warning: `ModTest`. Running without mods: `SystemTest` on the real game. No update that really breaks it was at hand |
| Pack changes its Doorstop variables | `ArchiveCheckTest`: knows the pack's start script and refuses a changed one |
| Crash or full disk during a config write | `HostTest`: a write that is cut off leaves the old or the new file |
| Game edits a list while an admin does | `FilesTest`; `players.spec.ts`: next to someone else |
| Malformed `.cfg` | `CfgFileTest`: any text comes back as it was |
| First permitted-list entry | `players.spec.ts`, `FilesTest` |
| Zip-slip, symlink entry, zip bomb | `ArchiveCheckTest`, `ModTest`, `FilesTest` |
| Mod swaps a directory for a symlink | `SystemTest`: a mod that swaps folders for links mid-write |
| No mod rights, but uploads or renames a `.dll` | `FilesTest`, `SftpTest` |
| SFTP drops in the middle; account password over SFTP; access removed; guessing | `SftpTest`, one test each |
| World files changed while the server runs | `FilesTest`: worlds are left alone while the server runs |
| Crash halfway through a mod install | `ModTest`: when the panel dies at any point |
| Thunderstore down or malformed, also while a server is created | `PackageTest`, `LifecycleTest`: without the pack the game is kept |
| Sub-admin grants themselves more | `InviteTest`: a manager cannot reach past their own rights |
| Password stolen; code replayed or guessed; phone lost | `TwoFactorTest`, `SignInTest`, `access.spec.ts` |
| Access revoked with console open | `StreamTest`: closes within five seconds |
| Crossplay library missing | `ServerLogTest`; real log in M0 |
| Start during an update, update during play | `SystemTest`: no start during an install |
| Unknown world key or value | `core/launch`: refused with the closest real one |
| Split UTF-8, partial line, colours | `LogFileTest`, `lines.test.ts` |
| HTML or script in a player name | `lines.test.ts`, `server.spec.ts` |
| Console reopened or reconnected | `StreamTest`; load above |
| Log flood or slow browser | `StreamTest`; load above, with one very slow viewer |
| Database locked or full | `ModTest`: when the database cannot be written, no file changes. **New in M8** |

## Found on the way

- The limit of 10 mod plans a minute was in the plan but had never been built. It is now, with a test.
- `doctor` asked the public address for `/readyz`, which only answers on the machine itself, and so reported a fault that was not there.
- An ordinary stop of the panel was logged by systemd as a failure.
- The start scripts for Windows did not work: the list of libraries was longer than Windows allows in a line.

## Limits of these tests

- Claude Code followed the guide, with a script in the browser. A person has not done it yet.
- The name `panel.test` had a certificate from Caddy's own authority. Getting a public certificate was not tested, nor the nginx example, nor a real firewall or router.
- The guide's steps for uploading an existing world were not tried.
- After the runs on Linux, the minimum password length and the Windows start scripts were changed. The Windows, browser and clean-machine checks ran after that; the Linux gates did not.
- Only Ubuntu 24.04 was tried, not Debian 13.
- Only Chromium was used, not Firefox, Safari or a real phone.
