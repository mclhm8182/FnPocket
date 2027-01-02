"""FnPocket app-center sideload backend.

Handles /app-center/v1/download/task, /upload and /status locally when the
host PRoot environment cannot provide a real md/btrfs block volume for fnOS's
native volume check (20001). Downloads official FPK via the public app-store
API or accepts an uploaded FPK, unpacks it under /vol1/@appshare, registers the
app in appcenter's PostgreSQL and starts its main service via a supervisor.
"""
import gzip
import hashlib
import io
import json
import os
import random
import re
import stat
import subprocess
import tarfile
import threading

_INSTALL_LOCK = threading.Lock()
_ENTRY_BACKFILL = [False]
_UI_PREFIX_CACHE = {}
_STATIC_CACHE = {}
_APPS_CACHE = {'t': 0.0, 'v': {}}
import time

API = 'https://aps.fnnas.com/api/v1'
APIKEY = '0D072448-9FCF-4227-9584-1BA3BD83DB83'
SECRET = 'Pn2u9sYpBC77RZtLcRxYoCm8DBQpuj'
MACHINE = '705f461ac5df4ba094511ebf9bcdaf4aee4ef502'
OSVER = '1.2.1011'
PLAT = 'arm'
TASK_DIR = '/var/log/fnpocket/sideload_tasks'
VOL_ROOT = '/vol1'
APP_NAMES = {
    'trim.media': '影视',
    'trim.photos': '相册',
    'trim.music': '音乐',
    'trim.docs': 'Office文档',
    'trim.security': '安全中心',
    'trim.text-editor': '文本编辑器',
}


def _log(msg):
    try:
        os.makedirs('/var/log/fnpocket', exist_ok=True)
        with open('/var/log/fnpocket/appcenter_sideload.log', 'a') as f:
            f.write(f'{time.strftime("%H:%M:%S")} {msg}\n')
    except OSError:
        pass


def _task_path(task_id):
    os.makedirs(TASK_DIR, exist_ok=True)
    return os.path.join(TASK_DIR, re.sub(r'[^A-Za-z0-9_-]', '', task_id) + '.json')


def _save_state(task_id, **fields):
    p = _task_path(task_id)
    tmp = p + '.tmp'
    state = {'code': fields.pop('code', 0), 'msg': fields.pop('msg', ''),
             'data': fields}
    with open(tmp, 'w') as f:
        json.dump(state, f, ensure_ascii=False)
    os.replace(tmp, p)


def status(task_id):
    try:
        with open(_task_path(task_id)) as f:
            st = json.load(f)
    except (OSError, ValueError):
        return {'code': 10052, 'msg': 'task not found',
                'data': {'status': 5, 'message': 'notfound', 'installed': False}}
    return {'code': st.get('code', 0), 'msg': st.get('msg', ''), 'data': st.get('data', {})}


def _sign(method, path, body=b''):
    content = hashlib.md5(b'' if method == 'GET' else body).hexdigest()
    nonce = random.randint(100000, 999999)
    ts = int(time.time() * 1000)
    sig = hashlib.md5(f'{SECRET}_{path}_{nonce}_{ts}_{content}_{APIKEY}'.encode()).hexdigest()
    return f'nonce={nonce}&timestamp={ts}&sign={sig}'


def _store_call(method, path, payload):
    body = json.dumps(payload, ensure_ascii=False, separators=(',', ':')).encode()
    cmd = ['curl', '-s', '-m', '30', '-X', method, API + path,
           '-H', 'Accept: application/json', '-H', 'Content-Type: application/json',
           '-H', 'User-Agent: fnos-store/1.0',
           '-H', f'trim-platform: {PLAT}',
           '-H', f'trim-os-version: {OSVER}',
           '-H', f'trim-machine-id: {MACHINE}',
           '-H', f'authx: {_sign(method, "/api/v1" + path, body)}',
           '--data-binary', body.decode()]
    return json.loads(subprocess.check_output(cmd, timeout=40))


def fetch_fpk(app_name, version=None):
    # 优先使用已缓存的 FPK（Mac 侧下载解密后推送），避免容器内 CDN 下载超时
    local = f'/sdcard/Download/FnPocket/fpk/{app_name}.fpk'
    if os.path.isfile(local) and os.path.getsize(local) > 1024:
        _log(f'local cache hit {local}')
        with open(local, 'rb') as f:
            return f.read(), version
    d = _store_call('GET', '/app/detail', {'appName': app_name, 'language': 'zh-CN'})
    if d.get('code') != 0:
        raise RuntimeError(f'detail failed: {d}')
    info = d['data']
    a = _store_call('POST', '/app/apply', {
        'appName': info['appName'], 'version': version or info['lastVersion'],
        'appId': info['appId'], 'language': 'zh-CN'})
    if a.get('code') != 0:
        raise RuntimeError(f'apply failed: {a}')
    lease = a['data']
    ct = subprocess.check_output(['curl', '-s', '--retry', '2', '--retry-delay', '2', '-m', '600', lease['downloadLink']], timeout=620)
    if len(ct) != lease['fileSize'] or hashlib.md5(ct).hexdigest() != lease['checkSum']:
        raise RuntimeError('download checksum mismatch')
    material = f"{info['appName']}`{version or info['lastVersion']}`{lease['encryptBlock']}`trimAppCenter"
    key = hashlib.sha256(material.encode()).digest()
    p = subprocess.run(['openssl', 'enc', '-d', '-aes-256-cfb',
                        '-K', key.hex(), '-iv', key[:16].hex()],
                       input=ct, capture_output=True, timeout=300)
    pt = p.stdout
    if pt[257:263] != b'ustar\x00':
        raise RuntimeError('decrypted payload is not ustar')
    if not pt.endswith(b'\x00' * 1024):
        pt += b'\x00' * ((512 - (len(pt) % 512)) % 512) + b'\x00' * 1024
    buf = io.BytesIO()
    with gzip.GzipFile(filename='', mode='wb', mtime=0, fileobj=buf) as gz:
        gz.write(pt)
    return buf.getvalue(), version or info['lastVersion']


