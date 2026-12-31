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
#include <sys/shm.h>
#include <sys/file.h>
#include <sys/ipc.h>
#include <sys/mman.h>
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

/* ---- System V / POSIX 共享内存仿真 ----
 * Android 应用进程的 seccomp/内核不提供 SysV IPC：shmget 直接返回 ENOSYS。
 * PostgreSQL 15 即使主共享内存走 mmap，启动时仍会创建一个 sizeof(PGShmemHeader)
 * （56 字节）的 SysV 标记段，shmget 失败就 FATAL 退出，数据库起不来，
 * WebUI 登录页虽然能打开但任何账号都认证失败（表现为“密码错误”）。
 * 这里用 rootfs 内 /tmp 下的 mmap 共享文件模拟 shmget/shmat/shmdt/shmctl：
 * 有 key 的段以 key 命名文件，IPC_PRIVATE 用 pid+序号；IPC_RMID 即 unlink，
 * 已映射的进程不受影响。同时把 POSIX 命名共享内存（glibc 的 /dev/shm）
 * 重定向到同一目录，避免 Android 没有 /dev/shm 导致 dynamic_shared_memory 失败。
 *
 * 段目录由 FNPOCKET_SHM_DIR 指定，启动脚本按“本次启动”生成独立目录。
 * 这样上一代容器残留的 postgres 进程（旧目录里的段）永远不会和新一代撞 key，
 * 否则 PostgreSQL 会看到旧段仍被旧进程附着，直接
 * FATAL: pre-existing shared memory block ... is still in use 退出。
 *
 * 每个段用同名的 .lock 文件 + flock 记录“当前是否有进程附着”：
 * shmat 持共享锁，shmdt/进程退出自动释放；shmctl(IPC_STAT) 试加独占锁，
 * 加不到说明还有进程附着（nattch=1），这样 PostgreSQL 的过期段回收逻辑才正确。 */
#define FNP_SHM_MAX 128
#define FNP_MAP_MAX 128

struct fnp_shm_ent { int id; };
struct fnp_map_ent { void *addr; size_t size; int lockfd; };
static struct fnp_shm_ent fnp_shms[FNP_SHM_MAX];
static int fnp_shm_cnt = 0;
static struct fnp_map_ent fnp_maps[FNP_MAP_MAX];
static int fnp_map_cnt = 0;
static int fnp_priv_seq = 0;

static void fnp_shm_dir(char *out, size_t n) {
    const char *e = getenv("FNPOCKET_SHM_DIR");
    snprintf(out, n, "%s", (e && e[0]) ? e : "/tmp/.fnpocket-shm");
}

static void fnp_shm_mkdir(void) {
    char d[200];
    fnp_shm_dir(d, sizeof d);
    if (mkdir(d, 0777) == 0) chmod(d, 0777);
}

static void fnp_shm_path(int id, char *out, size_t n) {
    char d[160];
    fnp_shm_dir(d, sizeof d);
    snprintf(out, n, "%s/%s%d", d, (id >= 0x40000000) ? "p" : "k", id);
}

static int fnp_shm_lock_open(const char *path, int exclusive, int wait) {
    char lp[260];
    int fd;
    snprintf(lp, sizeof lp, "%s.lock", path);
    fd = open(lp, O_RDWR | O_CREAT, 0666);
    if (fd < 0) return -1;
    if (flock(fd, (exclusive ? LOCK_EX : LOCK_SH) | (wait ? 0 : LOCK_NB)) == 0) return fd;
    close(fd);
    return -1;
}

static int fnp_shm_attached(const char *path) {
    char lp[260];
    int fd;
    snprintf(lp, sizeof lp, "%s.lock", path);
    fd = open(lp, O_RDWR);
    if (fd < 0) return 0;
    if (flock(fd, LOCK_EX | LOCK_NB) == 0) {
        flock(fd, LOCK_UN);
        close(fd);
        return 0;
    }
    close(fd);
    return 1;
}

static int fnp_shm_track(int id) {
    for (int i = 0; i < fnp_shm_cnt; i++) if (fnp_shms[i].id == id) return id;
    if (fnp_shm_cnt < FNP_SHM_MAX) fnp_shms[fnp_shm_cnt++].id = id;
    return id;
}

static int fnp_shm_new_private(void) {
    for (int tries = 0; tries < 1024; tries++) {
        int id = 0x40000000 | ((getpid() & 0x3fff) << 8) | (fnp_priv_seq++ & 0xff);
        int used = 0;
        for (int i = 0; i < fnp_shm_cnt; i++) if (fnp_shms[i].id == id) { used = 1; break; }
        if (!used) return fnp_shm_track(id);
    }
    return 0x40000000;
}

