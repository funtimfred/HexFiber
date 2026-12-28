#!/system/bin/sh
# runs after Magisk has applied sepolicy.rule and /vendor + /data are mounted
MODDIR=${0%/*}
LOG=/data/local/tmp/npu-unlock.log

i=0
while [ ! -e /dev/fastrpc-cdsp ] && [ $i -lt 40 ]; do sleep 0.5; i=$((i+1)); done
echo "--- $(date) post-fs-data" >> "$LOG"
[ -x "$MODDIR/npu_unlock" ] && "$MODDIR/npu_unlock" unlock >> "$LOG" 2>&1
exit 0
