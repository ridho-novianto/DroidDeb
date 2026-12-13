# DroidDeb App

**Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.**  
*Proprietary & Source-Available License — see [LICENSE](./LICENSE) and [COPYRIGHT_NOTICE.md](./COPYRIGHT_NOTICE.md).*

DroidDeb App is a lightweight, modular native Android (`.apk`) application for **Android 8.0+ (API 26+)** supporting **all Android processor ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`)** that runs and manages a **`Debian bookworm / trixie` (`minbase`)** Linux container with a **Debian Dark Crimson** server console UI (Jetpack Compose).

---

## Core Capabilities

1. **Dual-Backend Execution (`auto` / `root` / `nonroot`)**
   - **Auto**: Automatically detects `su`/root availability and chooses the optimal backend.
   - **Root Mode**: Uses the bundled static `aarch64` C launcher (`native/launcher.c`) with Linux namespaces (`unshare(CLONE_NEWNS | CLONE_NEWPID | CLONE_NEWUTS)`), `MS_REC | MS_PRIVATE` mount isolation, `/proc`, `/sys`, `/dev`, `/dev/pts`, `/dev/shm` (`tmpfs`), `/run` (`tmpfs`), `fork()` PID 1 supervisor, and `chroot`.
   - **Non-Root Mode**: Runs completely in user-space via `proot` without `su`.
   - **Strict Path Separation**:
     - Root rootfs: `/data/local/droiddeb/rootfs`
     - Non-root rootfs: `<app filesDir>/nonroot/rootfs` (or `$HOME/.droiddeb/rootfs` in CLI)
2. **Android Compatibility Layer (`bootstrap-rootfs.sh`)**
   - `aid_inet` (GID `3003`) & `aid_net_raw` (GID `3004`) mapped to `root`, `_apt`, and non-root user `droiddeb` (UID `1000`).
   - `/etc/apt/apt.conf.d/99droiddeb-sandbox` (`APT::Sandbox::User "root";`).
   - `/etc/resolv.conf` (`1.1.1.1`, `8.8.8.8`).
3. **Mobile Server (`DroidDebForegroundService`)**
   - Persistent Android foreground notification with Quick Stop action.
   - Containerized `sshd` (default port `2222` in Non-Root, `22` or custom in Root) with PID tracking and double-start prevention.
   - **Ready-to-use SSH login**: default password `droiddeb` for both `root` and `droiddeb` (change it in *Mobile Server → SSH Password*; the server restarts automatically to apply it). Configuration lives in `/etc/ssh/droiddeb_sshd_config` (`PermitRootLogin yes`, `PasswordAuthentication yes`, `UsePAM no`, `StrictModes no`).
   - **Root access toggles**: *Allow root SSH login* and *Auto-start Mobile Server on boot* (default ON, handled by `BootReceiver`).
   - Configurable `PARTIAL_WAKE_LOCK` with a 4-hour safety ceiling to protect battery health.
4. **CLI Coding Stack & Direct Android Desktop GUI**
   - Headless coding stack (`setup-dev-env.sh`): `git`, `build-essential`, `python3`, `nodejs`/`npm`, `tmux`, `ripgrep`, and **OpenCode CLI**.
   - On-demand lightweight desktop (**XFCE4** or **LXQt**) and **VS Code ARM64** (`code-droiddeb` wrapper with `--no-sandbox`) rendered **directly on the Android phone screen** via local X11 Unix Domain Socket (`/tmp/.X11-unix`, e.g., Termux:X11), `DISPLAY=:0`, `PULSE_SERVER`, and `/dev/shm` (`tmpfs`).
   - `droiddeb-provision.sh` repairs rootfs ownership/permissions, SSH, and the desktop stack from inside the container (`base|ssh|desktop|all|status`). The *Desktop & Coding* tab exposes **Install / Repair XFCE4|LXQt + X11 support**, and the GUI launcher uses `dbus-run-session` with a verified X11 display and `XDG_RUNTIME_DIR`.
5. **Laptop Web Control Panel (`EmbeddedWebControlServer`)**
   - Token/PIN-authenticated HTTP server (default port `8800`) designed to be opened from a **laptop browser** over local Wi-Fi/LAN for live telemetry, logs, and allow-listed actions—never arbitrary remote shell execution.
6. **Debian Dark Crimson UI, Doctor & Integrity Verification**
   - Semi-rounded (`12.dp` cards, `8.dp` buttons/chips/bars), `1.dp` `#3B1E2B` borders, `#10090C` background, `#E11D48`/`#F43F5E` Debian crimson accents.
   - Built-in Doctor diagnostics and `IntegrityChecker` (APK signing certificate & SHA-256 verification).

