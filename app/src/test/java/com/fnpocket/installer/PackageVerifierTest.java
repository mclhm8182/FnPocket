package com.fnpocket.installer;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/** 校验逻辑单元测试（不依赖 Android 运行环境） */
public class PackageVerifierTest {

    @Test
    public void parseSumsHandlesBinaryMarkerAndComments() {
        String sums = "# generated\n"
                + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  payload/fnos-rootfs.tar.gz\n"
                + "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb *payload/boot-whyred.img\n";
        Map<String, String> map = PackageVerifier.parseSums(sums);
        assertEquals(2, map.size());
        assertEquals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                map.get("payload/fnos-rootfs.tar.gz"));
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                map.get("payload/boot-whyred.img"));
    }

    @Test
    public void sha256OfEmptyInputIsKnownDigest() throws Exception {
        File empty = File.createTempFile("fnpocket-sha-", ".bin");
        empty.deleteOnExit();
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                PackageVerifier.sha256(empty));
    }

    @Test
    public void unpackVerifiesSumsAndSelectsDeviceBootImg() throws Exception {
        File dir = Files.createTempDirectory("fnpocket-test-").toFile();
        File zip = new File(dir, "pkg.zip");
        String rootfs = "fake rootfs payload";
        String boot = "fake whyred boot";
        String sums = PackageVerifier.sha256(write(new File(dir, "r.tmp"), rootfs)) + "  payload/fnos-rootfs.tar.gz\n"
                + PackageVerifier.sha256(write(new File(dir, "b.tmp"), boot)) + "  payload/boot-whyred.img\n";
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
            put(zos, "payload/fnos-rootfs.tar.gz", rootfs);
            put(zos, "payload/boot-whyred.img", boot);
            put(zos, "SHA256SUMS.txt", sums);
        }
        PackageVerifier.Payload p = PackageVerifier.unpack(zip, new File(dir, "work"), "whyred");
        assertEquals(rootfs, new String(Files.readAllBytes(p.rootfsTarGz.toPath()), StandardCharsets.UTF_8));
        assertEquals("boot-whyred.img", p.bootImg.getName());
        PackageVerifier.deleteRecursive(dir);
    }

    @Test(expected = Exception.class)
    public void unpackRejectsTamperedPayload() throws Exception {
        File dir = Files.createTempDirectory("fnpocket-test-").toFile();
        File zip = new File(dir, "bad.zip");
        String sums = "0000000000000000000000000000000000000000000000000000000000000000  payload/fnos-rootfs.tar.gz\n"
                + "0000000000000000000000000000000000000000000000000000000000000000  payload/boot-whyred.img\n";
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
            put(zos, "payload/fnos-rootfs.tar.gz", "rootfs");
            put(zos, "payload/boot-whyred.img", "boot");
            put(zos, "SHA256SUMS.txt", sums);
        }
        try {
            PackageVerifier.unpack(zip, new File(dir, "work"), "whyred");
        } finally {
            PackageVerifier.deleteRecursive(dir);
        }
    }

    @Test(expected = Exception.class)
    public void unpackRejectsZipSlip() throws Exception {
        File dir = Files.createTempDirectory("fnpocket-test-").toFile();
        File zip = new File(dir, "slip.zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
            put(zos, "../evil.txt", "pwned");
        }
        try {
            PackageVerifier.unpack(zip, new File(dir, "work"), "whyred");
        } finally {
            PackageVerifier.deleteRecursive(dir);
        }
    }

    private static File write(File f, String content) throws Exception {
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static void put(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
