#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# DroidDeb in-container provisioning helper.
# MUST run as root INSIDE the Debian container (unshare+chroot or PRoot).
#
# Actions:
#   base      Repair permissions (including ld-linux & libexec) + machine-id + base tools
#   ssh       Install & configure OpenSSH server, host keys, and password login
#   coding    Install Git, GCC/Make, Python3, Node.js/npm & OpenCode CLI
#   vscode    Install Visual Studio Code (arm64/armhf/amd64) + code-droiddeb wrapper
#   desktop   Install XFCE4 or LXQt + xfonts + xkb + TigerVNC/noVNC + crash-proof configs
#   all       base + ssh + coding + desktop
#   status    Print readiness report

set -euo pipefail

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    sed -n '1,20p' "$0"
    exit 0
fi

ACTION="${1:-base}"
[[ $# -gt 0 ]] && shift

DE="${DROIDDEB_DESKTOP:-xfce4}"
DEV_USER="${DROIDDEB_USER:-droiddeb}"
SSH_PASSWORD="${DROIDDEB_SSH_PASSWORD:-droiddeb}"
ROOT_LOGIN="${DROIDDEB_ROOT_LOGIN:-yes}"
DO_INSTALL=1

while [[ $# -gt 0 ]]; do
    case "$1" in
        --de)         DE="$2"; shift 2 ;;
        --user)       DEV_USER="$2"; shift 2 ;;
        --password)   SSH_PASSWORD="$2"; shift 2 ;;
        --root-login) ROOT_LOGIN="$2"; shift 2 ;;
        --no-install) DO_INSTALL=0; shift ;;
        *)            printf '[droiddeb-provision] ERROR: unknown option: %s\n' "$1" >&2; exit 2 ;;
    esac
done

log()  { printf '[droiddeb-provision] %s\n' "$*"; }
warn() { printf '[droiddeb-provision] WARN: %s\n' "$*" >&2; }
die()  { printf '[droiddeb-provision] ERROR: %s\n' "$*" >&2; exit 1; }

[[ "$(id -u)" -eq 0 ]] || die "must be run as root inside the Debian container"
case "$DE" in xfce4|lxqt) ;; *) die "unsupported desktop '$DE'" ;; esac
case "$ROOT_LOGIN" in yes|no) ;; *) die "--root-login expects yes|no" ;; esac
[[ "$SSH_PASSWORD" != *:* && "$SSH_PASSWORD" != *$'\n'* ]] || die "SSH password invalid"

export DEBIAN_FRONTEND=noninteractive
export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
APT_UPDATED=0

have() { command -v "$1" >/dev/null 2>&1; }

ensure_policy_rc_d() {
    # Prevent Debian dpkg/apt postinst scripts from attempting to start systemd daemons in PRoot/chroot
    if [[ ! -x /usr/sbin/policy-rc.d ]]; then
        printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d
        chmod 0755 /usr/sbin/policy-rc.d 2>/dev/null || true
    fi
}

