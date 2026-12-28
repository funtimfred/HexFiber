# HexFiber — RP6 NPU unlocker (app + CLI)

Retroid Pocket 6 = Snapdragon 8 Gen 2 (SM8550 "kalama"), Hexagon v73 HTP behind FastRPC on cDSP domain 3.
Stock RP6 boots with the cDSP device-tree node switched off (`status = "no"`), so the job has two halves:

1. **activate** — switch the cDSP back on *in RAM* (kernel module `hexfiber_npu.ko`) and start it;
   nothing is flashed, nothing is unlocked, nothing is wiped; a reboot reverts it.
2. **unlock** — flip cDSP domain 3 into unsigned-module mode, fix SELinux the easy way (permissive for
   this boot) or with live `magiskpolicy` rules when Magisk is there, pin cdsp/nsp/htp devfreq to the top
   step, and probe real caps with `remote_handle_control(GET_DSP_INFO)`.

**RP6 only.** App checks `ro.board.platform`/`ro.soc.model` + the Retroid/Pocket 6 model string; the script
does the same guard (`HEXFIBER_FORCE=1` overrides).

## Run without Magisk (the recommended way)

The RP6 ships **Handheld Settings → Advanced → Run script as Root** — the stock root entry, same kind of
thing as AYN's "Run script as Root" that Thor NPU Kit uses. The picker wants a **file**, so HexFiber writes one.

The entry opens a **file picker** (no text box), so `Prepare` writes a script you can pick:

1. HexFiber → **Prepare (no Magisk)**. It builds **`HexFiber.sh`** — one file with the whole payload
   embedded as base64 (binary, `npu-unlock.sh`, `hexfiber_npu.ko`, `magisk/`) — and saves it at:
   ```
   /storage/emulated/0/Download/HexFiber.sh     (copy also at /storage/emulated/0/HexFiber.sh)
   ```
2. **Handheld Settings → Advanced → Run script as Root** → pick **Downloads → HexFiber.sh** → run.
3. HexFiber → **Read report** (result pops up in a dialog with Close / Copy / Import file...).

The script needs no other file: it decodes the embedded payload to `/data/local/tmp/hf`, chmods it, runs
`npu-unlock.sh all`, and logs everything from its first line. The log lands in `/data/local/tmp/hf-report.txt`
and is then copied to the app's internal `files/report.txt`, `Android/data/gg.superbot.rp6npu/files/report.txt`,
`Download/HexFiber-report.txt` and `/sdcard/HexFiber-report.txt`. Each target is write-tested first (append test, else
delete + recreate, chmod 666, chown to the app uid) and only writable ones are teed into — v0.8.0 seeded empty files
root could not overwrite, which left them blank. `setenforce 0` runs before the tests so root can write app storage.
**Read report** shows the newest readable copy in a dialog and, when none has data, lists every path it checked with
`missing` / `empty (time)` / `NOT readable`. Before touching the module the log records uid, SELinux, PATH, which of
`base64`/`tee`/`insmod`/`setenforce` exist, the sink list and the decoded size of each payload file — so an early stop is visible.

### Steps and what "ok" looks like

```
== env        platform: kalama  soc: SM8550  android: 13 ...
== nodes      32300000.hexagon-npu = offline fw=cdsp.mdt   (before activate)
== activate   insmod /data/local/tmp/hf/hexfiber_npu.ko
              remoteproc: remoteproc3 (32300000.hexagon-npu) state=running
              [ok] cDSP running (fw=cdsp.mdt)
== unlock     unsigned_module(domain=3, enable=1) -> 0 (ok)
              [ok] cDSP accepted unsigned module mode
== perf       cdsp/nsp/htp -> max freq, performance governor
== status     cDSP (domain 3) ... UNSIGNED, arch_ver 73
```

### What `hexfiber_npu.ko` is

