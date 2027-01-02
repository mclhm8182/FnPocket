#!/bin/bash
# FnPocket 容器内主服务守护脚本：无 systemd，按依赖顺序拉起飞牛整套服务并保活。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export HOME=/root
export TMPDIR=/tmp
L=/var/log/fnpocket

# 清理上次运行遗留的运行时目录；保留 postgresql（数据库 socket 目录属主 105:116）
find /run -mindepth 1 -maxdepth 1 ! -name postgresql -exec rm -rf {} + 2>/dev/null
mkdir -p $L /run/systemd/system /run/trim_app_cgi /run/mount /tmp/.X11-unix /run/dbus /run/fnpocket
chown messagebus:messagebus /run/dbus 2>/dev/null
: > $L/boot.log
: > $L/account.log
: > $L/trim.log
log(){ echo "[$(date +%T)] $*" >> $L/boot.log; }
sup(){ name=$1; shift; : > $L/$name.log; log "sup $name"; ( while true; do "$@" >> $L/$name.log 2>&1; echo "[$(date +%T)] exited $?" >> $L/$name.log; sleep 3; done ) & }

# 虚拟存储卷 /vol1（PRoot 里只是 rootfs 下的普通目录，不占真实块设备）：
# 1) 生成带 /vol1 挂载项的 mountinfo 副本；2) 建用户目录；3) 向 fnOS 库登记卷
mkdir -p /vol1/1000/.@#local/trash "/vol1/1000/手机存储"
# 手机存储是外部 bind 进来的手机真实目录，不能递归 chown，只处理卷内自有目录
chown 1000:1001 /vol1/1000 /vol1/1000/.@#local /vol1/1000/.@#local/trash 2>/dev/null
# 真机上 App 无 chown 权限，属主仍是 App uid；此时放开目录权限，保证 fnOS 的 uid 1000 可读写
if [ "$(stat -c %u /vol1/1000 2>/dev/null)" = "1000" ]; then chmod 700 /vol1/1000 2>/dev/null; else chmod 777 /vol1/1000 2>/dev/null; fi
cp /proc/self/mountinfo /run/fnpocket/mountinfo 2>/dev/null || : > /run/fnpocket/mountinfo
grep -q ' /vol1 ' /run/fnpocket/mountinfo || \
  echo "900 1 0:31 / /vol1 rw,relatime shared:1 - ext4 /dev/root rw" >> /run/fnpocket/mountinfo
export FNPOCKET_MOUNTINFO=/run/fnpocket/mountinfo
export FNOS_VOLUME_ALLOW_UNMOUNTED=1
# 预加载顺序很重要：perm_access 先接住 trimfs magic faccessat，volume_semantics 管回收站/ACL，
# libfnpocket-compat 最后兜底 PRoot 的 statx/access/mountinfo
export LD_PRELOAD="/usr/lib/perm_access.so:/usr/lib/volume_semantics.so:/usr/lib/libfnpocket-compat.so"
# 不再使用 /etc/ld.so.preload：全局注入会让容器内每个进程(bridge/nginx/curl)
# 都加载两个 shim，PRoot 下每次权限/文件调用都被 ptrace 拦截，整体接口从
# 秒级退化到 15 秒级。兼容层只通过上面的 LD_PRELOAD 给本脚本启动的服务注入。
rm -f /etc/ld.so.preload
log "compat runtime ready"

# PostgreSQL 的 su/psql 不需要 fnOS 兼容层；NDK 版 compat 库在非 root uid 下会干扰它，
# 因此单独清掉 LD_PRELOAD/LD_LIBRARY_PATH 再执行
pgsql(){ env -u LD_PRELOAD -u LD_LIBRARY_PATH su -s /bin/sh postgres -c "$1"; }

# 1) 等 PostgreSQL 就绪
PGOK=0
for i in $(seq 1 120); do
  if [ -S /var/run/postgresql/.s.PGSQL.5432 ] && pgsql "/usr/lib/postgresql/15/bin/pg_isready -q"; then PGOK=1; break; fi
  sleep 0.5
done
if [ "$PGOK" = 1 ]; then log "pg ready"; else log "postgres 未就绪：等待 60 秒超时（数据库没起来，登录会失败）"; fi

# 2) 系统 D-Bus + systemd 小服务：初始化向导写设备名、系统时间读写都走这里
sup dbus /usr/bin/dbus-daemon --system --nofork
sleep 1
sup hostnamed /lib/systemd/systemd-hostnamed
sup timedated /lib/systemd/systemd-timedated

