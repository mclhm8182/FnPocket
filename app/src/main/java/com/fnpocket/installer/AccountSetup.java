package com.fnpocket.installer;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 在 App 层直接写 rootfs 的账号文件（/etc/passwd、/etc/shadow、/etc/group、/etc/gshadow）。
 *
 * <p>为什么不在容器里用 {@code useradd} / {@code chpasswd}：PRoot 只是把 getuid() 伪装成 0，
 * 内核仍按 App 的普通 uid 做权限检查，这几个命令在真机上的行为一直不可预期（锁文件建不出、
 * 写 shadow 失败、组没加上）。而 App 改写自己私有目录里的文件本来就是合法操作，不需要任何特权；
 * 哈希由 {@link CryptSha512} 在 Java 里算好。这样“管理员账号”这一步完全由 App 掌控，
 * 成功与否直接写进日志，同时保证账号在 trim 主服务启动、建立 passwd 缓存之前就已经存在。
 */
final class AccountSetup {
    static final int ADMIN_UID = 1000;
    static final int ADMIN_GID = 1000;
    static final String ADMIN_GROUP = "Administrators";

    private AccountSetup() {
    }

    /** 每次启动容器前调用（幂等）：保证 rootfs 里的管理员账号存在、密码与 App 显示的一致 */
    static boolean ensureAdmin(Context ctx, File rootfs) {
        try {
            File etc = new File(rootfs, "etc");
            if (!rootfs.isDirectory() || !etc.isDirectory()) return false;
            String user = Prefs.user(ctx);
            String pass = Prefs.pass(ctx);
            if (user == null || user.isEmpty() || pass == null || pass.isEmpty()) return false;
            Result r = apply(etc, user, pass, System.currentTimeMillis());
            String line = "[" + stamp() + "] java account: " + r.text();
            appendLog(new File(rootfs, "var/log/fnpocket/account.log"), line);
            FnLog.i(ctx, "管理员账号（App 直写）：" + r.text());
            return r.changed;
        } catch (Exception e) {
            FnLog.w(ctx, "写入管理员账号失败：" + e);
            return false;
        }
    }

    static final class Result {
        boolean changed;
        final List<String> notes = new ArrayList<>();

