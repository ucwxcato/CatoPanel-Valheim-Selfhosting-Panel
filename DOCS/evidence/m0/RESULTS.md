# M0 results

Run on 2026-12-24 in `cato-test` (Ubuntu 24.04.5 in WSL2, systemd 255.4, kernel 6.18.58.1).
Valheim dedicated server build 27032955, BepInEx pack 5.4.2360. Scratch worlds only.

**Tested** means observed by running it. **Code** means read from the game's compiled code and not observed in play.

## World rules

Each run reused one world. Saved rules were read from the newest `_main.<n>.fwl2` after a clean stop.

| Flags | Saved in the world | Level |
|---|---|---|
| `-preset hard -modifier raids none -setkey nomap` | Hard values, raids off, `nomap` | Tested |
| No flags on the next start | **Unchanged.** Old rules remain | Tested |
| `-preset normal` | All cleared, including `nomap` | Tested |
| `-modifier portals hard` alone | Added to what was already saved | Tested |
| `-resetmodifiers` | All cleared | Tested |
| `-resetmodifiers -preset easy -modifier raids more -setkey passivemobs` | Exactly those rules | Tested |
| `-preset hard -resetmodifiers` | Nothing: a later reset wipes earlier flags | Tested |
| `-modifier raids none -preset hard` | Raids setting lost: preset overwrote it | Tested |
| `-modifier raids bogus -preset nope` | Ignored; the server starts and logs `Could not parse ...` | Tested |
| `-setkey firehazards -setkey Fire -setkey NoPortals` | All three saved as text, without any warning | Tested |

- `fire` is the real key: the `immersive` preset sets it. `firehazards` is not a known key, so it is stored and has no effect (Code).
- `-resetmodifiers` clears only the starting-rule list. On load, the game replaces keys numbered up to `Preset` (0x28). Boss defeats start at 0x2a and are not touched (Code).

### What each preset saves

| Preset | Keys |
|---|---|
| normal | none |
| casual | `passivemobs`, `eventrate 0`, `resourcerate 150`, `playerdamage 125`, `enemydamage 50`, `deathkeepequip`, `skillreductionrate 15`, `teleportall`, `playerevents`, `enemyspeedsize 90` |
| easy | `playerdamage 110`, `enemydamage 75`, `eventrate 150`, `enemyspeedsize 95` |
| hard | `playerdamage 85`, `enemydamage 150`, `eventrate 60`, `enemyspeedsize 110`, `enemyleveluprate 120` |
| hardcore | `playerdamage 70`, `enemydamage 200`, `eventrate 60`, `deathskillsreset`, `deathdeleteitems`, `nomap`, `nobossportals`, `enemyspeedsize 120`, `enemyleveluprate 140` |
| immersive | `nomap`, `noportals`, `fire` |
| hammer | `nobuildcost`, `passivemobs`, `eventrate 0` |

## Start, stop and logs

| Check | Result |
|---|---|
| Log delay through the plain file redirect | At most 0.87 s vanilla, 1.00 s BepInEx, against timestamps with 1 s resolution. **No PTY relay needed** |
| Ready, new world | `Game server connected` appeared **20 s before** `Opened Steam server`, while locations were still generating |
| Ready, existing world | Both lines in the same second, about 32 s after start |
| Ready, crossplay | `Opened PlayFab server`, then the join code a few seconds later |
| SIGINT | About 3.1 s, `World save (5/5) done` logged, exit 0 |
| SIGTERM (one run) | Also saved and exited in 3.1 s. SIGINT stays, since it is the documented way |
| CPU, cgroup against `top` | 20.1% and 20.0% |
| Memory | `anon` 1,388 MB, `memory.current` 2,138 MB, process RSS 1,428 MB |
| BepInEx, then Vanilla | Loads through the environment alone; no Doorstop variables remain afterwards |

Small near-empty worlds only. Stop time on a large world is not measured.

## Crossplay needs an extra library

Without `libpulse-mainloop-glib0`, `-crossplay` starts and logs `Opened PlayFab server`, but never gets a join code. The only sign is `DllNotFoundException: libParty.so`. Installing the package fixed it: join code after 37 s.

## systemd, sandbox and polkit

