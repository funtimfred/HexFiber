1	# npu-unlock — RP6 NPU unlocker (app + CLI)
2	
3	Retroid Pocket 6 = ==Snapdragon 8 Gen 2 (SM8550 "kalama")==, Hexagon ==v73 HTP== behind FastRPC on cDSP ==domain 3==.
4	The "unlock" flips cDSP domain 3 into unsigned-module mode, lets SELinux allow whatever the kernel complains about, and pins the
5	cdsp/nsp/htp devfreq nodes to their top step. Everything is probed with `remote_handle_control(GET_DSP_INFO)` so you see real caps.
6	
7	There are two ways to use it. **The phone-only way is the app**; the CLI is there for debugging.
8	
9	---
10	
11	## A. Phone-only: install the APK from GitHub Releases
12	
13	**One-time:** the repo has to exist on GitHub. From this folder:
14	
15	```bash
16	git init -b main
17	git add . && git commit -m "RP6 NPU unlocker: app + CI"
18	gh repo create rp6-npu-unlocker --public --source . --push     # or create on github.com and: git remote add origin <url> && git push -u origin main
19	```
20	
21	Pushing to `main` (or a tag `v0.2.0`) triggers `.github/workflows/build-apk.yml`: it installs NDK r27c, runs `make`, stages the binary +
22	script + magisk files as APK assets, builds the APK with Gradle 8.9, uploads it as an artifact, and **updates the `latest` GitHub Release**
23	(attaches `RP6-NPU-unlocker.apk`). **No Android Studio, no SDK, no PC build needed.**
24	
25	**On the RP6:**
26	
27	1. Open the repo's **Releases → latest → RP6-NPU-unlocker.apk** in the handheld browser and download it. (Debug-signed, so it installs fine;
28	   allow "install unknown apps" for the browser once.)
29	2. Install and open **RP6 NPU**.
30	3. Make sure Magisk root is active (the app shells out to `su`; first run will show a Magisk prompt — grant it).
31	4. Tap **Full run**. Read the log:
32	   - `== env` → should say `kalama = SM8550`
33	   - `== fastrpc nodes` → lists `/dev/fastrpc*` with labels
34	   - `== unlock` → `unsigned_module(domain=3, enable=1) -> 0 (ok)` is the win
35	   - `== status` → `cDSP (domain 3) current PD … UNSIGNED`, `arch_ver 73`
36	5. If unlock failed, the script already grabbed the new `avc: denied` lines, applied `magiskpolicy --live` rules and retried; saved rules are
37	   in `/data/local/tmp/npu-unlock/npu-sepolicy.rule` and printed in the log.
38	6. Tap **Boot module** to install the Magisk module (`npu_unlock_rp6`) with those saved rules + the binary; reboot to make it stick every boot.
39	   Log after reboot: `/data/local/tmp/npu-unlock.log`.
40	7. **Perf** re-pins devfreq immediately (the module does it at boot too).
41	
42	Buttons: **Full run** (= all steps), **Status**, **Unlock**, **Perf**, **Boot module**, **env**, **Clear**. Output is selectable — long-press to copy.
43	
44	### What the app actually does
45	- copies its bundled `npu_unlock` (aarch64 ELF), `npu-unlock.sh` and `magisk/*` from assets → app files → `/data/local/tmp/npu-unlock/` (via `su`, chmod 755);
46	- runs `su -c "sh /data/local/tmp/npu-unlock/npu-unlock.sh <cmd>"` and streams stdout+stderr into the on-screen log.
47	
48	Nothing else: no internet permission, ~1.5 MB.
49	
50	---
51	
52	## B. CLI / adb way (what you had before)
53	
54	```bash
55	make                                                        # NDK auto-detect; or ANDROID_NDK_HOME=...
56	adb push npu_unlock script/npu-unlock.sh /data/local/tmp/npu-unlock/
57	adb push magisk /data/local/tmp/npu-unlock/magisk
58	adb shell "su -c 'sh /data/local/tmp/npu-unlock/npu-unlock.sh'"          # all
59	adb shell "su -c 'sh /data/local/tmp/npu-unlock/npu-unlock.sh' unlock"   # one step: env|nodes|libs|unlock|perf|status|module|all
60	```
61	
62	## Layout
63	
64	```
65	npu-unlock/
66	  src/npu_unlock.c              probe | status | unlock | open <uri> | dev   (arm64, dlopen libcdsprpc.so)
67	  script/npu-unlock.sh          on-device driver: env, nodes, libs, unlock(+auto-sepolicy), perf, status, module
68	  magisk/                       boot module: module.prop, post-fs-data.sh, service.sh, sepolicy.rule
69	  app/                          Android app (no deps, single Activity, Java 17, minSdk 26)
70	  .github/workflows/build-apk.yml   NDK + Gradle -> artifact + GitHub Release "latest"
71	  Makefile                      make / make deploy / make device
72	```
73	
74	## Error table
75	
76	| output | meaning | next move |
77	|---|---|---|
78	| app says `could not start su` | Magisk root not installed / denied | open Magisk, grant RP6 NPU root |
79	| `dlopen libcdsprpc.so: ...` (rc=3) | can't reach vendor lib | run via root; check `/vendor/lib64/libcdsprpc*.so*` exists |
80	| `-13 (Permission denied)` / `-1` on unlock | SELinux or node perms | rules from `avc.last` were appended; paste them back |
81	| `0x8000xxxx` | fastrpc/DSP-side error | usually SELinux on skel path or wrong domain; paste `probe` |
82	| ARCH_VER != 73 | wrong device/domain | check `getprop ro.board.platform` |
83	| status shows UNSIGNED + unsigned PD yes | unlocked | next: QNN consumer app |
84	
85	## Next step: the consuming app (QNN)
86	
87	- `com.qualcomm.qti:qnn-runtime:2.44.0` aar → `app/src/main/jniLibs/arm64-v8a` (ships `libQnnHtpV73Skel.so`).
88	- Manifest: `android:extractNativeLibs="true"`, `<uses-native-library android:name="libcdsprpc.so" android:required="true"/>`.
89	- JNI: `ADSP_LIBRARY_PATH` = app's nativeLibraryDir, `dlopen("libQnnHtp.so")`, `QnnInterface_getProviders`, `backendCreate`.
90	- Reference: `pytorch/executorch/examples/qualcomm/qnn-htp-test`.
91	
92	## Known unknowns
93	
94	- RP6's exact SELinux label for `/dev/fastrpc-cdsp` (starter rule guesses `fastrpc_device`).
95	- Whether the cDSP is exposed at all in retail firmware, and the real devfreq node names.
96	- Whether `DSPRPC_CONTROL_UNSIGNED_MODULE` needs a reserved session first on this vendor build.
97	- App is **not yet compiled** — local Windows box has no NDK/Gradle; the first Actions run is the compile.
