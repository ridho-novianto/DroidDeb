/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 *
 * DroidDeb Native Root Container Launcher (aarch64 static binary)
 *
 * Launches a Debian arm64 rootfs using Linux namespaces:
 *   unshare(CLONE_NEWNS | CLONE_NEWPID | CLONE_NEWUTS)
 *   mount propagation: MS_REC | MS_PRIVATE
 *   mounts: /proc, /sys, /dev, /dev/pts, /dev/shm (tmpfs), /run (tmpfs),
 *           plus optional bind mounts (-b host:target) for X11/PulseAudio/storage.
 *   fork() so child becomes PID 1 inside the new PID namespace,
 *   chroot(), optional UID/GID drop with Android aid_inet (3003) & aid_net_raw (3004),
 *   and minimal PID 1 signal forwarding & zombie reaping.
 */

#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <limits.h>
#include <sched.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#define DROIDDEB_VERSION "1.0.0"
#define MAX_BIND_MOUNTS 32
#define MAX_ENV_VARS 64
#define AID_INET_GID 3003
#define AID_NET_RAW_GID 3004

typedef struct {
    char host_path[PATH_MAX];
    char container_path[PATH_MAX];
    bool read_only;
} bind_mount_t;

typedef struct {
    const char *rootfs;
    const char *hostname;
    const char *workdir;
    const char *shm_size;
    const char *run_size;
    uid_t target_uid;
    gid_t target_gid;
    bool drop_privs;
    bool no_init;
    bind_mount_t binds[MAX_BIND_MOUNTS];
    size_t bind_count;
    const char *envs[MAX_ENV_VARS];
    size_t env_count;
    char **cmd_argv;
} launcher_config_t;

static volatile sig_atomic_t g_forwarded_sig = 0;
static pid_t g_workload_pid = -1;

static void init_signal_handler(int sig) {
    g_forwarded_sig = sig;
    if (g_workload_pid > 0) {
        kill(-g_workload_pid, sig);
        kill(g_workload_pid, sig);
    }
}

static void print_usage(const char *prog) {
    fprintf(stderr,
        "DroidDeb Native Container Launcher v%s\n"
        "Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.\n\n"
        "Usage:\n"
        "  %s -r <rootfs> [options] -- <command> [args...]\n\n"
        "Options:\n"
        "  -r <dir>           Path to Debian arm64 rootfs (required)\n"
        "  -H <hostname>      UTS hostname inside container (default: droiddeb)\n"
        "  -w <dir>           Working directory inside container (default: /root or /home)\n"
        "  -b <host:target>   Bind mount host path into container (repeatable; append :ro for read-only)\n"
        "  -e <KEY=VAL>       Inject environment variable (repeatable)\n"
        "  -u <uid:gid>       Drop privileges inside container (retains aid_inet 3003 & aid_net_raw 3004)\n"
        "  -s <size>          /dev/shm tmpfs size (default: 256M)\n"
        "  -R <size>          /run tmpfs size (default: 64M)\n"
        "  -N                 Skip PID 1 supervisor fork and exec command directly as PID 1\n"
        "  -V                 Print version and copyright\n"
        "  -h                 Show this help\n",
        DROIDDEB_VERSION, prog);
}

static int mkdir_p(const char *path, mode_t mode) {
    char tmp[PATH_MAX];
    size_t len;

    if (!path || path[0] == '\0') {
        errno = EINVAL;
        return -1;
    }

    len = strlen(path);
    if (len >= sizeof(tmp)) {
        errno = ENAMETOOLONG;
        return -1;
    }

    memcpy(tmp, path, len + 1);
    while (len > 1 && tmp[len - 1] == '/') {
        tmp[len - 1] = '\0';
        len--;
    }

    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            if (mkdir(tmp, mode) != 0 && errno != EEXIST) {
                return -1;
            }
            *p = '/';
        }
    }

    if (mkdir(tmp, mode) != 0 && errno != EEXIST) {
        return -1;
    }
    return 0;
}

static int join_rootfs_path(char *out, size_t out_size, const char *rootfs, const char *rel) {
    while (*rel == '/') {
        rel++;
    }
    int n = snprintf(out, out_size, "%s/%s", rootfs, rel);
    if (n < 0 || (size_t)n >= out_size) {
        errno = ENAMETOOLONG;
        return -1;
    }
    return 0;
}

