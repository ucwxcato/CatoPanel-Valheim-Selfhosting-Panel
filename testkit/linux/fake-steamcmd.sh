#!/usr/bin/env bash
# Stands in for steamcmd.sh. Installs the pretend game. Lines are copied from contracts/fixtures/steamcmd.
set -euo pipefail
dir=
while (($#)); do [[ $1 == +force_install_dir ]] && dir=$2; shift; done
printf ' Update state (0x61) downloading, progress: 42.00 (919000000 / 2187879577)\n'
[[ -f $dir/../slow-install ]] && sleep "$(cat "$dir/../slow-install")"
mkdir -p "$dir/steamapps"
cp /usr/lib/catopanel/test/fake-valheim.sh "$dir/valheim_server.x86_64"
chmod 770 "$dir/valheim_server.x86_64"
printf '"AppState"\n{\n\t"StateFlags"\t\t"4"\n\t"buildid"\t\t"27032955"\n}\n' > "$dir/steamapps/appmanifest_896660.acf"
printf "Success! App '896660' fully installed.\n"
