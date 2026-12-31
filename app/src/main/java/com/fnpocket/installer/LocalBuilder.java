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
            progress.onStep(0, "检查 fnOS " + m.fnosVersion + " 系统镜像");
            checkSource(c);
            progress.onStep(1, "正在下载 fnOS 系统（可断点续传）");
            dlProgress.onProgress(c.name, 0, c.size);
            pkg = Downloader.download(c, cacheDir, dlProgress);
        }

        progress.onStep(2, "校验系统镜像完整性");
        if (!Downloader.isGzip(pkg)) throw new Exception("镜像校验失败");

        progress.onStep(3, "解包并部署 fnOS 运行环境");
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
        ProotRuntime.ensure(ctx);
        writeStartScript(ctx, m, fnosDir, rootfs);

        progress.onStep(5, "启动 fnOS 后台");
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

    /** 生成仅监听 8000 的 nginx 配置：App 进程无权限绑定 80/443 */
    private static File adaptNginx(File fnosDir, File rootfs) throws Exception {
        File src = new File(rootfs, "usr/trim/nginx/conf/nginx.conf");
        File dst = new File(fnosDir, "nginx-android.conf");
        if (!src.isFile()) return dst;
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(src))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("listen ") || t.startsWith("ssl_certificate")) continue;
                if (t.startsWith("server {")) {
                    sb.append(line).append('\n').append("        listen 0.0.0.0:8000 default_server;\n");
                    continue;
                }
                sb.append(line).append('\n');
            }
        }
        try (FileWriter fw = new FileWriter(dst, false)) {
            fw.write(sb.toString());
        }
        return dst;
    }

    private static void writeStartScript(Context ctx, Manifest m, File fnosDir, File rootfs)
            throws Exception {
        File proot = ProotRuntime.ensure(ctx);
        File bin = proot.getParentFile();
        File nginxConf = adaptNginx(fnosDir, rootfs);
        String script = "#!/system/bin/sh\n"
                + "# FnPocket 用户态容器启动脚本（PRoot，免 root，不修改系统分区）\n"
                + "APP=" + ctx.getFilesDir().getAbsolutePath() + "\n"
                + "BIN=" + bin.getAbsolutePath() + "\n"
                + "ROOTFS=" + rootfs.getAbsolutePath() + "\n"
                + "CONF=" + nginxConf.getAbsolutePath() + "\n"
                + "export LD_LIBRARY_PATH=\"$BIN\"\n"
                + "export PROOT_LOADER=\"$BIN/loader\"\n"
                + "export PROOT_LOADER_32=\"$BIN/loader32\"\n"
                + "export PROOT_TMP_DIR=\"$APP/fnos/tmp\"\n"
                + "export PROOT_NO_SECCOMP=1\n"
                + "mkdir -p \"$APP/fnos/tmp\" \"$ROOTFS/proc\" \"$ROOTFS/sys\" \"$ROOTFS/dev\" \"$ROOTFS/run\" \"$ROOTFS/tmp\"\n"
                + "nohup \"$BIN/proot\" -0 -r \"$ROOTFS\" "
                + "-b /proc:/proc -b /sys:/sys -b /dev:/dev -b /sdcard:/sdcard -b /storage:/storage "
                + "-b \"$CONF\":/usr/trim/nginx/conf/nginx.conf "
                + "-w / /bin/sh -c '"
                + "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; "
                + "export HOME=/root; export TMPDIR=/tmp; "
                + "/usr/trim/bin/triminit >/dev/null 2>&1 & "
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
            return "启动失败：" + r.output;
        }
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
