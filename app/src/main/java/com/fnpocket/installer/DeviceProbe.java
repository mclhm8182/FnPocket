package com.fnpocket.installer;

import android.app.ActivityManager;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.net.NetworkInterface;
import java.util.Enumeration;

/** 只读设备自检，对齐 iDroid / Droidmony 的首次启动检查 */
final class DeviceProbe {

    static DeviceInfo probe(Context ctx) {
        DeviceInfo d = new DeviceInfo();
        d.abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
        d.codename = prop("ro.product.device");
        d.model = Build.MODEL;
        d.androidRelease = Build.VERSION.RELEASE;
        d.sdk = Build.VERSION.SDK_INT;
        d.kernelVersion = readKernel();

        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            d.totalRamBytes = mi.totalMem;
        }
        // 上次安装（如旧版 toybox tar 中途失败）留下的半截 rootfs 没有完成标记，不能启动也不会被复用，
        // 留着只会白占几 GiB 并让设备检查误判空间不足；量可用空间前先把它清掉。
        try {
            long freed = LocalBuilder.cleanStaleRootfs(ctx);
            if (freed > 0) {
                FnLog.i(ctx, String.format(java.util.Locale.US,
                        "已清理上次未完成的解包残留，释放 %.1f GiB", freed / 1073741824.0));
            }
        } catch (Exception e) {
            FnLog.w(ctx, "清理解包残留失败：" + e.getMessage());
        }
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            d.availableBytes = stat.getAvailableBytes();
        } catch (Exception ignored) {
        }
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                d.batteryLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                d.charging = bm.isCharging();
            }
        } catch (Exception ignored) {
        }
        d.rootAvailable = Shell.root("id -u").output.equals("0");
        d.shizukuAvailable = false; // 运行时由 Shizuku 授权桥接探测
        d.localIp = findLocalIp();
        Manifest bundled = null;
        try {
            bundled = Manifest.loadBundled(ctx);
        } catch (Exception ignore) {
        }
        evaluate(d, Prefs.storeGb(ctx), reusablePackageBytes(ctx, d, bundled));
        return d;
    }

    private static String prop(String key) {
        try {
            return (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class).invoke(null, key);
        } catch (Exception e) {
            return Shell.getprop(key);
        }
    }

    /**
     * 内核版本：Android 10+ 很多机型把 /proc/version 对普通应用隐藏了，
     * 所以先用 Java 的 os.version（来自 uname(2)，各版本都能取到），
     * 再回退 /proc/version 与 uname -r。
     */
    private static String readKernel() {
        String v = null;
        try {
            v = System.getProperty("os.version");
        } catch (Exception ignored) {
        }
        if (v == null || v.trim().isEmpty()) v = readFirstLine("/proc/version");
        if (v == null || v.trim().isEmpty()) v = Shell.sh("uname -r").output;
        return v == null ? "" : v.trim();
    }

    private static String readFirstLine(String path) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(path)))) {
            String line = r.readLine();
            return line == null ? "" : line;
        } catch (Exception e) {
            return "";
        }
    }

    private static String findLocalIp() {
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                NetworkInterface ni = nets.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.getName().startsWith("rmnet")) continue;
                Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress addr = addrs.nextElement();
                    if (!addr.isLoopbackAddress() && addr instanceof java.net.Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "<手机IP>";
    }

    private static void evaluate(DeviceInfo d, int quotaGb, long packageBytesNeeded) {
        boolean arm64 = "arm64-v8a".equals(d.abi);
        boolean x64 = "x86_64".equals(d.abi);
        d.checks.add(new DeviceInfo.Check("处理器架构",
                "arm64-v8a（64 位 ARM）",
                d.abi.isEmpty() ? "未知" : (x64 ? d.abi + "（仅可体验界面，运行需 arm64）" : d.abi),
                arm64 ? DeviceInfo.Check.PASS : (x64 ? DeviceInfo.Check.WARN : DeviceInfo.Check.FAIL)));

        d.checks.add(new DeviceInfo.Check("Android 版本",
                "Android 8.0 及以上（API ≥ 26）",
                "Android " + d.androidRelease + "（API " + d.sdk + "）",
                d.sdk >= 26 ? DeviceInfo.Check.PASS : DeviceInfo.Check.FAIL));

        int major = parseKernelMajor(d.kernelVersion);
        d.checks.add(new DeviceInfo.Check("Linux 内核",
                "主版本 ≥ 4（建议项，不满足仅提醒）",
                major > 0 ? shortKernel(d.kernelVersion) : "未知",
                major >= 4 ? DeviceInfo.Check.PASS : DeviceInfo.Check.WARN));

        d.checks.add(new DeviceInfo.Check("运行内存",
                "最低 3 GiB（建议 4 GiB 以上）",
                String.format(java.util.Locale.US, "%.1f GiB", d.totalRamBytes / 1073741824.0),
                d.totalRamBytes >= 3L * 1024 * 1024 * 1024 ? DeviceInfo.Check.PASS : DeviceInfo.Check.FAIL));

        d.checks.add(storageCheck(d.availableBytes, quotaGb, packageBytesNeeded));

        d.checks.add(new DeviceInfo.Check("电量与充电",
                "充电中或电量 ≥ 50%（建议项，不满足仅提醒）",
                (d.batteryLevel < 0 ? "电量未知" : d.batteryLevel + "%")
                        + (d.charging ? " · 充电中" : " · 未充电"),
                (d.charging || d.batteryLevel >= 50) ? DeviceInfo.Check.PASS : DeviceInfo.Check.WARN));

        d.checks.add(new DeviceInfo.Check("运行环境",
                "免 Root 即可运行（Root / Shizuku 为可选增强）",
                d.rootAvailable ? "Root 已就绪" : (d.shizukuAvailable ? "Shizuku 已授权" : "普通应用模式"),
                DeviceInfo.Check.PASS));
    }

    /** 系统镜像下载包约 2 GiB（实测 1.90 GiB），解压后的 rootfs 实测约 5.7 GiB，按 6 GiB 计 */
    static final double SYSTEM_PACKAGE_GIB = 2.0;
    static final double SYSTEM_ROOTFS_GIB = 6.0;

    /** 已下载可直接复用的系统包字节数（找不到则返回 0，表示仍需下载约 2 GiB） */
    static long reusablePackageBytes(Context ctx, DeviceInfo d, Manifest m) {
        if (m == null) return 0;
        try {
            java.util.List<Manifest.Component> list = m.componentsFor(d.codename);
            if (list.isEmpty()) return 0;
            Manifest.Component c = list.get(0);
            File f = LocalBuilder.findDownloadedPackage(ctx, c);
            return f == null ? 0 : Math.max(0, c.size);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 物理必需空间 = 仍需下载的镜像包（已下载可复用则为 0）+ 解压约 6 GiB；
     * 加所选配额后是“装完还能放满预留空间”的推荐值。配额只是卷的可用上限、并不预占磁盘，
     * 所以物理必需空间不达标才判不通过，配额放不下只作提醒，不阻断安装。
     */
    static DeviceInfo.Check storageCheck(long availableBytes, int quotaGb, long packageBytesNeeded) {
        double download = packageBytesNeeded / 1073741824.0;
        double hard = download + SYSTEM_ROOTFS_GIB;
        double full = hard + quotaGb;
        long hardBytes = (long) (hard * 1073741824.0);
        long fullBytes = (long) (full * 1073741824.0);
        String pkgText = packageBytesNeeded > 0
                ? String.format(java.util.Locale.US, "系统镜像 %.1f GiB + 解压约 %.0f GiB", download, SYSTEM_ROOTFS_GIB)
                : String.format(java.util.Locale.US, "解压约 %.0f GiB（已下载的系统包直接复用，无需再下）", SYSTEM_ROOTFS_GIB);
        String avail = String.format(java.util.Locale.US, "%.1f GiB", availableBytes / 1073741824.0);
        int state;
        String req;
        String actual;
        if (availableBytes < hardBytes) {
            state = DeviceInfo.Check.FAIL;
            req = String.format(java.util.Locale.US, "最低 %.1f GiB（%s），再加 %d GiB 预留配额共 %.1f GiB",
                    hard, pkgText, quotaGb, full);
            actual = avail + "（至少还差 " + String.format(java.util.Locale.US, "%.1f", (hardBytes - availableBytes) / 1073741824.0) + " GiB）";
        } else if (availableBytes < fullBytes) {
            state = DeviceInfo.Check.WARN;
            req = String.format(java.util.Locale.US, "建议 %.1f GiB（%s + %d GiB 预留配额）；物理最低 %.1f GiB",
                    full, pkgText, quotaGb, hard);
            actual = avail + "（够安装，装完剩余空间放不满 " + quotaGb + " GB 配额，可继续或把滑块调小）";
        } else {
            state = DeviceInfo.Check.PASS;
            req = String.format(java.util.Locale.US, "最低 %.1f GiB（%s + %d GiB 预留配额）", full, pkgText, quotaGb);
            actual = avail;
        }
        return new DeviceInfo.Check("可用存储", req, actual, state);
    }

    /** 取内核版本号开头一段，如 4.19.157-perf+，避免整行 /proc/version 太长 */
    private static String shortKernel(String s) {
        if (s == null) return "";
        String[] parts = s.trim().split("\\s+");
        for (String p : parts) {
            if (p.matches("[0-9]+\\.[0-9]+.*")) return p.length() > 36 ? p.substring(0, 36) : p;
        }
        String t = s.trim();
        return t.length() > 36 ? t.substring(0, 36) : t;
    }

    private static int parseKernelMajor(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            String[] parts = s.split("\\s+");
            for (String p : parts) {
                if (p.matches("[0-9]+\\.[0-9]+\\.[0-9]+.*")) {
                    return Integer.parseInt(p.split("\\.")[0]);
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
    }
}
