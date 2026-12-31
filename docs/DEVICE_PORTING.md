# 机型适配指南

FnPocket 只收录**原生移植**机型：内核与飞牛 fnOS rootfs 直接写入手机分区，开机即 fnOS。QEMU / proot / chroot 方案不纳入本仓库。

## 准入判定

先跑只读检测，不满足条件就不要往下做：

```bash
./scripts/check-device.sh
```

硬性门槛：

1. `ro.product.cpu.abi = arm64-v8a`，飞牛 ARM 版只支持 64 位 ARM。
2. Bootloader 可解锁，能通过 TWRP 或 fastboot 写入 boot 与 rootfs。
3. 已有主线或近主线 aarch64 内核与设备树，能驱动 eMMC/UFS、Wi-Fi、显示、触摸、充电；内核需开启 `CONFIG_CGROUPS`、`CONFIG_NAMESPACES`、`CONFIG_OVERLAY_FS`、`CONFIG_EXT4_FS` 等容器与文件系统依赖。
4. 内存 ≥ 2GB（建议 ≥ 4GB），闪存 ≥ 32GB（建议 ≥ 64GB），可腾出 ≥ 12GiB 的 `fnos_root`。
5. 有真实设备可长期测试，并能接受变砖与数据丢失风险。

## 分层复用

先看 `docs/ROADMAP.md` 的 SoC 平台划分。若目标机型与已适配机型同平台（如 `tulip` 与 `whyred` 同为 SDM636/660），优先复用该平台的 `soc/<platform>/` 内核模板，只增加该机型的 dtb 与 firmware，不重复造内核。

## 适配步骤

1. 在 `devices/<codename>/` 下新建 `device.json`，参照 `devices/whyred/device.json` 填写架构、分区方案、boot 分区、内存/存储版本、主线内核可用与不可用功能、限制与参考链接。
2. 准备内核：基于对应 SoC 平台模板合入该机型设备树与驱动补丁，确保 `fnos_root` 按分区标签查找而非硬编码设备号；A-only 与 A/B 机型的 boot 分区写法不同，要在配置里写清。
3. 准备 rootfs：以飞牛官方 ARM 镜像为基础，补齐该机型的固件、驱动模块与首次开机自初始化（唯一设备 ID、SSH 主机密钥、清除原机 WiFi 密码与 EFS/IMEI）。
4. 补齐手机长期插电场景：充电上下限、USB 直供、温控策略、电源键行为、移动网络 APN 与 FN Connect；若主线内核下基带或 OTG 未打通，须在 `device.json` 的 `broken_on_mainline` 里明确列出。
5. 运行 `./scripts/check-device.sh --list` 确认配置可被识别，再跑 `./scripts/install.sh --dry-run --package <zip>` 验证检测逻辑，最后在测试机上实机刷入。
6. 在 README 的支持机型表中登记，注明上游来源、Tier 层级与已知限制。

## 验证清单

- [ ] 开机进入 fnOS WebUI（`http://<手机IP>:5666`），存储管理可识别 `fnos_vol`
- [ ] CPU / GPU / 内存 / 温度在资源管理器中显示正常
- [ ] Wi-Fi 可连接、可重连，FN Connect 可用
- [ ] 触屏、显示刷新率、虚拟键盘、声卡播放正常
- [ ] Docker 可正常启动容器
- [ ] 长时间插电下充电策略与温控生效，无异常重启
- [ ] 发布包已清除原机 WiFi 密码、SSH 密钥、IMEI/EFS、个人文件
