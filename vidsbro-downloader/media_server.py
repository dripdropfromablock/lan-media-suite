"""Built-in LAN HTTP media server with HTTP Range support for mobile playback."""

import hashlib
import hmac
import html
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, unquote, urlsplit

CHUNK_SIZE = 64 * 1024
RANGE_RE = re.compile(r'^bytes=(\d*)-(\d*)$')
_THUMB_SEM = threading.Semaphore(2)
_THUMB_CACHE = Path(tempfile.gettempdir()) / 'VidsbroMediaThumbs'

TYPES = {
    '.mp4': 'video/mp4', '.m4v': 'video/x-m4v', '.mov': 'video/quicktime',
    '.mkv': 'video/x-matroska', '.webm': 'video/webm', '.avi': 'video/x-msvideo',
    '.mpg': 'video/mpeg', '.mpeg': 'video/mpeg', '.ts': 'video/mp2t',
    '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png',
    '.gif': 'image/gif', '.webp': 'image/webp',
    '.txt': 'text/plain; charset=utf-8', '.srt': 'text/plain; charset=utf-8',
    '.vtt': 'text/vtt; charset=utf-8', '.json': 'application/json; charset=utf-8',
}

_ICON_FOLDER = (
    '<svg viewBox="0 0 20 20" width="18" height="18" fill="none" '
    'stroke="#38BDF8" stroke-width="1.7" aria-hidden="true">'
    '<path d="M2.5 5.5a1.5 1.5 0 0 1 1.5-1.5h4l1.5 2H16a1.5 1.5 0 0 1 1.5 1.5v7A1.5 1.5 0 0 1 16 16H4a1.5 1.5 0 0 1-1.5-1.5z"/>'
    '</svg>')
_ICON_VIDEO = (
    '<svg viewBox="0 0 20 20" width="18" height="18" fill="none" '
    'stroke="#4ADE80" stroke-width="1.7" aria-hidden="true">'
    '<rect x="2.5" y="4" width="15" height="12" rx="2"/>'
    '<polygon points="8.5,7.5 13,10 8.5,12.5" fill="#4ADE80" stroke="none"/>'
    '</svg>')
_ICON_FILE = (
    '<svg viewBox="0 0 20 20" width="18" height="18" fill="none" '
    'stroke="#94A3B8" stroke-width="1.7" aria-hidden="true">'
    '<path d="M5 2.5h6.5L15 6v11.5H5z"/><path d="M11.5 2.5V6H15"/>'
    '</svg>')

_CSS = (
    ':root{color-scheme:dark}*{box-sizing:border-box}'
    'body{margin:0;font-family:system-ui,-apple-system,"Segoe UI",sans-serif;background:#0f131a;color:#f1f5f9}'
    'header{position:sticky;top:0;background:#0f131af2;backdrop-filter:blur(8px);'
    'border-bottom:1px solid #283244;padding:14px 16px}'
    'h1{font-size:17px;margin:0 0 3px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}'
    '.sub{margin:0;font-size:12px;color:#94a3b8}'
    '.crumbs{padding:10px 16px 6px;font-size:13px;color:#94a3b8;overflow-x:auto;white-space:nowrap}'
    '.crumbs a{color:#38bdf8;text-decoration:none;padding:4px 0;display:inline-block}'
    'ul{list-style:none;margin:0;padding:0 10px 28px}'
    'li a{display:flex;gap:12px;align-items:center;min-height:48px;padding:12px 10px;'
    'border-bottom:1px solid #171c26;text-decoration:none;color:#f1f5f9;border-radius:6px}'
    'li a:active,li a:hover{background:#171c26}'
    '.ic{flex:0 0 22px;display:flex;align-items:center;justify-content:center}'
    '.name{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:14px}'
    '.size{flex:0 0 auto;font-size:12px;color:#94a3b8;font-variant-numeric:tabular-nums}'
    '.empty{padding:24px 16px;color:#94a3b8;font-size:14px;margin:0}'
    'footer{padding:0 16px 28px;font-size:12px;color:#94a3b8}'
)


