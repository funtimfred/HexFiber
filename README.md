# HexFiber

Experimental app + CLI that flips the **Hexagon NPU (cDSP, domain 3)** on the **Retroid Pocket 6** into unsigned-module mode so you can drive it from your own code / QNN HTP.

> **Retroid Pocket 6 only.** HexFiber checks the device (`ro.board.platform`/`ro.soc.model` = SM8550 "kalama" + Retroid/Pocket 6 model string) and disables its buttons on anything else.

## Install (on the RP6)

1. Open **[Releases → latest](../../releases/latest)** on the handheld and download **`HexFiber.apk`** → install (allow "install unknown apps" for the browser once).
2. **Uninstall the older "RP6 NPU" app first** if you installed it — it was signed with a throwaway key, so this build cannot install over it. After this, updates install over each other normally.
3. Open **HexFiber** → tap **Root check** → approve the Magisk Superuser prompt.
4. Tap **Full run**, read the log. If the unlock is OK, tap **Boot module** and reboot.

## Buttons

| button | what it does |
|---|---|
| **Full run** | env → nodes → libs → unlock (+ live sepolicy self-fix) → perf → status/probe |
| **Status** | current cDSP PD state + capability probes (expect `arch_ver 73`, UNSIGNED PD) |
| **Unlock** | just `remote_session_control(UNSIGNED_MODULE, domain 3, enable=1)` |
| **Perf** | pins cdsp/nsp/htp devfreq to its top step + performance governor |
| **Boot module** | installs the Magisk module `npu_unlock_rp6` (binary + saved sepolicy rules) → reboot |
| **Root check** | probes every `su` path and explains what Magisk needs |
| **env** | device props, SELinux state, uid |
| **Update** | checks GitHub Releases, downloads the new APK and opens the installer in-app |

## Update manager

The **Update** button (and a silent check on launch) asks GitHub for `funtimfred/HexFiber`'s latest release. If its tag (`vX.Y.Z`) is newer than the installed `versionName`, the button turns into **Install vX.Y.Z**: it downloads `HexFiber.apk` to app storage and hands it to the system installer through a small built-in content provider. Builds are signed with a key kept in `npu-unlock/signing/hexfiber.jks` (auto-generated on the first CI run), so each new version installs straight over the old one.

## No Magisk prompt appeared?

- Magisk → **Superuser**: is HexFiber listed? Turn it on, or delete its entry so Magisk asks again.
- Magisk → **Settings → Superuser access** = **Apps and ADB**.
- Allow **Display over other apps** for Magisk, or watch the notification shade when `su` runs — on Android 11+ a background request can arrive as a silent notification.
- If Magisk is hidden/repackaged, unhide it, then tap **Root check** again. The log shows every `su` path it tried and why each failed.

## Repo layout

```
.github/workflows/build-apk.yml   CI: NDK build → Gradle → Release v<version> with HexFiber.apk
npu-unlock/
  app/        Android app source (Java, no AndroidX, minSdk 26)
  src/        npu_unlock.c — arm64 probe/unlock CLI (dlsym on libcdsprpc.so)
  script/     npu-unlock.sh — on-device driver (env, unlock, sepolicy, perf, module)
  magisk/     Magisk boot module files
  signing/    stable signing key, added by CI on first run
  README.md   deeper notes: error table, QNN consumer steps, known unknowns
```

## Build it yourself

Push to `main` (or Actions → **build-apk** → Run workflow): CI installs JDK 17 + SDK 34 + NDK r27c, builds `npu_unlock`, stages assets, runs `gradle assembleDebug` and publishes the Release `v<versionName>` with `HexFiber.apk`. Bump `versionName`/`versionCode` in `npu-unlock/app/build.gradle` to cut a new version.
