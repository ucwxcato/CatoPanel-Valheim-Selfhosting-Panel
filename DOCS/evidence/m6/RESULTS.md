# M6 results

Measured on 2026-12-26 on Windows and on `cato-test` (Ubuntu 24.04, WSL2), with the pretend game. Nothing ran on `cato-host`.

| Gate | Result | Proof |
|---|---|---|
| Untouched files stay as they were | Lists and configs come back byte for byte, also for thousands of random texts. Tried with the config of the real BepInEx pack, which mixes line endings and repeats key names. Changing one value changes one line | `PlayerListTest`, `CfgFileTest`, `configs.spec.ts` |
| Nothing outside a server's folder | Links, `..`, special files and hard links are refused. A folder swapped for a link again and again during writes never led outside | `HostTest` on Linux |
| The same with the real daemon | Links to the system's and the panel's own files, made by the game's user, lead nowhere. The game can write to files the panel saved | `SystemTest` |
| Killed in the middle of a write | The old or the new file, never a part | `HostTest` with a killed process, on Linux |
| Who may change what | Every area, permission and operation in one table, for the browser now and SFTP later | `FilePolicyTest` |
| Code without the right to manage mods | Twelve ways tried, among them renaming, moving, swapping folders and archives. All refused; the direct ones are checked to be in the activity log | `FilesTest` |
| Two people, or a person and the game | `409`, then both changes side by side; what is overwritten stays in the history | `FilesTest`, `players.spec.ts`, `configs.spec.ts` |
| Screens | Players, config form, editor, file browser with upload, drop, zip and unpack, read-only; desktop and 360 px; also on the built files with the real security headers | `frontend/e2e` |

## Found on the way

- Since M4: reloading a page twice within 15 seconds left it without live data. Each page has three streams, one person could have six, and the panel only noticed later that the old page was gone. One stream too many now ends the oldest. `server.spec.ts` has a test that fails without the fix.
- A server is shown as stopped shortly before the stop has finished. A file page that asked in between kept saying "Stop the server first". It now asks again when the action has finished. This showed up in one of several full runs, and three full runs after the fix were clean; there is no test that forces the moment.
- Ctrl+S right after a key could save nothing, because the page had not taken in the last change yet.

## Limits of these tests

- The real game was not tried with files from the panel in M6. That it picks up list changes was seen with a player in M0.
- Two visible windows on one server use all six connections a browser allows without HTTP/2. Behind the HTTPS proxy this does not matter.
- Not tested: a real phone, a screen reader, Firefox or Safari, files near the 2 GB limit.