static int parse_bind_spec(const char *spec, bind_mount_t *out) {
    const char *first_colon = strchr(spec, ':');
    if (!first_colon || first_colon == spec) {
        return -1;
    }

    size_t host_len = (size_t)(first_colon - spec);
    if (host_len >= sizeof(out->host_path)) {
        return -1;
    }
    memcpy(out->host_path, spec, host_len);
    out->host_path[host_len] = '\0';

    const char *rest = first_colon + 1;
    const char *second_colon = strchr(rest, ':');
    size_t target_len = second_colon ? (size_t)(second_colon - rest) : strlen(rest);
    if (target_len == 0 || target_len >= sizeof(out->container_path)) {
        return -1;
    }
    memcpy(out->container_path, rest, target_len);
    out->container_path[target_len] = '\0';

    out->read_only = false;
    if (second_colon != NULL) {
        if (strcmp(second_colon + 1, "ro") == 0) {
            out->read_only = true;
        } else if (strcmp(second_colon + 1, "rw") == 0) {
            out->read_only = false;
        } else {
            return -1;
        }
    }

    return 0;
}

static int parse_uid_gid(const char *spec, uid_t *uid_out, gid_t *gid_out) {
    const char *colon = strchr(spec, ':');
    if (!colon || colon == spec || *(colon + 1) == '\0') {
        return -1;
    }
    char *end1 = NULL;
    char *end2 = NULL;
    unsigned long u = strtoul(spec, &end1, 10);
    if (end1 != colon) {
        return -1;
    }
    unsigned long g = strtoul(colon + 1, &end2, 10);
    if (*end2 != '\0') {
        return -1;
    }
    *uid_out = (uid_t)u;
    *gid_out = (gid_t)g;
    return 0;
}

