#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# DroidDeb In-Container Development & Lightweight Desktop Setup Script
# Run inside the Debian arm64 container (as root).
#
# Installs:
#   - Coding stack: Git, build-essential (GCC/G++/Make), Python 3, Node.js/npm,
#     OpenSSH Server, tmux, ripgrep, and OpenCode CLI
#   - Lightweight Desktop Environment (optional): XFCE4 or LXQt (for local Android X11 display)
#   - VS Code ARM64 (.deb) + wrapper /usr/local/bin/code-droiddeb (--no-sandbox safe for containers)

set -euo pipefail

INSTALL_CODING=1
INSTALL_OPENCODE=1
INSTALL_VSCODE=0
DESKTOP_ENV="none"
DEV_USER="droiddeb"

log() {
    printf '[droiddeb-dev-env] %s\n' "$*"
}

die() {
    printf '[droiddeb-dev-env] ERROR: %s\n' "$*" >&2
    exit 1
}

usage() {
    cat <<'EOF'
DroidDeb Coding Stack & Lightweight Desktop Installer (Debian arm64)
Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.

Usage:
  setup-dev-env.sh [options]

Options:
  --de <none|xfce4|lxqt>  Install lightweight desktop for local Android X11 (default: none)
  --vscode                Install Visual Studio Code ARM64 + container wrapper
  --no-coding             Skip base coding stack (git, compilers, python, node)
  --no-opencode           Skip OpenCode CLI installation
  --user <name>           Non-root developer user (default: droiddeb)
  -h, --help              Show help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --de)
            [[ $# -ge 2 ]] || die "--de requires none | xfce4 | lxqt"
            DESKTOP_ENV="$2"
            shift 2
            ;;
        --vscode)
            INSTALL_VSCODE=1
            shift
            ;;
        --no-coding)
            INSTALL_CODING=0
            shift
            ;;
        --no-opencode)
            INSTALL_OPENCODE=0
            shift
            ;;
        --user)
            [[ $# -ge 2 ]] || die "--user requires a username"
            DEV_USER="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            die "Unknown option: $1"
            ;;
    esac
done

[[ "$(id -u)" -eq 0 ]] || die "Please run setup-dev-env.sh as root inside the Debian container."
case "$DESKTOP_ENV" in
    none|xfce4|lxqt) ;;
    *) die "Unsupported --de '${DESKTOP_ENV}'. Expected: none | xfce4 | lxqt" ;;
esac

export DEBIAN_FRONTEND=noninteractive

log "Updating APT package index..."
apt-get update

if [[ "$INSTALL_CODING" -eq 1 ]]; then
    log "Installing lightweight CLI coding stack & SSH server..."
    apt-get install -y --no-install-recommends \
        ca-certificates \
        curl \
        wget \
        git \
        build-essential \
        pkg-config \
        python3 \
        python3-pip \
        python3-venv \
        nodejs \
        npm \
        openssh-server \
        tmux \
        ripgrep \
        jq \
        unzip \
        htop \
        nano

    mkdir -p /run/sshd
    if [[ ! -f /etc/ssh/ssh_host_ed25519_key ]]; then
        ssh-keygen -A
    fi
    log "Coding stack installed: $(git --version), $(python3 --version), node $(node -v)"
fi

if [[ "$INSTALL_OPENCODE" -eq 1 ]]; then
    log "Installing OpenCode CLI..."
    if command -v npm >/dev/null 2>&1; then
        npm install -g opencode-ai
        log "OpenCode CLI installed via npm: $(command -v opencode || echo '/usr/local/bin/opencode')"
    else
        die "npm is required to install OpenCode CLI (run without --no-coding)."
    fi
fi

if [[ "$DESKTOP_ENV" != "none" ]]; then
    log "Installing lightweight desktop environment (${DESKTOP_ENV}) for local Android X11 display..."
    apt-get install -y --no-install-recommends \
        dbus-x11 \
        x11-xserver-utils \
        pulseaudio-utils \
        fonts-dejavu-core \
        adwaita-icon-theme

    if [[ "$DESKTOP_ENV" == "xfce4" ]]; then
        apt-get install -y --no-install-recommends \
            xfce4 \
            xfce4-terminal \
            mousepad \
            thunar
    elif [[ "$DESKTOP_ENV" == "lxqt" ]]; then
        apt-get install -y --no-install-recommends \
            lxqt-core \
            openbox \
            qterminal \
            pcmanfm-qt
    fi

    cat > /usr/local/bin/droiddeb-start-gui <<EOF
