package com.fnpocket.installer;

import android.app.ActivityManager;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import java.io.BufferedReader;
import java.io.InputStreamReader;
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
        evaluate(d, Prefs.storeGb(ctx));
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

    private static void evaluate(DeviceInfo d, int quotaGb) {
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

        d.checks.add(storageCheck(d.availableBytes, quotaGb));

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

    /** 首次安装所需总空间 = 系统镜像下载包 + 解压后的系统文件 + 给“存储空间 1”预留的配额 */
    static double minStorageGiB(int quotaGb) {
        return SYSTEM_PACKAGE_GIB + SYSTEM_ROOTFS_GIB + quotaGb;
    }

    static DeviceInfo.Check storageCheck(long availableBytes, int quotaGb) {
        double need = minStorageGiB(quotaGb);
        long needBytes = (long) (need * 1073741824.0);
        return new DeviceInfo.Check("可用存储",
                String.format(java.util.Locale.US,
                        "最低 %.0f GiB（系统镜像 2 GiB + 解压约 6 GiB + 预留配额 %d GiB）", need, quotaGb),
                String.format(java.util.Locale.US, "%.1f GiB", availableBytes / 1073741824.0),
                availableBytes >= needBytes ? DeviceInfo.Check.PASS : DeviceInfo.Check.FAIL);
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
