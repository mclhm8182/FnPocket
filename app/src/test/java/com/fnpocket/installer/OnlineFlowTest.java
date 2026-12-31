package com.fnpocket.installer;

import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** 在线清单解析与断点续传下载器测试 */
public class OnlineFlowTest {

    /** 极简 HTTP 服务，仅支持 GET 与 Range，避免依赖 jdk.httpserver 模块 */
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
                        byte[] slice = new byte[payload.length - from];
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

    @Test
    public void manifestFiltersComponentsByDevice() throws Exception {
        JSONObject o = new JSONObject("{\n"
                + "\"fnos_version\":\"1.2.1011\",\n"
                + "\"webui_port\":5666,\n"
                + "\"components\":[\n"
                + "  {\"id\":\"fnos-rootfs\",\"name\":\"rootfs\",\"url\":\"https://x/r.tar.gz\",\"required\":true},\n"
                + "  {\"id\":\"whyred-fw\",\"name\":\"fw\",\"url\":\"https://x/fw.bin\",\"devices\":[\"whyred\"]},\n"
                + "  {\"id\":\"alioth-fw\",\"name\":\"fw2\",\"url\":\"https://x/fw2.bin\",\"devices\":[\"alioth\"]}\n"
                + "]\n}");
        Manifest m = Manifest.parse(o);
        assertEquals("1.2.1011", m.fnosVersion);
        assertEquals(5666, m.webuiPort);
        List<Manifest.Component> whyred = m.componentsFor("whyred");
        assertEquals(2, whyred.size());
        assertEquals("fnos-rootfs", whyred.get(0).id);
        assertEquals("whyred-fw", whyred.get(1).id);
        assertEquals(2, m.componentsFor("alioth").size());
    }

    @Test
    public void downloaderResumesAndVerifiesSha256() throws Exception {
        byte[] payload = "fnos online component payload 0123456789".getBytes(StandardCharsets.UTF_8);
        String sha = PackageVerifier.sha256(write(new File(System.getProperty("java.io.tmpdir"), "sha-src.bin"), payload));
        try (MiniServer server = new MiniServer(payload)) {
            File dir = Files.createTempDirectory("fnpocket-dl-").toFile();
            byte[] half = new byte[10];
            System.arraycopy(payload, 0, half, 0, half.length);
            Files.write(new File(dir, "rootfs.part").toPath(), half);

            Manifest.Component c = new Manifest.Component();
            c.id = "rootfs";
            c.name = "fnOS rootfs";
            c.url = server.url();
            c.sha256 = sha;
            c.size = payload.length;

            File done = Downloader.download(c, dir, (name, downloaded, total) -> {});
            assertArrayEquals(payload, Files.readAllBytes(done.toPath()));
            assertEquals(1, server.rangeHits.get());
            PackageVerifier.deleteRecursive(dir);
        }
    }

    @Test(expected = Exception.class)
    public void downloaderRejectsBadSha256() throws Exception {
        byte[] payload = "corrupted content".getBytes(StandardCharsets.UTF_8);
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
