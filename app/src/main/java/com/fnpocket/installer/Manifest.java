package com.fnpocket.installer;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 在线分发清单：APK 只带清单与下载器，系统本体按需从官方源拉取 */
final class Manifest {
    static class Component {
        String id;
        String name;
        String url;
        String sha256;
        String md5;
        long offset; // 官方 ISO 内的字节起点；0 表示整文件
        long size;
        boolean required;
        List<String> devices = new ArrayList<>();
        String note;
    }

    String fnosVersion = "";
    String sourcePage = "";
    String sourceName = "";
    String remoteManifest = "";
    int webuiPort = 5666;
    String defaultUser = "admin";
    final List<Component> components = new ArrayList<>();

    static Manifest loadBundled(Context ctx) {
        try (InputStream in = ctx.getAssets().open("manifest.json");
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            return parse(new JSONObject(sb.toString()));
        } catch (Exception e) {
            return new Manifest();
        }
    }

    static Manifest fetch(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("GET");
        try (InputStream in = conn.getInputStream();
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            return parse(new JSONObject(sb.toString()));
        } finally {
            conn.disconnect();
        }
    }

    static Manifest parse(JSONObject o) {
        Manifest m = new Manifest();
        m.fnosVersion = o.optString("fnos_version", "");
        m.sourcePage = o.optString("source_page", "");
        m.sourceName = o.optString("source_name", "");
        m.remoteManifest = o.optString("remote_manifest", "");
        m.webuiPort = o.optInt("webui_port", 5666);
        m.defaultUser = o.optString("default_user", "admin");
        JSONArray arr = o.optJSONArray("components");
        if (arr == null) return m;
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject co = arr.getJSONObject(i);
                Component c = new Component();
                c.id = co.optString("id", "component-" + i);
                c.name = co.optString("name", c.id);
                c.url = co.optString("url", "");
                c.sha256 = co.optString("sha256", "");
                c.md5 = co.optString("md5", "");
                c.offset = co.optLong("offset", 0);
                c.size = co.optLong("size", 0);
                c.required = co.optBoolean("required", true);
                c.note = co.optString("note", "");
                JSONArray devs = co.optJSONArray("devices");
                if (devs != null) {
                    for (int j = 0; j < devs.length(); j++) c.devices.add(devs.optString(j, ""));
                }
                m.components.add(c);
            } catch (Exception ignored) {
            }
        }
        return m;
    }

    /** 返回适用于当前机型的组件 */
    List<Component> componentsFor(String codename) {
        List<Component> out = new ArrayList<>();
        for (Component c : components) {
            if (c.devices.isEmpty() || c.devices.contains(codename)) out.add(c);
        }
        return out;
    }
}
