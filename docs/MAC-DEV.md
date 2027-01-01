# 在 Mac 上继续调试（红米 Note 5 Pro / whyred）

云端沙箱连不到真机，最终验证都在 Mac 上做。这份文档是 Mac 端的最短路径。

## 一次性准备

| 项 | 做法 |
|---|---|
| JDK 17 | `brew install --cask temurin@17`（AGP 8.5.2 要求 JDK 17，不要用 21 以上的默认 JDK） |
| Android SDK | 装 Android Studio 最省事；或只装命令行工具，再 `sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"` |
| adb | 在 `platform-tools` 里；`adb version` 能出版本即可 |
| 签名密钥 | 仓库不再放 `fnpocket-release.jks`（见 README「构建与调试」）。从 Actions Secret 的 base64 还原，或向维护者要一份，放到仓库根目录 |

还原密钥（macOS 自带 base64 用 `-D` 解码）：

```bash
base64 -D -i fnpocket-keystore.b64 -o fnpocket-release.jks
```

`.gitignore` 已经忽略 `*.jks` / `*.b64`，不会被误提交。keystore 口令不写在仓库任何文件里，本地构建前先 `export FNPOCKET_STORE_PASSWORD` / `export FNPOCKET_KEY_PASSWORD`，口令另取（向维护者索取或存到自己的密码管理器）。缺任一变量时 Gradle 配置期会直接报错，不会回退到任何默认口令。

## 红米手机设置

1. 设置 → 我的设备 → 全部参数 → 连续点「MIUI 版本」7 次，打开开发者选项。
2. 设置 → 更多设置 → 开发者选项：打开 **USB 调试**；如果要用电脑装 APK，再打开 **USB 安装**（小米要求先登录小米账号）。
3. 数据线连 Mac，`adb devices` 能看到设备，手机上点「允许 USB 调试」。

## 构建、安装、看日志

```bash
git clone https://github.com/mclhm8182/FnPocket.git
cd FnPocket
# 把 fnpocket-release.jks 放到当前目录
export FNPOCKET_STORE_PASSWORD='<从密码管理器取>'
export FNPOCKET_KEY_PASSWORD='<从密码管理器取>'
./gradlew testReleaseUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

也可以直接用 Android Studio 打开（Gradle JDK 选 17）；或下载 Actions 里对应运行的 artifact 再 `adb install -r`。

```bash
adb logcat -s FnPocket            # App 外壳日志（FnLog 的 TAG）
adb logcat | grep -iE "fnpocket|proot|postgres"   # 容器内输出
```

容器里的 `boot.log`、`account.log`、`trim.log` 等最全的获取方式仍是 App 内「查看日志 → 导出并分享」，导出文件直接发出来即可定位。

## 当前待真机验证的点（v0.6.3，versionCode 27）

- 覆盖安装后能否用 App 里的账号密码登录进 fnOS 桌面。
- 若仍报「密码错误」，导出日志后重点看：
  - `boot.log` 里有没有 `admin user: admin (uid 1000) 已创建并设置密码`、`admin linux account: ...`；
  - `account.log` 里 `shadow verify: ok` 还是 `MISMATCH`、`Administrators group patched for admin`；
  - `端口与 HTTP 探测` 里 5666 / 5665 / 5432 与 HTTP 状态码；
  - `容器服务状态汇总` 里有没有服务异常退出。

## 和云端配合

- 云端改完代码推到 GitHub，Mac 上 `git pull` 后重新构建安装即可；不依赖本地 Android Studio 的话，也可以直接下 Actions 的 artifact。
- GitHub CLI（可选，方便下产物）：`brew install gh && gh auth login`，然后 `gh run download -R mclhm8182/FnPocket` 会把最近一次运行的 artifact 下到当前目录。
- 每轮把 App 导出的日志贴回来，这边接着定位。

> 工作流只做调试构建（artifact），不打 tag、不发 Release；真机全流程跑通后再发正式版本。
