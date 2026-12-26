# Running CatoPanel

For the person who owns the machine. Everything here is done once, over SSH, except upgrades.

**Contents:** [Install](#1-install) · [HTTPS](#2-https) · [Firewall](#3-firewall) · [First server](#4-the-first-server) · [Inviting people](#5-inviting-people) · [SFTP](#6-sftp) · [Upgrading](#7-upgrading) · [Backups](#8-backups) · [When something is wrong](#9-when-something-is-wrong) · [Removing](#10-removing)

## 1. Install

You need:

- Ubuntu 24.04 on x86_64. Debian 13 and newer versions should work, but have not been tried. In a virtual machine or on real hardware, not in a container.
- 4 GB of memory for the first server, and 2 to 4 GB for each other one that runs at the same time.
- 10 GB of free disk for the first server.
- A name that leads to the machine, such as `panel.example.com`. Without one, see [Trying it without a name](#trying-it-without-a-name).

```bash
tar -xzf catopanel-*.tar.gz
cd catopanel-*/
sudo ./install.sh
```

It lists what it will do and asks before it starts. Running it again is safe: it only does what is missing.

Then make your account. It has full access:

```bash
sudo catopanel create-owner YourName
```

Keep a copy of `/etc/catopanel/secret.key` somewhere else. Without it, stored passwords cannot be read.

## 2. HTTPS

The panel only listens on the machine itself. A web server gives it HTTPS and an address.

**With Caddy**, which also gets the certificate:

```bash
sudo apt install caddy
```

Add the block that the installer printed to `/etc/caddy/Caddyfile`. It is also in `proxy/Caddyfile.example`. Then:

```bash
sudo caddy validate --config /etc/caddy/Caddyfile
sudo systemctl reload caddy
```

**With nginx**, use `proxy/nginx.conf.example`. Its comments say which lines the live console needs.

Use a name of its own, such as `panel.example.com`, not a folder of another website.

**With Cloudflare**, set the name's record to *DNS only* (grey cloud). While it is *Proxied* (orange cloud), SFTP does not work under that name, uploads over 100 MB fail on the free plan, and the panel sees Cloudflare's address instead of each person's. Then one person's wrong passwords can lock out others.

### Changing the address

1. Point the new name at the machine, and change the name in `/etc/caddy/Caddyfile`.
2. Change `publicOrigin` in `/etc/catopanel/catopanel.yaml`, with `https://` and no path.
3. Run:

```bash
sudo caddy validate --config /etc/caddy/Caddyfile && sudo systemctl reload caddy
sudo systemctl restart catopanel
sudo catopanel doctor
```

Everyone signs in again, and unused invite links must be made again. Games go on.

### Trying it without a name

Answer `http://localhost:8420` when the installer asks for the address. Then, on your own computer:

```bash
ssh -L 8420:127.0.0.1:8420 you@your-machine
```

and open `http://localhost:8420` there. When you have a name, see [Changing the address](#changing-the-address).

## 3. Firewall

| Port | For | Open it to |
|---|---|---|
| 80 and 443, TCP | The web server | Everyone |
| 2456 and 2457, UDP | The first game server. Each server uses its port and the next one | Everyone who plays |
| 5658, TCP | SFTP | Everyone who uses it |
| 8420 | The panel itself | **Never** |

With ufw:

```bash
sudo ufw allow 80,443/tcp
sudo ufw allow 2456:2457/udp
sudo ufw allow 5658/tcp
```

At home, also forward the UDP ports in your router. Many hosting companies have a firewall of their own as well. Servers with *Crossplay* on need no open game ports.

Now check everything:

```bash
sudo catopanel doctor
```

## 4. The first server

1. Open your address and sign in.
2. *Create a server.* Choose a name, a world and a password. The game (about 2 GB) and the newest BepInEx are installed right away.
3. *Start server.* The first start makes the world and takes a few minutes. The state becomes *Running* when players can join.
4. In Valheim: *Start*, your character, *Join game*, *Add server*, then the machine's address with the port, such as `203.0.113.5:2456`.

The first time, add yourself as an admin of the game under *Players*.

*Stop* saves the world first. Servers that were running start again after the machine reboots.

### Bringing a world you already have

1. Stop the old server, so that the world is saved. **Never run the same world in two places at once.**
2. Create a server here whose *World* is exactly the name of the old world, and leave it stopped.
3. Upload the world into `save/worlds_local`, under *Files* or over [SFTP](#6-sftp), which is easier for folders. Since Valheim 1.0 a world is a folder with its name: take the whole folder. Older worlds are two files, `.db` and `.fwl`.
4. Copy the entries of the old admin, ban and permitted lists under *Players*.
5. Install its mods under *Mods* (paste a link from Thunderstore or Hexium, or choose a zip file), then upload their settings into `game/BepInEx/config`.
6. Start it, join, and look around before you delete anything old.

World rules such as presets stay as they are in the world, unless you turn on managing them under *Settings*. If the old server still exists in PufferPanel, its port is kept for it, so choose another one here.

## 5. Inviting people

On the server's *Access* tab, choose *Invite someone* and a role:

| Role | Can |
|---|---|
| Viewer | See the server and read its console |
| Moderator | Also edit admins and bans |
| Operator | Also start, stop and update, and see settings and activity |
| Manager | Also change settings, files and **mods**, which means running code on your machine |
| Server admin | Everything on this server, also inviting others and deleting it |

Send them the link. It works once and for 3 days. *Activity* shows what everyone did, with addresses in the list for the whole panel.

If someone lost their phone, reset their two-factor sign-in under *People*. For an admin: `sudo catopanel reset-2fa Name`. For a forgotten password: `sudo catopanel reset-password Name`.

## 6. SFTP

For WinSCP, FileZilla or `sftp`. It is on by default and needs TCP port 5658 open. Each person makes their own SFTP password on the server's *Files* tab. Until someone does, nobody can sign in over SFTP. If a large upload is cut off, connect again within an hour and choose *Resume*; FileZilla usually does this by itself.

To turn it off or change the port, edit `/etc/catopanel/catopanel.yaml` and run `sudo systemctl restart catopanel`:

```yaml
sftp:
  enabled: false
  port: 5658
```

## 7. Upgrading

Unpack the new release and run its installer:

```bash
tar -xzf catopanel-<new version>.tar.gz
cd catopanel-<new version>/
sudo ./install.sh
```

The panel is away for a few seconds. **Game servers go on, and nobody is disconnected.** Before a new version changes the database, it keeps a copy in `/var/lib/catopanel/backups/`.

To go back to the version before:

```bash
sudo ./install.sh --rollback
```

If the new version had changed the database, the copy is put back. What was changed in the panel since the upgrade, such as new accounts and settings, is then lost. Worlds are not touched.

Copies in `backups/` are never deleted. Remove old ones when you like.

With PostgreSQL there is no such copy: run `pg_dump` before you upgrade.

## 8. Backups

The panel does not make backups by itself. Save these, on another machine:

| What | Where |
|---|---|
| Worlds, player lists | `/srv/catopanel/servers/<id>/save` |
| Mods and their settings | `/srv/catopanel/servers/<id>/game/BepInEx` |
| Accounts, settings, activity | A copy made with the command below |
| Config and key | `/etc/catopanel` |

```bash
sudo catopanel backup /var/lib/catopanel/backups/$(date +%F).db
```

Do not copy `panel.db` itself while the panel runs: a part of it may be missing. Save worlds while the server is stopped, or use the backups that Valheim itself makes beside them.

To put a copy of the database back:

```bash
sudo systemctl stop catopanel
sudo rm -f /var/lib/catopanel/panel.db-wal /var/lib/catopanel/panel.db-shm
sudo install -m 600 -o catopanel -g catopanel <copy> /var/lib/catopanel/panel.db
sudo systemctl start catopanel
```

## 9. When something is wrong

Start with `sudo catopanel doctor`. It changes nothing.

| What you see | What to do |
|---|---|
| The page does not open | `systemctl status catopanel caddy`, then `journalctl -u catopanel -n 50` |
| "This request did not come from the panel's own address" | `publicOrigin` in the config is not exactly what is in the address bar |
| The page works, but says that the connection is lost | The web server holds live answers back. Compare it with the example in `proxy/` |
| The server runs, but nobody can join | UDP ports: the machine's firewall, the hosting company's firewall, the router |
| Crossplay never shows a join code | `doctor` names the missing package |
| "Port … belongs to another server" for a free port | PufferPanel has a server with that port. The list is in `/etc/catopanel/reserved-ports`; run `install.sh` again after changes there |
| A server will not start after a Valheim update | Mods may not be ready for it. Choose *Run without mods*, or wait for new versions |
| Too many wrong passwords | Wait. Accounts are never locked for good |

## 10. Removing

```bash
sudo ./uninstall.sh
```

It stops the servers after they saved, and removes the program. Worlds, accounts and settings stay in `/srv/catopanel`, `/var/lib/catopanel` and `/etc/catopanel`. Delete those folders yourself if you want them gone.
