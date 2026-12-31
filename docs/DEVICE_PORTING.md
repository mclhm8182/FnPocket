# 机型适配指南

FnPocket 只收录**原生移植**机型：内核与飞牛 fnOS rootfs 直接写入手机分区，开机即 fnOS。QEMU / proot / chroot 方案不纳入本仓库。

## 新增机型的最小条件

1. 目标机型已有可用的主线或近主线 Linux 内核与设备树（能驱动 eMMC/UFS、Wi-Fi、触摸、显示、充电与基带）。
2. 可解锁 Bootloader，并能通过 TWRP 或 fastboot 写入 boot 与 rootfs。
3. 有足够空间划分 `fnos_root`（ext4，建议 ≥ 24 GiB）与 `fnos_vol`。
4. 有真实设备可长期测试，并能接受变砖与数据丢失风险。

## 适配步骤

1. 在 `devices/<codename>/` 下新建 `device.json`，参照 `devices/alioth/device.json` 填写代号、分区、基线、特性与限制。
2. 准备内核：基于飞牛 ARM 版对应的内核版本合入该机型设备树与驱动补丁，确保 `fnos_root` 按分区标签查找而非硬编码设备号。
3. 准备 rootfs：以飞牛官方 ARM 镜像为基础，补齐该机型的固件、驱动模块与首次开机自初始化（唯一设备 ID、SSH 主机密钥、modem 数据）。
4. 补齐手机长期插电场景：充电上下限、USB 直供、温控策略、电源键行为、移动网络 APN 与 FN Connect。
5. 运行 `scripts/check-device.sh` 与 `scripts/install.sh --dry-run` 验证检测逻辑，再在测试机上实机刷入。
6. 在 README 的支持机型表中登记，并注明上游来源与已知限制。

## 验证清单

- [ ] 开机进入 fnOS WebUI（`http://<手机IP>:5666`），存储管理可识别 `fnos_vol`
- [ ] CPU / GPU / 内存 / 温度在资源管理器中显示正常
- [ ] Wi-Fi 与移动数据可连接、可重连，FN Connect 可用
- [ ] 触屏、显示刷新率、虚拟键盘、声卡播放正常
- [ ] Docker 可正常启动容器
- [ ] 长时间插电下充电策略与温控生效，无异常重启
- [ ] 发布包已清除原机 WiFi 密码、SSH 密钥、IMEI/EFS、个人文件
