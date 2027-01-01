<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="FnPocket" width="96" height="96">
</p>

<h1 align="center">FnPocket</h1>

<p align="center">
  Run fnOS, the NAS system from fn, on an Android phone inside an ordinary app.<br>
  No flashing. No root. No CPU emulation.
</p>

<p align="center">
  <a href="README.md">简体中文</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="#what-it-can-do">What it can do</a> ·
  <a href="#how-it-works">How it works</a> ·
  <a href="#documentation">Documentation</a> ·
  <a href="#license">License</a>
</p>

---

FnPocket runs fnOS on an Android phone as a NAS inside an app. Install a few-hundred-KB APK, tap once, and it downloads the official root filesystem from fn's server, unpacks it on the device, and starts it under a bundled PRoot user-space runtime — desktop, storage, file manager and app center included.

> **Work in progress.** The desktop, storage, files and app center were verified by booting the official rootfs under x86_64 + qemu-aarch64; the login path is still being debugged on a real Redmi Note 5 Pro. Until it works end to end, only debug builds are published — no releases.

## Screenshots

| Screenshot | What it shows |
| --- | --- |
| <img src="docs/screenshots/44-apk-main-full-page.png" width="240"> | **Main screen, full page (app)** — from the title and fnOS account (random password, copyable) through the storage slider and permissions down to the device check and the Install button |
| <img src="docs/screenshots/43-apk-device-check-requirements.png" width="220"> | **Device check expanded (app)** — processor, system version, kernel, memory and storage, each with its requirement and current value |
| <img src="docs/screenshots/21-fnos-desktop.png" width="420"> | **fnOS desktop (in the container)** — the desktop you land on after install |
| <img src="docs/screenshots/26-fnos-storage.png" width="420"> | **Storage (in the container)** — the volume size is the 8 GB picked on the slider |
| <img src="docs/screenshots/27-fnos-files.png" width="420"> | **File manager (in the container)** — with the phone's photos and downloads mounted under Phone storage |
| <img src="docs/screenshots/30-fnos-appcenter.png" width="420"> | **App center (in the container)** — official and community apps, plus manual `.fpk` install |

More in [docs/screenshots](docs/screenshots).

## What it can do

- **An ordinary app — no flashing, no root.** Everything runs inside the app sandbox; your Android system and data stay untouched. Uninstalling removes the NAS with it.
- **A few hundred KB download.** The OS is not in the package: on first run it fetches `TRIMFS.TGZ` from fn's official server by fixed byte range (1.95 GiB, resumable, MD5 checked), so the full ISO is not needed. A local image can be imported instead.
- **A working NAS when it's done.** The built-in WebView opens the fnOS desktop with the account filled in; other devices on the same LAN can sign in at `http://<phone-ip>:5666`.
- **Storage set by a slider.** 4 GB up to 4/8/16/32 GB tiers (larger phones get more tiers), resizable at any time. Grant "All files access" and the phone's photos and downloads appear under File Manager → Phone storage.
- **App center.** Official and community fnOS apps install normally, and `.fpk` files can be installed from the phone's storage (FnVista was installed this way to replace the desktop wallpaper).
- **A settings panel outside the OS.** Coming back to the app gives you device checks, permissions, storage size, the LAN address, and one-tap log export.

## Not supported yet

- **Docker, hardware transcoding, real disk management.** PRoot is a user-space runtime with no kernel mounts or hardware passthrough; storage is a directory volume whose size is a quota, so "create storage pool" (LVM/mkfs) does not work — a default volume is pre-created.
- **Daily driver.** Still in bring-up; login is being verified on hardware, and 4 GB phones are a tight fit.
- A few calls that expect a real block device or network probing return errors. Desktop, settings, storage, files and app center are unaffected.

## How it works

Phones and fn's NAS are both arm64, so only the kernel layer is replaced: PRoot emulates the system calls and mounts inside a normal app process, and the official system runs on top.

- **PRoot stands in for `chroot`.** `ptrace` emulates `chroot`, `mount --bind` and UID 0. The gateway listens on 5665 and a storage metadata bridge forwards 5666 to it, avoiding ports 80/443 the app may not bind.
- **Missing system calls filled in.** Android has no System V shared memory, so `libfnpocket-compat.so` emulates `shmget/shmat/shmdt/shmctl` and `shm_open` with mmap'ed shared files, and patches PRoot quirks around `/proc/self/exe`, `statx` and `SO_PEERCRED`.
- **Services started in dependency order.** PostgreSQL → `triminit` creates the `trim` database → `trim` creates its tables → volume registration → the rest. There is no systemd; `fnpocket-init.sh` supervises everything and restarts in 3 seconds.
- **A directory volume as storage.** A directory volume inside the rootfs, plus the `fnos_bridge` metadata bridge and permission shims (`perm_access` / `volume_semantics`), reporting capacity from the slider's quota.

## Status by feature

Everything except the login path was verified by booting the official rootfs on an x86_64 host under qemu-aarch64; the full install path on real hardware (Redmi Note 5 Pro) is still being brought up.

| Feature | Status | Notes |
| --- | --- | --- |
| **Desktop and settings** | Works | fnOS desktop, control panel, personal settings, hardware info, resource monitor |
| **Storage** | Works | Directory volume, capacity from the slider's quota, resizable |
| **File manager** | Works | Includes phone storage (requires "All files access") |
| **App center** | Works | Official and community apps; manual `.fpk` install (FnVista tested) |
| **LAN access** | Works | `http://<phone-ip>:5666`, same backend as the in-app WebView |
| **System install (download / verify / unpack)** | In bring-up | Download, MD5 check and the bundled tar extractor pass on hardware; the full boot chain is being verified |
| **Signing in to the desktop** | In bring-up | Since v0.6.5 the admin account is written by the app before the container starts (Java-computed `$6$` hash) instead of useradd/chpasswd inside PRoot; awaiting hardware confirmation |
| **Docker, hardware transcoding, real disk management** | Not supported | PRoot has no kernel mounts or hardware passthrough |

