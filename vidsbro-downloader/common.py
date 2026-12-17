"""Shared helpers for the vidsbro/vidrible downloader scripts, GUI and .exe."""

import getpass
import hashlib
import html
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime
from pathlib import Path
from urllib.parse import urlparse

from gofile import (
    GoFileError, GoFilePasswordRequired, download_gofile, is_gofile_url,
    is_within, sanitize_name)

FROZEN = getattr(sys, 'frozen', False)
if FROZEN:
    # PyInstaller: the exe is in APP_DIR, bundled data is in RESOURCE_DIR.
    APP_DIR = Path(sys.executable).resolve().parent
    RESOURCE_DIR = Path(getattr(sys, '_MEIPASS', APP_DIR))
else:
    APP_DIR = Path(__file__).resolve().parent
    RESOURCE_DIR = APP_DIR
SCRIPT_DIR = APP_DIR

# yt-dlp looks inside each child folder of this path for a yt_dlp_plugins package.
PLUGIN_DIR = RESOURCE_DIR / 'plugins'
# Default folder matches serve-media.mjs; falls back to ~/Downloads/MediaDownloader on new machines.
_LEGACY_OUTPUT_DIR = Path.home() / 'Documents' / 'GoFileDownloader' / 'Downloads'
DEFAULT_OUTPUT_DIR = (
    _LEGACY_OUTPUT_DIR if _LEGACY_OUTPUT_DIR.exists()
    else (Path.home() / 'Downloads' / 'MediaDownloader'))
LOG_FILE = APP_DIR / 'session_log.txt'
OUTPUT_TEMPLATE = '%(title)s [%(id)s].%(ext)s'
ALLOWED_HOSTS = ('vidsbro.com', 'vidrible.com', 'tribunvideo.com')
_VIDSBRO_ID_RE = re.compile(r'[A-Za-z0-9]+')
_VIDSBRO_RETRY_STATUSES = (429, 500, 502, 503, 504)
VIDSBRO_WORKERS = 4


class VidsbroFolderError(Exception):
    """A vidsbro folder download failed. The message is safe to show to the user."""


class VidsbroCancelled(VidsbroFolderError):
    """The user cancelled a vidsbro folder download."""

WINDOW_TITLE = 'Media Downloader'
APP_VERSION = '0.2.0-alpha'
GITHUB_RELEASES_API = 'https://api.github.com/repos/dripdropfromablock/lan-media-suite/releases?per_page=10'
_TRUSTED_UPDATE_HOSTS = frozenset({
    'api.github.com',
    'github.com',
    'release-assets.githubusercontent.com',
    'objects.githubusercontent.com',
    'github-releases.githubusercontent.com',
})
_SEMVER_RE = re.compile(r'^\s*v?(\d+(?:\.\d+)*)(?:-([A-Za-z0-9.]+))?')

# Saved user settings and download history (per Windows user).
CONFIG_DIR = Path(os.environ.get('APPDATA') or Path.home()) / 'VidsbroDownloader'
SETTINGS_FILE = CONFIG_DIR / 'settings.json'
HISTORY_FILE = CONFIG_DIR / 'history.json'
QUEUE_FILE = CONFIG_DIR / 'queue.json'
HISTORY_LIMIT = 100

_plugins_loaded = False


def _parse_vidsbro_url(url):
    try:
        parsed = urlparse((url or '').strip())
    except ValueError:
        return None
    if parsed.scheme.lower() not in ('http', 'https'):
        return None
    host = (parsed.hostname or '').lower()
    if not any(host == name or host.endswith('.' + name) for name in ALLOWED_HOSTS):
        return None
    parts = [part for part in parsed.path.split('/') if part]
    if len(parts) == 2 and parts[0].lower() in ('d', 'e', 'f') and _VIDSBRO_ID_RE.fullmatch(parts[1]):
        return parts[0].lower(), parts[1]
    return None


def is_supported_url(url):
    return _parse_vidsbro_url(url) is not None


def is_vidsbro_folder_url(url):
    parsed = _parse_vidsbro_url(url)
    return parsed is not None and parsed[0] == 'f'


def is_valid_url(url):
    return is_supported_url(url) or is_gofile_url(url)


def _read_json(path, default):
    try:
        return json.loads(Path(path).read_text(encoding='utf-8'))
    except (OSError, ValueError):
        return default


