# CatoPanel

A web panel for running Valheim dedicated servers on your own Linux machine. Create servers, change every setting without writing a launch command, install mods, and let friends help without giving them the whole machine.

![The overview of a running server: processor and memory over the last hour, who is online, how to join, and the live console](assets/screenshots/panel1.png)

*From the design mockup, with made-up data. The panel looks nearly the same; the "Preview as" box is only in the mockup.*

**Contents:** [Status](#status) · [What it does](#what-it-does) · [Install](#install) · [Commands](#commands) · [How it works](#how-it-works) · [Security](#security) · [Development](#development) · [Documents](#documents) · [Licence](#licence)

## Status

CatoPanel is new. It has been tested on a clean Ubuntu 24.04 with the real game and real mods, and is in use on a first real server, but it has not yet run for a long time with real players. A full security review is still to come. Keep your own backups of worlds you care about.

Not included:

- **Backups.** The panel sets Valheim's own backup options, but does not make or restore backups itself. [The guide](DOCS/GUIDE.md#8-backups) lists what to save.
- **Other games**, Windows or ARM hosts, containers, and more than one machine.
- **Typing commands into the game's console.** The console shows the log only.

## What it does

### Servers

- Installs Valheim with SteamCMD, and starts, stops, restarts and updates it.
- Stops gently, so the world is saved first.
- Starts a crashed server again, waiting longer each time, and gives up if it keeps crashing.
- After a reboot, starts the servers that were running and leaves the stopped ones alone.
- Restarting or upgrading the panel does not disconnect players.

### Settings

- A form for name, world, password, port, crossplay, saves and backups, and for world presets, modifiers and keys.
- Before anything is used you see what changes and the exact command. A running server keeps its old settings until you restart it from the panel.

![The world rules of a server: a preset, and buttons for combat, death penalty, resources, raids and portals](assets/screenshots/panel2settings.png)

### Console and usage

- Live log with search, colours and filters. It continues where it left off after a lost connection.
- Processor and memory of each server for the last hour, and who is online, estimated from the log.

### Mods

- New servers get the newest BepInEx, or none if you prefer.
- Installs mods from Thunderstore and Hexium together with the mods they need: paste the address of the mod's page. Or upload your own zip file. You see every file before it is installed.
- Update, turn off or remove mods. A failed change is taken back, so the old version keeps working.
- Run a server without mods for a while, without removing them.

### Players and files

- Admin, ban and permitted lists, with checks on player IDs.
- A form for mod settings that leaves comments and everything else in the file alone.
- A file browser with an editor, uploads, downloads and zip files.
- SFTP for WinSCP, FileZilla and others, with its own password. On by default.

### People

- Invite people with a link and choose what each may do on each server:

| Role | Can |
|---|---|
| Viewer | See the server and read its console |
| Moderator | Also edit admins and bans |
| Operator | Also start, stop and update, and see settings and activity |
| Manager | Also change settings, files and mods |
| Server admin | Everything on that server, also inviting others and deleting it |

- Optional two-factor sign-in with recovery codes.
- An activity log of who changed what. Passwords are never in it.

The panel works on a phone and with only a keyboard.

## Install

You need:

- Ubuntu 24.04 on x86_64. Debian 13 and newer versions should work, but have not been tried.
- 4 GB of memory for the first server, and 2 to 4 GB for each other one that runs at the same time.
- 10 GB of free disk.
- A name that leads to the machine, such as `panel.example.com`, and a web server for HTTPS. There are examples for Caddy and nginx.

There is no ready-made download yet, so [build a release](#build-a-release) first. Copy it to the machine, then:

```bash
tar -xzf catopanel-*.tar.gz
cd catopanel-*/
sudo ./install.sh                         # lists what it will do, and asks first
sudo catopanel create-owner YourName      # your account, with full access
sudo catopanel doctor                     # checks everything, changes nothing
```

The installer prints the lines for Caddy and does not change your web server or firewall itself. **[Follow the guide](DOCS/GUIDE.md)** for HTTPS, firewall ports, the first server and inviting people.

- **Upgrade:** run `sudo ./install.sh` from the new release. Games go on.
- **Go back:** `sudo ./install.sh --rollback`.
- **Remove:** `sudo ./uninstall.sh`. Worlds, accounts and settings stay.

CatoPanel can run beside PufferPanel. It does not change PufferPanel's files, and keeps away from the ports of its servers.

## Commands

On the machine, with `sudo`:

| Command | Does |
|---|---|
| `catopanel doctor` | Looks for problems and says what to do |
| `catopanel create-owner <name>` | Makes an account with full access |
| `catopanel reset-password <name>` | Sets a new password and signs the person out everywhere |
| `catopanel reset-2fa <name>` | Turns two-factor sign-in off for someone who lost their phone |
| `catopanel backup <new file>` | Copies the panel's database while it runs. Worlds are not in it |

## How it works

```text
browser ── HTTPS ──> Caddy or nginx ──> panel (127.0.0.1:8420, user catopanel)
                                          │ asks systemd to start and stop
                                          v
                                        one service per game server (user valheim)
```

- **systemd runs the games, not the panel.** That is why the panel can restart without anyone noticing.
- **The panel never builds a shell command.** Settings become a list of arguments, so quotes or `$` in a server name are harmless.
- **SQLite by default.** PostgreSQL also works.

| Path | Content |
|---|---|
| `/etc/catopanel` | Config and the key that encrypts stored passwords |
| `/var/lib/catopanel` | Database |
| `/srv/catopanel/servers/<id>` | Each server: `game` (with BepInEx) and `save` (worlds and lists) |
| `/var/log/catopanel/servers/<id>` | Console logs |

## Security

Read [SECURITY.md](SECURITY.md) before you let others in. The most important points:

- **Whoever may install mods can run code on your machine**, as the user `valheim` and without root. Give that right only to people you trust with it.
- All games run as the same user. Do not host for people who must be protected from each other.
- Never open port 8420 to the internet. The panel listens on the machine itself, and the web server adds HTTPS.

Please report security problems privately, as described there.

## Development

You need Java 25 and Node 24 to build. The backend is Kotlin with Ktor, the frontend React with TypeScript. Editing and most tests also work on Windows, with `gradlew.bat`.

### Run it on your computer

```bash
npm --prefix frontend ci
npm --prefix frontend run build
cp deploy/config/dev.example.yaml dev.yaml
./gradlew :ctl:installDist
ctl/build/install/ctl/bin/ctl --config dev.yaml create-key
ctl/build/install/ctl/bin/ctl --config dev.yaml create-owner YourName
./gradlew :daemon:run --args="--config dev.yaml"
```

Then open `http://localhost:8420`. Running game servers needs Linux with systemd and an installed CatoPanel.

### Test

```bash
./gradlew check                    # backend
npm --prefix frontend run check    # types, lint and unit tests
npm --prefix frontend run e2e      # browser tests, with a pretend game
```

The tests that need systemd run on a disposable Ubuntu machine. They replace the CatoPanel installed there, so never run them where your servers are. See [AGENTS.md](AGENTS.md).

### Build a release

```bash
npm --prefix frontend ci
npm --prefix frontend run build
./gradlew release                  # build/release/catopanel-<version>.tar.gz
```

### Where things are

| Path | Content |
|---|---|
| `contracts/` | The API description, and recorded logs and answers for tests |
| `core/` | Rules without side effects: launch arguments, permissions, lists, mods |
| `host/` | Linux: systemd, SteamCMD, files, SFTP, Thunderstore and Hexium |
| `daemon/` | The panel's server and database |
| `ctl/` | The `catopanel` command |
| `frontend/` | The web pages |
| `deploy/` | Installer, systemd units, web server examples |
| `testkit/` | A pretend Valheim server |

## Documents

- [DOCS/GUIDE.md](DOCS/GUIDE.md): running CatoPanel, from installing to upgrading and fixing problems
- [SECURITY.md](SECURITY.md): what to know before letting others in
- [DOCS/DEVPLAN.md](DOCS/DEVPLAN.md): the plan, and the reasons behind it
- [DOCS/evidence](DOCS/evidence): what was tested, and what was not
- [AGENTS.md](AGENTS.md): rules for working on the code

## Licence

No licence has been chosen yet. You can read the code, but until there is a licence you have no general permission to use, change or pass it on.

CatoPanel is not made or endorsed by Iron Gate. Its design borrows ideas from [PufferPanel](https://github.com/PufferPanel/PufferPanel).
