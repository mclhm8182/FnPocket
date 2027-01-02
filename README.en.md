<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="FnPocket" width="96" height="96">
</p>

<h1 align="center">FnPocket</h1>

<p align="center">
  Run fnOS, the NAS system from fn, on an Android phone inside an ordinary app.<br>
  No flashing, no root, not a VM.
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

FnPocket runs fnOS on an Android phone as a NAS inside an app. Install a few-hundred-KB APK, tap once, and it downloads the official root filesystem from fn's server, unpacks it on the device, and starts it under a bundled PRoot user-space runtime — desktop, storage and file manager all work.

## Screenshots

| Screenshot | What it shows |
| --- | --- |
| <img src="docs/screenshots/47-apk-main-v0.7.275.png" width="240"> | **Main screen (app, v0.7.275)** — fnOS account (random password, copyable), storage slider and permissions; version, check-for-updates and repo link at the bottom |
| <img src="docs/screenshots/48-apk-device-check-v0.7.275.png" width="220"> | **Device check expanded (app, v0.7.275)** — processor, system version, kernel, memory, storage, battery and runtime, each with its requirement and current value |
| <img src="docs/screenshots/46-fnos-desktop-phone.png" width="300"> | **fnOS desktop (on the phone)** — the desktop you land on after install, with the status bar and resource bar |
| <img src="docs/screenshots/26-fnos-storage.png" width="420"> | **Storage (in the container)** — the volume size is the 8 GB picked on the slider |
| <img src="docs/screenshots/27-fnos-files.png" width="420"> | **File manager (in the container)** — with the phone's photos and downloads mounted under Phone storage |
| <img src="docs/screenshots/28-fnos-phone-files.png" width="420"> | **Phone storage (in the container)** — the phone's photos and downloads folder right inside the file manager |

The first two screenshots show the current v0.7.275 app UI in an Android emulator; the rest come from the real phone's app UI and the dev setup (official rootfs under qemu). What actually works on hardware today is the status table below. More in [docs/screenshots](docs/screenshots).

## What it can do

- **An ordinary app — no flashing, no root.** Everything runs inside the app sandbox; your Android system and data stay untouched. Uninstalling removes the NAS with it.
- **A few hundred KB download.** The OS is not in the package: on first run it fetches `TRIMFS.TGZ` from fn's official server by fixed byte range (1.95 GiB, resumable, MD5 checked), so the full ISO is not needed. A local image can be imported instead.
- **A working NAS when it's done.** The built-in WebView opens the fnOS desktop with the account filled in; other devices on the same LAN can sign in at `http://<phone-ip>:5666`.
- **App Center installs work.** Tapping Install downloads and decrypts the official FPK, unpacks it, registers the app account and desktop entry, and the app shows up under "Installed" and on the desktop; local `.fpk` upload works too, as does uninstall → reinstall.
- **Storage set by a slider.** 4 GB up to 4/8/16/32 GB tiers (larger phones get more tiers), resizable at any time. Grant "All files access" and the phone's photos and downloads appear under File Manager → Phone storage.
- **A settings panel outside the OS.** Coming back to the app gives you device checks, permissions, storage size, the LAN address, one-tap log export, and a version number with a check-for-updates entry and repo link at the bottom (checking for updates needs GitHub access). The UI follows the system light/dark theme, and the floating Settings button can be dragged and snaps to edges.

## Not supported yet

- **Docker, hardware transcoding, real disk management.** PRoot is a user-space runtime with no kernel mounts or hardware passthrough; storage is a directory volume whose size is a quota, so "create storage pool" (LVM/mkfs) does not work — a default volume is pre-created.
- **Opening an app into its main UI.** Apps install fine, but tapping "Open" to enter the app's own UI does not work yet (blocked by fnOS native OAuth/TRPC), and the mobile client's detail page has no Open button; the download dialog may stay at 0% even though the install succeeded — just close it.
- **Wi-Fi type is wrong.** The phone's real wireless NIC shows up as a wired port; since 0.7.58 CPU, memory, device name and device ID all display correctly.
- **Downloading files to other devices fails.** The file manager browses and shows phone storage, but downloading a file to a computer or another phone fails; not fixed.
- **Daily driver.** Tested on one Redmi Note 5 Pro only, and 4 GB phones are a tight fit; cold start takes ~80 s and desktop icons ~20 s more (eMMC + PRoot overhead on the test device; newer UFS phones are noticeably faster). Do not store important data in it.

## How it works

Phones and fn's NAS are both arm64, so instructions run natively — no QEMU, no Box64. Only the kernel layer is replaced: PRoot emulates the system calls and mounts inside a normal app process, and the official system runs on top.

