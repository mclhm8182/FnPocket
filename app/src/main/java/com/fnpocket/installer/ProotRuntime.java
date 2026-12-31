package com.fnpocket.installer;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 从 APK assets 释放 PRoot 用户态运行时。
 *
 * PRoot 用 ptrace 在普通 App 进程里模拟 chroot、mount --bind 和 UID 0，
 * 与 iDroid / Droidmony / PocketNT 的用户态内核是同一类机制：
 * 不修改系统分区、不需要 root、不需要解锁 Bootloader。
 */
final class ProotRuntime {
    private static final String[] BINARIES = {
            "proot", "loader", "loader32", "libtalloc.so.2.6.0", "libandroid-shmem.so"
    };

    static File binDir(Context ctx) {
        return new File(ctx.getFilesDir(), "runtime/bin");
    }

    /** 释放运行时二进制，返回 proot 可执行文件 */
    static File ensure(Context ctx) throws Exception {
        File dir = binDir(ctx);
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建运行时目录");
        File proot = new File(dir, "proot");
        if (proot.isFile() && proot.canExecute()) return proot;

        for (String name : BINARIES) {
            File out = new File(dir, name);
            try (InputStream in = ctx.getAssets().open("proot/" + name);
                 OutputStream os = new FileOutputStream(out, false)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            out.setExecutable(true, false);
            out.setReadable(true, false);
        }
        // 兼容 proot 内部默认路径的符号链接
        File libDir = new File(ctx.getFilesDir(), "runtime/lib");
        if (!libDir.exists()) libDir.mkdirs();
        link(new File(libDir, "libtalloc.so.2"), "libtalloc.so.2.6.0");
        link(new File(libDir, "libandroid-shmem.so"), "libandroid-shmem.so");
        File exec = new File(ctx.getFilesDir(), "runtime/libexec/proot");
        if (!exec.exists()) exec.mkdirs();
        link(new File(exec, "loader"), "../bin/loader");
        link(new File(exec, "loader32"), "../bin/loader32");
        return proot;
    }

    private static void link(File link, String target) {
        if (link.exists() || java.nio.file.Files.isSymbolicLink(link.toPath())) return;
        try {
            android.system.Os.symlink(target, link.getAbsolutePath());
        } catch (Exception ignored) {
            // 部分文件系统不支持 symlink，启动时用 LD_LIBRARY_PATH / PROOT_LOADER 兜底
        }
    }
}
