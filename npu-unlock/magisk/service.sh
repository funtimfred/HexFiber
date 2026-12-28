#!/system/bin/sh
# runs once boot completed: re-pin devfreq (min_freq is reset on boot) and re-check
MODDIR=${0%/*}
LOG=/data/local/tmp/npu-unlock.log

until [ "$(getprop sys.boot_completed)" = "1" ]; do sleep 1; done
echo "--- $(date) service" >> "$LOG"
[ -x "$MODDIR/npu_unlock" ] && "$MODDIR/npu_unlock" status >> "$LOG" 2>&1
for d in /sys/class/devfreq/*; do
  case "${d##*/}" in
    *cdsp*|*nsp*|*htp*) ;;
    *) continue ;;
  esac
  hi=$(tr ' ' '\n' < "$d/available_frequencies" 2>/dev/null | grep -v '^$' | sort -n | tail -n 1)
  [ -n "$hi" ] && echo "$hi" > "$d/min_freq" 2>/dev/null
  echo performance > "$d/governor" 2>/dev/null
done
exit 0