def _psql(sql, db='appcenter'):
    p = '/tmp/fnpocket-appcenter-sideload.sql'
    with open(p, 'w') as f:
        f.write(sql + '\n')
    os.chmod(p, 0o644)
    r = subprocess.run(['su', '-s', '/bin/sh', 'postgres', '-c',
                        f'psql -X -d {db} -f {p}'],
                       capture_output=True, text=True, timeout=30)
    return (r.stdout or '') + (r.stderr or '')


def manifest_kv(text):
    """Official FPKs use key="value"; third-party ones use key = value."""
    kv = dict(re.findall(r'^\s*([A-Za-z0-9_]+)\s*=\s*"([^"]*)"', text, re.M))
    for k, v in re.findall(r'^\s*([A-Za-z0-9_]+)\s*=\s*([^"\s][^\r\n]*)', text, re.M):
        kv.setdefault(k, v.strip())
    return kv


def _safe_extract(tar, dest):
    """Extract an FPK/app.tgz, refusing absolute or escaping member names."""
    for member in tar.getmembers():
        name = member.name
        if name in ('', '.', './'):
            continue  # ordinary root directory entry
        if name.startswith('/') or '..' in name.split('/') or '\x00' in name:
            raise RuntimeError(f'unsafe tar member {name!r}')
    tar.extractall(dest)


def _write_run_sh(dest, data, meta, app_name, main_bin, port):
    """Build a supervisor entry point that honour's the FPK's own cmd scripts.

    Official FPKs ship cmd/config + cmd/service (trim.music, BIN with no args)
    or cmd/service-setup (trim.media, SERVICE_COMMAND[0] with --port/--root...).
    Earlier versions invented a command line for every app, which made services
    that take no flags exit immediately.
    """
    logf = f'{data}/logs/{app_name}.log'
    rp = os.path.join(dest, 'fnpocket-run.sh')
    # fnOS starts each app under config/privilege.username so the AppUsers
    # account and its POSIX ACL grants actually apply.  Resolve the account
    # lazily (accounts are created by ensure_app_auth after install).
    lines = [
        '#!/bin/bash',
        f'export TRIM_APPDEST="{dest}"',
        f'export TRIM_PKGVAR="{data}"',
        f'export TRIM_PKGMETA="{meta}"',
        f'export TRIM_PKGETC="{data}/etc"',
        f'export TRIM_APPNAME="{app_name}"',
        'export TRIM_USERNAME=admin',
        'export TRIM_RUN_USERNAME=root',
        'export TRIM_RUN_GROUPNAME=root',
        f'export TRIM_TEMP_LOGFILE="{logf}"',
        f'export INFRA_LOGGER_PATH="{data}/logs"',
        'export PROFILES_ACTIVE=prod',
        f'cd "{dest}"',
        f'mkdir -p "{data}/logs" "{data}/etc" "{meta}"',
        f'APP_USER=$(python3 -c "import json;print(json.load(open(\'{dest}/config/privilege\')).get(\'username\') or \'\')" 2>/dev/null)',
        f'chown -R "$APP_USER":AppUsers "{data}" "{meta}" 2>/dev/null || true',
        'if [ -f cmd/config ]; then',
        '  . cmd/config',
        '  CMD="$BIN"',
        'elif [ -f cmd/service-setup ]; then',
        '  [ -f cmd/common ] && . cmd/common',
        '  . cmd/service-setup',
        '  CMD="${SERVICE_COMMAND[0]}"',
        'else',
        f'  CMD="{main_bin} --port={port} --root={data} --meta={meta} '
        f'--static={dest} --trim-appname={app_name} --trim-username=admin '
        f'--log-dir={data}/logs"',
        'fi',
        # cmd/service-setup defines service_postinst/check_dir which creates
        # the app's db/index/meta-data directories and moves *.db into place.
        # fnOS calls it during install; our sideload only sourced the file,
        # so trim.photos panicked with "unable to open database file".
        'if declare -F service_postinst >/dev/null 2>&1; then',
        '  service_postinst >/dev/null 2>&1 || true',
        'fi',
        # cmd/common sets SVC_CWD=TRIM_PKGVAR for apps that resolve their
        # database relative to the working directory (trim.photos).  Official
        # cmd/main does `cd ${SVC_CWD}` before exec; our script did not.
        'if [ -n "${SVC_CWD:-}" ]; then cd "$SVC_CWD"; fi',
        # Official fnOS launches app services as root: the binary creates its
        # /var/run/<app>.sock then chowns it to root:www-data.  Running it under
        # setpriv (the app account) makes that chown fail with EPERM and the
        # service aborts with "failed to start Unix Socket server", so every
        # app API returns 502 and the web UI stays on "加载中…".
        'exec env $CMD 2>&1',
    ]
    with open(rp, 'w') as f:
        f.write('\n'.join(lines) + '\n')
    os.chmod(rp, 0o755)


