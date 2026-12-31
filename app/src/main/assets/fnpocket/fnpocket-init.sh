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
log(){ echo "[$(date +%T)] $*" >> $L/boot.log; }
sup(){ name=$1; shift; log "sup $name"; ( while true; do "$@" >> $L/$name.log 2>&1; echo "[$(date +%T)] exited $?" >> $L/$name.log; sleep 3; done ) & }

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

# 1) 等 PostgreSQL 就绪
PGOK=0
for i in $(seq 1 120); do
  if [ -S /var/run/postgresql/.s.PGSQL.5432 ] && su -s /bin/sh postgres -c "/usr/lib/postgresql/15/bin/pg_isready -q"; then PGOK=1; break; fi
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
  [ "$(su -s /bin/sh postgres -c "psql -XtA -d postgres -c \"SELECT 1 FROM pg_database WHERE datname='trim'\"" 2>/dev/null | tr -d '[:space:]')" = "1" ]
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
  su -s /bin/sh postgres -c "psql -X -d postgres -c 'CREATE DATABASE trim'" >> $L/triminit.log 2>&1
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
if [ -n "$AP" ]; then
  HASH="$(grep "^$AU:" /etc/shadow 2>/dev/null | head -1 | cut -d: -f2)"
  pre=0
  case "$HASH" in
    '$6$'*) pre=1 ;;
  esac
  if grep -q "^$AU:" /etc/passwd 2>/dev/null && [ "$pre" = 1 ]; then
    # v0.6.5 起账号由 App 在启动容器前用 Java 直接写入（AccountSetup + CryptSha512），
    # 不再依赖 PRoot 假 root 下跑 useradd/chpasswd；这里只核对并记录，改由 Java 侧负责。
    log "admin account: $AU 已由 App 预置（passwd 有账号、shadow 为 $6$ 哈希），跳过 useradd/chpasswd"
  else
    log "admin account: 未预置，走容器内 useradd/chpasswd 兜底"
    if ! grep -q "^$AU:" /etc/passwd 2>/dev/null; then
      /usr/trim/bin/useradd -m -u 1000 -g 1000 -s /bin/bash -c "Administrator" "$AU" >> $L/account.log 2>&1
      if ! grep -q "^$AU:" /etc/passwd 2>/dev/null; then
        log "useradd 未生效，手工写入 passwd"
        echo "$AU:x:1000:1000:Administrator:/home/$AU:/bin/bash" >> /etc/passwd
      fi
    fi
    mkdir -p "/home/$AU" 2>/dev/null
    chown 1000:1000 "/home/$AU" 2>/dev/null
    grep -q "^$AU:" /etc/shadow 2>/dev/null || echo "$AU:!:$(( $(date +%s) / 86400 )):0:99999:7:::" >> /etc/shadow
    HASH="$(grep "^$AU:" /etc/shadow 2>/dev/null | head -1 | cut -d: -f2)"
    setpw=0
    case "$HASH" in
      ""|\!*|\**) setpw=1 ;;
      *) setpw=0 ;;
    esac
    if [ "$setpw" = 1 ]; then
      echo "$AU:$AP" | /usr/sbin/chpasswd >> $L/account.log 2>&1
      HASH="$(grep "^$AU:" /etc/shadow 2>/dev/null | head -1 | cut -d: -f2)"
      still=0
      case "$HASH" in ""|\!*|\**) still=1 ;; esac
      if [ "$still" = 1 ]; then
        # 兜底：用 rootfs 自带 python3 生成密码哈希直接写 shadow
        python3 - "$AU" "$AP" >> $L/account.log 2>&1 <<'PYEOF'
import crypt, sys
u, p = sys.argv[1], sys.argv[2]
h = crypt.crypt(p, crypt.mksalt(crypt.METHOD_SHA512))
lines = open('/etc/shadow', encoding='utf-8').read().splitlines()
for i, ln in enumerate(lines):
    if ln.startswith(u + ':'):
        f = ln.split(':')
        f[1] = h
        lines[i] = ':'.join(f)
        break
open('/etc/shadow', 'w', encoding='utf-8').write('\n'.join(lines) + '\n')
print('shadow hash set via python3 for', u)
PYEOF
        HASH="$(grep "^$AU:" /etc/shadow 2>/dev/null | head -1 | cut -d: -f2)"
      fi
    fi
  fi
  mkdir -p "/home/$AU" 2>/dev/null
  chown 1000:1000 "/home/$AU" 2>/dev/null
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
  if [ -n "$HASH" ] && [ "${HASH#!}" = "$HASH" ]; then log "admin user: $AU (uid 1000) 已创建并设置密码"; else log "admin user: $AU 创建异常（shadow 未设置）"; fi
fi

# 5) trim 主服务必须先起：它加载 handlers 时才会 CREATE TABLE IF NOT EXISTS（mount / users /
#    longtoken / sysdata …）。若启动时 trim 库还不存在，handler 全部加载失败但进程不退出，
#    后面的服务就永远查不到表（表现为登录页能开、登录报密码错误）。
sup trim /usr/trim/bin/trim
TABLES=0
for i in $(seq 1 60); do
  if [ "$(su -s /bin/sh postgres -c "psql -XtA -d trim -c \"SELECT to_regclass('public.mount')\"" 2>/dev/null | tr -d '[:space:]')" = "mount" ]; then TABLES=1; break; fi
  sleep 1
done
log "trim tables: $TABLES"

# 登记存储空间 1 到 fnOS 的 PostgreSQL（mount 表 + user_storage 授权）
cat > /tmp/fnpocket-vol.sql <<'SQL'
INSERT INTO public.mount (id, uuid, comment)
SELECT 1, '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0', '存储空间1'
WHERE NOT EXISTS (SELECT 1 FROM public.mount WHERE id = 1 OR uuid = '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0');
INSERT INTO public.user_storage (uid, stor_uuid)
SELECT 1000, '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0'
WHERE NOT EXISTS (SELECT 1 FROM public.user_storage WHERE uid = 1000 AND stor_uuid = '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0');
SQL
chmod 644 /tmp/fnpocket-vol.sql
for i in $(seq 1 10); do
  su -s /bin/sh postgres -c "psql -X -d trim -f /tmp/fnpocket-vol.sql" >> $L/volume.log 2>&1 && break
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
    su -s /bin/sh postgres -c "psql -X -d trim -f /tmp/fnpocket-user.sql" >> $L/account.log 2>&1 && break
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
for s in accountsrv security_service trim_tfa trim_license trim_sac trim_open_gateway trim_http_cgi uploadsrv backup_service trim_sharelink webdav; do
  sup $s /usr/trim/bin/$s
done
sup trim_connect /usr/bin/env -C /usr/trim/bin/trim-connect PROFILES_ACTIVE=prod /usr/trim/bin/trim-connect/trim-connect
sup accesscode python3 /usr/trim/bin/fnpocket-access-code.py
sleep 2
sup nginx /usr/trim/nginx/sbin/nginx -c /usr/trim/nginx/conf/nginx.conf -g "daemon off;"
sup startup /bin/bash -c "/usr/trim/bin/system_startup.sh; sleep 999999"
log "boot done"
while true; do sleep 60; done
