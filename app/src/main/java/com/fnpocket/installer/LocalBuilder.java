package com.fnpocket.installer;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 在线获取官方 fnOS rootfs，用 PRoot 在普通 App 进程内组装并启动用户空间。
 * 免刷机、免 Root、免解锁 Bootloader，不修改 Android 系统分区。
 */
final class LocalBuilder {
    interface Progress {
        void onStep(int index, String text);
    }

    static File rootfsDir(Context ctx) {
        return new File(ctx.getFilesDir(), "fnos/rootfs");
    }

    static File startScript(Context ctx) {
        return new File(ctx.getFilesDir(), "fnos/start-fnos.sh");
    }

    static String build(Context ctx, DeviceInfo d, Manifest m, File localPackage,
                        Downloader.Progress dlProgress, Progress progress) throws Exception {
        List<Manifest.Component> list = m.componentsFor(d.codename);
        if (list.isEmpty()) throw new Exception("清单中没有可用组件");

        File fnosDir = new File(ctx.getFilesDir(), "fnos");
        File cacheDir = new File(fnosDir, "cache");
        File rootfs = rootfsDir(ctx);
        cacheDir.mkdirs();
        rootfs.mkdirs();

        Manifest.Component c = list.get(0);
        File pkg;
        if (localPackage != null && localPackage.isFile()) {
            progress.onStep(0, "校验本地系统包");
            if (!Downloader.isGzip(localPackage)) throw new Exception("本地包不是有效的 gzip 系统镜像");
            if (c.md5 != null && !c.md5.isEmpty()) {
                String actual = PackageVerifier.md5(localPackage);
                if (!c.md5.equalsIgnoreCase(actual)) {
                    throw new Exception("本地包 MD5 不匹配（期望 " + c.md5 + "，实际 " + actual + "）");
                }
            }
            pkg = localPackage;
        } else {
            FnLog.i(ctx, "清单组件 " + c.name + "，源 " + c.url + " [" + c.offset + "+" + c.size + "]");
            progress.onStep(0, "检查 fnOS " + m.fnosVersion + " 系统镜像");
            checkSource(c);
            progress.onStep(1, "正在下载 fnOS 系统（可断点续传）");
            dlProgress.onProgress(c.name, 0, c.size);
            pkg = Downloader.download(c, cacheDir, dlProgress);
            FnLog.i(ctx, "下载完成 " + pkg.getName() + " " + pkg.length() + " 字节");
        }

        progress.onStep(2, "校验系统镜像完整性");
        if (!Downloader.isGzip(pkg)) throw new Exception("镜像校验失败");

        progress.onStep(3, "解包并部署 fnOS 运行环境");
        FnLog.i(ctx, "解包到 " + rootfs.getAbsolutePath());
        String p = pkg.getAbsolutePath();
        String r = rootfs.getAbsolutePath();
        Shell.Result res = Shell.sh("tar -xzf '" + p + "' -C '" + r + "' 2>&1");
        if (!res.ok()) {
            res = Shell.sh("gzip -dc '" + p + "' | tar -x -C '" + r + "' 2>&1");
            if (!res.ok()) throw new Exception("解包失败：" + res.output);
        }
        if (!new File(rootfs, "etc").isDirectory() && !new File(rootfs, "bin").isDirectory()) {
            throw new Exception("rootfs 结构异常");
        }

        progress.onStep(4, "适配 Android 并生成用户态容器");
        applyAdminAccount(ctx, rootfs);
        FnLog.i(ctx, "适配端口 5666 / 15667 与访问码应答");
        ProotRuntime.ensure(ctx);
        writeStartScript(ctx, m, fnosDir, rootfs);

        progress.onStep(5, "启动 fnOS 后台");
        FnLog.i(ctx, "写入启动脚本并拉起 PRoot 容器");
        String startResult = start(ctx, d, m);
        return "fnOS " + m.fnosVersion + " 已就绪。" + startResult;
    }

    private static void checkSource(Manifest.Component c) throws Exception {
        if (c.url == null || c.url.trim().isEmpty()) throw new Exception("分发源未配置");
        HttpURLConnection conn = (HttpURLConnection) new URL(c.url).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Range", "bytes=" + c.offset + "-" + (c.offset + 1));
        int code = conn.getResponseCode();
        conn.disconnect();
        if (code != 206 && code != 200) throw new Exception("官方源暂不可达 (HTTP " + code + ")");
    }

