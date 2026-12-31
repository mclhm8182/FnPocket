# FnPocket

**一个几十 KB 的安卓 APK，打开点几下，自动从飞牛官方源下载 fnOS 并在手机上组装、启动后台。**

FnPocket 对标 [iDroid](https://github.com/tiann/idroid)（iOS）、[Droidmony](https://github.com/NarYuki/Droidmony)（鸿蒙）、[PocketNT](https://github.com/everettjf/PocketNT)（Windows）的做法：**安装包本身不含系统本体**，首次启动时从官方服务器按字节区间断点续传拉取系统、校验、本机解包部署，最后一键启动。免刷机、免解锁 Bootloader、不写系统分区，卸载即清理。

## 打开之后是什么体验

1. 安装 `FnPocket-v0.2.0.apk`，打开即自动做设备自检（架构、Android 版本、内核、内存、可用存储），折叠成一行结果，点开看明细。
2. 在「飞牛账户」填用户名（默认 `admin`）和密码，密码默认已随机生成 12 位；进入后台时自动填入登录框。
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

## 实测记录（2026-12-31，v0.2.0）

沙箱没有 KVM 和 GPU，用 Android 9（API 28）x86_64 虚拟机（1080×2160、4 GB 内存、12 GB 数据区，分辨率与密度对齐红米 Note 5）装了 v0.2.0：

| 节点 | 截图 | 结果 |
|---|---|---|
| 安装前配置 | [10-main-account.png](docs/screenshots/10-main-account.png) | 自动随机生成 12 位密码，自检折叠为一行，整页一屏放下 |
| 权限与保活 | [11-permissions-keepalive.png](docs/screenshots/11-permissions-keepalive.png) | 点「开启」后 `FnService` 以 `isForeground=true` 常驻，状态栏出现通知图标，状态变「已开启」 |
| 一键安装 | [12-install-progress.png](docs/screenshots/12-install-progress.png) | 官方源区间下载，25 秒到 20%（399 / 1949 MiB），按钮置灰防重复点 |
| 运行日志 | [13-log.png](docs/screenshots/13-log.png) | 时间戳 + 级别 + 内容，刷新 / 导出并分享 / 清空 |
| 导出分享 | [14-log-share.png](docs/screenshots/14-log-share.png) | 唤起系统分享面板，同时落盘 `Android/data/com.fnpocket.installer/files/Download/logs/fnpocket-log-*.txt` |
| 登录页自动填充 | [15-login-autofill.png](docs/screenshots/15-login-autofill.png) | 在宿主 proot + qemu-aarch64 拉起的真实 fnOS 登录页上验证填充脚本：空框自动填好，用户改过的内容不会被覆盖 |
| 局域网访问 | 文本实测 | 宿主 `http://<LAN IP>:5666/` 与伪造 Host 头均返回 200，`nginx` 监听 `0.0.0.0:5666`，无 Host 白名单 |
| 管理员账户 | 文本实测 | 用官方 rootfs 验证 `useradd -u 1000 -g 1000` + `chpasswd` 可在 PRoot 内建好 fnOS 管理员（uid 1000 即首位超级管理员），哈希为 yescrypt |

**必须如实说明的两点**：

- 目前「安装完成」只到 **nginx 返回 fnOS 登录页** 这一步。fnOS 的登录与业务接口依赖 `postgresql` + `accountsrv` + `security_service` 等后端，这套服务由 systemd 拉起，而 PRoot 里没有 systemd；实测 `postgres` 在 PRoot 下会因为解析自身可执行路径失败而退出（`could not locate my own executable path`）。所以**登录进桌面这一关还没打通**，局域网其他设备能打开登录页，但同样进不去。下一步需要把这几个后端服务在启动脚本里单独拉起并适配。
- 模拟器是 x86_64，内置 PRoot 是 arm64 二进制，安装后的启动链只能在 arm64 真机（如红米 Note 5）上验证；安卓 8/9 原厂 WebView 常低于 Chromium 80，打开后台前先更新「Android System WebView」。

## 目录结构

```text
FnPocket/
├── app/                  # 安卓端向导式一键安装器（Gradle，无第三方依赖）
│   └── src/main/assets/  # manifest.json（官方源区间）与 devices.json
├── releases/             # 签名 APK：FnPocket-v0.2.0.apk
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
