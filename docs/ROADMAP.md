# 适配路线图：从 whyred 到大部分安卓手机

FnPocket 的终局目标是让**具备硬件条件的安卓手机中的大多数**都能一键原生运行飞牛 fnOS。这里不承诺"所有安卓手机"：Bootloader 锁死、32 位 ARM、无可用 aarch64 内核、内存或闪存过小的机型，无论如何都跑不动，检测脚本会在第一步拦下。

## 分层策略

把"每款机型从零适配"拆成三层，是覆盖规模能起来前提：

1. **统一 rootfs**：飞牛 ARM rootfs 只做一份基线，固件与驱动模块按机型叠加，首次开机做设备唯一化（SSH 主机密钥、机器 ID、清掉原机凭据）。
2. **SoC 平台内核模板**：同一芯片平台（如 SDM636/SDM660、SM8250、SM8150）共享内核配置与补丁集，机型差异收敛到 dtb 和 firmware 两个目录。
3. **通用安装器**：`scripts/` 与 `devices/<codename>/device.json` 解耦，安装流程只认配置里的分区方案与 boot 设备，新增机型不需要改脚本。

## 阶段

| 阶段 | 目标 | 交付物 | 状态 |
|---|---|---|---|
| 0 | 项目骨架、设备检测、一键安装器框架 | `scripts/`、`devices/`、`docs/` | 已完成 |
| 1 | **whyred 首机 bring-up**：以 postmarketOS 主线内核 7.2.15 (qcom-sdm660) 配飞牛 ARM rootfs，打通 eMMC / Wi-Fi / 存储池 / WebUI | `devices/whyred/device.json`、whyred 内核与 rootfs 包 | 进行中 |
| 2 | SDM636/660 平台复用：把 whyred 的内核模板复用到 `tulip` 等共享平台的机型 | SoC 模板 `soc/sdm660/`、多机型 dtb | 待启动 |
| 3 | `alioth` 一键化封装：接入 K40-fnOS 已验证成果，统一安装体验 | `devices/alioth/` 完整包 | 待启动 |
| 4 | 按旗舰 SoC 家族扩展：SM8150 / SM8250 / SM8350 / SM8450 / SM8550 / SM8650 及天玑、Exynos 主流平台 | SoC 模板库 + 机型配置表 | 待启动 |
| 5 | 安卓端一键引导 App：把解锁检测、分区检查、刷入与打开 5666 收拢到手机界面 | `app/` | 规划中 |

## 准入判定

一个机型能否进入适配清单，按以下顺序判定，任一不满足即排除：

1. 架构为 `arm64-v8a`（飞牛 ARM 版只支持 aarch64）。
2. Bootloader 可解锁，能写入自定义 boot 与 rootfs。
3. 有主线或近主线 aarch64 内核，能驱动 eMMC/UFS、Wi-Fi、充电，且内核开启 cgroups、namespaces、overlayfs 等容器依赖。
4. 内存 ≥ 2GB（建议 ≥ 4GB），闪存 ≥ 32GB（建议 ≥ 64GB），能腾出 ≥ 12GiB 的 `fnos_root`。
5. 有真实设备可长期测试，能接受变砖与数据丢失风险。

## whyred 的已知边界

whyred 在阶段 1 承担的是"验证整条链路"的角色。主线内核下 Wi-Fi、eMMC、3D 加速、触摸、充电可用，但基带、相机、音频、USB OTG 尚未打通，因此现阶段不能靠移动数据联网，也不能通过 OTG 挂硬盘扩容。这些缺口决定它适合低成本尝鲜与链路验证，而不是当主力 NAS；平台复用阶段会优先挑 OTG 与千兆/USB 3.0 条件更好的机型。
