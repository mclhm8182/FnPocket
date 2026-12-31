<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="FnPocket" width="96" height="96">
</p>

<h1 align="center">FnPocket</h1>

<p align="center">
  A few-hundred-KB Android app that runs fnOS, the NAS system from fn, on your phone.<br>
  No flashing. No root. No CPU emulation.
</p>

<p align="center">
  <a href="README.md">简体中文</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="#what-it-can-do">What it can do</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="docs/APP.md">Changelog</a> ·
  <a href="docs/MAC-DEV.md">Mac setup</a>
</p>

---

FnPocket runs fnOS on an Android phone as a NAS inside an ordinary app: install the APK, tap once, and it downloads the official root filesystem from fn's servers, unpacks it on the device, and starts it under a bundled PRoot user-space runtime — desktop, storage, file manager and app center included. No bootloader unlock, no system partition touched; uninstalling the app removes everything.

> **Work in progress.** The desktop, storage, files and app center were verified by booting the official rootfs under x86_64 + qemu-aarch64; the login path is still being debugged on a real Redmi Note 5 Pro. Until it works end to end, only debug builds are published — no releases.

## Screenshots

<p align="center">
  <img src="docs/screenshots/39-apk-main-copy-buttons.png" alt="FnPocket app" width="300">
  <img src="docs/screenshots/21-fnos-desktop.png" alt="fnOS desktop" width="300">
  <img src="docs/screenshots/26-fnos-storage.png" alt="Storage" width="300">
</p>

<p align="center">
  The app wizard (account, storage, permissions) · the fnOS desktop · storage space (the 8 GB chosen on the slider)
</p>

More in [docs/screenshots](docs/screenshots).

## What it can do

- **An ordinary app — no flashing, no root.** Everything runs inside the app sandbox; your Android system and data stay untouched. Uninstalling removes the NAS with it.
- **A few hundred KB download.** The OS is not in the package: on first run it fetches `TRIMFS.TGZ` from fn's official server by fixed byte range (1.95 GiB, resumable, MD5 checked), skipping the full ISO. A local image can be imported instead.
- **A working NAS when it's done.** The built-in WebView opens the fnOS desktop with the account filled in; other devices on the same LAN can sign in at `http://<phone-ip>:5666`.
- **Storage set by a slider.** 4 GB up to 4/8/16/32 GB tiers (larger phones get more tiers), changeable at any time afterwards. Grant "All files access" and the phone's photos and downloads show up under File Manager → Phone storage.
- **App center.** Official and community fnOS apps install normally, and `.fpk` files can be installed from the phone's storage (FnVista was installed this way to replace the desktop wallpaper).
- **A settings panel outside the OS.** Coming back to the app gives you device checks, permissions, background keep-alive, the LAN address, and one-tap log export.

## Not supported yet

- **Docker, hardware transcoding, real disk management.** PRoot is a user-space runtime with no kernel mounts or hardware passthrough; storage is a directory volume whose size is a quota, so "create storage pool" (LVM/mkfs) does not work — a default volume is pre-created and ready to use.
- **Daily driver.** Still in bring-up; login is being verified on hardware, and 4 GB phones are a tight fit.
- A few calls that expect a real block device or network probing return errors. Desktop, settings, storage, files and app center are unaffected.

## Getting started

1. Install [releases/FnPocket-v0.6.3.apk](releases/FnPocket-v0.6.3.apk) (Android 8.0+, arm64-v8a).
2. Open it, check the fnOS account (user `admin`, a random 12-character password, copyable), pick a storage size, and turn the permission rows green.
3. Tap "Install fnOS" and wait for download, verification, unpacking and startup; the desktop opens by itself.
4. Later, come back to the app to resize storage or read logs; the floating "Settings" button at the bottom right of the desktop returns to the shell or reloads the page.

## How it works

Only the kernel layer is replaced: phones and fn's NAS are both arm64, so PRoot emulates the system calls and mounts inside a normal app process, and the official system runs on top.

