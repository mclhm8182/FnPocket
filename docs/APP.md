# FnPocket App

向导式一键安装器，最低 **Android 8.0（API 26）**，无第三方 Java 依赖，内置 PRoot 用户态运行时，签名 APK 为 `releases/FnPocket-v0.3.1.apk`（约 468 KB，含兼容层、服务守护与假 NetworkManager 所需的小文件）。

## 使用流程

1. 打开即自检：arm64-v8a、Android 版本、Linux 内核、内存、可用存储、电量、运行环境。
2. 点「一键安装 fnOS」后自动执行六步：检查镜像 → 下载 fnOS → 校验完整性 → 解包部署 → 适配 Android → 启动后台。
3. 也可点「导入本地系统包」，从手机文件管理器选已下载的官方 `TRIMFS.TGZ`，跳过下载、校验 MD5 后直接部署。
4. 完成后点「打开飞牛后台」，App 内嵌全屏 WebView 打开 `http://127.0.0.1:5666`（fnOS 1.2 的默认 HTTP 端口就是 5666）；局域网其他设备可访问 `http://<手机IP>:5666`。

## 下载机制

- 清单 `assets/manifest.json` 锁定官方 UEFI ARM ISO 内 `TRIMFS.TGZ` 的字节区间：`offset=1153030144`、`size=2043786507`、`md5=f627526009d1e6339365cd9508158da0`。
- 下载器按 `Range: bytes=<offset+已下载>-<offset+size-1>` 分段续传，校验长度、MD5/SHA256 与 gzip 魔数 `1f8b`，失败自动重来。
- 下载目录在应用私有空间 `files/fnos/cache/`，断点续传文件为 `fnos-rootfs.part`；系统解包到 `files/fnos/rootfs/`。
- 网络仅在 `network_security_config.xml` 中单独放行 `thunder.liveupdate.fnnas.com:8080` 明文 HTTP。

## 启动机制

`assets/proot/` 内置从 Termux 官方源提取的 `proot 5.1.107.107`（arm64）及其依赖，首次启动时释放到应用私有目录。启动脚本设置 `LD_LIBRARY_PATH`、`PROOT_LOADER` 等环境变量后：

1. 先以 `proot -i 105:116 -r <rootfs>` 独立拉起 PostgreSQL 15（`postgres` 身份），带 `LD_PRELOAD=/usr/lib/libfnpocket-compat.so` 与 `FNPOCKET_SELF_EXE=/usr/lib/postgresql/15/bin/postgres`；脚本等 `/var/run/postgresql/.s.PGSQL.5432` 就绪后再起主栈。
2. 再以 `proot -0 -r <rootfs>` 绑定 `/proc`、`/sys`、`/dev`、`/sdcard`、`/storage` 运行 `/usr/local/sbin/fnpocket-init.sh`，由它按依赖顺序守护拉起整套 fnOS 服务（`triminit`、`trim`、`rpc_broker`、`sysinfo_service`、`network_service`、`accountsrv`、`security_service`、`trim_sac`、`uploadsrv`、`trim_connect`、`nginx` 等），同时起 `dbus-daemon --system`、`systemd-hostnamed`、`systemd-timedated` 与假 NetworkManager `fake_nm.py`。

随 APK 下发的小部件都在 `assets/fnpocket/`：

| 文件 | 作用 |
|---|---|
| `libfnpocket-compat.so` | 接管 `readlink(/proc/self/exe)`、`access/faccessat`、`statx`，修复 PRoot 下 glibc 程序误判 ENOENT（`postgres` 起不来的根因） |
| `fnpocket-init.sh` | 无 systemd 的服务守护脚本，3 秒重启保活，日志写 rootfs `/var/log/fnpocket/` |
| `fake_nm.py` | D-Bus 假 NetworkManager：按 `/sys/class/net` + ioctl 现读网卡/IP/掩码/网关/DNS/MAC，供 `network_service` 通过 libnm 读取 |
| `pydbus.tar` | python3-dbus（arm64 / CPython 3.11），解到 rootfs `/usr/lib/python3/dist-packages/` |

端口与鉴权在真机上踩到过两个坑，对应两处适配：

- **端口**：fnOS 1.2 的 nginx 每次启动都会按 `/usr/trim/etc/network_gateway_setting.conf` 重新生成 `listen`，默认 5666（HTTP）/5667（HTTPS）外加 80、443 跳转。普通 App 进程绑不了 1024 以下的端口，`writeGatewayConf()` 把这份配置改写成 `http:5666 / https:15667 / redirect:false`，nginx 自动生成的配置就只剩 5666 与 15667 两个高位端口，不需要动它的 nginx.conf（它会在启动时把被改过的 conf 还原）。
- **访问码**：WebUI 首页挂了 `auth_request /_access_code_check`，nginx 会去连 `unix:/run/os-access-code.sock`（由 `security_service` 提供），没有这个 socket 时首页固定返回 500。手机本机只跑 WebUI 时没有该服务，`writeAccessCodeRelay()` 在 rootfs 内落一个十来行的 Python 脚本，随容器启动监听该 socket 并对校验请求直接回 200。

