package com.fnpocket.installer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** 执行 root / 普通 shell 命令 */
final class Shell {
    static class Result {
        final int exitCode;
        final String output;
        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
        boolean ok() { return exitCode == 0; }
    }

    static Result run(String command, boolean asRoot) {
        String[] cmd = asRoot
                ? new String[]{"su", "-c", command}
                : new String[]{"/system/bin/sh", "-c", command};
        Process process = null;
        try {
            process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            int code = process.waitFor();
            return new Result(code, sb.toString().trim());
        } catch (Exception e) {
            return new Result(-1, e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            if (process != null) process.destroy();
        }
    }

    static Result root(String command) { return run(command, true); }
    static Result sh(String command) { return run(command, false); }

    static String getprop(String key) {
        return sh("getprop " + key).output.replace("\r", "").trim();
    }
}