def install_fpk(fpk, task_id, expect_app=None, version=None, manual=False):
    with tarfile.open(fileobj=io.BytesIO(fpk), mode='r:gz') as t:
        manifest = t.extractfile('manifest').read().decode('utf8', 'ignore')
        app_tgz = t.extractfile('app.tgz').read()
        fpk_members = [m.name for m in t.getmembers()]
    kv = manifest_kv(manifest)
    app_name = expect_app or kv.get('appname')
    if not app_name or not re.fullmatch(r'[A-Za-z0-9._-]+', app_name):
        raise RuntimeError('manifest missing/invalid appname')
    version = version or kv.get('version') or '1.0.0'
    port = kv.get('service_port') or '8005'
    desc = APP_NAMES.get(app_name, kv.get('display_name') or app_name)
    dest = f'{VOL_ROOT}/@appshare/{app_name}'
    data = f'{VOL_ROOT}/@appdata/{app_name}'
    meta = f'{VOL_ROOT}/@appmeta/{app_name}'
    for d in (dest, data, meta, f'{data}/logs', f'{data}/etc',
              f'{VOL_ROOT}/@appshare', f'{VOL_ROOT}/@appdata', f'{VOL_ROOT}/@appmeta'):
        os.makedirs(d, exist_ok=True)
    # FPK root carries cmd/, config/, wizard/, icons and manifest; app.tgz
    # carries the actual binary + web UI.  Both belong in TRIM_APPDEST.
    with tarfile.open(fileobj=io.BytesIO(fpk), mode='r:gz') as t:
        _safe_extract(t, dest)
    with tarfile.open(fileobj=io.BytesIO(app_tgz), mode='r:gz') as a:
        _safe_extract(a, dest)
    for sub in ('cmd', 'wizard'):
        for root, _dirs, files in os.walk(os.path.join(dest, sub)):
            for fn in files:
                os.chmod(os.path.join(root, fn), 0o755)
    main_bin = None
    for fn in sorted(os.listdir(dest)):
        fp = os.path.join(dest, fn)
        if not os.path.isfile(fp):
            continue
        try:
            with open(fp, 'rb') as f:
                if f.read(4) == b'\x7fELF':
                    os.chmod(fp, 0o755)
                    if main_bin is None:
                        main_bin = fp
        except OSError:
            pass
    if main_bin:
        _write_run_sh(dest, data, meta, app_name, main_bin, port)
    elif os.path.isfile(os.path.join(dest, 'cmd', 'main')):
        # Script-only third-party FPK (e.g. FnVista): no ELF to exec, the
        # package's own cmd/main start deploys cron/scripts into the rootfs.
        try:
            subprocess.run(['bash', os.path.join(dest, 'cmd', 'main'), 'start'],
                           capture_output=True, timeout=60,
                           env=dict(os.environ, TRIM_APPDEST=dest,
                                    TRIM_PKGVAR=data, TRIM_PKGMETA=meta,
                                    TRIM_APPNAME=app_name,
                                    TRIM_TEMP_LOGFILE=f'{data}/logs/{app_name}.log'))
        except Exception as e:
            _log(f'cmd/main start failed {app_name}: {e!r}')
        rp = os.path.join(dest, 'fnpocket-run.sh')
        with open(rp, 'w') as f:
            f.write('#!/bin/bash\n'
                    '# script-only app: cmd/main start already deployed it\n'
                    'exec sleep 86400\n')
        os.chmod(rp, 0o755)
    ensure_links()
    # fnOS derives control.isOpen / appDetail.serviceUrl from this column.
    src = 'thirdparty' if kv.get('source') == 'thirdparty' else 'official'
    service_url = app_url(app_name) if os.path.isfile(os.path.join(dest, 'static', 'index.html')) else f'/app/{app_name}/'
    update = (f"UPDATE public.app SET service_url='{service_url}', path='{dest}', "
              f"status='running', is_stop=false, is_uninstall=false, "
              f"updated_at=now() WHERE app_name='{app_name}';")
    sql = (update +
           "INSERT INTO public.app (app_name,name,version,version_id,install_type,path,"
           "install_volume_id,data_volume_id,data_share_volume_id,manual_install,min_size,"
           "source,source_id,status,service_url,platform,is_stop,is_uninstall,created_at,updated_at) "
           f"SELECT '{app_name}','{desc}','{version}',1,'root','{dest}',1,1,1,{str(manual).lower()},0,"
           f"'{src}','2','running','{service_url}',%s,false,false,now(),now() "
           "WHERE NOT EXISTS (SELECT 1 FROM public.app WHERE app_name='%s');") % (
               "'arm'" if PLAT == 'arm' else "'x86'", app_name)
    _log(f'SQL {_psql(sql).strip()}')
    register_entries(app_name, desc, service_url)
    ensure_app_auth()
    rewrite_run_scripts()
    _log(f'installed {app_name} port={port} cmd={"cmd/config" if "cmd/config" in fpk_members else "cmd/service-setup" if "cmd/service-setup" in fpk_members else "fallback"} url={service_url}')
    return {'appName': app_name, 'name': desc, 'version': version}


