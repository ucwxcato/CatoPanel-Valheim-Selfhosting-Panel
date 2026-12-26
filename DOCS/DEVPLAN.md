# CatoPanel: Development Plan

> **Status:** M0 is done: results are in [evidence/m0/RESULTS.md](evidence/m0/RESULTS.md). M1 to M8 are built. M8 is measured, except the parts named in [its results](evidence/m8/RESULTS.md). M9 is under way: the panel is installed and public on the real host. The security review, the test with a sub-admin and the final acceptance are open.
>
> **Purpose:** Let an owner and their invited sub-admins run modded or vanilla Valheim dedicated servers on one Linux host, without hand-editing launch commands.
>
> **Authority:** Canonical plan for the whole product. Focused plans may be added under `DOCS/` and must link back here.
>
> **Target:** A dedicated Ubuntu 24.04 server; see [section 12](#production-host). Any Ubuntu 24.04+ or Debian 13+ x86_64 host with systemd 254+ should also work. Facts checked 2026-12-24.

**Contents:** [0 Outcome](#0-outcome) · [1 Decisions](#1-locked-decisions) · [2 Goals/non-goals](#2-goals-and-non-goals) · [3 UX](#3-operational-flow-and-ux) · [4 Architecture](#4-architecture-and-ownership) · [5 Launch compiler](#5-settings-and-launch-compiler) · [6 Lifecycle](#6-process-lifecycle) · [7 Files](#7-lists-configs-and-safe-file-access) · [8 Mods](#8-bepinex-and-mods) · [9 Access](#9-users-and-permissions) · [10 Data](#10-data-model) · [11 API](#11-api-and-event-contracts) · [12 Security](#12-security-and-deployment) · [13 Failures](#13-failure-modes) · [14 Milestones](#14-milestones) · [15 Open points](#15-open-points) · [16 Evidence](#16-evidence)

---

## 0. Outcome

An owner installs CatoPanel on their server, creates a Valheim server through a form, sees the exact command that will run, starts it, and invites a friend who can restart it and manage bans but cannot install mods or see the server password.

```text
sign in -> edit settings -> review diff and exact command -> apply -> restart
        -> watch live console -> server joinable -> action recorded in audit log
```

The product is complete for v1 when every row in the milestone gates (section 14) has recorded evidence from a real Linux host.

---

## 1. Locked decisions

Later work must not silently reopen these. "Changed" marks a departure from the original brief.

| # | Decision | Reason |
|---|---|---|
| D1 | **Changed: multi-user in v1**, with global and per-server scopes. | Requested by the owner. Modelled on PufferPanel (section 9). |
| D2 | **New Kotlin codebase, not a PufferPanel fork.** Borrow design, not code. | PufferPanel is Go + Vue. It is Apache-2.0; if any code is ever ported, keep its license and notices in `NOTICE`. |
| D3 | **systemd supervises game servers; the panel does not parent them.** Each server is `catopanel-server@<id>.service`. | Restarting or updating the panel must not disconnect players. cgroups also give reliable orphan cleanup, escalation and accounting. |
| D4 | **Three privilege levels:** root (install only), `catopanel` (web daemon), `valheim` (game and SteamCMD). | A mod is arbitrary native-privilege code. It must not be able to read the panel database or sessions. |
| D5 | **Stop with SIGINT**, wait up to 150 s, then SIGKILL. No SIGTERM step. | Iron Gate documents CTRL+C (SIGINT) as the way to stop. SIGTERM also saved in our one test, but community reports say it sometimes does not. |
| D6 | **The compiler emits an argument array, never a shell string.** | Server names and passwords can contain quotes, `$` and spaces. |
| D7 | **Do not run the pack's `start_server_bepinex.sh`.** The compiler sets its environment directly. | The 5.4.2360 script ends in a hard-coded server name, port, world and password, and ignores arguments. |
| D8 | **SSE for live data, no WebSocket.** | Traffic is one-way. v1 sends no console input. SSE also gives reconnect via `Last-Event-ID`. |
| D9 | **SQLite is the default database; PostgreSQL is supported.** The repository tests run on both. | One host, few users. |
| D10 | **Netty engine, opaque server-side sessions, no nested `authenticate` blocks.** | Avoids the affected areas of 2026 Ktor CVEs (CIO engine, encrypted session transport, nested auth), on top of using a patched version. |
| D11 | **Permission to install mods is treated as permission to run code** and is labelled that way in the UI. | It is true, and a sub-admin grant should not hide it. |
| D12 | **No automated backups or restore UI.** Valheim's own `-backups*` flags are ordinary typed settings. | Per brief. The game's flags already exist and cost nothing extra. |
| D13 | **PufferPanel's console and resource design is the reference**: buffered replay on open, live push, worker parsing, colour support, 5 s stats with live graphs. Reimplemented in Kotlin and React. | Requested by the owner. Its Go and Vue code does not fit D2/D3, and section 6 lists defects we must not inherit. |
| D14 | **Valheim-inspired "Mead Hall" theme** in warm mocha browns. | Requested by the owner. Tokens are in section 3. |
| D15 | **CatoPanel runs beside PufferPanel** and never edits its files. | The production host runs other live games and services. |
| D16 | **Bytecode targets JVM 21.** Build with JDK 25. | The host already has Java 21, used by another service. |
| D17 | **The panel is public over HTTPS through the existing Caddy. Two-factor login is optional for every account.** SFTP (D19) is the one other public listener. | Sub-admins will not use a VPN. The owner changed two-factor from required to optional on 2026-12-25. **Accepted risk:** without it, a stolen password is enough to use everything that account can do, including installing mods. |
| D18 | **Full file browser with an in-browser editor**, covering the whole server folder. | Requested by the owner on 2026-12-25, modelled on PufferPanel. Replaces the earlier config-only Files tab. |
| D19 | **Built-in SFTP, with connection details shown in the panel.** It uses a separate generated SFTP password, never the account password. | Requested by the owner on 2026-12-25. PufferPanel accepts the account password over SFTP, which would skip two-factor for people who turn it on, and puts the panel password in SFTP apps. |
| D20 | **New servers get the newest BepInEx pack by default.** Vanilla stays available in the create form. "Newest" is decided once, at creation; existing servers are never updated on their own. | Requested by the owner on 2026-12-25. An automatic update could break a working set of mods. |
| D21 | **No import from PufferPanel.** The owner creates servers in the panel and uploads the worlds. | Decided by the owner on 2026-12-26. Replaces the `ctl import-pufferpanel` command and the cutover steps of M9. |
| D22 | **Mods come from Thunderstore and Hexium.** A link decides the site. An installed mod is updated from the site it came from. BepInEx itself always comes from Thunderstore. | Requested by the owner on 2026-12-26, because many authors are moving to Hexium. The sites have separate accounts, so the same name can belong to different people. |

### Version baseline

Latest stable releases on Maven Central, Gradle and npm on 2026-12-24. **Compatibility between them is unproven until M1 builds.** Pin exact versions in `gradle/libs.versions.toml` and `package-lock.json`.

| Component | Pin | Component | Pin |
|---|---|---|---|
| JDK | build 25, target 21 | Flyway | 13.15.0 |
| Kotlin | 2.5.0 | HikariCP | 7.1.0 |
| Gradle | 9.9.4 | React | 19.3.1 |
| Ktor | 3.6.3 (never below 3.6.2) | Vite | 8.4.6 |
| Exposed | 1.6.2 | TypeScript | 7.1.2 |
| kotlinx-coroutines | 1.11.0 | Tailwind CSS | 4.3.5 |
| kotlinx-serialization | 1.13.0 | TanStack Query / Virtual | 5.108.9 / 3.15.4 |
| Bouncy Castle (Argon2id) | 1.87 | React Router / uqr (QR code) | 8.5.5 / 0.1.3 |
| sqlite-jdbc | 3.55.0.0 | CodeMirror | 6.0.2 |
| PostgreSQL JDBC | 42.7.15 | Vitest / Playwright | 5.1.2 / 1.66.1 |
| Apache MINA SSHD (`sshd-core`; `sshd-sftp` only as a test client) | 2.21.0 (never below 2.20.0) | | |

Exposed 1.x lives under `org.jetbrains.exposed.v1.*`. Pre-1.0 examples with `org.jetbrains.exposed.sql` imports will not compile.

---

## 2. Goals and non-goals

### Goals

- Typed settings, deterministic launch compilation, and a mandatory preview before apply.
- Reliable start, stop, restart, kill, crash backoff and SteamCMD install/update.
- Structured and raw editors for the three player lists and for BepInEx configs.
- A file browser and editor for the whole server folder, and SFTP access with details shown in the panel.
- BepInEx and mod install, removal, enable, disable and update.
- Multiple users with global and per-server permissions.
- Live console, resource cards, dirty/restart badges and an audit log.

### Explicitly out of scope for v1

| Not in v1 | Notes |
|---|---|
| Scheduled or automated backups, one-click restore | Deferred. The UI warns before world-impacting changes and says that no panel backup exists. |
| World import wizard or conversion tools | World folders can be copied through Files or SFTP while the server is stopped. The owner uploads their existing worlds this way (D21). |
| Multiple hosts, remote nodes, containers | Single host only. |
| Games other than Valheim | No generic template engine. |
| Windows or macOS hosts, ARM hosts | Development on Windows is supported through a fake supervisor. |
| Sending console commands | The official guide documents admin commands through the in-game F5 console, not server stdin. |
| Free-form extra launch arguments | Would bypass the compiler's guarantees. |
| In-app Thunderstore search | The full Valheim index was 189 MB in our check. v1 installs by package reference or URL. |
| Distributing mods to players | The panel labels client requirements; it does not sync clients. |
| Email delivery, SSO, passkeys, API keys, SSH shell access, SFTP key login | Invites use copyable one-time links. |
| Scheduled restarts, Discord notifications, billing, quotas | Later. |
| Opening firewall ports | The panel shows what must be opened. |

---

## 3. Operational flow and UX

### Main journeys

1. **First run:** root runs the installer, then creates the owner from the CLI. There is no web setup page to race for.
2. **Create a server:** name, world, ports, password, and *Install BepInEx* (on by default). The panel checks port conflicts, creates directories, runs SteamCMD with live progress, then installs the newest BepInEx pack.
3. **Change a setting:** edits save as a draft. *Review* shows a field diff, the exact command and its warnings. *Apply* makes the draft the server's settings. They are used at the next start from the panel, and a badge stays until then.
4. **Add a mod:** paste a Thunderstore or Hexium link, or upload a zip. The panel shows a plan with dependencies, files, conflicts and client requirement. Confirm to install.
5. **Invite a sub-admin:** pick a role preset, adjust permissions, copy a one-time link. The friend opens it and sets a password. Two-factor is offered, with a clear *Not now*.

### Layout

Warm, dark and dense. A left rail lists servers with status dots. The server view has a sticky header with status, badges and lifecycle buttons. Header, tabs, content, save bar and console share one column, up to 1120 px wide, centred in the space beside the rail.

| Tab | Content | Required scope |
|---|---|---|
| Overview | State, uptime, CPU, RAM, players, join code, recent activity | `server.view` |
| Settings | Forms, draft state, review and apply | `server.settings.view` |
| Players | Admin, permitted and banned lists; raw toggle | `server.lists.view` |
| Mods | Installed mods, enable switches, client indicator, install | `server.mods.view` |
| Files | File browser, editor, upload and download, SFTP details | `server.files.view` |
| Access | Members and permissions | `server.users.view` |
| Activity | Audit entries for this server | `server.audit.view` |

UI rules:

- The console is a resizable bottom drawer, available on every tab. It has follow mode, search, severity filter, source filter and *jump to latest*. Rows are virtualised.
- Hide tabs the user cannot view. Show unavailable *actions* disabled with a reason. The server enforces both regardless.
- Status always uses text plus colour. All controls are keyboard reachable, with visible focus and WCAG AA contrast.
- Use one confirmation per risk. World-impacting changes require typing the server name.
- Every list has designed loading, empty, error and permission-denied states. The layout works from 360 px up.

### Theme: Mead Hall

The panel should feel like a lamplit hall at night: roasted browns, parchment text and one mead-gold accent. Theme comes from colour, type and small details; tables, forms and logs stay plain and fast to read.

| Token | Hex | Use |
|---|---|---|
| `bg-base` | `#120D0A` | Page background |
| `bg-panel` | `#2C221C` | Cards, rail, tables; the solid version of glass |
| `bg-raised` | `#43352B` | Menus, dialogs, hover |
| `bg-console` | `#0B0806` | Console and code |
| `border-control` | `#A68B74` | Input and button outlines |
| `text` | `#F7EFE4` | Main text (parchment) |
| `text-muted` | `#CDB9A4` | Secondary text |
| `accent-mead` | `#EBAA4F` | Primary action, selection, focus; text on it is `#120D0A` |
| `ok-moss` | `#A9CB7C` | Running, success |
| `danger-ember` | `#F59079` | Crashed, errors, destructive actions |
| `info-frost` | `#9CC9DC` | Information, updating, second chart series |

- **Contrast:** every text and status colour is at least 5.1:1 on all four backgrounds; `border-control` is at least 3.6:1 (3:1 is the minimum for outlines). On glass, measure the rendered pixels behind the text, not the token; keep text at 4.5:1 or better. Re-check when a token changes.
- **Layers:** the page is darkest, panels are clearly lighter with a lit top edge, and inputs and the console are near black. Neighbouring layers must be easy to tell apart.
- **Glass:** requested by the owner. Used on the side rail, the sticky header that content scrolls under, content panels, the save bar, dialogs and messages. Only the rail, header, save bar, dialogs and messages use `backdrop-filter`; panels are translucent without blur, to keep scrolling fast. The console, inputs and code stay solid. A soft hearth light behind the page gives the glass something to show.
- **Turning glass off:** a switch under *Your account*, on by default. Devices that ask for more contrast always get the solid version. It deliberately does not follow the system transparency setting, because that is often off for speed and would hide the look; the switch covers that need.
- **Warnings** use mead with an icon and a word, so they are not confused with a primary button.
- **Type:** a readable sans for the interface, a monospace for console and commands, and an open-licensed carved-style face for the wordmark and page titles only. Self-host all fonts.
- **Details:** a simple knotwork rule under page titles, rune-like server icons, and restrained copy such as "The hall is quiet" for an empty player list. Buttons and errors always use plain wording: *Stop server*, not a pun.
- **Avoid:** wood or parchment textures behind data, glow on controls, runes as body text, and decorative motion.
- **Assets:** use original artwork. Do not ship Valheim's logo, icons, fonts or screenshots, or imply that Iron Gate endorses the panel.
- **Reference:** `DOCS/mockup/index.html` is a clickable mockup with made-up data. The owner approved the look on 2026-12-25; real screens match its layout, wording and theme. It is not production code.
- **Signature detail:** the knotwork band over each server page takes the colour of the server's state.
- **Fonts:** Metamorphous for the wordmark and titles, Alegreya Sans for the interface, Red Hat Mono for the console. All use the SIL Open Font License; ship the license files.
- Components use tokens only, never raw hex, so a second theme stays possible.

### Badges

| Badge | Condition |
|---|---|
| **Draft** | The draft and the applied revision are not the same |
| **Restart required** | Applied launch hash, mod fingerprint or config fingerprint differs from the values captured at last start |
| **Update required** | The last install is incomplete |
| **Changed on disk** | A managed file's hash differs from the last hash the panel recorded |

---

## 4. Architecture and ownership

```text
browser --HTTPS--> reverse proxy --127.0.0.1:8420--> catopanel.service   (user: catopanel)
                                                          |
             systemctl via polkit, instance names only    |   writes files (shared group)
                           v                              v
        catopanel-server@<id>.service        /srv/catopanel/servers/<id>
        catopanel-steamcmd@<id>.service      (user: valheim)
                           |
                           v
        /var/log/catopanel/servers/<id>/console.log --tail--> daemon --SSE--> browser

SFTP client --SSH, port 5658--> catopanel.service --SafeRoot--> /srv/catopanel/servers/<id>
```

### Repository layout (proposed)

```text
CatoPanel/
├── settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml
├── contracts/
│   ├── openapi.yaml              # source of truth for REST and event payloads
│   └── fixtures/                 # golden argv, logs, lists, cfg, zips
├── core/                         # pure Kotlin: no Ktor, no DB, no process calls
│   └── src/main/kotlin/dev/catopanel/core/
│       ├── launch/               # model, validator, compiler, diff
│       ├── access/               # scopes and grant rules
│       ├── lists/  cfg/          # lossless parsers and writers
│       └── mods/                 # package refs, archive plan, dependency resolver
├── host/                         # Linux adapters
│   └── .../host/ supervisor/ steamcmd/ fs/ sftp/ logs/ stats/ thunderstore/
├── daemon/                       # Ktor app, auth, routes, services, Exposed, migrations
│   └── src/main/resources/db/migration/{common,sqlite,postgresql}/
├── ctl/                          # admin CLI: create-key, create-owner, reset-password, reset-2fa, doctor, backup, reserved-ports
├── frontend/                     # React + TypeScript + Vite
├── deploy/
│   ├── systemd/  polkit/  bin/   # units, rule, cato-launch, cato-steamcmd
│   ├── proxy/                    # Caddy and nginx examples
│   └── install.sh, uninstall.sh
├── testkit/                      # fake Valheim server and fake supervisor
└── DOCS/DEVPLAN.md
```

`core` depends on nothing in the repo. `host` and `daemon` depend on `core`. TypeScript types are generated from `openapi.yaml`; Kotlin responses are validated against it in tests.

### Ownership

| Concern | Owner | Must not be duplicated in |
|---|---|---|
| Launch arguments and precedence | `core/launch` | Frontend, shell scripts |
| Authorization | `core/access`, enforced in daemon services | Frontend (display hints only) |
| Process state | systemd | Database (stores *desired* state only) |
| Crash backoff and kill escalation | systemd unit | Daemon timers |
| All writes under server directories | `host/fs` | Route handlers |
| Lists and world files at runtime | Valheim, shared with the panel for lists | |

### Host layout

| Path | Owner and mode | Content |
|---|---|---|
| `/etc/catopanel/catopanel.yaml` | `root:catopanel` 0640 | Static config |
| `/etc/catopanel/reserved-ports` | `root:catopanel` 0640 | Ports of servers that something else runs, one on each line |
| `/usr/lib/catopanel`, `/usr/lib/catopanel.previous` | `root` | The program, and the version before it for a rollback |
| `/var/lib/catopanel/` | `catopanel` 0700 | Database, `backups/` with copies made before an upgrade, SFTP host key (0600) |
| `/srv/catopanel/launch/<id>.launch` | `catopanel:valheim` 0640, directory 2750 | Compiled launch file; contains the password |
| `/srv/catopanel/servers/<id>/game` | shared group, 2770 | SteamCMD install and `BepInEx/` |
| `/srv/catopanel/servers/<id>/save` | shared group, 2770 | `-savedir`: worlds and lists |
| `/srv/catopanel/servers/<id>/{home,mods-disabled}` | shared group, 2770 | Runtime home, disabled mods |
| `/srv/catopanel/staging/` | `catopanel:valheim` 2700 | New files are made here and renamed into place. Private, so a mod cannot swap a file while it is written; on the same file system, so a rename is atomic |
| `/var/log/catopanel/servers/<id>/` | `catopanel:valheim` 2750 | Console log and rotations |

`catopanel` is a member of group `valheim`, never the reverse. Both services use `UMask=0007`. Server IDs match `^[a-z0-9]{12}$`, so they need no systemd or path escaping.

---

## 5. Settings and launch compiler

### Model

```kotlin
data class ServerSettings(
    val name: String,
    val world: String,
    val password: Secret,
    val port: Int = 2456,
    val public: Boolean = true,
    val crossplay: Boolean = false,
    val instanceId: String? = null,
    val saveIntervalSeconds: Int = 1800,
    val backups: Int = 4,
    val backupShortSeconds: Int = 7200,
    val backupLongSeconds: Int = 43200,
    val worldRules: WorldRules = WorldRules.Unmanaged,
    val runner: Runner = Runner.BEPINEX,
)

sealed interface WorldRules {
    data object Unmanaged : WorldRules                 // emit no world-rule flags
    data class Managed(
        val preset: Preset = Preset.NORMAL,            // always emitted
        val modifiers: Map<Modifier, ModifierValue> = emptyMap(),
        val keys: Set<WorldKey> = emptySet(),
    ) : WorldRules
}

enum class Runner { VANILLA, BEPINEX }

object LaunchCompiler {
    fun compile(settings: ServerSettings, install: InstallFacts): CompileResult
}
// CompileResult = Invalid(errors) | Ready(LaunchSpec, warnings)
// LaunchSpec(argv: List<String>, env: SortedMap<String, String>, sha256: String)
```

`InstallFacts` holds what the host layer found: server ID, pack state, ports of other servers, worlds on disk and mods players need. The compiler does no I/O, so identical inputs always give identical bytes. Settings JSON has a `schemaVersion` and no password; unknown versions, fields and names are refused.

### Accepted world rules

From Iron Gate's guide. Emit lower-case values.

| Kind | Name | Values |
|---|---|---|
| `-preset` | | `normal casual easy hard hardcore immersive hammer` |
| `-modifier` | `combat` | `veryeasy easy hard veryhard` |
| | `deathpenalty` | `casual veryeasy easy hard hardcore` |
| | `resources` | `muchless less more muchmore most` |
| | `raids` | `none muchless less more muchmore` |
| | `portals` | `casual hard veryhard` |
| `-setkey` | | `nobuildcost playerevents passivemobs nomap` |

**Beyond the manual.** The manual shipped with 1.0 lists only the flags above, but the 1.0.32 game code also contains:

| Found in the game code | Result |
|---|---|
| `-resetmodifiers` | Works. Clears saved rules, not boss progress. `Managed` always emits it first |
| Keys `fire` and `noportals` | Real keys, used by the game's own presets. Offer under *Undocumented* |
| `-simulationdistance` | Not in v1. Performance impact unknown |

The game accepts **any** `-setkey` text without a warning, and ignores bad modifier values with only a log line. `firehazards`, seen in the wild, does nothing; the real key is `fire`. The compiler must therefore reject unknown keys itself and suggest the closest real one.

### Precedence

A preset overwrites earlier modifiers, so order is part of correctness:

```text
identity -> network -> save options -> -resetmodifiers -> -preset -> -modifier (table order) -> -setkey (table order)
```

- An explicit modifier overrides the preset. The UI labels each value **Preset**, **Override** or **Default**.
- "Default" is not a documented modifier value, so it means *omit the flag*. The UI never sends `normal` as a modifier value.
- `Unmanaged` is the default for a new server, so uploading an existing world cannot silently change its rules.
- **Rules are saved in the world, and removing a flag does not remove the rule.** This is why `Managed` starts with `-resetmodifiers`: the world then matches the form exactly.
- `-resetmodifiers` must come first. Placed later, it wipes the flags before it.
- Leaving `Managed` for `Unmanaged` keeps the last rules in the world. The UI says so.
- Preset contents for the UI come from the table in the M0 results.
- After start, scan the log for `Could not parse` and show any match as a notice (`SETTING_REFUSED`).

### Validation

| Field | Rule | Result |
|---|---|---|
| All strings | No NUL, newline or control characters, no characters that reverse text order, valid Unicode; no leading `-` | Error |
| Name | 1 to 64 characters after trimming (panel limit). The trimmed name is sent | Error |
| World | `[A-Za-z0-9_ -]{1,32}`, no leading/trailing space (panel limit) | Error |
| Password | Required, 5 to 64 characters. Not part of the server name, world name or instance ID, ignoring case, because those are shown | Error |
| Port | 1024 to 65534; `port` and `port + 1` unused by other servers | Error |
| Port | Currently bound by an unrelated process | Error at start |
| Crossplay with a client-required mod | Console players cannot install mods | Warning |
| Several crossplay servers | Each crossplay server gets `-instanceid`, by default its server ID | Automatic |
| Save interval | 60 to 86400 s; warn above 3600 | Error / warning |
| Backups | 0 to 100; both intervals 60 s to 30 days (panel limits) | Error |
| BepInEx runner | Pack installed and environment contract recognised | Error |
| `-savedir` | Derived from server ID; not user-editable | n/a |

### Runner output

Vanilla:

```text
cwd  /srv/catopanel/servers/<id>/game
env  LD_LIBRARY_PATH=./linux64
     SteamAppId=892970
argv ./valheim_server.x86_64 -name "Cato's Hall" -port 2456
     -world Midgard -password ******** -savedir /srv/catopanel/servers/<id>/save
     -public 1 -saveinterval 1800 -backups 4 -backupshort 7200 -backuplong 43200
     -resetmodifiers -preset hard -modifier raids none -setkey nomap
```

BepInEx uses the same `argv` and adds:

```text
env  DOORSTOP_ENABLED=1
     DOORSTOP_TARGET_ASSEMBLY=./BepInEx/core/BepInEx.Preloader.dll
     LD_LIBRARY_PATH=./doorstop_libs:./linux64
     LD_PRELOAD=libdoorstop_x64.so
```

- These names come from the 5.4.2360 pack. Older guides use `DOORSTOP_ENABLE` and `DOORSTOP_INVOKE_DLL_PATH`.
- On pack install, parse the `export` lines of `start_server_bepinex.sh` as data. If they differ from the known contract, mark the pack **unrecognised** and block the BepInEx runner. Never source or execute the script.
- `LD_PRELOAD` applies only to the game process, never to the daemon, the launcher shell or SteamCMD.
- Do not add `-nographics` or `-batchmode`. Neither the shipped 1.0 `start_server.sh` nor the live server uses them.
- This environment was seen working in production with pack 5.4.2333 on game version 1.0.32.

### Launch file

One atomic file with NUL-terminated records, so values are never parsed by a shell:

```text
E:LD_LIBRARY_PATH=./linux64\0E:SteamAppId=892970\0A:./valheim_server.x86_64\0A:-name\0A:Cato's Hall\0...Z:\0
```

`Z:` must be the last record. Without it, a file cut off between two records could start the server with arguments missing.

```bash
#!/usr/bin/env bash
# deploy/bin/cato-launch (root-owned, 0755). Starts one server from the launch file CatoPanel compiled.
# Exit codes: 64 bad ID, 65 missing or damaged launch file, 75 game files are being updated.
set -euo pipefail
id=${1:-}
[[ $id =~ ^[a-z0-9]{12}$ ]] || exit 64
# The game inherits this shared lock, so SteamCMD cannot update a running server.
exec 8>> "/srv/catopanel/servers/$id/.lock"
flock --shared --nonblock 8 || exit 75
file=/srv/catopanel/launch/$id.launch
[[ -f $file && -r $file ]] || exit 65
envs=(); argv=(); complete=
while IFS= read -r -d '' record; do
  [[ -z $complete ]] || exit 65
  case $record in
    E:*) [[ $record =~ ^E:[A-Za-z_][A-Za-z0-9_]*= ]] || exit 65
         envs+=("${record#E:}") ;;
    A:*) argv+=("${record#A:}") ;;
    Z:) complete=1 ;;
    *) exit 65 ;;
  esac
done < "$file"
# What follows the last NUL is a cut-off record.
[[ -n $complete && -z $record ]] || exit 65
[[ ${argv[0]:-} == ./valheim_server.x86_64 ]] || exit 65
exec env "${envs[@]}" "${argv[@]}"
```

### Preview and apply

1. `PUT …/settings/draft` saves with the expected revision in `If-Match`. Every save is a new revision; numbers are never reused. A draft equal to the applied settings leaves no draft. `DELETE …/settings/draft` goes back to the applied settings, including the password.
2. `POST …/settings/preview` returns a field diff, redacted old/new command, warnings, impacts and a `previewHash`.
3. `POST …/settings/apply` sends the revision, `previewHash` and, where the table asks for it, the server's name as `confirmName`. The server recompiles and rejects a mismatch with `409 PREVIEW_STALE`.

**Applying changes only the database. The launch file is written at each start from the panel.** So when systemd restarts a crashed server, it comes back with the settings it had, not with ones nobody has started it with yet. A server without an applied revision cannot start until its settings are reviewed and applied.

| Impact | Triggered by | Confirmation |
|---|---|---|
| `RESTART` | Any launch change while running | Badge |
| `CONNECTIVITY` | Port, password, crossplay or public changes | Listed in review |
| `WORLD` | World name, world rules, or leaving `Unmanaged`. On the first apply, only when `Managed` would replace the rules of a world already on disk | Type server name |
| `WORLD_CONVERSION` | Loading an old `.fwl`/`.db` world with a 1.0+ server | Type server name; states that conversion happens on first load |

`previewHash` is an HMAC with a server key, because a plain hash of a command containing a short password could be brute-forced.

---

## 6. Process lifecycle

### State

Observed state is derived from systemd plus logs. The database stores only `desired_state`.

```text
NOT_INSTALLED -> INSTALLING -> STOPPED -> STARTING -> RUNNING -> STOPPING -> STOPPED
                     |                       |           |
                INSTALL_FAILED               +--crash----+--> BACKOFF -> STARTING
                                                              |
                                                              +--> CRASHED (limit reached)
```

| State | Evidence |
|---|---|
| `STARTING` | Unit active, readiness line not seen since this start |
| `RUNNING` | **Both** `Game server connected` and `Opened Steam server` (or `Opened PlayFab server`) seen, in any order. The first alone can appear 20 s early on a new world |
| `RUNNING` + *readiness unknown* | Active for 5 minutes with no readiness line. Never auto-kill for this |
| `BACKOFF` | `ActiveState=activating`, `SubState=auto-restart` |
| `CRASHED` | `ActiveState=failed` |

### Rules

- One mutex per server covers lifecycle, SteamCMD, mod and apply operations. A competing request gets `409 operation_in_progress` with the current operation.
- Lifecycle requests return `202` and an operation ID. Progress arrives by SSE.
- **Start:** check install state, ports, launch file hash and permissions; capture fingerprints; `reset-failed`; `start`.
- **Stop:** set `desired_state=STOPPED`; `systemctl stop --no-block`. systemd sends SIGINT, waits 150 s, then SIGKILL. A forced kill is shown as an unsafe stop.
- **Restart:** stop, confirm the cgroup is empty, start. Do not start if the stop failed.
- **Unexpected exit with code 0:** systemd does not restart it. Show *Stopped unexpectedly* when `desired_state=RUNNING`.
- **Kill:** request `stop --no-block` first, then send SIGKILL. A kill alone counts as a crash and restarts the server. Separate scope and confirmation. It warns that changes since the last save will be lost.
- **Panel restart:** servers keep running. On startup the daemon re-reads systemd, resumes log tails and reconciles unfinished operations.
- **Host reboot:** if the boot ID changed, start servers whose `desired_state=RUNNING`, staggered by 15 s. If it did not change, never auto-start a stopped unit.

### Server unit

```ini
# deploy/systemd/catopanel-server@.service
[Unit]
Description=Valheim server %i (CatoPanel)
Wants=network-online.target
After=network-online.target
StartLimitIntervalSec=3600
StartLimitBurst=6

[Service]
Type=exec
User=valheim
Group=valheim
UMask=0007
WorkingDirectory=/srv/catopanel/servers/%i/game
Environment=HOME=/srv/catopanel/servers/%i/home
ExecStart=/usr/lib/catopanel/cato-launch %i
StandardOutput=append:/var/log/catopanel/servers/%i/console.log
StandardError=inherit

KillSignal=SIGINT
KillMode=mixed
TimeoutStopSec=150
SendSIGKILL=yes

Restart=on-failure
RestartSec=10
RestartSteps=5
RestartMaxDelaySec=300
RestartPreventExitStatus=64 65 75

NoNewPrivileges=yes
CapabilityBoundingSet=
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectProc=invisible
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictSUIDSGID=yes
TemporaryFileSystem=/srv/catopanel/servers:ro
BindPaths=/srv/catopanel/servers/%i
InaccessiblePaths=-/var/lib/catopanel -/etc/catopanel
# Do not add MemoryDenyWriteExecute: Mono's JIT needs W+X memory.
```

`RestartSteps` and `RestartMaxDelaySec` need systemd 254, which sets the OS baseline. Crash-limit and sandbox behaviour passed in M0. The files under `deploy/` are authoritative if they differ from this copy.

### SteamCMD

- Runs as `catopanel-steamcmd@<id>.service` (`Type=oneshot`, user `valheim`), under a host-wide `flock`, because instances share a Steam home.
- Arguments, in this order: `+force_install_dir <game> +login anonymous +app_update 896660 validate +quit`.
- Uses a per-server lock file as well: the game holds it shared, SteamCMD needs it exclusively, and either refuses with exit 75. Do not use `Conflicts=`; it kills a running update.
- Requires the server to be stopped. The start path refuses while an install is active or incomplete.
- **Do not trust the exit code alone.** Success needs: exit 0, the success line, `appmanifest_896660.acf` with `StateFlags` of `4`, and an executable `valheim_server.x86_64`. Real output is in `contracts/fixtures/steamcmd/`.
- systemd forgets a unit that ended well, so its exit code then reads 0. *Finished* means: not running and no job left.
- Retry once automatically for a transient failure. Never delete the manifest automatically; offer *Repair install* as an explicit action.
- Check free disk space first (configurable, default 5 GB). In our tests a full disk gave `0x202` and an unwritable folder gave `0x602`. Other causes may share these codes, so suggest the likely cause and show the raw code and free space.
- `validate` may replace shipped files. The panel therefore never stores its state in `start_server.sh`.
- After a game update with BepInEx enabled, show *Mods may be incompatible* and offer to start in Vanilla mode.

### Live console

PufferPanel's flow, adapted so it survives a panel restart:

```text
game stdout -> console.log (systemd) -> tailer -> memory buffer -> SSE -> Web Worker -> virtual list
                                                       ^
                                          replayed when a user opens the console
```

| Behaviour | PufferPanel | CatoPanel |
|---|---|---|
| History on open | Memory buffer, 50 KB fallback size | Last 2,000 lines, reloaded from the log file after a panel restart |
| Live output | WebSocket, with 5 s polling as fallback | SSE with automatic resume from the last line |
| Slow browser | Waits in a queue | Reads the shared buffer at its own pace, and gets a `gap` if it falls behind by more than 2,000 lines |
| Joining replay to live | Client timestamps | One subscription returns history then live by cursor: no gap or duplicate |
| Parsing | Web Worker; split UTF-8, partial lines, `\r`, ANSI colours | Same behaviours, with shared test fixtures |
| Rendering | HTML strings via `innerHTML` | Typed colour spans rendered as text; no HTML from logs |
| Command box | Yes | No, see section 2 |

**Do not carry over these defects** found in the reviewed code:

- `Tracker.WriteMessage` starts a goroutine per message, so two messages can arrive out of order. All viewers read one ordered buffer.
- `Console.vue` trims old lines with `newElems + console.value.children.length`, which adds an array to a number, then calls `concat` on an `HTMLCollection`. The 1,200-line limit does not work as intended, so long sessions can grow without bound.

**Output delay is not a problem.** PufferPanel uses a pseudo-terminal, and a plain file redirect could have delayed output. M0 measured at most 1 s with and without BepInEx, so no PTY relay is needed. BepInEx output begins with a byte-order mark; strip it.

Rules:

- Each line gets a cursor `<generation>:<offset>`, used as the SSE event ID.
- Rotations are named `<file>.<generation>`, so a cursor still finds its line after a rotation.
- Rotate at 50 MB, keep 5, by copy-then-truncate, since systemd holds the append descriptor. A few lines can be lost in the copy window; record a visible rotation marker.
- Cap a line at 16 KB. Keep ANSI colour codes, mapped to theme colours; drop every other control sequence.
- The browser keeps 5,000 lines. *Clear* affects only that user's view.
- Panel messages, such as "Stop requested by cato", appear inline with a distinct marker.
- SteamCMD output uses the same pipeline as a separate source.

### Resource usage

PufferPanel samples each server every 5 s and draws live CPU and memory graphs of recent samples. We keep that and add history on open.

- One sampler reads each running unit's cgroup every 5 s, independent of viewers. All viewers share the result.
- Keep one hour (720 samples) per server in memory. Opening Overview shows the graph at once. History resets when the panel restarts; long-term metrics are not in v1.
- **CPU:** change in `cpu.stat` `usage_usec` over elapsed time. 100% means one full core, as in `top`; also show the share of the whole host. The first sample has no value.
- **Memory:** `anon` from `memory.stat` as the main figure. `memory.current` includes file cache and looks inflated, so show it only in the tooltip.
- **Also show:** host memory and load, free disk on the server volume, uptime.
- A stopped server shows "Not running", and a failed read shows a gap. Neither is drawn as 0%.
- Two stacked uPlot graphs, mead for CPU and frost for memory. Never put both on one graph with two scales. Current values are always present as text.

### Player status

- Player counts are parsed from logs and labelled **estimated**. An unrecognised log format shows "unavailable", not zero.
- Parsers for join code, version and players use fixtures captured in M0, never patterns written from memory.
- `Got character ZDOID from <name> : <session>:<n>` means joined or respawned; `0:0` means died. A new session number is a new connection.
- Join lines carry a name and leave lines carry an ID. They are matched exactly, not by order: when someone leaves, the game also logs `Destroying abandoned non persistent zdo … owner <session>`, and that session number is in the join line. If the line is missing, show the count without names rather than guess.
- Deaths are logged only around the respawn, so do not show them as live.

---

## 7. Lists, configs and safe file access

### Player lists

`adminlist.txt`, `permittedlist.txt` and `bannedlist.txt` live in the `-savedir` root. One case-sensitive platform ID per line, as `[Platform]_[User ID]`.

| Input | Behaviour |
|---|---|
| `Steam_` + 17-digit SteamID64 | Accept |
| `Xbox_` + digits | Accept |
| `V_` + ID | Accept. Seen in use on a live 1.0 server, so it is the common case |
| Bare 17-digit number | Accept as Steam. The game writes this form itself on an in-game ban without crossplay. When a person types it, offer `Steam_…`; never rewrite existing lines silently |
| Known prefix with wrong case | Error with a suggested fix |
| Other `Prefix_value` | Warn, allow. PlayStation and Switch formats are unconfirmed |
| Text that is not an ID, such as a name | Warn: "This doesn't block anyone." The game writes whatever was typed when `ban` finds no matching name |
| Duplicate | Treat bare and `Steam_` forms of one number as the same player. Removing a player removes both. Warn in the structured editor, and count one player |

- Lines starting with `//` are comments; the game writes one as a header.
- Preserve comments, blank lines, unknown lines, order and line endings. A one-row edit must be a one-line diff.
- **Permitted list guard:** adding the first entry locks out everyone else. Require a confirmation that says so.
- Warn when the same ID is both admin and banned.
- The game can write these files too, for example on an in-game ban. All saves use the hash the editor loaded; a mismatch returns `409` with a three-way view.
- From the game's code: it re-reads a list within about 10 s of use if the file's modified time is newer. No restart needed. Confirmed with a player for admins and bans on 2026-12-25.
- Make sure every save gives a newer modified time. Trim entries, because the game compares them exactly.
- When the game saves a list it moves comments to the top and drops blank lines. Do not treat that as a conflict if the entries match.

### BepInEx config editor

- Lossless parser for `[Section]`, `key = value`, `##` descriptions, and `# Setting type`, `# Default value`, `# Acceptable values` comments.
- Form view groups by section, using switches, selects and number inputs when metadata allows. Unknown syntax is preserved and editable in raw mode.
- Structured save changes only the edited value's bytes. Raw mode saves whatever was typed; the previous version is kept.
- Mods can rewrite configs on exit. If the server is running, warn, and re-check the hash after the next stop.
- Keep the last 10 versions per file, 1 MB each, in the database. This is edit undo, not a backup system.

### Safe file access

One class, `SafeRoot`, does every read and write in server directories. The `valheim` user, and so any mod, can plant symlinks there; path checks alone are not enough.

1. Accept only relative paths. Reject NUL, `..`, absolute paths, backslashes, empty segments and overlong names.
2. Walk from an opened root with `SecureDirectoryStream` and `NOFOLLOW_LINKS` for every segment. Fail closed if the platform does not provide it.
3. Open regular files only. Refuse symlinks, FIFOs, devices and files with more than one hard link.
4. Write to a random temp file in the private `staging` folder, where no mod can reach it, preserve mode, `fsync`, re-check the expected hash, atomically rename, then `fsync` the directory. `staging` must be on the same file system as the servers.
5. Report "changed on disk" on any mismatch. Never fall back to a non-atomic copy.

There is a small gap between the final hash check and the rename in which the game could write. Keep the displaced version in history so nothing is unrecoverable.

### Who can touch what

The file browser and SFTP share one policy class, `FilePolicy`, on top of `SafeRoot`. Users see `game`, `save` and `mods-disabled` as top-level folders. `home`, `staging` and the launch file are never shown.

| Area | Read | Create, change, rename, delete |
|---|---|---|
| `game/BepInEx/config`: `.cfg .json .yaml .yml .toml .txt .ini .xml .md` | `server.files.view` | `server.files.edit` |
| `save/*.txt` player lists | `server.lists.view` | `server.lists.edit`, with the checks in *Player lists* |
| `save` worlds | `server.files.view` | `server.files.edit`, and **only while the server is stopped** |
| Everything else in `game`, and `mods-disabled` | `server.files.view` | `server.mods.manage` as well as `server.files.edit` |

- **Why the last row:** a changed file there can run as code. Without this rule, `server.files.edit` would be a hidden code-execution right.
- The type list is an allowlist. Also refuse ELF, PE and `#!` content in config folders without `server.mods.manage`. Apply the check to the final name and content, so uploading `x.txt` and renaming it to `x.dll` fails.
- The file browser refuses to fill an empty permitted list (`LOCKS_OUT`). Only the Players page can ask whether to lock everyone else out.
- A refused try to bring in or change code is written to the activity log.
- A move, copy or rename needs permission on both the source and the target. Deleting a folder needs permission for everything inside it.
- `server.files.view` can expose secrets in mod configs, such as webhook URLs. The grant screen says so.
- Changing files under `plugins` or `patchers` sets *Restart required* and runs the mod reconcile, which shows new files as **Untracked**.
- Changing game files or the BepInEx pack requires a stopped server and no active SteamCMD job.

### File browser

Reference: PufferPanel `Files.vue` at `4973934`.

- **Browse:** breadcrumbs, name, size and modified time, sorted with folders first. Shows the first 300 entries, and all of them on request.
- **Open and edit:** CodeMirror with line numbers, search, syntax colours and Ctrl+S. Text files up to 5 MB. Larger and binary files offer download only. Unknown encodings open read-only, so saving cannot damage them.
- **Actions:** new file, new folder, upload several files (with drag and drop), download, rename, move and delete. Download a folder as a zip, and extract a zip through the archive checks in section 8.
- **Save** sends the hash that was loaded. If the file changed on disk, show the three-way view, never a silent overwrite. Warn before leaving with unsaved edits.
- `.cfg` files open in the form view, with a switch to plain text.
- **Delete** asks once and names the item; a folder also shows its file count. There is no recycle bin, and the dialog says so.
- **Limits:** text 5 MB, upload 2 GB, archive to extract 600 MB, 50,000 entries for one folder action.
- The editor lives in a shadow root. CodeMirror adds its styles to the page as `<style>` elements, which the content policy blocks; in a shadow root it uses style sheet objects, which are allowed.
- **Upload** streams to a temp file in `staging`, then renames. It checks free disk space first and shows progress and cancel.
- Without edit permission, the same screens are read-only with the reason shown.

### SFTP

Reference: PufferPanel `sftp/server.go`, `sftp/requestprefix.go` and `Sftp.vue`. Runs inside the daemon. Apache MINA SSHD does SSH; the SFTP part is our own small version 3 implementation (`host/sftp/SftpProtocol`), because every request has to go through `FileService` and there should be no extensions or links to turn off.

The Files tab shows:

| Field | Value |
|---|---|
| Host and port | `sftp.publicHost`, default port `5658`. PufferPanel already uses 5657 |
| Username | `<username>.<server id>`. The ID is the last 12 characters, so names may contain dots |
| Password | Generated by the panel, shown once, one per user and server |
| Host key | SHA-256 fingerprint, to compare on the first connection |
| Open in SFTP app | `sftp://` link without the password |

**Password rules**

- Create or replace it from the panel, after a recent sign-in. 32 random characters, stored as a SHA-256 hash; it is random, so it needs no slow hash.
- It works only for SFTP on that one server. It never works for the panel, and the account password never works for SFTP.
- It is deleted when the user changes or resets their password, or loses `server.sftp`. The user can remove it at any time.

**Access rules**

- `server.sftp` allows connecting. What the user can do there follows the table above, checked on every operation against current grants.
- Close open sessions within 5 s when access is removed, the user is disabled or the password is replaced.
- Offer the `sftp` subsystem and password login only. Refuse shell, exec, SCP, port forwarding, agent forwarding and SFTP extensions.
- Refuse creating or following symlinks and hard links. Accept and ignore mode, owner and time changes, because many clients send them after an upload.
- Writes go to a temp file. On close, run the policy and content checks, then rename into place. A name ending in `.part` or `.filepart` is what clients use while uploading: it follows the rules of the name it will get (`a.dll.filepart` is code), and what has arrived is kept so that the upload can go on. The later rename is checked in full.
- Answer every request at once, never only when the client pauses. In a steady upload it does not pause, and FileZilla ends a connection that gave no answer for 20 s. This broke large uploads up to 0.1.3.
- FileZilla and OpenSSH write to the final name. If their connection breaks, 1 MB or more of what arrived stays in staging for an hour. Only the person who sent it sees it, as a file of that size, so FileZilla goes on by itself. The game never sees it, and all checks still run when it is complete. An upload that has been silent for 10 s can be taken over by a newer connection, because a dead connection can look open for minutes. A restart of the panel discards these parts. Tested on 2026-12-26 with FileZilla 3.66.5: 468 MB with five cut connections arrived intact.
- An SFTP upload can overwrite a file that is open in the browser editor. The editor's hash check then shows the conflict.
- Limits: 10 failed logins per 10 min per IP, 10 sessions per user, 40 in total, 10 min idle, 30 s to log in, 2 GB per file, and the free-disk floor.
- Audit logins, failures and every change, grouped by session. Do not audit listings. Guesses for names nobody has are recorded without the name, 100 per 10 min at most.

**Exposure:** SFTP does not pass through Caddy, so its port faces the internet directly. It is **on by default** since 2026-12-26, at the owner's request; before that it was off. Nobody can sign in over it until they make an SFTP password in the panel. This puts an SSH parser in the same process as the panel, so keep the library patched and include it in the M9 security review.

**Not copied from PufferPanel:** account password login, deleting a whole folder on a plain `rmdir` (we refuse non-empty folders, as SFTP clients expect), and truncating the live file at the start of an upload.

---

## 8. BepInEx and mods

### Sources

| Source | Flow |
|---|---|
| Thunderstore | Accept `Namespace-Name`, `Namespace-Name-1.2.3` or a package URL. Read `/api/experimental/package/{ns}/{name}/[{version}/]`, then download |
| Hexium | The same, at `hexium.gg`, for links like `https://valheim.hexium.gg/mods/{ns}/{name}`. Its API copies Thunderstore's |
| Zip upload | Same pipeline. `manifest.json` optional; without one, mark as **Unmanaged** with unknown dependencies |

Without a manifest, the file name is the mod's name. A name like `Author-Mod-1.2.3.zip`, as Thunderstore downloads have, also tells the author. The BepInEx pack is refused both ways.

Categories and the deprecated mark are only in the answer about the package, not in the one about a version. A mod that is deprecated or not listed for Valheim gives a warning. Both the BepInEx pack and Jotunn were fetched from this endpoint on 2026-12-24. It is labelled experimental, so isolate it behind `PackageSource`, cache responses for 10 minutes, and keep zip upload working when it is down. Allow HTTPS only, and only to `thunderstore.io` and `ccdn.thunderstore.io`, re-checked on every redirect. For Hexium those are `hexium.gg` and `cdn.hexium.gg`.

**Two sites (D22):**

- A link asks only its own site. A plain name asks the site an installed copy came from, then Thunderstore, then Hexium.
- What a mod needs is looked for first where the installed copy came from, then on the mod's own site, then on the other.
- The next site is asked only if the one before has no such mod. If a site is down, the check fails instead of taking a mod from elsewhere.
- The plan shows the site of every mod, and warns when a needed mod comes from the other site or when an installed mod changes site.
- Checked on 2026-12-26 against Hexium's 3,133 Valheim mods: authors there can have hyphens and dots (`JC-Modding`), names of mods cannot. So in `Author-Mod` the mod is what follows the last hyphen. 11 mods have a test version such as `0.1.0-beta.2` as their newest; the panel refuses those and says why.

### Archive pipeline

```text
quarantine -> inspect all entries -> build plan -> user confirms plan hash
           -> re-verify archive hash -> extract to staging -> move into place -> record
```

**A change is a list of renames.** New files first go to `mods-disabled/.work`, where the game does not look. The panel then saves the full list of renames in the operation, makes them, and writes the records in the same transaction that ends the operation. A rename happens or does not and never replaces anything, so after a failure or a crash the disk itself shows which ones to take back. The BepInEx pack uses the same steps.

The plan is kept in memory and staging for 15 minutes and belongs to the person who made it. It is refused if the server's mods changed meanwhile.


- Reject absolute paths, `..`, drive letters, symlinks and special entries, duplicate paths and case-insensitive collisions. Normalise `\` before checking.
- Read Unix attributes with a library that exposes them, such as Apache Commons Compress. `java.util.zip` does not expose symlink modes.
- Limits: 600 MB for one archive (256 MB until 2026-12-26, which was too small for a real mod), 1 GB for a mod with all it needs, 1 GB expanded, 5,000 entries, 100:1 ratio per entry over 1 MB. Count actual bytes, not declared sizes.
- Extract with `SafeRoot`. Ignore archive permissions; files are 0660 and never executable.
- Record SHA-256 of the archive and every installed file. Thunderstore's API response showed no checksum, so this proves later changes, not publisher authenticity.

### Layout mapping

| Archive content | Destination |
|---|---|
| Pack's `BepInExPack_Valheim/**` | `game/` |
| `plugins/**`, or loose DLLs | `BepInEx/plugins/<Namespace-Name>/` |
| `patchers/**` | `BepInEx/patchers/<Namespace-Name>/` |
| Those three folder names at any depth, such as `BetterArchery/plugins/` | As above, with the part before them dropped. Real mods are packed like this |
| `config/**` | `BepInEx/config/`, only if the target is absent; otherwise keep the existing file |
| Other loose files, such as translations | Beside the mod's DLL, which reads them from there. One folder around everything is dropped |
| `manifest.json`, README, icon, changelog | Metadata only |
| `BepInEx/core/**`, `core/**`, or a second file for the same place | Listed in the plan as "not installed" |

### Behaviour

- **Dependencies:** resolve transitively and choose the highest required version. Report missing, disabled, older-than-required and cyclic dependencies. Installing dependencies is on by default but always visible in the plan.
- **The BepInEx pack** is a dependency of most mods but is managed separately. It never installs as a plugin.
- **New servers** get the newest pack right after SteamCMD finishes, unless Vanilla was chosen. If Thunderstore is down or the pack is unrecognised, the game install is kept, the reason is shown, and the owner can retry or start without mods. It never silently falls back to Vanilla.
- **Disable:** rename the mod's folders to `mods-disabled/<Namespace-Name>/`. An update of a mod that is off leaves it off. Warn when enabled mods depend on it.
- **Remove:** delete the files recorded for that mod. Config files stay unless the user ticks *Also remove config*, which covers only those that came in the archive: nothing tells which of the others a mod made. Changed or added files in the mod's own folder are moved to `mods-disabled/kept.files/`. Left in place, a changed DLL would still be loaded.
- **Update:** as a removal that keeps config, and an install, in one change. If any step fails, the old version is as it was.
- **Removing the BepInEx pack** also requires that the server is set to run without mods. Mods and settings stay.
- **Newer versions** are looked up when the Mods tab opens. Nothing is updated without a click.
- **While running:** ordinary mod changes are allowed and set *Restart required*. Installing, updating or removing the BepInEx pack requires a stopped server.
- **Reconcile:** opening the tab and every start compare folders with the records. A mod that was moved by hand between on and off is recorded that way; one whose files are gone says so. Additions by hand are shown and never deleted. *Check files* also compares every hash.

### Client indicator

| Label | Source |
|---|---|
| **Server only** | Category `Server-side` without `Client-side`; on Hexium `Server-only` |
| **Client only** | Category `Client-side` without `Server-side`; on Hexium `Client-only` |
| **Server and clients** | Both categories; on Hexium `Client & Server` or `Client (& Server)` |
| **Unknown** | Neither, or a plain zip |

Categories are author-supplied, so show the label as the author's own and allow a manual override with a note. When crossplay is on, warn for *Server and clients* and *Unknown*.

---

## 9. Users and permissions

### What we take from PufferPanel

Reviewed at commit `4973934` (2026-12-17), files `scopes/scopes.go`, `models/permission.go` and `web/api/servers.go`.

| PufferPanel pattern | CatoPanel |
|---|---|
| Named scopes, split into global and per-server | Same |
| `admin` implies everything; `server.admin` implies all scopes on that server | Same |
| A permission row has a user and an optional server | Same idea, one row per scope with a foreign key |
| Any server grant automatically includes `server.view` | Same |
| `UpdateScopesWhereGranted`: a non-admin can change only scopes they hold; others are left untouched | Same rule, also applied to invites |
| Removing a user's server access is a separate permission | Same, plus the caller must hold every scope being removed |
| Inviting an unknown email creates an account | Replaced by a pending invite; no account until accepted |
| Scopes saved as a comma-separated string | Replaced by rows, for constraints and auditing |

### Scopes

**Global**

| Scope | Allows |
|---|---|
| `admin` | Everything |
| `servers.create` | Create servers; the creator receives `server.admin` on it |
| `users.view` / `users.manage` | List accounts / disable, end sessions. Invites belong to a server, so they need `server.users.manage` there |
| `audit.view` | Panel-wide audit log |

**Per server**

| Scope | Allows | Risk |
|---|---|---|
| `server.view` | See the server and its status | |
| `server.admin` | All scopes on this server | High |
| `server.console.view` | Console; can contain IDs and join codes | |
| `server.start` / `server.stop` | Start / stop. Restart needs both | |
| `server.kill` | Force kill | Data loss |
| `server.install` | SteamCMD install, update and repair | |
| `server.settings.view` / `.edit` | View / edit draft and apply | World changes |
| `server.secrets.view` | Reveal the password | Sensitive |
| `server.lists.view` / `.edit` | Player lists | |
| `server.files.view` | Browse, open and download files | Can expose secrets in mod configs |
| `server.files.edit` | Edit, upload, rename and delete. Limits are in section 7 | World changes |
| `server.sftp` | Connect with SFTP. Adds no file rights of its own | |
| `server.mods.view` | List mods | |
| `server.mods.manage` | Install, update, enable, disable, remove | **Runs code** |
| `server.users.view` / `.manage` | Members, invites, permissions | |
| `server.audit.view` | This server's activity | |
| `server.delete` | Delete the server | Data loss |

**Role presets** fill the checkboxes; only scopes are stored, so later edits to a preset never change existing users.

| Preset | Scopes |
|---|---|
| Viewer | `view`, `console.view` |
| Moderator | Viewer + `lists.view`, `lists.edit` |
| Operator | Moderator + `start`, `stop`, `install`, `settings.view`, `audit.view` |
| Manager | Operator + `settings.edit`, `files.*`, `sftp`, `mods.*`, `users.view` |
| Server admin | `server.admin` |

### Rules

1. The server checks scopes in the service layer on every request, reading current grants. Sessions never carry permissions.
2. A user with no `server.view` gets `404`, not `403`, for that server.
3. Nobody can grant, change or remove a scope they do not hold. Users cannot edit their own grants.
4. Only `admin` can grant `admin`. `users.manage` cannot disable, reset or edit an admin.
5. The last enabled admin cannot be removed, disabled or demoted. Enforce it in a serialised transaction.
6. Permission changes, disabling and password resets take effect at once. Open SSE streams are re-checked and closed within 5 s.
7. Applying a draft re-checks the *applier's* rights. The review shows who edited the draft.
8. Anyone with `server.mods.manage` can run code as `valheim`, and so can probably read that server's password. The grant screen says this.

**Invites:** 256-bit random token, stored hashed, valid for 72 hours, single use, revocable. The link carries the token in the URL fragment so it stays out of proxy logs. On acceptance, re-check that the inviter still holds every offered scope. An existing user must sign in to accept. A new account is active as soon as its password is set.

---

## 10. Data model

Portable types only: text IDs, `BIGINT` epoch milliseconds, JSON as text. SQLite runs with WAL, `foreign_keys=ON`, `busy_timeout=5000` and one writer. Flyway owns the schema; Exposed never creates or alters tables in production.

| Table | Columns | Constraints |
|---|---|---|
| `users` | `id, username, username_norm, password_hash, disabled_at, created_at, updated_at` | `username_norm` unique |
| `user_totp` | `user_id PK, secret_enc, confirmed_at?, last_used_step` | FK cascade |
| `recovery_codes` | `id, user_id, code_hash, used_at?` | `code_hash` unique |
| `login_challenges` | `id_hash PK, user_id, attempts, expires_at` | Index `expires_at` |
| `sessions` | `id_hash PK, user_id, csrf_hash, created_at, reauth_at, last_seen_at, expires_at, ip, user_agent` | FK cascade; index `expires_at` |
| `grants` | `id, user_id, server_id?, scope, granted_by, created_at` | Partial unique indexes for global and server grants |
| `invites` | `id, token_hash, label, server_id?, scopes_json, created_by, expires_at, accepted_by?, accepted_at?, revoked_at?` | `token_hash` unique |
| `servers` | `id, display_name, desired_state, install_state, draft_revision, applied_revision?, created_at, deleted_at?` | |
| `server_ports` | `port PK, server_id` | One row for each of `port` and `port + 1` |
| `settings_revisions` | `server_id, revision, schema_version, settings_json, password_enc, author_id, created_at` | PK `(server_id, revision)`; immutable |
| `launch_snapshots` | `id, server_id, revision, launch_hmac, redacted_json, mod_fingerprint, config_fingerprint, started_at` |  `config_fingerprint` is a random mark that the panel renews when it changes configs, plugins or patchers. Not made from the files, because mods rewrite their configs while running |
| `mods` | `id, server_id, package_key, namespace?, name, version?, source, archive_sha256, state, client_label, label_override?, label_note, installed_by, installed_at` | Unique `(server_id, package_key)` |
| `mod_files` | `mod_id, path, sha256, size, kind` | PK `(mod_id, path)` |
| `mod_dependencies` | `mod_id, package_key, min_version` | PK `(mod_id, package_key)` |
| `file_versions` | `id, server_id, path, sha256, content, author_id?, created_at` | Index `(server_id, path, created_at)` |
| `sftp_credentials` | `user_id, server_id, secret_hash, created_at, last_used_at?` | PK `(user_id, server_id)`; FK cascade |
| `operations` | `id, server_id, kind, state, phase, detail_json, actor_id, started_at, finished_at?` | Partial unique: one active per server |
| `audit_events` | `id, at, actor_id?, actor_name, ip?, server_id?, action, target?, outcome, diff_json, request_id` | Append-only; indexes `(server_id, at)` and `at`. Entries older than `retention.auditDays` are dropped at the start and once a day |
| `panel_state` | `key PK, value` | Holds the last boot ID |

```kotlin
import org.jetbrains.exposed.v1.core.Table

object Grants : Table("grants") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36).references(Users.id)
    val serverId = varchar("server_id", 12).references(Servers.id).nullable()
    val scope = varchar("scope", 64)
    val grantedBy = varchar("granted_by", 36).nullable()
    val createdAt = long("created_at")
    override val primaryKey = PrimaryKey(id)
}
```

**Server password and TOTP secret storage:** AES-256-GCM, key at `/etc/catopanel/secret.key` (0640, `root:catopanel`). This protects a leaked database, not a compromised daemon.

**Files and the database cannot commit together.** For each file mutation: insert an `operations` row with the intended hashes, change the file, then commit the result and audit event. On startup, compare unfinished operations with disk and mark them completed, rolled back or *needs attention*.

**Audit:** every mutation and denied high-risk action. Diffs pass through a redactor for the password and for config keys matching `password|secret|token|webhook|api.?key`. File content over 64 KB records hashes only. Default retention is 180 days.

---

## 11. API and event contracts

Base path `/api/v1`. JSON only, except uploads. Errors use `application/problem+json` with a stable `code`, `requestId` and optional `fieldErrors`. Editable resources return an `ETag`; writes require `If-Match` (`428` if absent, `409` if stale). Creation and lifecycle calls accept `Idempotency-Key`.

### REST

| Method and path | Scope | Notes |
|---|---|---|
| `POST /auth/login`, `/auth/logout` | public / session | Creates the session, or returns a challenge if the account has two-factor on |
| `POST /auth/2fa/verify` | challenge | TOTP or recovery code; creates the session |
| `POST /auth/2fa/enroll`, `/auth/2fa/confirm`, `/auth/2fa/disable` | recent sign-in | Own account only. Confirm shows recovery codes once |
| `POST /auth/reauth` | session | Password, plus code if two-factor is on; allows sensitive actions for 10 min |
| `GET /auth/me` | session | User, grants, CSRF token |
| `POST /auth/password` | session | Needs current password; ends other sessions |
| `GET, DELETE /auth/sessions[/{sid}]` | session | Own sessions |
| `POST /invites/inspect`, `/invites/accept` | token | Token in the body. Accept makes a new account |
| `POST /invites/join` | session | Accept with the account already signed in |
| `GET /access/presets` | session | The roles and their scopes |
| `GET /users`; `PATCH /users/{uid}` | `users.view`; `users.manage` | |
| `POST /users/{uid}/end-sessions`; `/users/{uid}/reset-2fa` | `users.manage`; `admin` | |
| `PUT /users/{uid}/grants` | `admin` | Global grants. `GET /users` lists them |
| `GET, POST /servers` | filtered; `servers.create` | |
| `GET /servers/defaults` | `servers.create` | A free port and the disk space for a new server |
| `GET, DELETE /servers/{id}` | `server.view`; `server.delete` | Delete needs stopped state and typed name; files are kept unless explicitly chosen |
| `POST /servers/{id}/actions/{start,stop,restart,kill}` | matching scope | `202` |
| `POST /servers/{id}/install` | `server.install` | Body `mode: update`, `repair` or `pack` (BepInEx only) |
| `POST /servers/{id}/install/vanilla` | `server.settings.edit` | Run without mods, offered when the pack is missing or the game changed |
| `GET /servers/{id}/settings` | `server.settings.view` | Draft and applied, without the password. Also the worlds on disk and the state of the pack |
| `PUT, DELETE /servers/{id}/settings/draft` | `server.settings.edit` | Save or discard. Needs `If-Match` |
| `POST /servers/{id}/settings/{preview,apply}` | `server.settings.edit` | Section 5 |
| `POST /servers/{id}/settings/reveal-password` | `server.secrets.view` | Audited, `no-store` |
| `GET /servers/{id}/lists` | `server.lists.view` | All three lists, because one player can be on several |
| `PUT /servers/{id}/lists/{admin,permitted,banned}` | `server.lists.edit` | Add, remove or whole text. `confirmLockout` for the first permitted player |
| `GET /servers/{id}/files?path=` | `server.files.view` | Listing |
| `GET, PUT /servers/{id}/files/content?path=` | `server.files.*` | Editor; text up to 5 MB |
| `POST /servers/{id}/files/upload?path=` | `server.files.edit` | Streamed; section 7 policy |
| `GET /servers/{id}/files/download?path=` | `server.files.view` | File, or folder as zip. Always sent as an attachment |
| `POST /servers/{id}/files/{mkdir,move,delete,extract}` | `server.files.edit` | Section 7 policy |
| `GET /servers/{id}/sftp` | `server.sftp` | Host, port, username, fingerprint, whether a password exists |
| `POST, DELETE /servers/{id}/sftp/password` | `server.sftp` | Create needs a recent sign-in; returned once, `no-store` |
| `GET /servers/{id}/files/count?path=` | `server.files.view` | What deleting a folder would delete |
| `GET /servers/{id}/files/versions?path=`, `GET /servers/{id}/files/versions/{versionId}` | `server.files.view` | Edit history |
| `GET, PUT /servers/{id}/configs?path=` | `server.files.*` | Parsed sections and entries |
| `GET /servers/{id}/mods` | `server.mods.view` | |
| `GET /servers/{id}/mods/newest` | `server.mods.view` | Newest versions on the sites the mods came from |
| `POST /servers/{id}/mods/plan`, `/mods/plan/upload` | `server.mods.manage` | Package ref, or a zip file as the body; returns plan and hash |
| `DELETE /servers/{id}/mods/plan/{planId}` | `server.mods.manage` | Drop what was downloaded |
| `POST /servers/{id}/mods/install` | `server.mods.manage` | Plan ID and hash; plans expire after 15 min |
| `PUT /servers/{id}/mods/{mid}/enabled`, `/label` | `server.mods.manage` | |
| `DELETE /servers/{id}/mods/{mid}` | `server.mods.manage` | Also the BepInEx pack |
| `POST /servers/{id}/mods/reconcile` | `server.mods.manage` | |
| `GET /servers/{id}/members` | `server.users.view` | |
| `PUT, DELETE /servers/{id}/members/{uid}` | `server.users.manage` | Section 9 rules. Needs `If-Match` with the version last seen, as does `/users/{uid}/grants` |
| `GET, POST, DELETE /servers/{id}/invites[/{iid}]` | `server.users.manage` | |
| `GET /servers/{id}/logs?before=&q=&level=&source=` | `server.console.view` | Plain-text search in rotated logs, bounded. Not built yet; the console searches the lines it holds |
| `GET /servers/{id}/stats` | `server.view` | Up to one hour of samples |
| `GET /audit`, `/servers/{id}/audit` | `audit.view`; `server.audit.view` | 50 at a time with `before`; `group` filters. IP addresses only in the panel-wide list |
| `GET /healthz`, `/readyz` | loopback | No sensitive detail |

Changing the settings password without `server.secrets.view` is allowed: it is write-only. Answers never contain it, and a draft sent without one keeps the password as it is.

### SSE

| Stream | Scope | Events |
|---|---|---|
| `GET /servers/{id}/events` | `server.view` | `server`, `stats` |
| `GET /servers/{id}/console/stream?source=&after=` | `server.console.view` | `lines`, `gap` |
| `GET /events` | session | `servers`, `access` |

```text
id: 7:104857
event: lines
data: {"lines":[{"cursor":"7:104857","at":1798070400000,"source":"server","level":"INFO","text":"Game server connected"}]}

event: stats
data: {"sample":{"at":1798070400000,"cpuPercent":63.4,"memoryBytes":3221225472,"cgroupMemoryBytes":4080218931},"host":{…}}
```

- `server` holds the whole server (state, notices, players, current operation) after every change, and `servers` the whole list. So a reconnect needs no replay, and the page never merges partial updates.
- The console resumes from `Last-Event-ID`, or from `after=` when the page opens a new stream itself; if that data has rotated away it sends `gap`.
- Send a heartbeat comment every 15 s. Allow 12 streams per session; one more ends the oldest, because the panel only notices a closed page at the next write. Refusing the new one would leave a page that was reloaded twice without live data.
- Console history and live lines share one stream, so the client never merges two sources.
- Viewers read the shared buffer, so a slow client costs no memory and never blocks the tailer. It gets a `gap`.
- A page in the background closes its streams and picks them up again when it is shown. Browsers allow only 6 connections per site without HTTP/2, so forgotten tabs would otherwise block the panel.
- `at` is the time the panel read the line. The original game timestamp stays in `text`.

---

## 12. Security and deployment

### Trust boundaries

| Threat | Control |
|---|---|
| Internet to panel | Loopback bind, TLS proxy, rate limits, sessions, CSRF |
| Internet to SFTP | Generated passwords, login limits, no shell or forwarding, per-operation checks |
| Sub-admin to more access | Section 9 rules, service-layer checks, access matrix test |
| Malicious mod to panel | Separate user, sandboxed unit, symlink-safe file layer |
| Malicious mod to another server | Per-instance bind mount hides other servers' files. **Residual risk:** instances share a UID, so a determined mod may still reach a sibling process. State this in the docs; per-server UIDs are post-v1 |
| Compromised panel to root | No sudo, no setuid, narrow polkit rule, root-owned unit and launcher files |

### Web controls

- **Bind:** default `127.0.0.1:8420`. Any non-loopback bind requires `allowInsecureBind: true` and logs a warning.
- **Proxy headers:** ignored unless the peer is in `trustedProxies`. The public origin is configured, never taken from `Host`.
- **Passwords:** Argon2id (start at 64 MB, 3 iterations; tune on the host), no minimum length (removed by the owner on 2026-12-26; it was 12). Refuse common passwords, ones containing the username, and ones with fewer than 5 different characters. Limit concurrent hashes so logins cannot exhaust memory. Unknown users still incur a hash.
- **Sessions:** 256-bit random ID, stored hashed. Cookie `__Host-cato`, `Secure; HttpOnly; SameSite=Strict; Path=/`. 12 h idle, 7 days absolute.
- **Two-factor:** optional TOTP, turned on by each user under *Your account*. When it is on, no session exists until the code is accepted. Suggest it, once and dismissibly, to anyone who can manage mods or users. The Access tab shows who has it on. Accept one 30 s step either side; reject a reused step. A challenge lasts 5 minutes and allows 5 attempts. Issue 10 single-use recovery codes, stored hashed.
- **Lost authenticator:** an admin can reset a sub-admin's two-factor, which ends all their sessions. Only `ctl reset-2fa` over SSH can reset an admin. All resets are audited.
- **Recent sign-in required:** changing permissions, creating invites, revealing the server password, creating an SFTP password, changing two-factor, and deleting a server.
- **CSRF:** `X-CSRF-Token` on every state-changing call plus an exact `Origin` check. Login and invite acceptance also check `Origin`.
- **Client address:** Caddy sets the forwarded address and the daemon trusts it only from loopback. Test that a visitor cannot spoof it to avoid limits.
- **Rate limits:** login 5/min per IP and progressive delay per account, without a permanent lockout. Invites 10/min per IP; mod plans 10/min per user; general 300/min per user.
- **Headers:** strict CSP without inline script, `frame-ancestors 'none'`, `nosniff`, `Referrer-Policy: no-referrer`. HSTS is set at the proxy.
- **Secrets:** a `Secret` type whose `toString()` is `********`. A log filter also removes known secret values from panel logs, console lines, previews and SteamCMD output.
- The password is a process argument, so it is visible to root and to users allowed to read that process. Document this; Valheim offers no documented alternative.

### Panel unit and polkit

```ini
# deploy/systemd/catopanel.service
[Unit]
Description=CatoPanel daemon
After=network.target

[Service]
Type=exec
User=catopanel
Group=catopanel
SupplementaryGroups=valheim
UMask=0007
# Written by the installer: which Java to use.
EnvironmentFile=-/etc/catopanel/java.env
# Enough for many servers and viewers. Running out ends the panel, and systemd starts it again. Games are not affected.
Environment=JAVA_OPTS="-Xmx512m -XX:+ExitOnOutOfMemoryError"
ExecStart=/usr/lib/catopanel/daemon/bin/daemon --config /etc/catopanel/catopanel.yaml
Restart=on-failure
RestartSec=5
# A wrong config does not get better by trying again.
RestartPreventExitStatus=64 78
# What Java answers when it is asked to stop.
SuccessExitStatus=143
NoNewPrivileges=yes
CapabilityBoundingSet=
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectClock=yes
ProtectHostname=yes
ProtectKernelLogs=yes
ProtectKernelModules=yes
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictNamespaces=yes
RestrictRealtime=yes
RestrictSUIDSGID=yes
LockPersonality=yes
SystemCallArchitectures=native
ReadWritePaths=/var/lib/catopanel /srv/catopanel /var/log/catopanel

[Install]
WantedBy=multi-user.target
```

```javascript
// deploy/polkit/50-catopanel.rules
polkit.addRule(function (action, subject) {
  if (action.id !== "org.freedesktop.systemd1.manage-units" ||
      subject.user !== "catopanel") return polkit.Result.NOT_HANDLED;
  var unit = action.lookup("unit") || "";
  var verb = action.lookup("verb") || "";
  var ours = /^catopanel-(server|steamcmd)@[a-z0-9]{12}\.service$/.test(unit);
  var allowed = ["start", "stop", "restart", "reset-failed", "kill"].indexOf(verb) !== -1;
  return ours && allowed ? polkit.Result.YES : polkit.Result.NOT_HANDLED;
});
```

M0 proved this rule: the panel user can control its own units and nothing else we tried. New folders also inherit the shared group with `RestrictSUIDSGID` on.

**Required packages:** `lib32gcc-s1`, `libatomic1`, `libpulse0`, `libstdc++6`, `polkitd`, and `libpulse-mainloop-glib0`. Without the last one, crossplay appears to start but never gets a join code. `ctl doctor` checks for it, and `libParty.so` in a log raises a clear error.

### Upgrades

- Before a new version changes a SQLite database that is in use, the daemon copies it to `backups/before-<version>.db`. An existing copy is never overwritten. PostgreSQL has no such copy; the guide asks for `pg_dump`.
- A version refuses a database that a newer one has changed: exit 78, no restart loop.
- Exit 64 (wrong use) and 78 (wrong config) are not tried again by systemd.
- `/healthz` and `/readyz` answer only on the machine itself, so `ctl doctor` checks the public address with `/api/v1/auth/me`.

### Configuration

```yaml
server:
  bind: 127.0.0.1
  port: 8420
  publicOrigin: https://panel.example.com
  trustedProxies: [127.0.0.1]
  allowInsecureBind: false
database:
  url: jdbc:sqlite:/var/lib/catopanel/panel.db
security:
  keyFile: /etc/catopanel/secret.key  # made by ctl create-key; encrypts stored passwords and two-factor secrets
sftp:
  enabled: true
  bind: 0.0.0.0
  port: 5658
  publicHost: panel.example.com       # default: the host in publicOrigin
  hostKeyFile: /var/lib/catopanel/sftp_host_key  # made on the first start
limits:
  minFreeDiskGb: 5
retention:
  auditDays: 180
  consoleRotations: 5
paths:
  reservedPorts: /etc/catopanel/reserved-ports  # these ports are never given to a new server
thunderstore:
  enabled: true
```

Proxy examples must disable buffering for SSE paths, raise the read timeout, and match the upload limit.

### Production host

Specific facts about the owner's host live in `DOCS/private/HOST.md`, which git ignores. Refer to the host only as SSH alias `cato-host`. Keep its address, domains, service list, ports, world names, server IDs and security settings out of the repository, issues and commit messages.

What the design must handle, learned from read-only inspection:

- The host already runs PufferPanel, other games and web services. Memory is shared, so check headroom before starting a second copy of any server.
- Java 21, SteamCMD, its 32-bit libraries and Caddy may already be installed. Reuse them. Do not assume Node or PostgreSQL: ship a built frontend and use SQLite.
- Do not assume a default-deny firewall. The loopback bind is essential, and M9 verifies it from outside.
- PufferPanel 3.0.9 runs its games in one systemd unit with `KillMode=control-group`, so **restarting PufferPanel stops its games.**
- 1.0 worlds are folders (`worlds_local/<world>/` with `_main.<n>.fwl2` and `.chunk` files). Copy the whole folder.
- Mod configs may contain webhook URLs. Redaction must cover them.

**Panel access:** public HTTPS on its own subdomain, through the existing Caddy. The daemon stays on `127.0.0.1:8420`.

```caddyfile
panel.example.com {
    request_body {
        max_size 2GiB
    }
    header Strict-Transport-Security "max-age=31536000"
    reverse_proxy 127.0.0.1:8420
}
```

- Use a dedicated subdomain, not a path on an existing site, so cookies and scripts stay separate from other services.
- Certificate logs make the subdomain public, so do not rely on it being hard to guess.
- The sign-in page shows no version, server names or user names, and gives the same error for a wrong user or password.
- Fast shutoff: remove this site and reload Caddy. Game servers keep running.

**Installer rules**

- Show all planned changes and ask before making them. Create only CatoPanel's own users, paths, units and polkit rule.
- Never edit `/var/lib/pufferpanel`, `/etc/pufferpanel` or existing units. Never run `apt upgrade`, and never restart unrelated services.
- Treat ports in PufferPanel definitions as reserved, even when the server is stopped.
- Never edit the proxy. Print the site block and the commands that validate and reload Caddy, for the operator to run.
- Stop if a user `valheim` with another home folder exists: it belongs to something else.
- Keep `needrestart` from restarting other services after a package is installed.
- A second run with nothing to do changes nothing and says so.
- An upgrade keeps the version before it. `install.sh --rollback` puts that back, and the database copy too if the new version had changed the database.
- Print firewall commands for the operator to run; do not change the firewall.
- `ctl doctor` reports weak SSH settings, such as password login for root, as advice only.

**Ports:** Valheim uses UDP `port` and `port + 1` on the Steam backend. Crossplay uses a relay and needs no forwarding. The panel port must never be opened publicly. SFTP uses TCP 5658, unless it is turned off. If the panel's DNS goes through a proxy such as Cloudflare, SFTP needs a direct hostname.

---

## 13. Failure modes

| Failure | Expected behaviour | Proof |
|---|---|---|
| Panel crashes while servers run | Servers unaffected; state recovered on restart | L |
| Child process outlives the server | `KillMode=mixed` clears the cgroup; start refuses until empty | L |
| Server ignores SIGINT | SIGKILL at 150 s; shown as an unsafe stop | L |
| Crash loop | Growing delay up to 300 s, then `CRASHED` after 6 starts in an hour; manual start resets | L |
| Stop pressed during backoff | Pending restart cancelled, stays stopped | L |
| Host reboot | Only `desired_state=RUNNING` servers return | L |
| Two admins act at once | One proceeds, the other gets `409` | I |
| Port taken by another process | Start refused, naming the port | I |
| Preset placed after modifiers | Impossible by construction; golden and property tests | U |
| Quotes, `$()`, newlines in names | Literal argument or validation error, never executed | U, L |
| Preview goes stale before apply | `409`, new preview required | I |
| Server crashes after apply, before a restart | Comes back with the old settings; badge stays | L |
| Launch file missing or damaged | Exit 64/65, no restart loop; the next start from the panel writes it again | L |
| SteamCMD interrupted, disk full or lock held | Start blocked, raw error shown, repair offered | I, L |
| SteamCMD exits 0 with partial files | Manifest and binary checks mark it failed | I |
| Game update breaks BepInEx | Warning and a Vanilla start option | M |
| Pack changes its Doorstop variables | Pack unrecognised; BepInEx runner blocked | U |
| Crash or full disk during a config write | Old file intact; temp file cleaned on startup | I |
| Game edits a list while an admin does | `409` and three-way view | I |
| Malformed `.cfg` | Raw mode only; bytes unchanged | U |
| First permitted-list entry | Explicit lock-out confirmation | E |
| Zip-slip, symlink entry, zip bomb | Rejected before extraction; quarantine cleaned | U, I |
| Mod swaps a directory for a symlink mid-write | `SafeRoot` refuses; nothing outside the root changes | L |
| User without mod rights uploads or renames to a `.dll` | Refused in the browser and over SFTP, audited | I |
| SFTP connection drops mid-upload | Old file intact; temp file removed | I |
| Account password tried over SFTP | Refused | I |
| Access removed with an SFTP session open | Session closed within 5 s; next operation refused | I |
| SFTP password guessing | Limited per IP and audited; no account lockout | I |
| World files changed while the server runs | Refused, saying the server must be stopped | I |
| Crash halfway through a mod install | The next panel takes the half change back. Tested at every single rename | I |
| Thunderstore or Hexium down or malformed | Clear error; installed mods and zip upload unaffected | I |
| Thunderstore down while a server is created | Game install kept; retry or start without mods offered | I |
| Sub-admin grants themselves more | `403`, audited | I |
| Password stolen, two-factor on | Sign-in stops at the code step; attempts limited and audited | I, E |
| Password stolen, two-factor off | Not prevented (accepted risk, D17). The user can see and end sessions; the audit log shows the address | I |
| Two-factor code replayed or guessed | Rejected; challenge ends after 5 attempts | I |
| Phone lost | Recovery code, admin reset, or `ctl reset-2fa` for an admin | I |
| Access revoked with console open | Stream closes within 5 s | I |
| Crossplay library missing | Clear error naming the package, not a healthy status | I, L |
| Start pressed during an update, or update during play | Second action refused; first unaffected | L |
| Unknown world key or value | Rejected by the compiler with a suggestion | U |
| Split UTF-8, partial line, `\r` progress, ANSI colour | Rendered correctly, same as a terminal | U |
| HTML or script in a player name | Shown as text | U, E |
| Console reopened or reconnected | No missing, repeated or reordered lines | I, E |
| Log flood or slow browser | Bounded memory; `gap` shown | I |
| Database locked or full | Mutation refused before touching files | I |

**Proof:** U unit, I integration, L real Linux with systemd, E browser, M manual with real Valheim.

---

## 14. Milestones

Work in order. One milestone per Claude Code session, committed straight to `main`. **Do not tick a box without the evidence it names**, and store captures under `contracts/fixtures/` or `DOCS/evidence/`.

**Working rules for Claude Code**

- Read sections 1 and 2 and the sections linked by the milestone before editing.
- Write the listed failure tests first. Do not weaken a test to pass a gate.
- Facts marked *unknown* are resolved by M0 fixtures, not by assumption. If a fixture contradicts this plan, update the plan in the same change.
- `./gradlew check` and frontend checks must pass before a milestone ends.

**Environments**

| Where | Used for |
|---|---|
| Windows workstation (JDK 25, Node 24) | Editing, unit, integration and browser tests |
| `cato-test`: Ubuntu 24.04 in WSL2 on the same workstation | All `L` gates and every crash, kill and symlink test |
| `cato-host` (production) | Read-only checks until M9. **Never run gates here:** it carries live worlds and other services |

The workstation was checked on 2026-12-24: WSL 3.0.5, 8 cores, 32 GB RAM (19 GB free), 117 GB free on C:.

| Installed 2026-12-24 | `cato-test` |
|---|---|
| Ubuntu | 24.04.5 |
| Kernel | 6.18.58.1 (WSL2) |
| systemd | 255.4-1ubuntu8.17 |
| polkitd | 124-2ubuntu1.24.04.4 |
| glibc | 2.39 |
| cgroup | v2 |

systemd reports `running` with no failed units, and a basic sandboxed unit works. The default user `cato` has passwordless sudo, which is for this test system only. To recreate it:

```powershell
wsl --install Ubuntu-24.04 --name cato-test --no-launch
wsl -d cato-test -- systemctl is-system-running    # running, or degraded with a known cause
```

- Match `cato-host`: Ubuntu 24.04, systemd 255, polkit 124. Confirm versions before relying on a result.
- Clone the repo inside the Linux filesystem. Under `/mnt/x`, permissions, locks and atomic renames behave differently and would invalidate tests.
- Keep a `cato-test` shell open during long tests; WSL can stop an idle distribution even when services are running.
- Simulate a reboot with `wsl --shutdown`. This also stops Docker Desktop.
- Use the WSL IP address to join a test server from Windows; UDP is not forwarded through `localhost` in the default network mode.
- Never copy live passwords, webhooks or player IDs into it.
- **Limits:** WSL uses Microsoft's kernel, not Ubuntu's, so sandbox, AppArmor, cgroup and performance results are repeated as non-destructive checks at the start of M9, using a fake server under CatoPanel's own units.

### M0: Prove host and game assumptions

Runs in `cato-test`. Throwaway scripts only.

- [x] Install app 896660 with SteamCMD; capture success and failure output.
- [x] Capture vanilla, crossplay and BepInEx logs for start, ready, save and stop.
- [x] Capture join, leave and death lines with a real player. Redact IDs and IPs.
- [x] Measure the delay from game output to `console.log`, vanilla and BepInEx. No PTY relay needed.
- [x] Compare cgroup CPU and memory with `top`.
- [x] Install `cato-test` and record its versions.
- [x] Time SIGINT shutdown and confirm the save; compare SIGTERM. Small worlds only.
- [x] Test world rules, presets, `-resetmodifiers` and undocumented keys. Record what persists.
- [x] Confirm with a player: live list changes and in-game ban writes. Only Steam IDs were available; `V_` and `Xbox_` were not seen in this session.
- [x] Prove the units: sandbox with Mono and BepInEx, polkit allow and deny, group inheritance, backoff, start limit, locks.
- [x] Update this plan with the results.
- [x] **Accept:** no *unknown* item that affects M2 or M4 remains unresolved.

### M1: Skeleton and contracts

- [x] `git init`, `.gitignore`, Gradle modules, version catalog, dependency locking, frontend scaffold.
- [x] `openapi.yaml` for auth and servers; generated TypeScript; drift check.
- [x] Ktor app with problem responses, request IDs, health checks and static SPA hosting.
- [x] Flyway baseline and Exposed tables; repository tests on SQLite and PostgreSQL.
- [x] `testkit` fake server: readiness line, log flood, ignore SIGINT, spawn child, crash on demand.
- [x] Mead Hall tokens, fonts and base components, with an automated contrast check.
- CI on GitHub was removed on 2026-12-26 at the owner's request: it failed on every push, and the cause was not looked into. All checks run locally. Nothing scans the libraries for known holes any more, so do that by hand before a release.
- [x] **Accept:** a clean clone builds; schema and Exposed definitions match; no dependency below its pin.

```bash
./gradlew clean check
npm --prefix frontend ci && npm --prefix frontend run check && npm --prefix frontend run build
./gradlew :daemon:run --args="--config dev.yaml"   # then: curl -f http://127.0.0.1:8420/healthz
```

Built 2026-12-25. Results:

- A clean copy of the committed files builds and passes on `cato-test`: 48 backend tests (9 of them run on both databases) and 15 frontend tests. Ten browser test runs on the workstation: 9 pass, 1 is phone-only and skipped on desktop.
- PostgreSQL tests use an embedded PostgreSQL 18, so they need no Docker. The fake server's tests run on Linux only.
- `checkPins` fails the build when any lockfile holds a pinned library below its catalog version. After changing a version, run `./gradlew resolveAll --write-locks`.
- TypeScript 7 does the type check. `openapi-typescript` still needs the TypeScript 5 library, so both are installed, with 7 under the name `typescript-7`. Linting uses `oxlint`, because `typescript-eslint` does not support TypeScript 7.
- `/components` in `npm run dev` shows every base component. It is not in the production build.

### M2: Launch compiler

- [x] Model, validator, compiler, diff, impact classes and launch-file codec in `core`.
- [x] Golden files for vanilla, BepInEx, crossplay, every preset, modifier and key.
- [x] Property tests: same input gives same bytes; map order is irrelevant; preset precedes modifiers; codec round-trips; secrets never appear in redacted output.
- [x] Injection corpus: quotes, `$()`, backticks, Unicode, leading `-`, NUL, newlines.
- [x] **Accept:** all documented values covered; `cato-launch` passes the corpus to a fake binary byte-for-byte.

```bash
./gradlew :core:test --tests '*launch*'
bash deploy/bin/test-cato-launch.sh
```

Built 2026-12-25. Results:

- The expected files in `contracts/fixtures/launch/` are used twice: the core tests compare the compiler with them, and `test-cato-launch.sh` feeds the same files to the real launcher. That script needs Linux; run it on `cato-test`.
- **Two launcher faults fixed.** A missing launch file gave exit 1, which systemd retries, instead of 65. A cut-off file started the server without its last argument; files now need the `Z:` end record.
- **Checked with the real server** (1.0.32 on `cato-test`, under the systemd unit): BepInEx with crossplay and every kind of rule, and a server named `<$(touch pwned)>`. `/proc/<pid>/cmdline` equalled the compiled arguments, and the log showed the reset, then the preset, then the modifiers.
- **With `-public 0` the game enforces no password rule.** It started with 4 characters, and with a password contained in the server name or equal to the world name. The panel's own check is the only one there. The rule was not tested with `-public 1`.
- `-backups 0` starts normally. Whether it stops all backups was not checked.

### M3: Users, sessions and permissions

- [x] `ctl create-owner` and `reset-password`; login, logout, sessions, CSRF, rate limits.
- [x] Scopes, grant rules, role presets, invites, member management and audit writer.
- [x] Optional two-factor: turn on, turn off, verification, recovery codes, resets and recent sign-in checks.
- [x] Sign-in, Your account, Users (called *People* on screen) and Access screens.
- [x] Table-driven test that every route is listed with a scope; an unlisted route fails the build.
- [x] Log redaction before any secret is stored: an unhandled error currently logs its full message, and a database error message can contain the values being written.
- [x] Tests for all eight rules in section 9, including concurrent removal of the last two admins.
- [x] **Accept:** with two-factor on, no session exists before the code is accepted; with it off, password sign-in works; an invited Moderator can edit lists, cannot see settings, and loses access within 5 s of removal.

```bash
./gradlew :core:test --tests '*access*' :daemon:test --tests '*AccessMatrix*' --tests '*Csrf*' --tests '*Invite*' --tests '*TwoFactor*'
npm --prefix frontend run e2e -- access.spec.ts
```

Built 2026-12-25. Results:

- The list, settings and stream routes arrive in M4 to M6, so the Moderator gate was tested on the scope check and the stream guard that those routes must use, not through finished screens. The guard re-checks every 3 s. **M4, M5 and M6 must repeat it on the real routes.** Rule 7 (the applier's rights) belongs to M5 and is not built.
- The route test compares every built route with `x-scope` and `x-recent-sign-in` in the contract, and lists the server routes M4 still has to build. Each route is also called by someone with every other scope, and by someone with only its own.
- Two admins removing each other at the same moment leaves one, 25 times in a row on SQLite and on PostgreSQL.
- Browser tests use a real panel with made-up people (`:daemon:e2eServer`), on desktop and at 360 px. The ten-minute limit on a recent sign-in is tested in the backend; the browser test starts from a made-up first refusal.
- A change to access based on an old version is refused, so two people editing the same access cannot undo each other.
- **Found by running the browser tests on Linux:** signing out could leave a blank page, because a screen redrew just before its parent knew nobody was signed in. Screens now get the user from their parent. An expired session also showed an error in a dialog instead of the sign-in page. Both have tests that failed first.
- Argon2id results match the reference value and Node's own implementation. Time per sign-in on `cato-host` is unknown; measure it in M9.
- Not tested: a real phone, a real authenticator app scanning the QR code, a screen reader, Firefox or Safari.

### M4: Lifecycle and SteamCMD

- [x] `Supervisor` interface with systemd and fake implementations; operations, mutex and startup reconciliation.
- [x] SteamCMD runner with lock, progress, verification and repair.
- [x] Console pipeline: tailer, buffer, rotation, SSE replay and resume, worker parser, colour rendering.
- [x] Resource sampler, one-hour history, live graphs and log-derived player status.
- [x] Create-server flow, Overview and console drawer.
- [x] Newest BepInEx pack on every new server by default (D20): Thunderstore client for one package, archive inspector with the malicious-zip corpus, contract check, pack install and retry. Moved here from M7. Writes go through a first version of `SafeRoot`, which M6 extends.
- [x] **Accept:** all lifecycle and SteamCMD rows in section 13 pass; a panel restart leaves the server's PID unchanged and the console resumes without loss; a new server starts with the newest pack loaded, and a failed pack download leaves a server that can be retried or started as Vanilla; graphs agree with `top` within 10% under steady load. Results: [evidence/m4/RESULTS.md](evidence/m4/RESULTS.md).

```bash
./gradlew :host:test :daemon:test
sudo ./gradlew :daemon:linuxTest        # the real daemon, units and polkit rule, with a fake server
sudo CATO_LIVE_TESTS=1 ./gradlew :daemon:linuxTest   # also installs the real game and pack
npm --prefix frontend run e2e:built     # browser tests on the built files with the real headers
systemctl show -p MainPID catopanel-server@<id>; systemctl restart catopanel; systemctl show -p MainPID catopanel-server@<id>
```

### M5: Settings workflow

- [x] Draft, preview and apply endpoints with revision, HMAC and acknowledgement checks.
- [x] Settings forms, review screen, badges and password reveal.
- [x] **Accept:** the running process's `/proc/<pid>/cmdline` equals the applied `argv`; a stale preview is refused; no password in API responses, audit rows or panel logs. Results: [evidence/m5/RESULTS.md](evidence/m5/RESULTS.md).

```bash
./gradlew :daemon:test --tests '*Settings*' --tests '*Redaction*'
npm --prefix frontend run e2e -- settings.spec.ts
```

### M6: Safe files, lists and configs

- [x] `SafeRoot` with adversarial tests, including a concurrent symlink-swap test on Linux.
- [x] Lossless list and `.cfg` parsers with round-trip and fuzz tests.
- [x] `FilePolicy` with a table-driven test of every area, scope and operation, including rename tricks.
- [x] Players and config editors; conflict view; edit history.
- [x] File browser: edit, create, upload, download, rename, move, delete, folder zip and extract.
- [x] **Accept:** untouched files round-trip byte-for-byte; no test can read or write outside a root; killing the daemon mid-write never leaves a partial file. Results: [evidence/m6/RESULTS.md](evidence/m6/RESULTS.md).

```bash
./gradlew :core:test --tests '*lists*' --tests '*cfg*'
./gradlew :host:test                    # on cato-test; Windows skips the symlink tests
npm --prefix frontend run e2e -- players.spec.ts configs.spec.ts files.spec.ts
```

### M6b: SFTP

- [x] SFTP server on `SafeRoot` and `FilePolicy`; host key, login limits, session closing and audit.
- [x] Password create, replace and remove; connection details in the Files tab.
- [x] Run the M6 `FilePolicy` table over SFTP too, so both routes give the same answers.
- [x] **Accept:** WinSCP, FileZilla and OpenSSH `sftp` can browse, upload, resume, rename and delete on `cato-test`; shell, exec, SCP and forwarding are refused; the account password is refused; removing access closes the session within 5 s. Results: [evidence/m6b/RESULTS.md](evidence/m6b/RESULTS.md).

```bash
./gradlew :host:test :daemon:test --tests '*Sftp*' --tests '*FilePolicy*'
sftp -P 5658 <user>.<id>@<cato-test ip>
ssh -p 5658 <user>.<id>@<cato-test ip> id        # must fail
```

### M7: BepInEx and mods

- [x] Layout mapping and dependency resolver, using the archive inspector from M4.
- [x] Rest of the Thunderstore client (versions, dependencies) against recorded responses, plus one opt-in live test.
- [x] Pack update and removal; mod install, update, enable, disable, remove and reconcile.
- [x] Mods screen with plan review, code-execution notice and client labels.
- [x] **Accept:** on real Valheim 1.0+, install the pack and one mod, confirm both in the log, disable the mod, return to Vanilla and confirm no Doorstop variables remain. Injected failure at each install phase leaves the old version working. Results: [evidence/m7/RESULTS.md](evidence/m7/RESULTS.md).

```bash
./gradlew :core:test --tests '*mods*' :daemon:test --tests '*Mod*'
CATO_LIVE_TESTS=1 ./gradlew :host:test --tests '*ThunderstoreLive*'
tr '\0' '\n' < /proc/<pid>/environ | grep -E 'DOORSTOP|LD_'
```

### M8: Hardening and release

- [x] Idempotent `install.sh` and conservative `uninstall.sh` that never deletes worlds; `ctl doctor`.
- [x] Panel upgrade and rollback instructions, including a copy of the database before migration.
- [x] Proxy examples, firewall notes, security notes and an operator guide.
- [x] Audit screens, accessibility pass, 360 px pass, and full failure-matrix run.
- [x] Load check: 100,000 log lines per minute, 10 viewers, stable daemon memory.
- [ ] **Accept:** a person following only the guide reaches a joinable server on a clean Ubuntu 24.04 machine, invites a sub-admin, survives a reboot and upgrades the panel without disconnecting players. Every step passed when Claude Code followed the guide; a person has not done it yet. Results: [evidence/m8/RESULTS.md](evidence/m8/RESULTS.md).

```bash
./gradlew clean check :daemon:installDist && npm --prefix frontend run e2e
npm --prefix frontend run build && ./gradlew release  # build/release/catopanel-<version>.tar.gz
sudo ./install.sh && sudo ./install.sh                # in the unpacked release; the second run makes no changes
sudo catopanel doctor
systemd-analyze security catopanel.service catopanel-server@<id>.service
ss -ltnp | grep 8420                                  # loopback only
```

### M9: Install on `cato-host`

Each step on the host needs the owner's go-ahead.

- [x] Preflight: memory, disk, ports, versions and conflicts. No changes. Done on 2026-12-26; `doctor` reports nothing wrong after the install.
- [ ] Security review of the sign-in, permission, upload, file and SFTP code. Fix every high finding. The owner chose to go public before this review, on 2026-12-26, so it is the first thing still to do.
- [x] Install beside PufferPanel, and create the owner. Done on 2026-12-26, and upgraded once to 0.1.1 in 6 s; PufferPanel and its game kept their processes.
- [x] Owner points a subdomain at the host. Add the Caddy site, validate, reload, and confirm existing sites still work. Done on 2026-12-26. The record must not go through Cloudflare's proxy; the guide says why.
- [x] Confirm from an outside machine that 8420 is unreachable on the public address. Done on 2026-12-26.
- [ ] Invite one sub-admin from an outside network and test their limits.
- [ ] SFTP is on (the owner asked for it on 2026-12-26). The port answers from outside; still to test as the sub-admin.
- [ ] Repeat the sandbox, polkit, cgroup and console checks with the fake server. Start and stop only CatoPanel's own units.
- [ ] **Accept:** the owner creates a server in the panel, joins it and sees it survive a panel restart; the sub-admin can do what their role allows and no more; other services show unchanged start times.

Moving existing worlds is not part of this milestone (D21). The guide says how to upload one. The same world must never run in both panels at once.

```bash
ssh cato-host 'systemctl show -p ActiveEnterTimestamp pufferpanel caddy docker'   # same before and after
ssh cato-host 'caddy validate --config /etc/caddy/Caddyfile'
ssh cato-host 'ss -lunp | grep valheim_server'                                    # one process per port
```

---

## 15. Open points

| Item | Default until resolved | Resolved by |
|---|---|---|
| PlayStation and Switch ID formats | Warn, allow | A console player's log |
| Stop timeout on large worlds | 150 s | Real worlds, at M9 |
| Password optional for private servers | Required | Owner, after v1 |
| Separate UID per server | Shared `valheim` user | Owner, if servers have mutually untrusted admins |
| Backup and restore phase | Not in v1 | Separate plan |
| Project license | None chosen | Owner, before publishing |

---

## 16. Evidence

Checked 2026-12-24. **Direct** means the primary file, API or source was read. **Secondary** means a third party's account, to be confirmed in M0.

| Claim | Level | Source |
|---|---|---|
| Launch flags, values, preset order, list format, CTRL+C, ports | Direct | [Iron Gate dedicated server guide](https://valheimgame.com/support/a-guide-to-dedicated-servers/) (page dated April 2024) |
| BepInEx pack 5.4.2360 layout and environment | Direct | [Package page](https://thunderstore.io/c/valheim/p/denikson/BepInExPack_Valheim/); archive inspected |
| Package metadata endpoint, categories, index size | Direct | [Thunderstore API response](https://thunderstore.io/api/experimental/package/denikson/BepInExPack_Valheim/) |
| Permission model and license | Direct | [PufferPanel source](https://github.com/PufferPanel/PufferPanel) |
| File browser and SFTP behaviour | Direct, by reading code; not run | PufferPanel `Files.vue`, `Sftp.vue`, `sftp/*.go`, `oauth2/ssh.go` at `4973934` |
| SFTP memory exhaustion (CVE-2026-94029) fixed in MINA SSHD 2.20.0 | Secondary | [Advisory](https://www.openwall.com/lists/oss-security/2026/09/29/36), [Red Hat](https://access.redhat.com/security/cve/CVE-2026-94029) |
| Library versions | Direct | Maven Central, Gradle and npm registries |
| Console and stats behaviour, and the two defects | Direct, by reading code; not run | PufferPanel `servers/tty.go`, `servers/server.go`, `tracker.go`, `cache.go`, `Console.vue`, `consoleWorker.js`, `Stats.vue` at `4973934` |
| 1.0 world folder, `V_` IDs, readiness line, mod environment, log format, host facts | Direct | Read-only SSH inspection of `cato-host`, Valheim 1.0.32 |
| 1.0 documented flags and list format | Direct | Manual shipped with the 1.0.32 server |
| Undocumented flags and key names | Direct, tested in M0 | Strings in `assembly_valheim.dll` 1.0.32 |
| Console players cannot mod; old worlds convert on first load | Secondary | [Host Havoc 1.0 notes](https://hosthavoc.com/blog/valheim-1-0-update-server-owners) |
| Ktor fixes in 3.6.1 and 3.6.2 | Secondary | [CVE-2026-123318](https://stack.watch/vuln/CVE-2026-123318/), [CVE-2026-142046](https://stack.watch/vuln/CVE-2026-142046/), [CVE-2026-142049](https://stack.watch/vuln/CVE-2026-142049/) |
| SIGTERM may skip the save | Secondary, anecdotal; not reproduced in one test | Community systemd units |
| Meaning of SteamCMD `0x202` and `0x602` | One cause of each reproduced in M0; others disputed | [LinuxGSM](https://docs.linuxgsm.com/steamcmd/errors) |
| Exposed 1.x package names | Direct for the namespace, via JetBrains docs | [Exposed migration guide](https://www.jetbrains.com/help/exposed/migration-guide-1-0-0.html) |
