package com.fnpocket.installer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 按官方源字节区间断点续传下载，完成后校验长度与哈希 */
final class Downloader {
    interface Progress {
        void onProgress(String name, long downloaded, long total);
    }

    /** 在目录里找一份已经下载好、哈希校验通过的系统包；找不到返回 null。 */
    static File findExisting(Manifest.Component c, File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File done = new File(dir, c.id + ".bin");
        return (done.isFile() && hashMatches(done, c)) ? done : null;
    }

    static File download(Manifest.Component c, File dir, Progress progress) throws Exception {
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建下载目录");
        File part = new File(dir, c.id + ".part");
        File done = new File(dir, c.id + ".bin");
        if (done.isFile() && hashMatches(done, c)) {
            progress.onProgress(c.name, done.length(), done.length());
            return done;
        }
        if (c.url == null || c.url.trim().isEmpty()) {
            throw new Exception("组件「" + c.name + "」尚无下载地址：" + c.note);
        }

        long total = c.size > 0 ? c.size : -1;
        long existing = part.isFile() ? part.length() : 0;
        if (total > 0 && existing >= total) existing = 0; // 大小异常则重下

        long start = c.offset + existing;
        long end = total > 0 ? (c.offset + total - 1) : -1;
        HttpURLConnection conn = (HttpURLConnection) new URL(c.url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        String range = "bytes=" + start + "-" + (end > 0 ? String.valueOf(end) : "");
        conn.setRequestProperty("Range", range);
        int code = conn.getResponseCode();
        if (code != 200 && code != 206) {
            throw new Exception("下载失败 HTTP " + code + "：" + c.name);
        }
        if (total <= 0) {
            long contentLength = conn.getContentLengthLong();
            if (contentLength > 0) total = contentLength + (code == 206 ? existing : 0);
        }
        boolean append = code == 206 && existing > 0;
        long downloaded = append ? existing : 0;
        try (InputStream in = conn.getInputStream();
             OutputStream out = new FileOutputStream(part, append)) {
            if (code == 200 && c.offset > 0) {
                long skip = c.offset;
                while (skip > 0) {
                    long n = in.skip(skip);
                    if (n <= 0) {
                        if (in.read() < 0) throw new Exception("官方镜像不符合预期大小");
                        skip--;
                    } else skip -= n;
                }
            }
            byte[] buf = new byte[65536];
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
                if (total > 0 && downloaded + n > total) n = (int) (total - downloaded);
                if (n <= 0) break;
                out.write(buf, 0, n);
                downloaded += n;
                if (downloaded - lastReport > 262144) {
                    progress.onProgress(c.name, downloaded, total);
                    lastReport = downloaded;
                }
            }
        } finally {
            conn.disconnect();
        }
        progress.onProgress(c.name, downloaded, total > 0 ? total : downloaded);

        if (total > 0 && part.length() != total) {
            throw new Exception("下载不完整：" + c.name + "（" + part.length() + " / " + total + " 字节）");
        }
        if (!hashMatches(part, c)) {
            throw new Exception("校验失败（SHA256/MD5）：" + c.name + "，请重新下载");
        }
        if (!isGzip(part)) {
            throw new Exception("镜像格式校验失败（非 gzip 根文件系统）：" + c.name);
        }
        if (!part.renameTo(done)) {
            throw new Exception("无法保存已下载组件：" + c.name);
        }
        return done;
    }

    /** 只需确认 gzip 魔数，避免把整包读进内存 */
    static boolean isGzip(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) {
            byte[] head = new byte[2];
            return in.read(head) == 2 && head[0] == (byte) 0x1f && head[1] == (byte) 0x8b;
        }
    }

    private static boolean hashMatches(File file, Manifest.Component c) {
        if (c.sha256 != null && !c.sha256.trim().isEmpty()) {
            try { return c.sha256.equalsIgnoreCase(PackageVerifier.sha256(file)); }
            catch (Exception e) { return false; }
        }
        if (c.md5 != null && !c.md5.trim().isEmpty()) {
            try { return c.md5.equalsIgnoreCase(PackageVerifier.md5(file)); }
            catch (Exception e) { return false; }
        }
        return true;
    }
}
