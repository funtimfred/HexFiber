# HexFiber

Turns the **Hexagon NPU (cDSP) on in RAM** on a **Retroid Pocket 6** and puts cDSP domain 3 into
**unsigned-module mode** so your own code / QNN HTP can drive it — **no wipe, no PC, no Magisk, no flashing**.

> **Retroid Pocket 6 only.** HexFiber checks `ro.board.platform`/`ro.soc.model` (kalama/SM8550) + the
> Retroid/Pocket 6 model string and disables its buttons on anything else.

## How to run it (v1.4.0) — Prepare, pick HexFiber.sh, Read report

Same idea as the **AYN Thor NPU Kit**: the RP6 ships a hidden **Run script as Root** entry in
**Handheld Settings → Advanced**, and HexFiber does everything through it. Bootloader stays locked, data
stays put, nothing is written to any partition — a reboot puts the device back exactly as it was.

1. On the RP6 open **[Releases → latest](../../releases/latest)** → download **`HexFiber.apk`** → install it
   (allow "install unknown apps" for the browser once). If you installed the earlier "RP6 NPU" app, uninstall it first.
2. Open **HexFiber** → tap **Prepare (no Magisk)**. It writes the payload folder **and** world-readables them (v1.4: files an app writes to shared storage are owner-only 0660, which the root runner could not read — that is why v1.2–1.3 said "hexfiber/run.sh was not found"). Files:
   ```
   /storage/emulated/0/Download/HexFiber-probe.sh   tiny 1.5 KB test script
   /storage/emulated/0/Download/HexFiber.sh         0.5 KB launcher
   /storage/emulated/0/Download/hexfiber/           payload folder: run.sh, npu_unlock, npu-unlock.sh, hexfiber_npu.ko, magisk/
   ```
   (same files again at `/storage/emulated/0/…` in case the picker opens the storage root)
3. **STEP 1 — probe.** Handheld Settings → Advanced → Run script as Root → pick **Downloads → HexFiber-probe.sh**.
   It takes under a second and writes `HexFiber-probe.txt` (uid, SELinux mode, tools, which paths root could write).
4. Back in **HexFiber** → **Read report** (pops up in a dialog with Close / Copy / Import file...). If it shows the
   probe output, the runner works and every problem is inside the run script — paste that dialog here.
5. **STEP 2 — full run.** Pick **Downloads → HexFiber.sh** in the same settings entry (the **HexFiber.sh** you see at the storage root, under the Retroid Pocket 6 folder list, is the same launcher — either one works). Then **Read report** again.

**v1.4.0:** fixed "HexFiber launcher ran, but hexfiber/run.sh was not found". The payload folder and every file in it are now chmod'd world-readable (+x on dirs/scripts) by Prepare; the launcher tries three candidate folders (`Download/hexfiber`, `/storage/emulated/0/hexfiber`, `Android/data/.../files/hf`), runs `chmod -R 777` itself if a folder exists but `run.sh` is not readable, and — if it still cannot find it — writes the `ls -l` of both storage folders into the report so the next paste shows exactly what the root runner sees. `npu-unlock.sh` no longer needs `dirname` and sets its own PATH.

**v1.3.0:** **Read report** now prefers the full run report (`HexFiber-report.txt` / `report.txt`) over the short probe/tiny/trace breadcrumbs, so the dialog after STEP 2 shows the whole run (`env → nodes → libs → activate → unlock → perf → status`). If the full report is missing or unreadable it falls back to probe/tiny/trace as before.

Why v1.0.0 split the script up: the 50 KB base64-embedded single file never wrote a byte on the handheld, so the
new version makes the picked file 0.5 KB (logs a trace to `HexFiber-trace.txt` before anything else) and keeps the
payload as plain files in `Download/hexfiber/`. The run script copies them to `/data/local/tmp/hf`, runs
`npu-unlock.sh all`, and copies its log to every sink that accepts a write (`/data/local/tmp/hf-report.txt`,
app internal, `Android/data/gg.superbot.rp6npu/files/report.txt`, `Download/HexFiber-report.txt`, `/sdcard/HexFiber-report.txt`).
**Read report** now also reads `HexFiber-probe.txt`, `HexFiber-trace.txt` and `iport_log.txt` directly when the
report slots are still empty.

**v1.2.0 probe fix:** the 4-line `HexFiber-tiny.sh` ran, so the runner works and shared storage is writable —
the bigger `HexFiber-probe.sh` only failed because v1.1 logged every step to `/data/local/tmp` first and then
copied that file out with `cat`. The v1.2.0 probe appends each step straight into `HexFiber-probe.txt`,
`Download/HexFiber-probe.txt`, app-internal `report.txt` and `/data/local/tmp/hf-probe.txt` using only shell
builtins (`echo` / `>>`), with absolute `/system/bin/...` tool paths, so no single unwritable path can hide it.
`run.sh` now also picks the first writable workdir (`/data/local/tmp/hf`, `/data/local/tmp/hf-$$`,
`<payload>/.hf-work`, `/storage/emulated/0/hf-work`).

### What that run does

```
== env        board/soc/build/SELinux/kernel; RP6 guard
== nodes      /dev/fastrpc*, every remoteproc (adsp / mss / hexagon-npu)
== libs       libcdsprpc.so, libQnnHtp.so, libQnnHtpV73Stub.so
== activate   flips the DT status word in RAM (hexfiber_npu.ko) -> kernel creates 32300000.* -> starts cDSP
== unlock     remote_session_control(UNSIGNED_MODULE, domain 3, 1), SELinux permissive for this boot if needed
== perf       pins cdsp/nsp/htp devfreq to its top step + performance governor
== status     capability probes (expect arch_ver 73, UNSIGNED PD)
```