static int setup_container_mounts(const launcher_config_t *cfg) {
    char target[PATH_MAX];
    char opts[128];

    /* 1. Isolate mount propagation so container mounts never leak to Android host */
    if (mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL) != 0) {
        perror("droiddeb-launcher: mount(/, MS_REC|MS_PRIVATE) failed");
        return -1;
    }

    /* 2. Mount /proc for the new PID namespace */
    if (join_rootfs_path(target, sizeof(target), cfg->rootfs, "proc") != 0 ||
        mkdir_p(target, 0555) != 0) {
        perror("droiddeb-launcher: prepare /proc failed");
        return -1;
    }
    if (mount("proc", target, "proc", MS_NOSUID | MS_NOEXEC | MS_NODEV, NULL) != 0) {
        perror("droiddeb-launcher: mount /proc failed");
        return -1;
    }

    /* 3. Mount /sys (try fresh sysfs first, fallback to read-only bind of host /sys) */
    if (join_rootfs_path(target, sizeof(target), cfg->rootfs, "sys") != 0 ||
        mkdir_p(target, 0555) != 0) {
        perror("droiddeb-launcher: prepare /sys failed");
        return -1;
    }
    if (mount("sysfs", target, "sysfs", MS_NOSUID | MS_NOEXEC | MS_NODEV | MS_RDONLY, NULL) != 0) {
        if (mount("/sys", target, NULL, MS_BIND | MS_REC, NULL) != 0) {
            perror("droiddeb-launcher: mount /sys failed");
            return -1;
        }
    }

    /* 4. Bind-mount /dev so Android device nodes (null, zero, urandom, binder, etc.) exist */
    if (join_rootfs_path(target, sizeof(target), cfg->rootfs, "dev") != 0 ||
        mkdir_p(target, 0755) != 0) {
        perror("droiddeb-launcher: prepare /dev failed");
        return -1;
    }
    if (mount("/dev", target, NULL, MS_BIND, NULL) != 0) {
        perror("droiddeb-launcher: bind-mount /dev failed");
        return -1;
    }

    /* 5. Mount /dev/pts for pseudo-terminals (SSH, interactive shells, tmux) */
    if (join_rootfs_path(target, sizeof(target), cfg->rootfs, "dev/pts") != 0 ||
        mkdir_p(target, 0755) != 0) {
        perror("droiddeb-launcher: prepare /dev/pts failed");
        return -1;
    }
    if (mount("devpts", target, "devpts", MS_NOSUID | MS_NOEXEC,
              "newinstance,ptmxmode=0666,mode=0620,gid=5") != 0) {
        /* Fallback for Android kernels restricting newinstance or gid=5 */
        if (mount("devpts", target, "devpts", MS_NOSUID | MS_NOEXEC, "mode=0620") != 0) {
            if (mount("/dev/pts", target, NULL, MS_BIND, NULL) != 0) {
                perror("droiddeb-launcher: mount /dev/pts failed");
                return -1;
            }
        }
    }

    /* 6. Mount /dev/shm as tmpfs (required for XFCE4/LXQt, Electron/VS Code, POSIX shm) */
    if (join_rootfs_path(target, sizeof(target), cfg->rootfs, "dev/shm") != 0 ||
        mkdir_p(target, 01777) != 0) {
        perror("droiddeb-launcher: prepare /dev/shm failed");
        return -1;
    }
    snprintf(opts, sizeof(opts), "mode=1777,size=%s", cfg->shm_size);
    if (mount("tmpfs", target, "tmpfs", MS_NOSUID | MS_NODEV, opts) != 0) {
        perror("droiddeb-launcher: mount /dev/shm (tmpfs) failed");
        return -1;
    }

    /* 7. Mount /run as tmpfs (for sshd, dbus, runtime PID files & sockets) */
    if (join_rootfs_path(target, sizeof(target), cfg->rootfs, "run") != 0 ||
        mkdir_p(target, 0755) != 0) {
        perror("droiddeb-launcher: prepare /run failed");
        return -1;
    }
    snprintf(opts, sizeof(opts), "mode=0755,size=%s", cfg->run_size);
    if (mount("tmpfs", target, "tmpfs", MS_NOSUID | MS_NODEV, opts) != 0) {
        perror("droiddeb-launcher: mount /run (tmpfs) failed");
        return -1;
    }

    /* 8. Optional bind mounts (-b host:target[:ro]) e.g. /tmp/.X11-unix, PulseAudio, /sdcard */
    for (size_t i = 0; i < cfg->bind_count; i++) {
        const bind_mount_t *bm = &cfg->binds[i];
        struct stat st;
        if (stat(bm->host_path, &st) != 0) {
            fprintf(stderr, "droiddeb-launcher: warning: skipping missing bind source %s (%s)\n",
                    bm->host_path, strerror(errno));
            continue;
        }

        if (join_rootfs_path(target, sizeof(target), cfg->rootfs, bm->container_path) != 0) {
            perror("droiddeb-launcher: invalid bind target path");
            return -1;
        }

        if (S_ISDIR(st.st_mode)) {
            if (mkdir_p(target, 0755) != 0) {
                perror("droiddeb-launcher: mkdir bind target failed");
                return -1;
            }
        } else {
            /* Ensure parent directory and placeholder file exist for file/socket binds */
            char parent[PATH_MAX];
            strncpy(parent, target, sizeof(parent) - 1);
            parent[sizeof(parent) - 1] = '\0';
            char *slash = strrchr(parent, '/');
            if (slash && slash != parent) {
                *slash = '\0';
                mkdir_p(parent, 0755);
            }
            int fd = open(target, O_CREAT | O_RDONLY, 0644);
            if (fd >= 0) {
                close(fd);
            }
        }

        if (mount(bm->host_path, target, NULL, MS_BIND | MS_REC, NULL) != 0) {
            fprintf(stderr, "droiddeb-launcher: bind mount %s -> %s failed: %s\n",
                    bm->host_path, target, strerror(errno));
            return -1;
        }

        if (bm->read_only) {
            if (mount(NULL, target, NULL, MS_BIND | MS_REMOUNT | MS_RDONLY, NULL) != 0) {
                fprintf(stderr, "droiddeb-launcher: remount read-only %s failed: %s\n",
                        target, strerror(errno));
                return -1;
            }
        }
    }

    return 0;
}

static void setup_environment(const launcher_config_t *cfg) {
    clearenv();
    setenv("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", 1);
    setenv("TERM", "xterm-256color", 1);
    setenv("LANG", "C.UTF-8", 1);
    setenv("LC_ALL", "C.UTF-8", 1);
    setenv("DROIDDEB_BACKEND", "root", 1);
    setenv("DROIDDEB_COPYRIGHT", "Copyright (c) 2026 Muhammad Slamet Ridho Novianto", 1);

    if (cfg->drop_privs) {
        setenv("HOME", "/home/droiddeb", 1);
        setenv("USER", "droiddeb", 1);
    } else {
        setenv("HOME", "/root", 1);
        setenv("USER", "root", 1);
    }

    for (size_t i = 0; i < cfg->env_count; i++) {
        const char *kv = cfg->envs[i];
        const char *eq = strchr(kv, '=');
        if (eq && eq != kv) {
            size_t klen = (size_t)(eq - kv);
            char key[256];
            if (klen < sizeof(key)) {
                memcpy(key, kv, klen);
                key[klen] = '\0';
                setenv(key, eq + 1, 1);
            }
        }
    }
}