def _write_json(path, data):
    try:
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(path.suffix + '.tmp')
        tmp.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding='utf-8')
        tmp.replace(path)
    except OSError:
        pass


def load_settings():
    data = _read_json(SETTINGS_FILE, {})
    return data if isinstance(data, dict) else {}


def save_settings(settings):
    _write_json(SETTINGS_FILE, settings)


def load_history():
    data = _read_json(HISTORY_FILE, [])
    return data if isinstance(data, list) else []


def add_history(entry):
    history = load_history()
    history.insert(0, entry)
    _write_json(HISTORY_FILE, history[:HISTORY_LIMIT])


def load_queue():
    data = _read_json(QUEUE_FILE, [])
    if not isinstance(data, list):
        return []
    out = []
    for item in data:
        if isinstance(item, str) and is_valid_url(item):
            out.append({'url': item, 'subfolder': ''})
        elif isinstance(item, dict) and is_valid_url(item.get('url', '')):
            out.append({'url': item['url'].strip(), 'subfolder': str(item.get('subfolder') or '').strip()})
    return out


def save_queue(items):
    clean = []
    for item in items:
        url = (item.get('url') if isinstance(item, dict) else str(item or '')).strip()
        if not is_valid_url(url):
            continue
        sub = str(item.get('subfolder') or '').strip() if isinstance(item, dict) else ''
        clean.append({'url': url, 'subfolder': sub})
    _write_json(QUEUE_FILE, clean)


def resolve_subfolder(output_dir, subfolder=''):
    root = Path(output_dir).resolve()
    raw = str(subfolder or '').replace('\\', '/').strip('/ ')
    if not raw:
        return root
    parts = [sanitize_name(part) for part in raw.split('/') if part.strip() not in ('', '.', '..')]
    if not parts:
        return root
    target = (root / Path(*parts)).resolve()
    return target if is_within(target, root) else root


def already_downloaded(url, output_dir):
    """Return an existing file/folder Path if this single video or GoFile id already exists."""
    target_dir = Path(output_dir)
    parsed = _parse_vidsbro_url(url)
    if parsed:
        kind, vid = parsed
        if kind == 'f':
            return None  # folders skip existing IDs file-by-file during download
        if target_dir.is_dir():
            for entry in target_dir.iterdir():
                if entry.is_file() and f'[{vid}]' in entry.name and not entry.name.lower().endswith(('.part', '.ytdl')):
                    return entry
        for item in load_history():
            if item.get('status') == 'saved' and item.get('url') == url and item.get('path'):
                p = Path(item['path'])
                if p.exists():
                    return p
        return None
    cid = None
    if is_gofile_url(url):
        from gofile import get_content_id
        cid = get_content_id(url)
    if cid:
        cdir = target_dir / cid
        if cdir.is_dir() and any(cdir.iterdir()):
            return cdir
        for item in load_history():
            if item.get('status') == 'saved' and item.get('url') == url and item.get('path'):
                p = Path(item['path'])
                if p.exists():
                    return p
    return None


def get_output_dir(custom_path=None):
    if custom_path:
        return Path(custom_path).expanduser().resolve() / 'Downloads'
    saved = load_settings().get('save_dir')
    if saved:
        return Path(saved)
    return DEFAULT_OUTPUT_DIR


def find_project_file(name):
    """Find a file next to the scripts or next to the exe's dist folder."""
    base = APP_DIR
    for _ in range(4):
        candidate = base / name
        if candidate.exists():
            return candidate
        base = base.parent
    return None


def get_lan_ip():
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(('8.8.8.8', 80))  # no packet is sent
            return sock.getsockname()[0]
    except OSError:
        try:
            for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
                ip = info[4][0]
                if not ip.startswith('127.') and not ip.startswith('169.254.'):
                    return ip
        except OSError:
            pass
    return '127.0.0.1'


def notify(title, message, launch=''):
    """Show a Windows toast notification. Failures are ignored."""
    try:
        from winotify import Notification

        def safe(text):
            return str(text).replace(']]>', ']] >')

        kwargs = {'app_id': 'Media Downloader', 'title': safe(title),
                  'msg': safe(message), 'duration': 'short'}
        if launch:
            try:
                kwargs['launch'] = Path(launch).resolve().as_uri()
            except Exception:
                kwargs['launch'] = str(launch).replace('\\', '/')
        Notification(**kwargs).show()
    except Exception:
        pass


def yt_dlp_bundled_version():
    try:
        from yt_dlp.version import __version__
        return __version__
    except Exception:
        return None


