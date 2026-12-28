#!/system/bin/sh
# npu-unlock.sh - on-device driver for HexFiber, the RP6-only (SM8550/kalama) NPU unlocker.
# Put npu_unlock + this in /data/local/tmp, then:  adb shell "su -c 'sh /data/local/tmp/npu-unlock.sh'"
# Or from a root shell:  sh npu-unlock.sh [all|env|nodes|libs|unlock|perf|status]

set -u
DIR=$(cd "$(dirname "$0")" 2>/dev/null && pwd) || DIR=/data/local/tmp
BIN="$DIR/npu_unlock"
RULE="$DIR/npu-sepolicy.rule"

say()  { echo "$*"; }
ok()   { echo "  [ok] $*"; }
warn() { echo "  [!!] $*"; }

# ---------- root re-exec ----------
if [ "$(id -u)" != "0" ] && [ "${NPU_ROOT:-0}" != "1" ]; then
  if command -v su >/dev/null 2>&1; then
    NPU_ROOT=1 exec su -c "sh '$DIR/$(basename "$0")' $*"
  fi
  warn "not root and no su; continuing read-only"
fi

# ---------- device guard: Retroid Pocket 6 only ----------
is_rp6() {
  p=$(getprop ro.board.platform 2>/dev/null | tr 'A-Z' 'a-z')
  soc=$(getprop ro.soc.model 2>/dev/null | tr 'A-Z' 'a-z')
  names=$(printf '%s %s %s %s' "$(getprop ro.product.manufacturer 2>/dev/null)" "$(getprop ro.product.model 2>/dev/null)" "$(getprop ro.product.device 2>/dev/null)" "$(getprop ro.product.brand 2>/dev/null)" | tr 'A-Z' 'a-z')
  case "$p $soc" in
    *kalama*|*sm8550*) ;;
    *) return 1 ;;
  esac
  echo "$names" | grep -qE 'retroid|pocket ?6|pocket_6|(^| )rp6( |$)' || return 1
  return 0
}

if ! is_rp6 && [ "${HEXFIBER_FORCE:-0}" != "1" ]; then
  say "== device guard"
  warn "unsupported device: $(getprop ro.product.manufacturer 2>/dev/null) $(getprop ro.product.model 2>/dev/null) [$(getprop ro.board.platform 2>/dev/null) / $(getprop ro.soc.model 2>/dev/null)]"
  warn "HexFiber only supports the Retroid Pocket 6 (SM8550 / kalama). Set HEXFIBER_FORCE=1 to override."
  exit 3
fi

step_env() {
  say "== env"
  say "  platform: $(getprop ro.board.platform 2>/dev/null)  soc: $(getprop ro.soc.model 2>/dev/null)"
  say "  android : $(getprop ro.build.version.release 2>/dev/null)  build: $(getprop ro.build.id 2>/dev/null)"
  say "  selinux : $(getenforce 2>/dev/null)  uid: $(id -u)"
  case "$(getprop ro.board.platform 2>/dev/null)" in
    kalama) ok "kalama = SM8550 = Snapdragon 8 Gen 2 (Hexagon v73 HTP)" ;;
    *) warn "board is not kalama - not a Retroid Pocket 6 (SM8550)" ;;
  esac
}

step_nodes() {
  say "== fastrpc nodes"
  ls -lZ /dev/fastrpc* 2>/dev/null | sed 's/^/  /' || warn "no /dev/fastrpc* nodes visible"
}

step_libs() {
  say "== vendor fastrpc / qnn libs"
  for f in /vendor/lib64/libcdsprpc.so /vendor/lib64/libQnnHtp.so /vendor/lib64/libQnnHtpV73Stub.so; do
    if [ -f "$f" ]; then ok "$f"; else warn "missing $f"; fi
  done
  ls /vendor/lib64 2>/dev/null | grep -iE 'Qnn|cdsprpc|fastrpc|skel' | sed 's/^/  /'
}

# Turn the newest avc denials into magiskpolicy rules and apply them live.
apply_avc_rules() {
  MP=$(command -v magiskpolicy 2>/dev/null || true)
  [ -n "$MP" ] || MP=/data/adb/magisk/magiskpolicy
  [ -x "$MP" ] || { warn "magiskpolicy not found; cannot self-fix SELinux"; return 1; }
  local n0="$1" n1 added=0 line s t c p rule
  dmesg 2>/dev/null | tail -n +$((n0 + 1)) | grep 'avc: *denied' > "$DIR/avc.last" 2>/dev/null
  if [ ! -s "$DIR/avc.last" ]; then
    logcat -d -b all 2>/dev/null | grep 'avc: *denied' | tail -n 20 > "$DIR/avc.last"
  fi
  while IFS= read -r line; do
    s=$(printf '%s' "$line" | sed -n 's/.*scontext=[^:]*:\([^:]*\):.*/\1/p')
    t=$(printf '%s' "$line" | sed -n 's/.*tcontext=[^:]*:\([^:]*\):.*/\1/p')
    c=$(printf '%s' "$line" | sed -n 's/.*tclass=\([^ ]*\).*/\1/p')
    p=$(printf '%s' "$line" | sed -n 's/.*denied { \([^}]*\) }.*/\1/p')
    [ -n "$s" ] && [ -n "$t" ] && [ -n "$c" ] && [ -n "$p" ] || continue
    rule="allow $s $t:$c { $p };"
    grep -qxF "$rule" "$RULE" 2>/dev/null && continue
    say "  rule: $rule"
    "$MP" --live "$rule" && { echo "$rule" >> "$RULE"; added=$((added + 1)); }
  done < "$DIR/avc.last"
  [ "$added" -gt 0 ] && ok "applied $added live rule(s); saved to $RULE"
  return 0
}

