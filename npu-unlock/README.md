# HexFiber — RP6 NPU unlocker (app + CLI)

Retroid Pocket 6 = Snapdragon 8 Gen 2 (SM8550 "kalama"), Hexagon v73 HTP behind FastRPC on cDSP domain 3.
The unlock flips cDSP domain 3 into unsigned-module mode, turns the `avc: denied` lines that appear into
`magiskpolicy --live` rules, and pins the cdsp/nsp/htp devfreq nodes to their top step.
Everything is probed with `remote_handle_control(GET_DSP_INFO)` so you see real caps.

**RP6 only.** The app checks `ro.board.platform`/`ro.soc.model` (kalama/SM8550) + the Retroid/Pocket 6
model string and disables its buttons otherwise; `npu-unlock.sh` does the same guard (`HEXFIBER_FORCE=1` overrides it).

## App (phone-only)

1. Download `HexFiber.apk` from **Releases → latest** on the RP6 and install it.
   (If you installed the earlier "RP6 NPU" app, uninstall it first — different signing key.)
2. Open **HexFiber** → **Root check** → approve the Magisk prompt.
3. **Full run** → read the log:
   - `== env` → `kalama = SM8550`
   - `== unlock` → `unsigned_module(domain=3, enable=1) -> 0 (ok)` is the win
   - `== status` → `cDSP (domain 3) current PD ... UNSIGNED`, `arch_ver 73`
4. **Boot module** → reboot (installs Magisk module `npu_unlock_rp6`, log at `/data/local/tmp/npu-unlock.log`).

### Root / Magisk prompt troubleshooting
The app probes `/debug_ramdisk/su`, `/system/bin/su`, `/system/xbin/su`, `/sbin/su`, `/su/bin/su`,
`/magisk/.core/bin/su` and finally `su` on PATH, waiting up to 90 s each for approval, and logs what happened.
If none of them prompts: Magisk → Superuser access = *Apps and ADB*; allow *Display over other apps* for Magisk;
check the notification shade; remove/retoggle HexFiber's entry in Magisk → Superuser.

### Update manager
**Update** (plus a silent check at launch) reads `https://api.github.com/repos/funtimfred/HexFiber/releases/latest`,
compares `tag_name` with the installed `versionName`, downloads the release's `.apk` to `files/updates/update.apk`
and opens the system installer via the app's own `ApkProvider` (`content://gg.superbot.rp6npu.apks/update.apk`).
CI signs with `signing/hexfiber.jks` (generated once and committed by the workflow) so installs upgrade in place.

## CLI / adb

```bash
make                                                        # NDK auto-detect; or ANDROID_NDK_HOME=...
adb push npu_unlock script/npu-unlock.sh /data/local/tmp/npu-unlock/
adb push magisk /data/local/tmp/npu-unlock/magisk
adb shell "su -c 'sh /data/local/tmp/npu-unlock/npu-unlock.sh'"          # all
adb shell "su -c 'sh /data/local/tmp/npu-unlock/npu-unlock.sh' unlock"   # env|nodes|libs|unlock|perf|status|module|all
```

## Layout

```
npu-unlock/
  src/npu_unlock.c              probe | status | unlock | open <uri> | dev   (arm64, dlopen libcdsprpc.so)
  script/npu-unlock.sh          on-device driver: device guard, env, nodes, libs, unlock(+auto-sepolicy), perf, status, module
  magisk/                       boot module: module.prop, post-fs-data.sh, service.sh, sepolicy.rule
  app/                          Android app (Java, no deps, minSdk 26): MainActivity + ApkProvider
  signing/                      stable build key (added by CI)
  Makefile                      make / make deploy / make device
```

## Error table

| output | meaning | next move |
|---|---|---|
| `unmatched device` / buttons disabled | not a Retroid Pocket 6 | expected — HexFiber is RP6-only |
| app says `root: NOT available` | su not found or denied | see Root troubleshooting above |
| `dlopen libcdsprpc.so: ...` (rc=3) | can't reach vendor lib | run via root; check `/vendor/lib64/libcdsprpc*.so*` exists |
| `-13 (Permission denied)` / `-1` on unlock | SELinux or node perms | rules from `avc.last` were applied live; paste them back |
| `0x8000xxxx` | fastrpc/DSP-side error | usually SELinux on skel path or wrong domain; paste `probe` |
| ARCH_VER != 73 | wrong device/domain | check `getprop ro.board.platform` |
| status shows UNSIGNED + unsigned PD yes | unlocked | next: QNN consumer app |

## Next step: the consuming app (QNN)

- `com.qualcomm.qti:qnn-runtime:2.44.0` aar → `app/src/main/jniLibs/arm64-v8a` (ships `libQnnHtpV73Skel.so`).
- Manifest: `android:extractNativeLibs="true"`, `<uses-native-library android:name="libcdsprpc.so" android:required="true"/>`.
- JNI: `ADSP_LIBRARY_PATH` = app's nativeLibraryDir, `dlopen("libQnnHtp.so")`, `QnnInterface_getProviders`, `backendCreate`.
- Reference: `pytorch/executorch/examples/qualcomm/qnn-htp-test`.

## Known unknowns

- RP6's exact SELinux label for `/dev/fastrpc-cdsp` (starter rule guesses `fastrpc_device`).
- Whether the cDSP is exposed at all in retail firmware, and the real devfreq node names.
- Whether `DSPRPC_CONTROL_UNSIGNED_MODULE` needs a reserved session first on this vendor build.
- The binary has been compiled by CI, but nobody has run it on an RP6 yet — expect the first failure in the script log.