def _make_thumb(abs_path):
    ffmpeg = shutil.which('ffmpeg')
    if not ffmpeg:
        return None
    try:
        st = abs_path.stat()
    except OSError:
        return None
    key = hashlib.sha1(f'{abs_path}|{st.st_size}|{st.st_mtime_ns}'.encode('utf-8')).hexdigest()
    cached = _THUMB_CACHE / f'{key}.jpg'
    if cached.is_file() and cached.stat().st_size > 0:
        return cached
    _THUMB_CACHE.mkdir(parents=True, exist_ok=True)
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    with _THUMB_SEM:
        if cached.is_file() and cached.stat().st_size > 0:
            return cached
        tmp = _THUMB_CACHE / f'{key}.{threading.get_ident()}.tmp.jpg'
        try:
            for seek in ('2', '0'):
                cmd = [
                    ffmpeg, '-y', '-loglevel', 'error', '-ss', seek, '-i', str(abs_path),
                    '-frames:v', '1', '-vf', 'scale=360:-1', '-q:v', '6', str(tmp),
                ]
                subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                               creationflags=flags, timeout=10)
                if tmp.is_file() and tmp.stat().st_size > 0:
                    tmp.replace(cached)
                    return cached
        except (OSError, subprocess.SubprocessError):
            pass
        finally:
            try:
                tmp.unlink(missing_ok=True)
            except OSError:
                pass
    return None
def _trash_or_unlink(abs_path):
    """Send file to Recycle Bin on Windows when possible, else unlink."""
    if os.name == 'nt':
        try:
            import ctypes
            from ctypes import wintypes

            class SHFILEOPSTRUCTW(ctypes.Structure):
                _fields_ = [
                    ('hwnd', wintypes.HWND),
                    ('wFunc', ctypes.c_uint),
                    ('pFrom', wintypes.LPCWSTR),
                    ('pTo', wintypes.LPCWSTR),
                    ('fFlags', ctypes.c_uint16),
                    ('fAnyOperationsAborted', wintypes.BOOL),
                    ('hNameMappings', ctypes.c_void_p),
                    ('lpszProgressTitle', wintypes.LPCWSTR),
                ]

            op = SHFILEOPSTRUCTW()
            op.wFunc = 3  # FO_DELETE
            op.pFrom = str(abs_path) + '\0\0'
            op.fFlags = 0x0040 | 0x0010 | 0x0004  # FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_SILENT
            if ctypes.windll.shell32.SHFileOperationW(ctypes.byref(op)) == 0 and not abs_path.exists():
                return
        except Exception:
            pass
    abs_path.unlink(missing_ok=True)


def _human(size):
    size = float(size)
    for unit in ('B', 'KB', 'MB', 'GB', 'TB'):
        if size < 1024 or unit == 'TB':
            return f'{int(size)} B' if unit == 'B' else f'{size:.1f} {unit}'
        size /= 1024
    return '0 B'


def _resolve_safe(raw_path, root):
    try:
        names = [unquote(part, errors='strict') for part in raw_path.split('/') if part]
    except UnicodeDecodeError:
        return None
    for name in names:
        if name in ('.', '..') or '\0' in name or '/' in name or '\\' in name:
            return None
    target = (root / Path(*names)).resolve()
    if not target.is_relative_to(root):
        return None
    return target


