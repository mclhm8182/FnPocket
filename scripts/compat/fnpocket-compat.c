#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdarg.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>
#include <stdio.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/socket.h>
#include <fcntl.h>
#include <errno.h>
#include <time.h>

static const char *selfpath(void) {
    return getenv("FNPOCKET_SELF_EXE");
}
static int isself(const char *path) {
    if (!path) return 0;
    if (strcmp(path, "/proc/self/exe") == 0) return 1;
    if (strncmp(path, "/proc/", 6) == 0) {
        const char *q = strchr(path + 6, '/');
        if (q && strcmp(q, "/exe") == 0) return 1;
    }
    return 0;
}
static int fake_access(const char *path, int mode) {
    struct stat st;
    if (!path) { errno = EFAULT; return -1; }
    if (stat(path, &st) < 0) return -1;
    if ((mode & X_OK) && !(st.st_mode & (S_IXUSR | S_IXGRP | S_IXOTH))) { errno = EACCES; return -1; }
    if ((mode & R_OK) && !(st.st_mode & (S_IRUSR | S_IRGRP | S_IROTH))) { errno = EACCES; return -1; }
    if ((mode & W_OK) && !(st.st_mode & (S_IWUSR | S_IWGRP | S_IWOTH))) { errno = EACCES; return -1; }
    return 0;
}
ssize_t readlink(const char *path, char *buf, size_t bufsiz) {
    static ssize_t (*real)(const char *, char *, size_t);
    if (!real) real = dlsym(RTLD_NEXT, "readlink");
    if (selfpath() && isself(path)) {
        const char *s = selfpath(); size_t n = strlen(s);
        if (n > bufsiz) n = bufsiz;
        memcpy(buf, s, n); return n;
    }
    return real(path, buf, bufsiz);
}
ssize_t readlinkat(int dirfd, const char *path, char *buf, size_t bufsiz) {
    static ssize_t (*real)(int, const char *, char *, size_t);
    if (!real) real = dlsym(RTLD_NEXT, "readlinkat");
    if (selfpath() && isself(path)) {
        const char *s = selfpath(); size_t n = strlen(s);
        if (n > bufsiz) n = bufsiz;
        memcpy(buf, s, n); return n;
    }
    return real(dirfd, path, buf, bufsiz);
}
int access(const char *path, int mode) { return fake_access(path, mode); }
int faccessat(int dirfd, const char *path, int mode, int flags) {
    static int (*real)(int, const char *, int, int);
    if (!real) real = dlsym(RTLD_NEXT, "faccessat");
    int r = real(dirfd, path, mode, flags);
    if (r < 0 && (errno == ENOENT || errno == EACCES || errno == EFAULT)) {
        if (path && path[0] == '/') return fake_access(path, mode);
    }
    return r;
}
int statx(int dirfd, const char *path, int flags, unsigned int mask, struct statx *buf) {
    struct stat st;
    int r;
    if (flags & AT_EMPTY_PATH) {
        r = fstat(dirfd, &st);
    } else if (flags & AT_SYMLINK_NOFOLLOW) {
        r = fstatat(dirfd, path, &st, AT_SYMLINK_NOFOLLOW);
    } else {
        r = fstatat(dirfd, path, &st, 0);
    }
    if (r < 0) return -1;
    memset(buf, 0, sizeof(*buf));
    buf->stx_mask = STATX_BASIC_STATS;
    buf->stx_blksize = st.st_blksize;
    buf->stx_nlink = st.st_nlink;
    buf->stx_uid = st.st_uid;
    buf->stx_gid = st.st_gid;
    buf->stx_mode = st.st_mode;
    buf->stx_ino = st.st_ino;
    buf->stx_size = st.st_size;
    buf->stx_blocks = st.st_blocks;
    buf->stx_atime.tv_sec = st.st_atime; buf->stx_atime.tv_nsec = st.st_atim.tv_nsec;
    buf->stx_mtime.tv_sec = st.st_mtime; buf->stx_mtime.tv_nsec = st.st_mtim.tv_nsec;
    buf->stx_ctime.tv_sec = st.st_ctime; buf->stx_ctime.tv_nsec = st.st_ctim.tv_nsec;
    buf->stx_btime = buf->stx_ctime;
    buf->stx_dev_major = major(st.st_dev); buf->stx_dev_minor = minor(st.st_dev);
    buf->stx_rdev_major = major(st.st_rdev); buf->stx_rdev_minor = minor(st.st_rdev);
    return 0;
}