全程以 App 自身 UID 运行，不需要 Root、Shizuku 或解锁 Bootloader。

## v0.3.0 新增

- **打通登录进桌面**：PRoot 兼容层 + 独立 PostgreSQL + 服务守护 + 系统 D-Bus（hostnamed/timedated）+ 假 NetworkManager，首页 200、`admin` + 装前密码可登录进 fnOS 桌面，系统设置里的设备信息、网络设置、硬件和电源、资源管理都能正常打开（截图见 README）。
- **首次初始化向导自动化**：全新 rootfs 首次访问是 `/system` 向导而非 `/login`。`WebUiActivity.fillWizard()` 识别 `/system` 页面，按「设备名称 → 管理员 → 密码 → 勾协议」填好后自动点「开始 NAS 之旅」「进入 fnOS」，管理员账户改由向导创建（不再预先 `useradd`，否则向导报用户名已存在）。
- **DNS 随手机网络同步**：`LocalBuilder.syncDns()` 在容器启动、打开后台时，用 `ConnectivityManager` 读手机当前活动网络的 DNS，写进 rootfs `/etc/resolv.conf`。PRoot 与手机共用内核网络栈，路由和网卡都是真实的；不写 DNS 的话容器里只能按 IP 访问、域名解析会失败（已实测：绑上手机 DNS 后 `curl www.baidu.com` 返回 200）。
- **移除预建用户**：`applyAdminAccount()` 删除，`LocalBuilder.deployRuntime()` 改为部署上述四个小部件，并修正 postgres 数据目录与 SSL 私钥权限（`chmod 600`）。

## v0.2.0 新增

- **安装前账户**：`Prefs` 保存用户名（默认 `admin`）与 12 位随机密码；`LocalBuilder.applyAdminAccount()` 解包后在 PRoot 内执行 `useradd -u 1000 -g 1000` + `chpasswd`，建出 fnOS 首位超级管理员（fnOS 管理员就是 `/etc/passwd` 中 uid 1000 的 Linux 用户）。`WebUiActivity.fillAccount()` 在页面加载后注入脚本，把账号密码填进空的登录框，不覆盖用户已输入的内容。
- **后台常驻**：`FnService` 是 `specialUse` 前台服务，常驻通知「fnOS 正在后台运行」，持有 `PARTIAL_WAKE_LOCK`；主界面「运行权限」三行分别引导通知权限、后台保活、忽略电池优化。
- **日志**：`FnLog` 把安装、下载、启动、服务事件写入 `files/logs/fnpocket.log`（超过 512 KB 轮转）；`LogActivity` 支持刷新、清空、导出并分享（附带容器 `console.log` 尾部，并落盘到 `Android/data/com.fnpocket.installer/files/Download/logs/`）。
- **局域网**：`MainActivity` 展示 `http://<手机IP>:5666` 并可点击复制；nginx 监听 `0.0.0.0:5666`，无 Host 限制。

## 已知限制

- **存储空间建不了**：PRoot 内没有真实磁盘与 mount 权限，文件管理会提示「请先创建存储空间」；设备管理、设置、资源监控、日志等不依赖存储池的功能可用。
- **真机待复测**：v0.3.0 的整套启动链在宿主 x86_64 + qemu-aarch64 上实测通过，尚未在 arm64 真机（红米 Note 5）跑完完整安装流程；`proot -i`、hostnamed/timedated 在 Termux PRoot 下的表现需以真机日志为准。
- **WebView 版本**：fnOS 1.2 前端使用了可选链等语法，Android System WebView 低于 Chromium 80 会直接报 `SyntaxError` 卡在加载图。`WebUiActivity` 启动时会读 UA 里的 `Chrome/<版本>`，过低就弹窗提示升级或改用系统浏览器打开。
- **架构**：内置的 PRoot、loader、libtalloc 均为 arm64，x86_64 设备只能体验界面，走不到启动那一步（自检里会标成警告）。
- **依赖内核的能力不可用**：PRoot 跑在 App 沙盒里，Docker、磁盘管理、硬件转码、SMB 挂载之类需要真实内核或特权的东西拿不到。

## 构建与测试

```bash
export GRADLE_USER_HOME=/opt/gradle-home ANDROID_HOME=/opt/android-sdk
/opt/gradle/gradle-8.7/bin/gradle assembleRelease testDebugUnitTest
```

单元测试覆盖：清单区间与 MD5 解析、模拟 ISO 的 offset 分段续传、gzip 校验、错误哈希拦截。