def _render_listing(parts, dirs, files, total):
    acc = ''
    crumbs = ['<a href="/">Home</a>']
    for name in parts:
        acc += '/' + quote(name)
        crumbs.append(f'<span>/</span> <a href="{acc}/">{html.escape(name)}</a>')

    def row(href, icon, name, size_text=''):
        size_html = f'<span class="size">{size_text}</span>' if size_text else ''
        return (f'<li><a href="{href}"><span class="ic">{icon}</span>'
                f'<span class="name">{html.escape(name)}</span>{size_html}</a></li>')

    rows = [row(quote(name) + '/', _ICON_FOLDER, name) for name in dirs]
    for name, size in files:
        ctype = TYPES.get(Path(name).suffix.lower(), '')
        icon = _ICON_VIDEO if ctype.startswith('video/') else _ICON_FILE
        rows.append(row(quote(name), icon, name, _human(size)))

    body = ''.join(rows) if rows else '<li><p class="empty">This folder is empty.</p></li>'
    title = parts[-1] if parts else 'Saved Videos'
    return (
        f'<!doctype html><html lang="en"><head><meta charset="utf-8">'
        f'<meta name="viewport" content="width=device-width,initial-scale=1">'
        f'<title>{html.escape(title)}</title><style>{_CSS}</style></head><body>'
        f'<header><h1>{html.escape(title)}</h1>'
        f'<p class="sub">{len(dirs)} folders &middot; {len(files)} files &middot; {_human(total)}</p></header>'
        f'<div class="crumbs">{" ".join(crumbs)}</div><ul>{body}</ul>'
        f'<footer>Local network only. Stop sharing from Media Downloader on the PC.</footer>'
        f'</body></html>'
    )


class _MediaHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False

    def __init__(self, server_address, root_dir, pin=None, on_enqueue=None,
                 get_queue_status=None, on_queue_action=None):
        self._root_lock = threading.Lock()
        self._root = Path(root_dir).resolve()
        self.pin = str(pin) if pin is not None else ''
        self.on_enqueue = on_enqueue
        self.get_queue_status = get_queue_status
        self.on_queue_action = on_queue_action
        super().__init__(server_address, _MediaHandler)

    def get_pin(self):
        with self._root_lock:
            return self.pin

    def set_pin(self, pin):
        with self._root_lock:
            self.pin = str(pin) if pin is not None else ''

    def get_root(self):
        with self._root_lock:
            return self._root

    def set_root(self, root_dir):
        with self._root_lock:
            self._root = Path(root_dir).resolve()


