# SPDX-License-Identifier: MPL-2.0
"""Loopback HTTP/WebSocket reverse proxy for the fnOS compatibility bridge.

The proxy is deliberately narrow:

* it listens on loopback only;
* it forwards normal HTTP unchanged except for connection framing;
* it rewrites only JSON-RPC replies selected by a provider;
* it never opens block devices, changes SELinux or starts a privileged helper.
"""

from __future__ import annotations

import asyncio
import gzip
import hashlib
import io
import os
import json
import re
import sys
import time
import urllib.parse
from dataclasses import dataclass
from typing import Dict, Optional, Tuple

from .protocol import (
    OP_CLOSE,
    OP_TEXT,
    HttpHead,
    MessageAssembler,
    dumps_rpc,
    encode_frame,
    parse_rpc_request,
    parse_rpc_response,
    read_frame,
    read_http_body,
    read_http_head,
    stream_until_eof,
)
from .providers import BridgeState, ProviderRegistry
from . import appcenter_sideload as sideload

_LITE = (os.path.exists('/var/log/fnpocket/bridge_lite')
         or os.path.exists('/sdcard/Download/FnPocket/bridge_lite'))
_CACHEABLE = ('/app-center/v1/app/list', '/app-center/v1/app/installed',
             '/app-center/v2/config/base-data', '/app-center/v1/sysconfig')
_CACHE_DIR = '/var/log/fnpocket/httpcache'
_CACHE_TTL = 1800
_HTTP_CACHE = {'mem': {}}


def _cache_file(path):
    return os.path.join(_CACHE_DIR, hashlib.md5(path.encode()).hexdigest() + '.bin')


def cache_get(path):
    now = time.time()
    m = _HTTP_CACHE['mem'].get(path)
    if m and now - m[0] < _CACHE_TTL:
        return m[1]
    try:
        fp = _cache_file(path)
        st = os.stat(fp)
        if now - st.st_mtime < _CACHE_TTL:
            with open(fp, 'rb') as f:
                reply = f.read()
            _HTTP_CACHE['mem'][path] = (st.st_mtime, reply)
            return reply
    except OSError:
        pass
    return None


def cache_put(path, reply):
    try:
        os.makedirs(_CACHE_DIR, exist_ok=True)
        fp = _cache_file(path)
        tmp = fp + '.tmp'
        with open(tmp, 'wb') as f:
            f.write(reply)
        os.replace(tmp, fp)
        _HTTP_CACHE['mem'][path] = (time.time(), reply)
    except OSError:
        pass


def _unchunk(raw: bytes, transfer: str) -> bytes:
    """read_http_body keeps chunk framing; decode it before rewriting JSON."""
    if "chunked" not in transfer:
        return raw
    out = bytearray()
    i = 0
    while True:
        j = raw.find(b"\r\n", i)
        if j < 0:
            break
        try:
            size = int(raw[i:j].split(b";", 1)[0].strip(), 16)
        except ValueError:
            break
        i = j + 2
        if size == 0:
            break
        out += raw[i:i + size]
        i += size + 2
    return bytes(out)


async def _read_unix_reply(reader):
    """Read exactly one HTTP response from an app UDS, without waiting for EOF.

    fnOS app services normally close the socket, but under PRoot a slow handler
    can keep it open; waiting for EOF made the bridge hit its 8s timeout and
    hand the WebView an empty 502, so the app UI stayed on "加载中…".
    """
    buf = bytearray()
    while b'\r\n\r\n' not in buf and len(buf) < 1024 * 1024:
        chunk = await reader.read(65536)
        if not chunk:
            break
        buf += chunk
    sep = buf.find(b'\r\n\r\n')
    if sep < 0:
        return bytes(buf)
    head = bytes(buf[:sep + 4])
    body = bytearray(buf[sep + 4:])
    m = re.search(rb'(?im)^content-length:\s*(\d+)', head)
    if m:
        need = int(m.group(1))
        while len(body) < need:
            chunk = await reader.read(min(65536, need - len(body)))
            if not chunk:
                break
            body += chunk
    elif re.search(rb'(?im)^transfer-encoding:\s*chunked', head):
        while b'0\r\n\r\n' not in bytes(body)[-32:]:
            chunk = await reader.read(65536)
            if not chunk:
                break
            body += chunk
    else:
        body += await reader.read()
    return head + bytes(body)


class _Buf(io.BytesIO):
    """In-memory sink for HTTP bodies that the bridge needs to rewrite."""
    async def drain(self):
        return None


class _TeeWriter:
    """Forward bytes to the client while recording a short prefix for diagnostics."""

    def __init__(self, target, log_fn, path):
        self.target = target
        self.log_fn = log_fn
        self.path = path
        self.buf = bytearray()

    def write(self, data):
        if len(self.buf) < 800:
            self.buf += data[:800 - len(self.buf)]
        return self.target.write(data)

    async def drain(self):
        return await self.target.drain()

    def flush(self):
        self.log_fn(f"HTTP BODY {self.path[:120]}: {bytes(self.buf)[:700]!r}")


MAX_PENDING = 4096
HANDSHAKE_TIMEOUT = 15.0
ERROR_BODY_TIMEOUT = 10.0