def latest_yt_dlp_version():
    try:
        import requests
        response = requests.get('https://pypi.org/pypi/yt-dlp/json', timeout=5)
        return str(response.json()['info']['version'])
    except Exception:
        return None


def version_tuple(version):
    parts = []
    for piece in str(version).split('.'):
        digits = ''
        for char in piece:
            if not char.isdigit():
                break
            digits += char
        parts.append(int(digits) if digits else 0)
    return tuple(parts)


def log_failure(url, reason='download failed'):
    with LOG_FILE.open('a', encoding='utf-8') as f:
        f.write(f'{datetime.now():%Y-%m-%d %H:%M:%S}  FAILED  {url}  ({reason})\n')


def _load_plugin():
    global _plugins_loaded
    if _plugins_loaded:
        return
    import yt_dlp.extractor  # noqa: F401  (registers the extractor plugin slot)
    from yt_dlp.globals import plugin_dirs
    from yt_dlp.plugins import load_all_plugins
    plugin_dirs.value = [str(PLUGIN_DIR)]
    load_all_plugins()
    _plugins_loaded = True


def download_url(url, output_dir, progress_hooks=None, logger=None, cancel_event=None, ratelimit=None):
    """Download one video with yt-dlp and the local plugin. Returns True on success.

    progress_hooks: optional list of yt-dlp progress hook functions.
    logger: optional yt-dlp logger object. When given, console output is turned off.
    cancel_event: optional threading.Event; when set, stops the download
    (False is returned and the progress hook raises KeyboardInterrupt).
    """
    from yt_dlp import YoutubeDL
    from yt_dlp.utils import DownloadError

    _load_plugin()
    output_dir = Path(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)
    params = {
        'outtmpl': {'default': (output_dir / OUTPUT_TEMPLATE).as_posix()},
        'noplaylist': True,
    }
    if ratelimit and int(ratelimit) > 0:
        params['ratelimit'] = int(ratelimit)
    hooks = list(progress_hooks or [])
    if cancel_event is not None:
        def cancel_hook(_d):
            if cancel_event.is_set():
                raise KeyboardInterrupt
        hooks.append(cancel_hook)
    if hooks:
        params['progress_hooks'] = hooks
    if logger is not None:
        params.update({'logger': logger, 'quiet': True, 'noprogress': True})
    try:
        with YoutubeDL(params) as ydl:
            ydl.download([url])
    except DownloadError:
        return False
    except KeyboardInterrupt:
        if cancel_event is not None and cancel_event.is_set():
            return False
        raise
    return True


def _safe_folder_name(title, folder_id):
    suffix = f' [{folder_id}]'
    base = sanitize_name(title)
    max_bytes = max(16, 240 - len(suffix.encode('utf-8')))
    while len(base.encode('utf-8')) > max_bytes:
        base = base[:-1]
    base = base.rstrip(' .') or folder_id
    return f'{base}{suffix}'


def _parse_vidsbro_folder_page(text, folder_id):
    title_m = re.search(
        r'<h1\b[^>]*class=["\'][^"\']*\bdrive-title\b[^"\']*["\'][^>]*>(.*?)</h1>',
        text, re.S | re.I)
    title = html.unescape(re.sub(r'<[^>]+>', '', title_m.group(1))).strip() if title_m else folder_id
    title = title or folder_id

    subfolders = []
    frow = re.search(
        r'<div\b[^>]*class=["\'][^"\']*\bfolder-row\b[^"\']*["\'][^>]*>(.*?)</section>',
        text, re.S | re.I)
    if frow:
        for anchor in re.finditer(r'<a\b([^>]*)>(.*?)</a>', frow.group(1), re.S | re.I):
            attrs, body = anchor.group(1), anchor.group(2)
            cls_m = re.search(r'class=["\']([^"\']*)["\']', attrs, re.I)
            href_m = re.search(r'href=["\']/f/([A-Za-z0-9]+)["\']', attrs, re.I)
            if not href_m:
                continue
            cls = cls_m.group(1).split() if cls_m else []
            if 'folder-chip' in cls and 'back-btn' not in cls:
                name = html.unescape(re.sub(r'<[^>]+>', '', body)).strip() or href_m.group(1)
                subfolders.append((href_m.group(1), name))

    videos = list(dict.fromkeys(
        re.findall(r'<a\b[^>]*href=["\']/(?:d|e)/([A-Za-z0-9]+)["\']', text, re.I)))
    pages = [int(p) for p in re.findall(
        rf'href=["\']/f/{re.escape(folder_id)}\?p=(\d+)["\']', text, re.I)]
    return title, subfolders, videos, (max(pages) if pages else 1)


