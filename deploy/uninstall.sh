#!/usr/bin/env bash
# Removes the program. Worlds, settings, accounts and logs stay unless someone deletes them by hand.
set -euo pipefail
yes=
[[ ${1:-} == --yes ]] && { yes=1; shift; }
(($#)) && { echo 'Usage: sudo ./uninstall.sh [--yes]' >&2; exit 64; }
[[ $EUID == 0 ]] || { echo 'Run this with sudo.' >&2; exit 1; }

mapfile -t running < <(systemctl list-units --plain --no-legend --state=active,activating 'catopanel-server@*' 'catopanel-steamcmd@*' | awk '{print $1}')
echo 'This will:'
((${#running[@]})) && echo "  Stop ${#running[@]} running game server(s), and let each save its world: ${running[*]}"
cat <<'TXT'
  Stop the panel
  Remove /usr/lib/catopanel, the command catopanel, the systemd units and the polkit rule

It keeps:
  /srv/catopanel/servers   the games and WORLDS
  /var/lib/catopanel       accounts, settings and activity
  /etc/catopanel           the config and the key
  /var/log/catopanel       logs
  /var/lib/cato-steam      SteamCMD
  the users catopanel and valheim, and the packages from apt-get
TXT
if [[ -z $yes ]]; then
  [[ -t 0 ]] || { echo 'There is no terminal to ask. Use --yes to go ahead.' >&2; exit 1; }
  read -rp $'\nGo ahead? [y/N] ' answer
  [[ $answer == [yY]* ]] || { echo 'Nothing was changed.'; exit 1; }
fi

# The panel first, or it would report servers that stop by themselves.
systemctl disable --now -q catopanel 2>/dev/null || true
# Waits until every world is saved.
((${#running[@]})) && systemctl stop "${running[@]}"
rm -f /etc/systemd/system/catopanel.service /etc/systemd/system/catopanel-server@.service /etc/systemd/system/catopanel-steamcmd@.service
rm -f /etc/polkit-1/rules.d/50-catopanel.rules /usr/local/sbin/catopanel
rm -rf /usr/lib/catopanel /usr/lib/catopanel.previous /usr/lib/catopanel.new
systemctl daemon-reload
systemctl reset-failed 'catopanel*' 2>/dev/null || true
echo 'Removed. Installing again brings everything back as it was.'