#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
set -euo pipefail
export DISPLAY="\${DISPLAY:-:0}"
export PULSE_SERVER="\${PULSE_SERVER:-127.0.0.1:4713}"
export XDG_RUNTIME_DIR="\${XDG_RUNTIME_DIR:-/tmp/runtime-\$(id -un)}"
mkdir -p "\$XDG_RUNTIME_DIR"
chmod 700 "\$XDG_RUNTIME_DIR"
if [[ "${DESKTOP_ENV}" == "xfce4" ]]; then
    exec dbus-launch --exit-with-session startxfce4
else
    exec dbus-launch --exit-with-session startlxqt
fi
EOF
    chmod 0755 /usr/local/bin/droiddeb-start-gui
    log "Desktop environment (${DESKTOP_ENV}) ready. Helper: /usr/local/bin/droiddeb-start-gui"
fi

if [[ "$INSTALL_VSCODE" -eq 1 ]]; then
    log "Installing Visual Studio Code (ARM64) and container-safe wrapper..."
    apt-get install -y --no-install-recommends \
        libasound2 \
        libatk-bridge2.0-0 \
        libatk1.0-0 \
        libcups2 \
        libdrm2 \
        libgbm1 \
        libgtk-3-0 \
        libnspr4 \
        libnss3 \
        libxcomposite1 \
        libxdamage1 \
        libxfixes3 \
        libxkbfile1 \
        libxrandr2 \
        xdg-utils

    deb_arch="$(dpkg --print-architecture 2>/dev/null || echo arm64)"
    case "$deb_arch" in
        arm64) vs_os="linux-deb-arm64" ;;
        armhf) vs_os="linux-deb-armhf" ;;
        amd64) vs_os="linux-deb-x64" ;;
        *) die "Official VS Code .deb builds support arm64, armhf, and amd64 (detected: ${deb_arch})." ;;
    esac

    tmp_deb="/tmp/vscode-${deb_arch}.deb"
    curl -fL "https://code.visualstudio.com/sha/download?build=stable&os=${vs_os}" -o "$tmp_deb"
    apt-get install -y "$tmp_deb"
    rm -f "$tmp_deb"

    cat > /usr/local/bin/code-droiddeb <<'EOF'
#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# VS Code ARM64 wrapper for DroidDeb local Android X11 display
set -euo pipefail

export DISPLAY="${DISPLAY:-:0}"
export PULSE_SERVER="${PULSE_SERVER:-127.0.0.1:4713}"
export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/tmp/runtime-$(id -un)}"
mkdir -p "$XDG_RUNTIME_DIR"
chmod 700 "$XDG_RUNTIME_DIR"

EXTRA_FLAGS=(--no-sandbox --disable-gpu-sandbox)

# In non-root PRoot environments /dev/shm may not be tmpfs-backed
if ! df -T /dev/shm 2>/dev/null | grep -qi tmpfs; then
    EXTRA_FLAGS+=(--disable-dev-shm-usage)
fi

if [[ "$(id -u)" -eq 0 ]]; then
    EXTRA_FLAGS+=(--user-data-dir=/root/.vscode-root)
fi

exec /usr/bin/code "${EXTRA_FLAGS[@]}" "$@"
EOF
    chmod 0755 /usr/local/bin/code-droiddeb
    log "VS Code ARM64 installed. Launch on Android X11 with: code-droiddeb"
fi

if id -u "$DEV_USER" >/dev/null 2>&1; then
    chown -R "${DEV_USER}:${DEV_USER}" "/home/${DEV_USER}" 2>/dev/null || true
fi

apt-get clean
rm -rf /var/lib/apt/lists/*
log "DroidDeb development environment setup complete."