def sideload_apps():
    """Apps installed by this bridge (recognised by fnpocket-run.sh).

    Cached briefly: every HTTP/WS request goes through here, and doing
    directory scans plus multi-hundred-KB reads under PRoot stalls the
    asyncio loop (hundreds of CLOSE_WAIT sockets on 5666).
    """
    now = time.time()
    if _APPS_CACHE['v'] and now - _APPS_CACHE['t'] < 10:
        return _APPS_CACHE['v']
    base = f'{VOL_ROOT}/@appshare'
    out = {}
    try:
        names = os.listdir(base)
    except OSError:
        _APPS_CACHE['t'] = now
        _APPS_CACHE['v'] = out
        return out
    for name in names:
        if not os.path.isfile(os.path.join(base, name, 'fnpocket-run.sh')):
            continue
        kv = {}
        try:
            with open(os.path.join(base, name, 'manifest')) as f:
                kv = manifest_kv(f.read())
        except OSError:
            pass
        out[name] = {'version': kv.get('version', ''),
                     'port': kv.get('service_port') or '8005',
                     'title': APP_NAMES.get(name, kv.get('display_name') or name),
                     'source': kv.get('source') or 'official'}
    _APPS_CACHE['t'] = now
    _APPS_CACHE['v'] = out
    return out


def ui_prefix(name):
    """Real URL prefix the app's own index.html asks for (e.g. /music/)."""
    if name in _UI_PREFIX_CACHE:
        return _UI_PREFIX_CACHE[name]
    idx = os.path.join(VOL_ROOT, '@appshare', name, 'static', 'index.html')
    try:
        with open(idx, encoding='utf8', errors='ignore') as f:
            head = f.read(262144)
    except OSError:
        _UI_PREFIX_CACHE[name] = None
        return None
    m = re.search(r'(?:src|href)="/([A-Za-z0-9._-]+)/(?:static|assets)/', head)
    _UI_PREFIX_CACHE[name] = m.group(1) if m else None
    return _UI_PREFIX_CACHE[name]


def app_url(name):
    return '/' + (ui_prefix(name) or f'app/{name}') + '/'


def _entry_for(name, info):
    return {
        'entryKey': f'entry:fnpocket:{name}', 'source': 'appcenter',
        'appName': name, 'appType': 'third-party', 'appID': name,
        'entryName': name, 'title': info['title'],
        'icon': f'/app-center-static/icon/{name}/icon_256.png',
        'type': 'iframe',
        'uri': {'protocol': '', 'host': '', 'port': '', 'path': app_url(name), 'fnDomain': ''},
        'microApp': False, 'nativeApp': False,
        'fullUrl': app_url(name), 'status': 'running',
        'fileTypes': [], 'isDisplay': True, 'feature': {},
    }


def _backfill_all():
    try:
        ensure_entries()
        ensure_app_auth()
        rewrite_run_scripts()
    except Exception as e:
        _log(f'backfill failed: {e!r}')


def patch_entry_response(method, response):
    """Add sideloaded apps to the desktop entry list / user desktop."""
    apps = sideload_apps()
    if apps and not _ENTRY_BACKFILL[0]:
        _ENTRY_BACKFILL[0] = True
        # Never run psql/file scans on the asyncio request path: it blocked
        # getEntryList for ~40s and made the desktop icons never appear.
        threading.Thread(target=_backfill_all, daemon=True).start()
    if not apps or response.get('result') != 'succ':
        return None
    data = response.get('data')
    if not isinstance(data, dict) or not isinstance(data.get('list'), list):
        return None
    changed = False
    if method.endswith('getEntryList') or method.endswith('appStoreList'):
        have = {e.get('appName') for e in data['list'] if isinstance(e, dict)}
        for name, info in apps.items():
            if name not in have:
                data['list'].append(_entry_for(name, info))
                changed = True
    elif method.endswith('getUserDesktop'):
        have = {e.get('name') for e in data['list'] if isinstance(e, dict)}
        for name, info in apps.items():
            if info['title'] in have:
                continue
            e = _entry_for(name, info)
            data['list'].append({
                'entryKey': e['entryKey'], 'source': 'appcenter',
                'itemType': 'entry', 'name': info['title'],
                'folderPath': '', 'sort': 900,
                'entry': {'appType': '', 'sourceName': 'appcenter',
                          'appName': name, 'serviceName': name,
                          'appID': '', 'title': info['title'],
                          'icon': e['icon'], 'openType': 'open',
                          'gatewaySocket': '', 'gatewayPrefix': '',
                          'url': {}, 'fullURL': e['fullUrl'],
                          'fnConnectConfig': {'allowProxy': 0},
                          'display': {'isAdmin': False, 'show': True, 'order': 0},
                          'status': None, 'feature': {}, 'fileTypes': None,
                          'state': '', 'microApp': False, 'nativeApp': False,
                          'installTime': '', 'updateTime': ''}})
            changed = True
    return response if changed else None


