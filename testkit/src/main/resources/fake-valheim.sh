#!/usr/bin/env bash
# Stand-in for the game in tests. Takes the real arguments and prints lines copied from
# contracts/fixtures/logs. Behaviour comes from FAKE_* variables, or from the same names in
# ./fake-valheim.conf, which also works under systemd where the environment is fixed.
set -uo pipefail

FAKE_READY_DELAY=${FAKE_READY_DELAY:-0}     # seconds before the readiness lines
FAKE_NEVER_READY=${FAKE_NEVER_READY:-0}     # 1: never print them
FAKE_FLOOD_LINES=${FAKE_FLOOD_LINES:-0}     # numbered lines printed as fast as possible
FAKE_LINES_PER_SECOND=${FAKE_LINES_PER_SECOND:-0} # numbered lines, for as long as it runs
FAKE_IGNORE_SIGINT=${FAKE_IGNORE_SIGINT:-0} # 1: does not stop when asked
FAKE_STOP_DELAY=${FAKE_STOP_DELAY:-0}       # seconds a save takes
FAKE_SPAWN_CHILD=${FAKE_SPAWN_CHILD:-0}     # 1: leaves a child process behind
FAKE_CRASH_AFTER=${FAKE_CRASH_AFTER:-}      # seconds after ready until exit 139
FAKE_ARGV_FILE=${FAKE_ARGV_FILE:-}          # writes the received arguments, NUL-separated

if [[ -f fake-valheim.conf ]]; then
  while IFS='=' read -r key value; do
    [[ $key =~ ^FAKE_[A-Z_]+$ ]] && printf -v "$key" '%s' "$value"
  done < fake-valheim.conf
fi

[[ -n $FAKE_ARGV_FILE ]] && printf '%s\0' "$@" > "$FAKE_ARGV_FILE"

name=Fake crossplay=0
previous=
for arg in "$@"; do
  [[ $previous == -name ]] && name=$arg
  [[ $arg == -crossplay ]] && crossplay=1
  previous=$arg
done

say() { printf '%(%m/%d/%Y %H:%M:%S)T: %s\n' -1 "$1"; }
# A trap only runs between commands, so wait on a background sleep instead of blocking in one.
pause() { sleep "$1" & wait $!; }

stop() {
  trap '' INT TERM
  say 'Game - OnApplicationQuit'
  sleep "$FAKE_STOP_DELAY"
  say 'World save (5/5) done. Total time [41ms]'
  say 'Net scene destroyed'
  exit 0
}
if [[ $FAKE_IGNORE_SIGINT == 1 ]]; then trap '' INT; else trap stop INT; fi
trap stop TERM

echo '[UnityMemory] Configuration Parameters - Can be set up in boot.config'
say 'Valheim version: l-1.0.32 (network version 42)'
if [[ $FAKE_SPAWN_CHILD == 1 ]]; then
  sleep 3600 &
  say "Fake child $!"
fi
for ((i = 1; i <= FAKE_FLOOD_LINES; i++)); do printf 'flood %d\n' "$i"; done

pause "$FAKE_READY_DELAY"
if [[ $FAKE_NEVER_READY != 1 ]]; then
  if [[ $crossplay == 1 ]]; then say 'Opened PlayFab server'; else say 'Opened Steam server'; fi
  say 'Game server connected'
  [[ $crossplay == 1 ]] && say "Session \"$name\" registered with join code 123456"
fi
if [[ -n $FAKE_CRASH_AFTER ]]; then
  pause "$FAKE_CRASH_AFTER"
  exit 139
fi
if ((FAKE_LINES_PER_SECOND > 0)); then
  # Ten times a second, by the clock, so that a slow machine catches up instead of falling behind.
  start=${EPOCHREALTIME/./} number=0
  while :; do
    due=$(((${EPOCHREALTIME/./} - start) * FAKE_LINES_PER_SECOND / 1000000))
    while ((number < due)); do printf 'load %d Failed to place all GoblinHut03, placed 0 out of 10\n' $((++number)); done
    pause 0.1
  done
fi
while :; do pause 1; done