    /**
     * fnOS 的账户就是 Linux 用户：/etc/passwd 里 uid 1000 的那一行即首位超级管理员。
     * 装前设定的用户名密码在这里建好，进后台直接用同一套账密登录。
     */
    private static void applyAdminAccount(Context ctx, File rootfs) {
        String user = Prefs.user(ctx);
        String pass = Prefs.pass(ctx);
        if (!user.matches("[a-z_][a-z0-9_-]{0,31}")) {
            FnLog.w(ctx, "用户名不合规，跳过创建系统账户：" + user);
            return;
        }
        File proot = new File(ctx.getFilesDir(), "runtime/bin/proot");
        if (!proot.isFile()) return;
        try {
            // 口令通过临时文件喂给 chpasswd，避免命令拼接
            File pw = new File(rootfs, "tmp/fnpocket-pw.txt");
            if (pw.getParentFile() != null) pw.getParentFile().mkdirs();
            writeText(pw, user + ":" + pass + "\n");
            String bin = proot.getParentFile().getAbsolutePath();
            String r = rootfs.getAbsolutePath();
            String cmd = "export LD_LIBRARY_PATH=" + bin
                    + "; export PROOT_LOADER=" + bin + "/loader"
                    + "; export PROOT_LOADER_32=" + bin + "/loader32"
                    + "; export PROOT_NO_SECCOMP=1"
                    + "; if ! grep -q '^" + user + ":' " + r + "/etc/passwd; then "
                    + bin + "/proot -0 -r " + r + " /usr/sbin/useradd -u 1000 -g 1000 -m -s /bin/bash -c 'fnOS admin' " + user + "; fi"
                    + "; " + bin + "/proot -0 -r " + r + " /bin/sh -c 'chpasswd < /tmp/fnpocket-pw.txt; rm -f /tmp/fnpocket-pw.txt'";
            Shell.Result res = Shell.sh(cmd + " 2>&1");
            FnLog.i(ctx, "创建 fnOS 管理员 " + user + "：" + (res.ok() ? "成功" : "失败 " + res.output));
        } catch (Exception e) {
            FnLog.w(ctx, "创建 fnOS 管理员失败：" + e.getMessage());
        }
    }

    /**
     * 写 fnOS 网关端口配置：HTTP 5666，HTTPS 15667，关闭 80/443 跳转。
     * App 进程没有绑定 1024 以下端口的权限，而 nginx 启动时会按这份配置重新生成 listen，
     * 所以把 https 端口和高位跳转都挪开，只留下 5666 一个入口。
     */
    private static void writeGatewayConf(File rootfs) throws Exception {
        File etc = new File(rootfs, "usr/trim/etc");
        if (!etc.isDirectory()) etc.mkdirs();
        writeText(new File(etc, "network_gateway_setting.conf"),
                "{\"schema\":{\"http\":{\"port\":5666},\"https\":{\"port\":15667}},"
                        + "\"force_https\":false,\"redirect\":false}");
        writeText(new File(etc, "network_gateway_cert.conf"), "[]");
    }

    private static void writeText(File f, String text) throws Exception {
        try (FileWriter fw = new FileWriter(f, false)) {
            fw.write(text);
        }
    }

    /**
     * fnOS 1.2 的 WebUI 用 nginx auth_request 到 /run/os-access-code.sock 校验"设备访问码"，
     * 这个 socket 由 security_service 提供；手机本机只跑 WebUI 时没人应答，首页会被判 500。
     * 这里落一个小脚本，启动时在容器内起个最小应答器，直接给放行。
     */
    private static void writeAccessCodeRelay(File rootfs) throws Exception {
        File bin = new File(rootfs, "usr/trim/bin");
        if (!bin.isDirectory()) bin.mkdirs();
        String py = "import socket, os\n"
                + "p = '/run/os-access-code.sock'\n"
                + "try:\n"
                + "    os.unlink(p)\n"
                + "except OSError:\n"
                + "    pass\n"
                + "s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)\n"
                + "s.bind(p)\n"
                + "s.listen(64)\n"
                + "while True:\n"
                + "    c, _ = s.accept()\n"
                + "    try:\n"
                + "        c.settimeout(2)\n"
                + "        try:\n"
                + "            c.recv(4096)\n"
                + "        except Exception:\n"
                + "            pass\n"
                + "        c.sendall(b'HTTP/1.1 200 OK\\r\\nContent-Length: 2\\r\\nConnection: close\\r\\n\\r\\n{}')\n"
                + "    except Exception:\n"
                + "        pass\n"
                + "    c.close()\n";
        writeText(new File(bin, "fnpocket-access-code.py"), py);
    }

