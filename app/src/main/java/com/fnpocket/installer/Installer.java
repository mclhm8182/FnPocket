package com.fnpocket.installer;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 实际刷入执行器：仅在 root 可用且 fnos_root 已存在时运行 */
final class Installer {
    interface Progress {
        void onStep(String text);
    }

    static String install(DeviceInfo d, PackageVerifier.Payload p, Progress progress) throws Exception {
        String bootDev = "/dev/block/by-name/" + d.profile.optString("boot_partition", "boot");
        String mnt = "/data/local/tmp/fnpocket_mnt";
        String tmpRootfs = "/data/local/tmp/fnpocket-rootfs.tar.gz";
        String tmpBoot = "/data/local/tmp/fnpocket-boot.img";
        String backupDir = "/sdcard/Download/fnpocket-backup";
        Date now = new Date();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now);
        String backupBoot = backupDir + "/boot-" + d.codename + "-" + stamp + ".img";

        progress.onStep("1/6 检查 fnos_root 与 boot 分区...");
        Shell.Result chk = Shell.root("[ -b /dev/block/by-name/fnos_root ] && [ -b " + bootDev + " ] && echo ok");
        if (!"ok".equals(chk.output)) {
            throw new Exception("缺少 fnos_root 或 " + bootDev + " 分区，请先按机型说明在 TWRP 中分区");
        }

        progress.onStep("2/6 备份原 boot 到 " + backupBoot + " ...");
        Shell.Result bk = Shell.root("mkdir -p " + backupDir + " && dd if=" + bootDev + " of=" + backupBoot + " bs=1M");
        if (!bk.ok()) throw new Exception("boot 备份失败，已中止: " + bk.output);

        progress.onStep("3/6 拷贝 rootfs 与 boot 镜像到本机临时目录...");
        Shell.Result cp = Shell.root("cp -f '" + p.rootfsTarGz.getAbsolutePath() + "' " + tmpRootfs
                + " && cp -f '" + p.bootImg.getAbsolutePath() + "' " + tmpBoot);
        if (!cp.ok()) throw new Exception("拷贝 payload 失败，空间是否足够？ " + cp.output);

        progress.onStep("4/6 挂载并解压 fnos_root（这会清空系统分区）...");
        String cmd = "mkdir -p " + mnt
                + " && (mountpoint -q " + mnt + " || mount -t ext4 /dev/block/by-name/fnos_root " + mnt + ")"
                + " && rm -rf " + mnt + "/*"
                + " && tar -xzf " + tmpRootfs + " -C " + mnt
                + " && sync && umount " + mnt;
        Shell.Result unpack = Shell.root(cmd);
        if (!unpack.ok()) throw new Exception("rootfs 写入失败，请恢复 boot 备份: " + unpack.output);

        progress.onStep("5/6 写入 boot 镜像到 " + bootDev + " ...");
        Shell.Result dd = Shell.root("dd if=" + tmpBoot + " of=" + bootDev + " bs=1M && sync");
        if (!dd.ok()) throw new Exception("boot 写入失败，请恢复备份 " + backupBoot + " : " + dd.output);

        progress.onStep("6/6 清理临时文件...");
        Shell.root("rm -f " + tmpRootfs + " " + tmpBoot + " && rmdir " + mnt + " 2>/dev/null");

        return "写入完成。原 boot 已备份到 " + backupBoot
                + "。重启后浏览器访问 http://" + d.localIp + ":5666，默认账号 admin，首次登录请立即修改密码。";
    }

    /** 无 root 或分区未就绪时导出 TWRP 可执行脚本 */
    static String exportTwrpScript(DeviceInfo d, File workDir) throws Exception {
        File outDir = new File("/sdcard/Download/fnpocket-backup");
        outDir.mkdirs();
        File script = new File(outDir, "fnpocket-twrp-" + d.codename + ".sh");
        String bootDev = "/dev/block/by-name/" + d.profile.optString("boot_partition", "boot");
        String body = "#!/system/bin/sh\n"
                + "# FnPocket TWRP 刷入脚本 — 机型: " + d.codename + " (" + d.profile.optString("name", "") + ")\n"
                + "# 用法: 把本脚本与刷机包解压出的 payload/ 一起放到 /sdcard/fnpocket/ 后，\n"
                + "#       在 TWRP -> Advanced -> Terminal 中执行 sh /sdcard/Download/fnpocket-backup/" + script.getName() + "\n"
                + "# 警告: 会清空 fnos_root 并覆盖 " + bootDev + "，请先完整备份！\n"
                + "set -e\n"
                + "SRC=/sdcard/fnpocket\n"
                + "MNT=/twrp/fnpocket_mnt\n"
                + "BOOT=" + bootDev + "\n"
                + "if [ ! -b /dev/block/by-name/fnos_root ]; then\n"
                + "  echo '未找到 fnos_root 分区。请先在 TWRP 中分区：'\n"
                + "  echo '  " + d.profile.optString("partition_note", "") + "'\n"
                + "  echo '  建议 fnos_root = ext4 >= " + d.profile.optLong("fnos_root_recommended_gib", 20) + " GiB，另建 fnos_vol'\n"
                + "  exit 1\n"
                + "fi\n"
                + "dd if=$BOOT of=/sdcard/Download/fnpocket-backup/boot-" + d.codename + ".before.img bs=1M\n"
                + "mkdir -p $MNT\n"
                + "mount -t ext4 /dev/block/by-name/fnos_root $MNT\n"
                + "rm -rf $MNT/*\n"
                + "tar -xzf $SRC/payload/fnos-rootfs.tar.gz -C $MNT\n"
                + "sync\n"
                + "umount $MNT\n"
                + "dd if=$SRC/payload/boot-" + d.codename + ".img of=$BOOT bs=1M\n"
                + "sync\n"
                + "echo '完成。重启后访问 http://<手机IP>:5666'\n";
        try (FileWriter fw = new FileWriter(script, false)) {
            fw.write(body);
        }
        return script.getAbsolutePath();
    }
}
