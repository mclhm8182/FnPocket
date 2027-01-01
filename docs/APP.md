# FnPocket App

向导式一键安装器，最低 **Android 8.0（API 26）**，无第三方 Java 依赖，内置 PRoot 用户态运行时，安装包只发在 [Releases](https://github.com/mclhm8182/FnPocket/releases) 页（当前 `v0.7.58`，约 490 KB，含兼容层、服务守护、假 NetworkManager、存储元数据桥、PRoot 运行时与 Java 解包器）。

## 使用流程

1. 打开即自检：arm64-v8a、Android 版本、Linux 内核、内存、可用存储、电量、运行环境。
2. 主界面「存储空间」卡片实时读出手机可用空间（如「手机可用 11.2 GB」），滑动条从 4 GB 起按 4/8/16/32 GB 排列，空间更大的手机自动扩展 64/128/256/512 GB 档位；超出可用空间的档位置灰不可选，刻度文字的中心与滑块实际停靠点用同一坐标公式计算（不再按等分格子居中导致错位）；所选容量写入卷声明 `quotaGb`。
3. 主界面「运行权限」含通知权限、后台保活、电池优化与「手机存储共享」：Android 11+ 点一下跳到「所有文件访问」授权页，授权后手机 `/sdcard` 会挂进飞牛 `存储空间 1/手机存储`。
4. 点「一键安装 fnOS」后自动执行六步：检查镜像 → 下载 fnOS → 校验完整性 → 解包部署 → 适配 Android → 启动后台。
5. 也可点「导入本地系统包」，从手机文件管理器选已下载的官方 `TRIMFS.TGZ`，跳过下载、校验 MD5 后直接部署。
6. 完成后点「打开飞牛后台」，App 内嵌全屏 WebView 打开 `http://127.0.0.1:5666`（fnOS 1.2 的默认 HTTP 端口就是 5666）；局域网其他设备可访问 `http://<手机IP>:5666`。

## 下载机制

- 清单 `assets/manifest.json` 锁定官方 UEFI ARM ISO 内 `TRIMFS.TGZ` 的字节区间：`offset=1153030144`、`size=2043786507`、`md5=f627526009d1e6339365cd9508158da0`。
- 下载器按 `Range: bytes=<offset+已下载>-<offset+size-1>` 分段续传，校验长度、MD5/SHA256 与 gzip 魔数 `1f8b`，失败自动重来。
- 下载目录在应用私有空间 `files/fnos/cache/`，断点续传文件为 `fnos-rootfs.part`；系统解包到 `files/fnos/rootfs/`。
- 网络仅在 `network_security_config.xml` 中单独放行 `thunder.liveupdate.fnnas.com:8080` 明文 HTTP。

## 启动机制

`assets/proot/` 内置从 Termux 官方源提取的 `proot 5.1.107.107`（arm64）及其依赖，首次启动时释放到应用私有目录。启动脚本设置 `LD_LIBRARY_PATH`、`PROOT_LOADER` 等环境变量后：

1. 先以 `proot -i 105:116 -r <rootfs>` 独立拉起 PostgreSQL 15（`postgres` 身份），带 `LD_PRELOAD=/usr/lib/libfnpocket-compat.so` 与 `FNPOCKET_SELF_EXE=/usr/lib/postgresql/15/bin/postgres`；脚本等 `/var/run/postgresql/.s.PGSQL.5432` 就绪后再起主栈。
2. 再以 `proot -0 -r <rootfs>` 绑定 `/proc`、`/sys`、`/dev`、`/sdcard`、`/storage`，并在检测到手机存储时把 `/storage/emulated/0`（或 `/sdcard`）绑定到 `/vol1/1000/手机存储`，运行 `/usr/local/sbin/fnpocket-init.sh`，由它按依赖顺序守护拉起整套 fnOS 服务（`triminit`、`trim`、`rpc_broker`、`sysinfo_service`、`network_service`、`accountsrv`、`security_service`、`trim_sac`、`uploadsrv`、`trim_connect`、`nginx` 等），同时起 `dbus-daemon --system`、`systemd-hostnamed`、`systemd-timedated` 与假 NetworkManager `fake_nm.py`、存储元数据桥 `fnos_bridge`；nginx 听 5665，对外 5666 由桥监听并转发。

随 APK 下发的小部件都在 `assets/fnpocket/`：

| 文件 | 作用 |
|---|---|
| `libfnpocket-compat.so` | 接管 `readlink(/proc/self/exe)`、`access/faccessat`、`statx`，修复 PRoot 下 glibc 程序误判 ENOENT（`postgres` 起不来的根因）；把 `/proc/self/mountinfo` 重定向到带 `/vol1` 挂载行的副本，并覆盖 `is_on_root_partition()` 让文件管理允许在虚拟卷建目录；拦截 `getsockopt(SO_PEERCRED)` 在 postgres 进程内把对端 uid/gid 还原为 0，修复 proot 5.1.107 的 fake_id0 把 peer 凭证写成假 uid 105 导致 `trim_sac` 的 PostgreSQL peer 认证失败、启动即 panic 的问题 |
| `perm_access.so` | 接管 trimfs magic `faccessat(0xffffabae,…)` 按真实 POSIX/ACL 判权，避免上传、重命名报 EBADF |
| `volume_semantics.so` | 接管回收站/彻底删除的 `unlinkat` 负 dirfd，写入 `/vol1/<uid>/.@#local/trash` |
| `volumes.json` | 虚拟卷声明：`存储空间1`、`/vol1`、固定 UUID、安装前选择的 `quotaGb` |
| `fnos_bridge/` | Python 存储元数据桥（回环代理 5666→5665）：合成 `stor.listStor`、`stor.calcSpace` 等响应，容量按配额与目录占用计算 |
| `fnpocket-init.sh` | 无 systemd 的服务守护脚本，3 秒重启保活，日志写 rootfs `/var/log/fnpocket/` |
| `fake_nm.py` | D-Bus 假 NetworkManager：按 `/sys/class/net` + ioctl 现读网卡/IP/掩码/网关/DNS/MAC，供 `network_service` 通过 libnm 读取 |
| `pydbus.tar` | python3-dbus（arm64 / CPython 3.11），解到 rootfs `/usr/lib/python3/dist-packages/` |

端口与鉴权在真机上踩到过两个坑，对应两处适配：

- **端口**：fnOS 1.2 的 nginx 每次启动都会按 `/usr/trim/etc/network_gateway_setting.conf` 重新生成 `listen`，默认 5666（HTTP）/5667（HTTPS）外加 80、443 跳转。普通 App 进程绑不了 1024 以下的端口，`writeGatewayConf()` 把这份配置改写成 `http:5665 / https:15667 / redirect:false`，nginx 只监听 5665；对外 5666 由 `fnos_bridge` 监听，它验证上游认证后把请求转发到 5665 并按需改写存储元数据。
- **访问码**：WebUI 首页挂了 `auth_request /_access_code_check`，nginx 会去连 `unix:/run/os-access-code.sock`（由 `security_service` 提供），没有这个 socket 时首页固定返回 500。手机本机只跑 WebUI 时没有该服务，`writeAccessCodeRelay()` 在 rootfs 内落一个十来行的 Python 脚本，随容器启动监听该 socket 并对校验请求直接回 200。

全程以 App 自身 UID 运行，不需要 Root、Shizuku 或解锁 Bootloader。

## v0.4.0 新增

- **存储空间预置且可选容量**：安装阶段在 rootfs 建 `/vol1/1000/.@#local/trash` 和 `/vol1/1000/手机存储`，按 `Prefs.storeGb()` 写 `volumes.json`；首次启动自动修正权限并向 PostgreSQL `trim` 库登记 `mount`/`user_storage`。主界面用 `StatFs(getFilesDir())` 读手机可用空间，`SeekBar` 档位随可用空间自动扩展（4/8/16/32 固定提供，64/128/256/512 按 `可用空间 - 8 GiB 系统占用` 逐级开放），超过可用空间的档位不可选、滑动会自动夹到最大可选值；刻度由 `TickLabelsView` 按与 `SeekBar` 相同的 `paddingLeft + (width - paddingLeft - paddingRight) * i / max` 公式绘制，保证每个档位文字正对滑块。
- **文件管理打通**：compat 层伪造 `/vol1` 挂载项并覆盖 `is_on_root_partition()`，配合 `perm_access.so` / `volume_semantics.so`，文件管理可列出卷、新建/删除文件夹、回收站生效；存储页显示「存储空间 1 正常 Basic，容量 X / 8 GB」。
- **手机存储共享**：`AndroidManifest.xml` 增加 `MANAGE_EXTERNAL_STORAGE`（及低版本 `READ_EXTERNAL_STORAGE`），主界面新增「手机存储共享」行；启动脚本条件绑定手机存储到 `/vol1/1000/手机存储`，文件管理里直接读写手机相册与下载目录；容量统计跳过该目录。
- **应用商店与手动安装**：容器内 `trim_app_center` 上游 TLS 正常后应用列表可加载、官方应用可下载安装；「手动安装」支持从手机存储目录选择 `.fpk`（校验、未验证提示流程正常）。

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

- **存储空间是目录卷**：`存储空间 1` 由 rootfs 内目录 `/vol1` + 元数据桥模拟，不占真实块设备，`存储空间管理` 里的「创建存储空间」向导（LVM/mkfs）在 PRoot 下仍不可用；容量上限由安装前滑动条决定（配额展示），实际占用仍受手机剩余空间限制。
- **第三方 fpk 手动安装（v0.4.1 实测通过）**：从 GitHub 下载 FnVista（飞牛视野）1.2.49，经应用中心「手动安装 → 从 NAS 添加 → 手机存储」选择后完成未验证确认、安装说明向导、安装（安装中 55% → 成功）与自动启动；已安装列表出现飞牛视野，桌面出现图标，点开可用（Current Wallpaper / Daily Picks），桌面壁纸被实际替换为当日 Bing 图，容器重启后仍保持安装并可再次打开。过程中定位的旧 proot 5.1.0 `fork/exec ... bad address` 只存在于早期测试沙箱（真机 APK 内置 Termux proot 5.1.107.107，无此问题）；proot 5.1.107 的 SO_PEERCRED 改写问题由 compat 的 `getsockopt` 钩子修复。
- **真机待复测**：v0.3.0 的整套启动链在宿主 x86_64 + qemu-aarch64 上实测通过，尚未在 arm64 真机（红米 Note 5）跑完完整安装流程；`proot -i`、hostnamed/timedated 在 Termux PRoot 下的表现需以真机日志为准。
- **系统外设置面板（v0.5.0）**：FnPocket 外壳（MainActivity）在装好后仍然是这台 NAS 的设置中心——状态、存储空间滑块（拖动后 `LocalBuilder.applyQuota()` 改写容器内 `volumes.json` 的 `quotaGb` 并重启 `fnos_bridge` 元数据桥，容量即时生效，不需要重装）、运行权限（通知/后台保活/电池优化/手机存储共享）、设备检查、局域网地址、日志；WebView 右下角悬浮「设置」按钮可随时回到外壳或复制地址/查看日志；前台通知点击也会回到 MainActivity。
- **账号与登录信息复制（v0.5.0）**：账户卡片有「复制账号」「复制密码」，装好后主界面有「复制登录信息（地址 · 账号 · 密码）」；WebView 的「设置 → 复制局域网地址」也可复制当前地址，方便其他设备登录 NAS。
- **下载包复用与存放位置（v0.5.0）**：`LocalBuilder.packageDir()` 优先使用 `Environment.getExternalStoragePublicDirectory(DIRECTORY_DOWNLOADS)/FnPocket/`，无权限时回退 `files/fnos/cache`；`Downloader.download()` 命中哈希校验通过的同名 `.bin` 就直接复用，`LocalBuilder.build()` 在下载前还会用 `Downloader.findExisting()` 在公共目录与私有缓存里先找一遍，命中则跳过下载，直接进入校验/解包。重装、卸载重装（文件还在 Download 里）都不用重新下载 2 GB。
- **下载预计时间（v0.5.0）**：`MainActivity.estimateEta()` 按 1 秒窗口对速度做 0.7/0.3 滑动平均，状态栏显示「正在下载 fnOS · 45%　893 / 1949 MiB　剩余约 21 分 30 秒」，完成后显示「已完成」。
- **自适应图标（v0.5.0）**：`res/mipmap-anydpi-v26/ic_launcher.xml`（background `@color/ic_launcher_background` + foreground `@mipmap/ic_launcher_foreground`），前景按 108 dp 画布、图形高约 47 dp 居中，安全区外留足裁切余量；清单增加 `android:roundIcon`。
- **真机解包修复（v0.5.1）**：Android 自带的 `/system/bin/tar`（toybox）会拒绝创建指向 rootfs 外部的符号链接（Debian rootfs 中 `/usr/bin/awk -> /etc/alternatives/awk`、`/lib/systemd/systemd` 等成百上千条），并把包内硬链接报 `Permission denied`，真机解包直接失败。改为自带 `TarExtractor`：gzip 仍由系统 `gzip -dc` 原生解压，tar 头由 Java 解析，支持目录/普通文件/绝对与相对符号链接/硬链接（失败回退为复制）/GNU 长文件名/PAX 扩展头，并按包头恢复权限位（含可执行位）；首次解包或检测到旧版本残留时先用 NIO 不跟随符号链接地清空 rootfs，成功后写 `.fnpocket-rootfs-ok` 标记，重装时保留已解包内容直接覆盖部署。已在桌面 JVM 与 Android 模拟器（dalvikvm）上验证绝对链接、硬链接、长文件名、中文文件名与 750 权限恢复。
- **真机 proot 无法执行（v0.5.5）**：真机日志显示 `nohup: exec .../files/runtime/bin/proot: Permission denied`，容器每次拉起即退出，界面表现为“反复重启容器”、5666 一直拒绝连接（浏览器直接打开同样失败）。根因是 Android 10（API 29）起的 W^X 限制：targetSdk ≥ 29 的应用不能执行自己私有目录里写入的文件，`chmod +x` 也没用。修复方式与主流 PRoot 类应用一致：把 `proot` / `loader` 改名为 `libproot.so` / `libproot_loader.so` 随 `jniLibs/arm64-v8a` 打包（`extractNativeLibs=true` + `useLegacyPackaging=true`），由系统解压到可执行的 `nativeLibraryDir`；proot 的 `DT_NEEDED` 从 `libtalloc.so.2` / `libandroid-shmem.so` 改成 `libtalloc.so` / `libandroidshmem.so`（等长替换，不改动 ELF 结构），对应库一并放进 jniLibs，`LD_LIBRARY_PATH` 指向 nativeLibraryDir。`start()` / `startContainerOnly()` 启动前都会按当前版本重写 `start-fnos.sh`，覆盖升级后旧脚本里的 `files/runtime/bin/proot` 路径自动纠正。同时 WebUI 的自动重启加了上限：最多连续 5 次，之后停止并显示“最近一次容器报错”（取 `init.log` / `postgres.log` 末行），不再每 6 秒刷屏。
- **Android 无 SysV 共享内存导致 PostgreSQL 退出（v0.5.6）**：v0.5.5 装上后日志显示 proot 已能执行，但 `postgres.log` 报 `FATAL: could not create shared memory segment: Function not implemented`（`shmget(key=…, size=56, 03600)`），即 Android 应用进程不提供 System V IPC 共享内存。PostgreSQL 15 主共享内存走 `mmap`，但启动时仍会建一个 `sizeof(PGShmemHeader)`（56 字节）的 SysV 标记段，拿不到就退出，数据库起不来，最终表现为登录页能打开、填对账号也提示密码错误。修复：`libfnpocket-compat.so` 新增 `shmget/shmat/shmdt/shmctl` 仿真，用 rootfs `/tmp/.fnpocket-shm` 下的 mmap 共享文件实现段创建/附加/删除/查询，并把 glibc 的 `shm_open`（`/dev/shm`）重定向到同目录；每次启动先清掉上次残留的共享内存文件。同时启动脚本把主栈与 PostgreSQL 的 pid 落盘（`init.pid` / `postgres.pid`），`isContainerRunning()` 优先看 pid 存活，不再因 PRoot 进程命令行被改写而误判“容器未运行”反复拉起、反复截断 postgres 日志；日志导出新增容器 `boot.log` 与进程存活状态；登录页自动填好账号密码后自动点一次「登录」。
- **覆盖升级后旧兼容层仍留在 rootfs（v0.5.7）**：v0.5.6 装上后日志里 `postgres.log` 仍报 `FATAL: could not create shared memory segment`，原因是兼容层 `libfnpocket-compat.so` 只在安装/重装解包阶段部署进 rootfs，覆盖安装新 APK 后 rootfs 被保留，里面的旧 `.so`、旧守护脚本并没有被替换，新加的共享内存仿真等于没上。修复：新增运行时资源版本标记 `.fnpocket-runtime-ver`，每次启动容器前（主界面自检、打开后台、自愈重启）对照当前 `versionCode`，不一致就把兼容层、`fnpocket-init.sh`、`fake_nm.py`、元数据桥重新铺进 rootfs；资源文件改为先写临时文件再改名替换，避免截断正在被映射的 `.so`。另：界面「最近一次容器报错」改为优先显示 `FATAL/ERROR/PANIC` 及其 `DETAIL`，跳过 `database system is shut down` 这类关机收尾；启动脚本导出 `TZ=Asia/Shanghai`，日志时间改为北京时间；`boot.log` 能区分 PostgreSQL 就绪与等待超时；日志导出增加运行时资源版本。
- **trim 库与数据表没建出来导致登录失败（v0.5.8）**：v0.5.7 后 `postgres.log` 显示 PostgreSQL 15 已正常启动、`database system is ready to accept connections`，但满屏是 `FATAL: database "trim" does not exist`，随后变成 `relation "mount" / "longtoken" / "common_config" does not exist`。对照官方 rootfs 镜像确认：镜像里的 PostgreSQL 根本没有 `trim` 库（只有 ai_manager / trim_sac 等小库），`trim` 库由 `triminit` 执行 `CREATE DATABASE trim` 建出，而 `mount`、`users`、`longtoken`、`sysdata` 这些表是 `trim` 主服务加载 `handlers/*.hdl` 时用 `CREATE TABLE IF NOT EXISTS` 建的。原启动脚本把 `triminit`、`trim` 和几十个服务在同一秒一起拉起：`trim` 启动时 `trim` 库还不存在，handler 全部加载失败但进程不退出，于是表永远不会被创建，登录页能开、任何账号都报密码错误。修复：严格按 fnOS 的 systemd 顺序启动——等 PostgreSQL 就绪 → 起 D-Bus → 跑 `triminit` 并轮询等待 `trim` 库出现 → 起 `trim` 主服务并轮询等待 `mount` 表出现 → 再做卷登记、起元数据桥与其余服务；`boot.log` 记录 `trim database` / `trim tables` 是否就绪；日志导出追加 `trim.log`、`triminit.log`、`volume.log`。
- **重启后旧进程未退出、新 postgres 撞到旧共享内存段（v0.5.9）**：v0.5.8 日志显示 postgres 一启动就 `FATAL: pre-existing shared memory block (key 1024709, ID 1024709) is still in use`，随后 `init.pid` 活着、`postgres.pid` 已退出，界面一直等不到数据库。原因：重新拉起容器时只启动新进程，不杀上一代 proot/postgres，而 SysV 共享内存仿真按固定 key 落文件，新一代 postgres 看到的段被上一代（仍存活）进程附着，按 PostgreSQL 的保护逻辑直接 FATAL。修复：① 启动脚本先按 pid 文件与命令行杀掉上一代 `libproot.so … rootfs`、`postgresql/15/bin/postgres`、`fnpocket-init.sh` 进程并等 1 秒释放；② 共享内存目录改为按本次启动隔离（`FNPOCKET_SHM_DIR=/tmp/.fnpocket-shm-<时间戳>-<pid>`，每次启动清掉旧目录），新旧两代永不撞 key；③ 兼容层给每个段加 `.lock` 文件 + flock 记录附着进程数，`shmctl(IPC_STAT)` 返回真实 `shm_nattch`，段消失时按 Linux 语义返回 `EINVAL`（而不是 `ENOENT`），PostgreSQL 才会走“清理过期段再重建”而不是误判为故障；④ `triminit` 在容器里会卡在 `chattr /fs`、`machineid` 提前退出，若 40 秒内没建出 `trim` 库，启动脚本兜底直接 `CREATE DATABASE trim`，随后由 `trim` 主服务用 `CREATE TABLE IF NOT EXISTS` 补齐表。
- **登录失败定位工具（v0.6.0）**：v0.5.9 日志显示 PostgreSQL 已就绪、`trim` 库与表都建出、卷登记成功、`boot done`，登录仍提示密码错误；`init.log` 里出现一条 `Segmentation fault`（某个 sup 守护的服务崩溃），但原日志没带各服务自己的 `exited` 退出码，无法判断是哪个。日志导出新增：`容器服务状态汇总`（逐个列出异常退出的服务及退出码 139/127/126 等，并附其日志末尾）、`端口与 HTTP 探测`（5666 元数据桥、5665 nginx、5432 postgres 是否在监听，并直接请求 127.0.0.1:5666/5665 记录状态码与响应开头），导出一次就能定位是哪个服务在闪退、登录页面背后到底是谁在应答。
- **管理员账号改由 App 直写，绕开 PRoot 假 root（v0.6.5）**：v0.6.3/v0.6.4 之后真机仍报“用户名或密码错误”。根因判断：`useradd`/`chpasswd`/`gpasswd` 在 PRoot 里都是“假 root”下改 `/etc`，内核仍按 App 的普通 uid 检查权限，这条链路的成败无法保证；同时 trim 登录校验用的是 `user.hdl` 启动时缓存进内存的 passwd/group（`cache_passwd_group`），任何在它之后写入的账号都无效。修复：新增 `AccountSetup` + `CryptSha512`，在 `LocalBuilder` 启动容器前（安装完成、每次启动、自愈重启三处）由 Java 直接读写 rootfs 的 `/etc/passwd`、`/etc/shadow`、`/etc/group`、`/etc/gshadow`，账号不存在则补 `admin:x:1000:1000:...`，密码哈希用 Java 现算 `$6$`（SHA-512 crypt，已与 glibc `crypt()` 多组向量对拍），已有哈希能校验通过就不动、密码变了才换盐重算，并把结果写进 `var/log/fnpocket/account.log`（`java account: shadow 改写 $6$ 哈希，自检=ok`）；`fnpocket-init.sh` 检测到 App 已预置（passwd 有账号 + shadow 是 `$6$`）就跳过 useradd/chpasswd，只保留兜底分支。
- **登录缓存与管理员组（v0.6.3）**：反汇编 `handlers/user.hdl` 确认登录走的不是 PAM，而是 `getpwnam_q`/`getgrnam_q` 查询 trim 启动时建立的 `/etc/passwd`、`/etc/group` 内存缓存（`cache_passwd_group`），再用 `crypt()` 比对缓存里的 shadow 哈希；v0.6.2 在 trim 启动后才写账号，缓存里查不到 `admin`，所以密码正确也返回“密码错误”。修复：把 Linux 账号（passwd/shadow/Administrators 组）的创建提前到 trim 主服务启动之前；`gpasswd` 在 PRoot 下创建 `/etc/group.lock` 会报 ENOENT，改为直接用 python3 补写 `/etc/group`、`/etc/gshadow` 的 `Administrators` 成员；数据库里的 `users`/`groups` 记录仍在 trim 建表后补写；`account.log` 增加 shadow 哈希与 App 密码的一致性自检（`shadow verify: ok`）。
- **账号环境诊断（v0.6.1）**：核对官方 rootfs 后确认 fnOS 的登录密码校验走 Linux 用户体系——`usersrv` 维护 `/etc/passwd`、`/etc/shadow`（调用 `/usr/trim/bin/useradd`、`chpasswd`），`accountsrv` 只做认证，且镜像里默认没有任何 uid≥1000 的普通用户。也就是说新库若从未完成“初始化向导”建管理员，登录页填什么都会报密码错误。日志导出新增「账号环境」：列出 `/etc/passwd` 中 uid≥1000 的用户、对应 `/etc/shadow` 是否已设置密码（只报状态不导出哈希）、`/usr/trim/etc` 文件清单。
- **没有管理员账号导致登录永远报密码错误（v0.6.2）**：v0.6.1 日志确认容器里 `/etc/passwd` 只有 `libvirt-qemu`，没有任何 uid≥1000 的普通用户——fnOS 登录校验 Linux 用户体系（`/etc/passwd` + `/etc/shadow` + `Administrators` 组），新库从未走过「初始化向导」，账号不存在时前端一律显示密码错误。修复：启动脚本把 App 里显示的账号密码（`FNPOCKET_USER`/`FNPOCKET_PASS`）传入容器，`fnpocket-init.sh` 在 trim 建表完成后按 `user.add1000` 流程补建 uid 1000 管理员：`/usr/trim/bin/useradd -m -u 1000 -g 1000 -s /bin/bash` 建用户 → `chpasswd` 用该密码写 `/etc/shadow`（失败时用 rootfs 自带 python3 生成 SHA-512 哈希兜底）→ `gpasswd -a … Administrators` 加入管理员组 → 补 `groups`(1000/1001) 与 `users`(uid 1000) 表记录；已存在且已设置过密码的账号不会被覆盖。另修正日志里的端口探测：Android 10+ 不允许读 `/proc/net/tcp`、主线程做网络 IO 会抛 `NetworkOnMainThreadException`，改为子线程直接建连探测 5666/5665/5432 并请求 HTTP，日志导出追加 `account.log`。
- **日志导出修复（v0.5.4）**：v0.4.1 把 toybox tar 的上千行报错整段写进一条日志，日志正文被撑到上百 KB，导出时又按 60000 字从**开头**截断（`substring(0, 60000)`），结果分享出去只有旧 tar 报错、看不到后面的安装与启动记录。现在 `FnLog` 单条日志上限 2000 字（超出加“共 N 字，已截断”）；导出改为保留各段**末尾**（App 日志 30 KB、`init.log` 24 KB、`postgres.log` 12 KB、`console.log` 4 KB），整体超 60000 字时也只省略前部并标注“前面 N 字已省略”；`FnLog.tail` 在轮转后会把 `fnpocket.log.1` 的结尾接上。
- **连不上 5666 的自愈与等待（v0.5.3）**：真机点完安装后立即打开 WebUI 常看到 `ERR_CONNECTION_REFUSED`，原因一是容器里 postgres/trims/nginx/fnos_bridge 依次起来要几十秒，二是 MIUI 等系统可能把后台进程回收。v0.5.3 在安装完成、打开 WebUI 前先轮询 `127.0.0.1:5666` 直到能连上（最多 180 秒，状态栏显示“等待飞牛后台服务启动 · 已等待 N 秒”）；WebUI 里若仍连不上，不再把裸错误页给用户，而是盖一层“飞牛后台正在启动”提示，每 1.5 秒自动重试、记录已等待秒数，并每 6 秒遍历 `/proc` 看带 rootfs 参数的 proot 是否还活着，发现容器已退出就按现有 `start-fnos.sh` 自动重新拉起；同时提供“立即重试 / 查看运行日志 / 返回 FnPocket 设置”。
- **空间复用与残留清理（v0.5.2）**：v0.4.x 把系统包下在私有目录 `files/fnos/cache/fnos-rootfs.bin`，v0.5.x 优先用公共 `Download/FnPocket/fnos-rootfs.bin` 并仍回退检查旧私有缓存，所以覆盖安装 v0.5.2 能直接复用 v0.4.1 下好的包（校验大小与 MD5 后跳过下载）。旧版 toybox tar 失败留下的半截 rootfs 没有 `.fnpocket-rootfs-ok` 标记，启动自检时自动删除并记录释放的空间，不再白占几 GiB。可用存储判定拆成两层：物理必需 =（仍需下载的镜像 2 GiB，可复用则为 0）+ 解压约 6 GiB，不足判 `✕`；加上所选配额后是推荐值（默认 8 GB → 16 GiB），只作 `!` 提醒，因为配额是卷的可用上限、不预占磁盘，装完空间不满只会限制卷写满，不该阻断安装；存储卡片脚注会显示“已检测到之前下载的系统包（x GiB），安装时直接复用”。
- **设备检查逐项写清要求（v0.5.1）**：每条检查拆成标题 + `要求：…` + `当前：…`，左侧和右侧分别用绿色 `✓ 通过` / 琥珀色 `! 提醒（不影响安装）` / 红色 `✕ 不通过` 标出；只有 `✕` 项（非 arm64、Android < 8.0、内存 < 3 GiB、可用存储不足）会禁用安装按钮。各条要求：处理器架构 `arm64-v8a`；Android 版本 `Android 8.0 及以上（API ≥ 26）`；Linux 内核 `主版本 ≥ 4`（建议项）；运行内存 `最低 3 GiB（建议 4 GiB 以上）`；可用存储 `最低 (2 GiB 镜像 + 6 GiB 解压 + 所选预留配额) GiB`；电量与充电 `充电中或电量 ≥ 50%`（建议项）；运行环境 `免 Root 即可运行（Root / Shizuku 为可选增强）`。
- **存储空间滑块刻度对齐（v0.5.1）**：原来刻度文字用 4 个等宽 TextView 居中，滑块停靠位置按 `paddingLeft + (width - 2*padding) * progress / max` 绘制，两者坐标系不同导致「8 GB 文字在滑块右边」。现改为 `TickLabelsView` 用与 `SeekBar` 完全相同的公式和左右边距（16 dp）绘制刻度，并在模拟器上逐像素核对：8 GB 时滑块中心与文字中心同为 x=400，16 GB 时分别为 x=679 / x=680.5（1080 px 截图）。
- **大容量手机档位扩展（v0.5.1）**：不再固定上限 32 GB。4/8/16/32 GB 始终提供，随后按手机可用空间逐级翻倍开放 64/128/256/512 GB（最多 1024 GB）；可留给卷的额度 = 手机可用空间 − 8 GiB（镜像 2 GiB + 解压 6 GiB），滑块最大档自动夹到能放下的最大档位，空余空间足够的 128 GB 手机可选到 64 GB，256 GB 以上手机可选到 128 GB 及以上；档位多时刻度字号自动缩到 10/9 sp 防止互相挤压。
- **WebView 版本**：fnOS 1.2 前端使用了可选链等语法，Android System WebView 低于 Chromium 80 会直接报 `SyntaxError` 卡在加载图。`WebUiActivity` 启动时会读 UA 里的 `Chrome/<版本>`，过低就弹窗提示升级或改用系统浏览器打开。
- **架构**：内置的 PRoot、loader、libtalloc 均为 arm64，x86_64 设备只能体验界面，走不到启动那一步（自检里会标成警告）。
- **依赖内核的能力不可用**：PRoot 跑在 App 沙盒里，Docker、磁盘管理、硬件转码、SMB 挂载之类需要真实内核或特权的东西拿不到。

## 构建与测试

```bash
export GRADLE_USER_HOME=/opt/gradle-home ANDROID_HOME=/opt/android-sdk
/opt/gradle/gradle-8.7/bin/gradle assembleRelease testDebugUnitTest
```

单元测试覆盖：清单区间与 MD5 解析、模拟 ISO 的 offset 分段续传、gzip 校验、错误哈希拦截。
