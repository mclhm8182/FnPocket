package com.fnpocket.installer;

import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.*;

/** 在线清单解析、官方 ISO 区间下载与断点续传测试 */
public class OnlineFlowTest {

    static class MiniServer implements AutoCloseable {
        final ServerSocket server;
        final byte[] payload;
        final AtomicInteger rangeHits = new AtomicInteger();
        Thread thread;

        MiniServer(byte[] payload) throws Exception {
            this.payload = payload;
            server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket s = server.accept()) {
                        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                        String line = r.readLine();
                        String range = null;
                        while ((line = r.readLine()) != null && !line.isEmpty()) {
                            if (line.toLowerCase().startsWith("range:")) range = line.substring(6).trim();
                        }
                        int from = 0;
                        boolean partial = false;
                        if (range != null && range.startsWith("bytes=")) {
                            rangeHits.incrementAndGet();
                            from = Integer.parseInt(range.substring(6, range.indexOf('-')));
                            partial = true;
                        }
                        byte[] slice = new byte[Math.max(0, payload.length - from)];
                        System.arraycopy(payload, from, slice, 0, slice.length);
                        OutputStream os = s.getOutputStream();
                        String header = partial
                                ? "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + from + "-"
                                  + (payload.length - 1) + "/" + payload.length + "\r\nContent-Length: "
                                  + slice.length + "\r\nConnection: close\r\n\r\n"
                                : "HTTP/1.1 200 OK\r\nContent-Length: " + slice.length
                                  + "\r\nConnection: close\r\n\r\n";
                        os.write(header.getBytes(StandardCharsets.US_ASCII));
                        os.write(slice);
                        os.flush();
                    } catch (Exception ignored) {
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        String url() { return "http://127.0.0.1:" + server.getLocalPort() + "/part"; }
        public void close() throws Exception { server.close(); }
    }

    private static byte[] gzip(String text) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bos)) {
            g.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return bos.toByteArray();
    }

    @Test
    public void manifestParsesOfficialRangeAndMd5() throws Exception {
        JSONObject o = new JSONObject("{\n"
                + "\"fnos_version\":\"1.2.1011\",\"webui_port\":8000,\n"
                + "\"components\":[{\"id\":\"fnos-rootfs\",\"name\":\"rootfs\","
                + "\"url\":\"https://x/iso\",\"offset\":1153030144,\"size\":2043786507,"
                + "\"md5\":\"f627526009d1e6339365cd9508158da0\"}]\n}");
        Manifest m = Manifest.parse(o);
        Manifest.Component c = m.componentsFor("whyred").get(0);
        assertEquals(1153030144L, c.offset);
        assertEquals(2043786507L, c.size);
        assertEquals("f627526009d1e6339365cd9508158da0", c.md5);
        assertEquals(1, m.componentsFor("alioth").size());
    }

    @Test
    public void downloaderExtractsOffsetRangeAndResumes() throws Exception {
        byte[] isoPrefix = "FAKE ISO HEADER 0123456789".getBytes(StandardCharsets.US_ASCII);
        byte[] rootfs = gzip("fnos rootfs payload 0123456789");
        byte[] iso = new byte[isoPrefix.length + rootfs.length];
        System.arraycopy(isoPrefix, 0, iso, 0, isoPrefix.length);
        System.arraycopy(rootfs, 0, iso, isoPrefix.length, rootfs.length);

        try (MiniServer server = new MiniServer(iso)) {
            File dir = Files.createTempDirectory("fnpocket-dl-").toFile();
            byte[] half = new byte[8];
            System.arraycopy(rootfs, 0, half, 0, half.length);
            Files.write(new File(dir, "rootfs.part").toPath(), half);

            Manifest.Component c = new Manifest.Component();
            c.id = "rootfs";
            c.name = "fnOS rootfs";
            c.url = server.url();
            c.offset = isoPrefix.length;
            c.size = rootfs.length;
            c.sha256 = PackageVerifier.sha256(write(new File(dir, "expected.bin"), rootfs));

            File done = Downloader.download(c, dir, (name, downloaded, total) -> {});
            assertArrayEquals(rootfs, Files.readAllBytes(done.toPath()));
            assertTrue(Downloader.isGzip(done));
            assertEquals(1, server.rangeHits.get());
            PackageVerifier.deleteRecursive(dir);
        }
    }

    @Test(expected = Exception.class)
    public void downloaderRejectsBadSha256() throws Exception {
        byte[] payload = gzip("corrupted content");
        try (MiniServer server = new MiniServer(payload)) {
            File dir = Files.createTempDirectory("fnpocket-dl-").toFile();
            Manifest.Component c = new Manifest.Component();
            c.id = "bad";
            c.name = "bad";
            c.url = server.url();
            c.sha256 = "0000000000000000000000000000000000000000000000000000000000000000";
            c.size = payload.length;
            try {
                Downloader.download(c, dir, (name, downloaded, total) -> {});
            } finally {
                PackageVerifier.deleteRecursive(dir);
            }
        }
    }

    private static File write(File f, byte[] data) throws Exception {
        Files.write(f.toPath(), data);
        return f;
    }
}