# 3) triminit 负责建 trim 库（对应 systemd 的 trim_init.service，必须先完成）
trimdb_ready(){
  [ "$(pgsql "psql -XtA -d postgres -c \"SELECT 1 FROM pg_database WHERE datname='trim'\"" 2>/dev/null | tr -d '[:space:]')" = "1" ]
}
/usr/trim/bin/triminit > $L/triminit.log 2>&1 &
TRIMDB=0
for i in $(seq 1 40); do
  if trimdb_ready; then TRIMDB=1; break; fi
  sleep 1
done
# triminit 在容器里会卡在 chattr /fs、machineid 之类的系统调用上提前退出，建库不一定成功；
# 兜底直接建一个空的 trim 库，后面的 trim 主服务会用 CREATE TABLE IF NOT EXISTS 补齐所有表
if [ "$TRIMDB" != 1 ] && [ "$PGOK" = 1 ]; then
  log "triminit 未建出 trim 库，改由脚本直接创建"
  pgsql "psql -X -d postgres -c 'CREATE DATABASE trim'" >> $L/triminit.log 2>&1
  for i in $(seq 1 15); do
    if trimdb_ready; then TRIMDB=1; break; fi
    sleep 1
  done
fi
log "trim database: $TRIMDB"

# 4) 首个管理员账号（必须在 trim 主服务之前建好）：trim 的 user.hdl 启动时会把 /etc/passwd、
#    /etc/group 读进内存缓存（cache_passwd_group），登录时 getpwnam_q/getgrnam_q 只查这份缓存。
#    如果等 trim 起来后再写入账号，缓存里没有这个用户，密码再对也会被判“密码错误”。
#    官方镜像里没有任何普通用户，新库也没走过初始化向导，这里按向导的 add1000 流程补建 uid 1000 管理员。
AU="${FNPOCKET_USER:-admin}"
AP="${FNPOCKET_PASS:-}"
# 清理早期调试版遗留的对照账号（如果存在）
if grep -q '^fnpktest:' /etc/passwd 2>/dev/null; then
  python3 - >> $L/account.log 2>&1 <<'PYEOF'
for p in ('/etc/passwd', '/etc/shadow'):
    try:
        lines = open(p, encoding='utf-8').read().splitlines()
        out = [ln for ln in lines if not ln.startswith('fnpktest:')]
        if len(out) != len(lines):
            open(p, 'w', encoding='utf-8').write('\n'.join(out) + '\n')
    except OSError:
        pass
print('removed legacy debug account fnpktest')
PYEOF
fi
if [ -n "$AP" ]; then
  if ! grep -q "^$AU:" /etc/passwd 2>/dev/null; then
    /usr/trim/bin/useradd -m -u 1000 -g 1001 -s /bin/bash -c "Administrator" "$AU" >> $L/account.log 2>&1
    if ! grep -q "^$AU:" /etc/passwd 2>/dev/null; then
      log "useradd 未生效，手工写入 passwd"
      echo "$AU:x:1000:1001:Administrator:/home/$AU:/bin/bash" >> /etc/passwd
    fi
  fi
  # 关键：user.hdl 的 cache_passwd_group 只缓存主组 gid=1001（Users）的条目，
  # gid=1000（Administrators）的条目会被完全跳过，登录必然 E_USER_PASSWD_ERROR。
  # 兼容旧 rootfs：把已存在账号的主组纠正为 1001，密码字段恢复为 x（以 shadow 为准）。
  python3 - "$AU" >> $L/account.log 2>&1 <<'PYEOF'
import sys
u = sys.argv[1]
lines = open('/etc/passwd', encoding='utf-8').read().splitlines()
for i, ln in enumerate(lines):
    f = ln.split(':')
    if f and f[0] == u and len(f) >= 7:
        f[1], f[3] = 'x', '1001'
        lines[i] = ':'.join(f)
        open('/etc/passwd', 'w', encoding='utf-8').write('\n'.join(lines) + '\n')
        print('passwd primary group fixed to 1001 for', u)
        break
PYEOF
  mkdir -p "/home/$AU" 2>/dev/null
  chown 1000:1001 "/home/$AU" 2>/dev/null
  grep -q "^$AU:" /etc/shadow 2>/dev/null || echo "$AU:!:$(( $(date +%s) / 86400 )):0:99999:7:::" >> /etc/shadow
  HASH="$(grep "^$AU:" /etc/shadow 2>/dev/null | head -1 | cut -d: -f2)"
  # fnOS 的 trim/user.hdl 用自带 crypt() 校验 shadow；Debian 12 的 chpasswd 默认生成
  # yescrypt($y$j9T$)，部分静态链接的旧 crypt 实现不认这种格式，登录会报 E_USER_PASSWD_ERROR。
  # 统一用根文件系统 python3 生成可移植的 MD5($1$) 哈希（与 libcrypt.so.1 实测一致）：
  # - 密码未设置/锁定时直接写入；
  # - 已有哈希与 App 密码一致但不是 $1$ 时（如 yescrypt），原地转换成 $1$，不改动用户密码；
  # - 若用户已在 WebUI 改过密码（与 App 密码不一致），保持原样不覆盖。
  python3 - "$AU" "$AP" >> $L/account.log 2>&1 <<'PYEOF'
