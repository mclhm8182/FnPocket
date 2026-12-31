package com.fnpocket.installer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 刷机包校验与安全解包 */
final class PackageVerifier {
    static class Payload {
        File rootfsTarGz;
        File bootImg;
        String sha256Rootfs;
        String sha256Boot;
    }

    static String sha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    static String md5(File file) throws Exception {
        return digest(file, "MD5");
    }

    private static String digest(File file, String algo) throws Exception {
        MessageDigest md = MessageDigest.getInstance(algo);
        byte[] buf = new byte[65536];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    /** 解析 SHA256SUMS.txt，格式: "<hex>  <filename>" */
    static Map<String, String> parseSums(String content) {
        Map<String, String> map = new HashMap<>();
        for (String line : content.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            String[] parts = trimmed.split("\\s+", 2);
            if (parts.length == 2 && parts[0].length() == 64) {
                map.put(parts[1].replaceFirst("^\\*", ""), parts[0].toLowerCase(Locale.US));
            }
        }
        return map;
    }

    static Payload unpack(File zipFile, File workDir, String codename) throws Exception {
        if (workDir.exists()) deleteRecursive(workDir);
        if (!workDir.mkdirs()) throw new Exception("无法创建工作目录");

        String sumsContent = "";
        Payload p = new Payload();
        try (ZipFile zip = new ZipFile(zipFile)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                File dest = new File(workDir, name);
                // 防 Zip Slip
                if (!dest.getCanonicalPath().startsWith(workDir.getCanonicalPath() + File.separator)) {
                    throw new Exception("刷机包包含非法路径: " + name);
                }
                if (e.isDirectory()) {
                    dest.mkdirs();
                    continue;
                }
                File parent = dest.getParentFile();
                if (parent != null) parent.mkdirs();
                try (InputStream in = zip.getInputStream(e); FileOutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                if ("SHA256SUMS.txt".equals(name) || name.endsWith("/SHA256SUMS.txt")) {
                    try (InputStream in = zip.getInputStream(e)) {
                        StringBuilder sb = new StringBuilder();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
                        sumsContent = sb.toString();
                    }
                }
            }
        }

        p.rootfsTarGz = new File(workDir, "payload/fnos-rootfs.tar.gz");
        File specificBoot = new File(workDir, "payload/boot-" + codename + ".img");
        p.bootImg = specificBoot.exists() ? specificBoot : new File(workDir, "payload/boot-fnos-generic.img");
        if (!p.rootfsTarGz.isFile()) throw new Exception("刷机包缺少 payload/fnos-rootfs.tar.gz");
        if (!p.bootImg.isFile()) throw new Exception("刷机包缺少 boot-" + codename + ".img 或 boot-fnos-generic.img");

        Map<String, String> sums = parseSums(sumsContent);
        p.sha256Rootfs = sha256(p.rootfsTarGz);
        p.sha256Boot = sha256(p.bootImg);
        verifySum(sums, "payload/fnos-rootfs.tar.gz", p.sha256Rootfs, true);
        verifySum(sums, "payload/" + p.bootImg.getName(), p.sha256Boot, true);
        return p;
    }

    private static void verifySum(Map<String, String> sums, String name, String actual, boolean required)
            throws Exception {
        if (sums.isEmpty()) {
            if (required) throw new Exception("刷机包内未找到 SHA256SUMS.txt，拒绝安装");
            return;
        }
        String expected = sums.get(name);
        if (expected == null) expected = sums.get(name.replaceFirst("^payload/", ""));
        if (expected == null) throw new Exception("SHA256SUMS.txt 缺少 " + name + " 的校验值");
        if (!expected.equalsIgnoreCase(actual)) {
            throw new Exception("SHA256 校验失败: " + name + " 文件可能损坏或被篡改");
        }
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