def _fetch_vidsbro_folder_page(session, folder_id, page=1, cancel_event=None):
    import requests

    url = f'https://vidsbro.com/f/{folder_id}' + (f'?p={page}' if page > 1 else '')
    for attempt in range(3):
        if cancel_event is not None and cancel_event.is_set():
            raise VidsbroCancelled('Cancelled.')
        try:
            resp = session.get(url, timeout=(10, 20))
        except requests.RequestException as exc:
            if attempt == 2:
                raise VidsbroFolderError(f'Could not load folder: {exc}') from exc
            if cancel_event is not None:
                if cancel_event.wait(1.5):
                    raise VidsbroCancelled('Cancelled.')
            else:
                time.sleep(1.5)
            continue
        if resp.url.rstrip('/').endswith('/404') or 'Page no longer exists' in resp.text:
            raise VidsbroFolderError('This folder was removed or does not exist.')
        if resp.status_code in _VIDSBRO_RETRY_STATUSES and attempt < 2:
            if cancel_event is not None:
                if cancel_event.wait(1.5):
                    raise VidsbroCancelled('Cancelled.')
            else:
                time.sleep(1.5)
            continue
        if resp.status_code != 200:
            raise VidsbroFolderError(f'Could not load folder (HTTP {resp.status_code}).')
        return resp.text
    raise VidsbroFolderError('Could not load folder.')


def _collect_vidsbro_folder(root_id, output_dir, on_progress=None, cancel_event=None):
    import requests

    root_out = Path(output_dir).resolve()
    items = []  # list of (target_dir, video_id)
    visited = set()
    pending = [(root_id, None, None)]
    root_dir = None
    root_title = root_id

    local_state = threading.local()
    sessions = []
    sess_lock = threading.Lock()

    def get_session():
        sess = getattr(local_state, 'session', None)
        if sess is None:
            sess = requests.Session()
            sess.headers.update({'User-Agent': 'Mozilla/5.0'})
            local_state.session = sess
            with sess_lock:
                sessions.append(sess)
        return sess

    try:
        while pending:
            fid, parent_dir, fallback_name = pending.pop(0)
            if fid in visited:
                continue
            visited.add(fid)

            if on_progress is not None:
                on_progress({'status': 'scanning', 'page': 1, 'pages_total': 1})
            page_html = _fetch_vidsbro_folder_page(get_session(), fid, 1, cancel_event)
            title, subfolders, videos, max_page = _parse_vidsbro_folder_page(page_html, fid)
            folder_name = _safe_folder_name(title or fallback_name or fid, fid)

            if parent_dir is None:
                root_title = title or fid
                folder_dir = root_dir = (root_out / folder_name).resolve()
                if not is_within(folder_dir, root_out):
                    raise VidsbroFolderError('Invalid folder name.')
            else:
                folder_dir = (parent_dir / folder_name).resolve()
                if not is_within(folder_dir, root_dir):
                    raise VidsbroFolderError('Invalid subfolder name.')

            seen_here = set()
            for vid in videos:
                if vid not in seen_here:
                    seen_here.add(vid)
                    items.append((folder_dir, vid))

            next_start = 2
            while next_start <= max_page:
                if cancel_event is not None and cancel_event.is_set():
                    raise VidsbroCancelled('Cancelled.')
                batch_end = max_page
                pages_to_fetch = list(range(next_start, batch_end + 1))
                page_results = {}
                done_pages = next_start - 1

                def fetch_one(p):
                    html_text = _fetch_vidsbro_folder_page(get_session(), fid, p, cancel_event)
                    return p, _parse_vidsbro_folder_page(html_text, fid)

                workers = min(VIDSBRO_WORKERS, len(pages_to_fetch))
                with ThreadPoolExecutor(max_workers=workers) as pool:
                    futures = [pool.submit(fetch_one, p) for p in pages_to_fetch]
                    try:
                        for fut in as_completed(futures):
                            if cancel_event is not None and cancel_event.is_set():
                                for f in futures:
                                    f.cancel()
                                raise VidsbroCancelled('Cancelled.')
                            p_num, parsed_page = fut.result()
                            page_results[p_num] = parsed_page
                            done_pages += 1
                            if parsed_page[3] > max_page:
                                max_page = parsed_page[3]
                            if on_progress is not None:
                                on_progress({
                                    'status': 'scanning',
                                    'page': min(done_pages, max_page),
                                    'pages_total': max_page,
                                })
                    except Exception:
                        for f in futures:
                            f.cancel()
                        raise

                for p_num in pages_to_fetch:
                    _, more_subs, more_vids, _ = page_results[p_num]
                    for vid in more_vids:
                        if vid not in seen_here:
                            seen_here.add(vid)
                            items.append((folder_dir, vid))
                    for sub_id, sub_name in more_subs:
                        if sub_id not in visited:
                            pending.append((sub_id, folder_dir, sub_name))
                next_start = batch_end + 1

            for sub_id, sub_name in subfolders:
                if sub_id not in visited:
                    pending.append((sub_id, folder_dir, sub_name))
    finally:
        for sess in sessions:
            try:
                sess.close()
            except Exception:
                pass

    if not items:
        raise VidsbroFolderError('This folder has no videos.')
    return root_title, root_dir, items


