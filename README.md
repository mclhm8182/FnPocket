<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="FnPocket" width="96" height="96">
</p>

<h1 align="center">FnPocket</h1>

<p align="center">
  在安卓手机上以普通 App 运行飞牛 fnOS。<br>
  不刷机，不 Root，不是虚拟机。
</p>

<p align="center">
  <a href="README.en.md">English</a> ·
  <a href="#快速开始">快速开始</a> ·
  <a href="#能做什么">能做什么</a> ·
  <a href="#工作原理">工作原理</a> ·
  <a href="#文档">文档</a> ·
  <a href="#许可">许可</a>
</p>

---

FnPocket 把飞牛 fnOS 作为一台“装在 App 里的 NAS”跑在安卓手机上。装一个几百 KB 的 APK，点一下，它自己从飞牛官方源下载系统根文件系统，在手机上解包，再交给内置的 PRoot 用户态运行时拉起来——桌面、存储空间、文件管理都能用。

## 截图

| 截图 | 内容 |
| --- | --- |
| <img src="docs/screenshots/47-apk-main-v0.7.275.png" width="240"> | **主界面（手机端，v0.7.275）** — 飞牛账户（随机密码可一键复制）、存储空间滑块与运行权限；底部有版本号、检测更新与仓库链接 |
| <img src="docs/screenshots/48-apk-device-check-v0.7.275.png" width="220"> | **设备检查展开（手机端，v0.7.275）** — 处理器、系统版本、内核、内存、存储、电量与运行环境逐项列出要求与当前值，不满足的项会写明原因 |
| <img src="docs/screenshots/46-fnos-desktop-phone.png" width="300"> | **fnOS 桌面（真机竖屏）** — 装好后进入的飞牛桌面，状态栏与顶部资源条都在 |
| <img src="docs/screenshots/26-fnos-storage.png" width="420"> | **存储空间（容器内）** — 卷容量就是安装前滑块选的 8 GB |
| <img src="docs/screenshots/27-fnos-files.png" width="420"> | **文件管理（容器内）** — 含挂进「手机存储」的相册与下载目录 |
| <img src="docs/screenshots/28-fnos-phone-files.png" width="420"> | **手机存储（容器内）** — 文件管理里直接看到手机的相册与下载目录 |

前两张取自 v0.7.275 在安卓模拟器中的界面，用来展示当前 App 形态；其余取自真机 App 与开发环境（qemu 拉起官方 rootfs），真机当前实际能用哪些以状态表为准。全部截图见 [docs/screenshots](docs/screenshots)。

## 能做什么

- **普通 App，不刷机不 Root。** 全部跑在 App 沙盒里，安卓系统与数据不受影响；卸载即清理。
- **安装包只有几百 KB。** 系统本体不在包里，首次启动按固定字节区间从官方源下载 `TRIMFS.TGZ`（1.95 GiB，可断点续传、带 MD5 校验），不必下整盘 ISO；也可导入本地已下载的系统包。
- **装完就是一台 NAS。** 自动进入内嵌 WebView 的 fnOS 桌面，账号密码自动填好；同一局域网的电脑、手机访问 `http://<手机IP>:5666` 也能登录。
- **应用中心能装应用。** 点安装后自动下载并解密官方 FPK、解包、注册应用账号与桌面入口，装完出现在「已安装」列表和桌面；支持上传本地 `.fpk`，卸载后重装也走通了。
- **存储空间一滑就定。** 4 GB 起按 4/8/16/32 GB 档位选，大空间手机自动扩展档位，装好还能即时改容量。授权「所有文件访问」后，手机相册与下载目录出现在「文件管理 → 手机存储」。
- **系统外的设置面板。** 回到 App 就能自检、改权限、改容量、看局域网地址、一键导出日志；底部有版本号、检测更新入口与仓库链接（检测更新需能访问 GitHub）。界面跟随系统深浅色，悬浮「设置」按钮可拖动贴边。

## 还不能做的

- **Docker、硬件转码、真实磁盘管理。** PRoot 是用户态运行时，没有内核级挂载和硬件直通；存储空间是目录卷，容量只是配额，`创建存储空间`（LVM/mkfs）走不通，默认卷已预置好。
- **应用「打开」进主界面。** 应用中心能装应用，但点「打开」进入应用主界面还不行（卡在 fnOS 原生 OAuth/TRPC），手机客户端详情页也没有「打开」按钮；安装进度框可能停在 0%，实际已装好，关掉弹框即可。
- **WiFi 类型显示不对。** 手机真实的无线网卡被显示成有线网口；0.7.58 起 CPU、内存、设备名、设备 ID 都能正常显示。
- **把文件下载到其它设备失败。** 文件管理能浏览、能看手机存储，但点下载到电脑或另一台手机时失败，未修。
- **主力机日用。** 只在一台红米 Note 5 Pro 上实测过，4 GB 内存机型属于勉强能跑；冷启动约 80 秒、进桌面后图标约 20 秒（eMMC + PRoot 的底盘开销，UFS 新机会明显更快）；不要在里放重要数据。