static int apply_android_groups_and_privs(const launcher_config_t *cfg) {
    if (cfg->drop_privs) {
        gid_t supp_groups[] = { cfg->target_gid, AID_INET_GID, AID_NET_RAW_GID };
        if (setgroups(sizeof(supp_groups) / sizeof(supp_groups[0]), supp_groups) != 0) {
            perror("droiddeb-launcher: setgroups (user) failed");
            return -1;
        }
        if (setgid(cfg->target_gid) != 0) {
            perror("droiddeb-launcher: setgid failed");
            return -1;
        }
        if (setuid(cfg->target_uid) != 0) {
            perror("droiddeb-launcher: setuid failed");
            return -1;
        }
    } else {
        /* Even UID 0 (root) on Android kernels requires AID_INET (3003) & AID_NET_RAW (3004) for sockets */
        gid_t root_groups[] = { 0, AID_INET_GID, AID_NET_RAW_GID };
        if (setgroups(sizeof(root_groups) / sizeof(root_groups[0]), root_groups) != 0) {
            perror("droiddeb-launcher: setgroups (root) warning");
        }
    }
    return 0;
}

static int run_container_pid1(const launcher_config_t *cfg) {
    /* Set UTS hostname inside new UTS namespace */
    if (sethostname(cfg->hostname, strlen(cfg->hostname)) != 0) {
        perror("droiddeb-launcher: sethostname warning");
    }

    if (setup_container_mounts(cfg) != 0) {
        return 125;
    }

    /* Enter Debian rootfs */
    if (chroot(cfg->rootfs) != 0) {
        perror("droiddeb-launcher: chroot failed");
        return 125;
    }
    if (chdir("/") != 0) {
        perror("droiddeb-launcher: chdir(/) failed");
        return 125;
    }

    /* APK-extracted rootfs trees can be 0700 owned by the Android app UID.
       Without a traversable chroot root every non-root exec fails with EACCES. */
    if (chmod("/", 0755) != 0) {
        perror("droiddeb-launcher: chmod(/) warning");
    }
    chmod("/home", 0755);
    chmod("/tmp", 01777);

    /* Make sure the non-root home is reachable/owned even on older installs. */
    if (cfg->drop_privs && cfg->workdir != NULL && strncmp(cfg->workdir, "/home/", 6) == 0) {
        chmod(cfg->workdir, 0755);
        if (chown(cfg->workdir, cfg->target_uid, cfg->target_gid) != 0) {
            fprintf(stderr, "droiddeb-launcher: warning: chown(%s) failed (%s)\n",
                    cfg->workdir, strerror(errno));
        }
    }

    /* Ensure /run/sshd exists for OpenSSH privilege separation */
    if (mkdir_p("/run/sshd", 0755) != 0) {
        perror("droiddeb-launcher: mkdir /run/sshd warning");
    }
    if (mkdir_p("/tmp", 01777) == 0) {
        if (chmod("/tmp", 01777) != 0) {
            perror("droiddeb-launcher: chmod /tmp warning");
        }
    }

    setup_environment(cfg);

    if (cfg->workdir != NULL && cfg->workdir[0] != '\0') {
        if (chdir(cfg->workdir) != 0) {
            fprintf(stderr, "droiddeb-launcher: warning: chdir(%s) failed (%s), staying in /\n",
                    cfg->workdir, strerror(errno));
        }
    } else if (cfg->drop_privs) {
        if (chdir("/home/droiddeb") != 0 && chdir("/") != 0) {
            perror("droiddeb-launcher: fallback chdir(/) failed");
            return 125;
        }
    } else {
        if (chdir("/root") != 0 && chdir("/") != 0) {
            perror("droiddeb-launcher: fallback chdir(/) failed");
            return 125;
        }
    }

    if (cfg->no_init) {
        if (apply_android_groups_and_privs(cfg) != 0) {
            return 126;
        }
        execvp(cfg->cmd_argv[0], cfg->cmd_argv);
        perror("droiddeb-launcher: execvp failed");
        return 127;
    }

    /* Fork workload so PID 1 supervises signals & reaps orphan zombies */
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = init_signal_handler;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);

    pid_t child = fork();
    if (child < 0) {
        perror("droiddeb-launcher: workload fork failed");
        return 125;
    }

    if (child == 0) {
        signal(SIGTERM, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGHUP, SIG_DFL);
        setpgid(0, 0);

        if (apply_android_groups_and_privs(cfg) != 0) {
            _exit(126);
        }

        execvp(cfg->cmd_argv[0], cfg->cmd_argv);
        perror("droiddeb-launcher: execvp failed");
        _exit(127);
    }

    g_workload_pid = child;
    int exit_code = 0;

    for (;;) {
        int status = 0;
        pid_t w = waitpid(-1, &status, 0);
        if (w < 0) {
            if (errno == EINTR) {
                continue;
            }
            if (errno == ECHILD) {
                break;
            }
            break;
        }
        if (w == child) {
            if (WIFEXITED(status)) {
                exit_code = WEXITSTATUS(status);
            } else if (WIFSIGNALED(status)) {
                exit_code = 128 + WTERMSIG(status);
            }
            /* Reap any remaining children briefly before PID 1 exits */
            while (waitpid(-1, NULL, WNOHANG) > 0) {
                /* reaping */
            }
            break;
        }
    }

    return exit_code;
}