def _existing_video_ids(folder_dir):
    found = set()
    if not folder_dir.is_dir():
        return found
    for entry in folder_dir.iterdir():
        if entry.is_file() and not entry.name.lower().endswith(('.part', '.ytdl')):
            match = re.search(r'\[([A-Za-z0-9]+)\]\.[^.]+$', entry.name)
            if match:
                found.add(match.group(1))
    return found


def _cleanup_part_files(paths):
    for value in paths:
        try:
            path = Path(value)
            if path.name.lower().endswith(('.part', '.ytdl')):
                path.unlink(missing_ok=True)
        except OSError:
            pass


class _QuietFolderLogger:
    def __init__(self):
        self.errors = []

    def debug(self, msg):
        pass

    def info(self, msg):
        pass

    def warning(self, msg):
        pass

    def error(self, msg):
        self.errors.append(str(msg))


def download_vidsbro_folder(url, output_dir, on_progress=None, cancel_event=None, quiet=True, ratelimit=None):
    """Download every video (including pagination/subfolders) from a vidsbro /f/<id> folder."""
    from yt_dlp import YoutubeDL
    from yt_dlp.utils import DownloadError

    parsed = _parse_vidsbro_url(url)
    if not parsed or parsed[0] != 'f':
        raise VidsbroFolderError('Not a vidsbro folder link.')
    root_id = parsed[1]

    _load_plugin()
    root_title, root_dir, items = _collect_vidsbro_folder(
        root_id, output_dir, on_progress=on_progress, cancel_event=cancel_event)

    total = len(items)
    existing_by_dir = {}
    todo = []
    skipped = 0
    for target_dir, vid in items:
        if target_dir not in existing_by_dir:
            existing_by_dir[target_dir] = _existing_video_ids(target_dir)
        if vid in existing_by_dir[target_dir]:
            skipped += 1
        else:
            todo.append((target_dir, vid))

    if not todo:
        return {
            'folder_id': root_id, 'title': root_title, 'path': str(root_dir),
            'count': 0, 'skipped': skipped, 'failed': 0, 'total': total, 'error': '',
        }

    for target_dir in {d for d, _ in todo}:
        target_dir.mkdir(parents=True, exist_ok=True)

    lock = threading.Lock()
    state = {
        'saved': 0, 'failed': 0, 'first_error': '',
        'in_flight': {},  # vid -> (frac, speed)
        'partials': set(), 'last_emit': 0.0,
    }
    thread_local = threading.local()
    all_ydls = []

    def emit_progress(force=False):
        if on_progress is None:
            return
        now = time.monotonic()
        with lock:
            if not force and now - state['last_emit'] < 0.1:
                return
            state['last_emit'] = now
            completed = skipped + state['saved'] + state['failed']
            active = state['in_flight']
            active_frac = sum(frac for frac, _ in active.values())
            overall = min(100.0, (completed + active_frac) / total * 100)
            total_speed = sum(sp for _, sp in active.values() if sp)
            files_done = min(total, completed + (1 if active else 0))
            avg_file_pct = (active_frac / len(active) * 100) if active else 100.0
        on_progress({
            'status': 'downloading',
            'files_done': files_done,
            'files_total': total,
            'downloaded_bytes': 0,
            'total_bytes': 0,
            'file_percent': avg_file_pct,
            'overall_percent': overall,
            'speed': total_speed or None,
        })

    workers = min(VIDSBRO_WORKERS, len(todo))

    def get_worker_ydl(target_dir):
        ydls = getattr(thread_local, 'ydls', None)
        if ydls is None:
            ydls = thread_local.ydls = {}
        entry = ydls.get(target_dir)
        if entry is not None:
            return entry

        logger = _QuietFolderLogger() if quiet else None

        def hook(d):
            if cancel_event is not None and cancel_event.is_set():
                raise KeyboardInterrupt
            vid = getattr(thread_local, 'current_vid', None)
            local_parts = getattr(thread_local, 'partials', None)
            with lock:
                for key in ('tmpfilename', 'filename'):
                    val = d.get(key)
                    if val:
                        state['partials'].add(val)
                        if local_parts is not None:
                            local_parts.add(val)
                info = d.get('info_dict') or {}
                for key in ('filepath', '_filename'):
                    val = info.get(key)
                    if val:
                        state['partials'].add(val)
                        if local_parts is not None:
                            local_parts.add(val)
                if d.get('status') == 'downloading' and vid is not None:
                    got = d.get('downloaded_bytes') or 0
                    tot = d.get('total_bytes') or d.get('total_bytes_estimate') or 0
                    frac = min(1.0, got / tot) if tot > 0 else 0.0
                    state['in_flight'][vid] = (frac, d.get('speed') or 0.0)
            if d.get('status') == 'downloading':
                emit_progress()

        params = {
            'outtmpl': {'default': (target_dir / OUTPUT_TEMPLATE).as_posix()},
            'noplaylist': True,
            'progress_hooks': [hook],
        }
        if ratelimit and int(ratelimit) > 0:
            params['ratelimit'] = max(64 * 1024, int(ratelimit) // max(1, workers))
        if logger is not None:
            params.update({'logger': logger, 'quiet': True, 'noprogress': True})
        ydl = YoutubeDL(params)
        ydl.__enter__()
        with lock:
            all_ydls.append(ydl)
        ydls[target_dir] = (ydl, logger)
        return ydls[target_dir]

    def download_one(item):
        target_dir, vid = item
        if cancel_event is not None and cancel_event.is_set():
            raise VidsbroCancelled('Cancelled.')
        ydl, logger = get_worker_ydl(target_dir)
        thread_local.current_vid = vid
        local_parts = thread_local.partials = set()
        video_url = f'https://vidsbro.com/d/{vid}'

        with lock:
            state['in_flight'][vid] = (0.0, 0.0)
        emit_progress(force=True)

        try:
            for attempt in range(2):
                if cancel_event is not None and cancel_event.is_set():
                    raise VidsbroCancelled('Cancelled.')
                if logger is not None:
                    logger.errors.clear()
                try:
                    ydl.download([video_url])
                    with lock:
                        state['saved'] += 1
                    return
                except DownloadError as exc:
                    if cancel_event is not None and cancel_event.is_set():
                        raise VidsbroCancelled('Cancelled.') from exc
                    reason = (logger.errors[-1] if (logger and logger.errors) else str(exc)) or 'download failed'
                    if attempt == 0 and ('429' in reason or 'too many' in reason.lower()):
                        _cleanup_part_files(local_parts)
                        local_parts.clear()
                        if cancel_event is not None:
                            if cancel_event.wait(2.0):
                                raise VidsbroCancelled('Cancelled.') from exc
                        else:
                            time.sleep(2.0)
                        continue
                    with lock:
                        if not state['first_error']:
                            state['first_error'] = reason
                        state['failed'] += 1
                    log_failure(video_url, reason[:80])
                    _cleanup_part_files(local_parts)
                    return
                except KeyboardInterrupt:
                    _cleanup_part_files(local_parts)
                    if cancel_event is not None and cancel_event.is_set():
                        raise VidsbroCancelled('Cancelled.')
                    raise
        finally:
            with lock:
                state['in_flight'].pop(vid, None)
                if not (cancel_event is not None and cancel_event.is_set()):
                    state['partials'].difference_update(local_parts)
            emit_progress(force=True)

    try:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            futures = [pool.submit(download_one, item) for item in todo]
            for fut in as_completed(futures):
                fut.result()
    finally:
        for ydl in all_ydls:
            try:
                ydl.__exit__(None, None, None)
            except Exception:
                pass
        if cancel_event is not None and cancel_event.is_set():
            _cleanup_part_files(state['partials'])

    if cancel_event is not None and cancel_event.is_set():
        raise VidsbroCancelled('Cancelled.')

    if state['saved'] == 0 and skipped == 0 and state['failed'] > 0:
        raise VidsbroFolderError(state['first_error'] or 'Folder download failed.')

    return {
        'folder_id': root_id, 'title': root_title, 'path': str(root_dir),
        'count': state['saved'], 'skipped': skipped, 'failed': state['failed'],
        'total': total, 'error': state['first_error'],
    }


def download_any(url, output_dir):
    """Download a vidsbro/vidrible/tribunvideo video/folder or a GoFile link. Returns True on success."""
    if is_vidsbro_folder_url(url):
        shown = {'done': 0}

        def on_progress(info):
            if info.get('status') == 'scanning':
                print(f"Reading folder... page {info['page']}/{info['pages_total']}", flush=True)
                return
            done = info.get('files_done', 0)
            if done and done != shown['done']:
                shown['done'] = done
                print(f"Files: {done}/{info['files_total']}", flush=True)

        try:
            result = download_vidsbro_folder(url, output_dir, on_progress=on_progress, quiet=False)
        except VidsbroFolderError as exc:
            print(exc)
            return False
        extra = []
        if result['skipped']:
            extra.append(f"{result['skipped']} already existed")
        if result['failed']:
            extra.append(f"{result['failed']} failed")
        note = f" ({', '.join(extra)})" if extra else ''
        print(f"Saved {result['count']} video(s) to: {result['path']}{note}")
        return result['failed'] == 0 or (result['count'] + result['skipped']) > 0
    if not is_gofile_url(url):
        return download_url(url, output_dir)
    password = None
    shown = {'done': 0}

    def on_progress(info):
        done = info['files_done']
        if done and done != shown['done']:
            shown['done'] = done
            print(f"Files downloaded: {done}/{info['files_total']}", flush=True)

    while True:
        try:
            result = download_gofile(url, output_dir, password=password,
                                     on_progress=on_progress)
        except GoFilePasswordRequired as exc:
            print(exc)
            if not sys.stdin or not sys.stdin.isatty():
                print('Run this in a terminal to enter the password.')
                return False
            try:
                password = getpass.getpass('Password: ')
            except EOFError:
                print()
                return False
            if not password:
                print('No password given.')
                return False
            continue
        except GoFileError as exc:
            print(exc)
            return False
        break
    if result['count'] == 1 and result.get('name'):
        print(f"Saved: {result['name']}")
    else:
        print(f"Saved {result['count']} files to: {Path(output_dir) / result['content_id']}")
    return True


def parse_semver(version):
    """Parse semver tags such as v0.2.0-alpha into a comparable tuple."""
    match = _SEMVER_RE.match(str(version or ''))
    if not match:
        return ((0, 0, 0), 0, '')
    nums = tuple(int(p) for p in match.group(1).split('.'))
    nums = (nums + (0, 0, 0))[:3]
    pre = (match.group(2) or '').lower()
    # Stable release (no prerelease suffix) sorts newer than prerelease of same triple.
    return (nums, 0 if pre else 1, pre)


def is_newer_version(candidate, current=APP_VERSION):
    return parse_semver(candidate) > parse_semver(current)


def _trusted_https_url(raw_url):
    parsed = urlparse(str(raw_url or '').strip())
    return parsed.scheme == 'https' and (parsed.hostname or '').lower() in _TRUSTED_UPDATE_HOSTS


def pick_latest_app_release(releases, current_version=APP_VERSION):
    """Select the newest non-draft GitHub release containing a Windows .exe asset."""
    best = None
    best_ver = parse_semver(current_version)
    for rel in releases or ():
        if not isinstance(rel, dict) or rel.get('draft'):
            continue
        tag = str(rel.get('tag_name') or '').strip()
        ver = parse_semver(tag)
        if ver <= best_ver:
            continue
        assets = rel.get('assets') or ()
        exe_asset = None
        for asset in assets:
            if not isinstance(asset, dict):
                continue
            name = str(asset.get('name') or '')
            if not name.lower().endswith('.exe'):
                continue
            if exe_asset is None or 'vidsbro' in name.lower():
                exe_asset = asset
        if not exe_asset:
            continue
        dl_url = str(exe_asset.get('browser_download_url') or '')
        if not _trusted_https_url(dl_url):
            continue
        digest = str(exe_asset.get('digest') or '').strip().lower()
        sha256 = digest.split(':', 1)[1] if digest.startswith('sha256:') else None
        best_ver = ver
        best = {
            'tag': tag,
            'name': str(exe_asset.get('name') or 'VidsbroDownloader.exe'),
            'url': dl_url,
            'size': int(exe_asset.get('size') or 0),
            'sha256': sha256,
            'html_url': str(rel.get('html_url') or ''),
            'notes': str(rel.get('body') or ''),
        }
    return best


def fetch_latest_app_release(current_version=APP_VERSION, api_url=GITHUB_RELEASES_API):
    """Return update dict if a newer GitHub release exists, None if current, raises on network failure."""
    import requests
    if not _trusted_https_url(api_url):
        raise ValueError('Untrusted update URL')
    resp = requests.get(
        api_url, timeout=8,
        headers={'Accept': 'application/vnd.github+json', 'User-Agent': f'VidsbroDownloader/{current_version}'})
    resp.raise_for_status()
    return pick_latest_app_release(resp.json(), current_version=current_version)


def download_app_update(url, dest_path, expected_sha256=None, on_progress=None, cancel_event=None):
    """Stream an .exe release asset to dest_path, validating trusted redirects, PE header, and SHA-256."""
    import requests
    if not _trusted_https_url(url):
        raise ValueError('Untrusted download URL')
    dest = Path(dest_path)
    part = dest.with_suffix(dest.suffix + '.part')
    part.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    got = 0
    header = b''
    try:
        with requests.get(url, stream=True, timeout=15) as resp:
            for hop in (*resp.history, resp):
                if not _trusted_https_url(hop.url):
                    raise ValueError(f'Untrusted redirect: {hop.url}')
            resp.raise_for_status()
            total = int(resp.headers.get('Content-Length') or 0)
            with part.open('wb') as out:
                for chunk in resp.iter_content(chunk_size=65536):
                    if cancel_event is not None and cancel_event.is_set():
                        raise VidsbroCancelled('Cancelled')
                    if not chunk:
                        continue
                    if len(header) < 2:
                        header += chunk[:2 - len(header)]
                    digest.update(chunk)
                    out.write(chunk)
                    got += len(chunk)
                    if on_progress:
                        on_progress(got, total)
        if header[:2] != b'MZ':
            raise ValueError('Downloaded file is not a valid Windows executable')
        if expected_sha256 and digest.hexdigest().lower() != expected_sha256.lower():
            raise ValueError('Downloaded update checksum mismatch')
        part.replace(dest)
        return dest
    except Exception:
        part.unlink(missing_ok=True)
        raise


def launch_windows_self_update(new_exe, target_exe, pid=None):
    """Spawn a detached batch script that replaces target_exe after this PID exits and relaunches it."""
    pid = int(pid or os.getpid())
    script = Path(tempfile.gettempdir()) / f'vidsbro_self_update_{pid}.cmd'
    script.write_text(
        '@echo off\r\n'
        'setlocal\r\n'
        'for /l %%i in (1,1,40) do (\r\n'
        '  tasklist /FI "PID eq %VIDSBRO_PID%" 2>nul | find "%VIDSBRO_PID%" >nul\r\n'
        '  if errorlevel 1 goto swap\r\n'
        '  ping -n 2 127.0.0.1 >nul\r\n'
        ')\r\n'
        ':swap\r\n'
        'for /l %%j in (1,1,10) do (\r\n'
        '  move /Y "%VIDSBRO_NEW%" "%VIDSBRO_TARGET%" >nul 2>&1\r\n'
        '  if not errorlevel 1 goto run\r\n'
        '  ping -n 2 127.0.0.1 >nul\r\n'
        ')\r\n'
        'exit /b 1\r\n'
        ':run\r\n'
        'start "" "%VIDSBRO_TARGET%"\r\n'
        '(goto) 2>nul & del "%~f0"\r\n',
        encoding='ascii',
    )
    env = os.environ.copy()
    env['VIDSBRO_PID'] = str(pid)
    env['VIDSBRO_NEW'] = str(Path(new_exe).resolve())
    env['VIDSBRO_TARGET'] = str(Path(target_exe).resolve())
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0) | getattr(subprocess, 'DETACHED_PROCESS', 0)
    subprocess.Popen(
        ['cmd.exe', '/c', str(script)],
        env=env, close_fds=True, creationflags=flags)
    return script