/* ---- 虚拟存储卷：让 /proc/self/mountinfo 里出现 /vol1 ----
 * fnOS 的 storage.hdl 通过 /proc/self/mountinfo 判断卷是否已挂载；
 * PRoot 只能做路径映射，不会写进 mountinfo，这里把读取重定向到容器启动时
 * 由 init 脚本生成的伪造副本（真实内容 + 一行 /vol1 挂载项）。 */
static const char *remap_mountinfo(const char *path) {
    if (!path) return path;
    if (strcmp(path, "/proc/self/mountinfo") == 0) {
        const char *f = getenv("FNPOCKET_MOUNTINFO");
        if (f && f[0]) return f;
    }
    return path;
}
int open(const char *path, int flags, ...) {
    static int (*real)(const char *, int, ...);
    if (!real) real = dlsym(RTLD_NEXT, "open");
    mode_t mode = 0;
    if (flags & O_CREAT) { va_list ap; va_start(ap, flags); mode = va_arg(ap, mode_t); va_end(ap); }
    return real(remap_mountinfo(path), flags, mode);
}
int open64(const char *path, int flags, ...) {
    static int (*real)(const char *, int, ...);
    if (!real) real = dlsym(RTLD_NEXT, "open64");
    mode_t mode = 0;
    if (flags & O_CREAT) { va_list ap; va_start(ap, flags); mode = va_arg(ap, mode_t); va_end(ap); }
    return real(remap_mountinfo(path), flags, mode);
}
int openat(int dirfd, const char *path, int flags, ...) {
    static int (*real)(int, const char *, int, ...);
    if (!real) real = dlsym(RTLD_NEXT, "openat");
    mode_t mode = 0;
    if (flags & O_CREAT) { va_list ap; va_start(ap, flags); mode = va_arg(ap, mode_t); va_end(ap); }
    if (dirfd == AT_FDCWD) path = remap_mountinfo(path);
    return real(dirfd, path, flags, mode);
}
int openat64(int dirfd, const char *path, int flags, ...) {
    static int (*real)(int, const char *, int, ...);
    if (!real) real = dlsym(RTLD_NEXT, "openat64");
    mode_t mode = 0;
    if (flags & O_CREAT) { va_list ap; va_start(ap, flags); mode = va_arg(ap, mode_t); va_end(ap); }
    if (dirfd == AT_FDCWD) path = remap_mountinfo(path);
    return real(dirfd, path, flags, mode);
}
FILE *fopen(const char *path, const char *mode) {
    static FILE *(*real)(const char *, const char *);
    if (!real) real = dlsym(RTLD_NEXT, "fopen");
    return real(remap_mountinfo(path), mode);
}
FILE *fopen64(const char *path, const char *mode) {
    static FILE *(*real)(const char *, const char *);
    if (!real) real = dlsym(RTLD_NEXT, "fopen64");
    return real(remap_mountinfo(path), mode);
}

/* ---- 虚拟存储卷：/vol1 在 PRoot 里与 / 同设备 ----
 * fnOS 的 filemanager 用 is_on_root_partition() 拒绝在系统盘上建目录；
 * PRoot 中 /vol1 是 rootfs 下的普通目录，与 / 同设备会被误判成系统盘，
 * 这里对虚拟卷路径返回 0（libnfile 内导出符号，PLT 调用可被预加载库覆盖）。 */
int is_on_root_partition(const char *path) { (void)path; return 0; }
int l_is_on_root_partition(const char *path) { (void)path; return 0; }

/* ---- PostgreSQL 本地 peer 认证 ----
 * postgres 由独立 PRoot 实例以 -i 105:116 运行，其 fake_id0 扩展会把
 * SO_PEERCRED 里的对端 uid 改写成 postgres 自己的假 uid（105），导致
 * 客户端（主 PRoot 实例中的 trim_sac 等，假 uid 0）的 peer 认证失败、
 * trim_sac 启动即 panic。这里在 postgres 进程内把 SO_PEERCRED 的对端
 * uid/gid 还原为 0（root），与上层 fake root 身份一致，让 pg_ident 的
 * trim_root / sac_local 映射正常工作。 */
int getsockopt(int sockfd, int level, int optname, void *optval, socklen_t *optlen) {
    static int (*real)(int, int, int, void *, socklen_t *);
    if (!real) real = dlsym(RTLD_NEXT, "getsockopt");
    int r = real(sockfd, level, optname, optval, optlen);
    if (r == 0 && level == SOL_SOCKET && optname == SO_PEERCRED && optval && optlen &&
        *optlen >= sizeof(struct ucred)) {
        const char *sp = getenv("FNPOCKET_SELF_EXE");
        if (sp && strstr(sp, "postgres")) {
            struct ucred *uc = (struct ucred *)optval;
            uc->uid = 0;
            uc->gid = 0;
        }
    }
    return r;
}
