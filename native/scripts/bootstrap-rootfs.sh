#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# DroidDeb Debian arm64 (minbase) Bootstrap & Android Compatibility Setup
#
# Supports:
#   - Debian suite: bookworm (default) or trixie
#   - Architecture: arm64 (aarch64)
#   - Android compatibility layer:
#       * Groups: aid_inet (GID 3003), aid_net_raw (GID 3004)
#       * Default non-root user: droiddeb (UID 1000) in aid_inet & aid_net_raw
#       * APT sandbox fix: APT::Sandbox::User "root";
#       * DNS config: /etc/resolv.conf
#   - Optional tarball packaging for fast deployment on Android devices.

set -euo pipefail

detect_debian_arch() {
    case "$(uname -m)" in
        aarch64|arm64) printf 'arm64' ;;
        armv7l|armv8l|armhf|arm*) printf 'armhf' ;;
        x86_64|amd64) printf 'amd64' ;;
        i686|i386|x86) printf 'i386' ;;
        *) printf 'arm64' ;;
    esac
}

SUITE="bookworm"
ARCH="$(detect_debian_arch)"
MIRROR="http://deb.debian.org/debian"
ROOTFS_DIR=""
TARBALL_OUT=""
APPLY_ONLY=0
FOREIGN_MODE=0
DEFAULT_USER="droiddeb"

log() {
    printf '[droiddeb-bootstrap] %s\n' "$*"
}

die() {
    printf '[droiddeb-bootstrap] ERROR: %s\n' "$*" >&2
    exit 1
}