int main(int argc, char **argv) {
    launcher_config_t cfg;
    memset(&cfg, 0, sizeof(cfg));
    cfg.hostname = "droiddeb";
    cfg.shm_size = "256M";
    cfg.run_size = "64M";

    int opt;
    while ((opt = getopt(argc, argv, "+r:H:w:b:e:u:s:R:NVh")) != -1) {
        switch (opt) {
            case 'r':
                cfg.rootfs = optarg;
                break;
            case 'H':
                cfg.hostname = optarg;
                break;
            case 'w':
                cfg.workdir = optarg;
                break;
            case 'b':
                if (cfg.bind_count >= MAX_BIND_MOUNTS) {
                    fprintf(stderr, "droiddeb-launcher: too many bind mounts (max %d)\n", MAX_BIND_MOUNTS);
                    return 2;
                }
                if (parse_bind_spec(optarg, &cfg.binds[cfg.bind_count]) != 0) {
                    fprintf(stderr, "droiddeb-launcher: invalid bind spec: %s\n", optarg);
                    return 2;
                }
                cfg.bind_count++;
                break;
            case 'e':
                if (cfg.env_count >= MAX_ENV_VARS) {
                    fprintf(stderr, "droiddeb-launcher: too many env vars (max %d)\n", MAX_ENV_VARS);
                    return 2;
                }
                cfg.envs[cfg.env_count++] = optarg;
                break;
            case 'u':
                if (parse_uid_gid(optarg, &cfg.target_uid, &cfg.target_gid) != 0) {
                    fprintf(stderr, "droiddeb-launcher: invalid uid:gid spec: %s\n", optarg);
                    return 2;
                }
                cfg.drop_privs = true;
                break;
            case 's':
                cfg.shm_size = optarg;
                break;
            case 'R':
                cfg.run_size = optarg;
                break;
            case 'N':
                cfg.no_init = true;
                break;
            case 'V':
                printf("droiddeb-launcher %s (aarch64)\n", DROIDDEB_VERSION);
                printf("Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.\n");
                return 0;
            case 'h':
            default:
                print_usage(argv[0]);
                return opt == 'h' ? 0 : 2;
        }
    }

    if (!cfg.rootfs || cfg.rootfs[0] == '\0') {
        fprintf(stderr, "droiddeb-launcher: -r <rootfs> is required\n");
        print_usage(argv[0]);
        return 2;
    }

    if (optind >= argc) {
        fprintf(stderr, "droiddeb-launcher: command to execute is required\n");
        print_usage(argv[0]);
        return 2;
    }

    if (geteuid() != 0) {
        fprintf(stderr, "droiddeb-launcher: root privileges (UID 0) required for namespace isolation\n");
        return 1;
    }

    struct stat st;
    if (stat(cfg.rootfs, &st) != 0 || !S_ISDIR(st.st_mode)) {
        fprintf(stderr, "droiddeb-launcher: rootfs path is not a valid directory: %s\n", cfg.rootfs);
        return 1;
    }

    cfg.cmd_argv = &argv[optind];

    /* Unshare Mount, PID, and UTS namespaces */
    if (unshare(CLONE_NEWNS | CLONE_NEWPID | CLONE_NEWUTS) != 0) {
        perror("droiddeb-launcher: unshare(CLONE_NEWNS|CLONE_NEWPID|CLONE_NEWUTS) failed");
        return 1;
    }

    /* Fork so the child becomes PID 1 inside the newly created PID namespace */
    pid_t pid1 = fork();
    if (pid1 < 0) {
        perror("droiddeb-launcher: fork into PID namespace failed");
        return 1;
    }

    if (pid1 == 0) {
        int rc = run_container_pid1(&cfg);
        _exit(rc);
    }

    /* Parent waits for PID 1 and mirrors its exit status */
    int status = 0;
    while (waitpid(pid1, &status, 0) < 0) {
        if (errno != EINTR) {
            perror("droiddeb-launcher: waitpid failed");
            return 1;
        }
    }

    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    if (WIFSIGNALED(status)) {
        return 128 + WTERMSIG(status);
    }
    return 1;
}
