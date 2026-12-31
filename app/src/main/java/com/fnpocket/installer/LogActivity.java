package com.fnpocket.installer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 运行日志：查看、导出成文件、一键分享反馈。 */
public class LogActivity extends Activity {
    private static final int MP = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WC = LinearLayout.LayoutParams.WRAP_CONTENT;

    private TextView body;
    private ScrollView scroll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("运行日志");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F5F6F8"));
        root.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        Button refresh = smallButton("刷新");
        Button export = smallButton("导出并分享");
        Button clear = smallButton("清空");
        bar.addView(refresh, new LinearLayout.LayoutParams(0, WC, 1));
        spacer(bar, dp(8));
        bar.addView(export, new LinearLayout.LayoutParams(0, WC, 1.4f));
        spacer(bar, dp(8));
        bar.addView(clear, new LinearLayout.LayoutParams(0, WC, 1));
        root.addView(bar);

        scroll = new ScrollView(this);
        GradientDrawable card = new GradientDrawable();
        card.setColor(Color.WHITE);
        card.setCornerRadius(dp(12));
        scroll.setBackground(card);
        body = new TextView(this);
        body.setTextSize(11);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextColor(Color.parseColor("#1F2937"));
        body.setTextIsSelectable(true);
        body.setPadding(dp(12), dp(12), dp(12), dp(12));
        body.setLineSpacing(0, 1.15f);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(MP, 0, 1));

        setContentView(root);

        refresh.setOnClickListener(v -> load());
        export.setOnClickListener(v -> export());
        clear.setOnClickListener(v -> {
            try {
                FnLog.file(this).delete();
            } catch (Exception ignored) {
            }
            FnLog.i(this, "日志已清空");
            load();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    private void load() {
        String log = FnLog.tail(this, 128 * 1024);
        body.setText(TextUtils.isEmpty(log) ? "暂无日志" : log);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** 把 App 日志和容器输出拼成一份完整报告，写到外部可访问目录并唤起系统分享。 */
    private void export() {
        StringBuilder sb = new StringBuilder();
        sb.append("FnPocket 运行日志\n");
        sb.append("时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\n");
        sb.append("应用版本：").append(version()).append("\n");
        sb.append("设备：").append(android.os.Build.MANUFACTURER).append(" ").append(android.os.Build.MODEL)
                .append(" / Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" / ").append(android.os.Build.SUPPORTED_ABIS.length > 0 ? android.os.Build.SUPPORTED_ABIS[0] : "?")
                .append("\n\n");

        sb.append("==== App 日志（末尾部分） ====\n");
        String appLog = clipTail(FnLog.tail(this, 64 * 1024), 30000);
        sb.append(TextUtils.isEmpty(appLog) ? "（空）\n" : appLog);

        // 容器里各服务自己的输出才是“5666 为什么没起来”的关键：按重要性各自保留末尾
        String[] names = {"init.log", "postgres.log", "console.log"};
        int[] budgets = {24000, 12000, 4000};
        File logDir = new File(getFilesDir(), "fnos/logs");
        for (int i = 0; i < names.length; i++) {
            File f = new File(logDir, names[i]);
            if (!f.isFile() || f.length() == 0) continue;
            sb.append("\n==== 容器 ").append(names[i]).append("（末尾部分） ====\n");
            sb.append(clipTail(tailFile(f, budgets[i] * 2), budgets[i]));
            if (!sb.toString().endsWith("\n")) sb.append("\n");
        }
        File console = new File(getFilesDir(), "fnos/console.log");
        if (console.isFile()) {
            sb.append("\n==== 容器输出 ====\n");
            sb.append(clipTail(tailFile(console, 16 * 1024), 4000));
        }
        // 容器内主守护脚本的启动记录（各服务拉起顺序、PostgreSQL 是否就绪、卷登记结果）
        File boot = new File(getFilesDir(), "fnos/rootfs/var/log/fnpocket/boot.log");
        if (boot.isFile() && boot.length() > 0) {
            sb.append("\n==== 容器 boot.log（末尾部分） ====\n");
            sb.append(clipTail(tailFile(boot, 16000), 8000));
            if (!sb.toString().endsWith("\n")) sb.append("\n");
        }
        // 数据库/建表相关日志：trim 主服务启动时若拿不到 trim 库，handler 会加载失败但进程不退，
        // 之后所有服务都查不到表（登录必失败），这两处日志能直接定位
        String[] extra = {"usr/trim/logs/trim.log", "usr/trim/logs/triminit.log",
                "var/log/fnpocket/trim.log", "var/log/fnpocket/triminit.log", "var/log/fnpocket/volume.log",
                "var/log/fnpocket/account.log"};
        for (String rel : extra) {
            File ef = new File(getFilesDir(), "fnos/rootfs/" + rel);
            if (!ef.isFile() || ef.length() == 0) continue;
            sb.append("\n==== 容器 ").append(rel).append("（末尾部分） ====\n");
            sb.append(clipTail(tailFile(ef, 8000), 4000));
            if (!sb.toString().endsWith("\n")) sb.append("\n");
        }
        // 各服务启动/存活情况：sup 守护会把每个服务的退出码写进自己的日志（exited N），
        // 139=段错误、127=找不到文件、126=不可执行，一眼能看出哪个服务在闪退
        File sdir = new File(getFilesDir(), "fnos/rootfs/var/log/fnpocket");
        if (sdir.isDirectory()) {
            File[] logs = sdir.listFiles();
            StringBuilder crashing = new StringBuilder();
            StringBuilder alive = new StringBuilder();
            if (logs != null) {
                java.util.Arrays.sort(logs, (a, b) -> a.getName().compareTo(b.getName()));
                for (File lf : logs) {
                    if (!lf.isFile() || !lf.getName().endsWith(".log")) continue;
                    String nm = lf.getName().substring(0, lf.getName().length() - 4);
                    if (nm.equals("boot") || nm.equals("trim") || nm.equals("triminit")
                            || nm.equals("volume") || nm.equals("account")) continue;
                    String tail = tailFile(lf, 6000);
                    int idx = tail.lastIndexOf("] exited ");
                    if (idx >= 0) {
                        int code = 0;
                        try {
                            String rest = tail.substring(idx + 9).trim();
                            int sp = rest.indexOf(' ');
                            code = Integer.parseInt(sp > 0 ? rest.substring(0, sp) : rest);
                        } catch (Exception ignored) {
                        }
                        if (code != 0) {
                            crashing.append("  ").append(nm).append(" exited ").append(code).append("\n");
                            sb.append("\n==== 服务 ").append(nm).append("（最近一次异常退出，日志末尾） ====\n");
                            sb.append(clipTail(tail, 1800));
                            if (!sb.toString().endsWith("\n")) sb.append("\n");
                        } else {
                            alive.append("  ").append(nm).append(" ok\n");
                        }
                    } else {
                        alive.append("  ").append(nm).append(" 未见退出记录\n");
                    }
                }
            }
            sb.append("\n==== 容器服务状态汇总 ====\n");
            sb.append(crashing.length() > 0 ? crashing.toString() : "  无异常退出\n");
            sb.append(alive);
        }
        // 端口与 HTTP 探测：5666 元数据桥、5665 nginx、5432 postgres 是否在监听，能否真的应答
        sb.append("\n==== 端口与 HTTP 探测 ====\n");
        sb.append(probePort(5666)).append("\n").append(probePort(5665)).append("\n").append(probePort(5432)).append("\n");
        sb.append(probeHttp(5666)).append("\n").append(probeHttp(5665)).append("\n");
        // 账号环境：fnOS 的登录密码校验走 Linux 用户体系（usersrv 写 /etc/shadow），
        // 若容器里连管理员用户都没有，任何账号点登录都会显示“密码错误”
        sb.append("\n==== 账号环境 ====\n");
        File passwd = new File(getFilesDir(), "fnos/rootfs/etc/passwd");
        boolean hasAdmin = false;
        if (passwd.isFile()) {
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(passwd), "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] c = line.split(":");
                    if (c.length >= 7) {
                        try {
                            int uid = Integer.parseInt(c[2]);
                            if (uid >= 1000 && uid < 65000) {
                                hasAdmin = true;
                                sb.append("passwd: ").append(line).append("\n");
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (!hasAdmin) sb.append("passwd: 没有任何普通用户（uid>=1000），登录必然失败\n");
        File shadow = new File(getFilesDir(), "fnos/rootfs/etc/shadow");
        if (shadow.isFile()) {
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(shadow), "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] c = line.split(":");
                    if (c.length >= 2) {
                        try {
                            // 只比对 passwd 里出现的普通用户，不导出哈希本身
                            if (!hasAdmin) break;
                            java.io.BufferedReader pb = new java.io.BufferedReader(
                                    new java.io.InputStreamReader(new java.io.FileInputStream(passwd), "UTF-8"));
                            String pl;
                            boolean match = false;
                            while ((pl = pb.readLine()) != null) {
                                String[] pc = pl.split(":");
                                if (pc.length >= 3 && pc[0].equals(c[0])) {
                                    int uid = Integer.parseInt(pc[2]);
                                    if (uid >= 1000 && uid < 65000) match = true;
                                }
                            }
                            pb.close();
                            if (match) {
                                String h = c[1];
                                sb.append("shadow[").append(c[0]).append("]: ")
                                        .append(h.isEmpty() || h.startsWith("!") || h.startsWith("*")
                                                ? "锁定/未设置密码(" + h + ")" : "已设置密码(长度" + h.length() + ")")
                                        .append("\n");
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        File trimEtc = new File(getFilesDir(), "fnos/rootfs/usr/trim/etc");
        if (trimEtc.isDirectory()) {
            String[] etcFiles = trimEtc.list();
            if (etcFiles != null) {
                java.util.Arrays.sort(etcFiles);
                StringBuilder fs = new StringBuilder();
                for (String nm : etcFiles) {
                    if (fs.length() > 0) fs.append(", ");
                    fs.append(nm);
                }
                sb.append("usr/trim/etc: ").append(fs).append("\n");
            }
        }
        // 进程状态：能直接看出主栈 / PostgreSQL 是活着还是已经退出
        sb.append("\n==== 容器进程 ====\n");
        File rm = new File(getFilesDir(), "fnos/rootfs/.fnpocket-runtime-ver");
        String rv = "无";
        if (rm.isFile()) {
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(rm), "UTF-8"))) {
                String line = br.readLine();
                if (line != null) rv = line.trim();
            } catch (Exception ignored) {
            }
        }
        sb.append("运行时资源版本=").append(rv).append("（当前 APK ").append(BuildConfig.VERSION_CODE).append("）\n");
        for (String n : new String[]{"init", "postgres"}) {
            File pf = new File(getFilesDir(), "fnos/logs/" + n + ".pid");
            int pid = LocalBuilder.readPid(pf);
            sb.append(n).append(".pid=").append(pid)
                    .append(pid > 0 ? (LocalBuilder.pidAlive(pid) ? " 运行中" : " 已退出") : " 无记录")
                    .append("\n");
        }

        String text = sb.toString();
        String name = "fnpocket-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        String path = null;
        try {
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "logs");
            if (!dir.isDirectory()) dir.mkdirs();
            File out = new File(dir, name);
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(out), "UTF-8")) {
                w.write(text);
            }
            path = out.getAbsolutePath();
        } catch (Exception ignored) {
        }
        if (path != null) FnLog.i(this, "日志已导出：" + path);

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "FnPocket 运行日志");
        send.putExtra(Intent.EXTRA_TEXT, clipTail(text, 60000));
        Intent chooser = Intent.createChooser(send, "分享日志");
        try {
            startActivity(chooser);
        } catch (Exception e) {
            Toast.makeText(this, path != null ? "已导出到 " + path : "分享失败", Toast.LENGTH_LONG).show();
        }
    }

    /** 探测本机端口能否连上：Android 10+ 不允许应用读 /proc/net/tcp，只能直接尝试建连。
     *  主线程做网络 IO 会抛 NetworkOnMainThreadException，因此放到子线程并限时等待。 */
    private String probePort(int port) {
        final String[] out = {"端口 " + port + "：探测超时"};
        Thread t = new Thread(() -> {
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1500);
                out[0] = "端口 " + port + "：可连接（服务在监听）";
            } catch (Exception e) {
                out[0] = "端口 " + port + "：不可连接（" + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " " + e.getMessage()) + "）";
            }
        });
        t.start();
        try {
            t.join(2000);
        } catch (Exception ignored) {
        }
        return out[0];
    }

    /** 直接向本机端口发一次 HTTP 请求，返回状态码与响应开头，确认服务真的能应答 */
    private String probeHttp(int port) {
        final String[] out = {"HTTP 127.0.0.1:" + port + " → 探测超时"};
        Thread t = new Thread(() -> {
            java.net.HttpURLConnection conn = null;
            try {
                java.net.URL u = new java.net.URL("http://127.0.0.1:" + port + "/");
                conn = (java.net.HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(2000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "FnPocket-probe");
                int code = conn.getResponseCode();
                java.io.InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String body = "";
                if (in != null) {
                    byte[] buf = new byte[512];
                    int n = in.read(buf);
                    if (n > 0) body = new String(buf, 0, n, "UTF-8").replaceAll("\\s+", " ");
                    in.close();
                }
                if (body.length() > 120) body = body.substring(0, 120) + "…";
                out[0] = "HTTP 127.0.0.1:" + port + " → " + code + " " + body;
            } catch (Exception e) {
                out[0] = "HTTP 127.0.0.1:" + port + " → 失败：" + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
        t.start();
        try {
            t.join(3000);
        } catch (Exception ignored) {
        }
        return out[0];
    }

    /** 超长时保留末尾（最新的日志），开头用省略标记，避免截断后只剩旧报错 */
    private static String clipTail(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        return "…（前面 " + (text.length() - maxChars) + " 字已省略）\n" + text.substring(text.length() - maxChars);
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private static String tailFile(File f, int maxBytes) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0, len - maxBytes);
            byte[] buf = new byte[(int) (len - start)];
            raf.seek(start);
            raf.readFully(buf);
            return new String(buf, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private Button smallButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setTextColor(Color.parseColor("#1D4ED8"));
        b.setAllCaps(false);
        b.setBackground(rounded(Color.parseColor("#E8F0FE"), dp(10)));
        return b;
    }

    private void spacer(LinearLayout parent, int w) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(w, 1));
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
