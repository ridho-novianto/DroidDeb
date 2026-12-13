# DroidDeb App — System Architecture

**Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.**  
*Proprietary & Source-Available License — see [LICENSE](../LICENSE) and [COPYRIGHT_NOTICE.md](../COPYRIGHT_NOTICE.md).*

---

## 1. High-Level Architecture

```mermaid
flowchart LR
    subgraph Android["Android arm64-v8a Device"]
        UI["Jetpack Compose UI<br/>Debian Dark Crimson Console"]
        VM["DroidDebViewModel<br/>Reactive StateFlow"]
        FGS["DroidDebForegroundService<br/>Notification + PARTIAL_WAKE_LOCK"]
        WEB["EmbeddedWebControlServer<br/>HTTP :8800 + Token Auth"]
        ENG["ContainerEngine + CommandRunner"]
        INT["IntegrityChecker<br/>APK Cert & SHA-256"]

        UI <--> VM
        VM --> FGS
        VM --> WEB
        VM --> ENG
        ENG --> INT

        subgraph DualBackend["Dual-Backend Container Execution"]
            ROOT["Root Backend<br/>libdroiddeb_launcher.so<br/>unshare(NEWNS|NEWPID|NEWUTS) + chroot"]
            NONROOT["Non-Root Backend<br/>proot (--link2symlink)"]
        end

        ENG --> ROOT
        ENG --> NONROOT

        ROOT --> ROOTFS_R["/data/local/droiddeb/rootfs<br/>Debian bookworm/trixie arm64"]
        NONROOT --> ROOTFS_N["filesDir/nonroot/rootfs<br/>Debian bookworm/trixie arm64"]

        X11["Termux:X11 Local Display<br/>/tmp/.X11-unix + DISPLAY=:0"]
        ROOTFS_R -->|"XFCE4 / LXQt / VS Code ARM64"| X11
        ROOTFS_N -->|"XFCE4 / LXQt / VS Code ARM64"| X11
    end

    LAPTOP_SSH["Laptop SSH Client<br/>ssh -p 22/2222 droiddeb@IP"] -->|"TCP SSH"| ROOTFS_R
    LAPTOP_SSH -->|"TCP SSH"| ROOTFS_N
    LAPTOP_WEB["Laptop Web Browser<br/>http://IP:8800"] -->|"Bearer Token / PIN"| WEB
```

---

## 2. Module Breakdown

### 2.1 Android Application (`app/`)
- **`core/RuntimeModels.kt`**: Typed immutable UI/domain state (`ExecutionMode`, `ResolvedBackend`, `DesktopEnvironment`, `SystemTelemetry`, `RootfsCompatStatus`, `DiagnosticCheck`, `IntegrityReport`).
- **`core/ContainerEngine.kt`**:
  - Extracts bundled scripts from `assets/scripts/` into `filesDir/scripts/` with `0755` permissions.
  - Auto-detects `su`, `proot`, `libdroiddeb_launcher.so`, and local X11 Unix socket (`/tmp/.X11-unix`).
  - Separates rootfs paths strictly between Root and Non-Root modes so file ownership (`UID 0` vs app UID) never corrupts across mode switches.
- **`core/SystemMetricsCollector.kt`**: Collects live CPU load (`/proc/stat` with `/proc/loadavg` fallback), thermal zone / battery temperature, `ActivityManager.MemoryInfo`, `StatFs` storage, and local Wi-Fi/LAN IPv4 address.
- **`service/DroidDebForegroundService.kt`**:
  - Runs as a persistent `specialUse` ForegroundService so Android does not kill `sshd` in the background.
  - Prevents double-start via both in-process state checks and shell PID lockfiles (`sshd.pid`).
  - Manages `PARTIAL_WAKE_LOCK` with a 4-hour safety timeout.
