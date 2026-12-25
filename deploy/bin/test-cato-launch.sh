#!/usr/bin/env bash
# Tests cato-launch, unmodified, against a fake game that records exactly what it receives.
# Linux only. It never touches a real installation: /srv is an empty mount visible to this test alone.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
if [[ ${1:-} != --isolated ]]; then
  # Ubuntu can forbid user namespaces to normal users. Root does not need one.
  if unshare --user --map-root-user --mount true 2>/dev/null; then exec unshare --user --map-root-user --mount bash "$0" --isolated
  else exec sudo unshare --mount bash "$0" --isolated; fi
fi

mount -t tmpfs tmpfs /srv
id=abc123def456
game=/srv/catopanel/servers/$id/game
file=/srv/catopanel/launch/$id.launch
mkdir -p "$game" /srv/catopanel/launch /srv/out
cat > "$game/valheim_server.x86_64" <<'GAME'
#!/bin/bash
printf '%s\0' "$0" "$@" > /srv/out/argv
cat "/proc/$$/environ" > /srv/out/environ
if flock --exclusive --nonblock ../.lock true; then echo free; else echo held; fi > /srv/out/lock
GAME
chmod +x "$game/valheim_server.x86_64"

passed=0 failed=0
result() { if [[ $1 == 0 ]]; then passed=$((passed + 1)); else failed=$((failed + 1)); echo "FAILED: $2"; fi; }
# The fixed environment shows that nothing is added or lost. The library named in LD_PRELOAD does not exist here.
launch() { rm -f /srv/out/*; (cd "$game" && env -i PATH="$PATH" LC_ALL="$locale" bash "$OLDPWD/deploy/bin/cato-launch" "$@" 2>/dev/null); }
starts() {
  local ok=0
  launch "$id" || { result 1 "$locale: $1"; return; }
  { grep -z '^A:' "$file" || true; } | sed -z 's/^A://' | cmp -s - /srv/out/argv || ok=1
  { printf 'PATH=%s\0LC_ALL=%s\0' "$PATH" "$locale"; { grep -z '^E:' "$file" || true; } | sed -z 's/^E://'; } | sort -z > /srv/out/expected
  grep -zv '^\(PWD\|OLDPWD\|SHLVL\|_\)=' /srv/out/environ | sort -z | cmp -s - /srv/out/expected || ok=1
  [[ $(cat /srv/out/lock) == held ]] || ok=1
  result "$ok" "$locale: $1"
}
refuses() {
  local code=0
  launch "${@:3}" || code=$?
  [[ $code == "$1" && ! -e /srv/out/argv ]] && code=0 || code=1
  result "$code" "$locale: $2"
}

for locale in C C.UTF-8; do
  export LC_ALL=C
  for fixture in contracts/fixtures/launch/*.txt; do
    tr '\n' '\0' < "$fixture" > "$file"
    starts "${fixture##*/}"
  done

  # The compiler refuses these, but the launcher must still pass them on as they are.
  program='A:./valheim_server.x86_64\0'
  printf "E:X=1\0${program}A:-name\0A:two\nlines\r\n\0A:\0A:-password\0A:\\377\\376 not UTF-8\0A:last\n\0Z:\0" > "$file"
  starts 'newlines, an empty value and invalid UTF-8'

  refuses 64 'no server ID'
  for bad in '' ABC123DEF456 abc123def45 abc123def4567 ../../etc/abcd 'abc123def45;' $'abc123def456\n'; do refuses 64 "server ID '$bad'" "$bad"; done

  for damage in '' "$program" "${program}A:-name\0A:cut o" "${program}Z:" "${program}Z:\0A:-x\0" "${program}Z:\0Z:\0" "${program}Z:\0junk" \
    "${program}B:x\0Z:\0" 'A:/bin/sh\0Z:\0' 'Z:\0' "E:-u\0${program}Z:\0" "E:--chdir=/\0${program}Z:\0" "E:NOVALUE\0${program}Z:\0"; do
    printf "$damage" > "$file"
    refuses 65 "damaged file: $damage" "$id"
  done
  rm "$file"
  refuses 65 'missing file' "$id"

  printf "${program}Z:\0" > "$file"
  exec 7>> "/srv/catopanel/servers/$id/.lock"
  flock --exclusive 7
  refuses 75 'game files being updated' "$id"
  exec 7>&-
done

echo "$passed passed, $failed failed"
[[ $failed == 0 ]]
