# CatoPanel: Agent Guide

CatoPanel is a self-hosted control panel for Valheim dedicated servers on one Linux host. Kotlin/Ktor daemon, React/TypeScript frontend, systemd for game processes.

**[DOCS/DEVPLAN.md](DOCS/DEVPLAN.md) is the source of truth.** This file covers how to work here. If the two disagree, follow the plan and fix this file.

## Before you start

1. Read DEVPLAN sections 1 (locked decisions) and 2 (non-goals), then the milestone you are working on and the sections it uses.
2. Work on one milestone at a time, in order.
3. Do not reopen a locked decision or add a non-goal without the owner's agreement.
4. Milestone checkboxes show progress. If the code disagrees with them, trust the code and correct the plan.

## Where things run

| Environment | Use | Rule |
|---|---|---|
| Windows workstation | Editing, unit, integration and browser tests | |
| `cato-test` (Ubuntu 24.04, WSL2) | Linux gates; crash, kill and symlink tests | Disposable. Clone inside the Linux filesystem, not `/mnt/x` |
| `cato-host` (production) | Read-only checks until M9 | **Live servers with real players** |

Stop test servers and build daemons as soon as a test is done, then run `wsl --terminate cato-test`. Do not leave them using the owner's PC.

### Production rules

- Never run tests on `cato-host`, or start, stop, restart, install, edit or delete anything there, unless the owner approves that specific action.
- Never restart PufferPanel: it stops every game it started. Never modify `/var/lib/pufferpanel` or `/etc/pufferpanel`.
- This repository is public. Host-specific facts go only in `DOCS/private/`, which git ignores.
- Mask passwords, tokens, webhooks, player IDs and IP addresses in any output you read or save.

## Layout

| Path | Content |
|---|---|
| `contracts/` | `openapi.yaml` (API source of truth) and test fixtures |
| `core/` | Pure Kotlin logic. No Ktor, database, file or process access |
| `host/` | Linux adapters: systemd, SteamCMD, files, SFTP, logs, stats, Thunderstore and Hexium |
| `daemon/` | Ktor app, auth, routes, services, database, migrations |
| `ctl/` | Admin command line |
| `frontend/` | React app |
| `deploy/` | systemd units, polkit rule, launchers, proxy examples, installer |
| `DOCS/GUIDE.md` | For the person who runs the panel. Keep it true when a command, path or screen changes |
| `testkit/` | Fake Valheim server and fake supervisor |

`daemon/servers/` runs the servers: `Lifecycle` (operations), `Monitor` (live state), `ConsoleLog` (shared log buffer), `Mods` (mod changes, each a journalled list of renames). `testkit/linux/` installs the working tree on `cato-test`.

## Commands

To run the panel locally, build the frontend and copy `deploy/config/dev.example.yaml` to `dev.yaml` in the repository root. That file says how to make a key and the first account.

```bash
./gradlew check                          # all backend checks
./gradlew :core:test --tests '*launch*'  # focused run
npm --prefix frontend ci
npm --prefix frontend run check          # types, lint, unit tests
npm --prefix frontend run build
npm --prefix frontend run e2e            # browser tests; starts its own panel with made-up people
npm --prefix frontend run e2e:built      # the same on the built files, with the real security headers
npm --prefix frontend run api:generate   # after changing openapi.yaml
./gradlew resolveAll --write-locks       # after changing a library version
./gradlew :daemon:run --args="--config dev.yaml"
npm --prefix frontend run build && ./gradlew release  # build/release/catopanel-<version>.tar.gz; -PpanelVersion=x sets the version
./gradlew :core:test -PupdateGoldens     # rewrites expected launch files; review the diff
bash deploy/bin/test-cato-launch.sh      # Linux only
sudo ./gradlew :daemon:linuxTest         # cato-test only; replaces the CatoPanel installed there
```

Use `gradlew.bat` on Windows. Milestone-specific commands are in DEVPLAN section 14.

## Rules that must not break

**Launching**
- Only `core/launch` builds launch arguments. Output is an argument list, never a shell string.
- Order is always preset, then modifiers, then keys.
- systemd owns game processes. The daemon never starts one as a child.
- Stop with SIGINT and allow time to save.

**Files**
- Every read or write in a server directory goes through `SafeRoot`. Assume a mod can plant symlinks.
- The file browser and SFTP share `FilePolicy`. Never add a rule to only one of them.
- Write to a temp file, sync, then rename. Check the expected hash first.
- Inspect a whole archive before extracting any of it.
- Preserve comments, order, unknown lines and line endings in lists and configs.

**Access**
- Check permissions in the service layer on every request. Hiding a button is not access control.
- Every route declares its scope; an undeclared route must fail the build.
- Nobody can grant a scope they do not hold. The last admin cannot be removed.
- `server.mods.manage` means code execution. Never let another scope allow the same thing.
- Two-factor is optional. If an account has it on, no session exists until the code is accepted.
- SFTP accepts only its own generated password, never the account password.

**Data**
- Flyway changes the schema; Exposed never does. Never edit a migration that has been released.
- SQL must work on SQLite and PostgreSQL.
- Every change writes an audit event. Secrets never reach logs, diffs, audit rows, errors or snapshots.

## Conventions

- **Kotlin:** package `dev.catopanel`. Exposed 1.x imports start with `org.jetbrains.exposed.v1`; older examples will not compile. Keep blocking work off request threads. Rethrow `CancellationException`.
- **TypeScript:** strict mode, no `any`. API types are generated from `openapi.yaml`; do not hand-edit them. Never render log or config text as HTML.
- **Contracts first:** change `openapi.yaml`, then the backend, then regenerate types.
- **UI:** use the Mead Hall tokens in DEVPLAN section 3, never raw hex. Design loading, empty, error and no-permission states. Keyboard and 360 px width must work. Themed copy is for quiet moments; buttons and errors stay literal.
- **Dependencies:** exact versions in the version catalog and lockfiles. Do not go below the Ktor version floor. Explain any new dependency.
- **Comments:** explain why, not what.
- **PufferPanel:** borrow ideas. If you port actual code, keep its Apache-2.0 notices in `NOTICE`.

## Testing

- Write the failure tests listed for the milestone first. Do not weaken or skip a test to pass a gate.
- Base log parsers and SteamCMD handling on captured fixtures, not on remembered formats.
- Use fake servers and recorded responses by default. Live network tests are opt-in with `CATO_LIVE_TESTS=1`.
- Bug fixes include a test that failed before the fix.

## Finishing work

1. Run the relevant checks and the milestone's verification commands.
2. Tick a plan checkbox only with evidence. Store captures in `contracts/fixtures/` or `DOCS/evidence/`, with secrets masked.
3. Update the plan in the same change if you learned something that contradicts it.
4. Report what you ran, what failed and what you did not test.
5. Commit or push only when the owner asks. Commit straight to `main`; do not create branches. Never commit secrets, databases, worlds or game files.
