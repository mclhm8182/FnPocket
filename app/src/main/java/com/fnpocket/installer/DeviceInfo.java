package com.fnpocket.installer;

import java.util.ArrayList;
import java.util.List;

/** 设备自检结果与准入判定（免 Root、免刷机） */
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
    String model = "";
    String androidRelease = "";
    String kernelVersion = "";
    int sdk = 0;
    long totalRamBytes = 0;
    long availableBytes = 0;
    int batteryLevel = -1;
    boolean charging = false;
    boolean rootAvailable = false;
    boolean shizukuAvailable = false;
    String localIp = "";
    final List<Check> checks = new ArrayList<>();

    boolean isEligibleDevice() {
        for (Check c : checks) {
            if (c.state == 2) return false;
        }
        return true;
    }

    boolean hasPrivilegedBridge() {
        return rootAvailable || shizukuAvailable;
    }
}