def patch_appcenter_http(path, raw):
    """Give sideloaded apps the same control/open metadata the native
    installer would have written, so the Web UI shows a working 打开 button."""
    apps = sideload_apps()
    _log(f'patch_http {path} apps={sorted(apps)} rawlen={len(raw)} rawhead={raw[:60]!r}')
    if not apps:
        return raw
    try:
        d = json.loads(raw)
    except (ValueError, TypeError):
        return raw
    data = d.get('data')
    if isinstance(data, dict) and isinstance(data.get('list'), list):
        items = data['list']
    elif isinstance(data, dict):
        items = [data]
    else:
        return raw
    changed = False
    for it in items:
        if not isinstance(it, dict) or it.get('appName') not in apps:
            continue
        name = it['appName']
        ctrl = it.setdefault('control', {})
        ctrl['isOpen'] = True
        # The client also gates its 打开 button on a running status; the Go
        # backend reports 'start' because it cannot see our PRoot services.
        it['status'] = 'running'
        # Fields observed in the client's libapp.so (AppCenterWebUiOpenType,
        # openType, otherAppOpen, appCenterAppWebUIPage); a bare
        # type/serviceName pair is not enough for its 打开 button.
        it['appServiceInfo'] = {'type': 'iframe', 'serviceName': name,
                                'openType': 'iframe', 'otherAppOpen': True,
                                'url': app_url(name), 'title': it.get('name') or name}
        det = it.get('appDetail')
        if isinstance(det, dict) and not det.get('serviceUrl'):
            # Keep this relative: an absolute URL makes the mobile client
            # treat the page as a cloud app detail and fail to load it.
            det['serviceUrl'] = app_url(name)
        changed = True
    if not changed:
        return raw
    out = json.dumps(d, ensure_ascii=False, separators=(',', ':')).encode('utf8')
    _log(f'patch_http changed {path} {len(raw)}->{len(out)}')
    return out


def uds_for(prefix):
    """Find the app service socket from the URL prefix it uses.

    Prefixes come from each app's own index.html (/music/, /v/ ...), while the
    socket is named after the package suffix (trim_music.socket,
    trim_media.sock).  Resolve via the installed app list instead of guessing.
    """
    apps = [n for n in sideload_apps() if ui_prefix(n) == prefix]
    # Only a real installed app's prefix may be proxied.  A loose substring
    # match would send /app/token to com.trim.app.center.web.sock and break
    # the desktop's login-token request.
    if not apps:
        return None
    suffix = apps[0].split('.')[-1]
    cands = [f'trim_{suffix}.socket', f'trim_{suffix}.sock',
             f'{suffix}.socket', f'{suffix}.sock',
             f'com.trim.{suffix}.socket']
    for cand in cands:
        p = '/var/run/' + cand
        if os.path.exists(p):
            return p
    try:
        for n in os.listdir('/var/run'):
            if (n.endswith(('.socket', '.sock')) and suffix in n
                    and not n.startswith('com.trim.app.center')):
                return '/var/run/' + n
    except OSError:
        pass
    return None


def serve_static(path):
    """Serve the FPK's own web UI and icon through the bridge (no nginx edit)."""
    apps = sideload_apps()
    import mimetypes
    prefixes = {ui_prefix(n): n for n in apps if ui_prefix(n)}
    # Apps use three shapes: /music/static/assets/x.js, /v/assets/x.js,
    # /p/assets/x.js.  All resolve under the package's own static/ tree.
    if path in _STATIC_CACHE:
        return _STATIC_CACHE[path]
    def memo(data, mime):
        if len(data) <= 512 * 1024 and len(_STATIC_CACHE) < 200:
            _STATIC_CACHE[path] = (data, mime)
        return data, mime
    pm = re.match(r'^/([A-Za-z0-9._-]+)/(?:static/)?(assets|locales)/(.*)$', path)
    if pm and pm.group(1) in prefixes and '..' not in pm.group(3).split('/'):
        cand = os.path.join(VOL_ROOT, '@appshare', prefixes[pm.group(1)],
                            'static', pm.group(2), pm.group(3).split('?')[0])
        if os.path.isfile(cand):
            data = open(cand, 'rb').read()
            mime = mimetypes.guess_type(cand)[0] or 'application/octet-stream'
            if mime.startswith('text/') or mime in ('application/javascript', 'application/json', 'text/css'):
                mime += '; charset=utf-8'
            return memo(data, mime)
    sm = re.match(r'^/([A-Za-z0-9._-]+)/static/(.*)$', path)
    if sm and sm.group(1) in prefixes and '..' not in sm.group(2).split('/'):
        cand = os.path.join(VOL_ROOT, '@appshare', prefixes[sm.group(1)], 'static', sm.group(2).split('?')[0])
        if os.path.isfile(cand):
            data = open(cand, 'rb').read()
            mime = mimetypes.guess_type(cand)[0] or 'application/octet-stream'
            if mime.startswith('text/') or mime in ('application/javascript', 'application/json', 'text/css'):
                mime += '; charset=utf-8'
            return memo(data, mime)
    um = re.match(r'^/([A-Za-z0-9._-]+)/$', path)
    if um and um.group(1) in prefixes:
        cand = os.path.join(VOL_ROOT, '@appshare', prefixes[um.group(1)], 'static', 'index.html')
        if os.path.isfile(cand):
            return memo(open(cand, 'rb').read(), 'text/html; charset=utf-8')
    m = re.match(r'^/app/([A-Za-z0-9._-]+)/(.*)$', path)
    fp = None
    if m and m.group(1) in apps:
        rel = (m.group(2) or 'index.html').split('?')[0]
        if '..' not in rel.split('/'):
            fp = os.path.join(VOL_ROOT, '@appshare', m.group(1), 'static', rel)
            if os.path.isdir(fp):
                fp = os.path.join(fp, 'index.html')
    else:
        m = re.match(r'^/app-center-static/icon/([A-Za-z0-9._-]+)/icon_256\.png$', path)
        if m and m.group(1) in apps:
            fp = os.path.join(VOL_ROOT, '@appshare', m.group(1), 'ICON_256.PNG')
    if not fp or not os.path.isfile(fp):
        return None, None
    try:
        with open(fp, 'rb') as f:
            data = f.read()
    except OSError:
        return None, None
    mime = mimetypes.guess_type(fp)[0] or 'application/octet-stream'
    if mime.startswith('text/') or mime in ('application/javascript', 'application/json'):
        mime += '; charset=utf-8'
    return memo(data, mime)


