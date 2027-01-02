package com.fnpocket.installer;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;

import java.io.File;
import java.io.IOException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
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
            // 下载前先找现成的包：手机 Download/FnPocket（公共，重装/清缓存后仍在）与 App 私有缓存
            File dlDir = packageDir(ctx);
            File legacyDir = cacheDir;
            File found = Downloader.findExisting(c, dlDir);
            if (found == null && legacyDir != null && !legacyDir.equals(dlDir)) {
                found = Downloader.findExisting(c, legacyDir);
            }
            if (found != null) {
                FnLog.i(ctx, "复用已下载的系统包：" + found.getAbsolutePath());
                progress.onStep(1, "发现已下载的 fnOS 系统包，直接复用（无需重新下载）");
                dlProgress.onProgress(c.name, found.length(), found.length());
                pkg = found;
            } else {
                checkSource(c);
                progress.onStep(1, "正在下载 fnOS 系统（可断点续传）");
                dlProgress.onProgress(c.name, 0, c.size);
                pkg = Downloader.download(c, dlDir, dlProgress);
                FnLog.i(ctx, "下载完成 " + pkg.getAbsolutePath() + " " + pkg.length() + " 字节");
            }
            FnLog.i(ctx, "系统包位置：" + pkg.getAbsolutePath());
        }

        progress.onStep(2, "校验系统镜像完整性");
        if (!Downloader.isGzip(pkg)) throw new Exception("镜像校验失败");

        progress.onStep(3, "解包并部署 fnOS 运行环境");
        FnLog.i(ctx, "解包到 " + rootfs.getAbsolutePath());
        // 首次解包（或旧版本 toybox tar 半途失败留下残骸）时先清空 rootfs，避免残留只读目录/半截文件；
        // 已成功解包过的 rootfs 保留，重装时直接覆盖部署，不丢已有数据。
        File rootMark = new File(rootfs, ".fnpocket-rootfs-ok");
        if (!rootMark.isFile()) {
            cleanTree(ctx, rootfs);
            rootfs.mkdirs();
        }
        // 用自带的 Java tar 解析器：Android 的 toybox tar 会拒绝包内绝对路径符号链接与硬链接，真机解包必失败
        try {
            TarExtractor.extract(pkg, rootfs, bytes -> progress.onStep(3,
                    String.format(java.util.Locale.US, "正在解包系统文件 · 已写入 %.1f GiB",
                            bytes / 1073741824.0)));
            writeText(rootMark, "ok");
        } catch (Exception e) {
            FnLog.w(ctx, "解包失败：" + e.getMessage());
            throw new Exception("解包失败：" + e.getMessage());
        }
        if (!new File(rootfs, "etc").isDirectory() && !new File(rootfs, "bin").isDirectory()) {
            throw new Exception("rootfs 结构异常");
        }

        progress.onStep(4, "适配 Android 并生成用户态容器");
        FnLog.i(ctx, "部署兼容层 / 服务守护 / 网络与显示适配");
        ProotRuntime.ensure(ctx);
        deployRuntime(ctx, rootfs);
        FnLog.i(ctx, "适配端口 5666 / 15667 与访问码应答");
        writeStartScript(ctx, m, fnosDir, rootfs);

        progress.onStep(5, "启动 fnOS 后台");
        FnLog.i(ctx, "写入启动脚本并拉起 PRoot 容器");
        String startResult = start(ctx, d, m);
        return "fnOS " + m.fnosVersion + " 已就绪。" + startResult;
    }

    /** 查找已下载且大小吻合的系统包（公共 Download/FnPocket 优先，其次旧版 v0.4.x 的私有缓存） */
    static File findDownloadedPackage(Context ctx, Manifest.Component c) {
        File[] dirs = {packageDir(ctx), new File(ctx.getFilesDir(), "fnos/cache")};
        for (File dir : dirs) {
            if (dir == null || !dir.isDirectory()) continue;
            File f = new File(dir, c.id + ".bin");
            if (f.isFile() && f.length() > 0 && (c.size <= 0 || f.length() == c.size)) return f;
        }
        return null;
    }

    /** 上次解包没跑完（没有 .fnpocket-rootfs-ok 标记）的 rootfs 是残骸：既不能启动也会被重装清掉，直接删掉释放空间。返回释放的字节数 */
    static long cleanStaleRootfs(Context ctx) {
        File rootfs = rootfsDir(ctx);
        if (!rootfs.isDirectory()) return 0;
        if (new File(rootfs, ".fnpocket-rootfs-ok").isFile()) return 0;
        long bytes = dirSize(rootfs);
        cleanTree(ctx, rootfs);
        rootfs.mkdirs();
        return bytes;
    }

    private static long dirSize(File dir) {
        final long[] total = {0};
        try {
            java.nio.file.Files.walkFileTree(dir.toPath(), new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(java.nio.file.Path file,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) total[0] += attrs.size();
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path file, java.io.IOException exc) {
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception ignored) {
        }
        return total[0];
    }

    /** 递归删除目录（不跟随符号链接，避免 rootfs 里的绝对链接把删除带出目录外） */
    private static void cleanTree(Context ctx, File dir) {
        try {
            java.nio.file.Path root = dir.toPath();
            if (!java.nio.file.Files.exists(root)) return;
            java.nio.file.Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(java.nio.file.Path file,
                        java.nio.file.attribute.BasicFileAttributes attrs) throws java.io.IOException {
                    java.nio.file.Files.deleteIfExists(file);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path d, java.io.IOException e)
                        throws java.io.IOException {
                    java.nio.file.Files.deleteIfExists(d);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (Exception e) {
            FnLog.w(ctx, "清理旧 rootfs 失败：" + e.getMessage());
        }
    }

    /**
     * 系统包下载目录：优先手机公共「Download/FnPocket」——用户在文件管理器里能看到、
     * 卸载重装或清缓存后仍在，重装直接复用；没有存储权限时回退 App 私有 cache。
     */
    static File packageDir(Context ctx) {
        try {
            File pub = new File(android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS), "FnPocket");
            if (pub.isDirectory() || pub.mkdirs()) {
                File probe = new File(pub, ".write-test");
                if (probe.exists() || probe.createNewFile()) {
                    probe.delete();
                    return pub;
                }
            }
        } catch (Exception e) {
            FnLog.w(ctx, "公共 Download 目录不可写，回退私有缓存：" + e.getMessage());
        }
        File priv = new File(ctx.getFilesDir(), "fnos/cache");
        priv.mkdirs();
        return priv;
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
     * PRoot 下 glibc 程序的 statx/access 会被误判 ENOENT（postgres 因此起不来），
     * 网关、数据库、网络服务、系统 D-Bus 这些小部件随 APK 一起下发到 rootfs：
     * libfnpocket-compat.so 兼容层、fnpocket-init.sh 服务守护、fake_nm.py 假 NetworkManager、
     * pydbus（假 NM 用的 python3-dbus）。
     * 存储空间：perm_access/volume_semantics 兼容层（trimfs 权限与回收站语义）、
     * volumes.json 卷声明、fnos_bridge 存储元数据桥（nginx 让出 5666 后对外服务）。
     */
    private static void deployRuntime(Context ctx, File rootfs) throws Exception {
        // 卷声明：名称/挂载点/固定 UUID + 用户在安装前选定的容量上限（默认 8 GB）。
        // 已存在时保留原文件，避免覆盖用户在设置里改过的容量。
        File container = new File(rootfs, "usr/local/lib/fnos-container");
        if (!container.isDirectory()) container.mkdirs();
        File volumes = new File(container, "volumes.json");
        if (!volumes.isFile()) {
            writeText(volumes,
                    "[{\"name\":\"存储空间1\",\"mount\":\"/vol1\","
                            + "\"uuid\":\"0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0\","
                            + "\"quotaGb\":" + Prefs.storeGb(ctx) + "}]");
        } else {
            // 始终归一化卷 UUID 为 PostgreSQL 登记的标准 UUID，避免历史实验的 trim_ 前缀
            // 让 fnos_bridge 的 VolumeView.from_dict 校验失败、整张合成卷表被丢弃。
            String vtxt = readAll(volumes);
            int qg = Prefs.storeGb(ctx);
            int qi = vtxt.indexOf("\"quotaGb\"");
            if (qi >= 0) {
                int c = vtxt.indexOf(':', qi + 9);
                if (c >= 0) {
                    int e = c + 1;
                    while (e < vtxt.length() && Character.isWhitespace(vtxt.charAt(e))) e++;
                    int st = e;
                    while (e < vtxt.length() && Character.isDigit(vtxt.charAt(e))) e++;
                    if (e > st) {
                        try { qg = Integer.parseInt(vtxt.substring(st, e)); } catch (Exception ignored) {}
                    }
                }
            }
            writeText(volumes,
                    "[{\"name\":\"存储空间1\",\"mount\":\"/vol1\","
                            + "\"uuid\":\"0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0\","
                            + "\"quotaGb\":" + qg + "}]");
        }

        // 安装阶段就预置默认存储空间 1 的卷目录（rootfs 私有目录，占用手机内部存储空间），
        // 首次启动时 fnpocket-init.sh 自动补属主/权限并向 fnOS 库登记卷，用户进入系统即可直接使用。
        File volRoot = new File(rootfs, "vol1/1000");
        File trash = new File(volRoot, ".@#local/trash");
        if (!trash.isDirectory() && !trash.mkdirs()) throw new Exception("无法创建存储空间 1 目录");
        // 手机存储挂载点：启动时把手机的 /sdcard（相册、下载、文档）bind 到这里，
        // 飞牛文件管理里“我的文件/手机存储”即手机真实存储。
        File phoneDir = new File(volRoot, "手机存储");
        if (!phoneDir.isDirectory()) phoneDir.mkdirs();

        applyRuntime(ctx, rootfs);
        writeText(new File(rootfs, RUNTIME_MARK), String.valueOf(BuildConfig.VERSION_CODE));
    }

    /** 运行时资源的版本标记：记录已经部署进 rootfs 的兼容层/守护脚本属于哪个安装包版本 */
    private static final String RUNTIME_MARK = ".fnpocket-runtime-ver";

    /**
     * 覆盖安装新版本 APK 时 rootfs 会被保留，但里面的兼容层、守护脚本、元数据桥还是旧版本的，
     * 导致新版本改的 C 兼容层根本没生效（v0.5.6 装上后 postgres 仍报 shmget ENOSYS 就是这个原因）。
     * 每次启动容器前对照版本标记，不一致就把这些随 APK 下发的小部件重新铺一遍。
     */
    static void syncRuntime(Context ctx, File rootfs) {
        try {
            if (!rootfs.isDirectory()) return;
            File mark = new File(rootfs, RUNTIME_MARK);
            String want = String.valueOf(BuildConfig.VERSION_CODE);
            String have = null;
            if (mark.isFile()) {
                try (java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(mark), "UTF-8"))) {
                    have = br.readLine();
                } catch (Exception ignored) {
                }
            }
            if (have != null && want.equals(have.trim())) return;
            applyRuntime(ctx, rootfs);
            writeText(mark, want);
            FnLog.i(ctx, "已把容器运行时资源同步到当前版本（兼容层 / 服务守护 / 元数据桥）");
        } catch (Exception e) {
            FnLog.w(ctx, "同步运行时资源失败：" + e.getMessage());
        }
    }

    static void syncRuntime(Context ctx) {
        syncRuntime(ctx, rootfsDir(ctx));
    }

    /** 把随 APK 下发、需要放进 rootfs 的文件铺好（幂等，可反复执行） */
    private static void applyRuntime(Context ctx, File rootfs) throws Exception {
        File lib = new File(rootfs, "usr/lib");
        if (!lib.isDirectory() && !lib.mkdirs()) throw new Exception("rootfs 缺少 usr/lib");
        copyAsset(ctx, "fnpocket/libfnpocket-compat.so", new File(lib, "libfnpocket-compat.so"));
        copyAsset(ctx, "fnpocket/perm_access.so", new File(lib, "perm_access.so"));
        copyAsset(ctx, "fnpocket/volume_semantics.so", new File(lib, "volume_semantics.so"));

        // 应用中心云端安装：给 libtrimrpc 的 GetStorageStateCommand::HandleResponse 补上
        // /vol1 合成卷的健康状态，避免 trim_app_center 判定 20001（存储空间不可用）。
        File trimLib = new File(rootfs, "usr/trim/lib");
        if (trimLib.isDirectory()) {
            // 还原 libtrimrpc 三个 SONAME 为官方原版（此前补丁会导致 sysinfo_service free(): invalid size）
            copyAsset(ctx, "fnpocket/libtrimrpc-patched.so", new File(trimLib, "libtrimrpc.so.0.1.3"));
            copyAsset(ctx, "fnpocket/libtrimrpc-orig-012.so", new File(trimLib, "libtrimrpc.so.0.1.2"));
            copyAsset(ctx, "fnpocket/libtrimrpc-orig-014.so", new File(trimLib, "libtrimrpc.so.0.1.4"));
        }

        // 官方核心二进制自检还原：容器内 /usr/trim/bin 可能被历史实验补丁改写并残留，
        // 用已缓存的官方 rootfs 包按单文件还原，避免 502 / 启动崩溃。
        File pkg = findRootfsPackage(ctx);
        if (pkg != null) {
            restoreOfficial(ctx, rootfs, pkg, "usr/trim/bin/trim_app_center", 105555792L,
                    "964df20972cd505cd466a87a003bb410e24724af0cd6ae378ded1a418fd69153");
            restoreOfficial(ctx, rootfs, pkg, "usr/trim/bin/sysinfo_service", 1119016L,
                    "a38118cd6bcae74552a7c5e0376ba36ece6bfe83b30dbdcd9c68033fad64b66c");
        }

        // 元数据桥（Python 包，放 usr/local/lib/fnpocket/fnos_bridge）
        File bridge = new File(rootfs, "usr/local/lib/fnpocket/fnos_bridge");
        if (!bridge.isDirectory() && !bridge.mkdirs()) throw new Exception("无法创建 fnos_bridge 目录");
        for (String f : ctx.getAssets().list("fnpocket/fnos_bridge")) {
            copyAsset(ctx, "fnpocket/fnos_bridge/" + f, new File(bridge, f));
        }

        File sbin = new File(rootfs, "usr/local/sbin");
        if (!sbin.isDirectory()) sbin.mkdirs();
        copyAsset(ctx, "fnpocket/fake_nm.py", new File(sbin, "fake_nm.py"));
        File init = new File(sbin, "fnpocket-init.sh");
        copyAsset(ctx, "fnpocket/fnpocket-init.sh", init);
        init.setExecutable(true, false);

        // pydbus 体积较大，只在缺失时解压一次
        if (!new File(rootfs, "usr/lib/python3/dist-packages/dbus").isDirectory()) {
            File tmpTar = new File(rootfs, "tmp/fnpocket-pydbus.tar");
            copyAsset(ctx, "fnpocket/pydbus.tar", tmpTar);
            String r = rootfs.getAbsolutePath();
            Shell.Result res = Shell.sh("tar -xf '" + tmpTar.getAbsolutePath() + "' -C '" + r + "' 2>&1");
            tmpTar.delete();
            if (!res.ok()) throw new Exception("部署 python3-dbus 失败：" + res.output);
        }

        File runPg = new File(rootfs, "run/postgresql");
        if (!runPg.isDirectory()) runPg.mkdirs();
        String r = rootfs.getAbsolutePath();
        // postgres 以 105:116 运行，需要独占 SSL 私钥；真机上无法改属主，交给 PRoot 假身份映射
        Shell.sh("chmod 600 '" + r + "/etc/ssl/private/ssl-cert-snakeoil.key' 2>/dev/null; "
                + "chown -R 105:116 '" + r + "/var/lib/postgresql' '" + runPg.getAbsolutePath() + "' 2>/dev/null; "
                + "chown 105:116 '" + r + "/etc/ssl/private/ssl-cert-snakeoil.key' 2>/dev/null; true");
    }

    /** 找已下载的官方 rootfs 压缩包（公共 Download/FnPocket 优先，其次私有缓存） */
    private static File findRootfsPackage(Context ctx) {
        File[] dirs = {packageDir(ctx), new File(ctx.getFilesDir(), "fnos/cache")};
        for (File d : dirs) {
            if (d == null || !d.isDirectory()) continue;
            File[] fs = d.listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                if (f.isFile() && f.getName().endsWith(".bin") && f.length() > 100000000L) return f;
            }
        }
        return null;
    }

    private static String sha256(File f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            try (InputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 校验官方二进制，损坏/被补丁时从缓存的官方 rootfs 包单文件还原 */
    private static void restoreOfficial(Context ctx, File rootfs, File pkg, String entry,
                                        long officialSize, String officialSha256) {
        File out = new File(rootfs, entry);
        if (out.isFile() && out.length() == officialSize && officialSha256.equals(sha256(out))) return;
        File tmp = new File(out.getAbsolutePath() + ".restore");
        String cmd = "tar -xzOf '" + pkg.getAbsolutePath() + "' './" + entry + "' > '" + tmp.getAbsolutePath() + "'";
        Shell.Result r = Shell.sh(cmd);
        if (!r.ok() || !tmp.isFile() || tmp.length() != officialSize
                || !officialSha256.equals(sha256(tmp))) {
            FnLog.w(ctx, "还原官方二进制失败：" + entry + " " + r.output);
            tmp.delete();
            return;
        }
        tmp.renameTo(out);
        out.setReadable(true, false);
        out.setExecutable(true, false);
        FnLog.i(ctx, "已还原官方二进制：" + entry);
    }

    private static void copyAsset(Context ctx, String name, File out) throws Exception {
        if (out.getParentFile() != null) out.getParentFile().mkdirs();
        // 先写临时文件再改名替换：旧 inode 上可能还映射着正在运行的进程（兼容层 .so），直接截断会让它崩溃
        File tmp = new File(out.getAbsolutePath() + ".new");
        try (InputStream in = ctx.getAssets().open(name);
             OutputStream os = new FileOutputStream(tmp, false)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        if (!tmp.renameTo(out)) {
            try (InputStream in = ctx.getAssets().open(name);
                 OutputStream os = new FileOutputStream(out, false)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            tmp.delete();
        }
        out.setReadable(true, false);
    }

    /**
     * 写 fnOS 网关端口配置：nginx 听 5665（容器内），对外 5666 由存储元数据桥监听并转发到 5665。
     * HTTPS 15667 只留占位，关闭 80/443 跳转；App 进程没有绑定 1024 以下端口的权限。
     */
    private static void writeGatewayConf(File rootfs) throws Exception {
        File etc = new File(rootfs, "usr/trim/etc");
        if (!etc.isDirectory()) etc.mkdirs();
        writeText(new File(etc, "network_gateway_setting.conf"),
                "{\"schema\":{\"http\":{\"port\":5665},\"https\":{\"port\":15667}},"
                        + "\"force_https\":false,\"redirect\":false}");
        writeText(new File(etc, "network_gateway_cert.conf"), "[]");
    }

    private static String readAll(File f) throws IOException {
        try (InputStream in = new java.io.FileInputStream(f);
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        }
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
                + "export PROOT_LOADER=\"$BIN/libproot_loader.so\"\n"
                + "export PROOT_TMP_DIR=\"$APP/fnos/tmp\"\n"
                + "export PROOT_NO_SECCOMP=1\n"
                + "export TZ=Asia/Shanghai\n"
                // 首启管理员账号：新库没有普通用户，容器内据此创建 uid 1000 的管理员
                + "export FNPOCKET_USER='" + Prefs.user(ctx).replace("'", "") + "'\n"
                + "export FNPOCKET_PASS='" + Prefs.pass(ctx).replace("'", "") + "'\n"
                + "mkdir -p \"$APP/fnos/tmp\" \"$APP/fnos/logs\" \"$APP/fnos/sys-pci\" \"$ROOTFS/proc\" \"$ROOTFS/sys\" \"$ROOTFS/dev\" \"$ROOTFS/run\" \"$ROOTFS/tmp\"\n"
                // 先停掉上一次的容器进程（主栈与 PostgreSQL），否则新旧两代同时跑会抢数据库与共享内存
                + "for pf in \"$APP/fnos/logs/init.pid\" \"$APP/fnos/logs/postgres.pid\"; do\n"
                + "  [ -f \"$pf\" ] && kill -9 \"$(cat \"$pf\" 2>/dev/null)\" 2>/dev/null\n"
                + "done\n"
                + "pkill -9 -f \"libproot.so.*$ROOTFS\" 2>/dev/null\n"
                + "pkill -9 -f \"postgresql/15/bin/postgres\" 2>/dev/null\n"
                + "pkill -9 -f \"fnpocket-init.sh\" 2>/dev/null\n"
                + "sleep 1\n"
                // 共享内存目录按本次启动隔离：旧目录里的遗留段不会再被新 postgres 当成“仍在使用的段”
                + "export FNPOCKET_SHM_DIR=\"/tmp/.fnpocket-shm-$(date +%s)-$$\"\n"
                + "rm -rf \"$ROOTFS\"/tmp/.fnpocket-shm* 2>/dev/null\n"
                // 1) PostgreSQL：以 postgres(105:116) 身份单独起；兼容层负责 /proc/self/exe、statx/access 与 SysV 共享内存仿真
                + "nohup \"$BIN/libproot.so\" -i 105:116 -r \"$ROOTFS\" -b /proc:/proc -b /sys:/sys -b /dev:/dev -w / "
                + "/usr/bin/env LD_PRELOAD=/usr/lib/libfnpocket-compat.so "
                + "FNPOCKET_SELF_EXE=/usr/lib/postgresql/15/bin/postgres "
                + "/usr/lib/postgresql/15/bin/postgres -D /var/lib/postgresql/15/main "
                + "-c config_file=/etc/postgresql/15/main/postgresql.conf "
                + ">$APP/fnos/logs/postgres.log 2>&1 &\n"
                + "echo $! > \"$APP/fnos/logs/postgres.pid\"\n"
                // 2) 主服务栈：root 身份跑 fnpocket-init.sh，按依赖拉起全部 fnOS 服务并保活
                // 手机存储共享：把手机 /sdcard 挂到 /vol1/1000/手机存储，飞牛里直接读写相册、下载等文件
                + "PHONE=\"\"\n"
                + "if [ -d /storage/emulated/0 ]; then PHONE=/storage/emulated/0; elif [ -d /sdcard ]; then PHONE=/sdcard; fi\n"
                // Android 没有 /sys/bus/pci/devices，resmon_service 的 pcilib 打不开就退出，
                // 导致顶部性能条 appcgi.resmon.gen 报 E_NO_SUCH_APP_CGI、CPU/RAM 显示 NaN%。
                // 给它绑一个空目录，让硬件枚举直接返回空列表而不再崩溃。
                + "BINDS=\"-b /proc:/proc -b /sys:/sys -b /dev:/dev -b /sdcard:/sdcard -b /storage:/storage -b $APP/fnos/sys-pci:/sys/bus/pci/devices\"\n"
                + "if [ -n \"$PHONE\" ] && [ -d \"$ROOTFS/vol1/1000/手机存储\" ]; then BINDS=\"$BINDS -b $PHONE:/vol1/1000/手机存储\"; fi\n"
                + "nohup \"$BIN/libproot.so\" -0 -r \"$ROOTFS\" $BINDS "
                + "-w / /bin/bash /usr/local/sbin/fnpocket-init.sh >$APP/fnos/logs/init.log 2>&1 &\n"
                + "echo $! > \"$APP/fnos/logs/init.pid\"\n"
                + "echo 'fnOS 用户态容器启动中'\n";
        File f = new File(fnosDir, "start-fnos.sh");
        try (FileWriter fw = new FileWriter(f, false)) {
            fw.write(script);
        }
        f.setExecutable(true);
    }

    /**
     * 容器和手机共用同一个内核网络栈，WiFi/蜂窝的路由天然直通；
     * 但域名解析读的是 rootfs 里的 /etc/resolv.conf，Android 的 DNS 由系统托管不落文件，
     * 所以启动前把手机当前活动网络的 DNS 写进去，容器里才能解析域名。
     */
    static void syncDns(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm == null ? null : cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            if (lp == null) return;
            StringBuilder sb = new StringBuilder();
            for (InetAddress a : lp.getDnsServers()) {
                String h = a == null ? null : a.getHostAddress();
                if (h == null || h.indexOf(':') >= 0) continue;
                sb.append("nameserver ").append(h).append('\n');
            }
            if (sb.length() == 0) return;
            writeText(new File(rootfsDir(ctx), "etc/resolv.conf"), sb.toString());
            FnLog.i(ctx, "已同步手机网络 DNS：" + sb.toString().trim().replace("\n", ", "));
        } catch (Exception e) {
            FnLog.w(ctx, "同步 DNS 失败：" + e.getMessage());
        }
    }

    /**
     * 已安装后调整存储空间容量：改写容器里的卷声明 volumes.json，
     * 再让常驻的 fnos_bridge 重新拉取（fnpocket-init.sh 的 sup 守护会在几秒内自动拉起），
     * 刷新飞牛后台“存储空间”即显示新上限，不需要重装系统。
     */
    static String applyQuota(Context ctx, int gb) {
        try {
            File f = new File(rootfsDir(ctx), "usr/local/lib/fnos-container/volumes.json");
            if (!f.isFile()) return "尚未完成安装，无法调整";
            StringBuilder sb = new StringBuilder();
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            org.json.JSONArray arr = new org.json.JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                o.put("quotaGb", gb);
                arr.put(i, o);
            }
            writeText(f, arr.toString());
            // 在宿主侧杀掉容器里的元数据桥进程，sup 守护 3 秒后会用新的 volumes.json 重新拉起。
            // exec 让 shell 被 pkill 替换，pkill 排除自身 pid，不会误杀带同名字符串的 shell 父进程。
            Shell.Result r = Shell.sh("exec pkill -f fnos_bridge");
            FnLog.i(ctx, "volumes.json 已更新 quotaGb=" + gb + "，重启元数据桥 exit=" + r.exitCode
                    + " " + r.output);
            return "存储空间上限已调整为 " + gb + " GB"
                    + (r.ok() ? "，刷新飞牛后台即可看到" : "（桥接服务未重启，稍后重开系统生效）");
        } catch (Exception e) {
            FnLog.e(ctx, "调整存储空间失败：" + e);
            return "调整失败：" + e.getMessage();
        }
    }

    static String start(Context ctx, DeviceInfo d, Manifest m) {
        File script = startScript(ctx);
        if (!script.isFile()) return "尚未完成安装。";
        try {
            // 覆盖升级后旧脚本里的运行时路径（files/runtime/bin/proot）已失效，启动前按当前版本重写一遍
            writeStartScript(ctx, m, new File(ctx.getFilesDir(), "fnos"), rootfsDir(ctx));
        } catch (Exception e) {
            FnLog.w(ctx, "重写启动脚本失败：" + e.getMessage());
        }
        syncRuntime(ctx, rootfsDir(ctx));
        syncDns(ctx);
        Shell.Result r = Shell.sh("sh '" + script.getAbsolutePath() + "'");
        if (!r.ok()) {
            FnLog.e(ctx, "启动脚本失败：" + r.output);
            return "启动失败：" + r.output;
        }
        FnLog.i(ctx, "启动脚本已执行：" + r.output.trim());
        FnService.start(ctx);
        return "已启动，打开 http://" + d.localIp + ":" + m.webuiPort + " 进入飞牛后台。";
    }

    /** 只按已写好的启动脚本把容器拉起来（不重新检测、不重新部署），供 WebUI 连不上时自愈 */
    static boolean startContainerOnly(Context ctx) {
        File script = startScript(ctx);
        if (!script.isFile()) return false;
        try {
            try {
                Manifest m = Manifest.loadBundled(ctx);
                writeStartScript(ctx, m, new File(ctx.getFilesDir(), "fnos"), rootfsDir(ctx));
            } catch (Exception ignore) {
            }
            syncRuntime(ctx, rootfsDir(ctx));
            syncDns(ctx);
            Shell.Result r = Shell.sh("sh '" + script.getAbsolutePath() + "'");
            if (!r.ok()) {
                FnLog.e(ctx, "重启容器失败：" + r.output);
                return false;
            }
            FnService.start(ctx);
            FnLog.i(ctx, "已重新拉起 fnOS 容器：" + r.output.trim());
            return true;
        } catch (Exception e) {
            FnLog.e(ctx, "重启容器异常：" + e);
            return false;
        }
    }

    /**
     * 容器是否在运行：优先看启动脚本落下的 pid 文件（主栈与 PostgreSQL 任一存活即算在跑）。
     * 不能只靠扫 /proc 的 cmdline：PRoot 的进程名/命令行在不同 ROM 上可能被改写或读不到，
     * 曾导致容器明明活着却被判定“未运行”，每 6 秒重复拉起、postgres 日志被反复截断。
     */
    static boolean isContainerRunning(Context ctx) {
        File logDir = new File(ctx.getFilesDir(), "fnos/logs");
        for (String n : new String[]{"init.pid", "postgres.pid"}) {
            int pid = readPid(new File(logDir, n));
            if (pid > 0 && pidAlive(pid)) return true;
        }
        // 没有 pid 文件（旧版本启动的进程）时退回扫 /proc
        final String root = rootfsDir(ctx).getAbsolutePath();
        File proc = new File("/proc");
        File[] pids = proc.listFiles();
        if (pids == null) return false;
        for (File p : pids) {
            if (!p.getName().matches("[0-9]+")) continue;
            try (InputStream in = new java.io.FileInputStream(new File(p, "cmdline"))) {
                byte[] buf = new byte[4096];
                int n = in.read(buf);
                if (n <= 0) continue;
                String cmd = new String(buf, 0, n, "UTF-8").replace('\0', ' ');
                if (cmd.contains(root) && cmd.contains("proot")) return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /** 读取 pid 文件；文件不存在或内容非法返回 -1 */
    static int readPid(File f) {
        if (!f.isFile()) return -1;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"))) {
            String line = br.readLine();
            if (line == null) return -1;
            return Integer.parseInt(line.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** /proc/&lt;pid&gt; 存在且不是僵尸进程才算活着 */
    static boolean pidAlive(int pid) {
        if (pid <= 0) return false;
        File stat = new File("/proc/" + pid + "/stat");
        if (!stat.isFile()) return false;
        try (InputStream in = new java.io.FileInputStream(stat)) {
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0) return true;
            String s = new String(buf, 0, n, "UTF-8");
            int rp = s.lastIndexOf(')');
            if (rp >= 0 && rp + 2 < s.length()) {
                char state = s.charAt(rp + 2);
                return state != 'Z' && state != 'X';
            }
            return true;
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * 取容器最近一次启动失败的关键行，用于界面提示，不用翻整份日志。
     * 优先取最后一条 FATAL/ERROR/PANIC（并带上紧跟的 DETAIL），
     * 找不到时取最后一条非空行，但跳过 “database system is shut down” 这种关机收尾，
     * 否则界面只会显示这句没有信息量的结尾。
     */
    static String lastContainerError(Context ctx) {
        String[] names = {"init.log", "postgres.log"};
        File dir = new File(ctx.getFilesDir(), "fnos/logs");
        for (String n : names) {
            File f = new File(dir, n);
            if (!f.isFile() || f.length() == 0) continue;
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
                long start = Math.max(0, raf.length() - 4096);
                byte[] buf = new byte[(int) (raf.length() - start)];
                raf.seek(start);
                raf.readFully(buf);
                String[] lines = new String(buf, "UTF-8").split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    String t = lines[i].trim();
                    if (isBenignBootLine(t)) continue;
                    if (t.contains("FATAL:") || t.contains("ERROR:") || t.contains("PANIC:")
                            || t.contains("Permission denied") || t.contains("Function not implemented")
                            || t.contains("Aborted") || t.contains("Bus error")
                            || t.contains("segmentation fault") || t.contains("Uncaught")) {
                        StringBuilder sb = new StringBuilder(shorten(t));
                        if (i + 1 < lines.length) {
                            String nx = lines[i + 1].trim();
                            if (nx.startsWith("DETAIL:") || nx.startsWith("HINT:")) {
                                sb.append("\n").append(shorten(nx));
                            }
                        }
                        return sb.toString();
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    /** 启动期正常且无害的提示，不当成“容器报错”吓唬用户 */
    private static boolean isBenignBootLine(String t) {
        return t.contains("the database system is starting up")
                || t.contains("the database system is not yet accepting connections")
                || t.contains("the database system was interrupted")
                || t.contains("the database system was shut down")
                || t.contains("the database system is ready")
                || t.contains("database system was not properly shut down")
                || t.contains("automatic recovery in progress")
                || t.contains("starting PostgreSQL")
                || t.contains("checkpoint starting")
                || t.contains("checkpoint complete")
                || t.contains("could not connect to server")
                || t.contains("pg_isready");
    }

    private static String shorten(String t) {
        return t.length() > 180 ? t.substring(0, 180) + "…" : t;
    }

    /** 等待容器内 WebUI（对外 5666 的 fnos_bridge）开始接受连接；返回是否在超时前就绪 */
    static boolean waitWebUiReady(int port, int timeoutMs, Progress progress) {
        long start = System.currentTimeMillis();
        int waited = 0;
        while (System.currentTimeMillis() - start < timeoutMs) {
            try (java.net.Socket sock = new java.net.Socket()) {
                sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), 800);
                return true;
            } catch (Exception ignored) {
            }
            waited = (int) ((System.currentTimeMillis() - start) / 1000);
            if (progress != null) progress.onStep(5, "等待飞牛后台服务启动 · 已等待 " + waited + " 秒");
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    static boolean isBuilt(Context ctx) {
        return rootfsDir(ctx).isDirectory() && startScript(ctx).isFile();
    }

    static String clean(Context ctx) {
        PackageVerifier.deleteRecursive(new File(ctx.getFilesDir(), "fnos"));
        return "已清理本地系统";
    }
}