## 工作原理

手机和飞牛 NAS 都是 arm64，指令原样执行，不经过 QEMU 或 Box64；只换掉内核那一层：系统调用与挂载由 PRoot 在普通 App 进程里模拟，其余照常跑官方系统。

- **PRoot 顶替 `chroot`。** 用 `ptrace` 模拟 `chroot`、`mount --bind` 与 UID 0。网关改听 5665，对外 5666 由存储元数据桥转发，绕开 App 无权绑定的 80/443。
- **补上 Android 缺的系统调用。** Android 没有 System V 共享内存，`libfnpocket-compat.so` 用 mmap 共享文件仿真 `shmget/shmat/shmdt/shmctl` 与 `shm_open`，顺带修正 PRoot 下 `/proc/self/exe`、`statx`、`SO_PEERCRED` 的偏差。
- **按依赖顺序拉起服务。** PostgreSQL → `triminit` 建 `trim` 库 → `trim` 建表 → 卷登记 → 其余服务。没有 systemd，由 `fnpocket-init.sh` 守护，3 秒重启保活。
- **目录卷当存储。** rootfs 内的目录卷 + `fnos_bridge` 元数据桥 + 权限兼容层（`perm_access` / `volume_semantics`），容量按滑块配额合成。

## 各项功能到哪一步了

下表以红米 Note 5 Pro（Android 17，arm64）上的逐项点测为准，**其它机型都还没验证过**。这一版能完成下载、校验、解包、启动并登录进 fnOS 桌面，能从应用中心安装应用，能看存储、能在文件管理里浏览手机存储；强杀 App 重开、重启手机、卸载后重装（等同于从零下载、校验、解包、启动）三条路径也都复测通过，后台保活状态会持久化。更早的功能是在 x86_64 宿主机上用 qemu-aarch64 拉起官方 rootfs 验证的。

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| **装系统（下载 / 校验 / 解包 / 启动）** | 可用 | 真机跑通 1.95 GiB 区间下载、MD5 校验、自带 tar 解包、拉起容器 |
| **登录进桌面** | 可用 | v0.7.23 起真机登录通过：admin 主组用 1001、`$1$` 密码哈希、用本地 TFA UDS 服务绕开 PRoot 下的 only-allow-root |
| **桌面与设置** | 可用 | fnOS 桌面、控制面板、个人设置；跟随深浅色、悬浮按钮可拖动贴边；部分面板数值缺失见下 |
| **存储空间** | 可用 | 目录卷，容量按滑块配额合成，装好可改；4 GB / 8 GB 为合成显示值，不是真实 Btrfs 块卷 |
| **文件管理（浏览）** | 可用 | 含手机存储挂载（需授权「所有文件访问」），能看相册与下载目录 |
| **局域网访问** | 可用 | `http://<手机IP>:5666`，与内嵌 WebView 同一后台 |
| **硬件信息** | 基本可用 | 0.7.58 起 CPU / 内存为真实数值，设备名与设备 ID 可显示；WiFi 仍显示为网口 |
| **应用中心（安装）** | 可用 | 官方 FPK 在线下载解密、解包、注册账号与桌面入口，卸载重装闭环；支持上传本地 `.fpk`；进度框可能停在 0% 但已装好 |
| **应用「打开」进主界面** | 不可用（待修） | 卡在 fnOS 原生 OAuth / TRPC，手机客户端详情页暂无「打开」按钮 |
| **检查更新入口** | 可用 | App 底部手动检查新版本，需能访问 GitHub |
| **文件下载到其它设备** | 不可用（待修） | 浏览器里点下载失败 |
| **Docker、硬件转码、真实磁盘管理** | 不支持 | PRoot 无内核级挂载与硬件直通 |


## 要求

应用内的设备自检就按这张表逐项检查，不通过的项会写明差多少。

| 要求 | 说明 |
| --- | --- |
| **处理器** | arm64-v8a（64 位 ARM）。x86_64 只能看界面，跑不起来 |
| **系统** | Android 8.0 及以上（API 26） |
| **内核** | Linux 4.x 起（建议；低于 4 只提醒，可尝试但未验证） |
| **内存** | 最低 3 GiB，建议 4 GiB 以上 |
| **可用存储** | 系统包约 2.0 GiB + 解压约 6 GiB，再加滑块选的预留配额（默认 8 GB） |
| **电量** | 充电中或 ≥ 50%（建议项） |
| **Root** | 不需要；Root / Shizuku 只是可选增强 |

## 快速开始

