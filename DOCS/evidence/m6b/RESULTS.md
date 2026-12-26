# M6b results

Measured on 2026-12-26 on Windows and on `cato-test` (Ubuntu 24.04, WSL2), with the pretend game. Nothing ran on `cato-host`.

| Gate | Result | Proof |
|---|---|---|
| OpenSSH 9.6 `sftp` | Lists, uploads 30 MB, continues a shorter file, downloads, renames, deletes. Compared byte for byte | `SystemTest` |
| WinSCP 6.7.2 | The same with 40 MB. Killed in the middle, it went on from 21 MB, and the result was identical | By script, against the installed panel |
| FileZilla 3.66.5 | Lists, uploads 20 MB, "Resume" on a shorter file, renames, deletes. Shows the same host key as the panel | By hand in its window, against the installed panel |
| Files only | `ssh` with and without a command, `scp -O`, port forwarding in both directions are refused; WinSCP's console says the server refused | `SystemTest`, `SftpTest` |
| Same answers as the browser | One table of paths, permissions and server states, checked for the policy, the browser and SFTP | `PolicyTable.kt` with `FilePolicyTest` and `SftpTest` |
| Only its own password | Refused: the account password, a password for another server, a replaced or removed one. The password is not in the database, the activity log or the system log | `SftpTest`, `SystemTest` |
| Losing access | Permission removed, account disabled, password replaced, removed, or account password changed: the next request is refused, the connection ends within 5 s, and a half upload is thrown away | `SftpTest` |
| Lost connection | The old file is untouched and no temporary file stays | `SftpTest` |
| Links made by a mod | Nothing behind them can be listed, read or written; they can be deleted | `SystemTest`, `HostTest` on Linux |
| Guessing | The eleventh try from one address in 10 minutes is refused even with the right password, and works again later. The account is not locked | `SftpTest` |
| Nonsense from the client | Impossible sizes, positions and handles, and 3,000 rounds of random requests, end at most their own connection | `SftpProtocolTest` |
| Screens | Details, create, replace and remove the password; desktop and 360 px; also on the built files | `files.spec.ts` |

## Good to know

- Today's `scp` uses SFTP underneath, so it works like `sftp`. Only the old protocol (`scp -O`) is refused.
- FileZilla and OpenSSH upload straight to the final name. If their connection drops, the old file stays and the upload starts again. WinSCP uploads as `.filepart` and can go on.
- A download over SFTP is written to the activity log, as it is in the browser.

## Limits of these tests

- Nothing connected from another machine or through a real firewall. That is part of M9, after the security review.
- Not tested: files near the 2 GB limit, 30 people at once, the 10-minute idle limit and the 30 seconds to sign in, which are settings of the SSH library.
