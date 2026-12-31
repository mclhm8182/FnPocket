# FnPocket

**一个几十 KB 的安卓 APK，打开点几下，自动从飞牛官方源下载 fnOS 并在手机上组装、启动后台。**

FnPocket 对标 [iDroid](https://github.com/tiann/idroid)（iOS）、[Droidmony](https://github.com/NarYuki/Droidmony)（鸿蒙）、[PocketNT](https://github.com/everettjf/PocketNT)（Windows）的做法：**安装包本身不含系统本体**，首次启动时从官方服务器按字节区间断点续传拉取系统、校验、本机解包部署，最后一键启动。免刷机、免解锁 Bootloader、不写系统分区，卸载即清理。

## 打开之后是什么体验

1. 安装 `FnPocket-v0.6.3.apk`，打开即自动做设备自检（架构、Android 版本、内核、内存、可用存储、电量、运行环境），折叠成一行结果，点开每条都写明「要求」和「当前」，用 ✓ 通过 / ! 提醒 / ✕ 不通过 标出。
2. 在「飞牛账户」填用户名（默认 `admin`）和密码，密码默认已随机生成 12 位；首次进入会先过 fnOS 初始化向导（设备名、管理员、密码、协议），这些都由 App 按预设自动填好并提交，之后落到登录页自动填入。
3. 「存储空间」会读出手机当前可用空间，用滑动条选预留上限（默认 8 GB，从 4 GB 起按 4/8/16/32 GB 排列；手机空间更大时档位自动扩展到 64 / 128 / 256 / 512 GB，超出手机可用空间的档位置灰不可选，刻度文字与滑块停靠点一一对准）；安装时即建好 `vol1/1000` 目录并写入配额，进系统就是现成的「存储空间 1」。
4. 在「运行权限」把各项点成绿色：通知权限、后台保活（前台服务 + 唤醒锁）、电池优化不限制、手机存储共享（Android 11+ 给「所有文件访问」权限），锁屏后容器不掉线，手机相册/下载也挂进飞牛。
5. 点「一键安装 fnOS」：检查镜像 → 下载 → 校验 → 解包 → 适配 Android → 拉起 PRoot 容器，完成后自动打开内嵌 WebView 进入后台；也可「导入本地系统包」。同一局域网的其他设备访问 `http://<手机IP>:5666`。
6. 装好之后 FnPocket 外壳仍是这台 NAS 的“系统外设置面板”：随时回到 App 就能看到状态、存储空间滑块（拖动即时改容量，不用重装）、运行权限、设备检查、局域网地址与日志；飞牛后台的 WebView 右下角还有一个悬浮「设置」按钮，点开可选「返回 FnPocket 设置 / 刷新页面 / 复制局域网地址 / 查看运行日志」，不用退出系统也能回到外壳。
7. 「飞牛账户」卡片带「复制账号」「复制密码」；装好后还有「复制登录信息（地址 · 账号 · 密码）」一键复制完整登录信息，粘给电脑或另一台手机就能登录这台 NAS。
8. 下载阶段进度条显示百分比、已下载/总大小和「剩余约 X 分 Y 秒」（按实时速度滑动平均估算）；下载完成后系统包放在手机**「Download/FnPocket/fnos-rootfs.bin」**（公共下载目录，文件管理器可见），再次安装/重装时先做哈希校验再直接复用，不必重新下载；没有存储权限时自动回退到 App 私有缓存。也可以点「导入本地系统包」直接从 Download 里选这个文件。
9. 底部「查看日志」随时看运行记录，出错时「导出并分享」一键把 App 日志和容器输出发给开发者。

## 为什么 APK 可以这么小

飞牛 [官方 ARM 下载页](https://www.fnnas.com/download-arm) 提供 1.2.1011 的 UEFI ARM ISO，公开直链在 `thunder.liveupdate.fnnas.com:8080`，免鉴权、支持 HTTP Range 续传。这份 ISO 里的 `TRIMFS.TGZ` 就是完整的 Debian 系 fnOS 根文件系统，位于固定字节区间：

| 项 | 值 |
|---|---|
| 官方文件 | `fnos_Mainland-PE_arm_1.2.1011_armsr_3133.iso` 内的 `TRIMFS.TGZ` |
| 字节起点 | `1153030144`（LBA 563003） |
| 大小 | `2043786507` 字节（1.95 GiB） |
| MD5 | `f627526009d1e6339365cd9508158da0` |
| 实测下载 | 16.2 秒，约 126 MB/s，gzip 完整性通过 |

所以 APK 只下需要的 1.95 GiB，不必下载整盘 2.98 GiB ISO，也不必把系统塞进安装包。默认清单在 [manifest.json](app/src/main/assets/manifest.json)，可在 App 内改成自建分发地址。

## 设备要求与适配目标

最低门槛：**arm64-v8a、Android 8.0（API 26）、内存 ≥ 3 GiB、可用存储 ≥ 8 GiB**（= 仍需下载的系统镜像 2 GiB + 解压约 6 GiB；已下载可复用旧包时只需 6 GiB）。再加所选预留配额后是推荐值（默认 8 GB 配额 → 建议 16 GiB），放不下时只给 `!` 提醒、不阻断安装；物理空间不够才判 `✕`。首个验证目标是红米 Note 5（`whyred`，骁龙 636，aarch64 + 主线内核 7.2），目标是按"通用 rootfs + 分层适配"逐步覆盖大部分 arm64 安卓机。

**免 Root 的实现**：APK 内置 [PRoot](https://proot-me.github.io/) 用户态运行时（约 390 KB），用 `ptrace` 在普通 App 进程里模拟 `chroot`、`mount --bind` 与 UID 0，同时改写 fnOS 网关配置（`network_gateway_setting.conf`）让 nginx 听 5665，对外 5666 由存储元数据桥监听并转发，避开 App 无权绑定的 80/443。这与 iDroid 用 `seccomp` 在用户态扮演 XNU、Droidmony 用运行时接管 Linux 系统调用属于同一类机制：不碰系统分区、不解锁 BL、不需要 Root 或 Shizuku，卸载 App 即清理。

需要如实说明的边界：PRoot 运行在 App 的 UID 与沙盒内，无法执行真实内核级挂载、磁盘管理、Docker 和硬件直通；存储空间用 rootfs 内的目录卷 + 元数据桥模拟（见下），手机没有网口、USB 多为 2.0，外挂硬盘、4K 转码和通话短信也受硬件与内核限制。

## 存储空间怎么解决的（v0.4.0）

调研过的移植项目里，存储方案分三类：

| 项目 | 做法 | 对免 Root 的 FnPocket 是否可行 |
|---|---|---|
| K40-fnOS | 刷机时单独切一个 `fnos_vol` GPT 分区，系统直接挂真实块设备 | 否，要解锁 BL + 刷机分区 |
| 飞牛社区 `scsi_debug` 帖子 | 加载内核模块造虚拟 SCSI 盘再 mkfs/LVM | 否，需要内核模块与 root |
| PocketNT（Windows）/ iDroid（iOS） | 授权后把手机存储挂成 `D:` 盘 / 共享目录 | 可行思路：bind 挂载手机目录 |
| 100pangci/fnOS-Container-Edition | 目录卷 + `fnos_bridge` 元数据桥 + `perm_access` / `volume_semantics` 兼容层 + 库登记 | 可行，本项目采用这一路线并补上目录到文件管理的完整打通 |

具体实现（APK 自带，随安装部署进 rootfs）：

- **预置目录卷**：安装阶段就在 rootfs 建好 `/vol1/1000/.@#local/trash` 与 `/vol1/1000/手机存储`；卷声明 `volumes.json` 写入名称、`/vol1`、固定 UUID 与用户滑动选择的容量上限（`quotaGb`）。首次启动 `fnpocket-init.sh` 自动修正属主/权限，并向 fnOS 的 PostgreSQL `trim` 库登记 `mount` 与 `user_storage`。
- **存储元数据桥** `fnos_bridge`（Python 回环代理，监听 5666 → 上游 nginx 5665）：登录后按单管理员（uid 1000）补齐主体，合成 `stor.listStor`、`stor.calcSpace` 等响应，容量按 `quotaGb` 与目录实际占用计算，所以存储页显示的是用户选的 8 GB 上限。
- **挂载表与权限兼容层**：`libfnpocket-compat.so` 把 `/proc/self/mountinfo` 重定向到带 `/vol1` 挂载行的副本，并覆盖 `is_on_root_partition()`（否则 PRoot 里 `/vol1` 与 `/` 同设备被当成系统盘，新建文件夹报「无效的操作」）；`perm_access.so` 接管 trimfs magic `faccessat`，`volume_semantics.so` 接管回收站 `unlinkat` 负 dirfd。
- **手机存储共享**：启动脚本把手机 `/storage/emulated/0`（或 `/sdcard`）`bind` 到 `/vol1/1000/手机存储`，Android 11+ 在 App 里点一下「手机存储共享」授「所有文件访问」权限；飞牛文件管理 → 我的文件 → 手机存储里就是手机真实相册（DCIM/Camera）、下载等目录，可直接读写。容量统计会跳过该目录，不占卷配额。
- **桌面图标**：v0.5.0 改为 Android 8+ 自适应图标（背景纯色 `#1D4ED8` + 透明前景 PNG，各密度 108~432 px），并设置 `roundIcon`，MIUI 等圆形图标桌面按圆形裁切，不再出现“方形图标套进圆框”。
- **应用中心与手动安装**：`trim_app_center` 随栈启动，容器内同步 DNS 后应用中心可正常加载官方 17 个与社区 800+ 应用并下载安装；「手动安装」可从电脑上传，也可「从 NAS 添加」直接在手机存储目录里选 `.fpk`，走 fnOS 的未验证应用确认与包校验流程。**第三方 FPK 已实测跑通**：从 GitHub 下载的 FnVista（飞牛视野）1.2.49 通过应用中心「手动安装 → 从 NAS 添加 → 手机存储」完成安装、启动并正常工作（见下）。

## 实测记录（2026-12-31，v0.4.0）

沙箱没有 GPU，用宿主 x86_64 + qemu-aarch64 拉起官方 fnOS 1.2.1011 arm64 rootfs，验证 v0.4.0 的整套启动链与可用性；带手机存储的测试用 `/tmp/fnpocket-test/phonesd` 模拟手机 `/sdcard`（内含 `DCIM/Camera/IMG_0001.jpg`、`Download/` 下的 `.fpk`）：

| 节点 | 截图 | 结果 |
|---|---|---|
| 登录页 | [20-fnos-login.png](docs/screenshots/20-fnos-login.png) | 初始化向导完成后跳 `/login`，页头已显示设备名 `FnPocket` |
| 登录进桌面 | [21-fnos-desktop.png](docs/screenshots/21-fnos-desktop.png) | `admin` + 装前设定密码登录成功，图标、资源栏、欢迎弹窗正常，存储空间 1 已就绪 |
| 设备信息 | [22-fnos-device.png](docs/screenshots/22-fnos-device.png) | 设备名 `FnPocket`、fnOS `1.2.1011`、CPU 5 核、内存 9 GB、系统盘 118.52 GB（沙箱宿主值） |
| 网络设置 | [23-fnos-network.png](docs/screenshots/23-fnos-network.png) | 网口1 `eth0` 已连接，DHCP、IPv4 地址/掩码/网关/DNS、MAC、MTU 1500 |
| 硬件和电源 | [24-fnos-hardware.png](docs/screenshots/24-fnos-hardware.png) | 硬件加速页正常打开；沙箱无 GPU，硬解与 AI 加速为关闭状态 |
| 资源管理 | [25-fnos-monitor.png](docs/screenshots/25-fnos-monitor.png) | 运行状态页实时显示 CPU、内存、网络收发、硬盘读写 |
| 存储空间管理 | [26-fnos-storage.png](docs/screenshots/26-fnos-storage.png) | **存储空间 1 正常 Basic，容量 379.36 MB / 8 GB，剩余 7.63 GB**，容量上限即装前滑动选择的 8 GB |
| 文件管理 | [27-fnos-files.png](docs/screenshots/27-fnos-files.png) | 不再提示「请先创建存储空间」，我的文件下列出 `测试目录` 与 `手机存储`，可新建/删除/回收站 |
| 手机存储共享 | [28-fnos-phone-files.png](docs/screenshots/28-fnos-phone-files.png) | 进入 `手机存储` 看到手机真实目录 `DCIM`、`Download` |
| 手机相册 | [29-fnos-phone-dcim.png](docs/screenshots/29-fnos-phone-dcim.png) | 逐层进入 `DCIM/Camera`，直接看到手机里的 `IMG_0001.jpg` 并可下载/编辑 |
| 应用中心 | [30-fnos-appcenter.png](docs/screenshots/30-fnos-appcenter.png) | 应用列表正常加载：飞牛官方 17 个（影视/相册/音乐等）+ 社区 800+，均可点安装 |
| 应用商店安装 | [31-fnos-app-installed.png](docs/screenshots/31-fnos-app-installed.png) | 商店下载并安装「文本编辑器」成功，已安装页显示 启用（另含向导装的相册/影视/Python 3.12） |
| 手动安装入口 | [32-fnos-manual-install.png](docs/screenshots/32-fnos-manual-install.png) | 手动安装弹窗显示目标存储空间 1 与「从电脑上传 / 从 NAS 添加」 |
| 从手机选 fpk | [33-fnos-manual-phone-fpk.png](docs/screenshots/33-fnos-manual-phone-fpk.png) | 「从 NAS 添加」的 fpk 选择器进入 `手机存储/Download` 列出 fpk 文件，选中后走未验证应用确认与包校验 |
| 局域网访问 | [34-fnos-lan-desktop.png](docs/screenshots/34-fnos-lan-desktop.png) | 用手机网卡 IP `http://<LAN IP>:5666`（而非 127.0.0.1）打开并登录成功，同网段设备同样可行 |
| 第三方 FPK 安装 | [36-fnos-thirdparty-install.png](docs/screenshots/36-fnos-thirdparty-install.png) | 手动安装 GitHub 下载的 `FnVista-1.2.49.fpk`（archive 1.1 MB），过未验证确认「同意」与安装说明「下一步」后进入安装中 55% |
| 已安装列表 | [35-fnos-appcenter-installed.png](docs/screenshots/35-fnos-appcenter-installed.png) | 应用中心「已安装」出现飞牛视野（带图标与「打开」），与 Python 3.12、文本编辑器、相册、影视并列 |
| 第三方应用界面 | [37-fnos-fnvista-ui.png](docs/screenshots/37-fnos-fnvista-ui.png) | 点桌面「飞牛视野」图标打开其设置界面：Current Wallpaper 显示今日 Bing 图，「Daily Picks」有 7 张回填的 4K 图 |
| 桌面壁纸已更换 | [38-fnos-wallpaper-desktop.png](docs/screenshots/38-fnos-wallpaper-desktop.png) | 桌面背景已被 FnVista 换成当天 Bing 壁纸（「再见，2026！」大本钟跨年图），桌面出现飞牛视野图标；容器重启后重新登录应用仍在并自动启动 |

**如实说明的边界与未完成项**：

- 存储空间 1 是 rootfs 内的目录卷（占用手机内部存储 App 数据区）+ 元数据桥，不是真实块设备：`存储空间管理` 里点「创建存储空间」走 LVM/mkfs 仍不可行，默认卷由安装阶段预置并可在装前用滑动条改容量，进系统即用。
- 第三方 FPK 的安装与运行已实测通过（FnVista 1.2.49：安装 → 启动 → UI → 桌面壁纸实际生效）。过程中定位并修掉两个 PRoot 兼容问题（v0.4.1）：
  - 旧版 proot 5.1.0（仅早期测试沙箱使用，真机 APK 内置的是 Termux proot 5.1.107.107）在 `fork/exec` 安装脚本时报 `bad address`，换用与真机一致的 5.1.107 后不再出现；
  - proot 5.1.107 的 fake_id0 会把 `SO_PEERCRED` 对端 uid 改写成 postgres 自己的假 uid（105），导致 `trim_sac` 启动即 panic（登录后应用中心 `502 /sac/rpcproxy`）。`libfnpocket-compat.so` 新增 `getsockopt` 钩子，在 postgres 进程内把 `SO_PEERCRED` 还原为 uid/gid 0，`trim_sac` 恢复常驻。
- FnVista 的运行日志显示它正常抓取 Bing 每日壁纸、生成缩略图并同步到桌面，但「插入自定义壁纸行」有一处警告（写入 trim_sac 数据库的自定义壁纸行）；桌面壁纸经文件同步已生效，不依赖该行。依赖 cron 的定时自动更新取决于容器内是否有 cron 守护（PRoot 下没有 systemd/cron，需应用自身看门狗或后续补一个轻量 cron 调度）。
- 上面的实测跑在宿主 x86_64 + qemu-aarch64，沙箱内没有 Android 与 arm64 内核；APK 在 arm64 真机（红米 Note 5）上的完整安装链仍需真机复测。真机需授予「所有文件访问」权限后手机存储才可读写；Android 8/9 原厂 WebView 低于 Chromium 80 时先更新 WebView。
- 少数非关键接口（`mountmgr.task.list`、`liveupdate.check`）在无磁盘/离线环境下会返回错误，不影响桌面、设置、存储与文件管理使用。

## 构建与调试（GitHub Actions）

在 Mac 上连红米真机调试的完整步骤见 [docs/MAC-DEV.md](docs/MAC-DEV.md)。

真机链路跑通之前只做**调试构建**，不发布 Release、不打 tag：`.github/workflows/android.yml` 在推送到 `master`/`main` 或手动触发（Actions → Android CI → Run workflow）时，自动跑单元测试并编译 APK，产物挂在对应运行记录的 **Artifacts** 里：

- `FnPocket-debug-apk-<运行号>`：APK，文件名 `FnPocket-v0.6.3-b27-run<N>.apk`，签名沿用手机上的调试签名（见下），可以直接覆盖旧版本安装；
- `FnPocket-test-report-<运行号>`：单元测试报告（失败时可下载查看）。

签名密钥不再进仓库，改为存到仓库的 Actions Secret：在仓库 `Settings → Secrets and variables → Actions → New repository secret` 新建 `FNPOCKET_KEYSTORE_B64`，值是本地 `fnpocket-release.jks` 的 base64（macOS：`base64 -i fnpocket-release.jks | tr -d '\n'`；Linux：`base64 -w0 fnpocket-release.jks`）。工作流会在编译前把它还原成 `fnpocket-release.jks`，因此产出的 APK 与本地构建同签名、可覆盖安装；没配 Secret 时会退回 debug 签名并给出警告，只能全新安装。

本地等效命令：

```bash
./gradlew testReleaseUnitTest assembleRelease
```

## 目录结构

```text
FnPocket/
├── app/                  # 安卓端向导式一键安装器（Gradle，无第三方依赖）
│   └── src/main/assets/  # manifest.json、devices.json、fnpocket/（兼容层、服务守护、假 NM、存储桥）
├── releases/             # 签名 APK：FnPocket-v0.6.3.apk
├── scripts/              # 可选高级路径：原生分区刷入与设备检测
├── devices/              # 机型配置（whyred / alioth）
├── docs/                 # App 说明、适配指南、路线图、图标候选
└── README.md
```

## 参考与致谢

- [iDroid](https://github.com/tiann/idroid)、[Droidmony](https://github.com/NarYuki/Droidmony)、[PocketNT](https://github.com/everettjf/PocketNT)、[WinDroid](https://github.com/WindySha/WinDroid)：小 APK + 官方源下载 + 用户态运行时的交互与分发形态参考。
- [飞牛 fnOS ARM 官方下载](https://www.fnnas.com/download-arm)：fnOS 1.2.1011 镜像与 MD5 来源。
- [100pangci/fnOS-Container-Edition](https://github.com/100pangci/fnOS-Container-Edition)：目录卷、fnos_bridge、perm_access / volume_semantics 兼容层方案（MPL-2.0，相关源码保留原许可头）。
- [qwer1234-1234/K40-fnOS](https://github.com/qwer1234-1234/K40-fnOS)：刷机独立分区方案（本项目未采用，仅作存储方案对比）。
- [postmarketOS: Xiaomi Redmi Note 5 Pro (xiaomi-whyred)](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred))：whyred 主线内核状态依据。

本项目与飞牛、小米、华为、微软、苹果官方无关，属于非官方社区实验性作品。MIT 许可，详见 [LICENSE](LICENSE)。
