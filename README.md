<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="FnPocket" width="96" height="96">
</p>

<h1 align="center">FnPocket</h1>

<p align="center">
  一个几百 KB 的安卓 App，在手机上跑起飞牛 fnOS。<br>
  不刷机。不 Root。不模拟 CPU。
</p>

<p align="center">
  <a href="README.en.md">English</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="#它能做什么">它能做什么</a> ·
  <a href="#工作原理">工作原理</a> ·
  <a href="docs/APP.md">排障记录</a> ·
  <a href="docs/MAC-DEV.md">Mac 调试</a>
</p>

---

FnPocket 把飞牛 fnOS 作为一台“装在 App 里的 NAS”跑在安卓手机上：装个 APK，点一下，它自己从飞牛官方源下载系统根文件系统，在手机上解包，再交给内置的 PRoot 用户态运行时拉起来——桌面、存储空间、文件管理、应用中心一应俱全。手机不用解锁 Bootloader、不写系统分区，卸载即清理。

> **开发中。** 桌面、存储、文件与应用中心是在 x86_64 + qemu-aarch64 下拉起官方 rootfs 验证通过的，真机（红米 Note 5 Pro）的登录链路仍在联调。真机全流程跑通前只出调试构建，不发布 Release。

## 截图

<p align="center">
  <img src="docs/screenshots/39-apk-main-copy-buttons.png" alt="手机端 App" width="300">
  <img src="docs/screenshots/21-fnos-desktop.png" alt="fnOS 桌面" width="300">
  <img src="docs/screenshots/26-fnos-storage.png" alt="存储空间" width="300">
</p>

<p align="center">
  手机端向导（账号、存储、运行权限） · 跑起来的 fnOS 桌面 · 存储空间（容量即滑块选的 8 GB）
</p>

更多截图见 [docs/screenshots](docs/screenshots)。

## 它能做什么

- **普通 App，不刷机不 Root。** 全部运行在 App 沙盒内，安卓系统与数据不受影响；卸载 App 就把这台北 NAS 一起清掉。
- **安装包只有几百 KB。** 系统本体不在包里：首次启动按固定字节区间从飞牛官方源下载 `TRIMFS.TGZ`（1.95 GiB，支持断点续传与 MD5 校验），省掉整盘 ISO。也可以「导入本地系统包」，复用已经下好的镜像。
- **装完就是一台 NAS。** 自动打开内嵌 WebView 进入 fnOS 桌面，账号密码自动填好；同一局域网的电脑、手机访问 `http://<手机IP>:5666` 也能登录。
- **存储空间一滑就定。** 滑块从 4 GB 起按 4/8/16/32 GB 档位选，空间更大的手机自动扩展档位；装好后还能即时改容量。授权「所有文件访问」后，手机相册与下载目录会出现在飞牛「文件管理 → 手机存储」。
- **应用中心可用。** 飞牛官方与社区应用可直接安装，也能从手机存储「手动安装」`.fpk`（已实测装上飞牛视野 FnVista 并换掉桌面壁纸）。
- **系统外的设置面板。** 回到 App 就是这台 NAS 的外壳设置：设备自检、运行权限、后台保活、局域网地址、日志一键导出与分享。

## 还不能做的

- **Docker、硬件转码、真实磁盘管理。** PRoot 是用户态运行时，没有内核级挂载和硬件直通；存储空间是目录卷，容量只是配额，`创建存储空间`（LVM/mkfs）走不通，默认卷已预置好开箱即用。
- **主力机日用。** 还在真机联调阶段，登录链路尚在验证；4 GB 内存机型属于勉强能跑。
- **少数依赖真实磁盘或联网探测的接口**会返回错误，不影响桌面、设置、存储、文件与应用中心。

## 快速开始

1. 下载 [releases/FnPocket-v0.6.3.apk](releases/FnPocket-v0.6.3.apk) 安装（要求 Android 8.0+、arm64-v8a）。
2. 打开后确认「飞牛账户」（默认 `admin`，密码随机生成 12 位，可复制）；滑块选好存储空间；把「运行权限」几项点成绿色。
3. 点「一键安装 fnOS」，等下载、校验、解包、启动完成，自动进入后台。
4. 之后随时回到 App 改容量、看日志；后台右下角的悬浮「设置」可返回外壳或刷新页面。

## 工作原理

