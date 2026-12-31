# FnPocket

**在安卓手机上原生运行飞牛 fnOS：先让红米 Note 5（whyred）跑起来，再按 SoC 平台逐步扩展到大部分安卓手机。**

FnPocket 是一个非官方社区项目，目标是让闲置安卓手机变成一台真正能用的飞牛 NAS：不是虚拟机套娃，不是容器，不靠 QEMU 软件模拟，而是把定制内核与飞牛 fnOS 直接写进手机分区，开机即 fnOS，CPU / GPU / 网卡按真实硬件性能运行。

> 当前状态：**早期开发，首个验证目标为 Redmi Note 5 / Note 5 Pro（`whyred`，骁龙 636）**。Redmi K40 系列（`alioth`）作为上游参考机型保留，其内核与 rootfs 移植由 [K40-fnOS](https://github.com/qwer1234-1234/K40-fnOS) 验证，FnPocket 负责把流程收拢成一键化体验并向多机型扩展。

## 为什么选 whyred 当第一个目标

红米 Note 5 是 2018 年的机器，骁龙 636、3/4/6GB 内存、32/64/128GB eMMC，但它的 CPU 是 Kryo 260（ARMv8.0），**硬件与主线内核都是 64 位 aarch64**，正好踩中飞牛 ARM 版的硬门槛——[飞牛 ARM 版只认 64 位 ARM](https://club.fnnas.com/forum.php?action=printable&mod=viewthread&tid=55275)，32 位 armhf 设备连门都进不去。

更关键的是 [postmarketOS 的 whyred 适配](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred)) 已经把主线内核跑到 7.2.15（Nura，基于 `linux-postmarketos-qcom-sdm660`），eMMC、Wi-Fi、3D 加速、屏幕触摸、电池充电都可用，Bootloader 可解锁。飞牛 ARM 版本身基于 Debian，内存最低 2GB 即可运行（[官方树莓派支持说明](https://new.qq.com/rain/a/20260717A0ADIO00)建议 2GB 以上），whyred 的 4GB/6GB 版本有余量，因此把内核与 rootfs 拼起来是有现实基础的。

代价也要先说清楚：whyred 主线内核下**基带通话/短信/移动数据、相机、音频、USB OTG 仍未打通**，等于现阶段只能靠 Wi-Fi 联网、靠机身闪存当存储，不能插移动硬盘扩容；它是 A-only 分区且没有现成空闲分区，需要缩容 `/data` 或 `cust` 腾出 `fnos_root`，操作有数据丢失风险。所以 whyred 的定位是**首个验证机型与低成本尝鲜机**，不是稳定的主力 NAS。建议 4GB 内存 + 64GB 及以上存储版本，3GB + 32GB 能启动但偏紧。

## 为什么不做 QEMU / APK 内嵌系统

QEMU 全系统模拟在 ARM 手机上跑完整 Linux，调不到手机 GPU，纯软件转译损耗大，启动与网络配置繁琐，社区实测基本只能看界面，不适合长期当 NAS。而 iDroid 那类"装个 APK 就跑 iOS"的项目，靠的是针对特定芯片的硬件辅助虚拟化与固件直通，并需要 8GB 内存、50GB 剩余空间、约 11GB 官方固件，仅支持少数机型，并非通用方案。

飞牛 fnOS 是面向 NAS 的完整 Linux 系统，要跑得流畅就必须让内核直接驱动真实硬件。因此本项目选择**原生移植 + 一键化安装**：底层复用主线内核与飞牛 ARM rootfs，上层把解锁检测、分区检查、刷机包校验、备份、写入、初始化和连接 WebUI 收敛成尽量少的步骤。

## 怎样扩展到大部分安卓手机

"适配大部分安卓手机"不靠一份万能刷机包，而是靠**分层复用**，把每加一款机型的成本压到最低：

| 层级 | 内容 | 覆盖方式 |
|---|---|---|
| Tier 1 单机型完整移植 | 内核 + 设备树 + 驱动 + rootfs + 一键安装器 | 首个做 `whyred`，`alioth` 作上游参考 |
| Tier 2 同 SoC 平台复用 | 一套内核与 rootfs，只换 dtb 与固件 | 如 `sdm660/636` 平台可顺带覆盖同芯片机型；`sm8250` 覆盖骁龙 870 系列 |
| Tier 3 通用安装器 | 设备检测、分区校验、备份、写入流程统一 | 所有已登记机型共用 `scripts/`，靠 `devices/<codename>/device.json` 描述差异 |

准入硬门槛：arm64-v8a 架构、Bootloader 可解锁、有主线或近主线 aarch64 内核、内存 ≥ 2GB（建议 ≥ 4GB）、闪存 ≥ 32GB（建议 ≥ 64GB）、能拆出 ≥ 12GiB 的 `fnos_root`。不满足的机型（32 位 ARM、BL 锁死、内核停更、内存过小）会被检测脚本直接拦下，不会尝试刷入。详见 [机型适配指南](docs/DEVICE_PORTING.md) 与 [适配路线图](docs/ROADMAP.md)。

## 安卓端小 APK：在线拉取 + 本地构建

`app/` 已经实现并编译出可安装的 APK（最低 **Android 5.0 / API 21**，几十 KB，无第三方依赖），形态对标 iDroid：**APK 本身不含系统镜像**，打开后自动做只读设备检测与准入判定，连接在线分发清单，按机型断点续传下载 fnOS ARM 组件并做 SHA256 校验，再在手机本地组装用户空间、生成启动脚本，直接进 `http://<手机IP>:5666` 的飞牛后台。不打包巨无霸镜像，也不写系统分区。详见 [App 说明](docs/APP.md)。

和 iDroid 的差异要讲明白：iDroid 靠用户态 ikernel 扮演 XNU、Metal 转 Vulkan，让 iOS 用户空间直接跑在安卓上；飞牛 fnOS 是 Debian 系 Linux，本地组装后的用户空间启动依赖 root 执行 chroot（无 root 时无法监听 5666 或运行 Docker）。同时飞牛官方目前没有面向手机的通用镜像，在线清单里的组件由 FnPocket 构建服务从[官方 ARM 镜像](https://www.fnnas.com/download-arm)提取发布，组件直链发布前 APK 会把状态明确标为「待发布」，不会假装下载成功。

## 目标使用流程

1. 手机准备：解锁 Bootloader，进入 TWRP，按机型配置创建 `fnos_root`（ext4）与 `fnos_vol` 分区。
2. 一键安装：运行 `scripts/install.sh`，自动完成设备校验、刷机包 SHA256 校验、原 boot 备份、rootfs 与 boot 写入。
3. 开机即用：浏览器访问 `http://<手机IP>:5666`（或 `5667`），默认账号 `admin`，密码以所刷 rootfs 版本为准，首次登录立即修改，并在【存储空间】用 `fnos_vol` 创建存储池。

机器检测脚本可单独运行，不改动任何数据；`--list` 无需连接手机即可查看已登记机型：

```bash
./scripts/check-device.sh --list
./scripts/check-device.sh
```

真正写入前先预览将执行的操作：

```bash
./scripts/install.sh --dry-run --package fnpocket-whyred-1.2.1011.zip
```

## 支持机型

| 机型 | 代号 | 状态 | 基线 |
|---|---|---|---|
| Redmi Note 5 / Note 5 Pro | `whyred` | **首个验证目标**，bring-up 中 | fnOS 1.2.1011 / mainline 7.2.15 (qcom-sdm660) |
| Redmi K40 / K40 5G / POCO F3 / Mi 11X | `alioth` | 上游已验证，一键化封装中 | fnOS 1.2.1011 / Linux 7.2.2-alioth #49 |

新增机型需要单独适配内核、设备树、触摸/声卡/充电/基带驱动，详见 [机型适配指南](docs/DEVICE_PORTING.md)。不是所有同芯片手机都能直接通用同一份包。

## 已知限制与风险

- **仅限已适配机型**，刷错包可能变砖、丢基带或丢失数据；主力机不要碰，操作前完整备份。
- `whyred` 无空闲分区，需在 TWRP 中缩容 `/data` 或 `cust` 后新建 `fnos_root`，安装脚本只做检查与写入，不替你分区或格式化。
- 手机 USB 多为 2.0 且无网口，外挂硬盘带宽与 4K 转码受硬件限制；长期插电要留意散热与电池。
- 公开刷机包默认密码一致，首次开机必须修改并收窄 SSH 暴露范围。
- 本项目与小米、飞牛官方无关，属于非官方社区实验性作品。

## 目录结构

```text
FnPocket/
├── app/                  # 安卓端一键引导 App（规划中）
├── scripts/              # 设备检测与一键刷入脚本
├── devices/              # 各机型配置与分区要求
│   ├── whyred/           # 首个验证目标
│   └── alioth/           # 上游参考机型
├── docs/                 # 适配指南与路线图
└── README.md
```

## 参考与致谢

- [postmarketOS: Xiaomi Redmi Note 5 Pro (xiaomi-whyred)](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred))：whyred 的 aarch64 主线内核与硬件功能状态依据。
- [K40-fnOS](https://github.com/qwer1234-1234/K40-fnOS)：alioth 原生移植、内核与全套修复的 upstream，本项目在其基础上做一键化封装。
- [飞牛 fnOS ARM 官方下载](https://www.fnnas.com/download-arm)：ARM 公测版镜像与设备支持列表（1.2.1011，2026/11/16）。
- [iDroid](https://www.appinn.com/idroid-run/)：Android 上一键运行其他系统的交互与分发形态参考。

## 许可

MIT，详见 [LICENSE](LICENSE)。
