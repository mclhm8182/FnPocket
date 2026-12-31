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
        evaluate(d);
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

    private static void evaluate(DeviceInfo d) {
        boolean arm64 = "arm64-v8a".equals(d.abi);
        boolean x64 = "x86_64".equals(d.abi);
        d.checks.add(new DeviceInfo.Check("处理器架构",
                d.abi.isEmpty() ? "未知" : (x64 ? d.abi + "（可体验界面，运行需 arm64）" : d.abi),
                arm64 ? 0 : (x64 ? 1 : 2)));

        d.checks.add(new DeviceInfo.Check("Android 版本",
                "Android " + d.androidRelease + " (API " + d.sdk + ")",
                d.sdk >= 26 ? 0 : 2));

        int major = parseKernelMajor(d.kernelVersion);
        d.checks.add(new DeviceInfo.Check("Linux 内核",
                major > 0 ? shortKernel(d.kernelVersion) + "（要求主版本 4 以上，仅提示）" : "未知",
                major >= 4 ? 0 : 1));

        long ramGb = d.totalRamBytes / (1024L * 1024L * 1024L);
        d.checks.add(new DeviceInfo.Check("运行内存",
                ramGb + " GiB（建议 4 GiB 以上）",
                d.totalRamBytes >= 3L * 1024 * 1024 * 1024 ? 0 : 2));

        long freeGb = d.availableBytes / (1024L * 1024L * 1024L);
        d.checks.add(new DeviceInfo.Check("可用存储",
                freeGb + " GiB（安装包解压需约 5 GiB）",
                d.availableBytes >= 6L * 1024 * 1024 * 1024 ? 0 : 2));

        d.checks.add(new DeviceInfo.Check("电量与充电",
                (d.batteryLevel < 0 ? "电量未知" : d.batteryLevel + "%")
                        + (d.charging ? " · 充电中" : " · 未充电（建议 50% 以上或接电源，仅提醒）"),
                (d.charging || d.batteryLevel >= 50) ? 0 : 1));

        d.checks.add(new DeviceInfo.Check("运行环境",
                d.rootAvailable ? "Root 已就绪" : (d.shizukuAvailable ? "Shizuku 已授权" : "普通应用模式"),
                0));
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