import crypt, sys
u, p = sys.argv[1], sys.argv[2]
lines = open('/etc/shadow', encoding='utf-8').read().splitlines()
idx = next((i for i, ln in enumerate(lines) if ln.startswith(u + ':')), None)
if idx is None:
    lines.append(u + ':!:0:0:99999:7:::')
    idx = len(lines) - 1
f = lines[idx].split(':')
while len(f) < 9:
    f.append('')
h = f[1]
locked = (h == '' or h.startswith('!') or h.startswith('*'))
if not locked:
    try:
        matched = crypt.crypt(p, h) == h
    except Exception:
        matched = False
else:
    matched = False
if locked or (matched and not h.startswith('$1$')):
    old = (h[:7] + '...') if h else '(empty)'
    f[1] = crypt.crypt(p, crypt.mksalt(crypt.METHOD_MD5))
    lines[idx] = ':'.join(f)
    open('/etc/shadow', 'w', encoding='utf-8').write('\n'.join(lines) + '\n')
    print('shadow hash set/converted to $1$ for', u, 'from', old)
elif matched:
    print('shadow hash already $1$ for', u)
else:
    print('shadow hash differs from FNPOCKET_PASS, keeping user-changed password for', u)
PYEOF
  HASH="$(grep "^$AU:" /etc/shadow 2>/dev/null | head -1 | cut -d: -f2)"
  # /etc/passwd 密码字段保持 x，由 user.hdl 的 fgetspent 从 /etc/shadow 合并哈希
  # 加入 Administrators 组：gpasswd 在 PRoot 里创建 /etc/group.lock 会报 ENOENT，
  # 所以直接改写已有的 /etc/group 与 /etc/gshadow（只截断重写，不在 /etc 下新建文件）
  python3 - "$AU" >> $L/account.log 2>&1 <<'PYEOF'
import sys
u = sys.argv[1]
def patch(path, fallback):
    try:
        lines = open(path, encoding='utf-8').read().splitlines()
    except OSError:
        lines = []
    found = False
    out = []
    for ln in lines:
        f = ln.split(':')
        if f and f[0] == 'Administrators':
            found = True
            while len(f) < 4:
                f.append('')
            members = [m for m in f[3].split(',') if m]
            if u not in members:
                members.append(u)
            f[3] = ','.join(members)
            ln = ':'.join(f)
        out.append(ln)
    if not found:
        out.append(fallback)
    open(path, 'w', encoding='utf-8').write('\n'.join(out) + '\n')
patch('/etc/group', 'Administrators:x:1000:' + u)
patch('/etc/gshadow', 'Administrators:!::' + u)
print('Administrators group patched for', u)
PYEOF
  python3 - "$AU" "$AP" >> $L/account.log 2>&1 <<'PYEOF'
import crypt, sys
u, p = sys.argv[1], sys.argv[2]
try:
    h = [ln.split(':')[1] for ln in open('/etc/shadow', encoding='utf-8').read().splitlines() if ln.startswith(u + ':')][0]
    print('shadow verify:', 'ok' if crypt.crypt(p, h) == h else 'MISMATCH')
except Exception as e:
    print('shadow verify error:', e)
PYEOF
  log "admin linux account: $AU uid=1000 group=$(grep '^Administrators:' /etc/group | cut -d: -f4)"
  log "admin shadow algo: ${HASH:0:3} (len=${#HASH})"
  if [ -n "$HASH" ] && [ "${HASH#!}" = "$HASH" ]; then log "admin user: $AU (uid 1000) 已创建并设置密码"; else log "admin user: $AU 创建异常（shadow 未设置）"; fi
fi


# 5) trim 主服务必须先起：它加载 handlers 时才会 CREATE TABLE IF NOT EXISTS（mount / users /
#    longtoken / sysdata …）。若启动时 trim 库还不存在，handler 全部加载失败但进程不退出，
#    后面的服务就永远查不到表（表现为登录页能开、登录报密码错误）。
sup trim /usr/trim/bin/trim
TABLES=0
for i in $(seq 1 60); do
  if [ "$(pgsql "psql -XtA -d trim -c \"SELECT to_regclass('public.mount')\"" 2>/dev/null | tr -d '[:space:]')" = "mount" ]; then TABLES=1; break; fi
  sleep 1