**`activate` is the Thor trick** (from [daniel-h-0/thor-npu-kit](https://github.com/daniel-h-0/thor-npu-kit)):
stock firmware boots with `/soc/remoteproc-cdsp@32300000` set to `status = "no"`, so Linux never creates
the cDSP device. `hexfiber_npu.ko` — a 6 KB hand-built kernel module in `npu-unlock/module/` — changes
that one word in the running kernel's device tree and asks the kernel to create the device; then the stock
Qualcomm driver boots `cdsp.mdt` as usual. Nothing is written to storage; a restart clears it.

## Honest status of v0.9.0

- The app, CI build and the runtime-module route are **written and build clean**, but the RP6 activation step
  has **not been run on a real RP6 yet** — the same caveat as every version so far. Paste the **Read report**
  text if something is red and it gets fixed.
- `hexfiber_npu.ko` targets Android 13's frozen 5.15 module interface (`android13-8`), the same KMI the
  Thor NPU Kit module uses. If the RP6's kernel refuses it, the report prints the kernel's own reason
  (`version magic` / `disagrees about version of symbol`), and the module is rebuilt against the right one.
- Independent RP6 reverse-engineering ([puzzled-pancake/rp6-npu-unlock](https://github.com/puzzled-pancake/rp6-npu-unlock))
  found a second gate: `frpc-adsprpc.ko` checks a "PART_COMP" fuse bit in `fastrpc_get_cdsp_status()` and can
  refuse userspace sessions ("part defective"). If `== unlock` dies with that message after `activate` says
  `cDSP running`, that gate is the next thing to patch at runtime.
- Bringing up a DSP the vendor ships disabled can panic and reboot the RP6 on a bad start. Save your stuff.

## Fallback: Magisk / su

If the RP6 is already rooted (Magisk / KernelSU / APatch), `Full run`, `Status`, `Unlock`, `Perf`,
`Boot module` and `Root check` work through `su` as before.

## Buttons

| button | what it does |
|---|---|
| **Prepare (no Magisk)** | stages the payload and writes a self-contained `HexFiber.sh` (base64 payload embedded) to `Download/` + storage root, ready to pick in Handheld Settings → Run script as Root |
| **Read report** | shows the newest readable copy of the report (app internal / Android/data / Download / sdcard) in a **popup dialog**; when none has data it lists every path checked with `missing` / `empty (time)` / `NOT readable`, plus every `.sh`/`.txt` file the app can see in shared storage |
| **Import file...** | opens the system file picker and shows the picked file's text in a popup dialog (`HexFiber-report.txt`, `iport_log.txt`, ...) — works even when Android hides a shared-storage file written by another uid from **Read report** |
| **List files** | lists the `.sh`/`.txt` files HexFiber can see at storage root and in Download, with size, readable flag and time |
| **Full run** | (needs su) env → nodes → libs → activate → unlock (+ live sepolicy self-fix) → perf → status/probe |
| **Status** | current cDSP PD state + capability probes |
| **Unlock** | just `remote_session_control(UNSIGNED_MODULE, domain 3, enable=1)` |
| **Perf** | pins cdsp/nsp/htp devfreq to its top step + performance governor |
| **Boot module** | (needs Magisk) installs module `npu_unlock_rp6` with binary + saved sepolicy rules → reboot |
| **Root check** | scans SELinux, installed root-manager apps and every `su` path, probes each, ends with a one-line diagnosis |
| **Copy log** | copies the on-screen log to the clipboard |
| **env** | device props, SELinux state, uid, kernel |
| **Update** | checks GitHub Releases, downloads and opens the installer in-app |

## Update manager

The **Update** button (and a silent check at launch) reads `funtimfred/HexFiber`'s latest release; when its tag
is newer it turns into **Install vX.Y.Z**, downloads the APK to app storage and hands it to the system
installer through a small built-in content provider. Builds are signed with the key in
`npu-unlock/signing/hexfiber.jks`, so each new version installs over the old one.

## Repo layout

```
.github/workflows/build-apk.yml   CI: NDK builds npu_unlock + hexfiber_npu.ko -> Gradle -> Release v<version>
npu-unlock/
  app/        Android app source (Java, no AndroidX, minSdk 26)
  module/     hexfiber_npu.c — in-RAM cDSP switch (Android 13 5.15 KMI, NDK clang, no kernel tree)
  src/        npu_unlock.c — arm64 probe/unlock CLI (dlsym on libcdsprpc.so)
  script/     npu-unlock.sh — on-device driver (env, nodes, libs, activate, unlock, perf, status, module)
  magisk/     optional Magisk boot module files
  signing/    stable signing key
  README.md   deeper notes: error table, QNN consumer steps, known unknowns
```

## Credits

- [daniel-h-0/thor-npu-kit](https://github.com/daniel-h-0/thor-npu-kit) — runtime DT-flip kernel module + the
  built-in-root-service workflow this mirrors (GPL-2.0).
- [puzzled-pancake/rp6-npu-unlock](https://github.com/puzzled-pancake/rp6-npu-unlock) — the RP6 cDSP lock
  write-up (node path, `status = "no"` flipper, panic-by-design driver, PART_COMP fuse gate).
- [schindlershadow/retroid-pocket-6-root](https://github.com/schindlershadow/retroid-pocket-6-root) — where the
  stock **Handheld Settings → Advanced → Run script as Root** entry is documented.
