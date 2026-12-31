<p align="center">
  <b>一个几百 KB 的安卓 APK，打开点几下，自动从飞牛官方源下载 fnOS，在手机上以 PRoot 免 Root 跑起来。</b>
</p>

<p align="center">
  <img alt="version" src="https://img.shields.io/badge/version-0.6.3-blue">
  <img alt="platform" src="https://img.shields.io/badge/platform-Android%208.0%2B%20%C2%B7%20arm64-lightgrey">
  <img alt="license" src="https://img.shields.io/badge/license-MIT-green">
</p>

---

## 功能特性

| 能力 | 说明 |
| ---- | ---- |
| **一键安装** | 选好存储上限点「一键安装」：官方源按字节区间断点续传下载 → 校验 → 解包 → 适配 → 拉起容器，完成后自动打开后台。也可「导入本地系统包」复用已下载的镜像 |
| **免 Root** | 内置 PRoot 用户态运行时，不刷机、不解锁 Bootloader、不写系统分区，卸载即清理 |
| **内嵌后台** | 自动打开内嵌 WebView 进入 fnOS 桌面，账号密码自动填好；同一局域网的电脑、手机访问 `http://<手机IP>:5666` 也能登录 |
| **存储空间** | 滑动条选给飞牛预留的容量（4 GB 起，随手机空间自动扩展档位），装完就是现成的「存储空间 1」，装好后拖动滑块还能即时改容量 |
| **手机文件共享** | 授权「所有文件访问」后，手机相册、下载挂进飞牛「文件管理 → 手机存储」，可直接读写 |
| **应用中心** | 可装飞牛官方与社区应用，也能从手机存储里「手动安装」`.fpk`（已实测装上飞牛视野 FnVista 并换掉桌面壁纸） |
| **外壳设置面板** | 装好之后 App 就是这台 NAS 的系统外设置面板：设备自检、运行权限、后台保活、局域网地址、日志一键导出与分享 |

---

## 截图

> 前两张是手机端 App，后两张是容器里跑起来的 fnOS 桌面。

| 手机端（账号 / 存储 / 权限） | fnOS 桌面 |
| ---- | ---- |
| ![手机端](docs/screenshots/39-apk-main-copy-buttons.png) | ![桌面](docs/screenshots/21-fnos-desktop.png) |

| 存储空间（容量即滑块选的 8 GB） | 应用中心 |
| ---- | ---- |
| ![存储空间](docs/screenshots/26-fnos-storage.png) | ![应用中心](docs/screenshots/30-fnos-appcenter.png) |

---

## 为什么 APK 这么小