usage() {
    cat <<'EOF'
DroidDeb Debian arm64 Rootfs Bootstrapper
Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.

Usage:
  bootstrap-rootfs.sh --rootfs <dir> [options]

Options:
  --rootfs <dir>      Target rootfs directory (required)
  --suite <name>      Debian suite: bookworm | trixie (default: bookworm)
  --arch <arch>       Debian arch: arm64 | armhf | amd64 | i386 (default: auto-detected)
  --mirror <url>      Debian APT mirror (default: http://deb.debian.org/debian)
  --user <name>       Default non-root user inside container (default: droiddeb)
  --foreign           Run debootstrap --foreign (for x86_64 host cross-bootstrap)
  --apply-only        Skip debootstrap; only apply Android compatibility layer
  --tarball <file>    Create compressed rootfs tarball (.tar.gz) after setup
  -h, --help          Show help
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --rootfs)
            [[ $# -ge 2 ]] || die "--rootfs requires an argument"
            ROOTFS_DIR="$2"
            shift 2
            ;;
        --suite)
            [[ $# -ge 2 ]] || die "--suite requires an argument"
            SUITE="$2"
            shift 2
            ;;
        --arch)
            [[ $# -ge 2 ]] || die "--arch requires an argument"
            ARCH="$2"
            shift 2
            ;;
        --mirror)
            [[ $# -ge 2 ]] || die "--mirror requires an argument"
            MIRROR="$2"
            shift 2
            ;;
        --user)
            [[ $# -ge 2 ]] || die "--user requires an argument"
            DEFAULT_USER="$2"
            shift 2
            ;;
        --foreign)
            FOREIGN_MODE=1
            shift
            ;;
        --apply-only)
            APPLY_ONLY=1
            shift
            ;;
        --tarball)
            [[ $# -ge 2 ]] || die "--tarball requires an argument"
            TARBALL_OUT="$2"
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

[[ -n "$ROOTFS_DIR" ]] || die "--rootfs <dir> is required"
case "$SUITE" in
    bookworm|trixie) ;;
    *) die "Unsupported suite '$SUITE'. Use 'bookworm' or 'trixie'." ;;
esac
case "$ARCH" in
    arm64|armhf|amd64|i386) ;;
    *) die "Unsupported arch '$ARCH'. Use arm64, armhf, amd64, or i386." ;;
esac

mkdir -p "$ROOTFS_DIR"

run_debootstrap() {
    command -v debootstrap >/dev/null 2>&1 || die "debootstrap not found in PATH"
    [[ "$(id -u)" -eq 0 ]] || die "debootstrap requires root privileges on the build host/device"

    local include_pkgs="ca-certificates,apt-transport-https,gnupg,iproute2,netbase,procps,sudo,locales,nano,curl,openssh-server,dbus,dbus-x11,xauth,x11-utils"
    local args=(
        "--arch=${ARCH}"
        "--variant=minbase"
        "--include=${include_pkgs}"
    )

    if [[ "$FOREIGN_MODE" -eq 1 ]]; then
        args+=("--foreign")
        log "Running cross-architecture debootstrap --foreign (${SUITE}/${ARCH}) into ${ROOTFS_DIR}..."
        debootstrap "${args[@]}" "$SUITE" "$ROOTFS_DIR" "$MIRROR"
        if command -v qemu-aarch64-static >/dev/null 2>&1; then
            log "qemu-aarch64-static detected; completing second-stage debootstrap..."
            cp "$(command -v qemu-aarch64-static)" "${ROOTFS_DIR}/usr/bin/qemu-aarch64-static"
            chroot "$ROOTFS_DIR" /debootstrap/debootstrap --second-stage
            rm -f "${ROOTFS_DIR}/usr/bin/qemu-aarch64-static"
        else
            log "Foreign stage 1 complete. Run '/debootstrap/debootstrap --second-stage' on an arm64 target."
        fi
    else
        log "Running native arm64 debootstrap (${SUITE}/${ARCH}, variant=minbase) into ${ROOTFS_DIR}..."
        debootstrap "${args[@]}" "$SUITE" "$ROOTFS_DIR" "$MIRROR"
    fi
}

append_group_if_missing() {
    local group_file="${ROOTFS_DIR}/etc/group"
    local name="$1"
    local gid="$2"
    local members="$3"

    [[ -f "$group_file" ]] || touch "$group_file"
    if ! grep -qE "^${name}:" "$group_file"; then
        printf '%s:x:%s:%s\n' "$name" "$gid" "$members" >> "$group_file"
        log "Added group ${name} (GID ${gid}) with members: ${members}"
    else
        # Ensure requested members are present without clobbering existing entries
        local line
        line="$(grep -E "^${name}:" "$group_file" | head -n 1)"
        IFS=',' read -r -a req_members <<< "$members"
        local updated="$line"
        for m in "${req_members[@]}"; do
            [[ -z "$m" ]] && continue
            if ! printf '%s' "$updated" | grep -qE "(:,|,)${m}(,|$)"; then
                if [[ "$updated" == *: ]]; then
                    updated="${updated}${m}"
                else
                    updated="${updated},${m}"
                fi
            fi
        done
        if [[ "$updated" != "$line" ]]; then
            local tmp_file
            tmp_file="$(mktemp)"
            awk -v g="${name}" -v rep="${updated}" -F: '$1 == g { print rep; next } { print }' "$group_file" > "$tmp_file"
            mv "$tmp_file" "$group_file"
            chmod 0644 "$group_file"
            log "Updated group ${name} members"
        fi
    fi
}

apply_android_compat_layer() {
    log "Applying Android compatibility layer to ${ROOTFS_DIR}..."

    mkdir -p \
        "${ROOTFS_DIR}/etc/apt/apt.conf.d" \
        "${ROOTFS_DIR}/etc/droiddeb" \
        "${ROOTFS_DIR}/etc/ssh/sshd_config.d" \
        "${ROOTFS_DIR}/run/sshd" \
        "${ROOTFS_DIR}/dev/shm" \
        "${ROOTFS_DIR}/tmp/.X11-unix"

    chmod 1777 "${ROOTFS_DIR}/tmp" "${ROOTFS_DIR}/dev/shm" "${ROOTFS_DIR}/tmp/.X11-unix"
    chmod 0755 "${ROOTFS_DIR}" "${ROOTFS_DIR}/run" "${ROOTFS_DIR}/run/sshd" \
        "${ROOTFS_DIR}/etc" "${ROOTFS_DIR}/etc/ssh" "${ROOTFS_DIR}/etc/ssh/sshd_config.d" 2>/dev/null || true

    # 1. APT Sandbox fix for Android kernels & PRoot (prevents _apt user setgroups/seccomp errors)
    cat > "${ROOTFS_DIR}/etc/apt/apt.conf.d/99droiddeb-sandbox" <<'EOF'
// Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
// DroidDeb Android Compatibility: run APT fetch methods as root inside container
APT::Sandbox::User "root";
Acquire::Languages "none";
EOF

    # 2. Reliable DNS resolver configuration
    rm -f "${ROOTFS_DIR}/etc/resolv.conf"
    cat > "${ROOTFS_DIR}/etc/resolv.conf" <<'EOF'
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# DroidDeb Default DNS Configuration
nameserver 1.1.1.1
nameserver 8.8.8.8
options edns0 trust-ad
EOF

    # 3. Hostname & hosts table
    printf 'droiddeb\n' > "${ROOTFS_DIR}/etc/hostname"
    cat > "${ROOTFS_DIR}/etc/hosts" <<'EOF'
127.0.0.1   localhost droiddeb
::1         localhost ip6-localhost ip6-loopback
EOF

    # 4. Android network groups: aid_inet (3003) and aid_net_raw (3004)
    append_group_if_missing "aid_inet" "3003" "root,_apt,${DEFAULT_USER}"
    append_group_if_missing "aid_net_raw" "3004" "root,${DEFAULT_USER}"

    # 5. Create default non-root user for daily coding & GUI sessions if passwd exists
    if [[ -f "${ROOTFS_DIR}/etc/passwd" ]] && ! grep -qE "^${DEFAULT_USER}:" "${ROOTFS_DIR}/etc/passwd"; then
        printf '%s:x:1000:1000:DroidDeb User:/home/%s:/bin/bash\n' "$DEFAULT_USER" "$DEFAULT_USER" >> "${ROOTFS_DIR}/etc/passwd"
        append_group_if_missing "$DEFAULT_USER" "1000" "$DEFAULT_USER"
        if [[ -f "${ROOTFS_DIR}/etc/shadow" ]] && ! grep -qE "^${DEFAULT_USER}:" "${ROOTFS_DIR}/etc/shadow"; then
            printf '%s:!:19700:0:99999:7:::\n' "$DEFAULT_USER" >> "${ROOTFS_DIR}/etc/shadow"
        fi
        mkdir -p "${ROOTFS_DIR}/home/${DEFAULT_USER}"
        chmod 0755 "${ROOTFS_DIR}/home" "${ROOTFS_DIR}/home/${DEFAULT_USER}" 2>/dev/null || true
        chown 1000:1000 "${ROOTFS_DIR}/home/${DEFAULT_USER}" 2>/dev/null || true
        if [[ -d "${ROOTFS_DIR}/etc/sudoers.d" ]]; then
            printf '%s ALL=(ALL:ALL) NOPASSWD:ALL\n' "$DEFAULT_USER" > "${ROOTFS_DIR}/etc/sudoers.d/90-droiddeb"
            chmod 0440 "${ROOTFS_DIR}/etc/sudoers.d/90-droiddeb"
        fi
        log "Created default non-root container user '${DEFAULT_USER}' (UID 1000)"
    fi

    # 6. Debian APT sources list
    cat > "${ROOTFS_DIR}/etc/apt/sources.list" <<EOF
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
deb ${MIRROR} ${SUITE} main contrib non-free-firmware
deb ${MIRROR} ${SUITE}-updates main contrib non-free-firmware
deb http://security.debian.org/debian-security ${SUITE}-security main contrib non-free-firmware
EOF

    # 7. SSH ready-to-use defaults (password is applied by droiddeb-provision.sh)
    cat > "${ROOTFS_DIR}/etc/ssh/sshd_config.d/00-droiddeb.conf" <<'EOF'
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# DroidDeb: allow password + root login inside the local container.
PermitRootLogin yes
PasswordAuthentication yes
KbdInteractiveAuthentication no
UsePAM no
StrictModes no
UseDNS no
X11Forwarding no
Subsystem sftp internal-sftp
EOF
    chmod 0644 "${ROOTFS_DIR}/etc/ssh/sshd_config.d/00-droiddeb.conf"

    # 8. Restore setuid bits (important when a tarball is repacked/unpacked by Android)
    local suid_file
    for suid_file in usr/bin/sudo usr/bin/passwd usr/bin/chsh usr/bin/chfn \
                     usr/bin/newgrp usr/bin/gpasswd usr/bin/chage usr/bin/mount \
                     usr/bin/umount usr/bin/pkexec bin/su usr/bin/su; do
        if [[ -e "${ROOTFS_DIR}/${suid_file}" ]]; then
            chmod 4755 "${ROOTFS_DIR}/${suid_file}" 2>/dev/null || true
        fi
    done

    # 9. Marker metadata for DroidDeb Doctor
    cat > "${ROOTFS_DIR}/etc/droiddeb/rootfs-release" <<EOF
PRODUCT="DroidDeb App"
COPYRIGHT="Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved."
SUITE="${SUITE}"
ARCH="${ARCH}"
VARIANT="minbase"
DEFAULT_USER="${DEFAULT_USER}"
CREATED_UTC="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
EOF

    log "Android compatibility layer applied successfully."
}

if [[ "$APPLY_ONLY" -eq 0 ]]; then
    run_debootstrap
fi

apply_android_compat_layer

if [[ -n "$TARBALL_OUT" ]]; then
    log "Packaging rootfs tarball to ${TARBALL_OUT}..."
    mkdir -p "$(dirname "$TARBALL_OUT")"
    tar --numeric-owner -czf "$TARBALL_OUT" -C "$ROOTFS_DIR" .
    sha256sum "$TARBALL_OUT" > "${TARBALL_OUT}.sha256"
    log "Tarball ready: ${TARBALL_OUT} (SHA-256 saved to ${TARBALL_OUT}.sha256)"
fi

log "Done."
