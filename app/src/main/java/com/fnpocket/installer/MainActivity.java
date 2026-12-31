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

/** 小 APK 主流程：检测 → 在线清单 → 断点续传下载 → 本地构建 → 启动 5666 后台 */
public class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private TextView reportView;
    private Button btnBuild;
    private Button btnStart;
    private Button btnOpen;
    private Button btnSource;
    private DeviceInfo device;
    private Manifest manifest;
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("FnPocket · 飞牛 fnOS 一键安装");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F5F6F8"));
        root.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("FnPocket");
        title.setTextSize(26);
        title.setTextColor(Color.parseColor("#111827"));
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("小 APK 在线拉取 fnOS 并本地构建 · 首个验证机型 Redmi Note 5 (whyred)");
        subtitle.setTextSize(13);
        subtitle.setTextColor(Color.parseColor("#4B5563"));
        subtitle.setPadding(0, dp(2), 0, dp(12));
        root.addView(subtitle);

        statusView = new TextView(this);
        statusView.setText("准备中...");
        statusView.setTextSize(14);
        statusView.setTextColor(Color.parseColor("#1D4ED8"));
        statusView.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusView.setBackgroundColor(Color.parseColor("#E8F0FE"));
        root.addView(statusView, lp(0, 0));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(12), 0, dp(6));
        btnBuild = button("一键获取并构建");
        btnStart = button("启动飞牛后台");
        row1.addView(btnBuild, lp(1, 0));
        row1.addView(btnStart, lp(1, 0));
        root.addView(row1, lp(0, 0));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        btnOpen = button("打开 5666 后台");
        btnSource = button("分发源设置");
        row2.addView(btnOpen, lp(1, 0));
        row2.addView(btnSource, lp(1, 0));
        root.addView(row2, lp(0, 0));

        TextView warn = new TextView(this);
        warn.setText("说明：本 APK 不含系统镜像，首次运行按在线清单从飞牛官方 ARM 源拉取并本地组装。支持断点续传与 SHA256 校验；不刷机、不写系统分区。项目与小米、飞牛官方无关。");
        warn.setTextSize(12);
        warn.setTextColor(Color.parseColor("#92400E"));
        warn.setPadding(dp(10), dp(10), dp(10), dp(10));
        warn.setBackgroundColor(Color.parseColor("#FFFBEB"));
        root.addView(warn, lp(0, dp(10)));

        ScrollView scroll = new ScrollView(this);
        reportView = new TextView(this);
        reportView.setTextSize(13);
        reportView.setTextColor(Color.parseColor("#1F2937"));
        reportView.setTypeface(Typeface.MONOSPACE);
        reportView.setTextIsSelectable(true);
        reportView.setPadding(dp(12), dp(12), dp(12), dp(12));
        reportView.setBackgroundColor(Color.WHITE);
        scroll.addView(reportView);
        root.addView(scroll, lp(0, 0, 1));

        setContentView(root);

        btnBuild.setOnClickListener(v -> startBuild());
        btnStart.setOnClickListener(v -> startFnOs());
        btnOpen.setOnClickListener(v -> openWebUi());
        btnSource.setOnClickListener(v -> configureSource());

        runProbe();
    }

    private Button button(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        return b;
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
        reportView.append(s);
    }

    private void runProbe() {
        setStatus("正在只读检测设备...", Color.parseColor("#1D4ED8"));
        new Thread(() -> {
            DeviceInfo d = DeviceProbe.probe(this);
            Manifest m = Manifest.loadBundled(this);
            ui.post(() -> {
                device = d;
                manifest = m;
                renderReport(d, m);
                if (d.isEligibleDevice()) {
                    setStatus("设备满足准入条件，可在线获取并构建 fnOS", Color.parseColor("#15803D"));
                } else {
                    setStatus("设备不满足准入条件，已禁止构建", Color.parseColor("#B91C1C"));
                }
            });
        }).start();
    }

    private void renderReport(DeviceInfo d, Manifest m) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== 设备检测（只读） ===\n");
        sb.append("型号: ").append(d.model).append("\n");
        sb.append("代号: ").append(d.codename).append("  /  ABI: ").append(d.abi).append("\n");
        sb.append("Root: ").append(d.rootAvailable ? "su 可用" : "未 root").append("\n");
        sb.append("局域网 IP: ").append(d.localIp).append("\n\n");
        sb.append("=== 准入判定 ===\n");
        for (DeviceInfo.Check c : d.checks) {
            sb.append(c.state == 0 ? "[通过] " : (c.state == 1 ? "[注意] " : "[阻断] "))
                    .append(c.title).append(": ").append(c.detail).append("\n");
        }
        sb.append("\n=== 在线分发源 ===\n");
        sb.append("官方来源: ").append(m.sourceName).append(" (").append(m.sourcePage).append(")\n");
        sb.append("清单版本: fnOS ").append(m.fnosVersion.isEmpty() ? "未设置" : m.fnosVersion).append("\n");
        sb.append("远端清单: ").append(m.remoteManifest.isEmpty() ? "未配置" : m.remoteManifest).append("\n");
        sb.append("本地构建状态: ").append(LocalBuilder.isBuilt(this) ? "已就绪" : "未构建").append("\n");
        sb.append("\n所需组件:\n");
        for (Manifest.Component c : m.componentsFor(d.codename)) {
            sb.append("  - ").append(c.name).append(" : ")
                    .append(c.url.isEmpty() ? "待发布" : (c.size > 0 ? c.size / (1024 * 1024) + " MiB" : "按需下载"))
                    .append("\n");
        }
        reportView.setText(sb.toString());
        updateButtons();
    }

    private void updateButtons() {
        boolean eligible = device != null && device.isEligibleDevice();
        btnBuild.setEnabled(eligible && !busy);
        btnStart.setEnabled(eligible && LocalBuilder.isBuilt(this) && !busy);
        btnOpen.setEnabled(!busy);
        btnSource.setEnabled(!busy);
    }

    private Manifest resolveManifest(Manifest base) {
        if (base == null || base.remoteManifest.isEmpty()) return base;
        try {
            Manifest fresh = Manifest.fetch(base.remoteManifest);
            if (!fresh.components.isEmpty()) return fresh;
        } catch (Exception e) {
            ui.post(() -> appendLog("远端清单暂不可达，使用内置清单：" + e.getMessage() + "\n"));
        }
        return base;
    }

    private void startBuild() {
        if (device == null || !device.isEligibleDevice() || busy) return;
        busy = true;
        updateButtons();
        final DeviceInfo d = device;
        final Manifest base = manifest;
        new Thread(() -> {
            try {
                ui.post(() -> {
                    setStatus("正在连接分发清单...", Color.parseColor("#1D4ED8"));
                    appendLog("\n=== 开始在线获取并构建 ===\n");
                });
                final Manifest active = resolveManifest(base);
                String result = LocalBuilder.build(this, d, active,
                        (name, downloaded, total) -> ui.post(() ->
                                setStatus("下载 " + name + " · " + downloaded / (1024 * 1024)
                                        + (total > 0 ? " / " + total / (1024 * 1024) : "") + " MiB",
                                        Color.parseColor("#1D4ED8"))),
                        text -> ui.post(() -> appendLog(text + "\n")));
                ui.post(() -> {
                    appendLog(result + "\n");
                    setStatus("构建完成，可启动飞牛后台", Color.parseColor("#15803D"));
                });
            } catch (Exception e) {
                ui.post(() -> {
                    appendLog("构建失败: " + e.getMessage() + "\n");
                    setStatus("构建未完成，详见日志", Color.parseColor("#B91C1C"));
                });
            } finally {
                busy = false;
                ui.post(this::updateButtons);
            }
        }).start();
    }

    private void startFnOs() {
        if (device == null || manifest == null) return;
        new Thread(() -> {
            String r = LocalBuilder.start(this, device, manifest);
            ui.post(() -> {
                appendLog(r + "\n");
                setStatus(r.startsWith("启动失败") ? "启动失败" : "已发起启动",
                        r.startsWith("启动失败") ? Color.parseColor("#B91C1C") : Color.parseColor("#15803D"));
            });
        }).start();
    }

    private void openWebUi() {
        int port = manifest == null ? 5666 : manifest.webuiPort;
        String ip = device == null ? "<手机IP>" : device.localIp;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://" + ip + ":" + port)));
        } catch (Exception e) {
            Toast.makeText(this, "请手动打开 http://" + ip + ":" + port, Toast.LENGTH_LONG).show();
        }
    }

    private void configureSource() {
        EditText input = new EditText(this);
        input.setHint("https://.../manifest.json");
        input.setText(manifest == null ? "" : manifest.remoteManifest);
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("在线分发清单地址")
                .setMessage("默认从 FnPocket 清单服务拉取 fnOS 组件；也可指向你自建的清单。官方镜像说明见 "
                        + (manifest == null ? "https://www.fnnas.com/download-arm" : manifest.sourcePage))
                .setView(input)
                .setPositiveButton("保存并重试", (dialog, which) -> {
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