安装包本身**不含系统本体**。飞牛 [官方 ARM 下载页](https://www.fnnas.com/download-arm) 的 1.2.1011 ARM ISO 里，`TRIMFS.TGZ` 就是完整的 Debian 系 fnOS 根文件系统，位置固定：

| 项 | 值 |
| ---- | ---- |
| 来源 | `fnos_Mainland-PE_arm_1.2.1011_armsr_3133.iso` 内的 `TRIMFS.TGZ` |
| 字节区间 | 起点 `1153030144`，大小 `2043786507` 字节（1.95 GiB） |
| MD5 | `f627526009d1e6339365cd9508158da0` |

直链免鉴权、支持 HTTP Range，所以只下这 1.95 GiB（不必下整盘 2.98 GiB ISO、更不必塞进安装包），在手机上解包后交给 PRoot 运行。默认清单在 [manifest.json](app/src/main/assets/manifest.json)，可改成自建分发地址。

## 工作原理（简述）

- **PRoot**：用 `ptrace` 在普通 App 进程里模拟 `chroot`、`mount --bind` 与 UID 0；网关配置改听 5665，对外 5666 由存储元数据桥监听转发，避开 App 无权绑定的 80/443。
- **Android 适配**：Android 不提供 System V 共享内存，`libfnpocket-compat.so` 用 mmap 共享文件仿真 `shmget/shmat/shmdt/shmctl` 与 `shm_open`；启动脚本按 fnOS 的服务依赖顺序拉起 PostgreSQL → `triminit` 建 `trim` 库 → `trim` 建表 → 卷登记 → 其余服务。
- **存储**：rootfs 内的目录卷 + `fnos_bridge` 元数据桥 + 权限兼容层（`perm_access` / `volume_semantics`），容量按滑块配额计算；是目录卷，**不是**真实块设备。

## 安装与使用

1. 下载 [releases/FnPocket-v0.6.3.apk](releases/FnPocket-v0.6.3.apk) 安装（要求 Android 8.0+、arm64-v8a）。
2. 在「飞牛账户」确认用户名密码（默认 `admin`，密码已随机生成 12 位，可复制）；选好存储空间；把「运行权限」几项点成绿色。
3. 点「一键安装 fnOS」，等下载、解包、启动完成，自动进入后台。
4. 之后随时回到 App 可改存储容量、看日志；飞牛后台右下角的悬浮「设置」可返回外壳或刷新页面。

## 常见问题

**Q：需要 Root 或刷机吗？**  
不需要。全部跑在 App 沙盒内，卸载即清理。

**Q：能跑 Docker、硬件转码、真实磁盘管理吗？**  
不能。PRoot 是用户态运行时，没有真实内核级挂载与硬件直通；存储空间是目录卷模拟，`创建存储空间` 走 LVM/mkfs 不可行，默认卷已预置好开箱即用。少数依赖磁盘或联网的接口会返回错误，不影响桌面、设置、存储、文件与应用中心。

**Q：现在能日常用吗？**  
还没到。目前正在红米 Note 5 Pro 上做真机联调，登录链路仍在验证；此前各阶段的验证是在 x86_64 + qemu-aarch64 拉起官方 rootfs 完成的。

---

## 当前状态

- 最新版本 **v0.6.3**：真机登录链路联调中。
- 每个版本改了什么、踩过哪些坑，逐条记在 [docs/APP.md](docs/APP.md)。
- 真机全流程跑通之前，GitHub Actions 只做**调试构建**（APK 作为 Artifact 上传），不发 Release、不打 tag。

## 构建与调试

Mac 上连红米真机的完整步骤见 [docs/MAC-DEV.md](docs/MAC-DEV.md)。

```bash
./gradlew testReleaseUnitTest assembleRelease
```

`.github/workflows/android.yml` 在推送或手动触发时自动跑单测并构建 APK，产物挂在对应运行记录的 Artifacts 里。签名密钥不进仓库，存在 Actions Secret `FNPOCKET_KEYSTORE_B64`（`fnpocket-release.jks` 的 base64），工作流编译前还原，保证产出的包能覆盖安装；没配 Secret 时会退回 debug 签名。

## 目录结构

```text
FnPocket/
├── app/                  # 安卓端向导式一键安装器（Gradle，无第三方依赖）
│   └── src/main/assets/  # manifest.json、devices.json、fnpocket/（兼容层、服务守护、假 NM、存储桥）
├── releases/             # 签名 APK
├── scripts/              # 可选高级路径：原生分区刷入与设备检测
├── devices/              # 机型配置（whyred / alioth）
├── docs/                 # App 说明、适配指南、Mac 调试指南、截图
└── README.md
```

## 致谢

- [iDroid](https://github.com/tiann/idroid)、[Droidmony](https://github.com/NarYuki/Droidmony)、[PocketNT](https://github.com/everettjf/PocketNT)、[WinDroid](https://github.com/WindySha/WinDroid)：小 APK + 官方源下载 + 用户态运行时的形态参考。
- [100pangci/fnOS-Container-Edition](https://github.com/100pangci/fnOS-Container-Edition)：目录卷、`fnos_bridge`、`perm_access` / `volume_semantics` 兼容层方案（MPL-2.0，相关源码保留原许可头）。
- [飞牛 fnOS ARM 官方下载](https://www.fnnas.com/download-arm)：镜像与 MD5 来源。
- [postmarketOS: Xiaomi Redmi Note 5 Pro](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred))：whyred 主线内核状态依据。

本项目与飞牛、小米官方无关，属非官方社区实验性作品。MIT 许可，详见 [LICENSE](LICENSE)。
