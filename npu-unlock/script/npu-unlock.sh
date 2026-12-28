#!/system/bin/sh
# npu-unlock.sh - on-device driver for HexFiber, the RP6-only (SM8550/kalama) NPU unlocker.
# Run from a root shell (Magisk su, or Retroid's own Handheld Settings -> Advanced -> Run script as Root):
#   sh npu-unlock.sh [all|env|nodes|libs|activate|unlock|perf|status|module]

set -u
PATH=/system/bin:/system/xbin:/vendor/bin:$PATH
export PATH
# v1.4: no dirname dependency (the Handheld Settings runner PATH can be bare); the ${0%/*} form works when $0 is a path
if [ -n "${NPU_DIR:-}" ]; then
  DIR="$NPU_DIR"
else
  case "${0:-}" in
    */*) DIR="${0%/*}" ;;
    *)   DIR=$(cd "$(dirname "$0")" 2>/dev/null && pwd) || DIR=/data/local/tmp ;;
  esac
fi
[ -n "$DIR" ] || DIR=/data/local/tmp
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

# SELinux permissive for this boot if we can: without Magisk there is no magiskpolicy, and both the
# unsigned-module ioctl and the fastrpc device nodes need the relaxed policy. Clears on reboot.
soft_permissive() {
  [ "$(getenforce 2>/dev/null)" = "Enforcing" ] || return 1
  if setenforce 0 2>/dev/null; then
    ok "SELinux -> Permissive (until reboot) - Thor NPU Kit needs the same"
    return 0
  fi
  return 1
}

cdsp_node() { for q in /sys/class/remoteproc/remoteproc*; do case "$(cat "$q/name" 2>/dev/null)" in 32300000.*) echo "$q"; return ;; esac; done; }

step_env() {
  say "== env"
  say "  platform: $(getprop ro.board.platform 2>/dev/null)  soc: $(getprop ro.soc.model 2>/dev/null)"
  say "  android : $(getprop ro.build.version.release 2>/dev/null)  build: $(getprop ro.build.id 2>/dev/null)  fingerprint: $(getprop ro.vendor.build.fingerprint 2>/dev/null)"
  say "  selinux : $(getenforce 2>/dev/null)  uid: $(id -u)  kernel: $(uname -r 2>/dev/null)"
  case "$(getprop ro.board.platform 2>/dev/null)" in
    kalama) ok "kalama = SM8550 = Snapdragon 8 Gen 2 (Hexagon v73 HTP)" ;;
    *) warn "board is not kalama - not a Retroid Pocket 6 (SM8550)" ;;
  esac
}

step_nodes() {
  say "== fastrpc nodes"
  ls -lZ /dev/fastrpc* 2>/dev/null | sed 's/^/  /' || warn "no /dev/fastrpc* nodes visible"
  say "== remoteproc"
  for q in /sys/class/remoteproc/remoteproc*; do
    [ -d "$q" ] || continue
    say "  ${q##*/}: $(cat "$q/name" 2>/dev/null) = $(cat "$q/state" 2>/dev/null) fw=$(cat "$q/firmware" 2>/dev/null)"
  done
}

step_libs() {
  say "== vendor fastrpc / qnn libs"
  for f in /vendor/lib64/libcdsprpc.so /vendor/lib64/libQnnHtp.so /vendor/lib64/libQnnHtpV73Stub.so; do
    if [ -f "$f" ]; then ok "$f"; else warn "missing $f"; fi
  done
  ls /vendor/lib64 2>/dev/null | grep -iE 'Qnn|cdsprpc|fastrpc|skel' | sed 's/^/  /'
}

# Start a registered but offline cDSP the normal remoteproc way.
start_cdsp() {
  local q state i
  q=$(cdsp_node)
  [ -n "$q" ] || return 1
  state=$(cat "$q/state" 2>/dev/null)
  say "  remoteproc: ${q##*/} name=$(cat "$q/name" 2>/dev/null) state=$state"
  if [ "$state" = "running" ]; then ok "cDSP already running"; return 0; fi
  [ "$state" = "offline" ] || { warn "cDSP is in an unexpected state ($state)"; return 1; }
  echo enabled > "$q/recovery" 2>/dev/null || warn "could not enable processor recovery (optional)"
  echo start > "$q/state" 2>/dev/null || { warn "cDSP refused 'start'"; return 1; }
  i=0
  while [ "$(cat "$q/state" 2>/dev/null)" != "running" ] && [ $i -lt 15 ]; do sleep 1; i=$((i + 1)); done
  if [ "$(cat "$q/state" 2>/dev/null)" = "running" ]; then
    ok "cDSP running (fw=$(cat "$q/firmware" 2>/dev/null))"
    dmesg 2>/dev/null | grep -E 'hexfiber_npu|hexagon-npu|cdsp\.mdt|remote processor' | tail -n 4 | sed 's/^/    /'
    return 0
  fi
  warn "cDSP did not reach running (state=$(cat "$q/state" 2>/dev/null))"
  dmesg 2>/dev/null | grep -E 'hexfiber_npu|hexagon-npu|cdsp|q6v5|fastrpc' | tail -n 8 | sed 's/^/    /'
  return 1
}