---

## Root vs Non-Root Comparison

| Aspect | Root Mode (`unshare + chroot`) | Non-Root Mode (`proot`) |
|---|---|---|
| **Requires `su` / Root** | Yes | No |
| **Rootfs Path** | `/data/local/droiddeb/rootfs` | `<app filesDir>/nonroot/rootfs` |
| **Default SSH Port** | `22` (customizable 1–65535) | `2222` (customizable 1024–65535) |
| **Performance** | Near-native kernel speed (zero ptrace overhead) | Moderate syscall overhead via `ptrace` |
| **Shared Memory (`/dev/shm`)** | Native `tmpfs` (256M) mounted by `launcher.c` | Host-dependent; VS Code wrapper adds `--disable-dev-shm-usage` automatically |
| **Best For** | Always-on server, heavy builds, VS Code ARM64 | Everyday unrooted Android devices |

---

## Direct Android GUI vs Laptop Web Control

DroidDeb separates local GUI rendering from laptop administration cleanly:

- **Desktop GUI (XFCE4 / LXQt / VS Code ARM64) → Direct on Android Screen**
  - Uses local Unix Domain Socket `/tmp/.X11-unix` (launch **Termux:X11** on Android), `DISPLAY=:0`, `PULSE_SERVER=127.0.0.1:4713`, and `/dev/shm` (`tmpfs`).
  - Zero VNC/browser video streaming overhead; smooth native touchscreen/keyboard/mouse experience directly on the phone or external USB-C monitor.
- **Web Control Panel (Port `8800`) → Laptop Browser**
  - Embedded HTTP server with constant-time Token/PIN authentication and per-IP brute-force rate limiting.
  - Lets you watch CPU/temperature/RAM/storage, inspect logs, and start/stop SSH or Desktop GUI from your laptop browser on trusted Wi-Fi/LAN (or safely over an SSH local port forward `-L 8800:127.0.0.1:8800`).

---

## Build Instructions