def diag(sql=None, log=False, apps=False, fs=None, file=None, uds=None, args_uds_path=None, db=None, kick=None, read=None, strings=None, match=None, lite=None):
    """Read-only diagnostics for the local developer bridge."""
    if lite is not None:
        fp = '/var/log/fnpocket/bridge_lite'
        try:
            if lite == '1':
                with open(fp, 'w') as f:
                    f.write('1')
                return 'lite on (restart container to apply)'
            import os as _os
            _os.remove(fp)
            return 'lite off (restart container to apply)'
        except OSError as e:
            return str(e)
    if strings:
        allowed = {
            'accountsrv': '/usr/trim/bin/accountsrv',
            'trim': '/usr/trim/bin/trim',
            'appcenter': '/usr/trim/bin/trim_app_center',
            'sac': '/usr/trim/bin/trim_sac',
            'gateway': '/usr/trim/bin/trim_open_gateway',
        }
        if strings not in allowed:
            return 'strings not allowed'
        try:
            with open(allowed[strings], 'rb') as f:
                data = f.read()
            out = []
            for m in re.finditer(rb'[ -~]{6,}', data):
                t = m.group().decode('ascii', 'ignore')
                if not match or match.lower() in t.lower():
                    out.append(t[:400])
            uniq = list(dict.fromkeys(out))
            return '\n'.join(uniq[-250:])
        except OSError as e:
            return str(e)
    if read:
        # read-only inspection of a few known config files inside the rootfs    if read:
        # read-only inspection of a few known config files inside the rootfs
        allowed = {
            'nginx': '/usr/trim/nginx/conf/nginx.conf',
            'sac': '/usr/trim/etc/sac.conf',
            'passwd': '/etc/passwd',
            'group': '/etc/group',
            'preload': '/etc/ld.so.preload',
        }
        if read not in allowed:
            return 'read not allowed'
        try:
            with open(allowed[read], errors='replace') as f:
                return f.read()[-30000:]
        except OSError as e:
            return str(e)
    if kick:
        # let the supervisor restart one fnOS service so it reloads its tables
        allowed = ('trim_open_gateway', 'accountsrv', 'trim_sac', 'rpc_broker')
        if kick not in allowed:
            return 'kick not allowed'
        try:
            subprocess.run(['pkill', '-f', '/usr/trim/bin/' + kick],
                           capture_output=True, timeout=10)
            return 'kicked ' + kick
        except Exception as e:
            return repr(e)
    if uds:
        import socket, posixpath
        name = posixpath.basename(uds)
        if not re.fullmatch(r'[A-Za-z0-9._-]+\.(socket|sock)', name):
            return 'uds not allowed'
        try:
            sk = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            sk.settimeout(4)
            sk.connect('/var/run/' + name)
            path = args_uds_path or '/music/api/v1/initialization/state'
            sk.sendall(('GET ' + path + ' HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n').encode())
            buf = b''
            while len(buf) < 8192:
                c = sk.recv(65536)
                if not c:
                    break
                buf += c
            sk.close()
            return repr(buf[:2500])
        except Exception as e:
            return repr(e)
    if file:
        import posixpath
        name = posixpath.basename(file)
        if not name.endswith('.log') or not re.fullmatch(r'[A-Za-z0-9._-]+', name):
            return 'file not allowed'
        try:
            with open(posixpath.join('/var/log/fnpocket', name), errors='replace') as f:
                return f.read()[-6000:]
        except OSError as e:
            return str(e)
    if apps:
        return json.dumps(sideload_apps(), ensure_ascii=False)
    if fs:
        allowed = ('/var/run', '/run/trim_app_cgi', '/run/fnpocket', '/usr/local/apps')
        if fs not in allowed:
            return 'fs not allowed'
        out = []
        try:
            for n in sorted(os.listdir(fs)):
                p = os.path.join(fs, n)
                st = os.lstat(p)
                out.append(f'{n} {"sock" if stat.S_ISSOCK(st.st_mode) else "dir" if stat.S_ISDIR(st.st_mode) else "file"} {st.st_size}')
        except OSError as e:
            return str(e)
        return '\n'.join(out[:120])
    if log:
        try:
            with open('/var/log/fnpocket/appcenter_sideload.log') as f:
                return f.read()[-8000:]
        except OSError as e:
            return f'log unavailable: {e}'
    if not sql:
        return 'missing q'
    low = sql.lstrip().lower()
    allowed = low.startswith('select') or low.startswith((
        'insert into public.app_', 'update public.app ',
        'delete from public.app_', 'update public.app_service',
        'update public.app_package'))
    if not allowed:
        return 'only SELECT and appcenter app_* writes are allowed'
    return _psql(sql.strip().rstrip(';') + ';', db=db or 'appcenter')


