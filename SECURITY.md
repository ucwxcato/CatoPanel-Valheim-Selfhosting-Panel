# Security

## Report a problem

Use "Report a vulnerability" on the repository's Security tab. Please do not open a public issue.

## What to know before you let others in

- **Whoever may install mods can run code on your machine.** A mod is a program. It runs as the user `valheim`, without root, and cannot reach the panel's data. The permission is called *Install and change mods*. Give it only to people you would trust with that.
- **Servers are not fully separate from each other.** Each sees only its own files, but all games run as the same user, so a determined mod could reach another server that is running. Do not host for people who must be protected from each other.
- **The server password is visible to root and to the game's own user**, because Valheim takes it as a launch argument.
- **Two-factor sign-in is optional.** Turn it on for every account that can manage people or mods. *Access* and *People* show who has it.
- **SFTP is on by default.** It listens on its own port, 5658, without the web server in front. Turn it off in the config if nobody needs it. It accepts only passwords that the panel makes, never the password of an account.

## How it is built

- The panel listens on this machine only. A web server with HTTPS is in front of it.
- It runs without root and may start and stop only its own services. A polkit rule limits that.
- It assumes that a mod plants links to trick it. All file access refuses to follow them out of the server's folder.
- Archives are checked completely before anything is unpacked.
- Stored server passwords and two-factor secrets are encrypted with `/etc/catopanel/secret.key`, which is not in the database.
- Passwords are hashed with Argon2id. Sign-in attempts are limited.
- Every change is in the activity log. Passwords never are.

## Shut the panel off quickly

`sudo systemctl stop catopanel` closes the panel and SFTP. Games go on.
