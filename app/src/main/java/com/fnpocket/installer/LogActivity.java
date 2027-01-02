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
    private boolean night = false;
    private int C_BG, C_CARD, C_STROKE, C_TEXT, C_BTN_BG, C_BTN_TEXT;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("运行日志");
        applyTheme();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        TextView refresh = smallButton("刷新");
        TextView export = smallButton("导出并分享");
        TextView clear = smallButton("清空");
        bar.addView(refresh, new LinearLayout.LayoutParams(0, WC, 1));
        spacer(bar, dp(8));
        bar.addView(export, new LinearLayout.LayoutParams(0, WC, 1.4f));
        spacer(bar, dp(8));
        bar.addView(clear, new LinearLayout.LayoutParams(0, WC, 1));
        root.addView(bar);

        scroll = new ScrollView(this);
        GradientDrawable card = new GradientDrawable();
        card.setColor(C_CARD);
        card.setCornerRadius(dp(18));
        scroll.setBackground(card);
        body = new TextView(this);
        body.setTextSize(11);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextColor(C_TEXT);
        body.setTextIsSelectable(true);
        body.setPadding(dp(12), dp(12), dp(12), dp(12));
        body.setLineSpacing(0, 1.15f);
        scroll.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MP, 0, 1);
        slp.topMargin = dp(12);
        root.addView(scroll, slp);

        setContentView(root);
        // 状态栏跟随应用主色，避免系统默认的灰色底
        {
            android.view.Window w = getWindow();
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(C_BG);
            android.view.View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            decor.setSystemUiVisibility(night
                    ? (flags & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                    : (flags | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
        }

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

    private void applyTheme() {
        night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        C_BG = Color.parseColor(night ? "#0F172A" : "#F4F7FB");
        C_CARD = Color.parseColor(night ? "#1E293B" : "#FFFFFF");
        C_STROKE = Color.parseColor(night ? "#334155" : "#E6ECF3");
        C_TEXT = Color.parseColor(night ? "#E2E8F0" : "#1F2937");
        C_BTN_BG = Color.parseColor(night ? "#1E3A8A" : "#E8F0FE");
        C_BTN_TEXT = Color.parseColor(night ? "#93C5FD" : "#1D4ED8");
    }

    private void load() {
        String log = FnLog.tail(this, 128 * 1024);
        body.setText(TextUtils.isEmpty(log) ? "暂无日志" : log);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** 把 App 日志和容器输出拼成一份完整报告，写到外部可访问目录并唤起系统分享。
     *  登录自检需要走 WebSocket 加密握手，可能耗时数秒，因此放到子线程，避免卡住主线程。 */
    private void export() {
        Toast.makeText(this, "正在生成日志（含登录自检）…", Toast.LENGTH_SHORT).show();
        new Thread(this::buildAndShare).start();
    }

    private void buildAndShare() {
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
                "usr/trim/logs/sysinfo_service.log", "usr/trim/logs/trim_app_center.log",
                "var/log/fnpocket/trim.log", "var/log/fnpocket/triminit.log", "var/log/fnpocket/volume.log",
                "var/log/fnpocket/account.log",
                "usr/trim/nginx/logs/access.log",
                "run/fnos-volume-semantics.log", "run/fnos-perm-access.log"};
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
            // 常驻但未退出的服务也可能初始化失败（例如 resmon_service 起来却没注册 appcgi），
            // 固定带上几个关键服务的末尾输出，方便定位性能条 NaN、应用中心空列表等问题
            sb.append("\n==== 关键服务日志（末尾） ====\n");
            for (String key : new String[]{"resmon_service", "trim_http_cgi", "bridge", "trim_app_center", "multiple_downloads", "dlcenter", "dockermgr", "sysinfo_service", "network_service", "usersrv"}) {
                File kf = new File(sdir, key + ".log");
                if (!kf.isFile() || kf.length() == 0) continue;
                sb.append("--- ").append(key).append(" ---\n");
                int budget = key.equals("resmon_service") || key.equals("dbus") ? 1800
                        : key.equals("trim_app_center") ? 12000
                        : key.equals("bridge") ? 60000 : 6000;
                sb.append(clipTail(tailFile(kf, budget * 2), budget));
                if (!sb.toString().endsWith("\n")) sb.append("\n");
            }
        }
        // 端口与 HTTP 探测：5666 元数据桥、5665 nginx、5432 postgres 是否在监听，能否真的应答
        sb.append("\n==== 端口与 HTTP 探测 ====\n");
        sb.append(probePort(5666)).append("\n").append(probePort(5665)).append("\n").append(probePort(5432)).append("\n");
        sb.append(probeHttp(5666)).append("\n").append(probeHttp(5665)).append("\n");
        // 登录自检：直接走 fnOS 的 WebSocket RPC 用 App 里保存的账号密码试一次登录，
        // 只记录返回码/错误码，不写密码本身；这样导出日志就能直接看到“用户名或密码错误”对应的 errno
        sb.append("\n==== 登录自检 ====\n");
        sb.append(probeLogin(Prefs.user(this), Prefs.pass(this))).append("\n");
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

        final String finalPath = path;
        final String finalText = text;
        runOnUiThread(() -> {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "FnPocket 运行日志");
            send.putExtra(Intent.EXTRA_TEXT, clipTail(finalText, 60000));
            Intent chooser = Intent.createChooser(send, "分享日志");
            try {
                startActivity(chooser);
            } catch (Exception e) {
                Toast.makeText(this, finalPath != null ? "已导出到 " + finalPath : "分享失败", Toast.LENGTH_LONG).show();
            }
        });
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

    /** 按 fnOS Web 前端相同的加密协议试一次 user.login，把“用户名或密码错误”的真实错误码写进导出日志。
     *  只记录结果/错误码，绝不写入密码或密钥。 */
    private String probeLogin(String user, String pass) {
        final String[] out = {"user.login：探测超时"};
        Thread t = new Thread(() -> {
            java.net.Socket s = null;
            String stage = "connect";
            try {
                s = new java.net.Socket();
                s.connect(new java.net.InetSocketAddress("127.0.0.1", 5666), 5000);
                s.setSoTimeout(9000);
                byte[] raw = new byte[16];
                new java.security.SecureRandom().nextBytes(raw);
                String key = android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP);
                String hs = "GET /websocket?type=main HTTP/1.1\r\nHost: 127.0.0.1:5666\r\n"
                        + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
                s.getOutputStream().write(hs.getBytes("UTF-8"));
                java.io.InputStream in = s.getInputStream();
                java.io.ByteArrayOutputStream hdr = new java.io.ByteArrayOutputStream();
                int b;
                while ((b = in.read()) != -1) {
                    hdr.write(b);
                    if (hdr.size() >= 4 && hdr.toString("UTF-8").endsWith("\r\n\r\n")) break;
                }
                String resp = hdr.toString("UTF-8");
                if (!resp.startsWith("HTTP/1.1 101")) {
                    out[0] = "user.login：WebSocket 握手失败（" + resp.split("\r\n")[0] + "）";
                    return;
                }
                stage = "getRSAPub";
                String pubResp = wsRpc(s, in, "{\"req\":\"util.crypto.getRSAPub\",\"reqid\":\"pub_diag\"}");
                String pub = jsonStr(pubResp, "pub");
                String si = jsonStr(pubResp, "si");
                if (pub.isEmpty() || si.isEmpty()) {
                    String siResp = wsRpc(s, in, "{\"req\":\"util.getSI\",\"reqid\":\"si_diag\"}");
                    if (si.isEmpty()) si = jsonStr(siResp, "si");
                }
                if (pub.isEmpty()) {
                    out[0] = "user.login：获取 RSA 公钥失败（" + pubResp + "）";
                    return;
                }
                stage = "encrypt";
                String pem = pub.replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", "");
                java.security.PublicKey pk = java.security.KeyFactory.getInstance("RSA")
                        .generatePublic(new java.security.spec.X509EncodedKeySpec(
                                android.util.Base64.decode(pem, android.util.Base64.NO_WRAP)));
                // 与前端一致：32 字节随机 AES 密钥用 RSA/PKCS1v15 加密，登录体用 AES-CBC 加密
                byte[] aesKey = new byte[32];
                new java.security.SecureRandom().nextBytes(aesKey);
                byte[] iv = new byte[16];
                new java.security.SecureRandom().nextBytes(iv);
                javax.crypto.Cipher rc = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
                rc.init(javax.crypto.Cipher.ENCRYPT_MODE, pk);
                byte[] rsa = rc.doFinal(aesKey);
                javax.crypto.Cipher ac = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
                ac.init(javax.crypto.Cipher.ENCRYPT_MODE,
                        new javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
                        new javax.crypto.spec.IvParameterSpec(iv));
                String login = "{\"req\":\"user.login\",\"reqid\":\"login_diag\",\"user\":\"" + esc(user)
                        + "\",\"password\":\"" + esc(pass)
                        + "\",\"stay\":0,\"deviceType\":\"Browser\",\"deviceName\":\"FnPocket-Diag\",\"did\":\"fnpocket\",\"ver\":2,\"si\":\""
                        + esc(si) + "\"}";
                byte[] aes = ac.doFinal(login.getBytes("UTF-8"));
                int b64 = android.util.Base64.NO_WRAP;
                String body = "{\"req\":\"encrypted\",\"iv\":\"" + android.util.Base64.encodeToString(iv, b64)
                        + "\",\"rsa\":\"" + android.util.Base64.encodeToString(rsa, b64)
                        + "\",\"aes\":\"" + android.util.Base64.encodeToString(aes, b64) + "\"}";
                stage = "encrypted.login";
                String r = wsRpc(s, in, body);
                out[0] = "user.login（账号 " + user + "，加密通道）→ " + r
                        + errLabel(r);
            } catch (Exception e) {
                String err = "user.login：自检异常（" + stage + "）" + e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : " " + e.getMessage());
                // 加密通道异常时再试一次明文 user.login，至少拿到真实 errno
                try {
                    if (s != null) s.close();
                } catch (Exception ignored) {
                }
                s = null;
                try {
                    s = new java.net.Socket();
                    s.connect(new java.net.InetSocketAddress("127.0.0.1", 5666), 3000);
                    s.setSoTimeout(9000);
                    byte[] r2 = new byte[16];
                    new java.security.SecureRandom().nextBytes(r2);
                    String hs2 = "GET /websocket?type=main HTTP/1.1\r\nHost: 127.0.0.1:5666\r\n"
                            + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                            + "Sec-WebSocket-Key: " + android.util.Base64.encodeToString(r2, android.util.Base64.NO_WRAP)
                            + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
                    s.getOutputStream().write(hs2.getBytes("UTF-8"));
                    java.io.InputStream in2 = s.getInputStream();
                    java.io.ByteArrayOutputStream h2 = new java.io.ByteArrayOutputStream();
                    int b2;
                    while ((b2 = in2.read()) != -1) {
                        h2.write(b2);
                        if (h2.size() >= 4 && h2.toString("UTF-8").endsWith("\r\n\r\n")) break;
                    }
                    if (h2.toString("UTF-8").startsWith("HTTP/1.1 101")) {
                        String si2 = jsonStr(wsRpc(s, in2, "{\"req\":\"util.getSI\",\"reqid\":\"si_p\"}"), "si");
                        String plain = "{\"req\":\"user.login\",\"reqid\":\"login_p\",\"user\":\"" + esc(user)
                                + "\",\"password\":\"" + esc(pass)
                                + "\",\"stay\":0,\"deviceType\":\"Browser\",\"deviceName\":\"FnPocket-Diag\",\"did\":\"fnpocket\",\"ver\":2"
                                + (si2.isEmpty() ? "" : ",\"si\":\"" + esc(si2) + "\"") + "}";
                        String r = wsRpc(s, in2, plain);
                        out[0] = err + "；明文通道 → " + r + errLabel(r);
                    } else {
                        out[0] = err + "；明文通道握手失败";
                    }
                } catch (Exception e2) {
                    out[0] = err + "；明文通道异常 " + e2.getClass().getSimpleName();
                }
            } finally {
                if (s != null) try { s.close(); } catch (Exception ignored) {
                }
            }
        });
        t.start();
        try {
            t.join(25000);
        } catch (Exception ignored) {
        }
        return out[0];
    }

    private static String errLabel(String r) {
        if (r == null) return "";
        if (r.contains("131072")) return " [E_USER_PASSWD_ERROR：用户名或密码错误]";
        if (r.contains("131073")) return " [E_USER_NOT_EXISTS：账号不存在]";
        if (r.contains("4096")) return " [E_SYSTEM_INTERNAL_ERROR：系统内部错误，多与 2FA 服务未就绪有关]";
        if (r.contains("\"result\":\"succ\"")) return " [登录成功]";
        return "";
    }

    private static String jsonStr(String s, String key) {
        if (s == null) return "";
        String tag = "\"" + key + "\":\"";
        int i = s.indexOf(tag);
        if (i < 0) return "";
        int j = i + tag.length();
        StringBuilder sb = new StringBuilder();
        while (j < s.length()) {
            char c = s.charAt(j++);
            if (c == '"') break;
            if (c == '\\' && j < s.length()) {
                char e = s.charAt(j++);
                if (e == 'n') sb.append('\n');
                else if (e == 'r') sb.append('\r');
                else if (e == 't') sb.append('\t');
                else sb.append(e);
            } else sb.append(c);
        }
        return sb.toString();
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "").replace("\r", "");
    }

    /** 发送一帧掩码文本 WebSocket 消息，读取一条文本响应（最多 5 秒） */
    private static String wsRpc(java.net.Socket s, java.io.InputStream in, String json) throws Exception {
        byte[] data = json.getBytes("UTF-8");
        byte[] mask = new byte[4];
        new java.security.SecureRandom().nextBytes(mask);
        java.io.OutputStream os = s.getOutputStream();
        int n = data.length;
        if (n < 126) { os.write(0x81); os.write(0x80 | n); }
        else if (n < 65536) { os.write(0x81); os.write(0x80 | 126); os.write((n >> 8) & 0xff); os.write(n & 0xff); }
        else { os.write(0x81); os.write(0x80 | 127); for (int i = 7; i >= 0; i--) os.write((n >> (8 * i)) & 0xff); }
        os.write(mask);
        for (int i = 0; i < n; i++) os.write(data[i] ^ mask[i & 3]);
        os.flush();
        long deadline = System.currentTimeMillis() + 9000;
        while (System.currentTimeMillis() < deadline) {
            int h1 = in.read();
            int h2 = in.read();
            if (h1 < 0 || h2 < 0) break;
            int len = h2 & 0x7f;
            if (len == 126) len = ((in.read() & 0xff) << 8) | (in.read() & 0xff);
            else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | (in.read() & 0xff); }
            byte[] payload = new byte[len];
            int off = 0;
            while (off < len) {
                int rd = in.read(payload, off, len - off);
                if (rd < 0) break;
                off += rd;
            }
            String text = new String(payload, 0, off, "UTF-8");
            if (text.contains("\"reqid\"")) return text.length() > 1200 ? text.substring(0, 1200) : text;
        }
        return "未收到响应";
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

    private TextView smallButton(String label) {
        TextView b = new TextView(this);
        b.setClickable(true);
        b.setGravity(Gravity.CENTER);
        b.setText(label);
        b.setTextSize(14);
        b.setTextColor(C_TEXT);
        b.setTypeface(Typeface.DEFAULT);
        b.setAllCaps(false);
        b.setPadding(dp(8), dp(12), dp(8), dp(12));
        b.setBackground(rounded(C_CARD, dp(18)));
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