apt_update_once() {
    ensure_policy_rc_d
    if [[ "$APT_UPDATED" -eq 0 ]]; then
        log "Updating APT index..."
        dpkg --configure -a >/dev/null 2>&1 || true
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
    [[ ${#missing[@]} -eq 0 ]] && return 0
    apt_update_once
    log "Installing: ${missing[*]}"
    apt-get install -y --no-install-recommends \
        -o Dpkg::Options::="--force-confdef" \
        -o Dpkg::Options::="--force-confold" \
        "${missing[@]}" || {
            dpkg --configure -a >/dev/null 2>&1 || true
            apt-get -f install -y --no-install-recommends \
                -o Dpkg::Options::="--force-confdef" \
                -o Dpkg::Options::="--force-confold" "${missing[@]}"
        }
}

ensure_machine_id() {
    # Fresh LXC Debian images often have an empty /etc/machine-id, which crashes dbus/XFCE4/LXQt!
    if [[ ! -s /etc/machine-id ]]; then
        if have dbus-uuidgen; then
            dbus-uuidgen > /etc/machine-id
        else
            printf 'd01ddeb0123456789abcdef012345678\n' > /etc/machine-id
        fi
        chmod 0444 /etc/machine-id 2>/dev/null || true
    fi
    mkdir -p /var/lib/dbus /run/dbus 2>/dev/null || true
    ln -sf /etc/machine-id /var/lib/dbus/machine-id 2>/dev/null || true
}

repair_base_permissions() {
    ensure_policy_rc_d
    for d in /tmp /var/tmp /dev/shm /tmp/.X11-unix; do
        mkdir -p "$d" 2>/dev/null || true
        chmod 1777 "$d" 2>/dev/null || true
    done
    install -d -m 0755 /run/sshd /run/dbus /etc/droiddeb /etc/sudoers.d /etc/ssh/sshd_config.d 2>/dev/null || true
    rm -f /etc/nologin 2>/dev/null || true
    ensure_machine_id

    # In Non-Root PRoot every file already runs under the app UID; skip slow 50k-file ptrace chmod scans!
    if [[ "${DROIDDEB_BACKEND:-}" == "nonroot" ]]; then
        chmod 0755 /usr/local/bin/* 2>/dev/null || true
        return 0
    fi

    chmod 0755 / 2>/dev/null || true
    find /bin /sbin /usr /lib /etc /var /opt /home -type d -exec chmod 0755 {} + 2>/dev/null || true

    local f
    for f in /usr/bin/sudo /usr/bin/passwd /usr/bin/chsh /usr/bin/chfn \
             /usr/bin/newgrp /usr/bin/gpasswd /usr/bin/chage /usr/bin/mount \
             /usr/bin/umount /usr/bin/pkexec /bin/su /usr/bin/su; do
        [[ -e "$f" ]] && chmod 4755 "$f" 2>/dev/null || true
    done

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
    for f in /etc/sudoers.d/*; do [[ -e "$f" ]] && chmod 0440 "$f" 2>/dev/null || true; done
    chmod 0700 /root 2>/dev/null || true
}

ensure_groups() {
    local spec name gid
    for spec in aid_inet:3003 aid_net_raw:3004; do
        name="${spec%:*}"; gid="${spec#*:}"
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
        apt_install ca-certificates curl iproute2 procps sudo passwd || warn "base apt failed"
        repair_base_permissions
    fi
}

set_ssh_password() {
    local lines="" user
    for user in root "$DEV_USER"; do
        id -u "$user" >/dev/null 2>&1 && lines+="$user:$SSH_PASSWORD"$'\n'
    done
    [[ -n "$lines" ]] || return 0
    if printf '%s' "$lines" | chpasswd 2>/dev/null; then
        for user in root "$DEV_USER"; do
            id -u "$user" >/dev/null 2>&1 && usermod -U "$user" 2>/dev/null || true
        done
        log "SSH password updated for root and $DEV_USER"
    elif have openssl; then
        local hash
        hash="$(openssl passwd -6 "$SSH_PASSWORD")"
        for user in root "$DEV_USER"; do
            id -u "$user" >/dev/null 2>&1 && usermod -p "$hash" "$user" 2>/dev/null || true
        done
    fi
}

write_ssh_config() {
    local permit_root="yes"
    [[ "$ROOT_LOGIN" == "no" ]] && permit_root="no"
    cat > /etc/ssh/droiddeb_sshd_config <<EOF
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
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
TCPKeepAlive yes
ClientAliveInterval 60
ClientAliveCountMax 3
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
    [[ -x /usr/sbin/sshd ]] || { warn "openssh-server not installed"; return 1; }
    if ! id -u sshd >/dev/null 2>&1; then
        useradd -r -d /run/sshd -s /usr/sbin/nologin sshd 2>/dev/null || true
    fi
    install -d -m 0755 /run/sshd /var/empty /etc/ssh/sshd_config.d 2>/dev/null || true
    ssh-keygen -A >/dev/null 2>&1 || true
    chmod 0600 /etc/ssh/ssh_host_*_key 2>/dev/null || true
    chmod 0644 /etc/ssh/ssh_host_*_key.pub 2>/dev/null || true
    write_ssh_config
    set_ssh_password
    /usr/sbin/sshd -t -f /etc/ssh/droiddeb_sshd_config || return 1
    log "SSH ready"
}

ensure_coding() {
    ensure_base
    apt_install git build-essential pkg-config python3 python3-pip python3-venv \
        nodejs npm tmux ripgrep jq unzip htop nano wget
    if have npm && ! have opencode; then
        log "Installing OpenCode CLI..."
        npm install -g opencode-ai || warn "opencode-ai npm install returned non-zero"
    fi
    repair_base_permissions
    log "Coding stack & OpenCode ready"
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
        curl -fL "https://code.visualstudio.com/sha/download?build=stable&os=${vs_os}" -o "$tmp_deb"
        apt-get install -y "$tmp_deb"
        rm -f "$tmp_deb"
    fi

    cat > /usr/local/bin/code-droiddeb <<'EOF'
#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
set -euo pipefail
if [[ -z "${DISPLAY:-}" ]] && [[ -s /tmp/droiddeb-active-display ]]; then
    DISPLAY="$(cat /tmp/droiddeb-active-display)"
fi
export DISPLAY="${DISPLAY:-127.0.0.1:1}"
export PULSE_SERVER="${PULSE_SERVER:-127.0.0.1:4713}"
export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/tmp/runtime-${USER:-$(id -u)}}"
export NO_AT_BRIDGE=1
export LIBGL_ALWAYS_SOFTWARE=1
mkdir -p "$XDG_RUNTIME_DIR" && chmod 700 "$XDG_RUNTIME_DIR"
EXTRA_FLAGS=(--no-sandbox --disable-gpu-sandbox --disable-gpu)
if [[ "${DROIDDEB_BACKEND:-}" == "nonroot" ]] || ! df -T /dev/shm 2>/dev/null | grep -qi tmpfs; then
    EXTRA_FLAGS+=(--disable-dev-shm-usage)
fi
[[ "$(id -u)" -eq 0 ]] && EXTRA_FLAGS+=(--user-data-dir="${HOME:-/root}/.vscode-root")
exec /usr/bin/code "${EXTRA_FLAGS[@]}" "$@"
EOF
    chmod 0755 /usr/local/bin/code-droiddeb
    repair_base_permissions
    log "VS Code ready"
}

write_desktop_user_configs() {
    local home_dir
    for home_dir in "/home/$DEV_USER" "/root"; do
        mkdir -p "$home_dir/.config/xfce4/xfconf/xfce-perchannel-xml" "$home_dir/.config/lxqt" \
            "$home_dir/.cache" "$home_dir/.local/share" 2>/dev/null || true

        # Disable XFWM4 hardware compositing so XFCE4 never black-screens/freezes on software X11
        cat > "$home_dir/.config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<channel name="xfwm4" version="1.0">
  <property name="general" type="empty">
    <property name="use_compositing" type="bool" value="false"/>
    <property name="vblank_mode" type="string" value="off"/>
  </property>
</channel>
EOF

        # Pre-configure LXQt window manager to Openbox so LXQt boots cleanly without modal prompt
        cat > "$home_dir/.config/lxqt/session.conf" <<'EOF'
[General]
window_manager=openbox
EOF
    done

    if [[ "${DROIDDEB_BACKEND:-}" != "nonroot" ]]; then
        chown -R "$DEV_USER:$DEV_USER" "/home/$DEV_USER" 2>/dev/null || true
    fi
}

write_gui_helper() {
    cat > /usr/local/bin/droiddeb-start-gui <<'EOF'
#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# DroidDeb Non-Root-First & Root Desktop Session Launcher (XFCE4 / LXQt)
# Modes:
#   builtin   Runs local loopback Xtigervnc (:1, 127.0.0.1:5901 + TCP X11 127.0.0.1:6001)
#             + websockify (127.0.0.1:6080) for DroidDeb's fullscreen DesktopDisplayActivity.
#             Works identically in Non-Root (PRoot) and Root modes!
#   x11       Connects directly to Termux:X11 Unix Domain Socket (/tmp/.X11-unix/X0).
set -u

DE="${1:-xfce4}"
MODE="${2:-builtin}"

unset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER

export USER="${USER:-$(id -un 2>/dev/null || echo droiddeb)}"
export LOGNAME="${LOGNAME:-$USER}"
export HOME="${HOME:-/home/$USER}"
export TMPDIR="${TMPDIR:-/tmp}"
export PULSE_SERVER="${PULSE_SERVER:-127.0.0.1:4713}"

XDG_RUNTIME_DIR="/tmp/runtime-${USER}"
mkdir -p "$XDG_RUNTIME_DIR" 2>/dev/null || true
chmod 0700 "$XDG_RUNTIME_DIR" 2>/dev/null || true
export XDG_RUNTIME_DIR

export XDG_SESSION_TYPE=x11
export XDG_CURRENT_DESKTOP="$([[ "$DE" == "lxqt" ]] && echo LXQt || echo XFCE)"
export XDG_SESSION_DESKTOP="$DE"
export DESKTOP_SESSION="$DE"
export GDK_BACKEND=x11
export GDK_GL=disable
export GTK_CSD=0
export QT_QPA_PLATFORM=xcb
export QT_X11_NO_MITSHM=1
export NO_AT_BRIDGE=1
export LIBGL_ALWAYS_SOFTWARE=1
export GALLIUM_DRIVER=llvmpipe
export MOZ_FAKE_NO_SANDBOX=1
export LANG="${LANG:-C.UTF-8}"
export XDG_CONFIG_HOME="${XDG_CONFIG_HOME:-$HOME/.config}"
export XDG_CACHE_HOME="${XDG_CACHE_HOME:-$HOME/.cache}"
export XDG_DATA_HOME="${XDG_DATA_HOME:-$HOME/.local/share}"
export XDG_DATA_DIRS="/usr/local/share:/usr/share"

mkdir -p "$HOME" "$XDG_CONFIG_HOME/xfce4/xfconf/xfce-perchannel-xml" "$XDG_CONFIG_HOME/lxqt" \
    "$XDG_CACHE_HOME" "$XDG_DATA_HOME" 2>/dev/null || true

# Guarantee crash-proof software configs exist in the active HOME (both Non-Root PRoot & Root)
if [[ ! -s "$XDG_CONFIG_HOME/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml" ]]; then
    cat > "$XDG_CONFIG_HOME/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml" <<'XFCECFG'
<?xml version="1.0" encoding="UTF-8"?>
<channel name="xfwm4" version="1.0">
  <property name="general" type="empty">
    <property name="use_compositing" type="bool" value="false"/>
    <property name="vblank_mode" type="string" value="off"/>
  </property>
</channel>
XFCECFG
fi
if [[ ! -s "$XDG_CONFIG_HOME/lxqt/session.conf" ]]; then
    printf '[General]\nwindow_manager=openbox\n' > "$XDG_CONFIG_HOME/lxqt/session.conf"
fi

# Remove stale ICE/Xauthority lock files that can block session startup in PRoot
rm -f "$HOME/.ICEauthority-c" "$HOME/.ICEauthority-l" "$HOME/.Xauthority-c" "$HOME/.Xauthority-l" 2>/dev/null || true

if [[ "$DE" == "lxqt" ]]; then
    START_BIN="startlxqt"
else
    START_BIN="startxfce4"
fi

if ! command -v "$START_BIN" >/dev/null 2>&1; then
    echo "[droiddeb-gui] ERROR: $START_BIN not installed" >&2
    exit 127
fi

tcp_port_open() {
    (exec 3<>"/dev/tcp/127.0.0.1/$1") >/dev/null 2>&1
}

VNC_PID=""
NOVNC_PID=""
cleanup() {
    [[ -n "$NOVNC_PID" ]] && kill "$NOVNC_PID" 2>/dev/null || true
    [[ -n "$VNC_PID" ]] && kill "$VNC_PID" 2>/dev/null || true
    rm -f /tmp/droiddeb-active-display /tmp/.X1-lock /tmp/.X11-unix/X1 2>/dev/null || true
}
trap cleanup EXIT INT TERM

if [[ "$MODE" == "x11" ]]; then
    REQ_DISPLAY="${DISPLAY:-:0}"
    DISP_NUM="${REQ_DISPLAY#:}"
    DISP_NUM="${DISP_NUM%%.*}"
    if [[ ! -S "/tmp/.X11-unix/X${DISP_NUM}" ]]; then
        echo "[droiddeb-gui] ERROR: Termux:X11 socket /tmp/.X11-unix/X${DISP_NUM} is not active. Start 'termux-x11 :0 &' in Termux first or use Built-in Phone Display." >&2
        exit 2
    fi
    export DISPLAY="$REQ_DISPLAY"
    printf '%s\n' "$DISPLAY" > /tmp/droiddeb-active-display
    echo "[droiddeb-gui] Launching $DE on Termux:X11 DISPLAY=$DISPLAY"
else
    if ! command -v Xtigervnc >/dev/null 2>&1; then
        echo "[droiddeb-gui] ERROR: Xtigervnc not installed. Tap Install/Repair Desktop." >&2
        exit 127
    fi

    # Clean stale locks/processes on :1
    pkill -f 'Xtigervnc :1' 2>/dev/null || true
    pkill -f 'websockify.*6080' 2>/dev/null || true
    rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 2>/dev/null || true
    mkdir -p /tmp/.X11-unix /dev/shm 2>/dev/null || true
    chmod 1777 /tmp /tmp/.X11-unix /dev/shm 2>/dev/null || true

    # Launch Xtigervnc with loopback TCP X11 (-localhost -listen tcp -ac) so Non-Root PRoot
    # never suffers from Xauthority rejections or Android Unix/abstract socket issues.
    Xtigervnc :1 \
        -localhost \
        -listen tcp \
        -ac \
        -rfbport 5901 \
        -geometry 1280x720 \
        -depth 24 \
        -SecurityTypes None \
        -AlwaysShared \
        -AcceptSetDesktopSize=1 \
        -pn \
        >/tmp/droiddeb-xvnc.log 2>&1 &
    VNC_PID=$!

    sleep 0.6
    if ! kill -0 "$VNC_PID" 2>/dev/null; then
        # Fallback if an older Xtigervnc build rejects -listen tcp
        Xtigervnc :1 \
            -localhost \
            -ac \
            -rfbport 5901 \
            -geometry 1280x720 \
            -depth 24 \
            -SecurityTypes None \
            -AlwaysShared \
            -AcceptSetDesktopSize=1 \
            >/tmp/droiddeb-xvnc.log 2>&1 &
        VNC_PID=$!
    fi

    # Wait up to 20s for Xtigervnc to open VNC :5901 or X1 socket (PRoot needs extra headroom)
    READY=0
    for _ in $(seq 1 40); do
        if ! kill -0 "$VNC_PID" 2>/dev/null; then
            echo "[droiddeb-gui] ERROR: Xtigervnc exited early:" >&2
            cat /tmp/droiddeb-xvnc.log >&2 || true
            exit 3
        fi
        if tcp_port_open 5901 || [[ -S /tmp/.X11-unix/X1 ]]; then
            READY=1
            break
        fi
        sleep 0.5
    done
    if [[ "$READY" -ne 1 ]]; then
        echo "[droiddeb-gui] ERROR: Xtigervnc :1 timed out:" >&2
        cat /tmp/droiddeb-xvnc.log >&2 || true
        exit 3
    fi

    # Choose the most reliable DISPLAY: Non-Root PRoot prefers TCP loopback 127.0.0.1:1 (:6001)
    if [[ "${DROIDDEB_BACKEND:-}" == "nonroot" ]] && tcp_port_open 6001; then
        export DISPLAY="127.0.0.1:1"
    elif [[ -S /tmp/.X11-unix/X1 ]]; then
        export DISPLAY=":1"
    elif tcp_port_open 6001; then
        export DISPLAY="127.0.0.1:1"
    else
        export DISPLAY=":1"
    fi
    printf '%s\n' "$DISPLAY" > /tmp/droiddeb-active-display
    echo "[droiddeb-gui] Native VNC display ready on 127.0.0.1:5901 (DISPLAY=$DISPLAY, backend=${DROIDDEB_BACKEND:-auto})"
fi

# Allow local clients & paint dark Obsidian root background immediately (never raw X11 grey)
command -v xhost >/dev/null 2>&1 && xhost +local: >/dev/null 2>&1 || true
command -v xsetroot >/dev/null 2>&1 && xsetroot -solid '#141218' >/dev/null 2>&1 || true

# Start explicit session D-Bus daemon (works reliably inside PRoot & chroot)
if command -v dbus-launch >/dev/null 2>&1; then
    eval "$(dbus-launch --sh-syntax 2>/dev/null || true)"
    export DBUS_SESSION_BUS_ADDRESS DBUS_SESSION_BUS_PID
fi

echo "[droiddeb-gui] Starting $DE session on DISPLAY=$DISPLAY..."
SESSION_PID=""
if [[ "$DE" == "lxqt" ]]; then
    if command -v openbox >/dev/null 2>&1; then
        openbox >/tmp/droiddeb-wm.log 2>&1 &
        sleep 0.6
    fi
    startlxqt >/tmp/droiddeb-session.log 2>&1 &
    SESSION_PID=$!
    sleep 4
    pgrep -x openbox >/dev/null 2>&1 || { command -v openbox >/dev/null 2>&1 && openbox >/tmp/droiddeb-wm.log 2>&1 & }
    pgrep -x lxqt-panel >/dev/null 2>&1 || { command -v lxqt-panel >/dev/null 2>&1 && lxqt-panel >/tmp/droiddeb-panel.log 2>&1 & }
    pgrep -f 'pcmanfm-qt.*desktop' >/dev/null 2>&1 || { command -v pcmanfm-qt >/dev/null 2>&1 && pcmanfm-qt --desktop >/tmp/droiddeb-desk.log 2>&1 & }
else
    startxfce4 >/tmp/droiddeb-session.log 2>&1 &
    SESSION_PID=$!
    sleep 4
    pgrep -x xfwm4 >/dev/null 2>&1 || { command -v xfwm4 >/dev/null 2>&1 && xfwm4 --compositor=off >/tmp/droiddeb-wm.log 2>&1 & }
    pgrep -x xfce4-panel >/dev/null 2>&1 || { command -v xfce4-panel >/dev/null 2>&1 && xfce4-panel >/tmp/droiddeb-panel.log 2>&1 & }
    pgrep -x xfdesktop >/dev/null 2>&1 || { command -v xfdesktop >/dev/null 2>&1 && xfdesktop >/tmp/droiddeb-desk.log 2>&1 & }
fi

if [[ -n "$VNC_PID" ]]; then
    wait "$VNC_PID"
elif [[ -n "$SESSION_PID" ]]; then
    wait "$SESSION_PID"
fi
EOF
    chmod 0755 /usr/local/bin/droiddeb-start-gui
}

apt_cleanup() {
    # Crucial for 8 GB storage Android phones: reclaim APT cache & package lists immediately
    apt-get clean >/dev/null 2>&1 || true
    rm -rf /var/lib/apt/lists/* /tmp/*.deb 2>/dev/null || true
}

ensure_ai() {
    ensure_base
    if [[ ! -x /usr/local/bin/llama-server ]]; then
        log "Installing build tools for universal llama.cpp (ARM64/ARMv7/x86_64/x86)..."
        apt_install git cmake build-essential pkg-config libcurl4-openssl-dev curl ca-certificates \
            || apt_install git cmake build-essential curl ca-certificates
        local build_dir="/tmp/droiddeb-llama-build"
        rm -rf "$build_dir"
        log "Cloning llama.cpp (shallow)..."
        git clone --depth 1 https://github.com/ggml-org/llama.cpp.git "$build_dir"
        log "Compiling portable CPU llama-server (-DGGML_NATIVE=OFF for Unisoc/MediaTek/Snapdragon/Exynos)..."
        cmake -S "$build_dir" -B "$build_dir/build" \
            -DCMAKE_BUILD_TYPE=Release \
            -DBUILD_SHARED_LIBS=OFF \
            -DGGML_NATIVE=OFF \
            -DLLAMA_BUILD_TESTS=OFF \
            -DLLAMA_BUILD_EXAMPLES=OFF \
            -DLLAMA_BUILD_SERVER=ON \
            -DLLAMA_CURL=OFF
        local jobs
        jobs="$(nproc 2>/dev/null || echo 2)"
        [[ "$jobs" -gt 4 ]] && jobs=4
        cmake --build "$build_dir/build" --target llama-server -j"$jobs"
        install -m 0755 "$build_dir/build/bin/llama-server" /usr/local/bin/llama-server
        rm -rf "$build_dir"
    fi
    install -d -m 0755 /var/lib/droiddeb-ai
    apt_cleanup
    repair_base_permissions
    log "Local AI llama-server ready (/usr/local/bin/llama-server)"
}

ensure_desktop() {
    ensure_base

    if [[ "$DO_INSTALL" -eq 1 ]]; then
        apt_install dbus dbus-x11 xauth x11-utils x11-xserver-utils x11-xkb-utils xkb-data \
            xfonts-base fonts-dejavu-core adwaita-icon-theme hicolor-icon-theme \
            shared-mime-info desktop-file-utils pulseaudio-utils \
            tigervnc-standalone-server xterm \
            || apt_install dbus dbus-x11 xauth x11-xserver-utils x11-xkb-utils xkb-data \
               xfonts-base fonts-dejavu-core adwaita-icon-theme tigervnc-standalone-server \
            || warn "some desktop base packages could not be installed"

        if [[ "$DE" == "xfce4" ]]; then
            apt_install xfce4 xfce4-session xfwm4 xfce4-panel xfdesktop4 xfce4-settings \
                xfconf xfce4-terminal thunar mousepad dbus-x11 \
                || apt_install xfce4 xfwm4 xfce4-panel xfdesktop4 xfce4-terminal dbus-x11 \
                || warn "XFCE4 install failed"
        else
            apt_install lxqt-core lxqt-session lxqt-panel lxqt-config openbox qterminal \
                pcmanfm-qt libxcb-xinerama0 libxcb-cursor0 libxkbcommon-x11-0 dbus-x11 \
                || apt_install lxqt-core lxqt-panel openbox qterminal pcmanfm-qt dbus-x11 \
                || warn "LXQt install failed"
        fi
    fi

    ensure_machine_id
    write_gui_helper
    write_desktop_user_configs
    apt_cleanup
    repair_base_permissions
    ensure_user

    local start_bin="startxfce4"
    [[ "$DE" == "lxqt" ]] && start_bin="startlxqt"
    if have "$start_bin"; then
        log "Desktop $DE ready (Native Phone Display + Termux:X11)"
        return 0
    fi
    warn "$start_bin not found"
    return 1
}

print_status() {
    printf 'droiddeb-provision status\n'
    printf '  machine-id    : %s\n' "$([[ -s /etc/machine-id ]] && echo OK || echo MISSING)"
    printf '  openssh sshd  : %s\n' "$([[ -x /usr/sbin/sshd ]] && echo OK || echo MISSING)"
    printf '  opencode cli  : %s\n' "$(have opencode && echo OK || echo MISSING)"
    printf '  xfce4         : %s\n' "$(have startxfce4 && echo OK || echo MISSING)"
    printf '  lxqt          : %s\n' "$(have startlxqt && echo OK || echo MISSING)"
    printf '  xtigervnc     : %s\n' "$(have Xtigervnc && echo OK || echo MISSING)"
    printf '  llama-server  : %s\n' "$([[ -x /usr/local/bin/llama-server ]] && echo OK || echo MISSING)"
}

RC=0
case "$ACTION" in
    base)    ensure_base; apt_cleanup ;;
    ssh)     ensure_ssh || RC=$?; apt_cleanup ;;
    coding)  ensure_coding || RC=$?; apt_cleanup ;;
    vscode)  ensure_vscode || RC=$?; apt_cleanup ;;
    desktop) ensure_desktop || RC=$? ;;
    ai)      ensure_ai || RC=$? ;;
    clean)   apt_cleanup; log "Cleaned APT cache & temp files" ;;
    all)     ensure_base; ensure_ssh || RC=$?; ensure_coding || RC=$?; ensure_desktop || RC=$? ;;
    status)  print_status ;;
    *)       die "unknown action '$ACTION'" ;;
esac
exit "$RC"
