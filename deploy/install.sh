#!/usr/bin/env bash
# Installs or upgrades CatoPanel. Run it from the unpacked release, as root. It shows what it will do and asks first.
# It only makes CatoPanel's own users, folders, units and polkit rule, and never touches other services or the firewall.
set -euo pipefail
umask 022

usage() {
  cat <<'TXT'
Usage: sudo ./install.sh [--origin https://panel.example.com] [--yes]
       sudo ./install.sh --rollback [--yes]

  --origin    The address people will open. Asked for on the first install.
              Use http://localhost:8420 to try the panel through an SSH tunnel.
  --yes       Do not ask before making the changes
  --rollback  Go back to the version that was installed before this one
TXT
}

origin= yes= rollback=
while (($#)); do
  case $1 in
    --origin) origin=${2:-}; shift ;;
    --yes) yes=1 ;;
    --rollback) rollback=1 ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 64 ;;
  esac
  shift
done

here=$(cd "$(dirname "$(readlink -f "$0")")" && pwd)
program=/usr/lib/catopanel
previous=/usr/lib/catopanel.previous
config=/etc/catopanel/catopanel.yaml
units=(catopanel.service catopanel-server@.service catopanel-steamcmd@.service)
rule=/etc/polkit-1/rules.d/50-catopanel.rules
steam=/var/lib/cato-steam

fail() { echo "Stopped: $*" >&2; exit 1; }
say() { printf '  %s\n' "$*"; }
confirm() {
  [[ -n $yes ]] && return
  [[ -t 0 ]] || fail 'There is no terminal to ask. Use --yes to go ahead.'
  read -rp $'\nMake these changes? [y/N] ' answer
  [[ $answer == [yY]* ]] || { echo 'Nothing was changed.'; exit 1; }
}

[[ $EUID == 0 ]] || fail 'Run this with sudo.'

# ---- what this machine is ----

[[ $(uname -m) == x86_64 ]] || fail 'Valheim servers need an x86_64 machine.'
[[ -d /run/systemd/system ]] || fail 'This machine does not run systemd.'
(($(systemctl --version | awk 'NR==1 {print int($2)}') >= 254)) || fail 'systemd 254 or newer is needed: Ubuntu 24.04, Debian 13, or later.'
command -v apt-get >/dev/null || fail 'This installer needs apt-get. See the guide for other systems.'

# ---- going back ----

put_units() {
  local unit
  for unit in "${units[@]}"; do install -m 644 "$1/systemd/$unit" "/etc/systemd/system/$unit"; done
  install -m 644 "$1/polkit/50-catopanel.rules" "$rule"
  systemctl daemon-reload
}

if [[ -n $rollback ]]; then
  [[ -f $previous/VERSION ]] || fail 'There is no earlier version to go back to.'
  now=$(<"$program/VERSION") then=$(<"$previous/VERSION")
  database=/var/lib/catopanel/panel.db
  copy=/var/lib/catopanel/backups/before-$now.db
  echo "This goes back from CatoPanel $now to $then:"
  say 'Stop the panel. Game servers keep running.'
  say "Put version $then in place"
  if [[ -f $copy ]]; then
    say "Put the database back as it was before $now changed it."
    say "What was changed in the panel since then is lost, such as accounts, settings and activity."
    say "The database of now is kept as $database.from-$now"
  fi
  say 'Start the panel'
  confirm
  systemctl stop catopanel
  if [[ -f $copy ]]; then
    for part in '' -wal -shm; do [[ ! -e $database$part ]] || mv "$database$part" "$database.from-$now$part"; done
    install -m 600 -o catopanel -g catopanel "$copy" "$database"
    mv "$copy" "$copy.used"
  fi
  mv "$program" "$program.undone"
  mv "$previous" "$program"
  rm -rf "$program.undone"
  put_units "$program"
  systemctl start catopanel
  echo "Done. Version $then is running."
  exit 0
fi

# ---- what is missing ----

