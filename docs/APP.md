# FnPocket App

向导式一键安装器，最低 **Android 8.0（API 26）**，无第三方依赖，Release 包约 50 KB，签名 APK 为 `releases/FnPocket-v0.1.0.apk`。

## 使用流程

1. 打开即自检：arm64-v8a、Android 版本、Linux 内核、内存、可用存储、电量、运行环境。
2. 点「一键安装 fnOS」后自动执行六步：检查镜像 → 下载 fnOS → 校验完整性 → 解包部署 → 适配 Android → 启动后台。
3. 完成后点「打开飞牛后台」，进入 `http://<手机IP>:8000`（fnOS 官方 nginx 监听 8000，80 会跳转 8000）。

## 下载机制

- 清单 `assets/manifest.json` 锁定官方 UEFI ARM ISO 内 `TRIMFS.TGZ` 的字节区间：`offset=1153030144`、`size=2043786507`、`md5=f627526009d1e6339365cd9508158da0`。
- 下载器按 `Range: bytes=<offset+已下载>-<offset+size-1>` 分段续传，校验长度、MD5/SHA256 与 gzip 魔数 `1f8b`，失败自动重来。
- 下载目录在应用私有空间 `files/fnos/cache/`，断点续传文件为 `fnos-rootfs.part`；系统解包到 `files/fnos/rootfs/`。
- 网络仅在 `network_security_config.xml` 中单独放行 `thunder.liveupdate.fnnas.com:8080` 明文 HTTP。

## 启动机制

`files/fnos/start-fnos.sh` 挂载 `/proc`、`/sys`、`/dev`、`/dev/pts`、`/sdcard` 后执行 chroot，依次拉起 `/usr/trim/bin/triminit`、`/usr/trim/bin/system_startup.sh` 与 `/usr/trim/nginx/sbin/nginx`。这一步需要 Shizuku 或 Root 授权；未授权时系统仍会完成下载与解包，App 会提示先授权再点「启动后台」。

## 构建与测试

```bash
export GRADLE_USER_HOME=/opt/gradle-home ANDROID_HOME=/opt/android-sdk
/opt/gradle/gradle-8.7/bin/gradle assembleRelease testDebugUnitTest
```

单元测试覆盖：清单区间与 MD5 解析、模拟 ISO 的 offset 分段续传、gzip 校验、错误哈希拦截。