done
log "trim tables: $TABLES"
# Android 的 /storage/emulated/0（映射到 /vol1/1000/手机存储）属组是 media_rw(1023, 2770)，
# 且其父目录 /storage 是 710 shell:9997。容器管理员 uid=1000 若没有这两个附属组，
# perm_access.so 的 faccessat-MAGIC 会返回 EACCES，表现为文件管理能列出手机存储，
# 却无法删除/移至回收站（file.rm errno 4352）。补进 NSS 组库使权限检查与实际存储访问一致。
python3 - "$AU" >> $L/account.log 2>&1 <<'PYEOF'
import sys
u = sys.argv[1]
for name, gid in (('media_rw', 1023), ('storage', 9997)):
    for path, fallback in (('/etc/group', '%s:x:%d:%s' % (name, gid, u)),
                           ('/etc/gshadow', '%s:!::%s' % (name, u))):
        lines = open(path, encoding='utf-8').read().splitlines() if __import__('os').path.isfile(path) else []
        found = False
        out = []
        for ln in lines:
            f = ln.split(':')
            if f and f[0] == name:
                found = True
                while len(f) < 4:
                    f.append('')
                members = [m for m in f[3].split(',') if m]
                if u not in members:
                    members.append(u)
                f[3] = ','.join(members)
                ln = ':'.join(f)
            out.append(ln)
        if not found:
            out.append(fallback)
        open(path, 'w', encoding='utf-8').write('\n'.join(out) + '\n')
print('Android storage groups patched for', u)
PYEOF
# 强制 touch /etc/shadow，让 trim 的 refresh_users_thread 通过 stat64 检测到 mtime 变化并重建用户缓存
touch /etc/shadow /etc/group 2>/dev/null && log "touched /etc/shadow /etc/group for cache refresh"

# 登记存储空间 1 到 fnOS 的 PostgreSQL（mount 表 + user_storage 授权）
cat > /tmp/fnpocket-vol.sql <<'SQL'
UPDATE public.mount SET uuid = '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0' WHERE id = 1;
INSERT INTO public.mount (id, uuid, comment)
SELECT 1, '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0', '存储空间1'
WHERE NOT EXISTS (SELECT 1 FROM public.mount WHERE id = 1 OR uuid = '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0');
UPDATE public.user_storage SET stor_uuid = '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0' WHERE uid = 1000;
INSERT INTO public.user_storage (uid, stor_uuid)
SELECT 1000, '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0'
WHERE NOT EXISTS (SELECT 1 FROM public.user_storage WHERE uid = 1000 AND stor_uuid = '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0');
SQL
chmod 644 /tmp/fnpocket-vol.sql
for i in $(seq 1 10); do
  pgsql "psql -X -d trim -f /tmp/fnpocket-vol.sql" >> $L/volume.log 2>&1 && break
  sleep 1
done
rm -f /tmp/fnpocket-vol.sql

# 6) 管理员在 fnOS 数据库里的记录（trim 的表建好后再补；Linux 侧账号已在 trim 启动前建好）
if [ -n "$AP" ]; then
  cat > /tmp/fnpocket-user.sql <<'SQL'
INSERT INTO public.groups (gid, comment) VALUES (1000, 'default administrator group') ON CONFLICT (gid) DO NOTHING;
INSERT INTO public.groups (gid, comment) VALUES (1001, 'default user group') ON CONFLICT (gid) DO NOTHING;
INSERT INTO public.users (uid, email, mobile, disablechangepasswd, permset) VALUES (1000, '', '', 0, 0) ON CONFLICT (uid) DO NOTHING;
SQL
  chmod 644 /tmp/fnpocket-user.sql
  for i in $(seq 1 10); do
    pgsql "psql -X -d trim -f /tmp/fnpocket-user.sql" >> $L/account.log 2>&1 && break
    sleep 1
  done
  rm -f /tmp/fnpocket-user.sql
fi

# 假 NetworkManager：PRoot 下真实 NM 的 netlink 走不通，用 D-Bus 服务顶替，供 network_service 读网卡/IP
sup fakenm python3 /usr/local/sbin/fake_nm.py

# 存储元数据桥：把 /vol1 目录卷以 fnOS 需要的 JSON-RPC 元数据暴露给前端（监听 5666，上游 nginx 5665）
export PYTHONPATH=/usr/local/lib/fnpocket
sup bridge python3 -m fnos_bridge.service --listen 0.0.0.0:5666 --upstream-host 127.0.0.1 --upstream-port 5665 --volumes-file /usr/local/lib/fnos-container/volumes.json --allow-non-loopback

