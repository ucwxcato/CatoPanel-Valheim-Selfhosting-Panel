# M4 results

Measured on 2026-12-25 on `cato-test` (Ubuntu 24.04, systemd 255, WSL2). Nothing ran on `cato-host`.

| Gate | Result | Proof |
|---|---|---|
| Panel killed while a server runs | PID unchanged; 1,500 lines before and 50 lines written while the panel was away all arrive once, in order | `SystemTest` |
| Clean stop, ignored stop, kill, leftover child | Saved; killed and shown as unsafe; stays down; cgroup empty | `SystemTest` |
| Crash loop, and stop during the wait | Ends as crashed, a manual start resets it; stays stopped | `SystemTest`, with shorter waits than the real units. M0 measured the real ones |
| Start during an update, update during play | Second action refused, also when started around the panel | `SystemTest` |
| SteamCMD killed, or the panel killed during an install | Start blocked until repaired; install goes on by itself | `SystemTest` |
| Real install through the panel | Valheim 1.0.32 (build 27032955) with BepInEx pack 5.4.2360: installed, pack loaded, world saved on stop | `SystemTest` with `CATO_LIVE_TESTS=1` |
| Pack cannot be had | Game kept; retry and start without mods both work | `LifecycleTest` |
| Usage | Processor within 10% of `top`, memory within 10% of the kernel's figure, under steady load | `SystemTest` |
| Screens | Create, install, start, console, stop, delete; desktop and 360 px; also on the built files with the real security headers | `frontend/e2e/server.spec.ts` |

## Limits of these tests

- A reboot was simulated by changing the stored boot ID while all servers were stopped. A real one would have stopped everything else in WSL too.
- Player names were tested with recorded log lines, not with a live player in the panel.
