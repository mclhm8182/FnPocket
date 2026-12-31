package com.fnpocket.installer;

import android.app.ActivityManager;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/** 只读探测设备信息，并对照内置机型表做准入判定 */
final class DeviceProbe {

    static DeviceInfo probe(Context ctx) {
        DeviceInfo d = new DeviceInfo();
        d.abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
        d.codename = prop("ro.product.device");
        d.bootDevice = prop("ro.boot.device");
        d.model = Build.MODEL;
        d.verifiedBootState = prop("ro.boot.verifiedbootstate");
        d.slotSuffix = prop("ro.boot.slot_suffix");

        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            d.totalRamBytes = mi.totalMem;
        }
        try {
            StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
            d.dataCapacityBytes = stat.getTotalBytes(); // API 18+
        } catch (Exception ignored) {
        }
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) d.batteryLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (Exception ignored) {
        }
        d.rootAvailable = Shell.root("id -u").output.equals("0");
        d.fnosRootExists = Shell.root("[ -b /dev/block/by-name/fnos_root ] && echo yes").output.equals("yes");
        d.localIp = findLocalIp();

        JSONObject catalog = loadCatalog(ctx);
        d.profile = matchProfile(catalog, d.codename, d.bootDevice);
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

    private static JSONObject loadCatalog(Context ctx) {
        try (InputStream in = ctx.getAssets().open("devices.json");
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            return new JSONObject(sb.toString());
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONObject matchProfile(JSONObject catalog, String codename, String bootDevice) {
        try {
            JSONArray arr = catalog.getJSONArray("devices");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String c = o.optString("codename", "");
                if (c.equals(codename) || (!bootDevice.isEmpty() && c.equals(bootDevice))) {
                    return o;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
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
        d.checks.add(new DeviceInfo.Check("CPU 架构",
                d.abi.isEmpty() ? "未知" : d.abi,
                "arm64-v8a".equals(d.abi) ? 0 : 2));

        String bootStateText = "orange".equals(d.verifiedBootState)
                ? "已解锁 (orange)"
                : ("green".equals(d.verifiedBootState) ? "未解锁 (green)" : "未知，请在 fastboot 确认");
        d.checks.add(new DeviceInfo.Check("Bootloader", bootStateText,
                "orange".equals(d.verifiedBootState) ? 0
                        : ("green".equals(d.verifiedBootState) ? 2 : 1)));

        if (d.profile == null) {
            d.checks.add(new DeviceInfo.Check("机型登记",
                    (d.codename.isEmpty() ? "未知" : d.codename) + " 尚未登记，停止刷入", 2));
            return;
        }

        String name = d.profile.optString("name", d.codename);
        d.checks.add(new DeviceInfo.Check("机型匹配", name + " (" + d.codename + ")",
                "primary-bringup".equals(d.profile.optString("status")) ? 0 : 0));

        long minRam = d.profile.optLong("min_ram_gb", 2) * 1024L * 1024L * 1024L;
        long ramGb = d.totalRamBytes / (1024L * 1024L * 1024L);
        d.checks.add(new DeviceInfo.Check("运行内存", ramGb + " GiB（最低 " + d.profile.optLong("min_ram_gb", 2) + " GiB）",
                d.totalRamBytes >= minRam ? 0 : 2));

        long minStorage = d.profile.optLong("min_storage_gb", 32) * 1024L * 1024L * 1024L;
        long storageGb = d.dataCapacityBytes / (1024L * 1024L * 1024L);
        d.checks.add(new DeviceInfo.Check("内部存储", storageGb + " GiB（最低 " + d.profile.optLong("min_storage_gb", 32) + " GiB）",
                d.dataCapacityBytes >= minStorage ? 0 : 2));

        d.checks.add(new DeviceInfo.Check("电量", d.batteryLevel < 0 ? "未知" : d.batteryLevel + "%",
                d.batteryLevel >= 50 ? 0 : 1));

        d.checks.add(new DeviceInfo.Check("Root 权限", d.rootAvailable ? "su 可用" : "未获取 su，可导出脚本到 TWRP/电脑端执行",
                d.rootAvailable ? 0 : 1));

        d.checks.add(new DeviceInfo.Check("fnos_root 分区",
                d.fnosRootExists ? "已存在" : "不存在，需先按机型说明在 TWRP 中分区",
                d.fnosRootExists ? 0 : 1));
    }
}
