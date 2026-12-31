package com.fnpocket.installer;

import org.junit.Test;

import static org.junit.Assert.*;

/** SHA-512 crypt 与系统 crypt(3) 的固定向量对拍（向量由 glibc crypt 生成） */
public class CryptSha512Test {

    @Test
    public void matchesReferenceVectors() {
        String[][] cases = {
                {"Test12345", "abcdefghijklmnop",
                        "$6$abcdefghijklmnop$/VN/bTqSoA4x5t03lqfJ3iuYWQnrkc2x2krAOnlMRyqRMFP3p3rmFGv6HPxw1prmMDyhHun1MbfX6LZOXnz16/"},
                {"a", "short",
                        "$6$short$H.b6NeQvCMQ5GOPvzn5zXXcNUM2w0yE5a8Oal0EJetFKvqFQ6m2H7Mqzyppvg98IIRXVxUXmgh7oCMe8z/7hP0"},
                {"Xy7KpQ2mNv4RtW9z", "Zz9Kk2Ll",
                        "$6$Zz9Kk2Ll$Gvp10ZTdkTpiE/46bKYfXpzkeMfMCW/uulz7E9LM18ZI7beZ44HRdFeV2IeMzoIekiOFouJv2zJytvaf/25L7/"},
                {"", "emptypass",
                        "$6$emptypass$DXYxVq9JSp6Mz8bpkAaUo/UZNiHtY0ggnxxAlkd23qzUQMb2NYhljk/MJ3CxLfeSyhIScVhh98c4IKXN0msYr."},
        };
        for (String[] c : cases) {
            assertEquals(c[2], CryptSha512.hash(c[0], c[1]));
            assertTrue(CryptSha512.verify(c[0], c[2]));
            assertFalse(CryptSha512.verify(c[0] + "x", c[2]));
        }
    }

    @Test
    public void handlesLongPasswordAndSaltTruncation() {
        // 密码超过 64 字节（B 需要循环使用）、盐超过 16 字符（截断）
        String pw = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdef";
        String h = CryptSha512.hash(pw, "1234567890abcdefXYZ");
        assertTrue(h.startsWith("$6$1234567890abcdef$"));
        assertTrue(CryptSha512.verify(pw, h));
        assertFalse(CryptSha512.verify(pw.substring(1), h));
    }

    @Test
    public void supportsExplicitRounds() {
        String h = CryptSha512.hash("Test12345", "abcdefgh", 10000);
        assertTrue(h.startsWith("$6$rounds=10000$abcdefgh$"));
        assertTrue(CryptSha512.verify("Test12345", h));
        // 不接受非 $6$ 哈希
        assertFalse(CryptSha512.verify("Test12345", "$y$j9T$abc$def"));
        assertFalse(CryptSha512.verify("Test12345", "!"));
    }
}