int shmget(key_t key, size_t size, int shmflg) {
    char path[220];
    struct stat st;
    int id, exists, fd;

    if (size > 0x7fffffffUL) { errno = EINVAL; return -1; }
    fnp_shm_mkdir();
    if (key == IPC_PRIVATE) {
        id = fnp_shm_new_private();
    } else {
        id = (int)((unsigned long)key & 0x3fffffffUL);
        if (id == 0) id = 1;
        fnp_shm_track(id);
    }
    fnp_shm_path(id, path, sizeof path);
    exists = (stat(path, &st) == 0);

    if (exists) {
        if ((shmflg & IPC_CREAT) && (shmflg & IPC_EXCL)) { errno = EEXIST; return -1; }
        if (size > 0 && (size_t)st.st_size < size) { errno = EINVAL; return -1; }
        return id;
    }
    if (!(shmflg & IPC_CREAT)) { errno = ENOENT; return -1; }

    fd = open(path, O_RDWR | O_CREAT | O_EXCL, 0666);
    if (fd < 0) {
        if (errno == EEXIST) return id;
        return -1;
    }
    if (ftruncate(fd, size ? (off_t)size : 1) != 0) {
        int e = errno;
        close(fd);
        unlink(path);
        errno = e;
        return -1;
    }
    close(fd);
    return id;
}

void *shmat(int shmid, const void *shmaddr, int shmflg) {
    char path[220];
    struct stat st;
    int fd, prot, lockfd;
    void *p;

    fnp_shm_path(shmid, path, sizeof path);
    fd = open(path, (shmflg & SHM_RDONLY) ? O_RDONLY : O_RDWR);
    if (fd < 0) {
        /* 段已消失时按 Linux 习惯报 EINVAL：PostgreSQL 会当成“没有这个段”而非故障 */
        if (errno == ENOENT) errno = EINVAL;
        return (void *)-1;
    }
    if (fstat(fd, &st) != 0) { int e = errno; close(fd); errno = e; return (void *)-1; }
    prot = PROT_READ | ((shmflg & SHM_RDONLY) ? 0 : PROT_WRITE);
    p = mmap((void *)shmaddr, st.st_size > 0 ? (size_t)st.st_size : 4096,
             prot, MAP_SHARED, fd, 0);
    close(fd);
    if (p == MAP_FAILED) return (void *)-1;
    lockfd = fnp_shm_lock_open(path, 0, 1);
    if (fnp_map_cnt < FNP_MAP_MAX) {
        fnp_maps[fnp_map_cnt].addr = p;
        fnp_maps[fnp_map_cnt].size = st.st_size > 0 ? (size_t)st.st_size : 4096;
        fnp_maps[fnp_map_cnt].lockfd = lockfd;
        fnp_map_cnt++;
    } else if (lockfd >= 0) {
        close(lockfd);
    }
    return p;
}

int shmdt(const void *shmaddr) {
    for (int i = 0; i < fnp_map_cnt; i++) {
        if (fnp_maps[i].addr == shmaddr) {
            size_t sz = fnp_maps[i].size;
            int lfd = fnp_maps[i].lockfd;
            fnp_maps[i] = fnp_maps[--fnp_map_cnt];
            if (lfd >= 0) close(lfd);
            if (munmap((void *)shmaddr, sz) != 0) return -1;
            return 0;
        }
    }
    errno = EINVAL;
    return -1;
}

int shmctl(int shmid, int cmd, struct shmid_ds *buf) {
    char path[220];
    fnp_shm_path(shmid, path, sizeof path);
    if (cmd == IPC_RMID) {
        if (unlink(path) != 0 && errno != ENOENT) return -1;
        for (int i = 0; i < fnp_shm_cnt; i++) {
            if (fnp_shms[i].id == shmid) { fnp_shms[i] = fnp_shms[--fnp_shm_cnt]; break; }
        }
        return 0;
    }
    if (cmd == IPC_STAT || cmd == 13 /* SHM_STAT */) {
        struct stat st;
        if (stat(path, &st) != 0) {
            /* 段不存在时报 EINVAL（不是 ENOENT），PostgreSQL 才会识别为“已消失” */
            errno = EINVAL;
            return -1;
        }
        if (!buf) { errno = EFAULT; return -1; }
        memset(buf, 0, sizeof(*buf));
        buf->shm_segsz = st.st_size;
        buf->shm_atime = st.st_atime;
        buf->shm_dtime = st.st_ctime;
        buf->shm_ctime = st.st_ctime;
        buf->shm_cpid = (pid_t)st.st_uid;
        buf->shm_nattch = fnp_shm_attached(path) ? 1 : 0;
        buf->shm_perm.__key = shmid;
        buf->shm_perm.mode = (mode_t)(st.st_mode & 0777);
        return 0;
    }
    if (cmd == IPC_SET) return 0;
    return 0;
}

/* POSIX 命名共享内存：glibc 的 shm_open 固定写 /dev/shm，Android 没有这个目录 */
static void fnp_devshm_path(const char *name, char *out, size_t n) {
    char d[180];
    fnp_shm_dir(d, sizeof d);
    snprintf(d + strlen(d), sizeof(d) - strlen(d), "/devshm");
    mkdir(d, 0777);
    if (name && name[0] == '/') name++;
    snprintf(out, n, "%s/%s", d, name ? name : "noname");
}

int shm_open(const char *name, int oflag, mode_t mode) {
    char path[400];
    fnp_devshm_path(name, path, sizeof path);
    return open(path, oflag | O_CLOEXEC, mode);
}

int shm_unlink(const char *name) {
    char path[400];
    fnp_devshm_path(name, path, sizeof path);
    return unlink(path);
}