step_unlock() {
  say "== unlock (unsigned module on cDSP)"
  [ -x "$BIN" ] || { warn "$BIN not found (build it, adb push it next to this script)"; return 1; }
  local n0 rc
  n0=$(dmesg 2>/dev/null | wc -l)
  "$BIN" unlock; rc=$?
  if [ $rc -ne 0 ]; then
    say "-- unlock failed ($rc); looking for SELinux denials in dmesg/logcat"
    apply_avc_rules "$n0"
    say "-- retry after sepolicy patch"
    n0=$(dmesg 2>/dev/null | wc -l)
    "$BIN" unlock; rc=$?
    if [ $rc -ne 0 ]; then apply_avc_rules "$n0"; "$BIN" unlock; rc=$?; fi
  fi
  [ $rc -eq 0 ] && ok "cDSP accepted unsigned module mode" || warn "still failing (rc=$rc) - see README error table; paste output back"
  return $rc
}

step_perf() {
  say "== devfreq / perf hints"
  for d in /sys/class/devfreq/*; do
    [ -d "$d" ] || continue
    case "${d##*/}" in
      *cdsp*|*nsp*|*htp*) ;;
      *) continue ;;
    esac
    say "  ${d##*/}"
    if [ -r "$d/available_frequencies" ]; then
      hi=$(tr ' ' '\n' < "$d/available_frequencies" | grep -v '^$' | sort -n | tail -n 1)
      if [ -n "$hi" ] && [ -w "$d/min_freq" ]; then
        echo "$hi" > "$d/min_freq" 2>/dev/null && ok "min_freq -> $hi"
      fi
    fi
    [ -w "$d/governor" ] && echo performance > "$d/governor" 2>/dev/null && ok "governor -> performance"
    [ -r "$d/cur_freq" ] && say "    cur_freq = $(cat "$d/cur_freq" 2>/dev/null)"
  done
}

step_status() {
  say "== status"
  "$BIN" status
  echo "-- probe"
  "$BIN" probe
  echo "-- saved rules: $( [ -f "$RULE" ] && wc -l < "$RULE" || echo 0 ) ($RULE)"
}

# Install/refresh the Magisk boot module from \$DIR/magisk + the rules captured so far.
step_module() {
  say "== install Magisk boot module"
  local mod=/data/adb/modules/npu_unlock_rp6
  if [ ! -d /data/adb/modules ]; then warn "/data/adb/modules not found (Magisk not installed?)"; return 1; fi
  if [ ! -d "$DIR/magisk" ]; then warn "$DIR/magisk missing; push the assets first"; return 1; fi
  mkdir -p "$mod"
  cp "$DIR/magisk/module.prop" "$mod/module.prop"
  cp "$DIR/magisk/post-fs-data.sh" "$DIR/magisk/service.sh" "$mod/"
  chmod 755 "$mod/post-fs-data.sh" "$mod/service.sh"
  cp "$BIN" "$mod/npu_unlock" && chmod 755 "$mod/npu_unlock"
  cat "$DIR/magisk/sepolicy.rule" > "$mod/sepolicy.rule"
  if [ -s "$RULE" ]; then
    while IFS= read -r line; do
      [ -n "$line" ] || continue
      case "$line" in \#*) continue ;; esac
      grep -qxF "$line" "$mod/sepolicy.rule" 2>/dev/null || echo "$line" >> "$mod/sepolicy.rule"
    done < "$RULE"
  fi
  # Magisk needs these markers for a module to be live on next boot
  touch "$mod/update"
  ok "module at $mod ($(wc -l < "$mod/sepolicy.rule" | tr -d ' ') sepolicy lines) - reboot to apply"
}

CMD="${1:-all}"
case "$CMD" in
  env)    step_env ;;
  nodes)  step_nodes ;;
  libs)   step_libs ;;
  unlock) step_env; step_unlock ;;
  perf)   step_perf ;;
  status) step_env; step_status ;;
  module) step_module ;;
  all)    step_env; step_nodes; step_libs; step_unlock; step_perf; step_status ;;
  *)      echo "usage: sh $0 [all|env|nodes|libs|unlock|perf|status|module]"; exit 2 ;;
esac
