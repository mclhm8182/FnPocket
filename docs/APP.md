# FnPocket App

向导式一键安装器，最低 **Android 8.0（API 26）**，无第三方 Java 依赖，内置 PRoot 用户态运行时，签名 APK 为 `releases/FnPocket-v0.2.0.apk`（约 227 KB）。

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

`assets/proot/` 内置从 Termux 官方源提取的 `proot 5.1.107.107`（arm64）及其依赖，首次启动时释放到应用私有目录。启动脚本设置 `LD_LIBRARY_PATH`、`PROOT_LOADER` 等环境变量后，以 `proot -0 -r <rootfs>` 绑定 `/proc`、`/sys`、`/dev`、`/sdcard`、`/storage`，依次拉起 `/usr/trim/bin/triminit`、`/usr/trim/bin/trim`、`/usr/trim/bin/system_startup.sh` 与 `/usr/trim/nginx/sbin/nginx`。

端口与鉴权在真机上踩到过两个坑，对应两处适配：

- **端口**：fnOS 1.2 的 nginx 每次启动都会按 `/usr/trim/etc/network_gateway_setting.conf` 重新生成 `listen`，默认 5666（HTTP）/5667（HTTPS）外加 80、443 跳转。普通 App 进程绑不了 1024 以下的端口，`writeGatewayConf()` 把这份配置改写成 `http:5666 / https:15667 / redirect:false`，nginx 自动生成的配置就只剩 5666 与 15667 两个高位端口，不需要动它的 nginx.conf（它会在启动时把被改过的 conf 还原）。
- **访问码**：WebUI 首页挂了 `auth_request /_access_code_check`，nginx 会去连 `unix:/run/os-access-code.sock`（由 `security_service` 提供），没有这个 socket 时首页固定返回 500。手机本机只跑 WebUI 时没有该服务，`writeAccessCodeRelay()` 在 rootfs 内落一个十来行的 Python 脚本，随容器启动监听该 socket 并对校验请求直接回 200。

全程以 App 自身 UID 运行，不需要 Root、Shizuku 或解锁 Bootloader。

## v0.2.0 新增

- **安装前账户**：`Prefs` 保存用户名（默认 `admin`）与 12 位随机密码；`LocalBuilder.applyAdminAccount()` 解包后在 PRoot 内执行 `useradd -u 1000 -g 1000` + `chpasswd`，建出 fnOS 首位超级管理员（fnOS 管理员就是 `/etc/passwd` 中 uid 1000 的 Linux 用户）。`WebUiActivity.fillAccount()` 在页面加载后注入脚本，把账号密码填进空的登录框，不覆盖用户已输入的内容。
- **后台常驻**：`FnService` 是 `specialUse` 前台服务，常驻通知「fnOS 正在后台运行」，持有 `PARTIAL_WAKE_LOCK`；主界面「运行权限」三行分别引导通知权限、后台保活、忽略电池优化。
- **日志**：`FnLog` 把安装、下载、启动、服务事件写入 `files/logs/fnpocket.log`（超过 512 KB 轮转）；`LogActivity` 支持刷新、清空、导出并分享（附带容器 `console.log` 尾部，并落盘到 `Android/data/com.fnpocket.installer/files/Download/logs/`）。
- **局域网**：`MainActivity` 展示 `http://<手机IP>:5666` 并可点击复制；nginx 监听 `0.0.0.0:5666`，无 Host 限制。

## 已知限制

- **后端服务未拉起**：目前启动脚本只拉起 `triminit`、`trim`、`system_startup.sh` 与 `nginx`，没有 systemd，`postgresql` 在 PRoot 中无法启动（自身可执行路径解析失败），因此 `accountsrv` 无法就绪，WebUI 停在登录页、登录会失败。这是当前最大的缺口。
- **WebView 版本**：fnOS 1.2 前端使用了可选链等语法，Android System WebView 低于 Chromium 80 会直接报 `SyntaxError` 卡在加载图。`WebUiActivity` 启动时会读 UA 里的 `Chrome/<版本>`，过低就弹窗提示升级或改用系统浏览器打开。
- **架构**：内置的 PRoot、loader、libtalloc 均为 arm64，x86_64 设备只能体验界面，走不到启动那一步（自检里会标成警告）。
- **依赖内核的能力不可用**：PRoot 跑在 App 沙盒里，Docker、磁盘管理、硬件转码、SMB 挂载之类需要真实内核或特权的东西拿不到。

## 构建与测试

```bash
export GRADLE_USER_HOME=/opt/gradle-home ANDROID_HOME=/opt/android-sdk
/opt/gradle/gradle-8.7/bin/gradle assembleRelease testDebugUnitTest
```

单元测试覆盖：清单区间与 MD5 解析、模拟 ISO 的 offset 分段续传、gzip 校验、错误哈希拦截。
