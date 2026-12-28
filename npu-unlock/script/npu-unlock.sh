1	#!/system/bin/sh
2	# npu-unlock.sh - on-device driver for the RP6 (SM8550/kalama) NPU unlocker.
3	# Put npu_unlock + this in /data/local/tmp, then:  adb shell "su -c 'sh /data/local/tmp/npu-unlock.sh'"
4	# Or from a root shell:  sh npu-unlock.sh [all|env|nodes|libs|unlock|perf|status]
5	
6	set -u
7	DIR=$(cd "$(dirname "$0")" 2>/dev/null && pwd) || DIR=/data/local/tmp
8	BIN="$DIR/npu_unlock"
9	RULE="$DIR/npu-sepolicy.rule"
10	
11	say()  { echo "$*"; }
12	ok()   { echo "  [ok] $*"; }
13	warn() { echo "  [!!] $*"; }
14	
15	# ---------- root re-exec ----------
16	if [ "$(id -u)" != "0" ] && [ "${NPU_ROOT:-0}" != "1" ]; then
17	  if command -v su >/dev/null 2>&1; then
18	    NPU_ROOT=1 exec su -c "sh '$DIR/$(basename "$0")' $*"
19	  fi
20	  warn "not root and no su; continuing read-only"
21	fi
22	
23	step_env() {
24	  say "== env"
25	  say "  platform: $(getprop ro.board.platform 2>/dev/null)  soc: $(getprop ro.soc.model 2>/dev/null)"
26	  say "  android : $(getprop ro.build.version.release 2>/dev/null)  build: $(getprop ro.build.id 2>/dev/null)"
27	  say "  selinux : $(getenforce 2>/dev/null)  uid: $(id -u)"
28	  case "$(getprop ro.board.platform 2>/dev/null)" in
29	    kalama) ok "kalama = SM8550 = Snapdragon 8 Gen 2 (Hexagon v73 HTP)" ;;
30	    *) warn "board is not kalama; the unlock call may still work, caps will differ" ;;
31	  esac
32	}
33	
34	step_nodes() {
35	  say "== fastrpc nodes"
36	  ls -lZ /dev/fastrpc* 2>/dev/null | sed 's/^/  /' || warn "no /dev/fastrpc* nodes visible"
37	}
38	
39	step_libs() {
40	  say "== vendor fastrpc / qnn libs"
41	  for f in /vendor/lib64/libcdsprpc.so /vendor/lib64/libQnnHtp.so /vendor/lib64/libQnnHtpV73Stub.so; do
42	    if [ -f "$f" ]; then ok "$f"; else warn "missing $f"; fi
43	  done
44	  ls /vendor/lib64 2>/dev/null | grep -iE 'Qnn|cdsprpc|fastrpc|skel' | sed 's/^/  /'
45	}
46	
47	# Turn the newest avc denials into magiskpolicy rules and apply them live.
48	apply_avc_rules() {
49	  MP=$(command -v magiskpolicy 2>/dev/null || true)
50	  [ -n "$MP" ] || MP=/data/adb/magisk/magiskpolicy
51	  [ -x "$MP" ] || { warn "magiskpolicy not found; cannot self-fix SELinux"; return 1; }
52	  local n0="$1" n1 added=0 line s t c p rule
53	  dmesg 2>/dev/null | tail -n +$((n0 + 1)) | grep 'avc: *denied' > "$DIR/avc.last" 2>/dev/null
54	  if [ ! -s "$DIR/avc.last" ]; then
55	    logcat -d -b all 2>/dev/null | grep 'avc: *denied' | tail -n 20 > "$DIR/avc.last"
56	  fi
57	  while IFS= read -r line; do
58	    s=$(printf '%s' "$line" | sed -n 's/.*scontext=[^:]*:\([^:]*\):.*/\1/p')
59	    t=$(printf '%s' "$line" | sed -n 's/.*tcontext=[^:]*:\([^:]*\):.*/\1/p')
60	    c=$(printf '%s' "$line" | sed -n 's/.*tclass=\([^ ]*\).*/\1/p')
61	    p=$(printf '%s' "$line" | sed -n 's/.*denied { \([^}]*\) }.*/\1/p')
62	    [ -n "$s" ] && [ -n "$t" ] && [ -n "$c" ] && [ -n "$p" ] || continue
63	    rule="allow $s $t:$c { $p };"
64	    grep -qxF "$rule" "$RULE" 2>/dev/null && continue
65	    say "  rule: $rule"
66	    "$MP" --live "$rule" && { echo "$rule" >> "$RULE"; added=$((added + 1)); }
67	  done < "$DIR/avc.last"
68	  [ "$added" -gt 0 ] && ok "applied $added live rule(s); saved to $RULE"
69	  return 0
70	}
71	
72	step_unlock() {
73	  say "== unlock (unsigned module on cDSP)"
74	  [ -x "$BIN" ] || { warn "$BIN not found (build it, adb push it next to this script)"; return 1; }
75	  local n0 rc
76	  n0=$(dmesg 2>/dev/null | wc -l)
77	  "$BIN" unlock; rc=$?
78	  if [ $rc -ne 0 ]; then
79	    say "-- unlock failed ($rc); looking for SELinux denials in dmesg/logcat"
80	    apply_avc_rules "$n0"
81	    say "-- retry after sepolicy patch"
82	    n0=$(dmesg 2>/dev/null | wc -l)
83	    "$BIN" unlock; rc=$?
84	    if [ $rc -ne 0 ]; then apply_avc_rules "$n0"; "$BIN" unlock; rc=$?; fi
85	  fi
86	  [ $rc -eq 0 ] && ok "cDSP accepted unsigned module mode" || warn "still failing (rc=$rc) - see README error table; paste output back"
87	  return $rc
88	}
89	
90	step_perf() {
91	  say "== devfreq / perf hints"
92	  for d in /sys/class/devfreq/*; do
93	    [ -d "$d" ] || continue
94	    case "${d##*/}" in
95	      *cdsp*|*nsp*|*htp*) ;;
96	      *) continue ;;
97	    esac
98	    say "  ${d##*/}"
99	    if [ -r "$d/available_frequencies" ]; then
100	      hi=$(tr ' ' '\n' < "$d/available_frequencies" | grep -v '^$' | sort -n | tail -n 1)
101	      if [ -n "$hi" ] && [ -w "$d/min_freq" ]; then
102	        echo "$hi" > "$d/min_freq" 2>/dev/null && ok "min_freq -> $hi"
103	      fi
104	    fi
105	    [ -w "$d/governor" ] && echo performance > "$d/governor" 2>/dev/null && ok "governor -> performance"
106	    [ -r "$d/cur_freq" ] && say "    cur_freq = $(cat "$d/cur_freq" 2>/dev/null)"
107	  done
108	}
109	
110	step_status() {
111	  say "== status"
112	  "$BIN" status
113	  echo "-- probe"
114	  "$BIN" probe
115	  echo "-- saved rules: $( [ -f "$RULE" ] && wc -l < "$RULE" || echo 0 ) ($RULE)"
116	}
117	
118	# Install/refresh the Magisk boot module from \$DIR/magisk + the rules captured so far.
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
119	case "$CMD" in
120	  env)    step_env ;;
121	  nodes)  step_nodes ;;
122	  libs)   step_libs ;;
123	  unlock) step_env; step_unlock ;;
124	  perf)   step_perf ;;
125	  status) step_env; step_status ;;
126	  module) step_module ;;
  all)    step_env; step_nodes; step_libs; step_unlock; step_perf; step_status ;;
127	  *)      echo "usage: sh $0 [all|env|nodes|libs|unlock|perf|status|module]"; exit 2 ;;
128	esac
