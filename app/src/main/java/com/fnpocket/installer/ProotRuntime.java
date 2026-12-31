package com.fnpocket.installer;

import android.content.Context;

import java.io.File;

/**
 * PRoot 用户态运行时。proot / loader 随 APK 以 lib*.so 形式放在 jniLibs/arm64-v8a，
 * Android 会把它们解压到可执行的 nativeLibraryDir。
 *
 * 不能像以前那样释放到 files/runtime/bin 再执行：Android 10（API 29）起系统禁止应用执行
 * 自己私有目录里写入的文件，targetSdk 34 的 App 一跑就报
 * “proot: Permission denied”。nativeLibraryDir 是系统认可的可执行目录。
 *
 * PRoot 用 ptrace 在普通 App 进程里模拟 chroot、mount --bind 和 UID 0，
 * 与 iDroid / Droidmony / PocketNT 的用户态内核是同一类机制：
 * 不修改系统分区、不需要 root、不需要解锁 Bootloader。
 */
final class ProotRuntime {
    static File binDir(Context ctx) {
        return new File(ctx.getApplicationInfo().nativeLibraryDir);
    }

    /** 返回可执行的 proot（libproot.so）所在目录；文件缺失时抛异常让安装流程明确报错 */
    static File ensure(Context ctx) throws Exception {
        File dir = binDir(ctx);
        File proot = new File(dir, "libproot.so");
        File loader = new File(dir, "libproot_loader.so");
        if (!proot.isFile() || !loader.isFile()) {
            throw new Exception("运行时缺失：" + dir.getAbsolutePath()
                    + " 中找不到 libproot.so / libproot_loader.so（APK 可能被拆分安装，请装完整 arm64 包）");
        }
        proot.setReadable(true, false);
        loader.setReadable(true, false);
        return proot;
    }
}