version=$(cat "$here/VERSION" 2>/dev/null) || fail 'VERSION is missing. Run install.sh from the unpacked release.'
for needed in daemon/bin/daemon ctl/bin/ctl web/index.html cato-launch cato-steamcmd catopanel polkit/50-catopanel.rules "${units[@]/#/systemd/}"; do
  [[ -f $here/$needed ]] || fail "$needed is missing from this release. Unpack it again."
done

steps=()
restart= first=
plan() { steps+=("$1"); [[ $1 == write_ports || $1 == get_steamcmd ]] || restart=1; say "$2"; }
echo "CatoPanel $version. What this will do:"

# Users that someone else made could own files that the game must not reach.
if getent passwd valheim >/dev/null && [[ $(getent passwd valheim | cut -d: -f6) != "$steam" ]]; then
  fail "There already is a user called valheim that CatoPanel did not make. The game servers need that name for themselves."
fi

find_java() {
  local home
  for home in "${JAVA_HOME:-}" $(readlink -f "$(command -v java 2>/dev/null)" 2>/dev/null | sed 's|/bin/java$||') /usr/lib/jvm/*; do
    # The panel cannot see home folders.
    [[ -n $home && $home != /home/* && $home != /root/* && -x $home/bin/java ]] || continue
    (($("$home/bin/java" -version 2>&1 | sed -nE '1s/.*version "([0-9]+).*/\1/p') >= 21)) 2>/dev/null && { echo "$home"; return; }
  done
  return 0
}
packages=()
for package in ca-certificates curl lib32gcc-s1 libatomic1 libpulse0 libpulse-mainloop-glib0 libstdc++6 polkitd; do
  # One answer for each architecture that has it.
  [[ $(dpkg-query -W -f='${Status}\n' "$package" 2>/dev/null) == *'install ok installed'* ]] || packages+=("$package")
