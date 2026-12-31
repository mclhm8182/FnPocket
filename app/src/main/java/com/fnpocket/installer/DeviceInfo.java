package com.fnpocket.installer;

import java.util.ArrayList;
import java.util.List;

/** 设备探测结果 + 准入判定 */
class DeviceInfo {
    static class Check {
        final String title;
        final String detail;
        final int state; // 0=PASS 1=WARN 2=FAIL
        Check(String title, String detail, int state) {
            this.title = title;
            this.detail = detail;
            this.state = state;
        }
    }

    String abi = "";
    String codename = "";
    String bootDevice = "";
    String model = "";
    String verifiedBootState = "";
    String slotSuffix = "";
    long totalRamBytes = 0;
    long dataCapacityBytes = 0;
    int batteryLevel = -1;
    boolean rootAvailable = false;
    String localIp = "";
    boolean fnosRootExists = false;

    org.json.JSONObject profile; // 匹配的机型配置，可能为 null
    final List<Check> checks = new ArrayList<>();

    boolean canInstallInApp() {
        for (Check c : checks) {
            if (c.state == 2) return false;
        }
        // 需要 root 且 fnos_root 已存在才能在 App 内直接写入
        return rootAvailable && fnosRootExists;
    }

    boolean isEligibleDevice() {
        for (Check c : checks) {
            if (c.state == 2) return false;
        }
        return true;
    }
}