A hand-built kernel module (like Thor NPU Kit's `thor_npu.ko`, GPL-2.0) compiled by NDK clang only, no
kernel source tree: it finds `/soc/remoteproc-cdsp@32300000`, checks its `compatible` contains
`cdsp-pas` and its `status` is `no`, points the status at `ok` (3 bytes, in the live device tree) and calls
`of_platform_device_create()`. The stock `qcom_q6v5_pas` driver + `qcom,msm-cdsp-loader` then boot
`cdsp.mdt` from the modem partition. Kernel ABI: Android 13 frozen 5.15 KMI (`android13-8`), the same
vermagic/symbol CRCs the Thor module uses. If the kernel refuses it, the report shows exactly why.

## Optional: Magisk / su

If Magisk (or KernelSU/APatch) is installed, the app's su buttons work too: **Full run** (same steps through
`su`), **Status**, **Unlock**, **Perf**, **Boot module**, **Root check**.

**Boot module** installs `/data/adb/modules/npu_unlock_rp6` (binary + `hexfiber_npu.ko` + saved
`sepolicy.rule` + `service.sh`) so a reboot re-runs the unlock after boot. **Root check** prints SELinux,
installed root manager, an `ls -l` of every `su` path, then probes each path and ends with a verdict.

## Error table (first thing to read in the report)

| report line | meaning | next |
|---|---|---|
| `module load failed: ... version magic ... should be ...` | RP6 kernel is not the android13-8 5.15 KMI this .ko was built for | send the line; rebuild module for the right KMI |
| `module load failed: ... disagrees about version of symbol ...` | same, symbol CRC mismatch | send the line |
| `this device has no /soc/remoteproc-cdsp@32300000` | not stock RP6 DT (or different firmware) | send `== env` + `== nodes` |
| `DT node is already enabled but no 32300000.* remoteproc exists` | DT was not the lock on this firmware | send report |
| `cDSP did not reach running` | driver refused firmware start (bad start can reboot the RP6) | save work, reboot, send dmesg lines from report |
| `still failing ... part defective / cdsp_status: 0` | `frpc-adsprpc.ko` PART_COMP fuse gate (see puzzled-pancake/rp6-npu-unlock §4.4) | next patch: bypass at runtime |
| `ENOENT` / `cannot exec` on `su` | no Magisk — use **Prepare (no Magisk)**, not the su buttons | |
| `no report data yet` / `empty` files | the Handheld Settings run never started, or the runner refused the script | pick `Downloads/HexFiber.sh` in Run script as Root again; Import `iport_log.txt` (the runner's own log) |

## QNN consumer notes (after the unlock is green)

- `<uses-native-library android:name="libcdsprpc.so" />` in the AndroidManifest of your app.
- Push QAIRT / QNN HTP libs to `/data/local/tmp/qnn` and set `ADSP_LIBRARY_PATH=/data/local/tmp/qnn;/vendor/lib64`.
- `QnnDspBackend` via `libQnnHtp.so` + `libQnnHtpV73Stub.so` from `/vendor/lib64`; unsigned stub skel
  (`QnnHtpV73Skel.so`, built for Hexagon v73) loads from `ADSP_LIBRARY_PATH` once domain 3 is in
  unsigned-module mode.

## Known unknowns

- The activation module has not run on a real RP6 yet; the first run report will tell.
- The PART_COMP fuse gate in RP6's `frpc-adsprpc.ko` may still block userspace FastRPC sessions even
  with the DSP up (independent write-up by puzzled-pancake/rp6-npu-unlock §4.4).
- RP6 firmware updates can change the DT / module ABI; the script reports rather than guesses.

## Credits

- [daniel-h-0/thor-npu-kit](https://github.com/daniel-h-0/thor-npu-kit) — the runtime DT-flip module and
  Run-script-as-root approach (GPL-2.0).
- [puzzled-pancake/rp6-npu-unlock](https://github.com/puzzled-pancake/rp6-npu-unlock) — RP6 cDSP lock RE.
- [schindlershadow/retroid-pocket-6-root](https://github.com/schindlershadow/retroid-pocket-6-root) — RP6
  "Run script as Root" entry.
