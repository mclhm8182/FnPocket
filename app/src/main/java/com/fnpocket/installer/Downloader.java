package com.fnpocket.installer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 支持断点续传的组件下载器，完成后做 SHA256 校验 */
final class Downloader {
    interface Progress {
        void onProgress(String name, long downloaded, long total);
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

        long existing = part.isFile() ? part.length() : 0;
        if (c.size > 0 && existing >= c.size) existing = 0; // 大小异常则重新下载

        HttpURLConnection conn = (HttpURLConnection) new URL(c.url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        if (existing > 0) conn.setRequestProperty("Range", "bytes=" + existing + "-");
        int code = conn.getResponseCode();
        if (code != 200 && code != 206) {
            throw new Exception("下载失败 HTTP " + code + "：" + c.name);
        }
        boolean append = code == 206;
        long total = c.size > 0 ? c.size : parseContentRange(conn.getHeaderField("Content-Range"),
                conn.getContentLengthLong() + (append ? existing : 0));
        long downloaded = append ? existing : 0;
        try (InputStream in = conn.getInputStream();
             OutputStream out = new FileOutputStream(part, append)) {
            byte[] buf = new byte[65536];
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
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
        progress.onProgress(c.name, downloaded, total);

        if (!hashMatches(part, c)) {
            throw new Exception("校验失败（SHA256/MD5）：" + c.name + "，请检查网络或重新下载");
        }
        if (!part.renameTo(done)) {
            throw new Exception("无法保存已下载组件：" + c.name);
        }
        return done;
    }

    private static long parseContentRange(String range, long fallback) {
        if (range != null && range.contains("/")) {
            try {
                return Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
            } catch (Exception ignored) {
            }
        }
        return fallback;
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
        return true; // 清单未给校验值时仅提示
    }
}
