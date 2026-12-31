package com.fnpocket.installer;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/** 在线组件下载 + 本地组装可启动的 fnOS 用户空间（不刷机、不写系统分区） */
final class LocalBuilder {
    interface Progress {
        void onStep(String text);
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
        if (list.isEmpty()) throw new Exception("清单中没有适用于 " + d.codename + " 的组件");

        File fnosDir = new File(ctx.getFilesDir(), "fnos");
        File cacheDir = new File(fnosDir, "cache");
        File rootfs = rootfsDir(ctx);
        cacheDir.mkdirs();
        rootfs.mkdirs();

        progress.onStep("正在按清单拉取 fnOS 组件（" + m.fnosVersion + "）...");
        List<File> downloaded = new ArrayList<>();
        for (Manifest.Component c : list) {
            dlProgress.onProgress(c.name, 0, c.size);
            File f = Downloader.download(c, cacheDir, dlProgress);
            downloaded.add(f);
        }

        progress.onStep("正在本地组装 fnOS 用户空间...");
        for (File f : downloaded) {
            if (f.getName().endsWith(".tar.gz") || f.getName().endsWith(".tgz")) {
                String cmd = "tar -xzf '" + f.getAbsolutePath() + "' -C '" + rootfs.getAbsolutePath() + "'";
                Shell.Result r = Shell.sh(cmd);
                if (!r.ok()) throw new Exception("解包 " + f.getName() + " 失败: " + r.output);
            }
        }

        progress.onStep("正在生成启动脚本...");
        writeStartScript(m, fnosDir, rootfs);
        return "构建完成。fnOS " + m.fnosVersion + " 已就绪于 " + rootfs.getAbsolutePath()
                + "，点击「启动飞牛后台」即可进入 " + m.webuiPort + " 端口。";
    }

    private static void writeStartScript(Manifest m, File fnosDir, File rootfs)
            throws Exception {
        String script = "#!/system/bin/sh\n"
                + "# FnPocket 本地启动脚本（用户空间，不写系统分区）\n"
                + "ROOTFS=" + rootfs.getAbsolutePath() + "\n"
                + "PORT=" + m.webuiPort + "\n"
                + "if [ ! -d \"$ROOTFS/bin\" ] && [ ! -d \"$ROOTFS/sbin\" ]; then\n"
                + "  echo 'rootfs 未就绪'\n"
                + "  exit 1\n"
                + "fi\n"
                + "mount --bind /proc \"$ROOTFS/proc\" 2>/dev/null\n"
                + "mount --bind /sys \"$ROOTFS/sys\" 2>/dev/null\n"
                + "mount --bind /dev \"$ROOTFS/dev\" 2>/dev/null\n"
                + "mkdir -p \"$ROOTFS/sdcard\"\n"
                + "mount --bind /sdcard \"$ROOTFS/sdcard\" 2>/dev/null\n"
                + "chroot \"$ROOTFS\" /bin/sh -c '/etc/init.d/fnos start || /usr/bin/fnos-web --port $PORT' &\n"
                + "echo 'fnOS 启动中，访问 http://<手机IP>:'$PORT\n";
        File f = new File(fnosDir, "start-fnos.sh");
        try (FileWriter fw = new FileWriter(f, false)) {
            fw.write(script);
        }
        f.setExecutable(true);
    }

    static String start(Context ctx, DeviceInfo d, Manifest m) {
        File script = startScript(ctx);
        if (!script.isFile()) return "尚未构建，请先执行一键获取并构建";
        Shell.Result r = Shell.root("sh '" + script.getAbsolutePath() + "'");
        if (!r.ok()) return "启动失败（需要 root 权限执行 chroot）: " + r.output;
        return "已发起启动。稍后在浏览器打开 http://" + d.localIp + ":" + m.webuiPort
                + "，默认账号 " + m.defaultUser + "，首次登录请改密码。";
    }

    static boolean isBuilt(Context ctx) {
        return rootfsDir(ctx).isDirectory() && startScript(ctx).isFile();
    }

    static String clean(Context ctx) {
        PackageVerifier.deleteRecursive(new File(ctx.getFilesDir(), "fnos"));
        return "已清理本地 fnOS 组件";
    }
}
