# HexFiber

Turns the **Hexagon NPU (cDSP) on in RAM** on a **Retroid Pocket 6** and puts cDSP domain 3 into
**unsigned-module mode** so your own code / QNN HTP can drive it — **no wipe, no PC, no Magisk, no flashing**.

> **Retroid Pocket 6 only.** HexFiber checks `ro.board.platform`/`ro.soc.model` (kalama/SM8550) + the
> Retroid/Pocket 6 model string and disables its buttons on anything else.

## How to run it (v0.9.0) — 4 steps, nothing gets wiped

Same idea as the **AYN Thor NPU Kit**: the RP6 ships a hidden **Run script as Root** entry in
**Handheld Settings → Advanced**, and HexFiber does everything through it. Bootloader stays locked, data
stays put, nothing is written to any partition — a reboot puts the device back exactly as it was.

1. On the RP6 open **[Releases → latest](../../releases/latest)** → download **`HexFiber.apk`** → install it
   (allow "install unknown apps" for the browser once). If you installed the earlier "RP6 NPU" app, uninstall it first.
2. Open **HexFiber** → tap **Prepare (no Magisk)**. It writes a single self-contained script,
   **`HexFiber.sh`**, into **Download** (and a copy at the storage root); the payload is embedded inside it.
3. Open the RP6's **Handheld Settings → Advanced → Run script as Root** — it asks you to **pick a script
   file**: choose **Downloads → HexFiber.sh** (or `/sdcard/HexFiber.sh`). No pasting needed.
4. Back in **HexFiber**, tap **Read report** — the result now pops up in a dialog (Close / Copy / Import file...),
   so it is visible even if the log box is scrolled away. If it says "no report data yet", tap **Import file...** in
   the dialog and pick `HexFiber-report.txt` (Download or the storage root) — Android hides files in shared storage
   that were written by another process, so the import picker reads it directly. **List files** shows which HexFiber
   files the app itself can see.

The run's output goes to **five** places. Before running, the script now *tests* each one (append test, else delete
   and recreate the file, chmod 666, chown to the app uid) and tees only into the ones that actually accepted a write —
   v0.8.0 pre-created empty app-owned files that root could not overwrite, which is why the files were blank:
`/data/local/tmp/hf-report.txt`, the app's internal `files/report.txt`, `Android/data/gg.superbot.rp6npu/files/report.txt`,
`Download/HexFiber-report.txt` and `/sdcard/HexFiber-report.txt`. **Read report** shows the newest one and, when there is
none, lists every path it checked with its state. The script also logs its uid, SELinux mode, PATH, available
`base64`/`tee`/`insmod` and the decoded payload sizes **before** it loads the module — so if a run dies early,
`Read report` (or, if it says "no report yet", the Handheld Settings screen itself) still shows where it stopped.

The script saves where it was written on screen:

```
/storage/emulated/0/Download/HexFiber.sh   (also /storage/emulated/0/HexFiber.sh)
```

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