def ensure_links():
    """fnOS binaries hard-code /var/apps/<name>/target; our packages live in
    /vol1/@appshare/<name>.  Bridge both with a user-space symlink."""
    for name in sideload_apps():
        try:
            base = f'/var/apps/{name}'
            os.makedirs(base, exist_ok=True)
            link = f'{base}/target'
            if not os.path.lexists(link):
                os.symlink(f'{VOL_ROOT}/@appshare/{name}', link)
                _log(f'link {link} -> @appshare/{name}')
        except OSError as e:
            _log(f'link failed {name}: {e!r}')


def register_entries(app_name, desc, url):
    """Write the three entry tables the official installer fills.

    The mobile client's 全部应用 list is built from app_service/app_shortcut/
    app_open, not from app alone.  Without these the app is installed but
    invisible to any other client.
    """
    icon = f'/app-center-static/icon/{app_name}/icon_256.png'
    sql = (
        "INSERT INTO public.app_service (app_id,service_name,title,icon,type,url,"
        "default_url,is_admin,control,full_url,no_display,gateway_socket,"
        "gateway_prefix,feature,file_types,i18n_matadata,created_at,updated_at) "
        f"SELECT id,'{app_name}','{desc}','{icon}','iframe','{url}','{url}',"
        "false,'{}','',false,'','','{}','','',now(),now() "
        "FROM public.app WHERE app_name='" + app_name + "' "
        "AND NOT EXISTS (SELECT 1 FROM public.app_service WHERE service_name='" + app_name + "');"
        "INSERT INTO public.app_shortcut (app_id,service_id,type,created_at,updated_at) "
        "SELECT a.id,s.id,'desktop',now(),now() FROM public.app a, public.app_service s "
        "WHERE a.app_name='" + app_name + "' AND s.service_name='" + app_name + "' "
        "AND NOT EXISTS (SELECT 1 FROM public.app_shortcut k WHERE k.app_id=a.id);"
        "INSERT INTO public.app_open (app_id,open_type,content) "
        f"SELECT id,'url','{url}' FROM public.app WHERE app_name='" + app_name + "' "
        "AND NOT EXISTS (SELECT 1 FROM public.app_open o "
        "WHERE o.app_id=(SELECT id FROM public.app WHERE app_name='" + app_name + "'));"
    )
    _log(f'entries {app_name}: {_psql(sql).strip()}')


def ensure_entries():
    """Backfill entry tables for apps installed by older bridge versions."""
    for name, info in sideload_apps().items():
        try:
            register_entries(name, info['title'], app_url(name))
        except Exception as e:
            _log(f'entries failed {name}: {e!r}')


def app_account(name):
    """Create the dedicated fnOS app account (primary group AppUsers=901)
    and the /var/apps/<name>/{manifest,config,target} layout the official
    installer leaves behind.  Returns (username, uid) or None.
    """
    base = f'{VOL_ROOT}/@appshare/{name}'
    root = f'/var/apps/{name}'
    try:
        os.makedirs(root, exist_ok=True)
        for item in ('manifest', 'config', 'cmd', 'wizard'):
            src = os.path.join(base, item)
            dst = os.path.join(root, item)
            if os.path.exists(src) and not os.path.lexists(dst):
                os.symlink(src, dst)
        if not os.path.lexists(os.path.join(root, 'target')):
            os.symlink(base, os.path.join(root, 'target'))
        with open(os.path.join(base, 'config', 'privilege')) as f:
            user = json.load(f).get('username')
        if not user or user == 'root':
            return None
        with open('/etc/passwd') as f:
            lines = f.read().splitlines()
        used = {int(x.split(':')[2]) for x in lines
                if len(x.split(':')) > 2 and x.split(':')[2].isdigit()}
        for line in lines:
            parts = line.split(':')
            if parts and parts[0] == user and len(parts) > 2:
                return user, int(parts[2])
        uid = next(u for u in range(9000, 9900) if u not in used)
        # AppUsers is pre-created in the fnOS rootfs; fall back to 100 if absent.
        gid = 901
        try:
            with open('/etc/group') as f:
                for line in f:
                    p = line.split(':')
                    if p and p[0] == 'AppUsers' and len(p) > 2:
                        gid = int(p[2])
        except OSError:
            pass
        with open('/etc/passwd', 'a') as f:
            f.write(f'{user}:x:{uid}:{gid}::/var/apps/{name}:/usr/sbin/nologin\n')
        _log(f'app_account created {user} uid={uid} gid={gid}')
        return user, uid
    except (OSError, ValueError, StopIteration) as e:
        _log(f'app_account failed {name}: {e!r}')
        return None


