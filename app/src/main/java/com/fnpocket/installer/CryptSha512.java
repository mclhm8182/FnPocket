package com.fnpocket.installer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * SHA-512 crypt（{@code $6$}），即 glibc {@code crypt(3)} 在 Debian/Ubuntu 上的默认算法。
 *
 * <p>为什么自己写：fnOS 的登录校验在容器里用 {@code crypt()} 比对 {@code /etc/shadow}，
 * 而把密码写进 shadow 这件事过去是由容器内的 {@code useradd} / {@code chpasswd} 在 PRoot 的
 * “假 root”下完成的——内核并不给 App 改属主的权限，这条链路在真机上一直不可靠。
 * 现在改成 App 在启动容器前直接用 Java 写账号文件（见 {@link AccountSetup}），
 * 就必须在 Java 里能算出同样的哈希。
 */
final class CryptSha512 {
    private static final char[] B64 =
            "./0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();

    /** sha-crypt 的字节输出顺序（21 组 3 字节，覆盖 B[0..62]，最后 B[63] 单独出 2 个字符） */
    private static final int[] ORDER = {
            0, 21, 42, 22, 43, 1, 44, 2, 23, 3, 24, 45,
            25, 46, 4, 47, 5, 26, 6, 27, 48,
            28, 49, 7, 50, 8, 29, 9, 30, 51,
            31, 52, 10, 53, 11, 32, 12, 33, 54,
            34, 55, 13, 56, 14, 35, 15, 36, 57,
            37, 58, 16, 59, 17, 38, 18, 39, 60,
            40, 61, 19, 62, 20, 41
    };

    static final int DEFAULT_ROUNDS = 5000;
    static final int MAX_SALT = 16;

    private CryptSha512() {
    }

    static String hash(String password, String salt) {
        return hash(password, salt, DEFAULT_ROUNDS);
    }

    static String hash(String password, String salt, int rounds) {
        if (rounds < 1000) rounds = 1000;
        if (rounds > 999999999) rounds = 999999999;
        if (salt.length() > MAX_SALT) salt = salt.substring(0, MAX_SALT);
        byte[] pw = password.getBytes(StandardCharsets.UTF_8);
        byte[] sb = salt.getBytes(StandardCharsets.UTF_8);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");

            // B = SHA512(password || salt || password)
            md.update(pw);
            md.update(sb);
            md.update(pw);
            byte[] b = md.digest();

            // A = SHA512(password || salt || B || 按密码长度逐位混入 B 或 password)
            md.reset();
            md.update(pw);
            md.update(sb);
            // 并入 len(password) 个字节的 B（B 循环使用）：等价于把密码长度这一信息编码进摘要
            for (int i = 0; i < pw.length; i++) md.update(b[i % 64]);
            for (int cnt = pw.length; cnt > 0; cnt >>= 1) {
                if ((cnt & 1) != 0) md.update(b);
                else md.update(pw);
            }
            byte[] a = md.digest();

            // DP = SHA512(password 重复 len(password) 次)，再铺成长度 len(password) 的 P
            md.reset();
            for (int i = 0; i < pw.length; i++) md.update(pw);
            byte[] dp = md.digest();
            byte[] p = new byte[pw.length];
            for (int i = 0; i < p.length; i++) p[i] = dp[i % 64];

            // S = SHA512(salt 重复 (16 + A[0]) 次) 的前 len(salt) 字节
            md.reset();
            for (int i = 0; i < 16 + (a[0] & 0xff); i++) md.update(sb);
            byte[] dsFull = md.digest();
            byte[] s = new byte[sb.length];
            System.arraycopy(dsFull, 0, s, 0, s.length);

            // 主循环
            byte[] cur = a;
            for (int i = 0; i < rounds; i++) {
                md.reset();
                if ((i & 1) != 0) md.update(p);
                else md.update(cur);
                if (i % 3 != 0) md.update(s);
                if (i % 7 != 0) md.update(p);
                if ((i & 1) != 0) md.update(cur);
                else md.update(p);
                cur = md.digest();
            }

            // 编码：小端 base64，21 组 3 字节各出 4 个字符，最后一个字节出 2 个
            StringBuilder out = new StringBuilder(86);
            for (int i = 0; i < 63; i += 3) {
                int w = ((cur[ORDER[i]] & 0xff) << 16)
                        | ((cur[ORDER[i + 1]] & 0xff) << 8)
                        | (cur[ORDER[i + 2]] & 0xff);
                for (int j = 0; j < 4; j++) {
                    out.append(B64[w & 0x3f]);
                    w >>= 6;
                }
            }
            int w = cur[63] & 0xff;
            for (int j = 0; j < 2; j++) {
                out.append(B64[w & 0x3f]);
                w >>= 6;
            }
            String head = rounds == DEFAULT_ROUNDS ? "$6$" : "$6$rounds=" + rounds + "$";
            return head + salt + "$" + out;
        } catch (Exception e) {
            throw new IllegalStateException("SHA-512 crypt 计算失败", e);
        }
    }

    static String makeSalt() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder(MAX_SALT);
        for (int i = 0; i < MAX_SALT; i++) sb.append(B64[r.nextInt(64)]);
        return sb.toString();
    }

    /** 校验密码与 shadow 里的 {@code $6$...} 是否一致（常数时间比较，避免逐字节提前返回） */
    static boolean verify(String password, String encoded) {
        if (encoded == null || !encoded.startsWith("$6$")) return false;
        String rest = encoded.substring(3);
        int rounds = DEFAULT_ROUNDS;
        String declared = null;
        if (rest.startsWith("rounds=")) {
            int d = rest.indexOf('$');
            if (d < 0) return false;
            try {
                rounds = Integer.parseInt(rest.substring(7, d));
            } catch (NumberFormatException e) {
                return false;
            }
            declared = rest.substring(0, d);
            rest = rest.substring(d + 1);
        }
        int sep = rest.indexOf('$');
        if (sep < 0) return false;
        String salt = rest.substring(0, sep);
        String expect = hash(password, salt, rounds);
        if (declared != null) {
            // hash() 自己会补上 rounds= 前缀，rounds 值一致时格式才对得上
            expect = "$6$" + declared + "$" + salt + "$" + expect.substring(expect.lastIndexOf('$') + 1);
        }
        return constantTimeEquals(expect, encoded);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) diff |= a.charAt(i) ^ b.charAt(i);
        return diff == 0;
    }
}
