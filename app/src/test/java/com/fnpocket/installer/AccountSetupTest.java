package com.fnpocket.installer;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

/**
 * App 直写账号文件的单元测试：不起容器、不跑 root，纯文件读写 + 哈希校验。
 */
public class AccountSetupTest {

    private static final String PASSWD0 =
            "root:x:0:0:root:/root:/bin/bash\n"
                    + "sshd:x:105:65534::/run/sshd:/usr/sbin/nologin\n"
                    + "postgres:x:105:116:PostgreSQL administrator,,,:/var/lib/postgresql:/bin/bash\n";
    private static final String SHADOW0 =
            "root:*:19000:0:99999:7:::\n"
                    + "sshd:*:19000:0:99999:7:::\n"
                    + "postgres:*:19000:0:99999:7:::\n";
    private static final String GROUP0 =
            "root:x:0:\n"
                    + "shadow:x:42:\n"
                    + "Users:x:1001:\n"
                    + "Administrators:x:1000:\n";
    private static final String GSHADOW0 =
            "root:*::\n"
                    + "shadow:*::\n"
                    + "Users:*::\n"
                    + "Administrators:!::\n";

    private static File makeEtc() throws Exception {
        Path root = Files.createTempDirectory("fnroot");
        File etc = new File(root.toFile(), "etc");
        assertTrue(etc.mkdirs());
        Files.write(new File(etc, "passwd").toPath(), PASSWD0.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(etc, "shadow").toPath(), SHADOW0.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(etc, "group").toPath(), GROUP0.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(etc, "gshadow").toPath(), GSHADOW0.getBytes(StandardCharsets.UTF_8));
        return etc;
    }

    private static String read(File etc, String name) throws Exception {
        return new String(Files.readAllBytes(new File(etc, name).toPath()), StandardCharsets.UTF_8);
    }

    private static String shadowHash(File etc) throws Exception {
        for (String ln : read(etc, "shadow").split("\n")) {
            if (ln.startsWith("admin:")) return ln.split(":")[1];
        }
        return null;
    }

    @Test
    public void createsAdminFromScratchAndHashVerifies() throws Exception {
        File etc = makeEtc();
        AccountSetup.Result r = AccountSetup.apply(etc, "admin", "Test12345", 1700000000000L);
        assertTrue("首次应写入文件", r.changed);
        assertTrue(r.text(), r.text().contains("passwd 新增 admin uid=1000"));
        assertTrue(r.text(), r.text().contains("自检=ok"));
        assertTrue(r.text(), r.text().contains("Administrators"));

        assertTrue(read(etc, "passwd").contains(
                "admin:x:1000:1000:Administrator:/home/admin:/bin/bash"));
        String h = shadowHash(etc);
        assertNotNull(h);
        assertTrue(h.startsWith("$6$"));
        assertTrue("哈希必须能被 crypt 校验通过", CryptSha512.verify("Test12345", h));
        assertFalse(CryptSha512.verify("Test12346", h));
        // 其余用户不受影响
        assertTrue(read(etc, "passwd").contains("root:x:0:0:root:/root:/bin/bash"));
        assertTrue(read(etc, "shadow").contains("root:*:19000:0:99999:7:::"));
        // 组与 gshadow 成员
        assertTrue(read(etc, "group").contains("Administrators:x:1000:admin"));
        assertTrue(read(etc, "gshadow").contains("Administrators:!::admin"));
        // 家目录
        assertTrue(new File(etc.getParentFile(), "home/admin").isDirectory());
    }

    @Test
    public void secondRunIsNoopWhenPasswordMatches() throws Exception {
        File etc = makeEtc();
        assertTrue(AccountSetup.apply(etc, "admin", "Test12345", 1700000000000L).changed);
        String h1 = shadowHash(etc);
        String passwd1 = read(etc, "passwd");

        AccountSetup.Result r = AccountSetup.apply(etc, "admin", "Test12345", 1700000005000L);
        assertFalse("账号与密码都没变时不应重写任何文件", r.changed);
        assertTrue(r.text(), r.text().contains("shadow 保持不变"));
        assertEquals("盐和哈希不应被重新生成", h1, shadowHash(etc));
        assertEquals(passwd1, read(etc, "passwd"));

        AccountSetup.Result r2 = AccountSetup.apply(etc, "admin", "Test12345", 1700000009000L);
        assertFalse(r2.changed);
    }

    @Test
    public void rewritesHashWhenPasswordChanges() throws Exception {
        File etc = makeEtc();
        AccountSetup.apply(etc, "admin", "Test12345", 1700000000000L);
        String h1 = shadowHash(etc);

        AccountSetup.Result r = AccountSetup.apply(etc, "admin", "AnotherPass9", 1700000005000L);
        assertTrue("密码变了就必须换成新哈希", r.changed);
        assertTrue(r.text(), r.text().contains("改写"));
        String h2 = shadowHash(etc);
        assertNotEquals(h1, h2);
        assertTrue(CryptSha512.verify("AnotherPass9", h2));
        assertFalse(CryptSha512.verify("Test12345", h2));
        // 只应有一条 admin 行
        int count = 0;
        for (String ln : read(etc, "shadow").split("\n")) if (ln.startsWith("admin:")) count++;
        assertEquals(1, count);
    }

    @Test
    public void warnsWhenUidIsAlreadyUsedByAnotherUser() throws Exception {
        File etc = makeEtc();
        Files.write(new File(etc, "passwd").toPath(),
                (PASSWD0 + "alice:x:1000:1000::/home/alice:/bin/bash\n").getBytes(StandardCharsets.UTF_8));
        AccountSetup.Result r = AccountSetup.apply(etc, "admin", "Test12345", 1700000000000L);
        assertTrue(r.text(), r.text().contains("uid 1000 已被 alice 占用"));
        assertTrue(read(etc, "passwd").contains("admin:x:1000:1000:Administrator:/home/admin:/bin/bash"));
    }

    @Test
    public void addsGroupWhenAdministratorsLineIsMissing() throws Exception {
        File etc = makeEtc();
        Files.write(new File(etc, "group").toPath(),
                "root:x:0:\nUsers:x:1001:\n".getBytes(StandardCharsets.UTF_8));
        String gs = "root:*::\nUsers:*::\n";
        Files.write(new File(etc, "gshadow").toPath(), gs.getBytes(StandardCharsets.UTF_8));
        AccountSetup.Result r = AccountSetup.apply(etc, "admin", "Test12345", 1700000000000L);
        assertTrue(r.text(), r.text().contains("group 新增 Administrators(gid 1000) 成员 admin"));
        assertTrue(read(etc, "group").contains("Administrators:x:1000:admin"));
        assertTrue(read(etc, "gshadow").contains("Administrators:!::admin"));
    }
}
