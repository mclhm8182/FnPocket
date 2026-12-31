package com.fnpocket.installer;

import java.util.ArrayList;
import java.util.List;

/** 设备自检结果与准入判定（免 Root、免刷机） */
class DeviceInfo {
    static class Check {
        static final int PASS = 0;
        static final int WARN = 1;
        static final int FAIL = 2;

        final String title;
        final String requirement; // 最低要求 / 建议要求
        final String actual;      // 当前设备实际情况
        final int state;          // 0=通过 1=提醒(不影响安装) 2=不通过(禁止安装)

        Check(String title, String requirement, String actual, int state) {
            this.title = title;
            this.requirement = requirement;
            this.actual = actual;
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
            if (c.state == Check.FAIL) return false;
        }
        return true;
    }

    boolean hasPrivilegedBridge() {
        return rootAvailable || shizukuAvailable;
    }
}
