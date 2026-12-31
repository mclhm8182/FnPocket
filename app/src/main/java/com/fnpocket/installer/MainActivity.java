package com.fnpocket.installer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.UriPermission;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_PICK_ZIP = 1001;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private TextView reportView;
    private Button btnProbe;
    private Button btnPick;
    private Button btnInstall;
    private Button btnExport;
    private DeviceInfo device;
    private File selectedZip;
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
        subtitle.setText("在安卓手机上原生运行飞牛 fnOS · 首个验证机型 Redmi Note 5 (whyred)");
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

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(12), 0, dp(8));
        btnProbe = button("检测设备");
        btnPick = button("选择刷机包");
        buttons.addView(btnProbe, lp(1, 0));
        buttons.addView(btnPick, lp(1, 0));
        root.addView(buttons, lp(0, 0));

        LinearLayout buttons2 = new LinearLayout(this);
        buttons2.setOrientation(LinearLayout.HORIZONTAL);
        btnInstall = button("一键安装");
        btnExport = button("导出 TWRP 脚本");
        buttons2.addView(btnInstall, lp(1, 0));
        buttons2.addView(btnExport, lp(1, 0));
        root.addView(buttons2, lp(0, 0));

        TextView warn = new TextView(this);
        warn.setText("风险提示：原生刷机会清空 fnos_root 并覆盖 boot，可能导致变砖或数据丢失。请勿在主力机操作，刷机前完整备份。本项目与小米、飞牛官方无关。");
        warn.setTextSize(12);
        warn.setTextColor(Color.parseColor("#B91C1C"));
        warn.setPadding(dp(10), dp(10), dp(10), dp(10));
        warn.setBackgroundColor(Color.parseColor("#FEF2F2"));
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

        btnProbe.setOnClickListener(v -> runProbe());
        btnPick.setOnClickListener(v -> pickPackage());
        btnInstall.setOnClickListener(v -> confirmInstall());
        btnExport.setOnClickListener(v -> exportScript());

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
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        return p;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void setStatus(String s, int color) {
        statusView.setText(s);
        statusView.setTextColor(color);
    }

    private void runProbe() {
        if (busy) return;
        setStatus("正在检测设备（只读）...", Color.parseColor("#1D4ED8"));
        new Thread(() -> {
            DeviceInfo d = DeviceProbe.probe(this);
            ui.post(() -> {
                device = d;
                renderReport(d);
                if (d.isEligibleDevice()) {
                    setStatus("设备满足准入条件" + (d.canInstallInApp() ? "，可执行一键安装" : "，需先准备 root 与 fnos_root 分区"),
                            Color.parseColor("#15803D"));
                } else {
                    setStatus("设备不满足准入条件，已禁止安装", Color.parseColor("#B91C1C"));
                }
            });
        }).start();
    }

    private void renderReport(DeviceInfo d) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== 设备检测（只读） ===\n");
        sb.append("型号: ").append(d.model).append("\n");
        sb.append("代号: ").append(d.codename).append("  /  boot.device: ").append(d.bootDevice).append("\n");
        sb.append("槽位: ").append(d.slotSuffix.isEmpty() ? "A-only" : "A/B (" + d.slotSuffix + ")").append("\n");
        sb.append("局域网 IP: ").append(d.localIp).append("\n\n");

        sb.append("=== 准入判定 ===\n");
        for (DeviceInfo.Check c : d.checks) {
            String tag = c.state == 0 ? "[通过]" : (c.state == 1 ? "[注意]" : "[阻断]");
            sb.append(tag).append(" ").append(c.title).append(": ").append(c.detail).append("\n");
        }

        if (d.profile != null) {
            sb.append("\n=== 机型说明 ===\n");
            sb.append("分区方案: ").append(d.profile.optString("partition_scheme")).append("\n");
            sb.append("boot 分区: ").append(d.profile.optString("boot_partition")).append("\n");
            sb.append("fnos_root: ext4, 建议 >= ").append(d.profile.optLong("fnos_root_recommended_gib", 20)).append(" GiB\n");
            sb.append("分区提示: ").append(d.profile.optString("partition_note")).append("\n");
            String gaps = d.profile.optString("known_gaps", "");
            if (!gaps.isEmpty()) sb.append("主线内核缺口: ").append(gaps).append("\n");
        }
        sb.append("\n=== 刷机包 ===\n");
        sb.append(selectedZip == null ? "尚未选择" : selectedZip.getName()).append("\n");
        reportView.setText(sb.toString());
        updateButtons();
    }

    private void updateButtons() {
        boolean ready = device != null && device.canInstallInApp() && selectedZip != null && !busy;
        btnInstall.setEnabled(ready);
        btnExport.setEnabled(device != null && device.profile != null && !busy);
        btnProbe.setEnabled(!busy);
        btnPick.setEnabled(!busy);
    }

    private void pickPackage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"));
        startActivityForResult(intent, REQ_PICK_ZIP);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_ZIP && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
                getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (Exception ignored) {
            }
            File dest = new File(getFilesDir(), "selected-package.zip");
            new Thread(() -> {
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    selectedZip = dest;
                    ui.post(() -> {
                        setStatus("已载入刷机包: " + dest.length() / (1024 * 1024) + " MiB", Color.parseColor("#1D4ED8"));
                        if (device != null) renderReport(device);
                    });
                } catch (Exception e) {
                    ui.post(() -> setStatus("读取刷机包失败: " + e.getMessage(), Color.parseColor("#B91C1C")));
                }
            }).start();
        }
    }

    private void confirmInstall() {
        if (device == null || !device.canInstallInApp() || selectedZip == null) return;
        String bootDev = "/dev/block/by-name/" + device.profile.optString("boot_partition", "boot");
        new AlertDialog.Builder(this)
                .setTitle("确认写入 " + device.codename + "？")
                .setMessage("将清空 fnos_root 并覆盖 " + bootDev + "，原 boot 会自动备份到 /sdcard/Download/fnpocket-backup/。\n\n"
                        + "仅当刷机包与 " + device.codename + " 匹配时才可继续。变砖与数据丢失风险自负，是否继续？")
                .setPositiveButton("继续安装", (dialog, which) -> doInstall())
                .setNegativeButton("取消", null)
                .show();
    }

    private void doInstall() {
        busy = true;
        updateButtons();
        DeviceInfo d = device;
        File zip = selectedZip;
        new Thread(() -> {
            try {
                ui.post(() -> setStatus("校验并解包刷机包...", Color.parseColor("#1D4ED8")));
                PackageVerifier.Payload p = PackageVerifier.unpack(zip, new File(getFilesDir(), "payload"), d.codename);
                ui.post(() -> appendLog("SHA256 校验通过\n  rootfs: " + p.sha256Rootfs + "\n  boot: " + p.sha256Boot + "\n"));
                String result = Installer.install(d, p, text -> ui.post(() -> appendLog(text + "\n")));
                ui.post(() -> {
                    appendLog(result + "\n");
                    setStatus("安装完成，请重启手机", Color.parseColor("#15803D"));
                });
            } catch (Exception e) {
                ui.post(() -> {
                    appendLog("安装失败: " + e.getMessage() + "\n");
                    setStatus("安装失败，请查看日志", Color.parseColor("#B91C1C"));
                });
            } finally {
                busy = false;
                ui.post(this::updateButtons);
            }
        }).start();
    }

    private void exportScript() {
        if (device == null || device.profile == null) return;
        try {
            String path = Installer.exportTwrpScript(device, getFilesDir());
            appendLog("已导出 TWRP 脚本: " + path + "\n");
            Toast.makeText(this, "已导出到 " + path, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "导出失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void appendLog(String s) {
        reportView.append(s);
    }
}