- **PRoot stands in for `chroot`.** `ptrace` emulates `chroot`, `mount --bind` and UID 0. The gateway listens on 5665 and a storage metadata bridge forwards 5666 to it, avoiding ports 80/443 the app may not bind.
- **Missing system calls filled in.** Android has no System V shared memory, so `libfnpocket-compat.so` emulates `shmget/shmat/shmdt/shmctl` and `shm_open` with mmap'ed shared files, and patches PRoot quirks around `/proc/self/exe`, `statx` and `SO_PEERCRED`.
- **Services started in fnOS dependency order.** PostgreSQL → `triminit` creates the `trim` database → `trim` creates its tables → volume registration → the rest. There is no systemd; `fnpocket-init.sh` supervises everything and restarts in 3 seconds.
- **A directory volume as storage.** A directory volume inside the rootfs, plus the `fnos_bridge` metadata bridge and permission shims (`perm_access` / `volume_semantics`), reporting capacity from the slider's quota.

Details in [docs/APP.md](docs/APP.md) and [docs/DEVICE_PORTING.md](docs/DEVICE_PORTING.md).

## FAQ

**Root or flashing required?** No. Everything stays in the app sandbox and goes away with uninstall.

**Where does the OS come from?** In fn's [official ARM download](https://www.fnnas.com/download-arm), `fnos_Mainland-PE_arm_1.2.1011_armsr_3133.iso` contains `TRIMFS.TGZ`, the complete root filesystem: offset `1153030144`, size `2043786507` bytes, MD5 `f627526009d1e6339365cd9508158da0`. The URL needs no auth and supports HTTP Range, so only those 1.95 GiB are fetched. The manifest lives in [manifest.json](app/src/main/assets/manifest.json) and can point at your own mirror.

**Is it usable as a daily NAS yet?** Not yet. Login is still being verified on a real phone; per-version notes are in [docs/APP.md](docs/APP.md).

## Build and debug

Requires JDK 17 and the Android SDK (`platforms;android-34`, `build-tools;34.0.0`, `platform-tools`):

```bash
./gradlew testReleaseUnitTest assembleRelease
```

[.github/workflows/android.yml](.github/workflows/android.yml) runs the unit tests and builds the APK on every push, uploading it as a workflow artifact. The signing key is not in the repo: it lives in the Actions secret `FNPOCKET_KEYSTORE_B64` (base64 of `fnpocket-release.jks`) and is restored before the build so artifacts can install over an existing copy; without the secret the build falls back to debug signing. Steps for debugging on a real Redmi phone from a Mac are in [docs/MAC-DEV.md](docs/MAC-DEV.md).

## Layout

```text
FnPocket/
├── app/                  # Android wizard installer (Gradle, no third-party deps)
│   └── src/main/assets/  # manifest.json, devices.json, fnpocket/ (compat shims, init script, fake NM, storage bridge)
├── releases/             # signed APKs
├── scripts/              # optional advanced path: native partition flashing and device checks
├── devices/              # device profiles (whyred / alioth)
├── docs/                 # app notes, porting guide, Mac guide, screenshots
└── README.md / README.en.md
```

## Credits

- [iDroid](https://github.com/tiann/idroid), [Droidmony](https://github.com/NarYuki/Droidmony), [PocketNT](https://github.com/everettjf/PocketNT), [WinDroid](https://github.com/WindySha/WinDroid): the small-APK + official-download + user-space-runtime shape.
- [100pangci/fnOS-Container-Edition](https://github.com/100pangci/fnOS-Container-Edition): directory volumes, `fnos_bridge`, `perm_access` / `volume_semantics` shims (MPL-2.0; those sources keep their original headers).
- [fnOS ARM downloads](https://www.fnnas.com/download-arm): image and MD5 source.
- [postmarketOS: Xiaomi Redmi Note 5 Pro](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred)): mainline kernel status for whyred.

Not affiliated with fn or Xiaomi. MIT licensed, see [LICENSE](LICENSE).
