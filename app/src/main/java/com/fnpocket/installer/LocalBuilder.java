package com.fnpocket.installer;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/** 在线获取官方 fnOS rootfs 并在本地组装、启动（免刷机、免写系统分区） */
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

    static String build(Context ctx, DeviceInfo d, Manifest m, Downloader.Progress dlProgress,
                        Progress progress) throws Exception {
        List<Manifest.Component> list = m.componentsFor(d.codename);
        if (list.isEmpty()) throw new Exception("清单中没有可用组件");

        File fnosDir = new File(ctx.getFilesDir(), "fnos");
        File cacheDir = new File(fnosDir, "cache");
        File rootfs = rootfsDir(ctx);
        cacheDir.mkdirs();
        rootfs.mkdirs();

        progress.onStep(0, "检查 fnOS " + m.fnosVersion + " 系统镜像");
        checkSource(list.get(0));

        progress.onStep(1, "正在下载 fnOS 系统（可断点续传）");
        List<File> downloaded = new ArrayList<>();
        for (Manifest.Component c : list) {
            dlProgress.onProgress(c.name, 0, c.size);
            File f = Downloader.download(c, cacheDir, dlProgress);
            downloaded.add(f);
        }

        progress.onStep(2, "校验系统镜像完整性");
        for (File f : downloaded) {
            if (!Downloader.isGzip(f)) throw new Exception("镜像校验失败");
        }

        progress.onStep(3, "解包并部署 fnOS 运行环境");
        for (File f : downloaded) {
            String p = f.getAbsolutePath();
            String r = rootfs.getAbsolutePath();
            Shell.Result res = Shell.sh("tar -xzf '" + p + "' -C '" + r + "' 2>&1");
            if (!res.ok()) {
                res = Shell.sh("gzip -dc '" + p + "' | tar -x -C '" + r + "' 2>&1");
                if (!res.ok()) throw new Exception("解包失败：" + res.output);
            }
        }
        if (!new File(rootfs, "etc").isDirectory() && !new File(rootfs, "bin").isDirectory()) {
            throw new Exception("rootfs 结构异常");
        }

        progress.onStep(4, "适配 Android 并生成容器");
        writeStartScript(m, fnosDir, rootfs);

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

    private static void writeStartScript(Manifest m, File fnosDir, File rootfs)
            throws Exception {
        String script = "#!/system/bin/sh\n"
                + "# FnPocket 容器启动脚本（用户空间，不修改系统分区）\n"
                + "ROOTFS=" + rootfs.getAbsolutePath() + "\n"
                + "PORT=" + m.webuiPort + "\n"
                + "mkdir -p \"$ROOTFS/proc\" \"$ROOTFS/sys\" \"$ROOTFS/dev\" \"$ROOTFS/dev/pts\" \"$ROOTFS/sdcard\"\n"
                + "mount --bind /proc \"$ROOTFS/proc\" 2>/dev/null\n"
                + "mount --bind /sys \"$ROOTFS/sys\" 2>/dev/null\n"
                + "mount --bind /dev \"$ROOTFS/dev\" 2>/dev/null\n"
                + "mount --bind /dev/pts \"$ROOTFS/dev/pts\" 2>/dev/null\n"
                + "mount --bind /sdcard \"$ROOTFS/sdcard\" 2>/dev/null\n"
                + "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n"
                + "export HOME=/root\n"
                + "export TMPDIR=/tmp\n"
                + "chroot \"$ROOTFS\" /bin/sh -c '"
                + "/usr/trim/bin/triminit >/dev/null 2>&1; "
                + "/usr/trim/bin/system_startup.sh >/dev/null 2>&1; "
                + "mkdir -p /run; /usr/trim/nginx/sbin/nginx >/dev/null 2>&1' &\n"
                + "echo 'fnOS 启动中'\n";
        File f = new File(fnosDir, "start-fnos.sh");
        try (FileWriter fw = new FileWriter(f, false)) {
            fw.write(script);
        }
        f.setExecutable(true);
    }

    static String start(Context ctx, DeviceInfo d, Manifest m) {
        File script = startScript(ctx);
        if (!script.isFile()) return "尚未完成安装。";
        Shell.Result r = Shell.root("sh '" + script.getAbsolutePath() + "'");
        if (!r.ok()) {
            return "系统已部署，启动需要授权运行环境（Shizuku 或 Root）。授权后点「启动飞牛后台」。";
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