| Check | Result |
|---|---|
| Panel user starts, stops, kills and resets its own units | Allowed |
| Panel user touches `ssh`, `cron`, a malformed instance or a similar unit name | Denied |
| `valheim` user starts units or reads the panel's data folder | Denied |
| Server unit sees other servers' folders | No |
| Awkward server name (quotes, `$(id)`) | Passed literally |
| New folders inherit the group under `RestrictSUIDSGID` | Yes |
| Detached child processes after stop | Removed |
| Server ignoring SIGINT | Killed at 150 s, `Result=timeout` |
| Damaged launch file | Exit 65, no restart loop |
| Stop during backoff | Stays stopped |
| Crash loop | Waits of 10, 20, 39, 77, 152, 300 s; failed at 599 s after 6 starts; needs `reset-failed` |
| `systemctl kill` alone | **Unit restarts itself.** Request stop first |
| Process exits with 0 by itself | Not restarted |

## SteamCMD

| Case | Result |
|---|---|
| Fresh install | 2 min 36 s, about 2.2 GB, `StateFlags` 4 |
| Validate an intact install | 13 s; BepInEx files untouched |
| Killed mid-download | `StateFlags` 1026, no server binary |
| Folder not writable | Exit 8, state `0x602` |
| Disk full | Exit 8, state `0x202` |
| Start during an update, with `Conflicts=` | **systemd killed the update.** Replaced by a lock |
| Start during an update, with the lock | Refused, exit 75; update finishes |
| Update while running, with the lock | Refused, exit 75; server unaffected |

## Player lists (Code)

- The game checks the lists when it uses them, at most every 10 s, and reloads if the file's modified time is newer.
- Entries are compared exactly. Trailing spaces would break a match.
- When the game saves a list, it writes comments first, then entries, and drops blank lines.
- A bare SteamID64 is still accepted for Steam players.

## Player session, 2026-12-25

One real player, Steam client 1.0.32, unmodded, on a new world in `cato-test`. Run once without crossplay and once with it. Logs, with IDs, addresses and names replaced: `vanilla-players.log` and `crossplay-players.log`.

| Event | Without crossplay | With crossplay |
|---|---|---|
| Connecting | `Got connection SteamID <id>`, then `Got handshake from client <id>` | `PlayFab socket with remote ID playfab/<hex> received local Platform ID Steam_<id>`, then `Got handshake from client playfab/<hex>` |
| In the world | `Got character ZDOID from <name> : <session>:<n>` | Same |
| Death | `Got character ZDOID from <name> : 0:0` | Not tested |
| Respawn | `Got character ZDOID` again, same session number | Not tested |
| Leaving | `RPC_Disconnect`, then `Closing socket <id>` | Not tested; the player was kicked instead |
| Kick or ban | `Kicking <name>`, then `Closing socket <id>` | `Kicking <name>`, then `Player connection lost server …` |
| Banned player tries to join | `Player <name> : <id> is blacklisted or not in whitelist.` The game shows "Banned" | Not tested |

- **Names and IDs are on different lines.** The join line has only a name, the leave line only an ID, and nothing in the log ties them together directly. A changed session number means a new connection.
- **Death is logged late.** The line appeared only shortly before the respawn, not at the moment of death.
- **Time to join:** 25 to 33 s from connecting to `Got character ZDOID`.
- **Player count lags with crossplay:** the line logged right after the kick still said `now 1 player(s)`.

| Lists | Result |
|---|---|
| Admin added to the file while the player was online | Worked without a restart or rejoin; the player ran `save` 34 s later |
| `ban` with the exact name | Kicked after about 3 s |
| `ban` with wrong capitals | **No match. The game wrote the typed text, `astrid`, into the ban list** and said it was banning. The player was not kicked, and the entry did not block a later join |
| ID the game writes, without crossplay | Bare 17 digits, no `Steam_` |
| ID the game writes, with crossplay | `Steam_` + 17 digits |
| `Steam_` admin entry | Works in both modes |
| Ban removed from the file | Player could reconnect 17 s later, no restart |

## Still open

- [ ] Death and normal leave lines with crossplay.
- [ ] Two players leaving at once. The session had only one player.
- [ ] ID formats from PlayStation and Switch.
- [ ] Shutdown time on a large world.