1. 从 [Releases](https://github.com/mclhm8182/FnPocket/releases) 下载最新 APK 安装并打开（Android 8.0+、arm64-v8a）。APK 只发在 Release 附件里，仓库源码中不再放。
2. 按首屏引导走完三步：
   - **设备自检**：处理器、系统版本、内核、内存、存储、电量，不通过的项直接说明原因。
   - **设好账户与存储**：「飞牛账户」里是用户名密码（默认 `admin`，密码随机 12 位，可复制）；滑块选存储空间；把「运行权限」几项点成绿色。
   - **装系统**：点「一键安装 fnOS」，按字节区间下载 `TRIMFS.TGZ`、校验 MD5、解包、适配、拉起容器。已有镜像可点「导入本地系统包」跳过下载。
3. **进桌面。** 装完自动进入内嵌的 fnOS 桌面，账号密码已自动填好。其他设备访问 `http://<手机IP>:5666`。
4. **之后。** 回到 App 就是系统外的设置面板：改存储容量、看局域网地址、看日志。桌面右下角的悬浮「设置」可返回外壳或刷新页面。

### 出问题时

在 App 里点「查看日志 → 导出并分享」，把导出的文件附到 issue 里。日志包含各服务退出码汇总、端口与 HTTP 探测、账号环境诊断。各版本的改动与踩坑记录见 [docs/APP.md](docs/APP.md)。

### 从源码构建

需要 JDK 17 与 Android SDK（`platforms;android-34`、`build-tools;34.0.0`、`platform-tools`）：

```bash
export FNPOCKET_STORE_PASSWORD='<从密码管理器取>'
export FNPOCKET_KEY_PASSWORD='<从密码管理器取>'
./gradlew testReleaseUnitTest assembleRelease
```

keystore 口令不写在仓库任何文件里；不带这两个环境变量时 Gradle 配置期直接失败。

[.github/workflows/android.yml](.github/workflows/android.yml) 在每次推送时自动跑单测并构建 APK，产物挂在运行记录的 Artifacts 里。签名密钥不进仓库，存在 Actions Secret `FNPOCKET_KEYSTORE_B64`（`fnpocket-release.jks` 的 base64），编译前还原；口令另由 `FNPOCKET_STORE_PASSWORD` / `FNPOCKET_KEY_PASSWORD` 两个 Secret 注入（口令不进仓库）。三者配齐时产物是正式签名，能覆盖安装已装的正式版；缺 keystore 时退回 debug 签名（能装但不能覆盖正式版）；有 keystore 而缺口令时 Gradle 配置阶段直接失败。Mac 上连红米真机的步骤见 [docs/MAC-DEV.md](docs/MAC-DEV.md)。

## 文档

| 文档 | 内容 |
| --- | --- |
| [docs/APP.md](docs/APP.md) | 安装器机制、随 APK 下发的小部件、逐版本排障记录 |
| [docs/DEVICE_PORTING.md](docs/DEVICE_PORTING.md) | 机型适配与设备检查 |
| [docs/MAC-DEV.md](docs/MAC-DEV.md) | 在 Mac 上连真机调试 |
| [docs/screenshots/](docs/screenshots) | 全部截图 |
| [README.en.md](README.en.md) | English |

目录一览：

```text
FnPocket/
├── app/                  # 安卓端向导式安装器（Gradle，无第三方依赖）
│   └── src/main/assets/  # manifest.json、devices.json、fnpocket/（兼容层、服务守护、假 NM、存储桥）
├── releases/             # 已不随仓库分发（仅 .gitkeep）；历次安装包都在 Releases 页
├── scripts/              # 可选高级路径：原生分区刷入与设备检测
├── devices/              # 机型配置（whyred / alioth）
└── docs/                 # 说明、适配指南、Mac 调试、截图
```

## 致谢

- [iDroid](https://github.com/tiann/idroid)、[Droidmony](https://github.com/NarYuki/Droidmony)、[PocketNT](https://github.com/everettjf/PocketNT)、[WinDroid](https://github.com/WindySha/WinDroid)：小 APK + 官方源下载 + 用户态运行时的形态参考。
- [100pangci/fnOS-Container-Edition](https://github.com/100pangci/fnOS-Container-Edition)：目录卷、`fnos_bridge`、`perm_access` / `volume_semantics` 兼容层方案（MPL-2.0，相关源码保留原许可头）。
- [飞牛 fnOS ARM 官方下载](https://www.fnnas.com/download-arm)：镜像区间与 MD5 来源。
- [postmarketOS: Xiaomi Redmi Note 5 Pro](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred))：whyred 主线内核状态依据。

## 法律

FnPocket 是独立的社区项目，与飞牛、小米官方无关，也未获其认可。fnOS、飞牛是飞牛公司的商标，Android 是 Google LLC 的商标。

本仓库不含飞牛的系统本体，也不含其闭源组件：系统根文件系统在首次启动时从飞牛官方服务器下载，遵守飞牛的许可由使用者自行负责。

代码按「现状」提供、不附带任何担保。PRoot 是用户态运行时，兼容性与稳定性都有限，请不要用它存放重要数据或唯一副本。

## 许可

MIT，详见 [LICENSE](LICENSE)。