- **PRoot stands in for `chroot`.** `ptrace` emulates `chroot`, `mount --bind` and UID 0. The gateway listens on 5665 and a storage metadata bridge forwards 5666 to it, avoiding ports 80/443 the app may not bind.
- **Missing system calls filled in.** Android has no System V shared memory, so `libfnpocket-compat.so` emulates `shmget/shmat/shmdt/shmctl` and `shm_open` with mmap'ed shared files, and patches PRoot quirks around `/proc/self/exe`, `statx` and `SO_PEERCRED`.
- **Services started in dependency order.** PostgreSQL → `triminit` creates the `trim` database → `trim` creates its tables → volume registration → the rest. There is no systemd; `fnpocket-init.sh` supervises everything and restarts in 3 seconds.
- **A directory volume as storage.** A directory volume inside the rootfs, plus the `fnos_bridge` metadata bridge and permission shims (`perm_access` / `volume_semantics`), reporting capacity from the slider's quota.

## Status by feature

The table below follows the latest build on a Redmi Note 5 Pro (Android 17, arm64), clicked through item by item; **no other phone has been tested yet**. Download, verification, unpacking, boot and sign-in to the fnOS desktop work, along with App Center installs, storage and browsing phone storage in the file manager; force-stop and relaunch, a full reboot, and a clean uninstall/reinstall (equivalent to a fresh download, verify, unpack and start) also passed, and foreground keep-alive state persists. Earlier features were verified by booting the official rootfs under qemu-aarch64 on an x86_64 host.

| Feature | Status | Notes |
| --- | --- | --- |
| **System install (download / verify / unpack / start)** | Works | On hardware: 1.95 GiB range download, MD5 check, bundled tar extractor, container start |
| **Signing in to the desktop** | Works | Since v0.7.23: admin primary group 1001, `$1$` password hash, a local TFA UDS service to get around only-allow-root under PRoot |
| **Desktop and settings** | Works | fnOS desktop, control panel, personal settings; follows light/dark theme, draggable floating Settings button; some panels are blank, see below |
| **Storage** | Works | Directory volume, capacity from the slider's quota, resizable; 4 GB / 8 GB are synthesized display values, not real Btrfs volumes |
| **File manager (browsing)** | Works | Includes phone storage (requires "All files access"); photos and downloads visible |
| **LAN access** | Works | `http://<phone-ip>:5666`, same backend as the in-app WebView |
| **Hardware info** | Mostly works | Since 0.7.58 CPU and memory are real values, device name and ID display fine; Wi-Fi still shows as a wired port |
| **App center (installing)** | Works | Official FPK download, decrypt, unpack, account and desktop entry registration, full uninstall → reinstall loop, local `.fpk` upload; progress dialog may stay at 0% even though install succeeded |
| **Opening an app into its main UI** | Not working (to fix) | Blocked by fnOS native OAuth / TRPC; no Open button in the mobile client detail page |
| **Check-for-updates entry** | Works | Manual check in the app footer, requires GitHub access |
| **Downloading files to other devices** | Not working (to fix) | Download fails in the browser |
| **Docker, hardware transcoding, LVM disk management** | Not supported | PRoot has no kernel mounts or hardware passthrough |


## Requirements

The in-app setup guide checks these automatically, and failed checks say what is missing.

| Requirement | Details |
| --- | --- |
| **Processor** | arm64-v8a (64-bit ARM). On x86_64 only the UI runs |
| **System** | Android 8.0 or later (API 26) |
| **Kernel** | Linux 4.x or later (advisory; below 4 warns, untested) |
| **Memory** | 3 GiB minimum, 4 GiB or more recommended |
| **Free storage** | System package ~2.0 GiB + unpacked ~6 GiB, plus the reserved quota picked on the slider (8 GB by default) |
| **Battery** | Charging or at least 50% (advisory only) |
| **Root** | Not required; root / Shizuku are optional extras |

## Getting started

1. Grab the latest APK from [Releases](https://github.com/mclhm8182/FnPocket/releases), install it and open it (Android 8.0+, arm64-v8a). APKs ship only as release assets, not in the source tree.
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

[.github/workflows/android.yml](.github/workflows/android.yml) runs the unit tests and builds the APK on every push, uploading it as a workflow artifact. The signing key is not in the repo: it lives in the Actions secret `FNPOCKET_KEYSTORE_B64` (base64 of `fnpocket-release.jks`) and is restored before the build; the password is injected separately through the `FNPOCKET_STORE_PASSWORD` / `FNPOCKET_KEY_PASSWORD` secrets (never in the repo). With all three configured the artifact is release-signed and installs over an existing release build; without a keystore the build falls back to debug signing (installs, but cannot upgrade a release build); with a keystore but no passwords Gradle fails at configuration time. Steps for debugging on a real Redmi phone from a Mac are in [docs/MAC-DEV.md](docs/MAC-DEV.md).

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
├── releases/             # no longer tracked (just a .gitkeep); every build is on the Releases page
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

The code is provided as is, without warranty of any kind. PRoot is a user-space runtime with real compatibility and stability limits — do not keep important data or your only copy in it.

## License

MIT, see [LICENSE](LICENSE).
