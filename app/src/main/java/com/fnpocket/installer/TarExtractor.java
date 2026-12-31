package com.fnpocket.installer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * 纯 Java 的 tar.gz 解包器。
 *
 * 不用 Android 自带的 /system/bin/tar（toybox）：它会拒绝创建指向 rootfs 外部的符号链接
 * （Debian rootfs 里 /usr/bin/awk -> /etc/alternatives/awk、/lib/systemd/systemd 这类绝对链接成百上千），
 * 还会把包内硬链接报 Permission denied，真机上直接解包失败。
 *
 * 这里 gzip 仍交给系统自带 gzip -dc 解压（保证速度），tar 头由 Java 解析：
 * 目录、普通文件、符号链接（包括绝对路径链接）、硬链接、GNU 长文件名、PAX 扩展头都按原样恢复，
 * 文件权限位（可执行位）也按包头恢复。
 */
final class TarExtractor {

    interface Progress {
        void onBytes(long extractedBytes);
    }

    private static final int BLOCK = 512;

    private TarExtractor() {
    }

    static void extract(File archive, File destDir) throws IOException {
        extract(archive, destDir, null);
    }

    static void extract(File archive, File destDir, Progress progress) throws IOException {
        Path root = destDir.toPath().toAbsolutePath().normalize();
        Files.createDirectories(root);

        // 先用系统 gzip -dc 原生解压（速度快），解出来的 tar 流交给 Java 解析；
        // 系统没有 gzip 时退回 Java GZIPInputStream。
        Process proc = null;
        try {
            proc = new ProcessBuilder("gzip", "-dc", archive.getAbsolutePath()).start();
        } catch (IOException e) {
            proc = null;
        }
        if (proc != null) {
            try {
                try (InputStream in = new BufferedInputStream(proc.getInputStream(), 1 << 20)) {
                    parseTar(in, root, progress);
                }
                int code;
                try {
                    code = proc.waitFor();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    proc.destroy();
                    throw new IOException("解压被中断");
                }
                if (code != 0) throw new IOException("gzip 解压失败（退出码 " + code + "）");
            } finally {
                try { proc.getErrorStream().close(); } catch (IOException ignored) { }
                proc.destroy();
            }
            return;
        }
        try (InputStream gz = new GZIPInputStream(
                new BufferedInputStream(new FileInputStream(archive), 1 << 20), 1 << 16)) {
            parseTar(gz, root, progress);
        }
    }

