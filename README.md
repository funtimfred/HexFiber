# HexFiber

Turns the **Hexagon NPU (cDSP) on in RAM** on a **Retroid Pocket 6** (SM8550 / kalama, Hexagon v73 HTP) and puts cDSP domain 3 into **unsigned-module mode** so QNN HTP / GenieX / LiteRT can drive it — **no wipe, no PC, no Magisk, no flashing**.

> **Retroid Pocket 6 only.** HexFiber checks `ro.board.platform`/`ro.soc.model` (kalama/SM8550) + the Retroid/Pocket 6 model string and disables its buttons on anything else.

## How to run it (v1.6.0)

1. On the RP6 open **[Releases -> latest](../../releases/latest)** -> download **`HexFiber.apk`** -> install (or tap **Update** inside HexFiber).
2. Open **HexFiber** and tap **Full run** directly:
   - HexFiber first tries Retroid/AYN's built-in **`PServerBinder`** root service (the exact same one-tap path used by **AYN Thor NPU Kit**, no Magisk and no settings menu needed).
   - Output streams live into the app log.
3. **If `PServerBinder` isn't reachable on your firmware**, use the menu fallback:
   - Tap **Prepare (menu)**.
   - Open **Handheld Settings -> Advanced -> Run script as Root** and pick **`Download/HexFiber.sh`**.
   - Wait ~10 seconds (it runs detached via `setsid`), then come back to HexFiber and tap **Read report**.

### Why v1.5 and earlier stopped after line 1
Retroid/AYN's **Run script as Root** menu does not run a picked `.sh` file as one script — it reads the file **line by line** and sends each line separately to `sh -c`, silently dropping lines longer than ~210 characters. Multi-line functions and loops therefore break on line 1. As of **v1.6.0**, `HexFiber.sh` and `HexFiber-probe.sh` are single-line (<185-char) launchers that spawn the real multi-line script in `Download/hexfiber/` as one intact shell process via `setsid`.

## Persistence
Nothing is written to any boot partition; a reboot reverts the NPU to stock. Re-tap **Full run** (or re-run `HexFiber.sh`) after rebooting.
