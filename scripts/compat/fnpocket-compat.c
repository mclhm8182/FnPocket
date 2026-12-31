#define _GNU_SOURCE
#include <dlfcn.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>
#include <stdio.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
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
