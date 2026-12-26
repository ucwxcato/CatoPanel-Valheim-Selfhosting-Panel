# M5 results

Measured on 2026-12-26 on Windows and on `cato-test` (Ubuntu 24.04, WSL2), with the pretend game. Nothing ran on `cato-host`.

| Gate | Result | Proof |
|---|---|---|
| Process runs with what was applied | `/proc/<pid>/cmdline` equals the launch file's arguments, with quotes, `$()`, backticks and non-ASCII letters in the name and password; nothing was executed | `SystemTest` |
| Crash after apply, before a restart | systemd brings the server back with the old settings; the badge stays until a restart from the panel | `SystemTest` |
| Stale preview or draft | `409`, nothing applied | `SettingsTest`, `settings.spec.ts` with two people |
| Changes to the world | Refused without the server's name | `SettingsTest` |
| Password | Not in answers, activity, console, database or panel logs; reveal needs `server.secrets.view` and a recent sign-in | `RedactionTest`, `SettingsTest`, and answers plus the journal in `SystemTest` |
| Screens | Mistake, draft, review, apply, restart, pack install, read-only; desktop and 360 px; also on the built files with the real security headers | `frontend/e2e/settings.spec.ts` |

## Found on the way

- During a stop, watchers only heard of a new state at the next regular look at all servers, so a quick stop never showed "Stopping". Operations now publish each step. `LifecycleTest` has a test that fails without the fix.
- The memory part of the usage test read the kernel's figure after ending its own load. It now reads it first.

## Limits of these tests

- The settings were not tried with the real game in M5. Its reaction to each option was measured in M0.
- Not tested: a real phone, a screen reader, Firefox or Safari.