    private static void parseTar(InputStream in, Path root, Progress progress) throws IOException {
        byte[] hdr = new byte[BLOCK];
        byte[] copyBuf = new byte[64 * 1024];
        long total = 0;
        long lastReport = 0;

        String pendingName = null;
        String pendingLink = null;
        long pendingSize = -1;
        Map<String, String> globalPax = new HashMap<>();
        List<Path> dirOrder = new ArrayList<>();
        List<Integer> dirModes = new ArrayList<>();

        while (readBlock(in, hdr)) {
            if (isZero(hdr)) break; // 归档结束块

            char type = (char) (hdr[156] & 0xff);
            long size = parseNumber(hdr, 124, 12);

            // GNU 长文件名 / 长链接名
            if (type == 'L' || type == 'K') {
                byte[] data = readData(in, size);
                String s = cstr(data, 0, data.length);
                if (type == 'L') pendingName = s;
                else pendingLink = s;
                continue;
            }
            // PAX 扩展头（path/linkpath/size 等），只处理会影响解包的几个字段
            if (type == 'x' || type == 'g') {
                byte[] data = readData(in, size);
                Map<String, String> kv = parsePax(data);
                if (type == 'g') {
                    globalPax.putAll(kv);
                } else {
                    if (kv.containsKey("path")) pendingName = kv.get("path");
                    if (kv.containsKey("linkpath")) pendingLink = kv.get("linkpath");
                    if (kv.containsKey("size")) {
                        try { pendingSize = Long.parseLong(kv.get("size")); } catch (Exception ignored) { }
                    }
                }
                continue;
            }

            String name = cstr(hdr, 0, 100);
            if (isUstar(hdr)) {
                String prefix = cstr(hdr, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
            }
            String link = cstr(hdr, 157, 100);
            int mode = (int) parseNumber(hdr, 100, 8);
            if (pendingName != null) { name = pendingName; pendingName = null; }
            if (pendingLink != null) { link = pendingLink; pendingLink = null; }
            if (pendingSize >= 0) { size = pendingSize; pendingSize = -1; }
            String globalPath = globalPax.get("path");
            if (globalPath != null && name.isEmpty()) name = globalPath;

            String clean = cleanName(name);
            Path path = null;
            if (clean != null && !clean.isEmpty()) {
                Path p = root.resolve(clean).normalize();
                if (p.startsWith(root) && !p.equals(root)) path = p;
            }

            // 普通文件：流式写出
            if (type == '0' || type == '\0' || type == '7') {
                if (path == null) {
                    skipFully(in, size);
                    continue;
                }
                ensureParent(path);
                deleteIfExists(path);
                long remaining = size;
                try (OutputStream os = new BufferedOutputStream(new FileOutputStream(path.toFile()), 256 * 1024)) {
                    while (remaining > 0) {
                        int want = (int) Math.min(copyBuf.length, remaining);
                        int n = in.read(copyBuf, 0, want);
                        if (n < 0) throw new IOException("tar 数据意外结束：" + name);
                        os.write(copyBuf, 0, n);
                        remaining -= n;
                        total += n;
                        if (progress != null && total - lastReport >= 64L * 1024 * 1024) {
                            lastReport = total;
                            progress.onBytes(total);
                        }
                    }
                }
                skipPadding(in, size);
                applyMode(path, mode);
                continue;
            }

            if (type == '5') {
                if (path != null) {
                    Files.createDirectories(path);
                    if (mode > 0) {
                        dirOrder.add(path);
                        dirModes.add(mode);
                    }
                }
                skipPadding(in, size);
                continue;
            }

            if (type == '2') {
                if (path != null && !link.isEmpty()) {
                    ensureParent(path);
                    deleteIfExists(path);
                    try {
                        Files.createSymbolicLink(path, Paths.get(link));
                    } catch (Exception e) {
                        // 个别文件系统不允许建链接时忽略该条，继续解包其余文件
                    }
                }
                skipPadding(in, size);
                continue;
            }

            if (type == '1') {
                if (path != null && !link.isEmpty()) {
                    String lc = cleanName(link);
                    if (lc != null && !lc.isEmpty()) {
                        Path target = root.resolve(lc).normalize();
                        if (target.startsWith(root)) {
                            ensureParent(path);
                            deleteIfExists(path);
                            try {
                                Files.createLink(path, target);
                            } catch (Exception e) {
                                // 硬链接建不了就复制一份，保证文件内容存在
                                if (Files.isRegularFile(target)) {
                                    try {
                                        Files.copy(target, path, StandardCopyOption.REPLACE_EXISTING);
                                        applyMode(path, mode);
                                    } catch (Exception ignored) { }
                                }
                            }
                        }
                    }
                }
                skipPadding(in, size);
                continue;
            }

            // FIFO / 设备节点等跳过
            skipPadding(in, size);
        }

        // 目录权限最后从深到浅恢复，避免提前去掉写权限导致子文件建不出来
        for (int i = dirOrder.size() - 1; i >= 0; i--) {
            applyMode(dirOrder.get(i), dirModes.get(i));
        }
        if (progress != null) progress.onBytes(total);
    }

    private static String cleanName(String raw) {
        if (raw == null) return null;
        String s = raw;
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        if (s.equals(".") || s.isEmpty()) return "";
        for (String seg : s.split("/")) {
            if (seg.equals("..")) return null;
        }
        return s;
    }

    private static void ensureParent(Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
    }

    private static void deleteIfExists(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            deleteTree(path);
        } else {
            Files.delete(path);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path child : ds) deleteTree(child);
            }
        }
        Files.deleteIfExists(dir);
    }

    private static void applyMode(Path path, int mode) {
        if (mode <= 0) return;
        try {
            Set<PosixFilePermission> perms = EnumSet.noneOf(PosixFilePermission.class);
            if ((mode & 0400) != 0) perms.add(PosixFilePermission.OWNER_READ);
            if ((mode & 0200) != 0) perms.add(PosixFilePermission.OWNER_WRITE);
            if ((mode & 0100) != 0) perms.add(PosixFilePermission.OWNER_EXECUTE);
            if ((mode & 0040) != 0) perms.add(PosixFilePermission.GROUP_READ);
            if ((mode & 0020) != 0) perms.add(PosixFilePermission.GROUP_WRITE);
            if ((mode & 0010) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE);
            if ((mode & 0004) != 0) perms.add(PosixFilePermission.OTHERS_READ);
            if ((mode & 0002) != 0) perms.add(PosixFilePermission.OTHERS_WRITE);
            if ((mode & 0001) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(path, perms);
        } catch (Exception ignored) {
        }
    }

    private static boolean readBlock(InputStream in, byte[] block) throws IOException {
        int off = 0;
        while (off < BLOCK) {
            int n = in.read(block, off, BLOCK - off);
            if (n < 0) return false;
            off += n;
        }
        return true;
    }

    private static boolean isZero(byte[] b) {
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        long pad = (BLOCK - (size % BLOCK)) % BLOCK;
        skipFully(in, pad);
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long left = n;
        byte[] buf = null;
        while (left > 0) {
            if (buf == null) buf = new byte[8192];
            long skipped = in.skip(left);
            if (skipped > 0) {
                left -= skipped;
                continue;
            }
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) return;
            left -= r;
        }
    }

    private static byte[] readData(InputStream in, long size) throws IOException {
        if (size < 0 || size > 8 * 1024 * 1024) throw new IOException("tar 元数据块过大: " + size);
        byte[] data = new byte[(int) size];
        int off = 0;
        while (off < data.length) {
            int n = in.read(data, off, data.length - off);
            if (n < 0) throw new IOException("tar 元数据意外结束");
            off += n;
        }
        skipPadding(in, size);
        return data;
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        int max = Math.min(off + len, b.length);
        while (end < max && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static boolean isUstar(byte[] hdr) {
        return hdr.length > 262 && hdr[257] == 'u' && hdr[258] == 's' && hdr[259] == 't'
                && hdr[260] == 'a' && hdr[261] == 'r';
    }

    /** 解析 tar 数字字段：支持八进制文本与 GNU base-256 二进制 */
    private static long parseNumber(byte[] b, int off, int len) {
        if ((b[off] & 0x80) != 0) {
            long v = 0;
            for (int i = 0; i < len; i++) {
                v = (v << 8) | (b[off + i] & 0xff);
            }
            return v & 0x7fffffffffffffffL;
        }
        long v = 0;
        int i = off;
        int end = off + len;
        while (i < end && (b[i] == ' ' || b[i] == 0)) i++;
        for (; i < end; i++) {
            int c = b[i] & 0xff;
            if (c < '0' || c > '7') break;
            v = (v << 3) | (c - '0');
        }
        return v;
    }

    private static Map<String, String> parsePax(byte[] data) {
        Map<String, String> out = new HashMap<>();
        int pos = 0;
        while (pos < data.length) {
            int sp = pos;
            while (sp < data.length && data[sp] != ' ') sp++;
            if (sp >= data.length) break;
            int recLen;
            try {
                recLen = Integer.parseInt(new String(data, pos, sp - pos, StandardCharsets.US_ASCII));
            } catch (Exception e) {
                break;
            }
            if (recLen <= 0 || pos + recLen > data.length) break;
            int kvStart = sp + 1;
            int kvEnd = pos + recLen;
            if (kvEnd > kvStart && data[kvEnd - 1] == '\n') kvEnd--;
            int eq = kvStart;
            while (eq < kvEnd && data[eq] != '=') eq++;
            if (eq > kvStart) {
                String k = new String(data, kvStart, eq - kvStart, StandardCharsets.UTF_8);
                String v = new String(data, eq + 1, kvEnd - eq - 1, StandardCharsets.UTF_8);
                out.put(k, v);
            }
            pos += recLen;
        }
        return out;
    }
}
