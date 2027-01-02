package com.fnpocket.installer;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/** 安装前保存的 fnOS 账户信息与首次引导状态。 */
final class Prefs {
    private static final String NAME = "fnpocket";
    private static final String KEY_USER = "fn_user";
    private static final String KEY_PASS = "fn_pass";
    private static final String KEY_GUIDE = "guide_done";
    private static final String KEY_DEVICE = "fn_device_name";
    private static final String KEY_STOREMB = "fn_store_mb";
    private static final String KEY_KEEPALIVE = "fn_keepalive";
    private static final String CHARS = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private Prefs() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static String user(Context ctx) {
        String u = sp(ctx).getString(KEY_USER, "");
        return u.isEmpty() ? "admin" : u;
    }

    static String pass(Context ctx) {
        String p = sp(ctx).getString(KEY_PASS, "");
        if (p.isEmpty()) {
            p = randomPassword();
            sp(ctx).edit().putString(KEY_PASS, p).apply();
        }
        return p;
    }

    /** 预留给飞牛系统的存储空间（GB），默认 8 GB，档位 4/8/16/32 起按手机空间向上扩展 */
    static int storeGb(Context ctx) {
        int v = sp(ctx).getInt(KEY_STOREMB, 8);
        return (v >= 1 && v <= 1024) ? v : 8;
    }

    static void setStoreGb(Context ctx, int gb) {
        sp(ctx).edit().putInt(KEY_STOREMB, gb).apply();
    }

    /** 后台保活开关，默认开启；重装/更新 APK 后自动恢复，不用每次再点 */
    static boolean keepAlive(Context ctx) {
        return sp(ctx).getBoolean(KEY_KEEPALIVE, true);
    }

    static void setKeepAlive(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(KEY_KEEPALIVE, on).apply();
    }

    /** 初始化向导里显示的设备名称，默认 FnPocket */
    static String deviceName(Context ctx) {
        String d = sp(ctx).getString(KEY_DEVICE, "");
        return d.isEmpty() ? "FnPocket" : d;
    }

    static void save(Context ctx, String user, String pass) {
        sp(ctx).edit().putString(KEY_USER, user).putString(KEY_PASS, pass).apply();
    }

    static boolean guideDone(Context ctx) {
        return sp(ctx).getBoolean(KEY_GUIDE, false);
    }

    static void setGuideDone(Context ctx) {
        sp(ctx).edit().putBoolean(KEY_GUIDE, true).apply();
    }

    /** 12 位随机密码，去掉 0/O/1/l/I 这类容易看错的字符。 */
    static String randomPassword() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) sb.append(CHARS.charAt(r.nextInt(CHARS.length())));
        return sb.toString();
    }
}
