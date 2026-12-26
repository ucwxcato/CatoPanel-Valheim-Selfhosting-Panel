#!/usr/bin/env bash
# Installs the working tree on cato-test the way the real installer will. Root only. Wipes earlier test servers.
# Usage: install.sh <repository> <java home>. Prints nothing when all is well.
set -euo pipefail
repo=$1 java=$2
[[ $(hostname) == cato-host* ]] && { echo 'Never on the production host.' >&2; exit 1; }
[[ -e /etc/pufferpanel ]] && { echo 'This machine runs PufferPanel, so it is not a test machine.' >&2; exit 1; }

systemctl stop 'catopanel.service' 'catopanel-server@*' 'catopanel-steamcmd@*' 2>/dev/null || true
systemctl reset-failed 'catopanel*' 2>/dev/null || true
getent group valheim >/dev/null || groupadd --system valheim
id valheim &>/dev/null || useradd --system --gid valheim --home-dir /var/lib/cato-steam --shell /usr/sbin/nologin valheim
id catopanel &>/dev/null || useradd --system --user-group --groups valheim --home-dir /var/lib/catopanel --shell /usr/sbin/nologin catopanel

rm -rf /srv/catopanel /var/log/catopanel /var/lib/catopanel /etc/catopanel /usr/lib/catopanel /run/systemd/system/catopanel*
install -d -m 755 /srv/catopanel /usr/lib/catopanel /var/log/catopanel
install -d -m 2770 -o catopanel -g valheim /srv/catopanel/servers
install -d -m 2750 -o catopanel -g valheim /srv/catopanel/launch /var/log/catopanel/servers
install -d -m 2700 -o catopanel -g valheim /srv/catopanel/staging
install -d -m 700 -o catopanel -g catopanel /var/lib/catopanel
install -d -m 750 -g catopanel /etc/catopanel
install -d -m 750 -o valheim -g valheim /var/lib/cato-steam

install -m 755 "$repo"/deploy/bin/cato-launch "$repo"/deploy/bin/cato-steamcmd /usr/lib/catopanel/
install -m 644 "$repo"/deploy/systemd/*.service /etc/systemd/system/
install -m 644 "$repo"/deploy/polkit/50-catopanel.rules /etc/polkit-1/rules.d/
cp -r "$repo"/daemon/build/install/daemon /usr/lib/catopanel/daemon
cp -r "$repo"/ctl/build/install/ctl /usr/lib/catopanel/ctl
# ProtectHome hides home folders from the service.
[[ -d /opt/catopanel-jdk ]] || cp -r "$java" /opt/catopanel-jdk
mkdir -p /run/systemd/system/catopanel.service.d
printf '[Service]\nEnvironment=JAVA_HOME=/opt/catopanel-jdk\n' > /run/systemd/system/catopanel.service.d/test.conf

cat > /etc/catopanel/catopanel.yaml <<'YAML'
server: { publicOrigin: "http://localhost:8420" }
database: { url: "jdbc:sqlite:/var/lib/catopanel/panel.db" }
web: { root: /usr/lib/catopanel/web }
security: { keyFile: /etc/catopanel/secret.key }
sftp: { enabled: true }
YAML
[[ -d $repo/frontend/dist ]] && cp -r "$repo/frontend/dist" /usr/lib/catopanel/web
export JAVA_HOME=/opt/catopanel-jdk
ctl() { /usr/lib/catopanel/ctl/bin/ctl --config /etc/catopanel/catopanel.yaml "$@"; }
ctl create-key >/dev/null
chown root:catopanel /etc/catopanel/*
chmod 640 /etc/catopanel/*
printf 'seven quiet ravens\n' | runuser -u catopanel -- env JAVA_HOME=$JAVA_HOME /usr/lib/catopanel/ctl/bin/ctl --config /etc/catopanel/catopanel.yaml create-owner Owner --password-stdin >/dev/null
systemctl daemon-reload
systemctl restart polkit
