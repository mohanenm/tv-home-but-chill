#!/usr/bin/env bash
# Turn off preinstalled apps on a Google TV over adb. Nothing is uninstalled.
#
#   ./tv-debloat.sh dump                   save the TV's package list to tv-dump/
#   ./tv-debloat.sh disable <list>         disable the packages in a list file
#   ./tv-debloat.sh restore                turn back on everything this script disabled
#
# Connect first with: adb connect <tv-ip>:5555
# With more than one adb device attached, set ANDROID_SERIAL to the TV.

set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
LOG="$HERE/disabled-by-script.txt"

# Never disabled, even if a list asks for it: the system itself, input and remote, HDMI/CEC,
# setup, Play services and the store, the art app, adb's own shell, and replacement home screens.
PROTECT='^android($|\.auto_generated)|providers|systemui|settings|exhibit|dashboard|inputmethod|inputdevices|cec|hdmi|tvinput|rcu|autopair|globalkeyoverlay|systemserver|initsetup|^com\.tcl\.tv(\.plus)?$|^com\.tvos$|ttvs|suspension|smartlink|UpdatePeripheral|mediatek|setupwraith|setupwizard|gms$|gsf|vending|packageinstaller|permissioncontroller|bluetooth|remote\.service|webview|networkstack|wifi|ext\.services|modulemetadata|^com\.android\.(shell|keychain|externalstorage|location\.fused|se|tv\.frameworkpackagestubs|captiveportallogin|certinstaller)$|dev\.tvhome|spocky\.projengmenu|flauncher'

# On Google TV, disabling the stock launcher makes the setup app (setupwraith) take over Home
# and relaunch itself in a loop. Disabling setupwraith too removes your way back after a reset.
# The launcher in this repo uses a Home button helper instead, so leave both alone.
NEVER='^com\.google\.android\.(apps\.tv\.launcherx|tvlauncher|tungsten\.setupwraith)$'

usage() { sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }

need_adb() {
  command -v adb >/dev/null || { echo "adb not found. On a Mac: brew install android-platform-tools"; exit 1; }
}

# Exactly one device, unless ANDROID_SERIAL picks one.
need_tv() {
  need_adb
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    adb get-state >/dev/null 2>&1 || { echo "ANDROID_SERIAL=$ANDROID_SERIAL isn't connected. Check: adb devices"; exit 1; }
    return
  fi
  local n
  n="$(adb devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')"
  if [[ "$n" == 0 ]]; then echo "No TV connected. Run: adb connect <tv-ip>:5555"; exit 1; fi
  if [[ "$n" != 1 ]]; then echo "More than one adb device. Set ANDROID_SERIAL to the TV (see: adb devices)."; exit 1; fi
}

# adb shell, without reading our stdin and without Windows line endings.
tv() { adb shell "$@" </dev/null | tr -d '\r'; }


cmd_dump() {
  need_tv
  mkdir -p tv-dump
  tv getprop ro.product.model > tv-dump/model.txt
  tv pm list packages    | sed 's/^package://' | sort > tv-dump/all.txt
  echo "Saved tv-dump/ ($(wc -l < tv-dump/all.txt | tr -d ' ') packages on $(cat tv-dump/model.txt))."
}

cmd_disable() {
  local list="${1:-}"
  [[ -n "$list" ]] || { echo "Usage: $0 disable <list-file>"; exit 1; }
  [[ -f "$list" ]] || { echo "Can't find $list (in $(pwd))."; exit 1; }
  need_tv
  echo "Disabling on: $(tv getprop ro.product.model)"

  local off out ok=0 failed=0 pkg
  off="$(tv pm list packages -d | sed 's/^package://')"

  # Read the list on fd 3: adb would otherwise read stdin and eat the rest of the list.
  # The `|| [[ -n ]]` keeps a last line that has no newline.
  while IFS= read -r pkg <&3 || [[ -n "$pkg" ]]; do
    pkg="${pkg%%#*}"; pkg="${pkg//[[:space:]]/}"
    [[ -z "$pkg" ]] && continue
    if [[ "$pkg" =~ $PROTECT ]]; then echo "SKIP (protected): $pkg"; continue; fi
    if [[ "$pkg" =~ $NEVER ]]; then echo "SKIP (breaks Home on Google TV): $pkg"; continue; fi
    if grep -qxF "$pkg" <<<"$off"; then echo "already off: $pkg"; continue; fi
    out="$(tv pm disable-user --user 0 "$pkg" 2>&1 || true)"
    if [[ "$out" == *"new state: disabled"* ]]; then
      echo "disabled: $pkg"
      grep -qxF "$pkg" "$LOG" 2>/dev/null || echo "$pkg" >> "$LOG"
      ok=$((ok + 1))
    else
      echo "FAILED:   $pkg: ${out:-no output}"
      failed=$((failed + 1))
    fi
  done 3< "$list"
  echo "Disabled $ok, failed $failed. Log: $LOG"
  echo "Reboot the TV: adb reboot"
}

cmd_restore() {
  [[ -f "$LOG" ]] || { echo "Nothing to restore: $LOG doesn't exist."; exit 0; }
  need_tv
  local ok=0 failed=0 out pkg
  while IFS= read -r pkg <&3 || [[ -n "$pkg" ]]; do
    [[ -z "$pkg" ]] && continue
    out="$(tv pm enable --user 0 "$pkg" 2>&1 || true)"
    if [[ "$out" == *"new state: enabled"* ]]; then
      echo "enabled: $pkg"; ok=$((ok + 1))
    else
      echo "FAILED:  $pkg: ${out:-no output}"; failed=$((failed + 1))
    fi
  done 3< "$LOG"
  echo "Enabled $ok, failed $failed. Reboot the TV: adb reboot"
  [[ "$failed" == 0 ]] && rm -f "$LOG"
  [[ "$failed" == 0 ]]
}

case "${1:-}" in
  dump)    cmd_dump ;;
  disable) cmd_disable "${2:-}" ;;
  restore) cmd_restore ;;
  *) usage ;;
esac
