# Android 小 APK：在线拉取与本地构建

`app/` 是 FnPocket 的安卓端应用，形态对标 iDroid：**安装包只有几十 KB，不含 fnOS 系统本体**。安装后由应用连接在线分发清单，按需下载组件、校验完整性、在本地组装出可启动的 fnOS 用户空间，然后直接打开 5666 飞牛后台。

## 构建要求

- 最低系统版本：**Android 5.0（API 21）**，编译目标 Android 14（API 34）
- Java 8、Gradle 8.7、Android SDK Platform 34 + Build Tools 34.0.0
- 无第三方库依赖，仅使用 Android 框架 API

```bash
export ANDROID_HOME=/path/to/android-sdk
gradle assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

## 运行流程

1. **只读设备检测**：CPU ABI、机型代号、Bootloader 状态、A-only/A-B、内存、内部存储、电量、su 权限、局域网 IP。
2. **准入判定**：arm64-v8a 与已登记机型、BL 解锁、最低内存/存储为硬门槛，不达标时禁用构建按钮。
3. **连接在线清单**：优先拉取 `remote_manifest` 指向的最新清单，失败时回退内置 `assets/manifest.json`；可在「分发源设置」里改成自建清单地址。
4. **断点续传下载**：按机型筛选组件，`Range` 请求续传、写入 `.part` 临时文件、完成后比对 SHA256 并落盘为 `.bin`。
5. **本地构建**：把下载到的 tar.gz 组件解包到应用私有目录 `filesDir/fnos/rootfs`，生成 `start-fnos.sh` 启动脚本，全程不写系统分区。
6. **启动后台**：`start-fnos.sh` 挂载 `/proc`、`/sys`、`/dev`、`/sdcard` 并 chroot 启动 fnOS，随后浏览器访问 `http://<手机IP>:5666`。

## 在线清单格式

```json
{
  "schema": 1,
  "fnos_version": "1.2.1011",
  "source_page": "https://www.fnnas.com/download-arm",
  "source_name": "飞牛 fnOS ARM 官方下载",
  "remote_manifest": "https://raw.githubusercontent.com/FnPocket/manifest/main/manifest.json",
  "webui_port": 5666,
  "default_user": "admin",
  "components": [
    {
      "id": "fnos-rootfs",
      "name": "fnOS ARM 用户空间",
      "url": "https://.../fnos-arm-rootfs-1.2.1011.tar.gz",
      "sha256": "<64位十六进制>",
      "size": 0,
      "required": true,
      "note": "由 FnPocket 构建服务从飞牛官方 ARM 镜像提取"
    }
  ]
}
```

`components` 中带 `devices` 数组的组件只对列出的机型生效，缺省表示通用。url 为空时应用会明确提示「待发布」，不会伪造下载进度。

## 官方下载源实测（2026-12-31）

| 源 | 状态 | 说明 |
|---|---|---|
| `https://iso.liveupdate.fnnas.com/...` | 403 | 腾讯云 CDN Type C 鉴权（`x-error-info: typeC`），带 Referer / Origin / 浏览器 UA 仍拒绝，APK 不可硬编码 |
| `http://thunder.liveupdate.fnnas.com:8080/...` | 200 OK | 官网「迅雷下载」给出的公开直链，免登录免鉴权，`Accept-Ranges: bytes`，Range 返回 206，实测 40~110 MB/s 未见限速 |

内置清单默认指向官方迅雷源的 UEFI ARM ISO（2.98 GiB，官网 MD5 `1e2073528f7ffee774012a6a9646bd98`），因此 APK 能真实断点续传下载并校验官方镜像。因该源是 HTTP 明文 8080 端口，仅在 `network_security_config.xml` 中单独放行 `thunder.liveupdate.fnnas.com`。

## 当前边界

- 官方提供的是整盘 `.img.gz` 与 `.iso`（2~3 GiB），未面向手机提供通用 rootfs。下载链路已打通，但把整盘镜像提取成可 chroot 的 rootfs 仍需构建服务或本地提取模块，故清单里的 whyred 固件组件标注为「待发布」。
- 本地用户空间启动依赖 root 执行 chroot；iDroid 那种免 root 运行，靠的是针对 iOS 用户态写的 ikernel 兼容层，fnOS 没有对应兼容层。
- `scripts/` 下的电脑端检测与原生分区刷入脚本仍保留为可选高级路径，默认 APK 主流程不走刷机。