class _MediaHandler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, format, *args):  # noqa: A002
        pass

    def _send_text(self, code, text, extra=None):
        data = text.encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', 'text/plain; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Connection', 'close')
        if extra:
            for k, v in extra.items():
                self.send_header(k, v)
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(data)

    def _send_json(self, code, obj):
        payload = json.dumps(obj, ensure_ascii=False).encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(payload)))
        self.send_header('Cache-Control', 'no-cache')
        self.send_header('X-Media-Server', 'gofile-downloads')
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(payload)

    def _read_json_body(self, limit=65536):
        try:
            length = int(self.headers.get('Content-Length') or 0)
        except ValueError:
            return None
        if length <= 0 or length > limit:
            return None
        try:
            raw = self.rfile.read(length).decode('utf-8', 'strict')
            data = json.loads(raw)
            return data if isinstance(data, dict) else None
        except (OSError, ValueError):
            return None

    def _authorized(self, body=None):
        expected = self.server.get_pin()
        if not expected:
            return True
        supplied = str((self.headers.get('X-Pin') or (body.get('pin') if isinstance(body, dict) else '') or '')).strip()
        return hmac.compare_digest(supplied, expected)

    def do_HEAD(self):
        self._handle()

    def do_GET(self):
        self._handle()

    def do_POST(self):
        raw_path = urlsplit(self.path).path or '/'
        if raw_path == '/queue':
            self._handle_queue()
        elif raw_path == '/queue/action':
            self._handle_queue_action()
        elif raw_path == '/delete':
            self._handle_delete()
        elif raw_path == '/rename':
            self._handle_rename()
        else:
            self._send_text(404, 'Not found')

    def _handle_queue(self):
        body = self._read_json_body()
        if body is None:
            self._send_json(400, {'error': 'Invalid JSON body'})
            return
        if not self._authorized(body):
            self._send_json(403, {'error': 'Invalid PIN'})
            return
        handler = getattr(self.server, 'on_enqueue', None)
        if handler is None:
            self._send_json(503, {'error': 'Downloader queue is unavailable in CLI server mode'})
            return
        raw_links = body.get('links')
        if isinstance(raw_links, list):
            links = [str(x).strip() for x in raw_links if str(x).strip()]
        elif body.get('url'):
            links = [str(body['url']).strip()]
        else:
            links = []
        subfolder = str(body.get('subfolder') or '').strip()
        if not links:
            self._send_json(400, {'error': 'No links provided'})
            return
        added = handler(links, subfolder)
        self._send_json(200, {'added': int(added or 0), 'total': len(links)})

    def _handle_delete(self):
        body = self._read_json_body(16384)
        if body is None:
            self._send_json(400, {'error': 'Invalid JSON body'})
            return
        if not self._authorized(body):
            self._send_json(403, {'error': 'Invalid PIN'})
            return
        target = str(body.get('path') or '').strip()
        if not target or target == '/':
            self._send_json(400, {'error': 'Missing file path'})
            return
        root = self.server.get_root()
        abs_path = _resolve_safe(urlsplit(target).path, root)
        if abs_path is None or abs_path == root or not abs_path.is_file():
            self._send_json(404, {'error': 'File not found'})
            return
        try:
            _trash_or_unlink(abs_path)
        except OSError as exc:
            self._send_json(500, {'error': str(exc)})
            return
        self._send_json(200, {'deleted': True})

    def _handle_queue_action(self):
        body = self._read_json_body(16384)
        if body is None:
            self._send_json(400, {'error': 'Invalid JSON body'})
            return
        if not self._authorized(body):
            self._send_json(403, {'error': 'Invalid PIN'})
            return
        handler = getattr(self.server, 'on_queue_action', None)
        if handler is None:
            self._send_json(503, {'error': 'Queue control unavailable'})
            return
        action = str(body.get('action') or '').strip()
        if action not in ('pause', 'resume', 'retry_failed', 'clear', 'cancel', 'remove', 'move_up', 'move_down'):
            self._send_json(400, {'error': 'Unsupported queue action'})
            return
        ok = handler(action, body.get('id'), body.get('index'))
        self._send_json(200, {'ok': bool(ok)})

    def _handle_rename(self):
        body = self._read_json_body(16384)
        if body is None:
            self._send_json(400, {'error': 'Invalid JSON body'})
            return
        if not self._authorized(body):
            self._send_json(403, {'error': 'Invalid PIN'})
            return
        src_raw = str(body.get('path') or '').strip()
        dst_raw = str(body.get('new_path') or '').strip().replace('\\', '/')
        if not src_raw or src_raw == '/' or not dst_raw or dst_raw == '/':
            self._send_json(400, {'error': 'Missing path or new_path'})
            return
        root = self.server.get_root()
        src_abs = _resolve_safe(urlsplit(src_raw).path, root)
        if src_abs is None or src_abs == root or not src_abs.is_file():
            self._send_json(404, {'error': 'File not found'})
            return
        parts = [p.strip() for p in dst_raw.split('/') if p.strip()]
        if not parts or any(c in '<>:"|?*' for p in parts for c in p):
            self._send_json(400, {'error': 'Invalid destination name'})
            return
        dst_abs = _resolve_safe('/' + '/'.join(quote(p) for p in parts), root)
        if dst_abs is None or dst_abs == root:
            self._send_json(400, {'error': 'Invalid destination path'})
            return
        if dst_abs == src_abs:
            rel_url = '/' + '/'.join(quote(p) for p in src_abs.relative_to(root).parts)
            self._send_json(200, {'renamed': True, 'path': rel_url})
            return
        if dst_abs.exists():
            self._send_json(409, {'error': 'A file or folder with that name already exists'})
            return
        try:
            dst_abs.parent.mkdir(parents=True, exist_ok=True)
            src_abs.rename(dst_abs)
        except OSError as exc:
            self._send_json(500, {'error': str(exc)})
            return
        rel_url = '/' + '/'.join(quote(p) for p in dst_abs.relative_to(root).parts)
        self._send_json(200, {'renamed': True, 'path': rel_url})

    def _handle_other(self):
        self._send_text(405, 'Method not allowed', {'Allow': 'GET, HEAD, POST'})

    def __getattr__(self, name):
        if name.startswith('do_'):
            return self._handle_other
        raise AttributeError(name)

    def _handle(self):
        raw_path = urlsplit(self.path).path or '/'
        if raw_path == '/favicon.ico':
            self.send_response(204)
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        if raw_path == '/info':
            self._send_json(200, {
                'title': 'Media Downloader',
                'queue_enabled': getattr(self.server, 'on_enqueue', None) is not None,
                'queue_control': getattr(self.server, 'get_queue_status', None) is not None,
                'pin_required': bool(self.server.get_pin()),
                'version': 3,
            })
            return
        if raw_path == '/queue':
            if not self._authorized():
                self._send_json(403, {'error': 'Invalid PIN'})
                return
            getter = getattr(self.server, 'get_queue_status', None)
            if getter is None:
                self._send_json(503, {'error': 'Queue unavailable in CLI server mode'})
                return
            self._send_json(200, getter())
            return

        root = self.server.get_root()
        if not root.is_dir():
            self._send_text(404, 'Save folder not found')
            return

        abs_path = _resolve_safe(raw_path, root)
        if abs_path is None:
            self._send_text(400, 'Bad path')
            return

        try:
            if abs_path.is_dir():
                self._serve_dir(abs_path, raw_path, root)
            elif abs_path.is_file():
                self._serve_file(abs_path)
            else:
                self._send_text(404, 'Not found')
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass
        except PermissionError:
            self._send_text(403, 'Not allowed')
        except FileNotFoundError:
            self._send_text(404, 'Not found')

    def _serve_dir(self, abs_path, raw_path, root):
        if not raw_path.endswith('/'):
            self.send_response(301)
            self.send_header('Location', raw_path + '/')
            self.send_header('Content-Length', '0')
            self.end_headers()
            return

        dirs, files = [], []
        for entry in abs_path.iterdir():
            if entry.is_dir():
                dirs.append(entry.name)
            elif entry.is_file():
                try:
                    st = entry.stat()
                    files.append((entry.name, st.st_size, int(st.st_mtime)))
                except OSError:
                    files.append((entry.name, 0, 0))
        dirs.sort(key=str.lower)
        files.sort(key=lambda item: item[0].lower())
        total = sum(size for _, size, _ in files)
        rel = abs_path.relative_to(root)
        parts = list(rel.parts) if str(rel) != '.' else []

        query = parse_qs(urlsplit(self.path).query)
        if query.get('json') == ['1']:
            base = '/' + '/'.join(quote(p) for p in parts)
            if base != '/':
                base += '/'
            data = {
                'title': parts[-1] if parts else 'Saved Videos',
                'path': base,
                'dirs': [{'name': d, 'path': base + quote(d) + '/'} for d in dirs],
                'files': [{
                    'name': name,
                    'path': base + quote(name),
                    'size': size,
                    'mtime': mtime,
                    'video': TYPES.get(Path(name).suffix.lower(), '').startswith('video/'),
                } for name, size, mtime in files],
            }
            payload = json.dumps(data, ensure_ascii=False).encode('utf-8')
            self.send_response(200)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Content-Length', str(len(payload)))
            self.send_header('Cache-Control', 'no-cache')
            self.send_header('X-Media-Server', 'gofile-downloads')
            self.end_headers()
            if self.command != 'HEAD':
                self.wfile.write(payload)
            return

        payload = _render_listing(parts, dirs, [(n, s) for n, s, _ in files], total).encode('utf-8')
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(payload)))
        self.send_header('Cache-Control', 'no-cache')
        self.send_header('X-Media-Server', 'gofile-downloads')
        self.end_headers()
        if self.command != 'HEAD':
            self.wfile.write(payload)

    def _serve_file(self, abs_path):
        query = parse_qs(urlsplit(self.path).query)
        if query.get('thumb') == ['1']:
            thumb = _make_thumb(abs_path)
            if not thumb:
                self._send_text(404, 'No thumbnail')
                return
            data = thumb.read_bytes()
            self.send_response(200)
            self.send_header('Content-Type', 'image/jpeg')
            self.send_header('Content-Length', str(len(data)))
            self.send_header('Cache-Control', 'max-age=86400')
            self.end_headers()
            if self.command != 'HEAD':
                self.wfile.write(data)
            return
        size = abs_path.stat().st_size
        ctype = TYPES.get(abs_path.suffix.lower(), 'application/octet-stream')
        range_hdr = (self.headers.get('Range') or '').strip()
        match = RANGE_RE.match(range_hdr)
        asked = bool(match) and not (match.group(1) == '' and match.group(2) == '')
        start, end = 0, size - 1

        if asked:
            if size == 0:
                self.send_response(416)
                self.send_header('Accept-Ranges', 'bytes')
                self.send_header('Content-Range', 'bytes */0')
                self.send_header('Content-Length', '0')
                self.end_headers()
                return
            g1, g2 = match.group(1), match.group(2)
            start = max(0, size - int(g2)) if g1 == '' else int(g1)
            end = size - 1 if (g1 == '' or g2 == '') else min(int(g2), size - 1)
            if start >= size or start > end:
                self.send_response(416)
                self.send_header('Accept-Ranges', 'bytes')
                self.send_header('Content-Range', f'bytes */{size}')
                self.send_header('Content-Length', '0')
                self.end_headers()
                return

        length = 0 if size == 0 else (end - start + 1)
        self.send_response(206 if asked else 200)
        self.send_header('Content-Type', ctype)
        self.send_header('Accept-Ranges', 'bytes')
        self.send_header('Cache-Control', 'no-cache')
        if asked:
            self.send_header('Content-Range', f'bytes {start}-{end}/{size}')
        self.send_header('Content-Length', str(length))
        self.end_headers()
        if self.command == 'HEAD' or length == 0:
            return

        remaining = length
        with abs_path.open('rb') as handle:
            handle.seek(start)
            while remaining > 0:
                chunk = handle.read(min(CHUNK_SIZE, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)


class MediaServer:
    """In-process LAN media server lifecycle wrapper."""

    def __init__(self, root_dir, port=8080, pin=None, on_enqueue=None,
                 get_queue_status=None, on_queue_action=None):
        self.root_dir = Path(root_dir).resolve()
        self.httpd = _MediaHTTPServer(
            ('0.0.0.0', int(port)), self.root_dir, pin=pin,
            on_enqueue=on_enqueue,
            get_queue_status=get_queue_status,
            on_queue_action=on_queue_action)
        self.port = self.httpd.server_address[1]
        self._thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self._stopped = False

    def set_pin(self, pin):
        self.httpd.set_pin(pin)

    def start(self):
        self._thread.start()
        return self

    def alive(self):
        return not self._stopped and self._thread.is_alive()

    def set_root(self, root_dir):
        self.root_dir = Path(root_dir).resolve()
        self.httpd.set_root(self.root_dir)

    def stop(self):
        if self._stopped:
            return
        self._stopped = True
        try:
            self.httpd.shutdown()
        finally:
            self.httpd.server_close()
            self._thread.join(timeout=2)