# Thor-style runtime activation: flip the DT status word in RAM with a tiny kernel module, then start
# the DSP. Nothing is flashed; a reboot clears it.
kcrc() {
  local sym="$1" m k w
  for m in $(grep -l -a "$sym" /vendor_dlkm/lib/modules/*.ko /vendor/lib/modules/*.ko 2>/dev/null); do
    for k in $(grep -a -b -o "$sym" "$m" 2>/dev/null | cut -d: -f1); do
      [ "$k" -ge 8 ] 2>/dev/null || continue
      w=$(od -A n -t x4 -j $((k - 8)) -N 8 "$m" 2>/dev/null | tr -s ' ' | sed 's/^ //')
      [ "${w#* }" = 00000000 ] && [ "${w%% *}" != 00000000 ] || continue
      [ "$(od -A n -t x1 -j $((k + ${#sym})) -N 1 "$m" 2>/dev/null | tr -d ' ')" = 00 ] || continue
      echo "${w%% *}"; return 0
    done
  done
}

step_activate() {
  say "== activate (cDSP on in RAM; no flashing, clears on reboot)"
  soft_permissive >/dev/null 2>&1 || true
  local q st ko dump prev i msg up md e sym want got compat
  q=$(cdsp_node)
  if [ -n "$q" ]; then say "  already registered: ${q##*/}"; start_cdsp; return $?; fi
  st=$(tr -d '\0' < /proc/device-tree/soc/remoteproc-cdsp@32300000/status 2>/dev/null)
  compat=$(tr '\0' ' ' < /proc/device-tree/soc/remoteproc-cdsp@32300000/compatible 2>/dev/null)
  say "  /proc/device-tree/soc/remoteproc-cdsp@32300000 status=${st:-<missing>} compat=${compat:-<missing>}"
  case "$st" in
    no) ;;
    ok|okay) warn "DT node is already enabled but no 32300000.* remoteproc exists - unexpected firmware"; return 1 ;;
    *) warn "no remoteproc-cdsp node found - is this stock RP6 firmware?"; return 1 ;;
  esac
  md=$(cat /proc/sys/kernel/modules_disabled 2>/dev/null)
  say "  modules_disabled=${md:-?}"
  [ "$md" = "1" ] && { warn "kernel has modules_disabled=1; cannot insmod"; return 1; }
  say "  checking vendor module symbol CRCs vs hexfiber_npu.ko:"
  for e in module_layout:0222dd63 _printk:92997ed8 of_find_node_opts_by_path:160c9308 of_find_property:ba82ac8f of_platform_device_create:9b0800fe; do
    sym="${e%%:*}"; want="${e#*:}"; got=$(kcrc "$sym")
    say "    $sym: kernel=${got:-?} module=$want"
  done
  # Boot-race guard (same reason as Thor NPU Kit): wait for Android's one-shot boot_cdsp writer (~61s)
  if pgrep -f '[b]oot_cdsp/boot' >/dev/null 2>&1; then
    say "  waiting for vendor boot_cdsp writer to finish..."
    i=0; while pgrep -f '[b]oot_cdsp/boot' >/dev/null 2>&1 && [ $i -lt 70 ]; do sleep 1; i=$((i + 1)); done
  fi
  up=$(cut -d. -f1 /proc/uptime 2>/dev/null)
  if [ -n "$up" ] && [ "$up" -lt 70 ] 2>/dev/null; then
    say "  uptime=${up}s (<70s) - waiting $((70 - up))s so vendor boot_cdsp init does not race"
    sleep $((70 - up))
  fi
  ko="$DIR/hexfiber_npu.ko"
  [ -f "$ko" ] || { warn "missing $ko (payload incomplete - re-run Prepare in the app)"; return 1; }
  dump=/sys/module/qcom_dload_mode/parameters/download_mode
  prev=""
  if [ -r "$dump" ]; then
    prev=$(cat "$dump" 2>/dev/null)
    case "$prev" in 0|N) ;; 1|Y) echo 0 > "$dump" 2>/dev/null && say "  crash-dump mode -> 0" ;; esac
  fi
  say "  insmod $ko"
  if ! msg=$(insmod "$ko" 2>&1); then
    warn "module load failed: $msg"
    dmesg 2>/dev/null | grep -iE 'hexfiber_npu|module|version|disagrees|vermagic' | tail -n 6 | sed 's/^/    /'
    case "$prev" in 1|Y) echo "$prev" > "$dump" 2>/dev/null ;; esac
    say "    -> paste the symbol CRC table above and I will rebuild hexfiber_npu.ko with your RP6's exact CRCs"
    return 1
  fi
  i=0
  while [ -z "$(cdsp_node)" ] && [ $i -lt 10 ]; do sleep 1; i=$((i + 1)); done
  q=$(cdsp_node)
  if [ -z "$q" ]; then
    warn "kernel accepted the module but no 32300000.* remoteproc appeared"
    dmesg 2>/dev/null | grep hexfiber_npu | tail -n 2 | sed 's/^/    /'
    return 1
  fi
  say "  created: $(cat "$q/name" 2>/dev/null)"
  start_cdsp
}
# Turn the newest avc denials into magiskpolicy rules and apply them live (Magisk only).
apply_avc_rules() {
  MP=$(command -v magiskpolicy 2>/dev/null || true)
  [ -n "$MP" ] || MP=/data/adb/magisk/magiskpolicy
  [ -x "$MP" ] || return 1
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
  return 1
}

