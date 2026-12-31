package com.fnpocket.installer;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 统一的文件日志：安装、启动、容器输出都落一份，供「查看日志」读取和导出。 */
final class FnLog {
    private static final String TAG = "FnPocket";
    private static final long MAX = 512 * 1024;
    private static final Object LOCK = new Object();

    private FnLog() {
    }

    static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "logs");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    static File file(Context ctx) {
        return new File(dir(ctx), "fnpocket.log");
    }

    static void i(Context ctx, String msg) {
        Log.i(TAG, msg == null ? "" : msg);
        write(ctx, "I", msg);
    }

    static void w(Context ctx, String msg) {
        Log.w(TAG, msg == null ? "" : msg);
        write(ctx, "W", msg);
    }

    static void e(Context ctx, String msg) {
        Log.e(TAG, msg == null ? "" : msg);
        write(ctx, "E", msg);
    }

    private static void write(Context ctx, String level, String msg) {
        if (ctx == null || msg == null) return;
        // 单条日志最长 2000 字：以前把 toybox tar 的几千行报错整段塞进一条日志，
        // 正文被撑到上百 KB，导出时 60 KB 上限只截到旧报错、看不到后面的关键信息。
        String body = msg;
        if (body.length() > 2000) {
            body = body.substring(0, 2000) + "…（共 " + msg.length() + " 字，已截断）";
        }
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())
                + " " + level + " " + body + "\n";
        synchronized (LOCK) {
            try {
                File f = file(ctx);
                if (f.length() > MAX) {
                    File old = new File(dir(ctx), "fnpocket.log.1");
                    if (old.exists()) old.delete();
                    f.renameTo(old);
                }
                try (OutputStreamWriter w = new OutputStreamWriter(
                        new FileOutputStream(f, true), "UTF-8")) {
                    w.write(line);
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 读取日志尾部若干字节，避免一次读入超大文件。 */
    static String tail(Context ctx, int maxBytes) {
        File f = file(ctx);
        if (!f.isFile()) return "";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0, len - maxBytes);
            byte[] buf = new byte[(int) (len - start)];
            raf.seek(start);
            raf.readFully(buf);
            String s = new String(buf, "UTF-8");
            if (start > 0) {
                int nl = s.indexOf('\n');
                if (nl > 0) s = s.substring(nl + 1);
            }
            // 当前文件不足上限时，把轮转出去的上一份日志接上，避免刚好在切文件时丢上下文
            if (start == 0 && len < maxBytes) {
                File old = new File(dir(ctx), "fnpocket.log.1");
                if (old.isFile()) {
                    int room = (int) Math.min(maxBytes - len, old.length());
                    String prev = tailOf(old, room);
                    if (!prev.isEmpty()) s = prev + s;
                }
            }
            return s;
        } catch (Exception e) {
            return "读取日志失败：" + e.getMessage();
        }
    }

    /** 读取任意文件尾部 maxBytes 字节，并在截断处对齐到下一行开头 */
    private static String tailOf(File f, int maxBytes) {
        if (maxBytes <= 0) return "";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0, len - maxBytes);
            byte[] buf = new byte[(int) (len - start)];
            raf.seek(start);
            raf.readFully(buf);
            String s = new String(buf, "UTF-8");
            if (start > 0) {
                int nl = s.indexOf('\n');
                if (nl > 0) s = s.substring(nl + 1);
            }
            return s;
        } catch (Exception e) {
            return "";
        }
    }
}