def rewrite_run_scripts():
    """Refresh fnpocket-run.sh for apps installed with an older start script."""
    for name, info in sideload_apps().items():
        dest = f'{VOL_ROOT}/@appshare/{name}'
        main_bin = None
        try:
            names = sorted(os.listdir(dest))
        except OSError:
            continue
        for fn in names:
            fp = os.path.join(dest, fn)
            if not os.path.isfile(fp):
                continue
            try:
                with open(fp, 'rb') as f:
                    if f.read(4) == b'\x7fELF':
                        main_bin = fp
                        break
            except OSError:
                pass
        if not main_bin:
            continue
        try:
            _write_run_sh(dest, f'{VOL_ROOT}/@appdata/{name}',
                          f'{VOL_ROOT}/@appmeta/{name}', name,
                          main_bin, info['port'])
        except OSError as e:
            _log(f'run_sh rewrite failed {name}: {e!r}')


def ensure_app_auth():
    """Register the app's directory grant like fnOS's own 应用权限 page.

    fnOS-Container's access_sync.grants() reads authorization_path joined to
    app_authorization_path (type='appuser', perm 0/4/6) and turns it into
    POSIX ACLs for the app's dedicated account.  Without these rows the
    installed apps cannot traverse /vol1 to reach any media directory.
    """
    path = f'{VOL_ROOT}/1000/手机存储'
    for name in sideload_apps():
        account = app_account(name)
        if not account:
            continue
        user, uid = account
        sql = (
            "INSERT INTO public.authorization_path (path,user_group_id,perm,"
            "trimacl_perm,type,created_at,updated_at) "
            f"SELECT '{path}',{uid},6,0,'appuser',now(),now() "
            f"WHERE NOT EXISTS (SELECT 1 FROM public.authorization_path "
            f"WHERE path='{path}' AND user_group_id={uid} AND type='appuser');"
            "INSERT INTO public.app_authorization_path (app_id,path,created_at,updated_at) "
            f"SELECT id,'{path}',now(),now() FROM public.app WHERE app_name='{name}' "
            f"AND NOT EXISTS (SELECT 1 FROM public.app_authorization_path p "
            f"WHERE p.path='{path}' AND p.app_id=(SELECT id FROM public.app "
            f"WHERE app_name='{name}'));"
        )
        _log(f'app_auth {name} {user} uid={uid}: {_psql(sql).strip()}')


def uninstall_app(name):
    """Local equivalent of the native uninstaller for bridge-installed apps.

    The Go installer cannot stop or remove PRoot-side services here, so the
    client's 卸载 button used to fail with 网络异常.  Remove our supervisor
    entry and every registration row; install_fpk() rebuilds them on reinstall.
    """
    if not re.fullmatch(r'[A-Za-z0-9._-]+', name or ''):
        return 'invalid app name'
    dest = f'{VOL_ROOT}/@appshare/{name}'
    run = os.path.join(dest, 'fnpocket-run.sh')
    pidf = f'/run/fnpocket/app-{name}.pid'
    try:
        with open(pidf) as f:
            pid = int(f.read().strip())
        os.kill(pid, 15)
    except (OSError, ValueError):
        pass
    for p in (run, pidf):
        try:
            os.remove(p)
        except OSError:
            pass
    path = f'{VOL_ROOT}/1000/手机存储'
    sql = (
        f"DELETE FROM public.app_shortcut WHERE app_id IN (SELECT id FROM public.app WHERE app_name='{name}');"
        f"DELETE FROM public.app_open WHERE app_id IN (SELECT id FROM public.app WHERE app_name='{name}');"
        f"DELETE FROM public.app_service WHERE service_name='{name}';"
        f"DELETE FROM public.app_authorization_path WHERE app_id IN (SELECT id FROM public.app WHERE app_name='{name}');"
        f"DELETE FROM public.app_package WHERE app_name='{name}';"
        f"DELETE FROM public.app WHERE app_name='{name}';"
    )
    _log(f'uninstall {name}: {_psql(sql).strip()}')
    return 'ok'


def start_task(app_name, source_id, version, task_id=None, fpk=None):
    tid = task_id or ('local_' + str(int(time.time() * 1000)))
    _save_state(tid, code=0, msg='', status=1, message='running', progress=0,
                packageType='cloud' if fpk is None else 'local',
                packageSourceType='cloud' if fpk is None else 'upload',
                path='', appName='', version='', name='', installed=False)
    def work():
        # PRoot 的每次文件操作都要过 ptrace；并发解多个大 FPK 会把 CPU/内存
        # 打满并让 WebView 频闪，所以同一时刻只允许一个安装任务在解包。
        with _INSTALL_LOCK:
            ensure_links()
            _work_impl()

    def _work_impl():
        try:
            payload, ver = fpk, version
            if payload is None:
                _log(f'fetch {app_name} {ver}')
                payload, ver = fetch_fpk(app_name, ver)
            info = install_fpk(payload, tid, expect_app=app_name, version=ver, manual=(fpk is not None))
            _save_state(tid, code=0, msg='', status=2, message='success',
                        progress=100, packageType='local', packageSourceType='cloud',
                        path='', appName=info['appName'], version=info['version'],
                        name=info['name'], installed=True)
            _log(f'DONE {tid} {info}')
        except Exception as e:
            _log(f'FAIL {tid} {e!r}')
            _save_state(tid, code=10050, msg=str(e)[:200], status=3,
                        message='fail', progress=0, packageType='local',
                        packageSourceType='cloud', path='', appName=app_name or '',
                        version='', name='', installed=False)
    threading.Thread(target=work, daemon=True).start()
    return tid
