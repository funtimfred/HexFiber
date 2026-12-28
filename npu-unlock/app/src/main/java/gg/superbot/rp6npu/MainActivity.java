package gg.superbot.rp6npu;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * HexFiber - single-screen RP6 NPU unlocker.
 * Pushes the native binary + script via root, runs them, streams output;
 * checks GitHub Releases for updates and installs them in-app.
 */
public class MainActivity extends Activity {
    private static final String DIR = "/data/local/tmp/npu-unlock";
    private static final String ROOT_HELPER = "go.sh";
    private static final String REPO = "funtimfred/HexFiber";
    private static final String API_LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String[] SU_CANDIDATES = {
            "/debug_ramdisk/su", "/system/bin/su", "/system/xbin/su", "/sbin/su",
            "/su/bin/su", "/magisk/.core/bin/su", "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su", "/data/adb/apd/su", "su"
    };
    private static final String[][] ROOT_MANAGERS = {
            {"Magisk", "com.topjohnwu.magisk"},
            {"Magisk Alpha", "io.github.vvb2060.magisk"},
            {"Magisk fork", "io.github.huskydg.magisk"},
            {"KernelSU", "me.weishu.kernelsu"},
            {"KernelSU Next", "com.rifsxd.ksunext"},
            {"APatch", "me.bmax.apatch"},
            {"SukiSU", "com.sukisu.ultra"},
    };

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder logBuf = new StringBuilder();
    private final List<Button> taskButtons = new ArrayList<>();
    private TextView out;
    private ScrollView scroll;
    private Button updateBtn;
    private boolean pushed = false;
    private boolean deviceOk = false;
    private boolean forceDevice = false;
    private String suPath = null;
    private IBinder pserver = null;
    private String pserverErr = null;
    private String versionName = "?";
    private String latestTag = null;
    private String latestApkUrl = null;
    private File pendingApk = null;
    private boolean awaitingInstallPermission = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi.versionName != null) versionName = pi.versionName;
        } catch (Exception ignored) { }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("HexFiber");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(20);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("RP6 NPU unlocker \u00b7 SM8550 / Hexagon v73 \u00b7 v" + versionName);
        sub.setTextSize(12);
        root.addView(sub);

        final String devSummary = deviceSummary();
        deviceOk = isRp6();
        TextView dev = new TextView(this);
        dev.setText((deviceOk ? "\u2713 RP6 detected: " : "\u2717 Unsupported device: ") + devSummary);
        dev.setTextSize(12);
        dev.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(dev);

        root.addView(row(taskBtn("Full run", "all"), taskBtn("Status", "status"), taskBtn("Unlock", "unlock")));
        root.addView(row(taskBtn("Perf", "perf"), taskBtn("env", "env"), taskBtn("Boot module", "module")));
        root.addView(row(btn("Root check", () -> pool.execute(this::rootCheck)), btn("Read report", this::readReport),
                btn("Copy log", this::copyLog)));
        updateBtn = btn("Update", this::onUpdateClick);
        root.addView(row(btn("Prepare (menu)", this::prepareBuiltinRoot), btn("Import file...", this::importReportPicker), updateBtn));
        root.addView(row(btn("List files", this::listPublicFiles), btn("Clear", this::clearLog)));

        if (!deviceOk) {
            root.addView(btn("Force enable on this device", () -> {
                forceDevice = true;
                setTasksEnabled(true);
                append("[app] device guard bypassed (HEXFIBER_FORCE=1) - results are not RP6-verified");
            }));
            setTasksEnabled(false);
        }

        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(12);
        out.setTextIsSelectable(true);
        out.setMinimumHeight(dp(220));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad;
        root.addView(out, lp);
        // the whole page scrolls, so the log box can never be squeezed to zero height
        // and every new line is reachable in any screen orientation
        scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        append("[app] HexFiber v" + versionName);
        append("[app] device: " + devSummary + (deviceOk ? " -> RP6 ok" : " -> NOT a Retroid Pocket 6 (buttons disabled)"));
        append("[app] stock RP6, no Magisk, no wipe: tap 'Full run' directly (uses built-in PServerBinder root service, like Thor NPU Kit).");
        append("[app] fallback if PServerBinder is blocked: tap 'Prepare (menu)' -> pick Downloads/HexFiber.sh in Handheld Settings -> Advanced -> Run script as Root -> wait ~10s -> Read report.");
        checkForUpdate(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingInstallPermission && pendingApk != null && canInstallPackages()) {
            startInstaller(pendingApk, latestTag);
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), dp(4), dp(2), dp(4));
            r.addView(v, lp);
        }
        return r;
    }

    private Button btn(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private Button taskBtn(String label, String cmd) {
        Button b = btn(label, () -> runTask(cmd));
        taskButtons.add(b);
        return b;
    }

    private void setTasksEnabled(boolean on) {
        for (Button b : taskButtons) b.setEnabled(on);
    }

    private void clearLog() {
        logBuf.setLength(0);
        out.setText("");
    }

    private void append(String s) {
        ui.post(() -> {
            logBuf.append(s).append('\n');
            out.setText(logBuf.toString());
            scrollToEnd();
        });
    }

    /** Keeps the newest log line in view (twice: once now, once after the text relayouts). */
    private void scrollToEnd() {
        if (scroll == null) return;
        scroll.fullScroll(View.FOCUS_DOWN);
        ui.post(() -> { if (scroll != null) scroll.fullScroll(View.FOCUS_DOWN); });
    }

    // ---------------- device detection (Retroid Pocket 6 only) ----------------

    private boolean isRp6() {
        String platform = getprop("ro.board.platform").toLowerCase(Locale.US);
        String soc = getprop("ro.soc.model").toLowerCase(Locale.US);
        String names = (getprop("ro.product.manufacturer") + " " + getprop("ro.product.brand") + " "
                + getprop("ro.product.model") + " " + getprop("ro.product.device")).toLowerCase(Locale.US);
        boolean sm8550 = platform.contains("kalama") || platform.contains("sm8550") || soc.contains("sm8550");
        boolean retroid = names.contains("retroid") || names.contains("pocket 6") || names.contains("pocket6")
                || names.contains("pocket_6") || names.contains("rp6");
        return sm8550 && retroid;
    }

    private String deviceSummary() {
        return getprop("ro.product.manufacturer") + " " + getprop("ro.product.model")
                + " [" + getprop("ro.board.platform") + " / " + getprop("ro.soc.model")
                + ", Android " + getprop("ro.build.version.release") + "]";
    }

    private static String getprop(String key) {
        try {
            Process p = new ProcessBuilder("/system/bin/getprop", key).redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            p.waitFor();
            return line == null ? "" : line.trim();
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- root: built-in PServerBinder (no Magisk) + su fallback ----------------

    private static final int PSERVER_LIMIT = 190;

    private synchronized IBinder getPServer() {
        if (pserver != null && pserver.isBinderAlive()) return pserver;
        pserver = null;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            pserver = (IBinder) sm.getDeclaredMethod("getService", String.class).invoke(null, "PServerBinder");
            pserverErr = (pserver == null) ? "PServerBinder service not found or not visible" : null;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            pserverErr = "ServiceManager.getService failed: " + cause;
        }
        return pserver;
    }

    /** Sends one short (<190 char) command to Retroid/AYN's built-in PServerBinder root service. */
    private String pserverExec(String cmd) throws IOException {
        if (cmd.indexOf('\n') >= 0) throw new IOException("PServerBinder takes one line only");
        if (cmd.length() > PSERVER_LIMIT) throw new IOException("PServerBinder cmd too long (" + cmd.length() + " > " + PSERVER_LIMIT + ")");
        IBinder b = getPServer();
        if (b == null) throw new IOException(pserverErr != null ? pserverErr : "PServerBinder unavailable");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeStringArray(new String[]{cmd, "1"});
            if (!b.transact(0, data, reply, 0)) throw new IOException("PServerBinder transact returned false");
            byte[] raw = reply.createByteArray();
            return raw == null ? "" : new String(raw, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            pserver = null;
            throw new IOException("PServerBinder error: " + t, t);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** True if PServerBinder responds with uid=0. */
    private boolean hasPServerRoot() {
        try {
            String out = pserverExec("id -u");
            return out != null && out.trim().startsWith("0");
        } catch (Exception e) {
            pserverErr = e.getMessage();
            return false;
        }
    }

    /**
     * Runs npu-unlock.sh <cmd> via PServerBinder (just like Thor NPU Kit's go.sh):
     * stages assets in app-private files/hf + a tiny launcher, launches detached with setsid,
     * and streams the log file live until the ##EXIT <code> marker appears.
     */
    private int runViaPServer(String cmd) {
        try {
            File hf = new File(getFilesDir(), "hf");
            stageAssets(hf);
            openTree(hf);
            File logFile = new File(getFilesDir(), "report.txt");
            try (OutputStream os = new FileOutputStream(logFile)) { os.write(new byte[0]); }
            logFile.setReadable(true, false);
            logFile.setWritable(true, false);

            String forceEnv = (forceDevice && !deviceOk) ? "HEXFIBER_FORCE=1 " : "";
            String runner = "#!/system/bin/sh\n"
                    + "PATH=/system/bin:/system/xbin:/vendor/bin:$PATH\n"
                    + "export PATH\n"
                    + "SRC='" + hf.getAbsolutePath() + "'\n"
                    + "LOG='" + logFile.getAbsolutePath() + "'\n"
                    + "D=/data/local/tmp/hf\n"
                    + "mkdir -p \"$D/magisk\" 2>/dev/null || D=\"$SRC\"\n"
                    + "if [ \"$D\" != \"$SRC\" ]; then\n"
                    + "  cp -f \"$SRC/npu_unlock\" \"$SRC/npu-unlock.sh\" \"$SRC/hexfiber_npu.ko\" \"$D/\" 2>/dev/null\n"
                    + "  cp -f \"$SRC\"/magisk/* \"$D/magisk/\" 2>/dev/null\n"
                    + "  chmod 755 \"$D/npu_unlock\" \"$D/npu-unlock.sh\" 2>/dev/null\n"
                    + "  chmod 644 \"$D/hexfiber_npu.ko\" 2>/dev/null\n"
                    + "fi\n"
                    + "setenforce 0 2>/dev/null\n"
                    + "{ echo '== HexFiber v" + versionName + " (PServerBinder) ' \"$(date 2>/dev/null)\" ' ==';\n"
                    + "  echo \"uid=$(id -u 2>&1) selinux=$(getenforce 2>/dev/null) kernel=$(uname -r 2>/dev/null)\";\n"
                    + "  echo \"soc=$(cat /sys/devices/soc0/machine 2>/dev/null) sku=$(cat /sys/devices/soc0/sku 2>/dev/null) nsp=$(cat /sys/devices/soc0/nsp 2>/dev/null) subset=$(cat /sys/devices/soc0/subset_parts 2>/dev/null)\";\n"
                    + "  NPU_DIR=\"$D\" " + forceEnv + "sh \"$D/npu-unlock.sh\" " + cmd + ";\n"
                    + "  rc=$?;\n"
                    + "  echo \"##EXIT $rc\"; } > \"$LOG\" 2>&1\n"
                    + "chmod 666 \"$LOG\" 2>/dev/null\n"
                    + "cp -f \"$LOG\" /storage/emulated/0/Download/HexFiber-report.txt 2>/dev/null\n"
                    + "cp -f \"$LOG\" /storage/emulated/0/HexFiber-report.txt 2>/dev/null\n";
            File runSh = new File(hf, "pgo.sh");
            try (OutputStream os = new FileOutputStream(runSh)) {
                os.write(runner.getBytes(StandardCharsets.UTF_8));
            }
            runSh.setReadable(true, false);
            runSh.setExecutable(true, false);

            // Single short command (<190 chars) for PServerBinder: launch detached and return at once
            String launch = "setsid sh '" + runSh.getAbsolutePath() + "' </dev/null >/dev/null 2>&1 & echo OK";
            append("[app] PServerBinder -> " + launch + " (" + launch.length() + " chars)");
            String reply = pserverExec(launch);
            append("[app] PServerBinder reply: " + (reply.isEmpty() ? "(empty)" : reply));

            // Poll report.txt for new lines until ##EXIT <code> or timeout (120s)
            long start = System.currentTimeMillis();
            int seen = 0;
            int exitCode = -1;
            while (System.currentTimeMillis() - start < 120_000L) {
                if (logFile.exists() && logFile.length() > seen) {
                    String all = readCapped(logFile, 200_000);
                    if (all.length() > seen) {
                        String chunk = all.substring(seen);
                        seen = all.length();
                        for (String line : chunk.split("\n")) {
                            if (line.startsWith("##EXIT ")) {
                                exitCode = parseIntSafe(line.substring(7).trim());
                            } else if (!line.isEmpty()) {
                                append(line);
                            }
                        }
                        if (exitCode != -1) break;
                    }
                }
                try { Thread.sleep(250); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (exitCode == -1) {
                append("[app] timed out waiting for ##EXIT (120s); tap Read report to inspect");
                return -1;
            }
            append("[exit " + exitCode + "]");
            return exitCode;
        } catch (Exception e) {
            append("[app] PServerBinder run failed: " + e);
            return -1;
        }
    }

    // ---------------- root / Magisk ----------------

    private String ensureRoot() {
        if (suPath != null) return suPath;
        append("[app] root: probing for su - approve the Superuser prompt when Magisk/KernelSU shows it");
        for (String c : SU_CANDIDATES) {
            Process p;
            try {
                p = new ProcessBuilder(c, "-c", "id -u").redirectErrorStream(true).start();
            } catch (IOException e) {
                String m = e.getMessage() == null ? e.toString() : e.getMessage();
                append("[app] root: " + c + " -> cannot exec: " + trim(m, 160));
                continue;
            }
            append("[app] root: " + c + " -> launched, waiting up to 90s for approval");
            try {
                if (!p.waitFor(90, TimeUnit.SECONDS)) {
                    p.destroy();
                    append("[app] root: " + c + " -> timed out (no prompt answered)");
                    continue;
                }
                String txt = readStream(p.getInputStream()).trim();
                int rc = p.exitValue();
                if (rc == 0 && txt.startsWith("0")) {
                    suPath = c;
                    append("[app] root: OK via " + c + " (uid " + txt + ")");
                    return suPath;
                }
                append("[app] root: " + c + " -> exit " + rc + (txt.isEmpty() ? " (denied?)" : " -> " + trim(txt, 200)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (IOException e) {
                append("[app] root: " + c + " -> read failed: " + e);
            }
        }
        rootHints();
        return null;
    }

    // Non-root scan of what the app can see, then PServerBinder + su probe.
    private void rootCheck() {
        suPath = null;
        pserver = null;
        append("[app] == Root check ==");
        append("[app] selinux: " + orQ(sh("getenforce")) + " | app uid: " + orQ(sh("id -u")));
        try {
            String psId = pserverExec("id");
            append("[app] PServerBinder: OK -> " + (psId.isEmpty() ? "(empty reply)" : psId));
        } catch (Exception e) {
            append("[app] PServerBinder: unavailable -> " + e.getMessage());
        }
        append("[app] root manager app: " + (managerNames().isEmpty() ? "none installed/visible" : managerNames()));
        append("[app] su candidates on disk:");
        for (String c : SU_CANDIDATES) {
            if ("su".equals(c)) {
                String w = sh("command -v su 2>/dev/null || which su 2>/dev/null");
                append("[app]   su on PATH -> " + (w.isEmpty() ? "missing" : w));
            } else {
                String r = sh("if [ -e '" + c + "' ] || [ -L '" + c + "' ]; then ls -l '" + c + "' 2>&1 | tr -s ' '; else echo missing; fi");
                append("[app]   " + c + " -> " + orQ(r));
            }
        }
        append("[app]   /data/adb -> " + orQ(sh("ls -ld /data/adb 2>&1")));
        String s = ensureRoot();
        append("[app] root: " + (s != null ? "OK (" + s + ")" : "NOT available - see diagnosis above"));
    }

    private static String orQ(String s) { return s == null || s.isEmpty() ? "?" : s; }

    private static String sh(String cmd) {
        try {
            Process p = new ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start();
            String t = readStream(p.getInputStream());
            p.waitFor();
            return t.trim();
        } catch (Exception e) {
            return "sh failed: " + e;
        }
    }

    private void rootHints() {
        String mgr = managerNames();
        boolean suSeen = suOnDisk();
        append("[app] no working su. Diagnosis:");
        if (mgr.isEmpty() && !suSeen) {
            append("[app]  -> no root manager app installed and no su file exists: this device is NOT rooted.");
            append("[app]  -> NO MAGISK NEEDED: tap 'Prepare (no Magisk)' - it saves a self-contained script to Downloads/HexFiber.sh.");
            append("[app]     Pick that file in Handheld Settings -> Advanced -> Run script as Root (no pasting), run it,");
            append("[app]     come back and tap 'Read report'. Nothing is wiped, unlocked or flashed.");
            append("[app]  -> (optional) full Magisk: patch init_boot.img, fastboot flash init_boot, reboot, then Root check.");
        } else if (suSeen) {
            append("[app]  -> su exists on disk but was not granted. Magisk -> Superuser access = 'Apps and ADB';");
            append("[app]     allow 'Display over other apps' for Magisk; check the notification shade for the prompt;");
            append("[app]     remove HexFiber's entry in Magisk -> Superuser so it asks again.");
            append("[app]     KernelSU/APatch/SukiSU: open that manager app -> Superuser -> grant HexFiber.");
        } else {
            append("[app]  -> root manager app found (" + mgr + ") but no su file is visible/executable.");
            append("[app]     Open " + mgr + " once so its setup finishes (it installs su), then tap Root check again.");
        }
    }

    private boolean suOnDisk() {
        for (String c : SU_CANDIDATES) {
            if ("su".equals(c)) continue;
            if (!sh("[ -e '" + c + "' ] || [ -L '" + c + "' ] && echo y").isEmpty()) return true;
        }
        return !sh("command -v su 2>/dev/null || which su 2>/dev/null").isEmpty();
    }

    private String managerNames() {
        StringBuilder sb = new StringBuilder();
        for (String[] m : ROOT_MANAGERS) {
            if (pkgInstalled(m[1])) sb.append(sb.length() > 0 ? ", " : "").append(m[0]);
        }
        return sb.toString();
    }

    private boolean pkgInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void copyLog() {
        String text = logBuf.toString();
        if (text.isEmpty()) {
            append("[app] log is empty - nothing to copy");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null) throw new IllegalStateException("no clipboard service");
            cm.setPrimaryClip(ClipData.newPlainText("HexFiber log", text));
            append("[app] log copied (" + text.length() + " chars) - paste it in chat");
        } catch (Exception e) {
            append("[app] copy failed: " + e + " (select the text by hand instead)");
        }
    }

    private int runRoot(String cmd) {
        String su = ensureRoot();
        if (su == null) return -1;
        append("\n$ su -c '" + cmd + "'");
        try {
            ProcessBuilder pb = new ProcessBuilder(su, "-c", cmd).redirectErrorStream(true);
            String path = pb.environment().get("PATH");
            pb.environment().put("PATH", "/debug_ramdisk:/sbin:/system/bin:/system/xbin:/vendor/bin"
                    + (path == null ? "" : ":" + path));
            Process p = pb.start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) append(line);
            }
            int rc = p.waitFor();
            append("[exit " + rc + "]");
            return rc;
        } catch (IOException e) {
            append("[app] su failed: " + e.getMessage());
            suPath = null;
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    // ---------------- task runner ----------------

    private void runTask(String cmd) {
        if (!deviceOk && !forceDevice) {
            append("[app] blocked: not a Retroid Pocket 6 (see device line above)");
            return;
        }
        pool.execute(() -> {
            if (hasPServerRoot()) {
                append("[app] using built-in PServerBinder root service (no Magisk needed)");
                runViaPServer(cmd);
                return;
            }
            if (pserverErr != null) {
                append("[app] PServerBinder not available (" + pserverErr + ") - trying su...");
            }
            String su = ensureRoot();
            if (su == null) return;
            try {
                if (!pushed && !pushPayload()) return;
                String rootCmd = (forceDevice && !deviceOk ? "HEXFIBER_FORCE=1 " : "")
                        + "sh '" + DIR + "/npu-unlock.sh' " + cmd;
                runRoot(rootCmd);
            } catch (Exception e) {
                append("[app] " + e);
            }
        });
    }

    private boolean pushPayload() throws IOException {
        File base = getFilesDir();
        stageAssets(base);

        String cmd = "mkdir -p " + DIR + "/magisk"
                + " && cp " + base + "/npu_unlock " + DIR + "/npu_unlock"
                + " && cp " + base + "/npu-unlock.sh " + DIR + "/npu-unlock.sh"
                + " && cp " + base + "/hexfiber_npu.ko " + DIR + "/hexfiber_npu.ko"
                + " && cp " + base + "/magisk/* " + DIR + "/magisk/"
                + " && chmod 755 " + DIR + "/npu_unlock " + DIR + "/npu-unlock.sh"
                + " && echo '[app] payload pushed to " + DIR + " uid:' $(id -u)";
        append("[app] pushing payload...");
        int rc = runRoot(cmd);
        if (rc != 0) {
            append("[app] push failed (exit " + rc + ")");
            return false;
        }
        pushed = true;
        return true;
    }

    private void copyAsset(String name, File dst) throws IOException {
        try (InputStream in = getAssets().open(name); OutputStream os = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    // ---------------- no-Magisk path: Retroid's built-in "Run script as Root" ----------------

    private File hfDir() throws IOException {
        File ext = getExternalFilesDir(null);
        if (ext == null) throw new IOException("no external files dir");
        File hf = new File(ext, "hf");
        if (!hf.exists() && !hf.mkdirs()) throw new IOException("cannot create " + hf);
        return hf;
    }

    private void stageAssets(File dir) throws IOException {
        dir.mkdirs();
        copyAsset("npu_unlock", new File(dir, "npu_unlock"));
        copyAsset("npu-unlock.sh", new File(dir, "npu-unlock.sh"));
        copyAsset("hexfiber_npu.ko", new File(dir, "hexfiber_npu.ko"));
        File mg = new File(dir, "magisk");
        mg.mkdirs();
        String[] list = getAssets().list("magisk");
        if (list != null) for (String n : list) copyAsset("magisk/" + n, new File(mg, n));
    }

    private static final String PICKER_SCRIPT = "/storage/emulated/0/Download/HexFiber.sh";
    private static final String PICKER_SCRIPT2 = "/storage/emulated/0/HexFiber.sh";
    private static final String PICKER_REPORT = "/storage/emulated/0/Download/HexFiber-report.txt";
    private static final String PICKER_REPORT2 = "/storage/emulated/0/HexFiber-report.txt";
    private static final String PROBE_SCRIPT = "/storage/emulated/0/Download/HexFiber-probe.sh";
    private static final String PROBE_SCRIPT2 = "/storage/emulated/0/HexFiber-probe.sh";
    private static final String PROBE_TXT = "/storage/emulated/0/HexFiber-probe.txt";
    private static final String PROBE_TXT2 = "/storage/emulated/0/Download/HexFiber-probe.txt";
    private static final String TRACE_TXT = "/storage/emulated/0/HexFiber-trace.txt";
    private static final String TRACE_TXT2 = "/storage/emulated/0/Download/HexFiber-trace.txt";
    private static final String TINY_SCRIPT = "/storage/emulated/0/Download/HexFiber-tiny.sh";
    private static final String TINY_SCRIPT2 = "/storage/emulated/0/HexFiber-tiny.sh";
    private static final String TINY_TXT = "/storage/emulated/0/HexFiber-tiny.txt";
    private static final String TINY_TXT2 = "/storage/emulated/0/Download/HexFiber-tiny.txt";
    private static final String PAYLOAD_DIR = "/storage/emulated/0/Download/hexfiber";
    private static final String PAYLOAD_DIR2 = "/storage/emulated/0/hexfiber";
    private static final int REQ_IMPORT = 4401;

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private static String wrap76(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i += 76) {
            sb.append(s, i, Math.min(s.length(), i + 76)).append('\n');
        }
        return sb.toString();
    }

    /** Embeds one asset into the script as base64 so the script needs no other file. */
    private void embedAsset(StringBuilder sb, String assetPath, String dstRel) throws IOException {
        String b64;
        long size;
        try (InputStream in = getAssets().open(assetPath)) {
            byte[] raw = readAll(in);
            size = raw.length;
            b64 = wrap76(java.util.Base64.getEncoder().encodeToString(raw));
        }
        sb.append("u '").append(dstRel).append("' <<'HFEOF'\n").append(b64).append("HFEOF\n");
        sb.append("sz '").append(dstRel).append("' ").append(size).append("\n");
    }

    /**
     * Menu-safe probe (v1.6.0):
     * Retroid/AYN's "Run script as Root" menu feeds picked .sh files LINE BY LINE to PServerBinder
     * (sh -c "<line>"), where each line runs in its own shell and long lines (>~210 chars) are
     * silently dropped. So this file contains ONE short command (<185 chars) that spawns the real
     * multi-line probe body in Download/hexfiber/probe-body.sh as one intact script.
     */
    private String buildProbeScript() {
        return "#!/system/bin/sh\n"
                + "# HexFiber v" + versionName + " probe (single-line launcher for Run script as Root)\n"
                + "setsid sh /storage/emulated/0/Download/hexfiber/probe-body.sh </dev/null >/dev/null 2>&1 &\n";
    }

    /** Multi-line probe body executed as one intact script by HexFiber-probe.sh. */
    private String buildProbeBody() {
        return """
                #!/system/bin/sh
                PATH=/system/bin:/system/xbin:/vendor/bin:$PATH
                export PATH
                S1=/storage/emulated/0/HexFiber-probe.txt
                S2=/storage/emulated/0/Download/HexFiber-probe.txt
                APP=/data/user/0/gg.superbot.rp6npu/files/report.txt
                TMP=/data/local/tmp/hf-probe.txt
                for f in "$S1" "$S2" "$APP" "$TMP"; do : > "$f" 2>/dev/null; done
                w() { for f in "$S1" "$S2" "$APP" "$TMP"; do echo "$1" >> "$f" 2>/dev/null; done; }
                w "[probe] v@VER@ whole-script start arg0=$0 shell=$KSH_VERSION"
                w "id=$(id 2>&1)"
                w "date=$(date 2>&1)"
                w "kernel=$(uname -r 2>&1) selinux=$(getenforce 2>&1)"
                w "device=$(getprop ro.product.manufacturer 2>&1) $(getprop ro.product.model 2>&1) board=$(getprop ro.board.platform 2>&1)"
                w "vendor=$(getprop ro.vendor.build.fingerprint 2>&1)"
                w "soc=$(cat /sys/devices/soc0/machine 2>/dev/null) sku=$(cat /sys/devices/soc0/sku 2>/dev/null) nsp=$(cat /sys/devices/soc0/nsp 2>/dev/null) subset=$(cat /sys/devices/soc0/subset_parts 2>/dev/null)"
                w "dt_cdsp=$(tr -d '\0' < /proc/device-tree/soc/remoteproc-cdsp@32300000/status 2>&1)"
                w "remoteprocs:"
                for q in /sys/class/remoteproc/remoteproc*; do
                  [ -d "$q" ] && w "  ${q##*/}: $(cat "$q/name" 2>/dev/null) = $(cat "$q/state" 2>/dev/null) fw=$(cat "$q/firmware" 2>/dev/null)"
                done
                w "modules_disabled=$(cat /proc/sys/kernel/modules_disabled 2>&1)"
                w "payload ls: $(ls -l /storage/emulated/0/Download/hexfiber 2>&1)"
                w "[probe] done"
                """.replace("@VER@", versionName);
    }

    /** 2-line minimal sanity test: single short lines (<185 chars), no functions or blocks. */
    private String buildTinyProbeScript() {
        return "# HexFiber v" + versionName + " tiny probe (single line)\n"
                + "echo \"tiny v" + versionName + " ok $(date 2>/dev/null) uid=$(id -u 2>&1) selinux=$(getenforce 2>&1)\" > /storage/emulated/0/HexFiber-tiny.txt\n"
                + "cp /storage/emulated/0/HexFiber-tiny.txt /storage/emulated/0/Download/HexFiber-tiny.txt 2>/dev/null\n";
    }

    /**
     * Menu-safe launcher (v1.6.0):
     * Handheld Settings -> Run script as Root feeds the picked file LINE BY LINE to PServerBinder
     * (sh -c "<line>"). Multi-line functions/loops break across separate shells and lines >~210
     * chars are silently ignored - that is why v1.4/v1.5 stopped at line 1 while tiny worked.
     * So HexFiber.sh is ONE short line (<185 chars) that spawns Download/hexfiber/run.sh via setsid.
     */
    private String buildLauncherScript() {
        return "#!/system/bin/sh\n"
                + "# HexFiber v" + versionName + " - pick THIS in Handheld Settings -> Advanced -> Run script as Root\n"
                + "# (one short line on purpose: the menu sends each line separately to sh -c)\n"
                + "setsid sh /storage/emulated/0/Download/hexfiber/run.sh /storage/emulated/0/Download/hexfiber </dev/null >/dev/null 2>&1 &\n";
    }
    /**
     * Builds hexfiber/run.sh (sits next to npu_unlock, npu-unlock.sh, hexfiber_npu.ko, magisk/).
     * No base64 payload here: the script copies the files from its own folder, logs from the first line,
     * and copies the report to every sink that actually accepts a write.
     */
    private String buildRunScript(File report) {
        File internal = new File(getFilesDir(), "report.txt");
        return """
                #!/system/bin/sh
                # HexFiber v@VER@ full driver (run as one whole script by HexFiber.sh via setsid).
                PATH=/system/bin:/system/xbin:/vendor/bin:$PATH
                export PATH
                P="$1"
                [ -n "$P" ] || P=/storage/emulated/0/Download/hexfiber
                if [ ! -f "$P/npu-unlock.sh" ]; then
                  for c in /storage/emulated/0/Download/hexfiber /storage/emulated/0/hexfiber /storage/emulated/0/Android/data/gg.superbot.rp6npu/files/hf; do
                    if [ -f "$c/npu-unlock.sh" ]; then P="$c"; break; fi
                  done
                fi
                S1='@DL2@'
                S2='@DL@'
                S3='@INT@'
                S4='@APP@'
                S5=/data/local/tmp/hf-report.txt
                T1=/storage/emulated/0/HexFiber-trace.txt
                T2=/storage/emulated/0/Download/HexFiber-trace.txt
                for f in "$S1" "$S2" "$S3" "$S4" "$S5" "$T1" "$T2"; do : > "$f" 2>/dev/null; done
                w() { for f in "$S1" "$S2" "$S3" "$S4" "$S5"; do echo "$1" >> "$f" 2>/dev/null; done; }
                echo "[trace] v@VER@ run.sh started $(date 2>/dev/null) P=$P uid=$(id -u 2>&1)" >> "$T1" 2>/dev/null
                echo "[trace] v@VER@ run.sh started $(date 2>/dev/null) P=$P uid=$(id -u 2>&1)" >> "$T2" 2>/dev/null
                w "== HexFiber v@VER@ root run $(date 2>/dev/null) =="
                w "uid=$(id -u 2>&1) id=$(id 2>&1) arg0=$0"
                w "selinux_before=$(getenforce 2>/dev/null) kernel=$(uname -r 2>/dev/null)"
                setenforce 0 2>/dev/null
                w "selinux_after=$(getenforce 2>/dev/null)"
                w "device=$(getprop ro.product.manufacturer 2>/dev/null) $(getprop ro.product.model 2>/dev/null) board=$(getprop ro.board.platform 2>/dev/null)"
                w "vendor=$(getprop ro.vendor.build.fingerprint 2>/dev/null)"
                w "soc=$(cat /sys/devices/soc0/machine 2>/dev/null) sku=$(cat /sys/devices/soc0/sku 2>/dev/null) nsp=$(cat /sys/devices/soc0/nsp 2>/dev/null) subset=$(cat /sys/devices/soc0/subset_parts 2>/dev/null)"
                w "payload_dir=$P"
                D=""
                for c in /data/local/tmp/hf /data/local/tmp/hf-$$ "$P/.hf-work" /storage/emulated/0/hf-work; do
                  mkdir -p "$c/magisk" 2>/dev/null || continue
                  echo x > "$c/.wtest" 2>/dev/null || continue
                  D="$c"; break
                done
                [ -n "$D" ] || D="$P"
                w "workdir=$D"
                cp -f "$P/npu_unlock" "$D/npu_unlock" 2>/dev/null
                cp -f "$P/npu-unlock.sh" "$D/npu-unlock.sh" 2>/dev/null
                cp -f "$P/hexfiber_npu.ko" "$D/hexfiber_npu.ko" 2>/dev/null
                cp -f "$P"/magisk/* "$D/magisk/" 2>/dev/null
                chmod 755 "$D/npu_unlock" "$D/npu-unlock.sh" 2>/dev/null
                chmod 644 "$D/hexfiber_npu.ko" "$D"/magisk/* 2>/dev/null
                if [ ! -s "$D/npu-unlock.sh" ]; then
                  D="$P"
                  w "copy failed -> running from $P"
                fi
                LOGX="$D/hf-run.log"
                w "running: NPU_DIR=$D sh $D/npu-unlock.sh all"
                NPU_DIR="$D" HEXFIBER_FORCE=1 sh "$D/npu-unlock.sh" all > "$LOGX" 2>&1
                RC=$?
                while IFS= read -r ln; do w "$ln"; done < "$LOGX"
                w "== npu-unlock.sh exit=$RC =="
                w "== HexFiber done $(date 2>/dev/null) =="
                APPUID=$(stat -c %u /data/user/0/gg.superbot.rp6npu 2>/dev/null)
                for f in "$S1" "$S2" "$S3" "$S4"; do
                  chmod 666 "$f" 2>/dev/null
                  [ -n "$APPUID" ] && chown "$APPUID" "$f" 2>/dev/null
                done
                sync 2>/dev/null
                echo "[trace] v@VER@ run.sh finished rc=$RC $(date 2>/dev/null)" >> "$T1" 2>/dev/null
                echo "[trace] v@VER@ run.sh finished rc=$RC $(date 2>/dev/null)" >> "$T2" 2>/dev/null
                """
                .replace("@VER@", versionName)
                .replace("@INT@", internal.getAbsolutePath())
                .replace("@APP@", report.getAbsolutePath())
                .replace("@DL@", PICKER_REPORT)
                .replace("@DL2@", PICKER_REPORT2);
    }
    /** Writes a script where the system file picker can browse it (public Download, then storage root). */
    private List<File> writePickerScript(String script, String... paths) {
        List<File> saved = new ArrayList<>();
        byte[] data = script.getBytes(StandardCharsets.UTF_8);
        for (String p : paths) {
            try {
                File f = new File(p);
                File par = f.getParentFile();
                if (par != null && !par.exists()) par.mkdirs();
                try (OutputStream os = new FileOutputStream(f)) {
                    os.write(data);
                }
                f.setReadable(true, false);
                // The Retroid guide for Run script as Root does chmod 755 before picking; a file written
                // by an app is 0660 (no x bit) and even root cannot exec that, so set it here.
                f.setExecutable(true, false);
                f.setWritable(true, false);
                saved.add(f);
                append("[app] wrote " + p + " (" + f.length() + " bytes, exec=" + f.canExecute() + ")");
            } catch (Exception e) {
                append("[app] could not write " + p + ": " + e);
            }
        }
        return saved;
    }

    /** Stages the payload, writes a self-contained HexFiber.sh to Download, and shows where to pick it. */
    /** Stages the payload folder + probe + launcher scripts and shows what to pick in Handheld Settings. */
    private void prepareBuiltinRoot() {
        pool.execute(() -> {
            try {
                File ext = getExternalFilesDir(null);
                if (ext == null) throw new IOException("no external files dir");
                File hf = hfDir();
                stageAssets(hf);
                cleanupStaleFiles();
                seedReportFiles();
                File report = new File(ext, "report.txt");

                // payload folder the launcher reads: Download/hexfiber (picker-friendly) and /storage/emulated/0/hexfiber
                String runScript = buildRunScript(report);
                List<File> dirs = new ArrayList<>();
                for (String p : new String[]{PAYLOAD_DIR, PAYLOAD_DIR2}) {
                    try {
                        File d = new File(p);
                        d.mkdirs();
                        stageAssets(d);
                        try (OutputStream os = new FileOutputStream(new File(d, "run.sh"))) {
                            os.write(runScript.getBytes(StandardCharsets.UTF_8));
                        }
                        try (OutputStream os = new FileOutputStream(new File(d, "probe-body.sh"))) {
                            os.write(buildProbeBody().getBytes(StandardCharsets.UTF_8));
                        }
                        openTree(d);
                        append("[app] payload perms opened: " + d + " (run.sh canRead=" + new File(d, "run.sh").canRead() + ")");
                        dirs.add(d);
                    } catch (Exception e) {
                        append("[app] could not stage " + p + ": " + e);
                    }
                }
                if (dirs.isEmpty()) throw new IOException("could not write the payload folder (Download/hexfiber)");
                // fallback copy in app-external storage, same layout as hf/go.sh
                try (OutputStream os = new FileOutputStream(new File(hf, ROOT_HELPER))) {
                    os.write(buildLauncherScript().getBytes(StandardCharsets.UTF_8));
                }

                List<File> probe = writePickerScript(buildProbeScript(), PROBE_SCRIPT, PROBE_SCRIPT2);
                List<File> tiny = writePickerScript(buildTinyProbeScript(), TINY_SCRIPT, TINY_SCRIPT2);
                List<File> saved = writePickerScript(buildLauncherScript(), PICKER_SCRIPT, PICKER_SCRIPT2);
                copyText("HexFiber script path", saved.isEmpty() ? new File(dirs.get(0), "run.sh").getAbsolutePath()
                        : saved.get(0).getAbsolutePath());

                append("[app] == ready - Handheld Settings -> Advanced -> Run script as Root ==");
                if (!probe.isEmpty()) {
                    append("[app] STEP 1 (2-second test): pick " + probe.get(0).getAbsolutePath());
                } else {
                    append("[app] probe script could not be written to Download; payload is at " + dirs.get(0));
                }
                if (!tiny.isEmpty()) {
                    append("[app] STEP 1b (if the probe does nothing): pick " + tiny.get(0).getAbsolutePath());
                }
                append("[app] STEP 2: back in HexFiber tap 'Read report' (shows probe, tiny, trace and report)");
                append("[app] note: files are now chmod +x (exec=" + (!probe.isEmpty() && probe.get(0).canExecute()) + "); watch what the Handheld Settings screen says after you pick the script");
                if (!saved.isEmpty()) {
                    append("[app] STEP 3 (full run): pick " + saved.get(0).getAbsolutePath() + " (" + saved.get(0).length() + " bytes)");
                } else {
                    append("[app] launcher script not writable in Download; run: sh " + new File(dirs.get(0), "run.sh").getAbsolutePath());
                }
                for (File d : dirs) {
                    append("[app] payload folder: " + d.getAbsolutePath() + " -> " + shortList(d));
                }
                append("[app] v1.6.0: HexFiber.sh & HexFiber-probe.sh are single-line (<185 char) menu-safe launchers that spawn Download/hexfiber/run.sh via setsid (wait 5-15s after picking, then tap Read report).");
            } catch (Exception e) {
                append("[app] prepare failed: " + e);
            }
        });
    }

    /** v1.4: files the app writes to shared storage are 0660 (app uid). Give the root runner o+r (o+rx for dirs + scripts). */
    private void openTree(File f) {
        f.setReadable(true, false);
        f.setWritable(true, false);
        if (f.isDirectory() || f.getName().endsWith(".sh") || f.getName().equals("npu_unlock")) {
            f.setExecutable(true, false);
        }
        File[] fs = f.isDirectory() ? f.listFiles() : null;
        if (fs != null) for (File c : fs) openTree(c);
    }

    private static String shortList(File d) {
        String[] ns = d.list();
        if (ns == null) return "not listable";
        StringBuilder sb = new StringBuilder();
        for (String n : new String[]{"run.sh", "npu_unlock", "npu-unlock.sh", "hexfiber_npu.ko", "magisk"}) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(n).append(new File(d, n).exists() ? " ok" : " MISSING");
        }
        return sb.toString();
    }

    /** Removes older HexFiber .sh/.txt copies at storage root + Download so only the two current files stay. */
    private void cleanupStaleFiles() {
        String[] keep = {PICKER_SCRIPT, PICKER_SCRIPT2, PICKER_REPORT, PICKER_REPORT2, PROBE_SCRIPT, PROBE_SCRIPT2,
                TINY_SCRIPT, TINY_SCRIPT2, TINY_TXT, TINY_TXT2, PROBE_TXT, PROBE_TXT2, TRACE_TXT, TRACE_TXT2};
        for (String d : new String[]{"/storage/emulated/0", "/storage/emulated/0/Download"}) {
            File[] fs = new File(d).listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                if (f.isDirectory()) continue;
                String n = f.getName().toLowerCase(Locale.US);
                if (!((n.endsWith(".sh") || n.endsWith(".txt")) && n.startsWith("hexfiber"))) continue;
                boolean isKeep = false;
                for (String k : keep) if (new File(k).equals(f)) isKeep = true;
                if (isKeep) continue;
                if (f.delete()) append("[app] removed stale " + f.getAbsolutePath());
                else append("[app] stale file not deletable (delete it in the file manager): " + f.getAbsolutePath());
            }
        }
    }

    /** Creates empty app-owned report files first, so root can fill them and the app can still read them by path. */
    private void seedReportFiles() {
        for (String p : new String[]{PICKER_REPORT, PICKER_REPORT2}) {
            try {
                File f = new File(p);
                File par = f.getParentFile();
                if (par != null && !par.exists()) par.mkdirs();
                if (!f.exists()) {
                    try (OutputStream os = new FileOutputStream(f)) { os.write(new byte[0]); }
                    append("[app] report slot created: " + p);
                } else if (f.length() > 0) {
                    append("[app] existing report kept: " + p + " (" + f.length() + " bytes)");
                }
                f.setReadable(true, false);
                f.setWritable(true, false);
            } catch (Exception e) {
                append("[app] could not create report slot " + p + ": " + e + " (delete the old copy in a file manager, then tap Prepare again)");
            }
        }
    }

    /** Opens the system file picker so any .txt in shared storage (HexFiber-report.txt, iport_log.txt...) can be read. */
    private void importReportPicker() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_IMPORT);
            append("[app] pick the file to show (HexFiber-report.txt in Download, or one at the storage root)");
        } catch (Exception e) {
            append("[app] no system file picker: " + e + " - a file manager can open/send the text instead");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            append("[app] import cancelled");
            return;
        }
        final Uri uri = data.getData();
        pool.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                String text = readStream(in);
                String body = text.trim().isEmpty() ? "(empty file - 0 bytes of text)" : text.trim();
                append("[app] == imported " + uri + " (" + text.length() + " chars) ==");
                append(body);
                ui.post(() -> showTextDialog("Imported " + text.length() + " chars", body));
            } catch (Exception e) {
                append("[app] import failed: " + e);
                ui.post(() -> showTextDialog("Import failed", String.valueOf(e)));
            }
        });
    }

    /** Prints the report/log/script files this app can actually see in shared storage and their sizes. */
    private void listPublicFiles() {
        append("[app] == files HexFiber can see in shared storage ==");
        append(scanPublicDirs().trim());
        append("[app] (tap 'Import file...' to read any file the file manager shows, even if it is not listed here)");
    }

    private String scanPublicDirs() {
        StringBuilder sb = new StringBuilder();
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.US);
        for (String d : new String[]{"/storage/emulated/0", "/storage/emulated/0/Download", PAYLOAD_DIR, PAYLOAD_DIR2}) {
            File[] fs = new File(d).listFiles();
            if (fs == null) {
                sb.append("[app] ").append(d).append(": not listable by the app\n");
                continue;
            }
            int shown = 0;
            StringBuilder inner = new StringBuilder();
            boolean payloadDir = d.equals(PAYLOAD_DIR) || d.equals(PAYLOAD_DIR2);
            for (File f : fs) {
                if (f.isDirectory()) continue;
                String n = f.getName().toLowerCase(Locale.US);
                if (!payloadDir && !(n.endsWith(".sh") || n.endsWith(".txt"))) continue;
                inner.append("[app]   ").append(f.getName()).append("  ").append(f.length()).append(" bytes  readable=")
                        .append(f.canRead()).append("  exec=").append(f.canExecute()).append("  modified=")
                        .append(f.lastModified() > 0 ? fmt.format(new java.util.Date(f.lastModified())) : "?").append('\n');
                shown++;
            }
            sb.append("[app] ").append(d).append(": ").append(fs.length).append(" entries, ").append(shown).append(" .sh/.txt file(s):\n").append(inner);
        }
        return sb.toString();
    }

    /** Reads the newest report/probe/trace file; if nothing was written, shows the helper logs it can read. */
    private static String readCapped(File f, int max) {
        try {
            String t = readStream(new java.io.FileInputStream(f));
            return t.length() > max ? t.substring(0, max) + "\n...(cut)" : t;
        } catch (Exception e) {
            return "(unreadable: " + e + ")";
        }
    }

    private static boolean isReportName(File f) {
        String n = f.getName().toLowerCase(Locale.US);
        return n.contains("report") && !n.contains("probe") && !n.contains("trace") && !n.contains("tiny");
    }

    private void readReport() {
        try {
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);
            List<File> cands = new ArrayList<>();
            cands.add(new File(getFilesDir(), "report.txt"));
            File ext = getExternalFilesDir(null);
            if (ext != null) cands.add(new File(ext, "report.txt"));
            cands.add(new File(PICKER_REPORT));
            cands.add(new File(PICKER_REPORT2));
            cands.add(new File(PROBE_TXT));
            cands.add(new File(PROBE_TXT2));
            cands.add(new File(TRACE_TXT));
            cands.add(new File(TRACE_TXT2));
            cands.add(new File(TINY_TXT));
            cands.add(new File(TINY_TXT2));
            StringBuilder diag = new StringBuilder();
            List<File> readable = new ArrayList<>();
            File found = null;
            for (File f : cands) {
                String state;
                if (f.exists() && f.length() > 0) {
                    boolean canRead = f.canRead();
                    state = f.length() + " bytes, " + fmt.format(new java.util.Date(f.lastModified()))
                            + (canRead ? "" : ", NOT readable by the app (use Import file...)");
                    if (found == null) found = f;
                    if (canRead) readable.add(f);
                } else {
                    state = f.exists() ? "empty (" + fmt.format(new java.util.Date(f.lastModified())) + ")" : "missing";
                }
                diag.append(f.getAbsolutePath()).append(" : ").append(state).append('\n');
            }
            // v1.5: newest full report first, then any other non-empty candidate whose text differs
            // (probe / trace / tiny), and always the checked-paths list - nothing the run wrote can hide.
            readable.sort((x, y) -> {
                boolean rx = isReportName(x), ry = isReportName(y);
                if (rx != ry) return rx ? -1 : 1;
                return Long.compare(y.lastModified(), x.lastModified());
            });
            StringBuilder helpers = new StringBuilder();
            File iport = new File("/storage/emulated/0/iport_log.txt");
            if (iport.exists() && iport.length() > 0 && iport.canRead()) {
                helpers.append("\n-- /storage/emulated/0/iport_log.txt (").append(iport.length()).append(" bytes) --\n")
                        .append(readCapped(iport, 3000)).append('\n');
            }
            String title, body;
            if (!readable.isEmpty()) {
                File main = readable.get(0);
                String mainText = readCapped(main, 100000);
                StringBuilder sb = new StringBuilder();
                sb.append("from ").append(main.getAbsolutePath()).append(" (")
                        .append(main.length()).append(" bytes, ")
                        .append(fmt.format(new java.util.Date(main.lastModified()))).append(")\n\n")
                        .append(mainText);
                for (int i = 1; i < readable.size(); i++) {
                    File f = readable.get(i);
                    String t = readCapped(f, 100000);
                    if (t.equals(mainText)) continue; // the same text went to several sinks
                    String shownT = t.length() > 3000 ? t.substring(0, 3000) + "\n...(cut)" : t;
                    sb.append("\n\n---- ").append(f.getName()).append(" @ ").append(f.getAbsolutePath())
                            .append(" (").append(f.length()).append(" bytes) ----\n").append(shownT);
                }
                sb.append("\n\n-- files checked --\n").append(diag).append(helpers);
                title = "Report: " + main.length() + " bytes";
                body = sb.toString();
            } else if (found != null) {
                title = "File exists but the app cannot read it";
                body = found.getAbsolutePath() + " has " + found.length() + " bytes, but Android scoped storage hides it from the app.\n"
                        + "Tap 'Import file...' and pick that file - the system picker can read it.\n\nLooked in:\n" + diag;
            } else {
                title = "No report data yet";
                body = "Looked in:\n" + diag
                        + "\nShared storage the app can list:\n" + scanPublicDirs()
                        + helpers.toString()
                        + "\nAll of these are empty: the picked script never reached its first write. Run HexFiber.sh\n"
                        + "(the driver Prepare writes to Download) and tap Read report again. If that does nothing,\n"
                        + "run HexFiber-probe.sh (the 0.5 KB test script) next. Also note what the Handheld Settings\n"
                        + "screen itself showed after you picked the script (error text / toast).";
            }
            append("[app] == " + title + " ==");
            append(body);
            showTextDialog(title, body);
        } catch (Exception e) {
            append("[app] read report failed: " + e);
            showTextDialog("Read report failed", String.valueOf(e));
        }
    }

    /** Popup so a report/import result is always visible, even when the log box is scrolled off screen. */
    private void showTextDialog(String title, String body) {
        try {
            String msg = body == null ? "" : body;
            if (msg.length() > 150000) msg = msg.substring(0, 150000) + "\n...(truncated)";
            final String shown = msg;
            new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(shown)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Copy", (dialog, which) -> copyText(title, shown))
                    .setNegativeButton("Import file...", (dialog, which) -> importReportPicker())
                    .show();
            scrollToEnd();
        } catch (Exception e) {
            append("[app] dialog failed: " + e);
        }
    }

    private void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
        } catch (Exception ignored) { }
    }

    // ---------------- update manager ----------------

    private void onUpdateClick() {
        String tag = latestTag == null ? "" : latestTag;
        if (latestApkUrl != null && compareVersions(stripV(tag), versionName) > 0) {
            downloadAndInstall(latestApkUrl, tag);
        } else {
            checkForUpdate(true);
        }
    }

    private void checkForUpdate(boolean announce) {
        pool.execute(() -> {
            HttpURLConnection c = null;
            try {
                if (announce) append("[update] checking " + API_LATEST);
                c = (HttpURLConnection) new URL(API_LATEST).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "HexFiber/" + versionName);
                int code = c.getResponseCode();
                String body = readStream(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
                if (code != 200) {
                    append("[update] GitHub API returned HTTP " + code + (announce ? " " + trim(body, 200) : ""));
                    return;
                }
                JSONObject rel = new JSONObject(body);
                String tag = rel.optString("tag_name", "");
                JSONArray assets = rel.optJSONArray("assets");
                String url = null, name = null;
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.getJSONObject(i);
                        String an = a.optString("name", "");
                        if (an.toLowerCase(Locale.US).endsWith(".apk")) {
                            url = a.optString("browser_download_url", "");
                            name = an;
                            break;
                        }
                    }
                }
                if (url == null || url.isEmpty()) {
                    if (announce) append("[update] release " + tag + " has no APK asset");
                    return;
                }
                latestTag = tag;
                latestApkUrl = url;
                String remote = stripV(tag);
                if (compareVersions(remote, versionName) > 0) {
                    final String t = tag;
                    append("[update] update available: " + tag + " (installed v" + versionName + ", asset " + name + ")");
                    ui.post(() -> updateBtn.setText("Install " + t));
                } else if (announce) {
                    append("[update] up to date (installed v" + versionName + ", latest release " + tag + ")");
                }
            } catch (Exception e) {
                append("[update] check failed: " + e);
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    private void downloadAndInstall(String urlStr, String tag) {
        pool.execute(() -> {
            HttpURLConnection c = null;
            try {
                File dir = new File(getFilesDir(), "updates");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
                File apk = new File(dir, "update.apk");
                append("[update] downloading " + urlStr);
                c = (HttpURLConnection) new URL(urlStr).openConnection();
                c.setInstanceFollowRedirects(true);
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "HexFiber/" + versionName);
                int code = c.getResponseCode();
                if (code != 200) {
                    append("[update] download failed: HTTP " + code);
                    return;
                }
                long total = c.getContentLengthLong();
                long got = 0, lastPct = -1;
                try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(apk)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        os.write(buf, 0, n);
                        got += n;
                        if (total > 0) {
                            long pct = got * 100 / total;
                            if (pct >= lastPct + 25 || (pct == 100 && lastPct != 100)) {
                                lastPct = pct;
                                append("[update] " + pct + "% (" + (got / 1024) + " KB)");
                            }
                        }
                    }
                }
                append("[update] downloaded " + (got / 1024) + " KB -> " + apk);
                pendingApk = apk;
                final String t = tag;
                ui.post(() -> startInstaller(apk, t));
            } catch (Exception e) {
                append("[update] download failed: " + e);
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    private boolean canInstallPackages() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || getPackageManager().canRequestPackageInstalls();
    }

    private void startInstaller(File apk, String tag) {
        if (!canInstallPackages()) {
            awaitingInstallPermission = true;
            append("[update] allow 'Install unknown apps' for HexFiber, then come back - install continues automatically");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException e) {
                append("[update] open Settings -> Apps -> HexFiber -> Install unknown apps and allow it");
            }
            return;
        }
        awaitingInstallPermission = false;
        Uri uri = ApkProvider.uriFor(apk.getName());
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
            append("[update] installer opened for " + tag + " - tap Install");
        } catch (ActivityNotFoundException e) {
            append("[update] no installer available: " + e);
        }
    }

    private static String stripV(String tag) {
        if (tag == null) return "";
        return (tag.startsWith("v") || tag.startsWith("V")) ? tag.substring(1) : tag;
    }

    private static int compareVersions(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int y = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ').trim();
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String readStream(InputStream in) throws IOException {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }
}