step_unlock() {
  say "== unlock (unsigned module on cDSP)"
  [ -x "$BIN" ] || { warn "$BIN not found (build it, adb push it next to this script)"; return 1; }
  local n0 rc
  soft_permissive >/dev/null 2>&1 || true
  n0=$(dmesg 2>/dev/null | wc -l)
  "$BIN" unlock; rc=$?
  if [ $rc -ne 0 ]; then
    say "-- unlock failed ($rc); looking for SELinux denials in dmesg/logcat"
    if apply_avc_rules "$n0"; then
      say "-- retry after live sepolicy patch"
      n0=$(dmesg 2>/dev/null | wc -l)
      "$BIN" unlock; rc=$?
      [ $rc -eq 0 ] || apply_avc_rules "$n0" >/dev/null 2>&1
    fi
    if [ $rc -ne 0 ]; then
      say "-- no Magisk policy tool: retry with SELinux permissive"
      soft_permissive || true
      "$BIN" unlock; rc=$?
    fi
    if [ $rc -ne 0 ]; then
      dmesg 2>/dev/null | grep -iE 'fastrpc|adsprpc|part defective|cdsp' | tail -n 6 | sed 's/^/    /'
      warn "still failing (rc=$rc) - if dmesg says 'part defective'/'cdsp_status: 0', that is the frpc-adsprpc.ko PART_COMP fuse gate described in README; paste this log"
    fi
  fi
  [ $rc -eq 0 ] && ok "cDSP accepted unsigned module mode" || true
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

# Install/refresh the Magisk boot module from $DIR/magisk + the rules captured so far.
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
  [ -f "$DIR/hexfiber_npu.ko" ] && cp "$DIR/hexfiber_npu.ko" "$mod/hexfiber_npu.ko"
  cat "$DIR/magisk/sepolicy.rule" > "$mod/sepolicy.rule"
  if [ -s "$RULE" ]; then
    while IFS= read -r line; do
      [ -n "$line" ] || continue
      case "$line" in \#*) continue ;; esac
      grep -qxF "$line" "$mod/sepolicy.rule" 2>/dev/null || echo "$line" >> "$mod/sepolicy.rule"
    done < "$RULE"
  fi
  touch "$mod/update"
  ok "module at $mod ($(wc -l < "$mod/sepolicy.rule" | tr -d ' ') sepolicy lines) - reboot to apply"
}

CMD="${1:-all}"
case "$CMD" in
  env)      step_env ;;
  nodes)    step_nodes ;;
  libs)     step_libs ;;
  activate) step_env; step_activate ;;
  unlock)   step_env; step_unlock ;;
  perf)     step_perf ;;
  status)   step_env; step_nodes; step_status ;;
  module)   step_module ;;
  all)      step_env; step_nodes; step_libs; step_activate; step_unlock; step_perf; step_status ;;
  *)        echo "usage: sh $0 [all|env|nodes|libs|activate|unlock|perf|status|module]"; exit 2 ;;
esac