        String text() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < notes.size(); i++) {
                if (i > 0) sb.append("；");
                sb.append(notes.get(i));
            }
            return sb.toString();
        }
    }

    /** 纯文件逻辑，不依赖 Android，便于在 JVM 上做单元测试 */
    static Result apply(File etc, String user, String pass, long nowMs) throws Exception {
        Result r = new Result();

        // ---- passwd：保证有 user:x:1000:1000:Administrator:/home/user:/bin/bash
        List<String> passwd = readLines(new File(etc, "passwd"));
        String wantPasswd = user + ":x:" + ADMIN_UID + ":" + ADMIN_GID
                + ":Administrator:/home/" + user + ":/bin/bash";
        int pi = indexOfUser(passwd, user);
        if (pi < 0) {
            String occupied = findByUid(passwd, ADMIN_UID);
            if (occupied != null) r.notes.add("警告: uid 1000 已被 " + occupied + " 占用");
            passwd.add(wantPasswd);
            writeLines(new File(etc, "passwd"), passwd);
            r.changed = true;
            r.notes.add("passwd 新增 " + user + " uid=1000");
        } else if (!wantPasswd.equals(passwd.get(pi))) {
            passwd.set(pi, wantPasswd);
            writeLines(new File(etc, "passwd"), passwd);
            r.changed = true;
            r.notes.add("passwd 修正 " + user + " 为 uid=1000 组 1000");
        }

        // ---- shadow：密码哈希
        List<String> shadow = readLines(new File(etc, "shadow"));
        int si = indexOfUser(shadow, user);
        boolean ok = false;
        String old = null;
        if (si >= 0) {
            String[] f = shadow.get(si).split(":", -1);
            if (f.length > 1) {
                old = f[1];
                ok = old.startsWith("$6$") && CryptSha512.verify(pass, old);
            }
        }
        if (ok) {
            r.notes.add("shadow 保持不变（$6$ 哈希与 App 密码校验通过）");
        } else {
            String h = CryptSha512.hash(pass, CryptSha512.makeSalt());
            long days = nowMs / 86400000L;
            String line = user + ":" + h + ":" + days + ":0:99999:7:::";
            if (si >= 0) shadow.set(si, line);
            else shadow.add(line);
            writeLines(new File(etc, "shadow"), shadow);
            r.changed = true;
            boolean self = CryptSha512.verify(pass, h);
            r.notes.add("shadow " + (si >= 0 ? "改写" : "新增") + " $6$ 哈希"
                    + (old != null && old.startsWith("$6$") ? "（旧哈希与当前密码不一致）" : "")
                    + "，自检=" + (self ? "ok" : "MISMATCH"));
        }

        // ---- group：把 user 加进 Administrators（gid 1000）
        List<String> group = readLines(new File(etc, "group"));
        boolean groupChanged = false;
        int gi = indexOfGroup(group, ADMIN_GROUP);
        if (gi < 0) {
            String byGid = findGroupByGid(group, ADMIN_GID);
            if (byGid != null) r.notes.add("警告: gid 1000 已被组 " + byGid + " 占用");
            group.add(ADMIN_GROUP + ":x:" + ADMIN_GID + ":" + user);
            groupChanged = true;
            r.notes.add("group 新增 Administrators(gid 1000) 成员 " + user);
        } else {
            List<String> f = splitFields(group.get(gi), 4);
            List<String> members = splitMembers(f.get(3));
            if (!members.contains(user)) {
                members.add(user);
                f.set(3, joinMembers(members));
                group.set(gi, joinFields(f));
                groupChanged = true;
                r.notes.add("group Administrators 加入 " + user);
            }
        }
        if (groupChanged) {
            r.changed = true;
            writeLines(new File(etc, "group"), group);
        }

        // ---- gshadow：成员同步
        List<String> gshadow = readLines(new File(etc, "gshadow"));
        int gsi = indexOfGroup(gshadow, ADMIN_GROUP);
        if (gsi < 0) {
            gshadow.add(ADMIN_GROUP + ":!::" + user);
            writeLines(new File(etc, "gshadow"), gshadow);
            r.changed = true;
        } else {
            List<String> f = splitFields(gshadow.get(gsi), 4);
            List<String> members = splitMembers(f.get(3));
            if (!members.contains(user)) {
                members.add(user);
                f.set(3, joinMembers(members));
                gshadow.set(gsi, joinFields(f));
                writeLines(new File(etc, "gshadow"), gshadow);
                r.changed = true;
            }
        }

        // ---- 家目录
        File home = new File(etc.getParentFile(), "home/" + user);
        if (!home.isDirectory() && home.mkdirs()) {
            r.changed = true;
            r.notes.add("创建 /home/" + user);
        }
        if (r.notes.isEmpty()) r.notes.add("账号已就绪，无需改动");
        return r;
    }

    // ------------------------------------------------------------------ 行解析与文件读写

    private static List<String> readLines(File f) throws Exception {
        List<String> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String ln;
            while ((ln = br.readLine()) != null) out.add(ln);
        }
        return out;
    }

    /** 先写 .new 再改名替换，避免别的进程正好读到半截文件 */
    private static void writeLines(File f, List<String> lines) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        File tmp = new File(f.getAbsolutePath() + ".new");
        try (OutputStreamWriter w = new OutputStreamWriter(
                new FileOutputStream(tmp, false), StandardCharsets.UTF_8)) {
            w.write(sb.toString());
        }
        if (!tmp.renameTo(f)) {
            try (OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(f, false), StandardCharsets.UTF_8)) {
                w.write(sb.toString());
            }
            tmp.delete();
        }
    }

    private static void appendLog(File f, String line) {
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            try (OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
                w.write(line + "\n");
            }
        } catch (Exception ignored) {
        }
    }

    private static int indexOfUser(List<String> lines, String user) {
        String p = user + ":";
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith(p)) return i;
        }
        return -1;
    }

    private static int indexOfGroup(List<String> lines, String group) {
        String p = group + ":";
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith(p)) return i;
        }
        return -1;
    }

    private static String findByUid(List<String> passwd, int uid) {
        String s = String.valueOf(uid);
        for (String ln : passwd) {
            String[] f = ln.split(":", -1);
            if (f.length >= 3 && s.equals(f[2])) return f[0];
        }
        return null;
    }

    private static String findGroupByGid(List<String> group, int gid) {
        String s = String.valueOf(gid);
        for (String ln : group) {
            String[] f = ln.split(":", -1);
            if (f.length >= 3 && s.equals(f[2])) return f[0];
        }
        return null;
    }

    private static List<String> splitFields(String line, int min) {
        List<String> f = new ArrayList<>();
        for (String s : line.split(":", -1)) f.add(s);
        while (f.size() < min) f.add("");
        return f;
    }

    private static List<String> splitMembers(String s) {
        List<String> m = new ArrayList<>();
        for (String x : s.split(",")) {
            if (!x.isEmpty()) m.add(x);
        }
        return m;
    }

    private static String joinMembers(List<String> m) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < m.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(m.get(i));
        }
        return sb.toString();
    }

    private static String joinFields(List<String> f) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < f.size(); i++) {
            if (i > 0) sb.append(':');
            sb.append(f.get(i));
        }
        return sb.toString();
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
    }
}