### Option 1 (Fastest — Zero Local SDK Required): GitHub Actions Cloud Build
Push this repository to a **private GitHub repository** and open the **Actions** tab. Workflow `.github/workflows/build-droiddeb.yml` automatically:
1. Validates all shell scripts (`bash -n` + `set -euo pipefail`).
2. Cross-compiles `native/launcher.c` statically for **all 4 Android ABIs** (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`) and packages them into `app/src/main/jniLibs/<abi>/libdroiddeb_launcher.so`.
3. Runs unit tests (`gradle testDebugUnitTest`).
4. Builds both Universal **Debug APK** (`DroidDeb-universal-debug.apk`) and **Release APK** (`DroidDeb-universal-release-signed.apk` or `unsigned`) for **Android 8.0+ (API 26+)**.
5. Publishes all binaries + `SHA256SUMS.txt` under the downloadable artifact **`droiddeb-universal-apks`**.

To enable automatic **Signed Release APK** + SHA-256 pinning in GitHub Actions:
1. Run `.\scripts\generate-release-keystore.ps1` locally (or `keytool` on Linux/macOS).
2. Add GitHub Repository Secrets (`Settings → Secrets and variables → Actions`):
   - `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, and optionally `EXPECTED_CERT_SHA256`.
3. Re-run the workflow (`Run workflow`) to download the signed Release APK.

### Option 2: Local Build Prerequisites
- **JDK 17**
- **Android SDK** (Compile SDK `35`, Build Tools `35.x`)
- **Gradle 8.11+** (or Android Studio Ladybug+)
- **For Native C Launcher (`native/launcher.c`)**: `aarch64-linux-musl-gcc`, `aarch64-linux-gnu-gcc`, or Android NDK (`aarch64-linux-android28-clang`)

### 1. Build & Bundle Static `aarch64` Native Launcher
```bash
cd native
# Option A: musl static toolchain (smallest binary)
make musl install-apk

# Option B: Debian/Ubuntu GNU cross-compiler
make gnu install-apk

# Option C: Android NDK
make ndk NDK_TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin" install-apk
```
This installs the static executable into `app/src/main/jniLibs/arm64-v8a/libdroiddeb_launcher.so`, where Android automatically unpacks it with execute permissions inside `applicationInfo.nativeLibraryDir`.

### 2. Configure Release Signing (Recommended)
1. Copy `keystore.properties.example` to `keystore.properties` (never commit `keystore.properties` or `.jks` files).
2. Generate your private signing key:
   ```bash
   keytool -genkeypair -v -keystore droiddeb-release.jks \
     -keyalg RSA -keysize 4096 -validity 10000 -alias droiddeb
   ```
3. Obtain the SHA-256 certificate fingerprint (uppercase hex, no colons) and set `expectedCertSha256` inside `keystore.properties`. This embeds the expected fingerprint into `BuildConfig.EXPECTED_RELEASE_CERT_SHA256` for `IntegrityChecker`.

### 3. Build Android APK (`arm64-v8a`)
```bash
# Debug build
./gradlew assembleDebug

# Signed release build (requires keystore.properties)
./gradlew assembleRelease
```
Output APK: `app/build/outputs/apk/release/app-release.apk`

### 4. Bootstrap Debian `arm64` (`minbase`) Rootfs Tarball
On a Debian/Ubuntu Linux machine (or rooted Android device with `debootstrap`):
```bash
sudo ./native/scripts/bootstrap-rootfs.sh \
  --rootfs /tmp/droiddeb-rootfs \
  --suite bookworm \
  --foreign \
  --tarball /tmp/droiddeb-bookworm-arm64.tar.gz
```
Transfer `droiddeb-bookworm-arm64.tar.gz` to `/sdcard/Download/` and import via `droiddeb-ctl.sh --mode auto install --tarball /sdcard/Download/droiddeb-bookworm-arm64.tar.gz`.

---

## SSH & Desktop Troubleshooting

- **SSH `Connection refused`**: tap **Start Mobile Server**. The app provisions host keys, permissions, and the password before starting `sshd`, then verifies the port is actually listening. Check the log tail in the app (or `<stateDir>/sshd.log`) for the exact `sshd` error.
- **Unknown password**: default is `droiddeb` for both `root` and `droiddeb`. Set a new one in **Mobile Server → SSH Login, Root Access & Boot Policy**; the running server restarts automatically. Inside the container you can also run `passwd`.
- **`droiddeb-launcher: execvp failed: Permission denied`**: the rootfs was extracted without POSIX ownership/modes. Open **Desktop & Coding → Install / Repair … + X11 support** (or run `droiddeb-ctl.sh provision all`), which restores `0755` traversal, home ownership `1000:1000`, and setuid helpers.
- **Desktop exits immediately**: start **Termux:X11** first, then launch XFCE4/LXQt. The GUI helper verifies the display with `xdpyinfo` and prints a clear message when the socket is missing.

---

## Battery & WakeLock Management

- **Headless First**: Keep XFCE4/LXQt stopped when running only SSH or lightweight web APIs—headless mode uses minimal RAM and CPU.
- **WakeLock Policy**: `DroidDebForegroundService` acquires a `PARTIAL_WAKE_LOCK` only when enabled in **Mobile Server**, capped with a **4-hour safety timeout** to prevent runaway battery drain if forgotten.
- **Android Doze & OEM Battery Optimizations**: If long-lived SSH sessions drop when the screen is off, whitelist DroidDeb in Android Battery Settings (*Unrestricted*) while keeping WakeLock enabled only during active server workloads.

---

## Copyright & Licensing

`Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.`

Unauthorized ownership claims, attribution removal, redistribution, repackaging, or commercial exploitation are prohibited. Review [LICENSE](./LICENSE) and [COPYRIGHT_NOTICE.md](./COPYRIGHT_NOTICE.md) for complete terms and our honest disclosure regarding client-side APK integrity checks.
