# FnPocket

**一个几十 KB 的安卓 APK，打开点几下，自动从飞牛官方源下载 fnOS 并在手机上组装、启动后台。**

FnPocket 对标 [iDroid](https://github.com/tiann/idroid)（iOS）、[Droidmony](https://github.com/NarYuki/Droidmony)（鸿蒙）、[PocketNT](https://github.com/everettjf/PocketNT)（Windows）的做法：**安装包本身不含系统本体**，首次启动时从官方服务器按字节区间断点续传拉取系统、校验、本机解包部署，最后一键启动。免刷机、免解锁 Bootloader、不写系统分区，卸载即清理。

## 打开之后是什么体验

1. 安装 `FnPocket-v0.3.1.apk`，打开即自动做设备自检（架构、Android 版本、内核、内存、可用存储），折叠成一行结果，点开看明细。
2. 在「飞牛账户」填用户名（默认 `admin`）和密码，密码默认已随机生成 12 位；首次进入会先过 fnOS 初始化向导（设备名、管理员、密码、协议），这些都由 App 按预设自动填好并提交，之后落到登录页自动填入。
3. 在「运行权限」把三项点成绿色：通知权限、后台保活（前台服务 + 唤醒锁）、电池优化不限制，锁屏后容器不掉线。
4. 点「一键安装 fnOS」：检查镜像 → 下载 → 校验 → 解包 → 适配 Android → 拉起 PRoot 容器，完成后自动打开内嵌 WebView 进入后台；也可「导入本地系统包」。同一局域网的其他设备访问 `http://<手机IP>:5666`。
5. 底部「查看日志」随时看运行记录，出错时「导出并分享」一键把 App 日志和容器输出发给开发者。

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

最低门槛：**arm64-v8a、Android 8.0、内存 ≥ 3 GiB、可用存储 ≥ 6 GiB**。首个验证目标是红米 Note 5（`whyred`，骁龙 636，aarch64 + 主线内核 7.2），目标是按"通用 rootfs + 分层适配"逐步覆盖大部分 arm64 安卓机。

**免 Root 的实现**：APK 内置 [PRoot](https://proot-me.github.io/) 用户态运行时（约 390 KB），用 `ptrace` 在普通 App 进程里模拟 `chroot`、`mount --bind` 与 UID 0，同时改写 fnOS 网关配置（`network_gateway_setting.conf`）把 HTTP 留在高位端口 5666、HTTPS 挪到 15667，避开 App 无权绑定的 80/443 与 443。这与 iDroid 用 `seccomp` 在用户态扮演 XNU、Droidmony 用运行时接管 Linux 系统调用属于同一类机制：不碰系统分区、不解锁 BL、不需要 Root 或 Shizuku，卸载 App 即清理。

需要如实说明的边界：PRoot 运行在 App 的 UID 与沙盒内，无法执行真实内核级挂载、磁盘管理、Docker 和硬件直通；手机没有网口、USB 多为 2.0，外挂硬盘、4K 转码和通话短信也受硬件与内核限制。

## 实测记录（2026-12-31，v0.3.0）

沙箱没有 GPU，用宿主 x86_64 + qemu-aarch64 拉起官方 fnOS 1.2.1011 arm64 rootfs，验证 v0.3.0 的整套启动链与可用性（安装前配置、权限、日志几屏见 v0.2.0 记录）：

| 节点 | 截图 | 结果 |
|---|---|---|
| 登录页 | [20-fnos-login.png](docs/screenshots/20-fnos-login.png) | 初始化向导完成后跳 `/login`，页头已显示设备名 `FnPocket` |
| 登录进桌面 | [21-fnos-desktop.png](docs/screenshots/21-fnos-desktop.png) | `admin` + 装前设定密码登录成功，图标、资源栏、欢迎弹窗正常 |
| 设备信息 | [22-fnos-device.png](docs/screenshots/22-fnos-device.png) | 设备名 `FnPocket`、fnOS `1.2.1011`、CPU 5 核、内存 9 GB、系统盘 118.52 GB、网口 IPv4/MAC 正常 |
| 网络设置 | [23-fnos-network.png](docs/screenshots/23-fnos-network.png) | 网口1 `eth0` 已连接，DHCP、IPv4 地址/掩码/网关/DNS、MAC、1 Gb/s 半双工 MTU 1500 全部读出 |
| 硬件和电源 | [24-fnos-hardware.png](docs/screenshots/24-fnos-hardware.png) | 硬件加速页正常打开；沙箱无 GPU，视频硬解与 AI 推理加速为关闭状态（如实反映无受支持显卡） |
| 资源管理 | [25-fnos-monitor.png](docs/screenshots/25-fnos-monitor.png) | 运行状态页实时显示 CPU、内存 5.57 GB / 65%、网络收发、硬盘读写与硬盘列表 |
| 局域网访问 | [26-fnos-lan-desktop.png](docs/screenshots/26-fnos-lan-desktop.png) | 用手机网卡 IP `http://<LAN IP>:5666`（而非 127.0.0.1）打开并登录成功，同网段其他设备同样可行 |
| 管理员账户 | 文本实测 | 初始化向导创建首位超级管理员：`/etc/passwd` 中 `admin:x:1000:1001::/home/admin:/bin/bash`（uid 1000），登录用它和装前密码 |

### 登录打通做了什么（v0.3.0 新增）

- **PRoot 兼容层** `libfnpocket-compat.so`：PRoot 下 glibc 的 `statx`/`access` 会被误判 ENOENT（`postgres` 因此报 `could not locate my own executable path` 退出），兼容层接管 `readlink(/proc/self/exe)`、`access/faccessat`、`statx`，并用 `FNPOCKET_SELF_EXE` 告知 postgres 自身路径。
- **数据库独立拉起**：`proot -i 105:116` 以 `postgres` 身份单起 PostgreSQL 15，等 socket 就绪后再起主服务栈。
- **无 systemd 服务守护** `fnpocket-init.sh`：按依赖顺序拉起 `triminit / trim / rpc_broker` → 系统服务（`sysinfo_service`、`network_service`、`filestor_service` 等）→ 账号与安全（`accountsrv`、`security_service`、`trim_sac`、`uploadsrv` 等）→ `trim_connect` → 访问码应答 → `nginx`，每个都带 3 秒重启守护。
- **系统 D-Bus + hostnamed / timedated**：初始化向导写设备名（`appcgi.sysinfo.initHostName`）和系统时间设置都依赖这两个小服务。
- **假 NetworkManager** `fake_nm.py`：PRoot 下真实 NM 的 netlink 走不通（`g_assert(!nle)`），改为内置 python3-dbus 的 D-Bus 服务，按 `/sys/class/net` 与 ioctl 现读网卡、IP、掩码、网关、DNS、MAC，`network_service` 通过 libnm 正常读到网络配置。
- **首次向导自动化**：`WebUiActivity` 识别 `/system` 页面，按「设备名称 → 管理员 → 密码 → 勾协议 → 开始 NAS 之旅 → 进入 fnOS」自动填好并提交。

**仍然如实说明的边界**：

- 上面的实测跑在宿主 x86_64 + qemu-aarch64，沙箱内没有 Android 与 arm64 内核；APK 在 arm64 真机（红米 Note 5）上的完整安装链仍需真机复测，`proot -i`、systemd 小服务在 Termux PRoot 下的表现以真机为准。
- PRoot 里建不了存储空间（需要真实磁盘与 mount），文件管理会提示「请先创建存储空间」；设备管理、设置、资源监控、日志这些不依赖存储池的功能已可用。手机本身也没有可格式化的空闲磁盘。
- 模拟器为 x86_64 时内置 PRoot 是 arm64，安装后的启动链要在 arm64 真机上验证；安卓 8/9 原厂 WebView 常低于 Chromium 80，打开后台前先更新「Android System WebView」。
- 少数非关键接口（`mountmgr.task.list`、`liveupdate.check` 检查更新）在无磁盘/离线环境下会返回错误，不影响桌面与设置使用。

## 目录结构

```text
FnPocket/
├── app/                  # 安卓端向导式一键安装器（Gradle，无第三方依赖）
│   └── src/main/assets/  # manifest.json、devices.json、fnpocket/（兼容层、服务守护、假 NM）
├── releases/             # 签名 APK：FnPocket-v0.3.1.apk
├── scripts/              # 可选高级路径：原生分区刷入与设备检测
├── devices/              # 机型配置（whyred / alioth）
├── docs/                 # App 说明、适配指南、路线图、图标候选
└── README.md
```

## 参考与致谢

- [iDroid](https://github.com/tiann/idroid)、[Droidmony](https://github.com/NarYuki/Droidmony)、[PocketNT](https://github.com/everettjf/PocketNT)、[WinDroid](https://github.com/WindySha/WinDroid)：小 APK + 官方源下载 + 用户态运行时的交互与分发形态参考。
- [飞牛 fnOS ARM 官方下载](https://www.fnnas.com/download-arm)：fnOS 1.2.1011 镜像与 MD5 来源。
- [postmarketOS: Xiaomi Redmi Note 5 Pro (xiaomi-whyred)](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred))：whyred 主线内核状态依据。

本项目与飞牛、小米、华为、微软、苹果官方无关，属于非官方社区实验性作品。MIT 许可，详见 [LICENSE](LICENSE)。
