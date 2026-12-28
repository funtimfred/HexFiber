package gg.superbot.rp6npu;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Single-screen shell for the RP6 NPU unlocker: pushes the native binary + script via root, runs them, streams output. */
public class MainActivity extends Activity {
    private static final String DIR = "/data/local/tmp/npu-unlock";

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder logBuf = new StringBuilder();
    private TextView out;
    private boolean pushed = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("RP6 NPU unlocker  (SM8550 / Hexagon v73)");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(16);
        root.addView(title);

        root.addView(row(
                btn("Full run", "all"),
                btn("Status", "status"),
                btn("Unlock", "unlock")));
        root.addView(row(
                btn("Perf", "perf"),
                btn("Boot module", "module"),
                btn("Clear", null)));
        root.addView(btn("env", "env"));

        ScrollView scroll = new ScrollView(this);
        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(12);
        out.setTextIsSelectable(true);
        out.setText("Needs Magisk root (su). Tap Full run first.\n");
        scroll.addView(out);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = pad;
        root.addView(scroll, lp);
        setContentView(root);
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

    private Button btn(String label, String cmd) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> {
            if (cmd == null) { clearLog(); return; }
            runTask(cmd);
        });
        return b;
    }

    private void clearLog() {
        logBuf.setLength(0);
        out.setText("");
    }

    private void append(String s) {
        ui.post(() -> {
            logBuf.append(s).append('\n');
            out.setText(logBuf.toString());
        });
    }

    private void runTask(String cmd) {
        pool.execute(() -> {
            try {
                if (!pushed) pushPayload();
                String rootCmd = "sh '" + DIR + "/npu-unlock.sh' " + cmd;
                runRoot(rootCmd);
            } catch (Exception e) {
                append("[app] " + e);
            }
        });
    }

    /** Copy assets into app files dir, then (as root) into /data/local/tmp/npu-unlock. */
    private void pushPayload() throws IOException {
        File base = getFilesDir();
        copyAsset("npu_unlock", new File(base, "npu_unlock"));
        copyAsset("npu-unlock.sh", new File(base, "npu-unlock.sh"));
        File mg = new File(base, "magisk");
        mg.mkdirs();
        String[] list = getAssets().list("magisk");
        if (list != null) for (String n : list) copyAsset("magisk/" + n, new File(mg, n));

        String cmd = "mkdir -p " + DIR + "/magisk"
                + " && cp " + base + "/npu_unlock " + DIR + "/npu_unlock"
                + " && cp " + base + "/npu-unlock.sh " + DIR + "/npu-unlock.sh"
                + " && cp " + base + "/magisk/* " + DIR + "/magisk/"
                + " && chmod 755 " + DIR + "/npu_unlock " + DIR + "/npu-unlock.sh"
                + " && echo '[app] payload pushed to " + DIR + " uid:' $(id -u)";
        append("$ su -c 'push payload'");
        runProcess(new String[]{"su", "-c", cmd});
        pushed = true;
    }

    private void copyAsset(String name, File dst) throws IOException {
        try (InputStream in = getAssets().open(name); OutputStream os = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private void runRoot(String cmd) throws IOException, InterruptedException {
        append("\n$ su -c '" + cmd + "'");
        int rc = runProcess(new String[]{"su", "-c", cmd});
        append("[exit " + rc + "]");
    }

    private int runProcess(String[] argv) throws IOException {
        Process p;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
        } catch (IOException e) {
            append("[app] could not start su: " + e.getMessage() + " (is Magisk installed?)");
            return -1;
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) append(line);
        }
        try { return p.waitFor(); } catch (InterruptedException e) { return -1; }
    }
}
