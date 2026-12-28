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
import android.os.Looper;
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
        root.addView(row(btn("Root check", () -> pool.execute(this::rootCheck)), btn("Copy log", this::copyLog),
                btn("Clear", this::clearLog)));
        updateBtn = btn("Update", this::onUpdateClick);
        root.addView(row(btn("Prepare (no Magisk)", this::prepareBuiltinRoot), btn("Read report", this::readReport), updateBtn));
        root.addView(row(btn("Import file...", this::importReportPicker), btn("List files", this::listPublicFiles),
                btn("Copy log", this::copyLog)));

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
        append("[app] stock RP6, no Magisk, no wipe: tap 'Prepare (no Magisk)' -> it saves Downloads/HexFiber.sh; pick that file in Handheld Settings -> Advanced -> Run script as Root");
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

    // Non-root scan of what the app can see, then the real su probe.
    private void rootCheck() {
        suPath = null;
        append("[app] == Root check ==");
        append("[app] selinux: " + orQ(sh("getenforce")) + " | app uid: " + orQ(sh("id -u")));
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
     * Builds HexFiber.sh: a single self-contained file to pick in
     * Handheld Settings -> Advanced -> Run script as Root. Payload is embedded as base64,
     * so it works from any copy the picker makes; it runs the full unlock and writes the report
     * to several locations (logging starts before the first risky command).
     */
    private String buildRootScript(File report) throws IOException {
        File internal = new File(getFilesDir(), "report.txt");
        StringBuilder sb = new StringBuilder();
        sb.append("#!/system/bin/sh\n");
        sb.append("# HexFiber v").append(versionName).append(" - root runner for Handheld Settings -> Advanced -> Run script as Root.\n");
        sb.append("# Self-contained: the payload is embedded below (base64), so any copy of this file works.\n");
        sb.append("# Output goes to /data/local/tmp/hf-report.txt and is copied to every sink that is actually writable.\n");
        sb.append("setenforce 0 2>/dev/null; SELBG=$(getenforce 2>/dev/null)\n");
        sb.append("D=/data/local/tmp/hf\n");
        sb.append("LOG=/data/local/tmp/hf-report.txt\n");
        sb.append("REP_INT='").append(internal.getAbsolutePath()).append("'\n");
        sb.append("REP_APP='").append(report.getAbsolutePath()).append("'\n");
        sb.append("REP_DL='").append(PICKER_REPORT).append("'\n");
        sb.append("REP_DL2='").append(PICKER_REPORT2).append("'\n");
        sb.append("APPUID=$(stat -c %u /data/user/0/gg.superbot.rp6npu 2>/dev/null)\n");
        sb.append("SINK=\"\"\n");
        sb.append("add_sink() {\n");
        sb.append("  t=\"$1\"; [ -n \"$t\" ] || return 1\n");
        sb.append("  case \"$SINK\" in *\"$t\"*) return 0;; esac\n");
        sb.append("  d=$(dirname \"$t\"); [ -d \"$d\" ] || mkdir -p \"$d\" 2>/dev/null\n");
        sb.append("  if ! ( echo >> \"$t\" ) 2>/dev/null; then\n");
        sb.append("    rm -f \"$t\" 2>/dev/null\n");
        sb.append("    ( : > \"$t\" ) 2>/dev/null || return 1\n");
        sb.append("  fi\n");
        sb.append("  chmod 666 \"$t\" 2>/dev/null\n");
        sb.append("  [ -n \"$APPUID\" ] && chown \"$APPUID\" \"$t\" 2>/dev/null\n");
        sb.append("  SINK=\"$SINK $t\"; return 0\n");
        sb.append("}\n");
        sb.append("add_sink \"$LOG\" || { LOG=/storage/emulated/0/HexFiber-report.txt; add_sink \"$LOG\"; }\n");
        sb.append("add_sink \"$REP_INT\"; add_sink \"$REP_APP\"; add_sink \"$REP_DL\"; add_sink \"$REP_DL2\"\n");
        sb.append("[ -n \"$SINK\" ] || SINK=\"$LOG\"\n");
        sb.append("mkdir -p \"$D/magisk\" 2>/dev/null || { D=/data/local/tmp/hf-$$; mkdir -p \"$D/magisk\" 2>/dev/null; }\n");
        sb.append("b64d() {\n");
        sb.append("  if command -v base64 >/dev/null 2>&1; then base64 -d; return $?; fi\n");
        sb.append("  if command -v toybox >/dev/null 2>&1; then toybox base64 -d; return $?; fi\n");
        sb.append("  if [ -x /system/bin/toybox ]; then /system/bin/toybox base64 -d; return $?; fi\n");
        sb.append("  if command -v busybox >/dev/null 2>&1; then busybox base64 -d; return $?; fi\n");
        sb.append("  cat >/dev/null 2>&1; return 127\n");
        sb.append("}\n");
        sb.append("u() { b64d > \"$D/$1\"; }\n");
        sb.append("sz() { s=$(wc -c < \"$D/$1\" 2>/dev/null | tr -d ' '); [ \"$s\" = \"$2\" ] && echo \"[hf] payload ok: $1 ($s bytes)\" || echo \"[hf] payload BAD: $1 got ${s:-0} want $2 (base64 decoder missing or script truncated)\"; }\n");
        sb.append("publish() {\n");
        sb.append("  [ -s \"$LOG\" ] || return 0\n");
        sb.append("  for t in \"$REP_INT\" \"$REP_APP\" \"$REP_DL\" \"$REP_DL2\"; do\n");
        sb.append("    [ \"$t\" != \"$LOG\" ] || continue\n");
        sb.append("    d=$(dirname \"$t\"); [ -d \"$d\" ] || mkdir -p \"$d\" 2>/dev/null\n");
        sb.append("    if ! cat \"$LOG\" > \"$t\" 2>/dev/null; then rm -f \"$t\" 2>/dev/null; cat \"$LOG\" > \"$t\" 2>/dev/null || continue; fi\n");
        sb.append("    chmod 666 \"$t\" 2>/dev/null; [ -n \"$APPUID\" ] && chown \"$APPUID\" \"$t\" 2>/dev/null\n");
        sb.append("  done\n");
        sb.append("}\n");
        sb.append("run_all() {\n");
        sb.append("  echo \"== HexFiber v").append(versionName).append(" root run ==\"\n");
        sb.append("  echo \"[hf] date=$(date 2>/dev/null) uid=$(id -u 2>&1) id=$(id 2>&1)\"\n");
        sb.append("  echo \"[hf] selinux=$SELBG (before setenforce 0) kernel=$(uname -r 2>/dev/null) shell=$0\"\n");
        sb.append("  echo \"[hf] sinks:$SINK\"\n");
        sb.append("  echo \"[hf] device=$(getprop ro.product.manufacturer 2>/dev/null) $(getprop ro.product.model 2>/dev/null) board=$(getprop ro.board.platform 2>/dev/null)\"\n");
        sb.append("  echo \"[hf] PATH=$PATH\"\n");
        sb.append("  echo \"[hf] tools: base64=$(command -v base64 2>/dev/null || echo MISSING) toybox=$(command -v toybox 2>/dev/null || echo MISSING) tee=$(command -v tee 2>/dev/null || echo MISSING) insmod=$(command -v insmod 2>/dev/null || echo MISSING) setenforce=$(command -v setenforce 2>/dev/null || echo MISSING)\"\n");
        sb.append("  echo \"[hf] stage dir: $D writable=$( [ -w \"$D/magisk\" ] && echo yes || echo NO )\"\n");
        embedAsset(sb, "npu_unlock", "npu_unlock");
        embedAsset(sb, "npu-unlock.sh", "npu-unlock.sh");
        embedAsset(sb, "hexfiber_npu.ko", "hexfiber_npu.ko");
        String[] mag = getAssets().list("magisk");
        if (mag != null) for (String n : mag) embedAsset(sb, "magisk/" + n, "magisk/" + n);
        sb.append("  chmod 755 \"$D/npu_unlock\" \"$D/npu-unlock.sh\"\n");
        sb.append("  chmod 644 \"$D/hexfiber_npu.ko\" \"$D\"/magisk/* 2>/dev/null\n");
        sb.append("  echo \"[hf] running npu-unlock.sh all\"\n");
        sb.append("  sh \"$D/npu-unlock.sh\" all\n");
        sb.append("  echo \"[hexfiber] script exit $?\"\n");
        sb.append("}\n");
        sb.append("if command -v tee >/dev/null 2>&1; then\n");
        sb.append("  run_all 2>&1 | tee $SINK 2>/dev/null\n");
        sb.append("else\n");
        sb.append("  run_all 2>&1 >> \"$LOG\" 2>/dev/null || run_all 2>&1\n");
        sb.append("fi\n");
        sb.append("publish\n");
        sb.append("sync 2>/dev/null || true\n");
        sb.append("for t in \"$LOG\" \"$REP_INT\" \"$REP_APP\" \"$REP_DL\" \"$REP_DL2\"; do [ -s \"$t\" ] && echo \"[hf] saved: $t ($(wc -c < \"$t\" 2>/dev/null | tr -d ' ') bytes)\"; done\n");
        sb.append("echo \"[hexfiber] done\"\n");
        return sb.toString();
    }

    /** Writes HexFiber.sh where the system file picker can browse it (public Download, then storage root). */
    private List<File> writePickerScript(String script) {
        List<File> saved = new ArrayList<>();
        byte[] data = script.getBytes(StandardCharsets.UTF_8);
        for (String p : new String[]{PICKER_SCRIPT, PICKER_SCRIPT2}) {
            try {
                File f = new File(p);
                File par = f.getParentFile();
                if (par != null && !par.exists()) par.mkdirs();
                try (OutputStream os = new FileOutputStream(f)) {
                    os.write(data);
                }
                f.setReadable(true, false);
                saved.add(f);
            } catch (Exception e) {
                append("[app] could not write " + p + ": " + e);
            }
        }
        return saved;
    }

    /** Stages the payload, writes a self-contained HexFiber.sh to Download, and shows where to pick it. */
    private void prepareBuiltinRoot() {
        pool.execute(() -> {
            try {
                File ext = getExternalFilesDir(null);
                File hf = hfDir();
                stageAssets(hf);
                cleanupStaleFiles();
                seedReportFiles();
                File report = new File(ext, "report.txt");
                String script = buildRootScript(report);
                List<File> saved = writePickerScript(script);
                File go = new File(hf, ROOT_HELPER);
                try (OutputStream os = new FileOutputStream(go)) {
                    os.write(script.getBytes(StandardCharsets.UTF_8));
                }
                String cmd = "sh " + go.getAbsolutePath();
                copyText("HexFiber script path", saved.isEmpty() ? cmd : saved.get(0).getAbsolutePath());
                append("[app] built self-contained HexFiber.sh (" + (script.length() / 1024) + " KB, payload embedded)");
                if (saved.isEmpty()) {
                    append("[app] public folders not writable from the app - the same script is at:");
                    append("[app]   " + go.getAbsolutePath());
                    append("[app] copy it into Download (any file manager) and pick it in Handheld Settings");
                } else {
                    append("[app] == script saved - in Handheld Settings -> Advanced -> Run script as Root: ==");
                    for (File f : saved) append("[app]   pick " + f.getAbsolutePath() + " (" + f.length() + " bytes)");
                    append("[app] (file picker: Downloads -> HexFiber.sh; the path is copied to clipboard)");
                }
                append("[app] it needs no other file or paste: it stages the payload under /data/local/tmp/hf and runs the full unlock");
                append("[app] when it finishes, come back and tap 'Read report' (if that still says no report, tap 'Import file...' and pick HexFiber-report.txt)");
            } catch (Exception e) {
                append("[app] prepare failed: " + e);
            }
        });
    }

    /** Removes older HexFiber .sh/.txt copies at storage root + Download so only the two current files stay. */
    private void cleanupStaleFiles() {
        String[] keep = {PICKER_SCRIPT, PICKER_SCRIPT2, PICKER_REPORT, PICKER_REPORT2};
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
        for (String d : new String[]{"/storage/emulated/0", "/storage/emulated/0/Download"}) {
            File[] fs = new File(d).listFiles();
            if (fs == null) {
                sb.append("[app] ").append(d).append(": not listable by the app\n");
                continue;
            }
            int shown = 0;
            StringBuilder inner = new StringBuilder();
            for (File f : fs) {
                if (f.isDirectory()) continue;
                String n = f.getName().toLowerCase(Locale.US);
                if (!(n.endsWith(".sh") || n.endsWith(".txt"))) continue;
                inner.append("[app]   ").append(f.getName()).append("  ").append(f.length()).append(" bytes  readable=")
                        .append(f.canRead()).append("  modified=")
                        .append(f.lastModified() > 0 ? fmt.format(new java.util.Date(f.lastModified())) : "?").append('\n');
                shown++;
            }
            sb.append("[app] ").append(d).append(": ").append(fs.length).append(" entries, ").append(shown).append(" .sh/.txt file(s):\n").append(inner);
        }
        return sb.toString();
    }

    /** Shows the newest report the root run wrote: app internal/external dir, Download, or storage root. */
    private void readReport() {
        try {
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);
            List<File> cands = new ArrayList<>();
            cands.add(new File(getFilesDir(), "report.txt"));
            File ext = getExternalFilesDir(null);
            if (ext != null) cands.add(new File(ext, "report.txt"));
            cands.add(new File(PICKER_REPORT));
            cands.add(new File(PICKER_REPORT2));
            StringBuilder diag = new StringBuilder();
            File best = null, found = null;
            for (File f : cands) {
                String state;
                if (f.exists() && f.length() > 0) {
                    boolean canRead = f.canRead();
                    state = f.length() + " bytes, " + fmt.format(new java.util.Date(f.lastModified()))
                            + (canRead ? "" : ", NOT readable by the app (use Import file...)");
                    if (found == null) found = f;
                    if (canRead && (best == null || f.lastModified() > best.lastModified())) best = f;
                } else {
                    state = f.exists() ? "empty (" + fmt.format(new java.util.Date(f.lastModified())) + ")" : "missing";
                }
                diag.append(f.getAbsolutePath()).append(" : ").append(state).append('\n');
            }
            String title, body;
            if (best != null) {
                String t = readStream(new java.io.FileInputStream(best));
                title = "Report: " + best.length() + " bytes";
                body = "from " + best.getAbsolutePath() + "\n\n" + t;
            } else if (found != null) {
                title = "Report exists but the app cannot read it";
                body = found.getAbsolutePath() + " has " + found.length() + " bytes, but Android scoped storage hides it from the app.\n"
                        + "Tap 'Import file...' and pick that file - the system picker can read it.\n\nLooked in:\n" + diag;
            } else {
                title = "No report data yet";
                body = "Looked in:\n" + diag
                        + "\nShared storage the app can list:\n" + scanPublicDirs()
                        + "\nAn 'empty' file means the root run did not write to it: the script writes its log to\n"
                        + "/data/local/tmp/hf-report.txt first, then copies it to the paths above.\n"
                        + "Tap 'Import file...' and pick HexFiber-report.txt (Download or storage root), or iport_log.txt\n"
                        + "(the Handheld Settings runner's own log), to see what the runner actually did.";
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
