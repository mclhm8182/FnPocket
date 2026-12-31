package com.fnpocket.installer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** 向导式一键安装：自检 → 自动下载官方 fnOS → PRoot 用户态构建 → 启动后台 */
public class MainActivity extends Activity {
    private static final int REQ_LOCAL = 1001;
    private static final String[] STEPS = {
            "检查系统镜像", "下载 fnOS", "校验完整性", "解包部署", "适配 Android", "启动后台"
    };

    private static final int MP = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WC = LinearLayout.LayoutParams.WRAP_CONTENT;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private TextView subtitleView;
    private TextView checkView;
    private TextView stepView;
    private Button btnMain;
    private Button btnLocal;
    private Button btnOpen;
    private TextView logView;
    private DeviceInfo device;
    private Manifest manifest;
    private Uri localUri;
    private boolean busy = false;
    private boolean done = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("FnPocket");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F5F6F8"));
        root.setPadding(dp(18), dp(18), dp(18), dp(18));

        TextView title = new TextView(this);
        title.setText("FnPocket");
        title.setTextSize(28);
        title.setTextColor(Color.parseColor("#111827"));
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        subtitleView = new TextView(this);
        subtitleView.setText("在安卓手机上运行飞牛 fnOS");
        subtitleView.setTextSize(14);
        subtitleView.setTextColor(Color.parseColor("#4B5563"));
        subtitleView.setPadding(0, dp(2), 0, dp(14));
        root.addView(subtitleView);

        statusView = new TextView(this);
        statusView.setText("正在检查设备...");
        statusView.setTextSize(15);
        statusView.setGravity(Gravity.CENTER_VERTICAL);
        statusView.setTextColor(Color.parseColor("#1D4ED8"));
        statusView.setPadding(dp(14), dp(12), dp(14), dp(12));
        statusView.setBackgroundColor(Color.parseColor("#E8F0FE"));
        root.addView(statusView, lp(MP, WC));

        stepView = new TextView(this);
        stepView.setTextSize(13);
        stepView.setTextColor(Color.parseColor("#374151"));
        stepView.setPadding(dp(4), dp(12), dp(4), dp(4));
        root.addView(stepView, lp(MP, WC));

        checkView = new TextView(this);
        checkView.setTextSize(13);
        checkView.setTextColor(Color.parseColor("#1F2937"));
        checkView.setPadding(dp(12), dp(10), dp(12), dp(10));
        checkView.setBackgroundColor(Color.WHITE);
        root.addView(checkView, lp(MP, WC));

        btnMain = new Button(this);
        btnMain.setText("一键安装 fnOS");
        btnMain.setTextSize(16);
        btnMain.setBackgroundColor(Color.parseColor("#1D4ED8"));
        btnMain.setTextColor(Color.WHITE);
        btnMain.setEnabled(false);
        root.addView(btnMain, lp(MP, WC, 0));

        btnLocal = new Button(this);
        btnLocal.setText("导入本地系统包");
        btnLocal.setTextSize(14);
        btnLocal.setEnabled(false);
        root.addView(btnLocal, lp(MP, WC, 0));

        btnOpen = new Button(this);
        btnOpen.setText("打开飞牛后台");
        btnOpen.setTextSize(15);
        btnOpen.setEnabled(false);
        root.addView(btnOpen, lp(MP, WC, 0));

