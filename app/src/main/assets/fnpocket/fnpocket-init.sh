#!/bin/bash
# FnPocket 容器内主服务守护脚本：无 systemd，按依赖顺序拉起飞牛整套服务并保活。
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export HOME=/root
export TMPDIR=/tmp
export LD_PRELOAD=/usr/lib/libfnpocket-compat.so
L=/var/log/fnpocket

# 清理上次运行遗留的运行时目录；保留 postgresql（数据库 socket 目录属主 105:116）
find /run -mindepth 1 -maxdepth 1 ! -name postgresql -exec rm -rf {} + 2>/dev/null
mkdir -p $L /run/systemd/system /run/trim_app_cgi /run/mount /tmp/.X11-unix /run/dbus
chown messagebus:messagebus /run/dbus 2>/dev/null
: > $L/boot.log
log(){ echo "[$(date +%T)] $*" >> $L/boot.log; }
sup(){ name=$1; shift; log "sup $name"; ( while true; do "$@" >> $L/$name.log 2>&1; echo "[$(date +%T)] exited $?" >> $L/$name.log; sleep 3; done ) & }

# 等数据库就绪（由启动脚本以 postgres 身份单独拉起）
for i in $(seq 1 120); do [ -S /var/run/postgresql/.s.PGSQL.5432 ] && break; sleep 0.5; done
log "pg socket ready"

# 系统 D-Bus + systemd 小服务：初始化向导写设备名、系统时间读写都走这里
sup dbus /usr/bin/dbus-daemon --system --nofork
sleep 1
sup hostnamed /lib/systemd/systemd-hostnamed
sup timedated /lib/systemd/systemd-timedated

# 假 NetworkManager：PRoot 下真实 NM 的 netlink 走不通，用 D-Bus 服务顶替，供 network_service 读网卡/IP
sup fakenm python3 /usr/local/sbin/fake_nm.py

/usr/trim/bin/triminit > $L/triminit.log 2>&1 &
sup trim /usr/trim/bin/trim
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
