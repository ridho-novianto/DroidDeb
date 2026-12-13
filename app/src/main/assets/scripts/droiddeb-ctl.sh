#!/usr/bin/env bash
# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# DroidDeb Dual-Mode Container Manager (auto | root | nonroot)
#
# Subcommands:
#   install [--tarball <path>] [--suite bookworm|trixie]
#   shell   [--user root|droiddeb] [-c <command>]
#   server  <start|stop|status|restart> [--port <port>] [--password <pw>]
#   gui     <start|stop|status> [--de xfce4|lxqt] [--display :0] [--user droiddeb]
#   provision <base|ssh|desktop|all|status> [--de xfce4|lxqt]
#   doctor

set -euo pipefail

MODE="${DROIDDEB_MODE:-auto}"
DROIDDEB_SUITE="${DROIDDEB_SUITE:-bookworm}"
ROOT_ROOTFS="${DROIDDEB_ROOT_ROOTFS:-/data/local/droiddeb/rootfs}"
NONROOT_BASE="${DROIDDEB_NONROOT_DIR:-${HOME:-/data/local/tmp}/.droiddeb}"
NONROOT_ROOTFS="${NONROOT_BASE}/rootfs"
LAUNCHER_BIN="${DROIDDEB_LAUNCHER_BIN:-/data/local/droiddeb/bin/droiddeb-launcher}"
PROOT_BIN="${DROIDDEB_PROOT_BIN:-$(command -v proot 2>/dev/null || true)}"
X11_HOST_SOCKET_DIR="${DROIDDEB_X11_DIR:-/data/data/com.termux/files/usr/tmp/.X11-unix}"
PULSE_SERVER_ADDR="${DROIDDEB_PULSE_SERVER:-127.0.0.1:4713}"
SSH_PASSWORD="${DROIDDEB_SSH_PASSWORD:-droiddeb}"
ROOT_LOGIN="${DROIDDEB_ROOT_LOGIN:-yes}"
CONTAINER_USER="${DROIDDEB_USER:-droiddeb}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

log() {
    printf '[droiddeb-ctl] %s\n' "$*"
}

die() {
    printf '[droiddeb-ctl] ERROR: %s\n' "$*" >&2
    exit 1
}

usage() {
    cat <<'EOF'
DroidDeb Dual-Mode Container Manager
Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.

Usage:
  droiddeb-ctl.sh [--mode auto|root|nonroot] <command> [options]

Commands:
  install [--tarball <file.tar.gz>] [--suite bookworm|trixie]
      Extract a rootfs tarball or bootstrap Debian arm64 + apply Android compat layer.

  shell [--user root|droiddeb] [-c <cmd>]
      Enter interactive shell or execute a command inside the Debian container.

  server <start|stop|status|restart> [--port <port>] [--password <pw>] [--root-login yes|no]
      Manage containerized sshd daemon with PID tracking & double-start prevention.
      Defaults: port 2222 (nonroot), port 22 (root), password 'droiddeb'.
      The password is applied to both root and the droiddeb user before sshd starts.

  gui <start|stop|status> [--de xfce4|lxqt] [--display :0] [--user droiddeb]
      Start/stop lightweight desktop directly on the Android screen via local
      X11 Unix Domain Socket (/tmp/.X11-unix, e.g., Termux:X11) + PulseAudio.

  provision <base|ssh|desktop|all|status> [--de xfce4|lxqt] [--user droiddeb]
      Repair rootfs permissions, install/repair SSH and the desktop environment.

  doctor
      Run full environment diagnostics (ABI, su/root, proot, rootfs, X11, ports).
EOF
}

has_root_access() {
    if [[ "$(id -u)" -eq 0 ]]; then
        return 0
    fi
    if command -v su >/dev/null 2>&1 && su -c "id -u" 2>/dev/null | grep -qx "0"; then
        return 0
    fi
    return 1
}