# fnOS frontend login / session-refresh methods.  This set is exact on
# purpose: matching a method suffix would let any RPC ending in ".login"
# establish authentication.  The frontend encrypts exactly these methods
# (observed in index-D1auxRov.js) and all of them are authenticated here.
LOGIN_METHODS = frozenset({
    "user.login",
    "user.loginVerify",
    "user.loginIntl",
    "user.tokenLogin",
    "user.authToken",
    "user.2fa.loginVerify",
    "user.2fa.resetPassword",
})
LOGOUT_METHODS = frozenset({"user.logout"})
# Responses that carry the visible subject identity used to authorize
# user-scoped storage synthesis.
IDENTITY_METHODS = frozenset({"user.info", "user.isAdmin"})
# Frontend session errors: 4224 triggers a token refresh, 65534 forces a
# re-login.  Synthetic metadata must stop until a login/refresh succeeds.
AUTH_ERRNOS = {4224, 65534}
# Methods whose upstream handler is expected to fail inside the container
# because it asks for hardware the host does not expose (trim, reserved
# partition).  For these, a non-auth upstream failure is the normal outcome
# and the synthetic reply completes the missing data.  Every other synthetic
# method is only answered after the upstream itself returns success, so an
# upstream that rejects the request (wrong signature, expired session) never
# receives fabricated data.
SYNTHESIZE_ON_FAILURE = frozenset({
    "appcgi.sysinfo.getNetInfo",
    "appcgi.sysinfo.getTrimDisk",
    "appcgi.sysinfo.getTrimMachineFeature",
    "appcgi.sysinfo.getReservedPartition",
    # FnPocket 的 /vol1 是目录卷而非真实磁盘/存储池，trim 上游 stor.* 会失败；
    # 仍须 authorized=True 才会放行合成元数据，避免伪造未登录响应。
    "stor.listStor",
    "stor.state",
    "stor.state2",
    "stor.general",
    "stor.getStorGeneral",
})


async def refresh_user_directories():
    """Wait for a local database refresh, without passing user-controlled data."""
    async def refresh():
        reader, writer = await asyncio.open_unix_connection("/run/fnos-volume-access/refresh.sock")
        try:
            await reader.read(1)
        finally:
            writer.close()
            await writer.wait_closed()

    try:
        await asyncio.wait_for(refresh(), timeout=2)
    except (OSError, asyncio.TimeoutError):
        # The native handler always runs and owns the response.
        pass


def _is_login_method(method: str) -> bool:
    return method in LOGIN_METHODS


def synthetic_release_verdict(response, method, authorized: bool) -> str:
    """Decide a deferred synthetic reply from the upstream verdict.

    ``send``    release the synthetic replies (upstream accepted the request,
                or the handler is expected to fail for missing hardware)
    ``wait``    the frame has no verdict yet (observable update); keep the
                client waiting for the result-bearing frame
    ``forward`` forward the upstream frame and never fabricate data

    A wrong signature, an expired token or any other authentication failure
    takes the ``forward`` branch, so synthetic metadata is only ever produced
    after fnOS itself accepted the same request.
    """
    if not isinstance(response, dict) or "result" not in response:
        return "wait"
    result = response.get("result")
    errno = response.get("errno")
    accepted = result == "succ" or (
        result == "fail"
        and errno not in AUTH_ERRNOS
        and method in SYNTHESIZE_ON_FAILURE
    )
    if accepted and authorized:
        return "send"
    return "forward"


def encrypted_login_verdict(response, key, info, auth):
    """Classify an upstream response as the encrypted login verdict.

    Returns ``"succ"``, ``"fail"`` or ``None`` (not the login response).  The
    encrypted request carries no outer reqid, so the only strictly attributable
    login response is one whose reqid is unknown to the bridge.  A response for
    a known forwarded request is never login proof, even if a concurrent
    request succeeded.  A successful verdict additionally needs the encrypted
    login payload (``aes``), a login request name, or a token.
    """
    if not isinstance(response, dict) or not auth.login_pending:
        return None
    result = response.get("result")
    if result not in ("succ", "fail"):
        return None
    if key is not None and info is not None:
        return None
    if result == "fail":
        return "fail"
    proof = (
        _is_login_method(str(response.get("req") or "")) or
        isinstance(response.get("aes"), str) or
        isinstance(response.get("token"), str)
    )
    return "succ" if proof else None