只换掉“内核那一层”：手机和飞牛 NAS 都是 arm64，系统调用与挂载由 PRoot 在普通 App 进程里模拟，其余照常跑官方系统。

- **PRoot 顶替 `chroot`。** 用 `ptrace` 模拟 `chroot`、`mount --bind` 与 UID 0；网关配置改听 5665，对外 5666 由存储元数据桥监听转发，绕开 App 无权绑定的 80/443。
- **补上 Android 缺的系统调用。** Android 不提供 System V 共享内存，`libfnpocket-compat.so` 用 mmap 共享文件仿真 `shmget/shmat/shmdt/shmctl` 与 `shm_open`；顺带修正 PRoot 下 `/proc/self/exe`、`statx`、`SO_PEERCRED` 等偏差。
- **按 fnOS 的依赖顺序拉起服务。** PostgreSQL → `triminit` 建 `trim` 库 → `trim` 建表 → 卷登记 → 其余服务；没有 systemd，由 `fnpocket-init.sh` 守护，3 秒重启保活。
- **目录卷当存储。** rootfs 内的目录卷 + `fnos_bridge` 元数据桥 + 权限兼容层（`perm_access` / `volume_semantics`），容量按滑块配额合成。

细节见 [docs/APP.md](docs/APP.md) 与 [docs/DEVICE_PORTING.md](docs/DEVICE_PORTING.md)。

## 常见问题

**要 Root 或刷机吗？** 不用。全部跑在 App 沙盒内，卸载即清理。

**系统本体从哪来？** 飞牛[官方 ARM 下载页](https://www.fnnas.com/download-arm)的 `fnos_Mainland-PE_arm_1.2.1011_armsr_3133.iso` 里，`TRIMFS.TGZ` 就是完整根文件系统：起点 `1153030144`，大小 `2043786507` 字节，MD5 `f627526009d1e6339365cd9508158da0`。直链免鉴权、支持 HTTP Range，所以只下这 1.95 GiB。清单在 [manifest.json](app/src/main/assets/manifest.json)，可改成自建分发地址。

**现在能日常用吗？** 还没到。真机登录链路验证中，详见 [docs/APP.md](docs/APP.md) 的逐版本记录。

## 构建与调试

需要 JDK 17 与 Android SDK（`platforms;android-34`、`build-tools;34.0.0`、`platform-tools`）：

```bash
./gradlew testReleaseUnitTest assembleRelease
```

[.github/workflows/android.yml](.github/workflows/android.yml) 在推送时自动跑单测并构建 APK，产物挂在对应运行记录的 Artifacts 里。签名密钥不进仓库，存在 Actions Secret `FNPOCKET_KEYSTORE_B64`（`fnpocket-release.jks` 的 base64），工作流编译前还原，保证产出的包能覆盖安装；没配 Secret 时退回 debug 签名。连红米真机调试的完整步骤见 [docs/MAC-DEV.md](docs/MAC-DEV.md)。

## 目录结构

```text
FnPocket/
├── app/                  # 安卓端向导式安装器（Gradle，无第三方依赖）
│   └── src/main/assets/  # manifest.json、devices.json、fnpocket/（兼容层、服务守护、假 NM、存储桥）
├── releases/             # 签名 APK
├── scripts/              # 可选高级路径：原生分区刷入与设备检测
├── devices/              # 机型配置（whyred / alioth）
├── docs/                 # App 说明、适配指南、Mac 调试指南、截图
└── README.md / README.en.md
```

## 致谢

- [iDroid](https://github.com/tiann/idroid)、[Droidmony](https://github.com/NarYuki/Droidmony)、[PocketNT](https://github.com/everettjf/PocketNT)、[WinDroid](https://github.com/WindySha/WinDroid)：小 APK + 官方源下载 + 用户态运行时的形态参考。
- [100pangci/fnOS-Container-Edition](https://github.com/100pangci/fnOS-Container-Edition)：目录卷、`fnos_bridge`、`perm_access` / `volume_semantics` 兼容层方案（MPL-2.0，相关源码保留原许可头）。
- [飞牛 fnOS ARM 官方下载](https://www.fnnas.com/download-arm)：镜像与 MD5 来源。
- [postmarketOS: Xiaomi Redmi Note 5 Pro](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred))：whyred 主线内核状态依据。

本项目与飞牛、小米官方无关，属非官方社区实验性作品。MIT 许可，详见 [LICENSE](LICENSE)。