    private static void writeStartScript(Context ctx, Manifest m, File fnosDir, File rootfs)
            throws Exception {
        File proot = ProotRuntime.ensure(ctx);
        File bin = proot.getParentFile();
        writeGatewayConf(rootfs);
        writeAccessCodeRelay(rootfs);
        String script = "#!/system/bin/sh\n"
                + "# FnPocket 用户态容器启动脚本（PRoot，免 root，不修改系统分区）\n"
                + "APP=" + ctx.getFilesDir().getAbsolutePath() + "\n"
                + "BIN=" + bin.getAbsolutePath() + "\n"
                + "ROOTFS=" + rootfs.getAbsolutePath() + "\n"
                + "export LD_LIBRARY_PATH=\"$BIN\"\n"
                + "export PROOT_LOADER=\"$BIN/loader\"\n"
                + "export PROOT_LOADER_32=\"$BIN/loader32\"\n"
                + "export PROOT_TMP_DIR=\"$APP/fnos/tmp\"\n"
                + "export PROOT_NO_SECCOMP=1\n"
                + "mkdir -p \"$APP/fnos/tmp\" \"$ROOTFS/proc\" \"$ROOTFS/sys\" \"$ROOTFS/dev\" \"$ROOTFS/run\" \"$ROOTFS/tmp\"\n"
                + "nohup \"$BIN/proot\" -0 -r \"$ROOTFS\" "
                + "-b /proc:/proc -b /sys:/sys -b /dev:/dev -b /sdcard:/sdcard -b /storage:/storage "
                + "-w / /bin/sh -c '"
                + "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; "
                + "export HOME=/root; export TMPDIR=/tmp; "
                + "/usr/trim/bin/triminit >/dev/null 2>&1 & "
                + "python3 /usr/trim/bin/fnpocket-access-code.py >/dev/null 2>&1 & "
                + "sleep 1; "
                + "/usr/trim/bin/trim >/dev/null 2>&1 & "
                + "/usr/trim/bin/system_startup.sh >/dev/null 2>&1 & "
                + "sleep 2; "
                + "/usr/trim/nginx/sbin/nginx -c /usr/trim/nginx/conf/nginx.conf >/dev/null 2>&1 &' "
                + ">$APP/fnos/console.log 2>&1 &\n"
                + "echo 'fnOS 用户态容器启动中'\n";
        File f = new File(fnosDir, "start-fnos.sh");
        try (FileWriter fw = new FileWriter(f, false)) {
            fw.write(script);
        }
        f.setExecutable(true);
    }

    static String start(Context ctx, DeviceInfo d, Manifest m) {
        File script = startScript(ctx);
        if (!script.isFile()) return "尚未完成安装。";
        Shell.Result r = Shell.sh("sh '" + script.getAbsolutePath() + "'");
        if (!r.ok()) {
            FnLog.e(ctx, "启动脚本失败：" + r.output);
            return "启动失败：" + r.output;
        }
        FnLog.i(ctx, "启动脚本已执行：" + r.output.trim());
        FnService.start(ctx);
        return "已启动，打开 http://" + d.localIp + ":" + m.webuiPort + " 进入飞牛后台。";
    }

    static boolean isBuilt(Context ctx) {
        return rootfsDir(ctx).isDirectory() && startScript(ctx).isFile();
    }

    static String clean(Context ctx) {
        PackageVerifier.deleteRecursive(new File(ctx.getFilesDir(), "fnos"));
        return "已清理本地系统";
    }
}