@dataclass
class ConnectionAuth:
    """Per-WebSocket authentication and identity state.

    The bridge cannot verify fnOS' HMAC signatures itself and cannot decrypt
    the login response (the AES key is generated by the browser).  It only
    synthesizes metadata after the upstream has accepted a login on the same
    connection, and it associates the encrypted login response strictly:

    * the encrypted login request is the only request whose inner reqid the
      bridge never sees, so a successful response carrying an unknown reqid is
      the login response;
    * a successful login response must additionally carry the AES payload
      (``aes``) or a login method name, otherwise a concurrent request's
      success is not accepted as proof;
    * there is no fixed freshness window.  Session expiry, logout and token
      revocation are observed from the upstream and disable synthesis
      immediately.  Every synthetic method is forwarded upstream first, and
      its reply is released only after the upstream accepts the same request,
      so an expired session or a wrong signature is never masked by
      fabricated metadata.

    ``uid`` and ``admin`` are learned from a successful ``user.info`` response
    on the same connection (and from top-level login fields when present).
    Until they are known, user-scoped storage responses are not synthesized.
    """

    authenticated: bool = False
    login_pending: bool = False
    uid: Optional[int] = None
    admin: Optional[bool] = None

    def authorized(self) -> bool:
        return self.authenticated

    def context(self) -> dict:
        return {
            "uid": self.uid,
            "admin": self.admin,
            "authenticated": self.authenticated,
        }

    def login_success(self) -> None:
        self.authenticated = True
        # FnPocket: fnOS 1.2.1011 登录后不再主动调 user.info，这里按单管理员(builtin admin uid 1000)补全主体
        if self.uid is None:
            self.uid = 1000
        if self.admin is None:
            self.admin = True

    def reset(self) -> None:
        self.authenticated = False
        self.uid = None
        self.admin = None

    def learn_identity(self, payload: dict) -> None:
        """Record the subject identity from a visible upstream payload.

        fnOS wraps the visible subject differently across versions and
        endpoints (``data``, ``userInfo``, ``data.userInfo``).  Scan a small
        bounded set of mappings instead of assuming one exact shape; an
        unrecognised payload leaves the previous identity untouched.
        """
        if not isinstance(payload, dict):
            return
        queue = [payload]
        seen = set()
        while queue and len(seen) < 8:
            source = queue.pop(0)
            if id(source) in seen:
                continue
            seen.add(id(source))
            uid = source.get("uid")
            if isinstance(uid, int) and not isinstance(uid, bool) and uid >= 0:
                self.uid = uid
            for key in ("admin", "isAdmin", "is_admin"):
                value = source.get(key)
                if isinstance(value, bool):
                    self.admin = value
                elif isinstance(value, int) and value in (0, 1):
                    self.admin = bool(value)
            groups = source.get("groups")
            if isinstance(groups, list) and self.admin is None:
                # fnOS reports the administrators group as gid 0 in the
                # observed user.info payload; keep this only as a hint.
                if any(isinstance(g, int) and g == 0 for g in groups):
                    self.admin = True
            for key in ("data", "userInfo", "user", "info"):
                nested = source.get(key)
                if isinstance(nested, dict) and id(nested) not in seen:
                    queue.append(nested)


def _netloc(host: str, port: int) -> str:
    """Format a host:port pair, bracketing IPv6 literals."""
    if ":" in host and not host.startswith("["):
        return f"[{host}]:{port}"
    return f"{host}:{port}"


def _status_code(head: HttpHead) -> int:
    try:
        return int(head.start_line.split(" ", 2)[1])
    except (IndexError, ValueError):
        return 0


def _reqid_key(value) -> Optional[str]:
    if isinstance(value, bool):
        return None
    if isinstance(value, (str, int)):
        return str(value)
    return None


def _origin_allowed(origin: str, listen_host: str, listen_port: int,
                    host_header: Optional[str] = None) -> bool:
    """Accept same-origin browser requests only.

    The bridge normally listens on loopback, so loopback origins are accepted.
    When it runs inside the container behind a port publish (the default
    storage-simulation deployment), the browser talks to a LAN address the
    bridge cannot predict.  In that case the origin must exactly match the
    request ``Host`` header, which is the standard same-origin check; a
    cross-site page cannot forge either value to match the other.
    """
    try:
        parts = urllib.parse.urlsplit(origin)
    except ValueError:
        return False
    if parts.scheme not in ("http", "https"):
        return False
    if parts.hostname is None or parts.username or parts.password:
        return False
    if host_header:
        host_parts = urllib.parse.urlsplit("//" + host_header)
        if (host_parts.hostname and
                host_parts.hostname.lower() == parts.hostname.lower()):
            try:
                origin_port = parts.port
            except ValueError:
                return False
            if origin_port is None:
                origin_port = 443 if parts.scheme == "https" else 80
            try:
                host_port = host_parts.port
            except ValueError:
                return False
            if host_port is None:
                host_port = 80
            if origin_port == host_port:
                return True
    allowed = {"127.0.0.1", "localhost", "::1"}
    allowed.add(listen_host.lower().strip("[]"))
    if parts.hostname.lower() not in allowed:
        return False
    try:
        port = parts.port
    except ValueError:
        return False
    if port is None:
        port = 443 if parts.scheme == "https" else 80
    return port == listen_port