- **`web/EmbeddedWebControlServer.kt`**:
  - Lightweight zero-dependency `ServerSocket` HTTP server on port `8800`.
  - Enforces constant-time token comparison (`MessageDigest.isEqual`), per-IP brute-force rate limiting (8 failed attempts / 60s), `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, and an explicit allow-list of actions in `POST /api/action`.
- **`core/IntegrityChecker.kt`**:
  - Reads APK signing certificates (`GET_SIGNING_CERTIFICATES` API 28+ with API 26–27 fallback), computes SHA-256 of the installed APK and deployed script bundle, and checks against `BuildConfig.EXPECTED_RELEASE_CERT_SHA256`.
- **`ui/`**: Jetpack Compose Material 3 dashboard using the Debian Dark Crimson design system (`#10090C` bg, `#160C10` sidebar, `#1D1016` card, `#26151D` elevated, `#3B1E2B` `1.dp` border, `#E11D48`/`#F43F5E` accents, `12.dp` cards, `8.dp` controls). Adapts automatically between persistent left sidebar (`>= 680.dp`) and collapsible crimson drawer on compact phones.

### 2.2 Native C Container Launcher (`native/launcher.c`)
Executes in Root mode with zero external runtime dependencies:
1. Validates UID 0 and rootfs directory.
2. Calls `unshare(CLONE_NEWNS | CLONE_NEWPID | CLONE_NEWUTS)`.
3. Calls `fork()` so the child becomes **PID 1** inside the new PID namespace.
4. Sets mount propagation on `/` to `MS_REC | MS_PRIVATE` so no container mount leaks to the Android host.
5. Mounts `/proc`, `/sys` (with read-only bind fallback), `/dev` (bind), `/dev/pts`, `/dev/shm` (`tmpfs`, default `256M`), `/run` (`tmpfs`, default `64M`), plus optional `-b host:target[:ro]` bind mounts (X11 socket, PulseAudio, `/sdcard`).
6. Calls `sethostname("droiddeb")`, `chroot(rootfs)`, `chdir("/")`, sanitizes environment variables, and optionally drops privileges (`-u 1000:1000`) while retaining Android network GIDs `3003` (`aid_inet`) and `3004` (`aid_net_raw`) via `setgroups()`.
7. Acts as a lightweight PID 1 init supervisor—forwarding `SIGTERM`/`SIGINT`/`SIGHUP` to the workload process group and reaping orphaned zombies until exit.

### 2.3 Container Shell Scripts (`native/scripts/` & `app/src/main/assets/scripts/`)
All scripts enforce `set -euo pipefail`, strict argument validation, and clean exit codes:
- `bootstrap-rootfs.sh`: `debootstrap --variant=minbase` + Android compatibility layer (`aid_inet`, `aid_net_raw`, `APT::Sandbox::User "root";`, `/etc/resolv.conf`, non-root user `droiddeb`).
- `droiddeb-ctl.sh`: Unified dual-mode CLI (`install`, `shell`, `server`, `gui`, `doctor`).
- `setup-dev-env.sh`: Installs CLI coding stack (`git`, `build-essential`, `python3`, `nodejs`/`npm`, `openssh-server`, **OpenCode CLI**), on-demand lightweight desktop (`xfce4` or `lxqt`), and **VS Code ARM64** with `/usr/local/bin/code-droiddeb` wrapper.

---

## 3. Security Model & Realistic Client-Side Anti-Tamper Boundaries

1. **Least-Privilege Daily Sessions**: Everyday coding, OpenCode CLI, XFCE4/LXQt, and VS Code ARM64 run as non-root container user `droiddeb` (UID `1000`) rather than `root`.
2. **Web Control Surface Minimization**:
   - No arbitrary command execution endpoint exists over HTTP.
   - Constant-time token validation prevents timing leaks; per-IP throttling mitigates LAN brute-force attacks.
   - Users are warned in both the Android UI and laptop HTML page to use trusted LANs or SSH port forwarding (`-L 8800:127.0.0.1:8800`).
3. **Honest Client-Side Integrity Boundary**:
   - `IntegrityChecker` helps legitimate users verify that an installed APK matches the official signing key and unmodified scripts.
   - Because Android apps execute on user-owned (and often rooted) hardware, client-side integrity checks can be patched via APK reverse engineering or runtime hooks (e.g., Frida). DroidDeb documents this transparently rather than making false claims of unbreakable client DRM.