        TextView note = new TextView(this);
        note.setText("免刷机 · 免 Root · PRoot 用户态运行 · 系统从飞牛官方源自动获取");
        note.setTextSize(12);
        note.setTextColor(Color.parseColor("#6B7280"));
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, dp(8), 0, dp(8));
        root.addView(note, lp(MP, WC, 0));

        ScrollView scroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextColor(Color.parseColor("#6B7280"));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(logView);
        root.addView(scroll, lp(MP, 0, 1));

        setContentView(root);

        btnMain.setOnClickListener(v -> startInstall(null));
        btnLocal.setOnClickListener(v -> pickLocalPackage());
        btnOpen.setOnClickListener(v -> openWebUi());
        statusView.setOnClickListener(v -> configureSource());

        runProbe();
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams lp(int w, int h, int weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void setStatus(String s, int color) {
        statusView.setText(s);
        statusView.setTextColor(color);
    }

    private void appendLog(String s) {
        logView.append(s);
    }

    private void runProbe() {
        setStatus("正在检查设备...", Color.parseColor("#1D4ED8"));
        new Thread(() -> {
            DeviceInfo d = DeviceProbe.probe(this);
            Manifest m = Manifest.loadBundled(this);
            ui.post(() -> {
                device = d;
                manifest = m;
                renderChecks(d, m);
                if (d.isEligibleDevice()) {
                    setStatus("设备已就绪，点下方按钮开始安装", Color.parseColor("#15803D"));
                    btnMain.setEnabled(!busy);
                    btnLocal.setEnabled(!busy);
                } else {
                    setStatus("这台设备暂不支持，详见检查结果", Color.parseColor("#B91C1C"));
                    btnMain.setEnabled(false);
                    btnLocal.setEnabled(false);
                }
            });
        }).start();
    }

    private void renderChecks(DeviceInfo d, Manifest m) {
        StringBuilder sb = new StringBuilder();
        for (DeviceInfo.Check c : d.checks) {
            sb.append(c.state == 0 ? "✓ " : (c.state == 1 ? "· " : "✕ "))
                    .append(c.title).append("　").append(c.detail).append("\n");
        }
        checkView.setText(sb.toString());
        done = LocalBuilder.isBuilt(this);
        btnOpen.setEnabled(done && !busy);
        btnMain.setText(done ? "重新安装 fnOS" : "一键安装 fnOS");
        if (done) {
            setStatus("fnOS 已安装，可直接打开后台", Color.parseColor("#15803D"));
            btnMain.setEnabled(!busy);
            btnLocal.setEnabled(!busy);
        }
        stepView.setText("");
    }

    private void renderSteps(int active, String detail) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < STEPS.length; i++) {
            String mark = i < active ? "✓ " : (i == active ? "▸ " : "　");
            sb.append(mark).append(STEPS[i]).append("\n");
        }
        if (detail != null && !detail.isEmpty()) sb.append(detail).append("\n");
        stepView.setText(sb.toString());
    }

    private void pickLocalPackage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_LOCAL);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOCAL && resultCode == RESULT_OK && data != null && data.getData() != null) {
            localUri = data.getData();
            startInstall(localUri);
        }
    }

    private void startInstall(Uri local) {
        if (device == null || !device.isEligibleDevice() || busy) return;
        busy = true;
        btnMain.setEnabled(false);
        btnLocal.setEnabled(false);
        btnOpen.setEnabled(false);
        logView.setText("");
        Manifest m = resolveManifest(manifest);
        manifest = m;
        final DeviceInfo d = device;
        final Manifest active = m;
        final Uri source = local;
        new Thread(() -> {
            try {
                ui.post(() -> {
                    setStatus("正在准备 fnOS " + active.fnosVersion + "...", Color.parseColor("#1D4ED8"));
                    renderSteps(0, "");
                });
                File localFile = null;
                if (source != null) {
                    localFile = copyLocal(source);
                }
                final File pkg = localFile;
                String result = LocalBuilder.build(this, d, active, pkg,
                        (name, downloaded, total) -> ui.post(() -> {
                            int pct = total > 0 ? (int) (downloaded * 100 / total) : 0;
                            setStatus("正在下载 fnOS · " + pct + "%", Color.parseColor("#1D4ED8"));
                            renderSteps(1, downloaded / (1024 * 1024) + " / "
                                    + (total > 0 ? total / (1024 * 1024) : "?") + " MiB");
                        }),
                        (index, text) -> ui.post(() -> {
                            renderSteps(index, text);
                            setStatus(text, Color.parseColor("#1D4ED8"));
                        }));
                ui.post(() -> {
                    appendLog(result + "\n");
                    setStatus("安装完成，可进入飞牛后台", Color.parseColor("#15803D"));
                    done = true;
                    btnMain.setText("重新安装 fnOS");
                    btnMain.setEnabled(true);
                    btnLocal.setEnabled(true);
                    btnOpen.setEnabled(true);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    appendLog("安装未完成：" + e.getMessage() + "\n");
                    setStatus("安装未完成，可点重试", Color.parseColor("#B91C1C"));
                    btnMain.setEnabled(true);
                    btnLocal.setEnabled(true);
                    btnOpen.setEnabled(LocalBuilder.isBuilt(this));
                });
            } finally {
                busy = false;
            }
        }).start();
    }

    private File copyLocal(Uri uri) throws Exception {
        File dir = new File(getFilesDir(), "fnos/cache");
        dir.mkdirs();
        File out = new File(dir, "local-rootfs.tgz");
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream os = new FileOutputStream(out, false)) {
            byte[] buf = new byte[65536];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                total += n;
                if (total % (8 * 1024 * 1024) < 65536) {
                    final long copied = total;
                    ui.post(() -> setStatus("正在导入本地系统包 · " + copied / (1024 * 1024) + " MiB",
                            Color.parseColor("#1D4ED8")));
                }
            }
        }
        return out;
    }

    private Manifest resolveManifest(Manifest base) {
        if (base == null || base.remoteManifest.isEmpty()) return base;
        try {
            Manifest fresh = Manifest.fetch(base.remoteManifest);
            if (!fresh.components.isEmpty()) return fresh;
        } catch (Exception e) {
            ui.post(() -> appendLog("在线清单暂不可达，使用内置清单。\n"));
        }
        return base;
    }

    private void openWebUi() {
        int port = manifest == null ? 5666 : manifest.webuiPort;
        String ip = device == null ? "<手机IP>" : device.localIp;
        String url = "http://" + ip + ":" + port;
        try {
            Intent intent = new Intent(this, WebUiActivity.class);
            intent.putExtra(WebUiActivity.EXTRA_URL, url);
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {
                Toast.makeText(this, "请手动打开 " + url, Toast.LENGTH_LONG).show();
            }
        }
    }

    private void configureSource() {
        EditText input = new EditText(this);
        input.setHint("https://.../manifest.json");
        input.setText(manifest == null ? "" : manifest.remoteManifest);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("在线分发清单")
                .setMessage("默认从 FnPocket 清单拉取系统组件；也可指向自建清单。点右上角标题可重新检测设备。")
                .setView(input)
                .setPositiveButton("保存", (dialog, which) -> {
                    String url = input.getText().toString().trim();
                    Manifest m = manifest == null ? Manifest.loadBundled(this) : manifest;
                    m.remoteManifest = url;
                    manifest = m;
                    runProbe();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