done
java=$(find_java)
[[ -n $java ]] || packages+=(openjdk-21-jre-headless)
install_packages() {
  # Ubuntu's needrestart would otherwise restart every service that uses an updated library. For some game panels that
  # means stopping their games.
  export NEEDRESTART_SUSPEND=1 DEBIAN_FRONTEND=noninteractive
  apt-get update -q
  apt-get install -yq --no-install-recommends "${packages[@]}"
}
((${#packages[@]} == 0)) || plan install_packages "Install packages with apt-get: ${packages[*]}"

make_users() {
  getent group valheim >/dev/null || groupadd --system valheim
  getent passwd valheim >/dev/null || useradd --system --gid valheim --home-dir "$steam" --shell /usr/sbin/nologin valheim
  getent passwd catopanel >/dev/null || useradd --system --user-group --home-dir /var/lib/catopanel --shell /usr/sbin/nologin catopanel
  usermod -aG valheim catopanel
}
[[ " $(id -nG catopanel 2>/dev/null) " == *' valheim '* ]] && getent passwd valheim >/dev/null ||
  plan make_users 'Make the users catopanel (the panel) and valheim (the games). Neither can sign in'

folders="755 root root /srv/catopanel
755 root root /var/log/catopanel
2770 catopanel valheim /srv/catopanel/servers
2750 catopanel valheim /srv/catopanel/launch
2750 catopanel valheim /var/log/catopanel/servers
2700 catopanel valheim /srv/catopanel/staging
700 catopanel catopanel /var/lib/catopanel
750 root catopanel /etc/catopanel
750 valheim valheim $steam"
make_folders() {
  local mode owner group path
  while read -r mode owner group path; do install -d -m "$mode" -o "$owner" -g "$group" "$path"; done <<<"$folders"
}
while read -r mode owner group path; do
  [[ $(stat -c '%a %U %G' "$path" 2>/dev/null) == "$mode $owner $group" ]] || { plan make_folders 'Make folders in /srv, /var/lib, /var/log and /etc, all called catopanel, and /var/lib/cato-steam'; break; }
done <<<"$folders"

upgrade=
put_program() {
  rm -rf "$program.new"
  mkdir "$program.new"
  cp -r "$here"/{VERSION,daemon,ctl,web,cato-launch,cato-steamcmd,catopanel,systemd,polkit} "$program.new/"
  # The programs of an account with this much access must not be changeable by anyone else.
  chown -R root:root "$program.new"
  chmod -R u=rwX,go=rX "$program.new"
  # The panel must not change its database under the old program.
  systemctl stop catopanel 2>/dev/null || true
  if [[ -d $program ]]; then
    # The same version again, for a repair, must not push out the version to go back to.
    if [[ $(cat "$program/VERSION" 2>/dev/null) == "$version" ]]; then rm -rf "$program"; else rm -rf "$previous"; mv "$program" "$previous"; fi
  fi
  mv "$program.new" "$program"
  ln -sfn "$program/catopanel" /usr/local/sbin/catopanel
}
same_program() {
  local part
  for part in VERSION daemon ctl web cato-launch cato-steamcmd catopanel systemd polkit; do diff -rq "$here/$part" "$program/$part" >/dev/null 2>&1 || return 1; done
  [[ $(readlink /usr/local/sbin/catopanel) == "$program/catopanel" && -z $(find "$program" ! -user root -print -quit) ]]
}
if ! same_program; then
  installed=$(cat "$program/VERSION" 2>/dev/null || true)
  if [[ -n $installed && $installed != "$version" ]]; then
    upgrade=1
    plan put_program "Upgrade the panel from $installed to $version, and keep $installed for --rollback. Game servers keep running"
  else
    plan put_program "Put the program in $program and the command catopanel in /usr/local/sbin"
  fi
fi

same_units() {
  local unit
  for unit in "${units[@]}"; do cmp -s "$here/systemd/$unit" "/etc/systemd/system/$unit" || return 1; done
  cmp -s "$here/polkit/50-catopanel.rules" "$rule"
}
install_units() { put_units "$here"; }
same_units || plan install_units 'Install three systemd units, and a polkit rule that lets the panel start and stop its own servers only'

if [[ ! -f $config ]]; then
  if [[ -z $origin ]]; then
    [[ -t 0 ]] || fail 'Say which address people will open, with --origin https://panel.example.com'
    echo
    read -rp 'Which address will people open? For example https://panel.example.com: ' origin
    echo
  fi
  [[ $origin =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?$ || $origin =~ ^http://localhost(:[0-9]+)?$ ]] || fail "The address must look like https://panel.example.com, or be http://localhost:8420. This is not one: $origin"
elif [[ -n $origin ]] && ! grep -qF "publicOrigin: $origin" "$config"; then
  say "(Not changed: $config already exists. Edit publicOrigin there, then run: systemctl restart catopanel)"
fi
write_config() {
  local new
  new=$(mktemp /etc/catopanel/.new.XXXXXX)
  cat >"$new" <<YAML
# CatoPanel. After a change: sudo systemctl restart catopanel. Game servers keep running.
server:
  bind: 127.0.0.1
  port: 8420
  publicOrigin: $origin
database:
  url: jdbc:sqlite:/var/lib/catopanel/panel.db
web:
  root: /usr/lib/catopanel/web
security:
  keyFile: /etc/catopanel/secret.key
# SFTP, for programs like WinSCP and FileZilla. It has its own port, which must be open in the firewall.
sftp:
  enabled: true
  port: 5658
limits:
  minFreeDiskGb: 5
retention:
  auditDays: 180
YAML
  chown root:catopanel "$new"
  chmod 640 "$new"
  mv "$new" "$config"
}
[[ -f $config ]] || { first=1; plan write_config "Write $config for $origin"; }

write_java() {
  java=$(find_java)
  [[ -n $java ]] || fail 'Java 21 was not found, although it was installed.'
  echo "JAVA_HOME=$java" >/etc/catopanel/java.env
}
[[ -n $java && $(cat /etc/catopanel/java.env 2>/dev/null) == "JAVA_HOME=$java" ]] || plan write_java 'Note which Java to use in /etc/catopanel/java.env'

make_key() {
  JAVA_HOME=$java "$program/ctl/bin/ctl" --config "$config" create-key
  chown root:catopanel /etc/catopanel/secret.key
  chmod 640 /etc/catopanel/secret.key
}
[[ -f /etc/catopanel/secret.key ]] || plan make_key 'Make a key that encrypts stored passwords, in /etc/catopanel/secret.key'

get_steamcmd() {
  # As the game's user, because the archive comes from outside.
  runuser -u valheim -- bash -c 'set -euo pipefail; umask 027; mkdir -p "$1/steamcmd"; curl -fsSL --proto =https https://steamcdn-a.akamaihd.net/client/installer/steamcmd_linux.tar.gz | tar -xz -C "$1/steamcmd"' _ "$steam" ||
    fail 'SteamCMD could not be downloaded. Check the connection and run this again.'
}
[[ -x $steam/steamcmd/steamcmd.sh ]] || plan get_steamcmd "Download SteamCMD from Valve into $steam"

# Other games on this machine keep their ports, also while they are stopped.
puffer=/var/lib/pufferpanel/servers
write_ports() {
  { echo '# Ports of the servers in PufferPanel. Written by install.sh; run it again after changes there.'; list_ports; } >/etc/catopanel/reserved-ports
}
list_ports() { JAVA_HOME=${java:-$(find_java)} "$here/ctl/bin/ctl" --config - reserved-ports "$puffer"; }
if [[ -d $puffer ]]; then
  if [[ -z $java || $(list_ports) != "$(grep -v '^#' /etc/catopanel/reserved-ports 2>/dev/null)" ]]; then
    plan write_ports "Keep the ports of PufferPanel's servers free. Its files are only read"
  fi
fi

start_panel() {
  systemctl enable -q catopanel
  systemctl restart catopanel
  local port try
  port=$(sed -nE 's/^ +port: ([0-9]+).*/\1/p' "$config" | head -1)
  for try in {1..60}; do
    if curl -fs -o /dev/null "http://127.0.0.1:${port:-8420}/readyz"; then return; fi
    if ! systemctl is-active -q catopanel; then break; fi
    sleep 1
  done
  journalctl -u catopanel -n 20 --no-pager -o cat >&2
  [[ -n $upgrade ]] && echo 'To go back to the version before: sudo ./install.sh --rollback' >&2
  fail 'The panel did not start. Its last messages are above.'
}
if [[ -n $restart ]] || ! systemctl is-enabled -q catopanel 2>/dev/null || ! systemctl is-active -q catopanel; then
  plan start_panel 'Start the panel now and after every reboot'
fi

if ((${#steps[@]} == 0)); then
  say 'Nothing. Everything is as it should be.'
  exit 0
fi
confirm
echo

# ---- doing it ----

for step in "${steps[@]}"; do "$step"; done

[[ -n $upgrade ]] && { echo; echo "Upgraded to $version. If something is wrong: sudo ./install.sh --rollback"; exit 0; }
[[ -n $first ]] || { echo; echo 'Done. To check everything: sudo catopanel doctor'; exit 0; }
address=$(sed -nE 's/^ +publicOrigin: *(.*)$/\1/p' "$config" | head -1)
cat <<TXT

CatoPanel $version is installed. What is left:

  1. Make your account:     sudo catopanel create-owner YourName
TXT
if [[ $address == https://* ]]; then
  cat <<TXT
  2. Let people in through a web server with HTTPS. With Caddy, add this to /etc/caddy/Caddyfile:

$(sed -n '/^panel.example.com {/,$p' "$here/proxy/Caddyfile.example" | sed -e "s|^panel.example.com|${address#https://}|" -e 's/^/       /')

     Then: sudo caddy validate --config /etc/caddy/Caddyfile && sudo systemctl reload caddy
     Open ports 80 and 443 for it. Never open port 8420.
TXT
else
  cat <<TXT
  2. On your own computer:  ssh -L 8420:127.0.0.1:8420 you@this-machine
     Then open $address there.
TXT
fi
cat <<'TXT'
  3. Open UDP ports for the games, two for each server. For the first one, with ufw:
       sudo ufw allow 2456:2457/udp
  4. For SFTP, open TCP port 5658. Without it: enabled: false in $config
  5. Check everything:      sudo catopanel doctor

The installer does not change the firewall. The guide is in GUIDE.md.
TXT
