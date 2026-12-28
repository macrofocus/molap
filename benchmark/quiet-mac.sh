#!/usr/bin/env bash
# Copyright (c) 2026 Macrofocus GmbH
# Author: Luc Girardin <luc.girardin@macrofocus.com>
# SPDX-License-Identifier: Apache-2.0

# Runs a benchmark with the background work of macOS paused, which slows most the libraries that use many threads. The
# benchmarks of this folder run themselves through it on a Mac (QUIET=0: not).
#
#   benchmark/quiet-mac.sh run COMMAND…     # paused while the command runs, then as before
#   benchmark/quiet-mac.sh status
#   benchmark/quiet-mac.sh resume           # after a run that was killed (kill -9) and could not resume them itself
#
# - Photos: its analysis (photoanalysisd, mediaanalysisd: the user's own processes) stopped (SIGSTOP), then continued.
# - Time Machine: a backup that starts is cancelled (tmutil stopbackup, looked for every 10 seconds); the automatic
#   backups stay on, so that the next one comes as scheduled after the run.
# - Spotlight: the indexing of the volumes where it is on turned off, then on again. It needs root: done only if sudo asks
#   for no password (sudo -v before the run), else said.
set -uo pipefail

state="${TMPDIR:-/tmp}/molap-quiet-mac.$(id -u)"
say() { echo "quiet-mac: $*" >&2; }
photos() { pgrep -u "$(id -u)" -x 'photoanalysisd|mediaanalysisd'; }
indexed() { mdutil -a -s 2>/dev/null | awk '/^\//{sub(/:$/, ""); volume = $0} /Indexing enabled/{print volume}'; }

resume() {
  [[ -d "$state" ]] || return 0
  local pid volume
  # only a process that is still one of Photos' (a number may have been given to another since)
  while read -r pid; do photos | grep -qx "$pid" && kill -CONT "$pid"; done < "$state/stopped"
  while read -r volume; do
    sudo -n mdutil -i on "$volume" > /dev/null 2>&1 || say "Spotlight still off on $volume: sudo mdutil -i on '$volume'"
  done < "$state/volumes"
  rm -r "$state"
  say "Photos and Spotlight as before"
}

pause() {
  if ! mkdir "$state" 2>/dev/null; then say "already paused by another run ($state); if none runs: $0 resume"; return 1; fi
  : > "$state/stopped"; : > "$state/volumes"
  local pid volume
  for pid in $(photos); do kill -STOP "$pid" && echo "$pid" >> "$state/stopped"; done
  while read -r volume; do
    [[ -z "$volume" ]] && continue
    if sudo -n mdutil -i off "$volume" > /dev/null 2>&1; then echo "$volume" >> "$state/volumes"
    else say "Spotlight may index $volume during the run (sudo -v first, to pause it)"; fi
  done <<< "$(indexed)"
  say "Photos' analysis paused ($(wc -l < "$state/stopped" | tr -d ' ') processes), Time Machine's backups held off"
}

watch_backups() {
  while sleep 10; do
    if tmutil status 2>/dev/null | grep -q 'Running = 1'; then tmutil stopbackup 2>/dev/null && say "a Time Machine backup cancelled ($(date +%H:%M:%S))"; fi
  done
}

case "${1:-}" in
  run)
    shift
    export QUIET=0   # the scripts that the command runs are quiet already
    paused=0; command=""; watcher=""
    finish() { trap - EXIT INT TERM HUP; [[ -n "$watcher" ]] && kill "$watcher" 2>/dev/null; [[ $paused == 1 ]] && resume; }
    trap finish EXIT
    trap '[[ -n "$command" ]] && kill "$command" 2>/dev/null; finish; exit 130' INT TERM HUP
    if pause; then paused=1; watch_backups & watcher=$!; disown; fi
    "$@" & command=$!
    wait "$command"; status=$?
    exit "$status"
    ;;
  resume) resume ;;
  status)
    ps -o pid,stat,%cpu,comm -p "$(photos | paste -sd, -)" 2>/dev/null
    echo "Spotlight indexes: $(indexed | paste -sd' ' -)"
    tmutil status 2>/dev/null | grep Running
    [[ -d "$state" ]] && echo "paused by a run ($state)" || true
    ;;
  *) echo "usage: quiet-mac.sh run COMMAND… | status | resume"; exit 2 ;;
esac