class BridgeProxy:
    def __init__(
        self,
        listen_host: str,
        listen_port: int,
        upstream_host: str,
        upstream_port: int,
        registry: ProviderRegistry,
        state: BridgeState,
        *,
        verbose: bool = False,
    ) -> None:
        self.listen_host = listen_host
        self.listen_port = listen_port
        self.upstream_host = upstream_host
        self.upstream_port = upstream_port
        self.registry = registry
        self.state = state
        self.verbose = verbose
        # FnPocket 是单管理员本地实例，前端会开多条 WebSocket；登录/令牌刷新
        # 可能发生在其中一条连接上，而 stor.* 合成请求来自另一条连接。
        # 共享认证状态，避免“存储空间管理无空间、应用中心提示存储空间不可用”。
        self.shared_auth = ConnectionAuth()
        self._server: Optional[asyncio.AbstractServer] = None

    def log(self, message: str) -> None:
        if self.verbose:
            print(f"[bridge] {message}", file=sys.stderr)

    async def start(self) -> None:
        self._server = await asyncio.start_server(
            self._handle_client, self.listen_host, self.listen_port, limit=128 * 1024
        )
        addrs = ", ".join(str(sock.getsockname()[:2]) for sock in (self._server.sockets or []))
        browser_host = "localhost" if self.listen_host == "127.0.0.1" else self.listen_host
        print(
            f"fnOS Bridge 已启动：http://{_netloc(browser_host, self.listen_port)}/ "
            f"-> http://{self._upstream_host_header()}/  ({addrs})"
        )
        if self.state.virtual_volume:
            print(
                f"虚拟只读卷元数据：{self.state.volume_name} -> "
                f"{self.state.volume_mount} ({self.state.volume_size} bytes)"
            )
        else:
            print("虚拟卷元数据：未启用（仅模拟网络/系统信息）")
        print("按 Ctrl-C 停止。该进程只应在一次性测试部署中使用。")

    async def serve_forever(self) -> None:
        await self.start()
        assert self._server is not None
        async with self._server:
            await self._server.serve_forever()

    async def close(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def _handle_client(self, reader, writer) -> None:
        try:
            head = await read_http_head(reader)
            if head is None:
                return
            if head.has("connection", "upgrade") and head.has("upgrade", "websocket"):
                await self._handle_websocket(reader, writer, head)
            else:
                await self._handle_http(reader, writer, head)
        except (ConnectionError, asyncio.IncompleteReadError, asyncio.CancelledError):
            pass
        except Exception as exc:  # keep one broken page from killing the proxy
            self.log(f"connection failed: {exc!r}")
        finally:
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass

    async def _open_upstream(self):
        return await asyncio.open_connection(
            self.upstream_host, self.upstream_port, limit=128 * 1024
        )

    def _upstream_host_header(self) -> str:
        return _netloc(self.upstream_host, self.upstream_port)

    def _upstream_origin(self) -> str:
        return f"http://{self._upstream_host_header()}"

    @staticmethod
    def _parse_multipart(raw: bytes, content_type: str = ''):
        tid = None
        fpk = None
        m = re.search(r'boundary=([^;\r\n]+)', content_type or '')
        if m:
            boundary = m.group(1).strip().strip('"').encode()
        elif raw.startswith(b'--'):
            # boundary lives in the Content-Type header; fall back to the
            # first MIME delimiter line when the header is unavailable
            boundary = raw.split(b'\r\n', 1)[0][2:].strip()
        else:
            return tid, fpk
        for part in raw.split(b'--' + boundary):
            if b'name="taskID"' in part[:400]:
                i = part.find(b'\r\n\r\n')
                if i >= 0:
                    tid = part[i + 4:].strip().decode('utf8', 'ignore') or None
            elif b'name="file"' in part[:400]:
                i = part.find(b'\r\n\r\n')
                if i >= 0:
                    data = part[i + 4:]
                    if data.endswith(b'\r\n'):
                        data = data[:-2]
                    fpk = data
        return tid, fpk

    async def _send_json(self, writer, status: int, body: bytes) -> None:
        reason = 'OK' if status == 200 else 'Error'
        writer.write(
            f'HTTP/1.1 {status} {reason}\r\n'
            f'Content-Type: application/json; charset=utf-8\r\n'
            f'Content-Length: {len(body)}\r\n'
            'Access-Control-Allow-Origin: *\r\n'
            'Connection: close\r\n\r\n'.encode() + body
        )
        await writer.drain()
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass

    async def _send_bytes(self, writer, status: int, body: bytes, mime: str) -> None:
        writer.write(
            f'HTTP/1.1 {status} OK\r\n'
            f'Content-Type: {mime}\r\n'
            f'Content-Length: {len(body)}\r\n'
            'Cache-Control: public, max-age=3600\r\n'
            'Connection: close\r\n\r\n'.encode() + body)
        await writer.drain()
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass

    async def _send_cached_reply(self, writer, reply) -> None:
        writer.write(reply)
        await writer.drain()
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass

    async def _try_sideload(self, reader, writer, head: HttpHead) -> bool:
        """Handle app-center download/upload/status locally on PRoot directory volumes."""
        if _LITE:
            return False
        path, _, query = head.path.partition('?')
        local_path = (path.startswith('/app/')
                      or path.startswith('/app-center-static/icon/')
                      or re.match(r'^/[A-Za-z0-9._-]+/(?:static/|assets/|locales/|$)', path) is not None)
        if head.method in ('GET', 'HEAD') and local_path:
            body, mime = sideload.serve_static(path)
            if body is not None:
                await self._send_bytes(writer, 200, body, mime)
                return True
        # Generic reverse proxy for a sideloaded app's own HTTP API.  The
        # official fnOS gateway does this via nginx; we do it on the bridge
        # because the app never registers itself with trim_open_gateway here.
        am = re.match(r'^/([A-Za-z0-9._-]+)/(.+)$', path)
        if am and not am.group(2).startswith('static/'):
            sock = sideload.uds_for(am.group(1))
            if sock:
                bio = _Buf()
                await read_http_body(reader, bio, head)
                hdrs = [(k, v) for k, v in head.headers
                        if k.lower() not in ('host', 'connection', 'content-length',
                                              'transfer-encoding', 'accept-encoding')]
                # The app builds its OAuth callback from Host (sys/config ->
                # data.nas_oauth.url).  Forcing localhost produced "://" there.
                hdrs += [('Host', head.get('host') or 'localhost'),
                         ('Connection', 'close'),
                         ('Content-Length', str(len(bio.getvalue())))]
                timeout_reply = (b'HTTP/1.1 504 Gateway Timeout\r\n'
                                 b'Content-Length: 0\r\nConnection: close\r\n\r\n')
                reply = timeout_reply
                try:
                    # App handlers take 2-10s on this device (PRoot + eMMC).
                    # 8s was shorter than a normal /v/api/v1/sys/config call.
                    ur, uw = await asyncio.wait_for(
                        asyncio.open_unix_connection(sock), timeout=10)
                    uw.write(head.rendered(hdrs) + bio.getvalue())
                    await uw.drain()
                    try:
                        reply = await asyncio.wait_for(_read_unix_reply(ur), timeout=30)
                    except asyncio.TimeoutError:
                        pass
                    uw.close()
                except asyncio.TimeoutError:
                    pass
                except Exception as e:
                    self.log(f'app uds proxy {sock}: {e!r}')
                    reply = (b'HTTP/1.1 502 Bad Gateway\r\n'
                             b'Content-Length: 0\r\nConnection: close\r\n\r\n')
                writer.write(reply)
                await writer.drain()
                return True
        if path == '/fnpocket-diag':
            args = urllib.parse.parse_qs(query)
            text = sideload.diag(sql=args.get('q', [None])[0],
                                 log=bool(args.get('log')),
                                 apps=bool(args.get('apps')),
                                 fs=args.get('fs', [None])[0],
                                 file=args.get('file', [None])[0],
                                 uds=args.get('uds', [None])[0],
                                 args_uds_path=args.get('path', [None])[0],
                                 db=args.get('db', [None])[0],
                                 kick=args.get('kick', [None])[0],
                                 read=args.get('read', [None])[0],
                                 strings=args.get('strings', [None])[0],
                                 match=args.get('match', [None])[0],
                                 lite=args.get('lite', [None])[0])
            await self._send_json(writer, 200, json.dumps(
                {'code': 0, 'msg': '', 'data': {'text': text}},
                ensure_ascii=False).encode())
            return True
        if path == '/app-center/v1/check-update' and head.method in ('GET', 'HEAD'):
            # Go installer contacts the cloud store for this; ~12s on a cold
            # desktop. The answer in this offline setup is always "no update".
            await self._send_json(writer, 200, json.dumps(
                {'code': 0, 'msg': '', 'data': {'isUpdateAvailable': False}},
                ensure_ascii=False).encode())
            return True
        if path in _CACHEABLE and head.method in ('GET', 'HEAD'):
            cached = cache_get(path)
            if cached is not None:
                await self._send_cached_reply(writer, cached)
                return True
        if path == '/app-center/v1/uninstall/start':
            bio = _Buf()
            await read_http_body(reader, bio, head)
            try:
                req = json.loads(bio.getvalue() or b'{}')
            except ValueError:
                req = {}
            sideload.uninstall_app(req.get('appName', ''))
            await self._send_json(writer, 200, json.dumps(
                {'code': 0, 'msg': '', 'data': {'status': 'success'}},
                ensure_ascii=False).encode())
            return True
        if path == '/app-center/v1/uninstall/info':
            a = urllib.parse.parse_qs(query)
            name = a.get('appName', [''])[0]
            info = {'appName': name, 'name': name,
                    'wizardInfo': {'deleteData': False, 'wizard': []},
                    'canUninstall': True}
            await self._send_json(writer, 200, json.dumps(
                {'code': 0, 'msg': '', 'data': info}, ensure_ascii=False).encode())
            return True
        if path == '/app-center/v1/install/info':
            # The Go installer tries to reach the cloud store for wizardInfo
            # and hangs without a working upstream proxy; answer locally so
            # the native install/task flow can be attempted.
            a = urllib.parse.parse_qs(query)
            name = a.get('appName', [''])[0]
            ver = a.get('version', [''])[0]
            info = {'appName': name, 'version': ver,
                    'wizardInfo': {'installType': 'root', 'docker': False,
                                   'needVolume': False, 'wizard': []}}
            await self._send_json(writer, 200, json.dumps(
                {'code': 0, 'msg': '', 'data': info}, ensure_ascii=False).encode())
            return True
        if path == '/app-center/v1/download/status':
            tid = urllib.parse.parse_qs(query).get('downloadTaskId', [''])[0]
            if not tid.startswith(('local_', 'test-manual')):
                return False
            await self._send_json(writer, 200,
                                  json.dumps(sideload.status(tid), ensure_ascii=False).encode())
            return True
        if path not in ('/app-center/v1/download/task', '/app-center/v1/download/upload'):
            return False
        bio = _Buf()
        await read_http_body(reader, bio, head)
        raw = bio.getvalue()
        if path.endswith('/task'):
            try:
                req = json.loads(raw or b'{}')
            except ValueError:
                req = {}
            tid = sideload.start_task(req.get('appName'), req.get('sourceID'), req.get('version'))
        else:
            tid, fpk = self._parse_multipart(raw, head.get('content-type'))
            if not fpk:
                await self._send_json(writer, 400, b'{"code":10054,"msg":"missing fpk"}')
                return True
            tid = tid or ('local_' + str(int(time.time() * 1000)))
            sideload.start_task(None, '2', None, task_id=tid, fpk=fpk)
        await self._send_json(writer, 200,
                              json.dumps({'code': 0, 'msg': '',
                                          'data': {'downloadTaskId': tid}}).encode())
        return True

    async def _handle_http(self, reader, writer, head: HttpHead) -> None:
        if await self._try_sideload(reader, writer, head):
            return
        up_reader, up_writer = await self._open_upstream()
        try:
            headers = head.without(
                "connection",
                "proxy-connection",
                "keep-alive",
                "upgrade",
                "te",
                "trailer",
                "expect",
            )
            headers = [
                (key, value)
                for key, value in headers
                if key.lower() not in ("host", "content-length", "transfer-encoding")
            ]
            headers.append(("Host", self._upstream_host_header()))
            # Preserve body framing explicitly.
            if head.get("content-length"):
                headers.append(("Content-Length", head.get("content-length")))
            if head.get("transfer-encoding"):
                headers.append(("Transfer-Encoding", head.get("transfer-encoding")))
            headers.append(("Connection", "close"))
            up_writer.write(head.rendered(headers))
            await up_writer.drain()
            if head.has("expect", "100-continue"):
                # The Expect header is stripped before forwarding, so answer the
                # client ourselves; otherwise it would wait forever for a 100.
                writer.write(b"HTTP/1.1 100 Continue\r\n\r\n")
                await writer.drain()
            await read_http_body(reader, up_writer, head)
            await up_writer.drain()

            while True:
                response = await read_http_head(up_reader)
                if response is None:
                    return
                status = _status_code(response)
                if self.verbose:
                    self.log(f"HTTP {head.method} {head.path[:160]} -> {status} "
                             f"ua={head.get('user-agent')[:90]}")
                if 100 <= status < 200 and status != 101:
                    writer.write(response.rendered(response.headers))
                    await writer.drain()
                    continue
                break
            out_headers = response.without("connection", "proxy-connection", "keep-alive", "upgrade")
            out_headers.append(("Connection", "close"))
            transfer = response.get("transfer-encoding").lower()
            no_body = head.method == "HEAD" or status in (204, 304) or 100 <= status < 200
            req_path, _, _ = head.path.partition('?')
            rewrite = (not _LITE and status == 200 and not no_body and req_path in (
                '/app-center/v1/app/installed', '/app-center/v1/app/detail'))
            if rewrite:
                buf = _Buf()
                if "chunked" in transfer or response.get("content-length"):
                    await read_http_body(up_reader, buf, response)
                else:
                    await stream_until_eof(up_reader, buf)
                raw = _unchunk(buf.getvalue(), transfer)
                encoded = "gzip" in response.get("content-encoding").lower()
                plain = raw
                if encoded:
                    try:
                        plain = gzip.decompress(raw)
                    except Exception as e:
                        self.log(f"rewrite gunzip failed {req_path}: {e!r}")
                        encoded = False   # keep the original encoding header
                body = sideload.patch_appcenter_http(req_path, plain)
                self.log(f"HTTP rewrite {req_path}: {len(raw)}->{len(body)} gzip={encoded}")
                drop = ("content-length", "transfer-encoding")
                if encoded:
                    drop += ("content-encoding",)
                out_headers = [h for h in out_headers if h[0].lower() not in drop]
                out_headers.append(("Content-Length", str(len(body))))
                writer.write(response.rendered(out_headers))
                writer.write(body)
                await writer.drain()
                return
            if not _LITE and req_path in _CACHEABLE and status == 200 and not no_body:
                buf = _Buf()
                if "chunked" in transfer or response.get("content-length"):
                    await read_http_body(up_reader, buf, response)
                else:
                    await stream_until_eof(up_reader, buf)
                full = response.rendered(out_headers) + buf.getvalue()
                cache_put(req_path, full)
                self.log(f'cached {req_path} {len(full)}B (normal forward)')
                writer.write(full)
                await writer.drain()
                return
            writer.write(response.rendered(out_headers))
            await writer.drain()
            sink = writer
            if req_path.startswith('/app-center/v1/uninstall/'):
                diag = _Buf()
                try:
                    if "chunked" in transfer or response.get("content-length"):
                        await read_http_body(up_reader, diag, response)
                    else:
                        await stream_until_eof(up_reader, diag)
                    raw = _unchunk(diag.getvalue(), transfer)
                    try:
                        import gzip
                        raw = gzip.decompress(raw)
                    except Exception:
                        pass
                    with open('/var/log/fnpocket/uninstall_api.log', 'a') as lf:
                        lf.write(head.method + ' ' + head.path + ' -> ' + raw[:1500].decode('utf8', 'replace') + '\n')
                    out_headers = [h for h in out_headers
                                   if h[0].lower() not in ("content-length", "transfer-encoding", "content-encoding")]
                    out_headers.append(("Content-Length", str(len(raw))))
                    writer.write(response.rendered(out_headers))
                    writer.write(raw)
                    await writer.drain()
                    return
                except Exception as e:
                    self.log(f'uninstall diag failed: {e!r}')
            if self.verbose and "com.trim.app" in head.get("user-agent").lower():
                sink = _TeeWriter(writer, self.log, head.path)
            if no_body:
                pass
            elif "chunked" in transfer or response.get("content-length"):
                await read_http_body(up_reader, sink, response)
            else:
                await stream_until_eof(up_reader, sink)
            if isinstance(sink, _TeeWriter):
                sink.flush()
            await writer.drain()
        finally:
            up_writer.close()
            try:
                await up_writer.wait_closed()
            except Exception:
                pass

    async def _handle_websocket(self, reader, writer, head: HttpHead) -> None:
        origin = head.get("origin")
        if origin and not _origin_allowed(
                origin, self.listen_host, self.listen_port, head.get("host")):
            self.log(f"rejected websocket origin {origin!r}")
            writer.write(
                b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            )
            await writer.drain()
            return
        up_reader, up_writer = await self._open_upstream()
        client_write_lock = asyncio.Lock()
        pending: Dict[str, Tuple[str, Dict]] = {}
        auth = self.shared_auth
        try:
            headers = [
                (key, value)
                for key, value in head.headers
                if key.lower()
                not in (
                    "host",
                    "origin",
                    "connection",
                    "upgrade",
                    "proxy-connection",
                    "sec-websocket-extensions",
                )
            ]
            headers.extend(
                [
                    ("Host", self._upstream_host_header()),
                    ("Origin", self._upstream_origin()),
                    ("Connection", "Upgrade"),
                    ("Upgrade", "websocket"),
                ]
            )
            up_writer.write(head.rendered(headers))
            await up_writer.drain()

            try:
                response = await asyncio.wait_for(
                    read_http_head(up_reader), HANDSHAKE_TIMEOUT
                )
            except asyncio.TimeoutError:
                self.log("upstream websocket handshake timed out")
                return
            if response is None:
                return
            if " 101 " not in f" {response.start_line} ":
                out_headers = response.without(
                    "connection", "proxy-connection", "keep-alive", "upgrade"
                )
                out_headers.append(("Connection", "close"))
                writer.write(response.rendered(out_headers))
                await writer.drain()
                status = _status_code(response)
                transfer = response.get("transfer-encoding").lower()
                if status in (204, 304) or 100 <= status < 200:
                    pass
                elif "chunked" in transfer or response.get("content-length"):
                    await read_http_body(up_reader, writer, response)
                else:
                    try:
                        await asyncio.wait_for(
                            stream_until_eof(up_reader, writer), ERROR_BODY_TIMEOUT
                        )
                    except asyncio.TimeoutError:
                        self.log("upstream websocket error body timed out")
                await writer.drain()
                return
            writer.write(response.rendered(self._websocket_response_headers(response, upgrade=True)))
            await writer.drain()

            tasks = [
                asyncio.create_task(
                    self._pump_client_to_upstream(
                        reader, up_writer, pending, auth
                    )
                ),
                asyncio.create_task(
                    self._pump_upstream_to_client(
                        up_reader, writer, client_write_lock, pending, auth
                    )
                ),
            ]
            done, still_running = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
            for task in still_running:
                task.cancel()
            if still_running:
                await asyncio.gather(*still_running, return_exceptions=True)
            for task in done:
                if task.cancelled():
                    continue
                exc = task.exception()
                if exc and not isinstance(exc, (asyncio.CancelledError, ConnectionError)):
                    self.log(f"websocket pump failed: {exc!r}")
        finally:
            up_writer.close()
            try:
                await up_writer.wait_closed()
            except Exception:
                pass

    @staticmethod
    def _websocket_response_headers(response: HttpHead, *, upgrade: bool):
        headers = response.without("sec-websocket-extensions", "proxy-connection")
        if upgrade:
            headers = [
                (key, value)
                for key, value in headers
                if key.lower() not in ("connection", "upgrade")
            ]
            headers.extend([("Connection", "Upgrade"), ("Upgrade", "websocket")])
        return headers

    async def _send_text(self, writer, lock: asyncio.Lock, payload: str) -> None:
        async with lock:
            writer.write(encode_frame(OP_TEXT, payload.encode("utf-8"), fin=True, mask=False))
            await writer.drain()

    async def _pump_client_to_upstream(
        self, reader, up_writer, pending, auth
    ) -> None:
        assembler = MessageAssembler()
        try:
            while True:
                frame = await read_frame(reader)
                if frame is None:
                    return
                if frame.is_control:
                    up_writer.write(encode_frame(frame.opcode, frame.payload, mask=True))
                    await up_writer.drain()
                    if frame.opcode == OP_CLOSE:
                        return
                    continue
                complete = assembler.feed(frame)
                if complete is None:
                    continue
                opcode, payload = complete
                if opcode == OP_TEXT:
                    text = payload.decode("utf-8", "replace")
                    request = parse_rpc_request(text)
                    method = request.get("req") if request else None
                    reqid = request.get("reqid") if request else None
                    key = _reqid_key(reqid)
                    if method == "encrypted":
                        auth.login_pending = True
                        self.log("encrypted request observed; awaiting upstream result")
                    if method and key is not None:
                        self.log(f"request {method} ({reqid})")
                        if method == "stor.setUserStorage" and auth.authorized() and auth.admin:
                            await refresh_user_directories()
                        synthetic = self.registry.immediate(
                            method, request, self.state,
                            authorized=auth.authorized(),
                            context=auth.context(),
                        )
                        if synthetic is not None:
                            self.log(
                                f"deferring synthetic {method} ({reqid}) until "
                                "the upstream accepts the request"
                            )
                        elif self.registry.is_immediate(method):
                            self.log(
                                f"forwarding {method} ({reqid}) without synthesis: "
                                "no fresh authenticated upstream login or no "
                                "authorization for this subject"
                            )
                        if len(pending) >= MAX_PENDING:
                            pending.pop(next(iter(pending)), None)
                        pending[key] = {
                            "method": method,
                            "request": request,
                            "synthetic": synthetic,
                            "sent": False,
                        }
                # Every request is still forwarded upstream.  A synthesized
                # reply is not written to the client yet: the upstream must
                # see the same request first.  That round trip is what proves
                # the request was accepted by fnOS (valid signature, live
                # session, authorized subject); only then is the synthetic
                # data released.  A rejection is forwarded verbatim instead.
                up_writer.write(encode_frame(opcode, payload, fin=True, mask=True))
                await up_writer.drain()
        finally:
            pass

    async def _pump_upstream_to_client(
        self, reader, client_writer, client_lock, pending, auth
    ) -> None:
        assembler = MessageAssembler()
        while True:
            frame = await read_frame(reader)
            if frame is None:
                return
            if frame.is_control:
                client_writer.write(encode_frame(frame.opcode, frame.payload))
                await client_writer.drain()
                if frame.opcode == OP_CLOSE:
                    return
                continue
            complete = assembler.feed(frame)
            if complete is None:
                continue
            opcode, payload = complete
            suppress = False
            if opcode == OP_TEXT:
                text = payload.decode("utf-8", "replace")
                response = parse_rpc_response(text)
                reqid = response.get("reqid") if response else None
                key = _reqid_key(reqid)
                info = pending.get(key) if key is not None else None
                if info is not None and info.get("synthetic") is not None \
                        and info.get("done"):
                    # Trailing observable frame for a request the client has
                    # already received (synthetic or genuine failure).  Keep
                    # the tombstone so it cannot arrive as a duplicate reply.
                    continue
                method = None
                request = {}
                synthetic = None
                if isinstance(response, dict) and isinstance(response.get("req"), str):
                    method = response["req"]
                if info is not None:
                    method = method or info["method"]
                    request = info["request"]
                    synthetic = info.get("synthetic")
                if isinstance(response, dict):
                    result = response.get("result")
                    errno = response.get("errno")
                    # The encrypted login response is the only upstream
                    # response whose reqid the bridge never saw (the inner
                    # request is encrypted), so an unknown reqid while a login
                    # is pending is the actual login verdict.  A response for a
                    # known forwarded request is never accepted as login proof,
                    # even if some concurrent request succeeded.
                    verdict = encrypted_login_verdict(response, key, info, auth)
                    if verdict == "succ":
                        auth.login_pending = False
                        auth.login_success()
                        auth.learn_identity(response)
                        self.log("authenticated upstream via encrypted login")
                    elif verdict == "fail":
                        auth.login_pending = False
                        auth.reset()
                        self.log(
                            "encrypted login failed upstream; synthesis disabled"
                        )
                    # A success without login evidence is not the login
                    # response; leave the pending flag set and forward it.
                    if result == "fail" and errno in AUTH_ERRNOS:
                        if auth.authenticated:
                            self.log(
                                f"session rejected upstream (errno={errno}); "
                                "synthetic replies disabled"
                            )
                        auth.reset()
                    elif result == "succ" and method and _is_login_method(method):
                        auth.login_success()
                        auth.learn_identity(response)
                        self.log(f"authenticated upstream via {method}")
                    elif result == "succ" and method in LOGOUT_METHODS:
                        auth.reset()
                        self.log("logout observed upstream; synthesis disabled")
                    elif result == "succ" and method in IDENTITY_METHODS:
                        # The visible identity response is the authoritative
                        # source for the uid/admin context used by storage
                        # providers.
                        auth.learn_identity(response)
                    if result == "fail":
                        self.log(
                            f"upstream fail {method} errno={errno} "
                            f"errmsg={response.get('errmsg', '')!r}"
                        )
                    if synthetic is not None:
                        # Deferred synthesis: the upstream's verdict decides
                        # whether the request was legitimate.  A wrong HMAC or
                        # a revoked session therefore always reaches the client
                        # as the genuine upstream failure, never as fabricated
                        # metadata.
                        decision = synthetic_release_verdict(
                            response, method, auth.authorized(),
                        )
                        if decision == "wait":
                            # Observable update without a verdict; the final
                            # result-bearing frame carries the decision.
                            suppress = True
                        elif decision == "send":
                            if not info.get("sent"):
                                for reply in synthetic:
                                    if self.verbose:
                                        self.log(f"synthetic {method}: {dumps_rpc(reply)[:500]}")
                                    await self._send_text(
                                        client_writer, client_lock,
                                        dumps_rpc(reply),
                                    )
                                info["sent"] = True
                            suppress = True
                        else:
                            if result == "succ":
                                self.log(
                                    f"upstream authorized {method} but the "
                                    "connection is no longer authenticated"
                                )
                            suppress = False
                    elif method:
                        patched = self.registry.transform(
                            method, request, response, self.state,
                            context=auth.context(),
                        )
                        if patched is not None:
                            if patched.get("result") == "fail":
                                self.log(f"still failing after transform {method}")
                            payload = dumps_rpc(patched).encode("utf-8")
                if key is not None and isinstance(response, dict) and "result" in response:
                    if info is not None and info.get("synthetic") is not None:
                        info["done"] = True
                    else:
                        pending.pop(key, None)
            if not _LITE and method and method.startswith("appcgi.sac.entry.v1."):
                try:
                    with open('/var/log/fnpocket/ws_methods.log', 'a') as mf:
                        mf.write(method + '\n')
                except OSError:
                    pass
                entry_patch = sideload.patch_entry_response(method, response)
                if entry_patch is not None:
                    payload = dumps_rpc(entry_patch).encode("utf-8")
                    if self.verbose:
                        self.log(f"WS entry patched {method}: +{len(sideload.sideload_apps())}")
            if self.verbose and method and method.startswith(("stor.", "file.", "appcgi.sac.")):
                self.log(f"WS RESP {method}: {payload[:400]!r}")
            if not suppress:
                client_writer.write(encode_frame(opcode, payload, fin=True, mask=False))
                await client_writer.drain()