## Requirements

The in-app setup guide checks these automatically, and failed checks say what is missing.

| Requirement | Details |
| --- | --- |
| **Processor** | arm64-v8a (64-bit ARM). On x86_64 only the UI runs |
| **System** | Android 8.0 or later (API 26) |
| **Kernel** | Linux 4.x or later (advisory only) |
| **Memory** | 3 GiB minimum, 4 GiB or more recommended |
| **Free storage** | System package ~2.0 GiB + unpacked ~6 GiB, plus the reserved quota picked on the slider (8 GB by default) |
| **Battery** | Charging or at least 50% (advisory only) |
| **Root** | Not required; root / Shizuku are optional extras |

## Getting started

1. Download [releases/FnPocket-v0.6.5.apk](releases/FnPocket-v0.6.5.apk), install it and open it (Android 8.0+, arm64-v8a).
2. Follow the three steps on the welcome screen:
   - **Check device:** processor, system version, kernel, memory, storage, battery.
   - **Account and storage:** the fnOS account (user `admin`, a random 12-character password, copyable), a storage size on the slider, and the permission rows turned green.
   - **Install the system:** "Install fnOS" downloads `TRIMFS.TGZ` by byte range, verifies MD5, unpacks, adapts and starts the container. An image already on the phone can be imported instead.
3. **Open the desktop.** When it finishes, the built-in WebView opens the fnOS desktop with the account filled in. Other devices visit `http://<phone-ip>:5666`.
4. **Afterwards.** The app is the settings panel outside the OS: change storage size, read the LAN address, read logs. The floating "Settings" button on the desktop returns to the shell or reloads the page.

### When something goes wrong

In the app, tap "View logs → Export and share" and attach the file to an issue. It lists service exit codes, port and HTTP probes, and account diagnostics. Per-version notes live in [docs/APP.md](docs/APP.md).

### Building from source

Requires JDK 17 and the Android SDK (`platforms;android-34`, `build-tools;34.0.0`, `platform-tools`):

```bash
export FNPOCKET_STORE_PASSWORD='<from your password manager>'
export FNPOCKET_KEY_PASSWORD='<from your password manager>'
./gradlew testReleaseUnitTest assembleRelease
```

The keystore password is not stored in any repository file; Gradle fails at configuration time if these two variables are missing.

[.github/workflows/android.yml](.github/workflows/android.yml) runs the unit tests and builds the APK on every push, uploading it as a workflow artifact. The signing key is not in the repo: it lives in the Actions secret `FNPOCKET_KEYSTORE_B64` (base64 of `fnpocket-release.jks`) and is restored before the build so artifacts install over an existing copy. The password is injected separately through the `FNPOCKET_STORE_PASSWORD` / `FNPOCKET_KEY_PASSWORD` secrets; the build fails until they are configured. Steps for debugging on a real Redmi phone from a Mac are in [docs/MAC-DEV.md](docs/MAC-DEV.md).

## Documentation

| Document | Contents |
| --- | --- |
| [docs/APP.md](docs/APP.md) | Installer mechanics, the helpers shipped in the APK, per-version debugging notes |
| [docs/DEVICE_PORTING.md](docs/DEVICE_PORTING.md) | Device profiles and checks |
| [docs/MAC-DEV.md](docs/MAC-DEV.md) | Debugging on a real phone from a Mac |
| [docs/screenshots/](docs/screenshots) | All screenshots |
| [README.md](README.md) | 简体中文 |

Layout:

```text
FnPocket/
├── app/                  # Android wizard installer (Gradle, no third-party deps)
│   └── src/main/assets/  # manifest.json, devices.json, fnpocket/ (compat shims, init script, fake NM, storage bridge)
├── releases/             # signed APKs
├── scripts/              # optional advanced path: native partition flashing and device checks
├── devices/              # device profiles (whyred / alioth)
└── docs/                 # app notes, porting guide, Mac guide, screenshots
```

## Credits

- [iDroid](https://github.com/tiann/idroid), [Droidmony](https://github.com/NarYuki/Droidmony), [PocketNT](https://github.com/everettjf/PocketNT), [WinDroid](https://github.com/WindySha/WinDroid): the small-APK + official-download + user-space-runtime shape.
- [100pangci/fnOS-Container-Edition](https://github.com/100pangci/fnOS-Container-Edition): directory volumes, `fnos_bridge`, `perm_access` / `volume_semantics` shims (MPL-2.0; those sources keep their original headers).
- [fnOS ARM downloads](https://www.fnnas.com/download-arm): image range and MD5 source.
- [postmarketOS: Xiaomi Redmi Note 5 Pro](https://wiki.postmarketos.org/wiki/Xiaomi_Redmi_Note_5_Pro_(xiaomi-whyred)): mainline kernel status for whyred.

## Legal

FnPocket is an independent community project, not affiliated with or endorsed by fn or Xiaomi. fnOS and fn are trademarks of fn; Android is a trademark of Google LLC.

This repository contains no fnOS system image and no proprietary components of it: the root filesystem is downloaded from fn's official servers on first run, and complying with fn's license is up to you.

## License

MIT, see [LICENSE](LICENSE).
