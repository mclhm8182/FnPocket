# Android 一键安装器 App

`app/` 是 FnPocket 的安卓端安装器，负责把"设备检测 → 准入判定 → 刷机包校验 → 备份 → 写入 → 打开 WebUI"收拢到一个界面里。

## 构建要求

- 最低系统版本：**Android 5.0（API 21）**，编译目标 Android 14（API 34）
- Java 8、Gradle 8.7、Android SDK Platform 34 + Build Tools 34.0.0
- 无第三方库依赖，仅使用 Android 框架 API

```bash
export ANDROID_HOME=/path/to/android-sdk
gradle assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

`app-debug.apk` 使用 Android 调试密钥签名，可直接安装到手机；正式发布需换成自签名 release keystore。

## 功能

1. **只读设备检测**：CPU ABI、机型代号、Bootloader 解锁状态、A-only/A-B 槽位、内存、内部存储、电量、su 权限、`fnos_root` 分区、局域网 IP。
2. **准入判定**：arm64-v8a 与已登记机型、BL 解锁、最低内存/存储为硬门槛；电量、su、分区就绪为提示项。不满足硬门槛时"一键安装"按钮保持禁用。
3. **刷机包校验**：从本地选择 zip，校验包内 `SHA256SUMS.txt`，解包时防 Zip Slip 路径穿越，检查 `payload/fnos-rootfs.tar.gz` 与 `payload/boot-<codename>.img`（或 `boot-fnos-generic.img`）。
4. **一键刷入**：需 root 且 `fnos_root` 已存在。先备份 boot 到 `/sdcard/Download/fnpocket-backup/`，再解压 rootfs 并写入 boot，完成后提示 `http://<手机IP>:5666`。
5. **降级路径**：无 root 或分区未就绪时，可导出 `fnpocket-twrp-<codename>.sh` 到 Download，把刷机包解压到 `/sdcard/fnpocket/` 后在 TWRP 终端执行。

## 刷机包目录规范

```text
fnpocket-<codename>-<fnos-version>.zip
├── SHA256SUMS.txt
└── payload/
    ├── fnos-rootfs.tar.gz
    └── boot-<codename>.img        # 可回退为 boot-fnos-generic.img
```

`SHA256SUMS.txt` 每行格式 `<64位十六进制>  <相对路径>`，例如：

```text
a1b2...  payload/fnos-rootfs.tar.gz
c3d4...  payload/boot-whyred.img
```

## 当前边界

- App 是**安装器**，不包含刷机包本体；whyred 的内核与飞牛 ARM rootfs 组合尚在 bring-up，包未发布前只能用符合上述规范的测试包验证流程。
- 在普通 Android 系统内直接写 boot 分区依赖 root；未 root 的设备请走 TWRP 导出脚本路径。
- 分区准备（whyred 需要从 `/data` 或 `cust` 缩容出 `fnos_root`）仍需手动在 TWRP 中完成，App 不会自动缩容或格式化。