resolve_backend() {
    case "$MODE" in
        root)
            has_root_access || die "Mode forced to 'root', but su/root access is unavailable."
            printf 'root'
            ;;
        nonroot)
            printf 'nonroot'
            ;;
        auto)
            if has_root_access; then
                printf 'root'
            else
                printf 'nonroot'
            fi
            ;;
        *)
            die "Invalid mode '$MODE'. Expected: auto | root | nonroot"
            ;;
    esac
}

rootfs_for_backend() {
    local backend="$1" base
    if [[ "$backend" == "root" ]]; then
        base="$ROOT_ROOTFS"
    else
        base="$NONROOT_ROOTFS"
    fi
    # The Android app installs to <base>-<suite>; the CLI historically used <base>.
    # Prefer whichever actually contains a Debian rootfs.
    if [[ ! -d "${base}/etc" && -d "${base}-${DROIDDEB_SUITE}/etc" ]]; then
        printf '%s' "${base}-${DROIDDEB_SUITE}"
    else
        printf '%s' "$base"
    fi
}

state_dir_for_backend() {
    local backend="$1"
    if [[ "$backend" == "root" ]]; then
        printf '/data/local/droiddeb/run'
    else
        printf '%s/run' "$NONROOT_BASE"
    fi
}

is_pid_alive() {
    local pid="$1"
    [[ "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null
}

find_x11_socket_dir() {
    if [[ -d "$X11_HOST_SOCKET_DIR" ]]; then
        printf '%s' "$X11_HOST_SOCKET_DIR"
    elif [[ -d "/tmp/.X11-unix" ]]; then
        printf '/tmp/.X11-unix'
    else
        printf ''
    fi
}

exec_in_container() {
    local backend="$1"
    local rootfs="$2"
    local user="$3"
    local display_val="$4"
    shift 4

    [[ -d "${rootfs}/bin" || -d "${rootfs}/usr/bin" ]] || die "Rootfs not initialized at ${rootfs}. Run 'install' first."

    local x11_dir
    x11_dir="$(find_x11_socket_dir)"

    if [[ "$backend" == "root" ]]; then
        [[ -x "$LAUNCHER_BIN" ]] || die "Native launcher not found/executable at ${LAUNCHER_BIN}. Build native/launcher.c first."

        local cmd=("$LAUNCHER_BIN" "-r" "$rootfs" "-H" "droiddeb" "-s" "256M" "-R" "64M")
        if [[ -n "$x11_dir" ]]; then
            cmd+=("-b" "${x11_dir}:/tmp/.X11-unix")
        fi
        if [[ -d "$SCRIPT_DIR" ]]; then
            cmd+=("-b" "${SCRIPT_DIR}:/opt/droiddeb:ro")
        fi
        if [[ -d "/sdcard" ]]; then
            cmd+=("-b" "/sdcard:/mnt/sdcard")
        fi
        if [[ -n "$display_val" ]]; then
            cmd+=("-e" "DISPLAY=${display_val}")
            cmd+=("-e" "PULSE_SERVER=${PULSE_SERVER_ADDR}")
            cmd+=("-e" "XDG_RUNTIME_DIR=/tmp/runtime-${user}")
        fi
        if [[ "$user" != "root" ]]; then
            cmd+=("-u" "1000:1000" "-w" "/home/${user}")
        else
            cmd+=("-w" "/root")
        fi
        cmd+=("--" "$@")

        if [[ "$(id -u)" -eq 0 ]]; then
            "${cmd[@]}"
        else
            local escaped
            printf -v escaped '%q ' "${cmd[@]}"
            su -c "$escaped"
        fi
    else
        [[ -n "$PROOT_BIN" && -x "$PROOT_BIN" ]] || die "proot binary not found. Install proot or set DROIDDEB_PROOT_BIN."

        local proot_args=(
            "$PROOT_BIN"
            "--link2symlink"
            "-0"
            "-r" "$rootfs"
            "-b" "/dev"
            "-b" "/proc"
            "-b" "/sys"
            "-w" "/root"
        )
        if [[ -n "$x11_dir" ]]; then
            proot_args+=("-b" "${x11_dir}:/tmp/.X11-unix")
        fi
        if [[ -d "$SCRIPT_DIR" ]]; then
            proot_args+=("-b" "${SCRIPT_DIR}:/opt/droiddeb")
        fi
        if [[ -d "/sdcard" ]]; then
            proot_args+=("-b" "/sdcard:/mnt/sdcard")
        fi

        local env_args=(
            "/usr/bin/env" "-i"
            "HOME=/root"
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            "TERM=${TERM:-xterm-256color}"
            "LANG=C.UTF-8"
            "DROIDDEB_BACKEND=nonroot"
        )
        if [[ -n "$display_val" ]]; then
            env_args+=("DISPLAY=${display_val}" "PULSE_SERVER=${PULSE_SERVER_ADDR}" "XDG_RUNTIME_DIR=/tmp/runtime-${user}")
        fi

        if [[ "$user" != "root" ]]; then
            "${proot_args[@]}" "${env_args[@]}" su - "$user" -c "$(printf '%q ' "$@")"
        else
            "${proot_args[@]}" "${env_args[@]}" "$@"
        fi
    fi
}

cmd_install() {
    local tarball=""
    local suite="bookworm"
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --tarball)
                [[ $# -ge 2 ]] || die "--tarball requires a path"
                tarball="$2"
                shift 2
                ;;
            --suite)
                [[ $# -ge 2 ]] || die "--suite requires a suite name"
                suite="$2"
                shift 2
                ;;
            *)
                die "Unknown install option: $1"
                ;;
        esac
    done

    local backend
    backend="$(resolve_backend)"
    local rootfs
    rootfs="$(rootfs_for_backend "$backend")"
    # Keep the CLI layout aligned with the Android app (<base>-<suite>) on fresh installs.
    if [[ "$rootfs" != *-"$suite" && ! -d "${rootfs}/etc" ]]; then
        rootfs="${rootfs}-${suite}"
    fi
    mkdir -p "$rootfs"

    if [[ -n "$tarball" ]]; then
        [[ -f "$tarball" ]] || die "Tarball not found: $tarball"
        log "Extracting Debian arm64 rootfs tarball into ${rootfs} (${backend} mode)..."
        if [[ "$backend" == "root" ]]; then
            tar --numeric-owner -xzf "$tarball" -C "$rootfs"
        else
            if [[ -n "$PROOT_BIN" && -x "$PROOT_BIN" ]]; then
                "$PROOT_BIN" --link2symlink tar --no-same-owner -xzf "$tarball" -C "$rootfs"
            else
                tar --no-same-owner -xzf "$tarball" -C "$rootfs"
            fi
        fi
        "${SCRIPT_DIR}/bootstrap-rootfs.sh" --rootfs "$rootfs" --suite "$suite" --apply-only
    else
        "${SCRIPT_DIR}/bootstrap-rootfs.sh" --rootfs "$rootfs" --suite "$suite"
    fi

    log "Rootfs installation complete at ${rootfs}"
}

cmd_shell() {
    local user="root"
    local inline_cmd=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --user)
                [[ $# -ge 2 ]] || die "--user requires an argument"
                user="$2"
                shift 2
                ;;
            -c)
                [[ $# -ge 2 ]] || die "-c requires a command string"
                inline_cmd="$2"
                shift 2
                ;;
            *)
                die "Unknown shell option: $1"
                ;;
        esac
    done

    local backend rootfs
    backend="$(resolve_backend)"
    rootfs="$(rootfs_for_backend "$backend")"

    if [[ -n "$inline_cmd" ]]; then
        exec_in_container "$backend" "$rootfs" "$user" "" /bin/bash -lc "$inline_cmd"
    else
        exec_in_container "$backend" "$rootfs" "$user" "" /bin/bash -l
    fi
}

cmd_server() {
    [[ $# -ge 1 ]] || die "server requires an action: start | stop | status | restart"
    local action="$1"
    shift

    local backend rootfs state_dir default_port port
    backend="$(resolve_backend)"
    rootfs="$(rootfs_for_backend "$backend")"
    state_dir="$(state_dir_for_backend "$backend")"
    mkdir -p "$state_dir"

    if [[ "$backend" == "root" ]]; then
        default_port="22"
    else
        default_port="2222"
    fi
    port="$default_port"

    while [[ $# -gt 0 ]]; do
        case "$1" in
            --port)
                [[ $# -ge 2 ]] || die "--port requires a port number"
                port="$2"
                shift 2
                ;;
            --password)
                [[ $# -ge 2 ]] || die "--password requires a value"
                SSH_PASSWORD="$2"
                shift 2
                ;;
            --root-login)
                [[ $# -ge 2 ]] || die "--root-login requires yes or no"
                ROOT_LOGIN="$2"
                shift 2
                ;;
            *)
                die "Unknown server option: $1"
                ;;
        esac
    done

    [[ "$SSH_PASSWORD" != *:* ]] || die "SSH password must not contain ':'"
    case "$ROOT_LOGIN" in yes|no) ;; *) die "--root-login expects yes or no" ;; esac

    [[ "$port" =~ ^[0-9]+$ ]] && (( port >= 1 && port <= 65535 )) || die "Invalid port: $port"

    local pid_file="${state_dir}/sshd.pid"
    local log_file="${state_dir}/sshd.log"

    case "$action" in
        start)
            if [[ -f "$pid_file" ]]; then
                local existing_pid
                existing_pid="$(cat "$pid_file" 2>/dev/null || true)"
                if is_pid_alive "$existing_pid"; then
                    log "sshd already running (PID ${existing_pid}) — preventing double-start."
                    return 0
                fi
                rm -f "$pid_file"
            fi

            log "Starting containerized sshd on port ${port} (${backend} mode)..."
            local qpw qroot quser
            printf -v qpw '%q' "$SSH_PASSWORD"
            printf -v qroot '%q' "$ROOT_LOGIN"
            printf -v quser '%q' "$CONTAINER_USER"
            exec_in_container "$backend" "$rootfs" "root" "" /bin/bash -lc \
                "DROIDDEB_SSH_PASSWORD=${qpw} DROIDDEB_ROOT_LOGIN=${qroot} DROIDDEB_USER=${quser} bash /opt/droiddeb/droiddeb-provision.sh ssh" \
                || die "SSH provisioning failed. Run 'provision all' for details."

            nohup bash -c '
                set -euo pipefail
                "$@"
            ' _ "$0" --mode "$backend" shell --user root -c \
                "exec /usr/sbin/sshd -D -e -p ${port} -f /etc/ssh/droiddeb_sshd_config" \
                >>"$log_file" 2>&1 &
            local new_pid=$!
            printf '%s\n' "$new_pid" > "$pid_file"
            sleep 1
            if is_pid_alive "$new_pid"; then
                log "sshd started successfully (PID ${new_pid}, port ${port})."
            else
                rm -f "$pid_file"
                die "sshd exited unexpectedly. Inspect ${log_file}."
            fi
            ;;
        stop)
            if [[ ! -f "$pid_file" ]]; then
                log "sshd is not running (no PID file)."
                return 0
            fi
            local pid
            pid="$(cat "$pid_file" 2>/dev/null || true)"
            if is_pid_alive "$pid"; then
                log "Stopping sshd (PID ${pid})..."
                kill -TERM "$pid" 2>/dev/null || true
                sleep 1
                if is_pid_alive "$pid"; then
                    kill -KILL "$pid" 2>/dev/null || true
                fi
            fi
            rm -f "$pid_file"
            log "sshd stopped."
            ;;
        status)
            if [[ -f "$pid_file" ]]; then
                local pid
                pid="$(cat "$pid_file" 2>/dev/null || true)"
                if is_pid_alive "$pid"; then
                    printf 'RUNNING pid=%s backend=%s port=%s\n' "$pid" "$backend" "$port"
                    return 0
                fi
            fi
            printf 'STOPPED backend=%s port=%s\n' "$backend" "$port"
            return 3
            ;;
        restart)
            cmd_server stop --port "$port"
            cmd_server start --port "$port" --password "$SSH_PASSWORD" --root-login "$ROOT_LOGIN"
            ;;
        *)
            die "Unknown server action: $action"
            ;;
    esac
}

cmd_gui() {
    [[ $# -ge 1 ]] || die "gui requires an action: start | stop | status"
    local action="$1"
    shift

    local de="xfce4"
    local display_val=":0"
    local user="droiddeb"

    while [[ $# -gt 0 ]]; do
        case "$1" in
            --de)
                [[ $# -ge 2 ]] || die "--de requires xfce4 or lxqt"
                de="$2"
                shift 2
                ;;
            --display)
                [[ $# -ge 2 ]] || die "--display requires an X11 display (e.g. :0)"
                display_val="$2"
                shift 2
                ;;
            --user)
                [[ $# -ge 2 ]] || die "--user requires a container username"
                user="$2"
                shift 2
                ;;
            *)
                die "Unknown gui option: $1"
                ;;
        esac
    done

    case "$de" in
        xfce4|lxqt) ;;
        *) die "Unsupported desktop environment '$de'. Use 'xfce4' or 'lxqt'." ;;
    esac

    local backend rootfs state_dir pid_file log_file
    backend="$(resolve_backend)"
    rootfs="$(rootfs_for_backend "$backend")"
    state_dir="$(state_dir_for_backend "$backend")"
    mkdir -p "$state_dir"
    pid_file="${state_dir}/gui-${de}.pid"
    log_file="${state_dir}/gui-${de}.log"

    case "$action" in
        start)
            if [[ -f "$pid_file" ]]; then
                local existing_pid
                existing_pid="$(cat "$pid_file" 2>/dev/null || true)"
                if is_pid_alive "$existing_pid"; then
                    log "Desktop GUI (${de}) already running (PID ${existing_pid}) on DISPLAY=${display_val}."
                    return 0
                fi
                rm -f "$pid_file"
            fi

            local x11_dir
            x11_dir="$(find_x11_socket_dir)"
            [[ -n "$x11_dir" ]] || die "Local Android X11 Unix socket directory (/tmp/.X11-unix) not found. Launch Termux:X11 on Android first."

            if has_root_access; then
                chmod 0777 "$x11_dir" 2>/dev/null || true
                chmod 0777 "$x11_dir"/X* 2>/dev/null || true
            fi

            ( exec_in_container "$backend" "$rootfs" "root" "" /bin/bash -lc \
                "bash /opt/droiddeb/droiddeb-provision.sh base --no-install >/dev/null 2>&1 || true" ) || true

            local start_cmd
            if [[ "$de" == "xfce4" ]]; then
                start_cmd="if [ -x /usr/local/bin/droiddeb-start-gui ]; then exec /usr/local/bin/droiddeb-start-gui xfce4; fi; exec dbus-run-session -- startxfce4"
            else
                start_cmd="if [ -x /usr/local/bin/droiddeb-start-gui ]; then exec /usr/local/bin/droiddeb-start-gui lxqt; fi; exec dbus-run-session -- startlxqt"
            fi

            log "Starting ${de} directly on Android screen (DISPLAY=${display_val}, X11=${x11_dir}, PULSE_SERVER=${PULSE_SERVER_ADDR}, user=${user})..."
            nohup bash -c '
                set -euo pipefail
                "$@"
            ' _ "$0" --mode "$backend" shell --user "$user" -c \
                "export DISPLAY='${display_val}' PULSE_SERVER='${PULSE_SERVER_ADDR}' XDG_RUNTIME_DIR='/tmp/runtime-${user}'; ${start_cmd}" \
                >>"$log_file" 2>&1 &
            local new_pid=$!
            printf '%s\n' "$new_pid" > "$pid_file"
            log "Desktop ${de} launched (PID ${new_pid}). Open Termux:X11 on Android to view."
            ;;
        stop)
            if [[ ! -f "$pid_file" ]]; then
                log "Desktop GUI (${de}) is not running."
                return 0
            fi
            local pid
            pid="$(cat "$pid_file" 2>/dev/null || true)"
            if is_pid_alive "$pid"; then
                kill -TERM "$pid" 2>/dev/null || true
                sleep 1
                is_pid_alive "$pid" && kill -KILL "$pid" 2>/dev/null || true
            fi
            rm -f "$pid_file"
            log "Desktop GUI (${de}) stopped."
            ;;
        status)
            if [[ -f "$pid_file" ]]; then
                local pid
                pid="$(cat "$pid_file" 2>/dev/null || true)"
                if is_pid_alive "$pid"; then
                    printf 'RUNNING de=%s pid=%s display=%s backend=%s\n' "$de" "$pid" "$display_val" "$backend"
                    return 0
                fi
            fi
            printf 'STOPPED de=%s backend=%s\n' "$de" "$backend"
            return 3
            ;;
        *)
            die "Unknown gui action: $action"
            ;;
    esac
}

cmd_provision() {
    local action="${1:-all}"
    if [[ $# -gt 0 ]]; then
        shift
    fi

    local de="xfce4"
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --de)
                [[ $# -ge 2 ]] || die "--de requires xfce4 or lxqt"
                de="$2"
                shift 2
                ;;
            --user)
                [[ $# -ge 2 ]] || die "--user requires a username"
                CONTAINER_USER="$2"
                shift 2
                ;;
            --password)
                [[ $# -ge 2 ]] || die "--password requires a value"
                SSH_PASSWORD="$2"
                shift 2
                ;;
            *)
                die "Unknown provision option: $1"
                ;;
        esac
    done

    case "$action" in
        base|ssh|desktop|all|status) ;;
        *) die "Unknown provision action '$action' (base|ssh|desktop|all|status)" ;;
    esac
    case "$de" in
        xfce4|lxqt) ;;
        *) die "Unsupported desktop '$de'" ;;
    esac

    local backend rootfs qpw qroot quser qde
    backend="$(resolve_backend)"
    rootfs="$(rootfs_for_backend "$backend")"
    [[ -d "${rootfs}/etc" ]] || die "Rootfs not initialized at ${rootfs}. Run 'install' first."

    printf -v qpw '%q' "$SSH_PASSWORD"
    printf -v qroot '%q' "$ROOT_LOGIN"
    printf -v quser '%q' "$CONTAINER_USER"
    printf -v qde '%q' "$de"

    log "Running provision '$action' (${backend} mode, desktop=${de})..."
    exec_in_container "$backend" "$rootfs" "root" "" /bin/bash -lc \
        "DROIDDEB_SSH_PASSWORD=${qpw} DROIDDEB_ROOT_LOGIN=${qroot} DROIDDEB_USER=${quser} DROIDDEB_DESKTOP=${qde} bash /opt/droiddeb/droiddeb-provision.sh '${action}' --de '${de}' --user ${quser}"
}

cmd_doctor() {
    local arch backend rootfs x11_dir
    arch="$(uname -m)"
    backend="$(resolve_backend 2>/dev/null || printf 'nonroot')"
    rootfs="$(rootfs_for_backend "$backend")"
    x11_dir="$(find_x11_socket_dir)"

    printf '=== DroidDeb Doctor Report ===\n'
    printf 'Copyright : (c) 2026 Muhammad Slamet Ridho Novianto\n'
    printf 'Arch      : %s (Multi-ABI supported: aarch64/armv7l/x86_64/i686)\n' "$arch"
    printf 'Mode Req  : %s\n' "$MODE"
    printf 'Backend   : %s\n' "$backend"
    printf 'Root/su   : %s\n' "$(has_root_access && printf 'AVAILABLE' || printf 'UNAVAILABLE')"
    printf 'Launcher  : %s (%s)\n' "$LAUNCHER_BIN" "$([[ -x "$LAUNCHER_BIN" ]] && printf 'OK' || printf 'MISSING')"
    printf 'PRoot     : %s (%s)\n' "${PROOT_BIN:-none}" "$([[ -n "$PROOT_BIN" && -x "$PROOT_BIN" ]] && printf 'OK' || printf 'MISSING')"
    printf 'Rootfs    : %s (%s)\n' "$rootfs" "$([[ -d "${rootfs}/etc" ]] && printf 'PRESENT' || printf 'NOT_INSTALLED')"
    printf 'X11 Sock  : %s\n' "${x11_dir:-NOT_FOUND (launch Termux:X11 for local Android GUI)}"

    # Rootfs runtime tools
    if [[ -d "$rootfs" ]]; then
        printf 'iproute2  : %s\n' "$([[ -e "${rootfs}/usr/bin/ip" || -e "${rootfs}/bin/ip" ]] && printf 'OK' || printf 'MISSING (run provision base)')"
        printf 'sshd      : %s\n' "$([[ -e "${rootfs}/usr/sbin/sshd" ]] && printf 'OK' || printf 'MISSING (run provision ssh)')"
        printf 'SSH config: %s\n' "$([[ -e "${rootfs}/etc/ssh/droiddeb_sshd_config" ]] && printf 'OK' || printf 'MISSING (run provision ssh)')"
        printf 'XFCE4     : %s\n' "$([[ -e "${rootfs}/usr/bin/startxfce4" ]] && printf 'OK' || printf 'MISSING (run provision desktop)')"
        printf 'LXQt      : %s\n' "$([[ -e "${rootfs}/usr/bin/startlxqt" ]] && printf 'OK' || printf 'MISSING (run provision desktop --de lxqt)')"
        printf 'GUI helper: %s\n' "$([[ -e "${rootfs}/usr/local/bin/droiddeb-start-gui" ]] && printf 'OK' || printf 'MISSING (run provision desktop)')"
    fi
    if [[ -f "${rootfs}/etc/group" ]]; then
        printf 'aid_inet  : %s\n' "$(grep -q '^aid_inet:x:3003:' "${rootfs}/etc/group" && printf 'OK (3003)' || printf 'MISSING')"
        printf 'aid_netraw: %s\n' "$(grep -q '^aid_net_raw:x:3004:' "${rootfs}/etc/group" && printf 'OK (3004)' || printf 'MISSING')"
    fi
    if [[ -f "${rootfs}/etc/apt/apt.conf.d/99droiddeb-sandbox" ]]; then
        printf 'APT Fix   : OK (APT::Sandbox::User "root";)\n'
    else
        printf 'APT Fix   : MISSING\n'
    fi
    if [[ -f "${rootfs}/etc/resolv.conf" ]]; then
        printf 'resolv.conf: OK\n'
    else
        printf 'resolv.conf: MISSING\n'
    fi
}

# Parse global options
while [[ $# -gt 0 ]]; do
    case "$1" in
        --mode)
            [[ $# -ge 2 ]] || die "--mode requires auto | root | nonroot"
            MODE="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            break
            ;;
    esac
done

[[ $# -ge 1 ]] || { usage; exit 2; }
SUBCMD="$1"
shift

case "$SUBCMD" in
    install) cmd_install "$@" ;;
    shell)   cmd_shell "$@" ;;
    server)  cmd_server "$@" ;;
    gui)     cmd_gui "$@" ;;
    provision) cmd_provision "$@" ;;
    doctor)  cmd_doctor "$@" ;;
    *)       die "Unknown command: $SUBCMD" ;;
esac