sup rpc_broker /usr/trim/bin/rpc_broker
sleep 2
for s in sysinfo_service network_service resmon_service usersrv filestor_service imagesrv dsmgr share_service eventlogger_service sysdiag diskpowerd trim_app_center; do
  sup $s /usr/trim/bin/$s
done
sleep 3
for s in accountsrv security_service trim_license trim_sac trim_open_gateway trim_http_cgi uploadsrv backup_service trim_sharelink webdav; do
  sup $s /usr/trim/bin/$s
done
# 下载中心与 Docker 管理器的 CGI 由各自独立进程注册，缺了前端对应页面会一直空转
sup multiple_downloads /usr/trim/bin/multiple-downloads
sup dockermgr /usr/trim/bin/dockermgr
for s in dlcenter trim_file_monitor trashbind finder_service extdev_service smbftpd wsdd2 minidlnad upnp_service avahi_service; do
  sup $s /usr/trim/bin/$s
done
# PRoot 下内核 SO_PEERCRED 不是 uid 0，官方 trim_tfa 的 /var/run/tfa_uds.socket
# 启用了 only-allow-root，会拒绝来自 trim 主服务的 2FA 设置查询，导致登录报 4096。
# 这里用等价的本地 UDS 服务响应 /tfa/security/v1/* 查询（未配置双因素时返回未绑定/未强制）。
cat > /usr/local/sbin/fnpocket-tfa-uds.py <<'TFAPYEOF'
import socket, os, struct, json
P = '/run/tfa_uds.socket'
try: os.unlink(P)
except OSError: pass
s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
s.bind(P)
os.chmod(P, 0o666)
s.listen(16)
while True:
    try: c, _ = s.accept()
    except OSError: continue
    try:
        c.settimeout(8)
        hdr = b''
        while len(hdr) < 4:
            d = c.recv(4 - len(hdr))
            if not d: raise EOFError('no header')
            hdr += d
        n, = struct.unpack('<I', hdr)
        want = n - 4
        body = b''
        while 0 < want < 100000 and len(body) < want:
            d = c.recv(want - len(body))
            if not d: break
            body += d
        resp = json.dumps({'err': 0, 'data': {'isTwofaEnforced': False,
            'isBindTwofaSecret': False, 'isBindSecureEmail': False},
            'result': 'succ'}, separators=(',', ':')).encode()
        c.sendall(struct.pack('<I', len(resp)) + resp)
    except Exception:
        pass
    finally:
        try: c.close()
        except OSError: pass
TFAPYEOF
sup trim_tfa python3 -u /usr/local/sbin/fnpocket-tfa-uds.py
sup trim_connect /usr/bin/env -C /usr/trim/bin/trim-connect PROFILES_ACTIVE=prod /usr/trim/bin/trim-connect/trim-connect
sup accesscode python3 /usr/trim/bin/fnpocket-access-code.py
sleep 2
sup nginx /usr/trim/nginx/sbin/nginx -c /usr/trim/nginx/conf/nginx.conf -g "daemon off;"
sup startup /bin/bash -c "/usr/trim/bin/system_startup.sh; sleep 999999"
log "boot done"
# 侧载应用服务守护：扫描 /vol1/@appshare/*/fnpocket-run.sh 并按需拉起。
# run.sh 以 exec 前台运行主程序，因此用 pid 文件判断是否存活，避免每轮重复拉起。
( while true; do
    for r in /vol1/@appshare/*/fnpocket-run.sh; do
      [ -x "$r" ] || continue
      name=$(basename "$(dirname "$r")")
      pidf="/run/fnpocket/app-$name.pid"
      if [ -r "$pidf" ] && kill -0 "$(cat "$pidf")" 2>/dev/null; then
        continue
      fi
      # 应用自身崩溃时不要每 7 秒重启一次：那会持续吃掉 CPU/IO，
      # 拖慢容器启动、WS 应答与桌面图标加载。每个应用最多每 300 秒重试。
      stamp="/run/fnpocket/app-$name.last"
      now=$(date +%s)
      last=$(cat "$stamp" 2>/dev/null || echo 0)
      if [ $((now - last)) -lt 300 ]; then continue; fi
      echo "$now" > "$stamp"
      nohup "$r" >> "$L/app-$name.log" 2>&1 &
      echo $! > "$pidf"
      log "sideload app $name started pid=$(cat "$pidf")"
    done
    sleep 5
  done ) &

while true; do sleep 60; done
