#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# DroidDeb in-container provisioning helper.
# MUST run as root INSIDE the Debian container (unshare+chroot or PRoot).
#
# Actions:
#   base      Repair base permissions (including ld-linux & libexec) + iproute2/procps/sudo/curl
#   ssh       Install & configure OpenSSH server, host keys, and password login
#   coding    Install Git, GCC/Make, Python3, Node.js/npm & OpenCode CLI
#   vscode    Install Visual Studio Code (arm64/armhf/amd64) + code-droiddeb wrapper
#   desktop   Install XFCE4 or LXQt + TigerVNC/noVNC fallback + /usr/local/bin/droiddeb-start-gui
#   all       base + ssh + coding + desktop
#   status    Print a readiness report

set -euo pipefail

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    sed -n '1,20p' "$0"
    exit 0
fi

ACTION="${1:-base}"
if [[ $# -gt 0 ]]; then
    shift
fi

DE="${DROIDDEB_DESKTOP:-xfce4}"
DEV_USER="${DROIDDEB_USER:-droiddeb}"
SSH_PASSWORD="${DROIDDEB_SSH_PASSWORD:-droiddeb}"
ROOT_LOGIN="${DROIDDEB_ROOT_LOGIN:-yes}"
DO_INSTALL=1

while [[ $# -gt 0 ]]; do
    case "$1" in
        --de)
            [[ $# -ge 2 ]] || { printf '[droiddeb-provision] ERROR: --de needs a value\n' >&2; exit 2; }
            DE="$2"
            shift 2
            ;;
        --user)
            [[ $# -ge 2 ]] || { printf '[droiddeb-provision] ERROR: --user needs a value\n' >&2; exit 2; }
            DEV_USER="$2"
            shift 2
            ;;
        --password)
            [[ $# -ge 2 ]] || { printf '[droiddeb-provision] ERROR: --password needs a value\n' >&2; exit 2; }
            SSH_PASSWORD="$2"
            shift 2
            ;;
        --root-login)
            [[ $# -ge 2 ]] || { printf '[droiddeb-provision] ERROR: --root-login needs yes|no\n' >&2; exit 2; }
            ROOT_LOGIN="$2"
            shift 2
            ;;
        --no-install)
            DO_INSTALL=0
            shift
            ;;
        -h|--help)
            sed -n '1,20p' "$0"
            exit 0
            ;;
        *)
            printf '[droiddeb-provision] ERROR: unknown option: %s\n' "$1" >&2
            exit 2
            ;;
    esac
done

log() {
    printf '[droiddeb-provision] %s\n' "$*"
}

warn() {
    printf '[droiddeb-provision] WARN: %s\n' "$*" >&2
}

die() {
    printf '[droiddeb-provision] ERROR: %s\n' "$*" >&2
    exit 1
}

[[ "$(id -u)" -eq 0 ]] || die "must be run as root inside the Debian container"

case "$DE" in
    xfce4|lxqt) ;;
    *) die "unsupported desktop '$DE' (expected xfce4 or lxqt)" ;;
esac

case "$ROOT_LOGIN" in
    yes|no) ;;
    *) die "--root-login expects yes or no" ;;
esac

[[ "$SSH_PASSWORD" != *:* && "$SSH_PASSWORD" != *$'\n'* ]] \
    || die "SSH password must not contain ':' or a newline"

export DEBIAN_FRONTEND=noninteractive
export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

APT_UPDATED=0

have() {
    command -v "$1" >/dev/null 2>&1
}

apt_update_once() {
    if [[ "$APT_UPDATED" -eq 0 ]]; then
        log "Updating APT package index..."
        apt-get update -y || true
        APT_UPDATED=1
    fi
}

apt_install() {
    local pkg missing=()
    for pkg in "$@"; do
        if ! dpkg-query -W -f='${Status}' "$pkg" 2>/dev/null | grep -q 'install ok installed'; then
            missing+=("$pkg")
        fi
    done
    if [[ ${#missing[@]} -eq 0 ]]; then
        return 0
    fi
    apt_update_once
    log "Installing packages: ${missing[*]}"
    apt-get install -y --no-install-recommends "${missing[@]}"
}

repair_base_permissions() {
    # Ensure all directories are traversable (0755) by UID 1000 (droiddeb)
    chmod 0755 / 2>/dev/null || true
    find /bin /sbin /usr /lib /etc /var /opt /home -type d -exec chmod 0755 {} + 2>/dev/null || true
    for d in /home /home/"$DEV_USER" /run /etc /etc/droiddeb /opt /srv /mnt /media /usr /usr/local /var; do
        [[ -d "$d" ]] && chmod 0755 "$d" 2>/dev/null || true
    done
    for d in /tmp /var/tmp /dev/shm; do
        mkdir -p "$d" 2>/dev/null || true
        chmod 1777 "$d" 2>/dev/null || true
    done
    install -d -m 0755 /run/sshd /etc/droiddeb /etc/sudoers.d /etc/ssh/sshd_config.d 2>/dev/null || true

    # Restore setuid bits
    local f
    for f in /usr/bin/sudo /usr/bin/passwd /usr/bin/chsh /usr/bin/chfn \
             /usr/bin/newgrp /usr/bin/gpasswd /usr/bin/chage /usr/bin/mount \
             /usr/bin/umount /usr/bin/pkexec /bin/su /usr/bin/su; do
        [[ -e "$f" ]] && chmod 4755 "$f" 2>/dev/null || true
    done

    # Fix executable bits on binaries, dynamic linkers (ld-*.so*), shared libs, and OpenSSH 9.8+ sshd-session
    for d in /bin /sbin /usr/bin /usr/sbin /usr/local/bin /usr/local/sbin /usr/libexec /usr/lib/openssh /usr/lib/dbus-1.0 /usr/lib/xfce4; do
        [[ -d "$d" ]] || continue
        chmod 0755 "$d" 2>/dev/null || true
        find "$d" -type f -exec chmod a+rx {} + 2>/dev/null || true
    done
    for d in /lib /lib64 /usr/lib; do
        [[ -d "$d" ]] || continue
        find "$d" -type f \( -name 'ld-*.so*' -o -name '*.so*' -o -perm /111 \) -exec chmod a+rx {} + 2>/dev/null || true
    done

    if [[ -e /usr/lib/dbus-1.0/dbus-daemon-launch-helper ]]; then
        chown root:messagebus /usr/lib/dbus-1.0/dbus-daemon-launch-helper 2>/dev/null || true
        chmod 4754 /usr/lib/dbus-1.0/dbus-daemon-launch-helper 2>/dev/null || true
    fi

    [[ -e /etc/shadow ]] && chmod 0640 /etc/shadow 2>/dev/null || true
    [[ -e /etc/gshadow ]] && chmod 0640 /etc/gshadow 2>/dev/null || true
    [[ -e /etc/passwd ]] && chmod 0644 /etc/passwd 2>/dev/null || true
    [[ -e /etc/group ]] && chmod 0644 /etc/group 2>/dev/null || true
    [[ -e /etc/resolv.conf ]] && chmod 0644 /etc/resolv.conf 2>/dev/null || true
    [[ -e /etc/hosts ]] && chmod 0644 /etc/hosts 2>/dev/null || true
    [[ -e /etc/sudoers ]] && chmod 0440 /etc/sudoers 2>/dev/null || true
    for f in /etc/sudoers.d/*; do
        [[ -e "$f" ]] && chmod 0440 "$f" 2>/dev/null || true
    done
    chmod 0700 /root 2>/dev/null || true
    rm -f /etc/nologin 2>/dev/null || true
}

ensure_groups() {
    local spec name gid
    for spec in aid_inet:3003 aid_net_raw:3004; do
        name="${spec%:*}"
        gid="${spec#*:}"
        getent group "$name" >/dev/null 2>&1 || groupadd -g "$gid" "$name" 2>/dev/null || true
    done
}

ensure_user() {
    ensure_groups
    if ! id -u "$DEV_USER" >/dev/null 2>&1; then
        useradd -m -s /bin/bash -u 1000 "$DEV_USER" 2>/dev/null \
            || adduser --disabled-password --gecos "" --uid 1000 "$DEV_USER" 2>/dev/null \
            || warn "could not create user $DEV_USER"
    fi
    if id -u "$DEV_USER" >/dev/null 2>&1; then
        install -d -m 0755 "/home/$DEV_USER" 2>/dev/null || true
        chown -R "$DEV_USER:$DEV_USER" "/home/$DEV_USER" 2>/dev/null || true
        chmod 0755 "/home/$DEV_USER" 2>/dev/null || true
        usermod -aG aid_inet,aid_net_raw "$DEV_USER" 2>/dev/null || true
        usermod -s /bin/bash "$DEV_USER" 2>/dev/null || true
        printf '%s ALL=(ALL:ALL) NOPASSWD:ALL\n' "$DEV_USER" > /etc/sudoers.d/90-droiddeb
        chmod 0440 /etc/sudoers.d/90-droiddeb
    fi
    usermod -aG aid_inet,aid_net_raw root 2>/dev/null || true
}

ensure_base() {
    repair_base_permissions
    ensure_user
    if [[ "$DO_INSTALL" -eq 1 ]]; then
        apt_install ca-certificates curl iproute2 procps sudo passwd \
            || warn "some base packages could not be installed (offline?)"
        repair_base_permissions
    fi
}

set_ssh_password() {
    local lines="" user
    for user in root "$DEV_USER"; do
        if id -u "$user" >/dev/null 2>&1; then
            lines+="$user:$SSH_PASSWORD"$'\n'
        fi
    done
    [[ -n "$lines" ]] || return 0
    if printf '%s' "$lines" | chpasswd 2>/dev/null; then
        for user in root "$DEV_USER"; do
            id -u "$user" >/dev/null 2>&1 && usermod -U "$user" 2>/dev/null || true
        done
        log "SSH password applied for root and $DEV_USER"
    elif command -v openssl >/dev/null 2>&1; then
        local hash
        hash="$(openssl passwd -6 "$SSH_PASSWORD")"
        for user in root "$DEV_USER"; do
            id -u "$user" >/dev/null 2>&1 && usermod -p "$hash" "$user" 2>/dev/null || true
        done
        log "SSH password applied via openssl hash"
    else
        warn "chpasswd failed; SSH password login may be rejected"
    fi
}

write_ssh_config() {
    local permit_root="yes"
    if [[ "$ROOT_LOGIN" == "no" ]]; then
        permit_root="no"
    fi

    cat > /etc/ssh/droiddeb_sshd_config <<EOF
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Generated by DroidDeb — safe for Android chroot/PRoot.
AddressFamily inet
ListenAddress 0.0.0.0
PermitRootLogin $permit_root
PasswordAuthentication yes
KbdInteractiveAuthentication no
PubkeyAuthentication yes
PermitEmptyPasswords no
UsePAM no
StrictModes no
UseDNS no
X11Forwarding yes
AllowTcpForwarding yes
AllowAgentForwarding yes
PrintMotd no
PrintLastLog yes
TCPKeepAlive yes
ClientAliveInterval 60
ClientAliveCountMax 3
MaxAuthTries 6
MaxSessions 16
LoginGraceTime 60
Subsystem sftp internal-sftp
HostKey /etc/ssh/ssh_host_ed25519_key
HostKey /etc/ssh/ssh_host_rsa_key
LogLevel INFO
PidFile /run/sshd/sshd.pid
EOF
    chmod 0644 /etc/ssh/droiddeb_sshd_config
}

ensure_ssh() {
    ensure_base

    if [[ "$DO_INSTALL" -eq 1 ]] && [[ ! -x /usr/sbin/sshd ]]; then
        apt_install openssh-server || warn "openssh-server install failed"
        repair_base_permissions
    fi
    [[ -x /usr/sbin/sshd ]] || {
        warn "openssh-server is not installed; check internet connection inside Debian"
        return 1
    }

    if ! id -u sshd >/dev/null 2>&1; then
        useradd -r -d /run/sshd -s /usr/sbin/nologin sshd 2>/dev/null \
            || adduser --system --home /run/sshd --shell /usr/sbin/nologin sshd 2>/dev/null \
            || warn "could not create sshd user"
    fi
    install -d -m 0755 /run/sshd /var/empty /etc/ssh/sshd_config.d 2>/dev/null || true
    ssh-keygen -A >/dev/null 2>&1 || warn "ssh-keygen -A failed"
    chmod 0600 /etc/ssh/ssh_host_*_key 2>/dev/null || true
    chmod 0644 /etc/ssh/ssh_host_*_key.pub 2>/dev/null || true

    write_ssh_config
    set_ssh_password

    if ! /usr/sbin/sshd -t -f /etc/ssh/droiddeb_sshd_config 2>/tmp/droiddeb-sshd-test.err; then
        warn "sshd configuration test failed: $(cat /tmp/droiddeb-sshd-test.err 2>/dev/null)"
        return 1
    fi

    log "SSH ready (user: $DEV_USER & root, root login: $ROOT_LOGIN)"
    return 0
}

ensure_coding() {
    ensure_base
    log "Installing CLI coding stack (Git, GCC/Make, Python3, Node.js/npm, tmux, ripgrep)..."
    apt_install git build-essential pkg-config python3 python3-pip python3-venv \
        nodejs npm tmux ripgrep jq unzip htop nano wget
    if command -v npm >/dev/null 2>&1 && ! command -v opencode >/dev/null 2>&1; then
        log "Installing OpenCode CLI via npm..."
        npm install -g opencode-ai || warn "opencode-ai npm install returned non-zero"
    fi
    repair_base_permissions
    log "Coding stack & OpenCode CLI ready."
}

ensure_vscode() {
    ensure_base
    apt_install curl ca-certificates libasound2t64 libatk-bridge2.0-0 libatk1.0-0 libcups2 \
        libdrm2 libgbm1 libgtk-3-0 libnspr4 libnss3 libxcomposite1 libxdamage1 libxfixes3 \
        libxkbfile1 libxrandr2 xdg-utils \
        || apt_install curl ca-certificates libasound2 libatk-bridge2.0-0 libatk1.0-0 libcups2 \
           libdrm2 libgbm1 libgtk-3-0 libnspr4 libnss3 libxcomposite1 libxdamage1 libxfixes3 \
           libxkbfile1 libxrandr2 xdg-utils || true

    if [[ ! -x /usr/bin/code ]]; then
        local deb_arch vs_os tmp_deb
        deb_arch="$(dpkg --print-architecture 2>/dev/null || echo arm64)"
        case "$deb_arch" in
            arm64) vs_os="linux-deb-arm64" ;;
            armhf) vs_os="linux-deb-armhf" ;;
            amd64) vs_os="linux-deb-x64" ;;
            *) die "Official VS Code .deb supports arm64, armhf, amd64 (detected: $deb_arch)" ;;
        esac
        tmp_deb="/tmp/vscode-${deb_arch}.deb"
        log "Downloading official VS Code (${deb_arch})..."
        curl -fL "https://code.visualstudio.com/sha/download?build=stable&os=${vs_os}" -o "$tmp_deb"
        apt-get install -y "$tmp_deb"
        rm -f "$tmp_deb"
    fi

    cat > /usr/local/bin/code-droiddeb <<'EOF'
#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
set -euo pipefail
export DISPLAY="${DISPLAY:-:0}"
export PULSE_SERVER="${PULSE_SERVER:-127.0.0.1:4713}"
export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/tmp/runtime-$(id -u)}"
export NO_AT_BRIDGE=1
export LIBGL_ALWAYS_SOFTWARE=1
mkdir -p "$XDG_RUNTIME_DIR" && chmod 700 "$XDG_RUNTIME_DIR"
EXTRA_FLAGS=(--no-sandbox --disable-gpu-sandbox)
if ! df -T /dev/shm 2>/dev/null | grep -qi tmpfs; then
    EXTRA_FLAGS+=(--disable-dev-shm-usage)
fi
if [[ "$(id -u)" -eq 0 ]]; then
    EXTRA_FLAGS+=(--user-data-dir=/root/.vscode-root)
fi
exec /usr/bin/code "${EXTRA_FLAGS[@]}" "$@"
EOF
    chmod 0755 /usr/local/bin/code-droiddeb
    repair_base_permissions
    log "VS Code installed (wrapper: /usr/local/bin/code-droiddeb)"
}

write_gui_helper() {
    cat > /usr/local/bin/droiddeb-start-gui <<'EOF'
#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# DroidDeb Desktop GUI Launcher (XFCE4 / LXQt)
# Supports:
#   1. Direct Android screen via local X11 socket (/tmp/.X11-unix, Termux:X11)
#   2. Automatic fallback to Built-in TigerVNC (:5901) + noVNC Web Display (:6080)
#      when Termux:X11 socket is not active, so Desktop GUI ALWAYS works!
set -u

DE="${1:-${DROIDDEB_DESKTOP:-xfce4}}"
MODE="${2:-auto}" # auto | x11 | vnc

export PULSE_SERVER="${PULSE_SERVER:-127.0.0.1:4713}"
XDG_RUNTIME_DIR="/tmp/runtime-$(id -u)"
mkdir -p "$XDG_RUNTIME_DIR" 2>/dev/null || true
chmod 0700 "$XDG_RUNTIME_DIR" 2>/dev/null || true
export XDG_RUNTIME_DIR

export XDG_SESSION_TYPE=x11
export XDG_CURRENT_DESKTOP="$([[ "$DE" == "lxqt" ]] && echo LXQt || echo XFCE)"
export XDG_SESSION_DESKTOP="$DE"
export DESKTOP_SESSION="$DE"
export GDK_BACKEND=x11
export QT_QPA_PLATFORM=xcb
export QT_X11_NO_MITSHM=1
export NO_AT_BRIDGE=1
export LIBGL_ALWAYS_SOFTWARE=1
export GALLIUM_DRIVER=llvmpipe
export LANG="${LANG:-C.UTF-8}"
export XDG_CONFIG_HOME="${XDG_CONFIG_HOME:-$HOME/.config}"
export XDG_CACHE_HOME="${XDG_CACHE_HOME:-$HOME/.cache}"
export XDG_DATA_HOME="${XDG_DATA_HOME:-$HOME/.local/share}"
export XDG_DATA_DIRS="/usr/local/share:/usr/share"
mkdir -p "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$XDG_DATA_HOME" 2>/dev/null || true

if [[ "$DE" == "lxqt" ]]; then
    START_BIN="startlxqt"
else
    START_BIN="startxfce4"
fi

if ! command -v "$START_BIN" >/dev/null 2>&1; then
    echo "[droiddeb-start-gui] ERROR: $START_BIN is not installed yet." >&2
    exit 127
fi

REQ_DISPLAY="${DISPLAY:-:0}"
DISP_NUM="${REQ_DISPLAY#:}"
DISP_NUM="${DISP_NUM%%.*}"

HAS_LOCAL_X11=0
if [[ "$MODE" != "vnc" && -S "/tmp/.X11-unix/X${DISP_NUM}" ]]; then
    HAS_LOCAL_X11=1
fi

VNC_PID=""
NOVNC_PID=""
cleanup() {
    [[ -n "$NOVNC_PID" ]] && kill "$NOVNC_PID" 2>/dev/null || true
    [[ -n "$VNC_PID" ]] && kill "$VNC_PID" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

if [[ "$HAS_LOCAL_X11" -eq 1 ]]; then
    export DISPLAY="$REQ_DISPLAY"
    echo "[droiddeb-start-gui] Connected to local Android X11 socket (/tmp/.X11-unix/X${DISP_NUM}) on DISPLAY=$DISPLAY"
else
    if ! command -v Xtigervnc >/dev/null 2>&1; then
        echo "[droiddeb-start-gui] Local Android X11 socket (/tmp/.X11-unix/X${DISP_NUM}) not active and Xtigervnc not installed." >&2
        echo "[droiddeb-start-gui] Open Termux:X11 first OR tap 'Install / Repair Desktop' to install VNC fallback." >&2
        exit 2
    fi
    rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 2>/dev/null || true
    # Bound strictly to 127.0.0.1 loopback so the desktop renders directly inside
    # DroidDeb's native Android fullscreen display (not exposed to external PC browsers).
    Xtigervnc :1 -geometry 1280x720 -depth 24 -SecurityTypes None -localhost yes -rfbport 5901 >/tmp/droiddeb-xvnc.log 2>&1 &
    VNC_PID=$!
    sleep 1
    export DISPLAY=":1"
    echo "[droiddeb-start-gui] Started local loopback display engine on DISPLAY=:1 (127.0.0.1:5901)"
    if command -v websockify >/dev/null 2>&1 && [[ -d /usr/share/novnc ]]; then
        websockify --web=/usr/share/novnc 127.0.0.1:6080 127.0.0.1:5901 >/tmp/droiddeb-novnc.log 2>&1 &
        NOVNC_PID=$!
        echo "[droiddeb-start-gui] Local Android display bridge ready on 127.0.0.1:6080"
    fi
fi

if command -v dbus-run-session >/dev/null 2>&1; then
    dbus-run-session -- "$START_BIN"
elif command -v dbus-launch >/dev/null 2>&1; then
    dbus-launch --exit-with-session "$START_BIN"
else
    "$START_BIN"
fi
EOF
    chmod 0755 /usr/local/bin/droiddeb-start-gui
}

ensure_desktop() {
    ensure_base

    if [[ "$DO_INSTALL" -eq 1 ]]; then
        apt_install dbus dbus-x11 xauth x11-utils x11-xserver-utils pulseaudio-utils \
            fonts-dejavu-core adwaita-icon-theme hicolor-icon-theme \
            shared-mime-info desktop-file-utils libgl1-mesa-dri mesa-utils \
            tigervnc-standalone-server novnc websockify \
            || apt_install dbus dbus-x11 xauth x11-utils x11-xserver-utils \
               fonts-dejavu-core adwaita-icon-theme tigervnc-standalone-server novnc websockify \
            || warn "some desktop base packages could not be installed"

        if [[ "$DE" == "xfce4" ]]; then
            apt_install xfce4 xfce4-terminal thunar mousepad dbus-x11 \
                || warn "XFCE4 install failed"
        else
            apt_install lxqt-core lxqt-session lxqt-panel openbox qterminal pcmanfm-qt dbus-x11 \
                || apt_install lxqt-core openbox qterminal pcmanfm-qt dbus-x11 \
                || warn "LXQt install failed"
        fi
    fi

    write_gui_helper
    repair_base_permissions
    ensure_user

    local home_dir="/home/$DEV_USER"
    install -d -m 0755 "$home_dir" 2>/dev/null || true
    install -d -m 0700 "$home_dir/.config" "$home_dir/.cache" "$home_dir/.local/share" 2>/dev/null || true
    chown -R "$DEV_USER:$DEV_USER" "$home_dir" 2>/dev/null || true

    local start_bin="startxfce4"
    [[ "$DE" == "lxqt" ]] && start_bin="startlxqt"
    if command -v "$start_bin" >/dev/null 2>&1; then
        log "Desktop $DE ready (Termux:X11 :0 + Built-in VNC :5901 / Web :6080 fallback)"
        return 0
    fi

    warn "$start_bin not found; desktop $DE is not installed"
    return 1
}

print_status() {
    printf 'droiddeb-provision status\n'
    printf '  user          : %s\n' "$DEV_USER"
    printf '  iproute2 (ip) : %s\n' "$(have ip && echo OK || echo MISSING)"
    printf '  openssh sshd  : %s\n' "$([[ -x /usr/sbin/sshd ]] && echo OK || echo MISSING)"
    printf '  opencode cli  : %s\n' "$(have opencode && echo OK || echo MISSING)"
    printf '  vscode        : %s\n' "$([[ -x /usr/local/bin/code-droiddeb ]] && echo OK || echo MISSING)"
    printf '  xfce4         : %s\n' "$(have startxfce4 && echo OK || echo MISSING)"
    printf '  lxqt          : %s\n' "$(have startlxqt && echo OK || echo MISSING)"
    printf '  tigervnc/novnc: %s\n' "$(have Xtigervnc && echo OK || echo MISSING)"
}

RC=0
case "$ACTION" in
    base)    ensure_base ;;
    ssh)     ensure_ssh || RC=$? ;;
    coding)  ensure_coding || RC=$? ;;
    vscode)  ensure_vscode || RC=$? ;;
    desktop) ensure_desktop || RC=$? ;;
    all)
        ensure_base
        ensure_ssh || RC=$?
        ensure_coding || RC=$?
        ensure_desktop || RC=$?
        ;;
    status)  print_status ;;
    *)       die "unknown action '$ACTION' (expected base|ssh|coding|vscode|desktop|all|status)" ;;
esac

exit "$RC"
