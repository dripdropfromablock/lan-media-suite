"""GoFile downloader: albums, folders, single files and password links.

Ported from the standalone GoFileDownloader project. Files are saved under
<output_dir>\\<content_id>\\<folder names>\\<file name>. Up to 3 files are
downloaded in parallel; files that already exist are skipped.
"""

import hashlib
import re
import threading
import time
import unicodedata
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urlencode, urlparse

import requests

GOFILE_API = 'https://api.gofile.io'
USER_AGENT = 'Mozilla/5.0'
LOCALE = 'en-US'
TOKEN_SECRET = '12af056dacea0b'
TOKEN_WINDOW_SEC = 14400
MAX_WORKERS = 3
MAX_ATTEMPTS = 3
RETRY_DELAY = 2.0
RETRY_STATUSES = (429, 500, 502, 503, 504)
MAX_NAME_BYTES = 250  # 255 minus the '.part' suffix used while downloading
CONTENT_ID_RE = re.compile(r'[A-Za-z0-9]+')
_INVALID_CHARS_RE = re.compile(r'[<>:"/\\|?*]')
_RESERVED_NAMES = {
    'CON', 'PRN', 'AUX', 'NUL',
    *(f'COM{i}' for i in range(1, 10)),
    *(f'LPT{i}' for i in range(1, 10)),
}

COMMON_HEADERS = {
    'User-Agent': USER_AGENT,
    'Accept-Encoding': 'gzip',
    'Accept': '*/*',
    'Connection': 'keep-alive',
}
EXTENDED_HEADERS = {
    **COMMON_HEADERS,
    'Sec-Fetch-Dest': 'empty',
    'Sec-Fetch-Mode': 'cors',
    'Sec-Fetch-Site': 'same-site',
    'Pragma': 'no-cache',
    'Cache-Control': 'no-cache',
}
# Same chunk sizes as the original downloader, chosen by file size.
CHUNK_THRESHOLDS = [
    (1 * 1024 * 1024, 8 * 1024),
    (10 * 1024 * 1024, 16 * 1024),
    (50 * 1024 * 1024, 64 * 1024),
    (100 * 1024 * 1024, 128 * 1024),
    (250 * 1024 * 1024, 256 * 1024),
]
LARGE_CHUNK_SIZE = 512 * 1024


class GoFileError(Exception):
    """A GoFile download failed. The message is safe to show to the user."""


class GoFilePasswordRequired(GoFileError):
    """The link needs a password, or the given password was wrong."""


class GoFileCancelled(GoFileError):
    """The user cancelled the download."""


# ----- links and names ------------------------------------------------------

def _parse_link(url):
    try:
        parsed = urlparse((url or '').strip())
    except ValueError:
        return None
    if parsed.scheme.lower() not in ('http', 'https'):
        return None
    if (parsed.hostname or '').lower() not in ('gofile.io', 'www.gofile.io'):
        return None
    parts = [part for part in parsed.path.split('/') if part]
    if len(parts) == 2 and parts[0] == 'd' and CONTENT_ID_RE.fullmatch(parts[1]):
        return parts[1]
    return None


def is_gofile_url(url):
    """Return True for links like https://gofile.io/d/<id> (www, query, slash ok)."""
    return _parse_link(url) is not None


def get_content_id(url):
    """Return the content id from a GoFile link, or None."""
    return _parse_link(url)


def sanitize_name(name):
    """Turn a file or folder name from the GoFile API into one safe Windows name."""
    name = ''.join(
        char for char in name if unicodedata.category(char) not in ('Cc', 'Cf'))
    name = _INVALID_CHARS_RE.sub('_', name).strip().rstrip('.').strip()
    if not name:
        name = '_'
    if name.split('.', 1)[0].upper() in _RESERVED_NAMES:
        name = '_' + name
    encoded = name.encode('utf-8')
    if len(encoded) > MAX_NAME_BYTES:
        name = encoded[:MAX_NAME_BYTES].decode('utf-8', errors='ignore')
        name = name.rstrip(' .') or '_'
    return name


def is_within(path, root):
    """Return True if path resolves to a location inside root."""
    return Path(path).resolve().is_relative_to(Path(root).resolve())


def _chunk_size(file_size):
    for threshold, chunk_size in CHUNK_THRESHOLDS:
        if file_size < threshold:
            return chunk_size
    return LARGE_CHUNK_SIZE


# ----- API ------------------------------------------------------------------

def _website_token(account_token):
    window = str(int(time.time()) // TOKEN_WINDOW_SEC)
    seed = f'{USER_AGENT}::{LOCALE}::{account_token}::{window}::{TOKEN_SECRET}'
    return hashlib.sha256(seed.encode()).hexdigest()


def _get_account_token(session):
    try:
        response = session.post(
            f'{GOFILE_API}/accounts', headers=COMMON_HEADERS, timeout=10)
        payload = response.json()
    except (requests.RequestException, ValueError) as exc:
        raise GoFileError('Could not reach GoFile. Check your internet connection.') from exc
    if not isinstance(payload, dict) or payload.get('status') != 'ok':
        raise GoFileError('GoFile account creation failed.')
    return payload['data']['token']


def _fetch_content(session, token, content_id, password_hash):
    password_given = password_hash is not None
    url = (
        f'{GOFILE_API}/contents/{content_id}'
        '?cache=true&sortField=createTime&sortDirection=1'
    )
    if password_hash:
        url += '&' + urlencode({'password': password_hash})
    headers = dict(EXTENDED_HEADERS)
    headers['Authorization'] = f'Bearer {token}'
    headers['X-Website-Token'] = _website_token(token)
    headers['X-BL'] = LOCALE
    try:
        response = session.get(url, headers=headers, timeout=10)
    except requests.RequestException as exc:
        raise GoFileError('Could not reach GoFile. Check your internet connection.') from exc
    try:
        payload = response.json()
    except ValueError as exc:
        raise GoFileError(
            f'GoFile returned an invalid reply (HTTP {response.status_code}).') from exc
    status = payload.get('status') if isinstance(payload, dict) else None
    if status != 'ok':
        if status in ('error-passwordRequired', 'error-passwordWrong'):
            if password_given:
                raise GoFilePasswordRequired('Wrong password. Try again.')
            raise GoFilePasswordRequired('This GoFile link needs a password.')
        if status == 'error-notFound':
            raise GoFileError('This GoFile link was not found or was removed.')
        raise GoFileError(f'GoFile error: {status}')
    data = payload.get('data')
    if not isinstance(data, dict):
        data = {}
    password_status = data.get('passwordStatus')
    if password_status in ('passwordRequired', 'passwordWrong') or (
            data.get('password') and password_status != 'passwordOk'):
        if password_given:
            raise GoFilePasswordRequired('Wrong password. Try again.')
        raise GoFilePasswordRequired('This GoFile link needs a password.')
    return data


def _collect(data, folder, files, session, token, password_hash):
    kind = data.get('type')
    if kind == 'folder':
        folder = Path(folder) / sanitize_name(data.get('name') or '_')
        for child in (data.get('children') or {}).values():
            if child.get('type') == 'folder' and child.get('id'):
                sub = _fetch_content(session, token, child['id'], password_hash)
                _collect(sub, folder, files, session, token, password_hash)
            elif child.get('link'):
                files.append(
                    (folder / sanitize_name(child.get('name') or '_'), child['link']))
    elif kind == 'file' and data.get('link'):
        files.append((Path(folder) / sanitize_name(data.get('name') or '_'), data['link']))


def _unique_paths(files):
    """Give every file a unique name; Windows ignores case in file names."""
    used = set()
    unique = []
    for path, link in files:
        candidate = path
        n = 2
        while str(candidate).lower() in used:
            candidate = path.with_name(f'{path.stem} ({n}){path.suffix}')
            n += 1
        used.add(str(candidate).lower())
        unique.append((candidate, link))
    return unique


# ----- downloads ------------------------------------------------------------

class _Progress:
    """Collects byte/file progress from the worker threads and reports it."""

    def __init__(self, files_total, callback):
        self.files_total = files_total
        self.callback = callback
        self.lock = threading.Lock()
        self.done_bytes = 0
        self.total_bytes = 0
        self.files_done = 0
        self.speed = 0.0
        self._sample_time = time.monotonic()
        self._sample_bytes = 0
        self._last_emit = 0.0

    def add_total(self, size):
        with self.lock:
            self.total_bytes += size
        self._emit()

    def add_bytes(self, size):
        with self.lock:
            self.done_bytes = max(0, self.done_bytes + size)
        self._emit()

    def file_done(self):
        with self.lock:
            self.files_done += 1
        self._emit(force=True)

    def _emit(self, force=False):
        if self.callback is None:
            return
        now = time.monotonic()
        with self.lock:
            if not force and now - self._last_emit < 0.15:
                return
            elapsed = now - self._sample_time
            if elapsed >= 0.3:
                self.speed = max(0.0, (self.done_bytes - self._sample_bytes) / elapsed)
                self._sample_time = now
                self._sample_bytes = self.done_bytes
            self._last_emit = now
            snapshot = {
                'done_bytes': self.done_bytes,
                'total_bytes': self.total_bytes,
                'files_done': self.files_done,
                'files_total': self.files_total,
                'speed': self.speed,
            }
        try:
            self.callback(snapshot)
        except Exception:
            pass


def _total_from_range(value):
    # 'bytes 100-199/1000' -> 1000
    try:
        return int(value.rsplit('/', 1)[1])
    except (AttributeError, IndexError, ValueError):
        return -1


def _download_file(token, link, final_path, root, progress, failures, cancel_event=None, ratelimit=None):
    part_path = final_path.with_name(final_path.name + '.part')
    try:
        if cancel_event is not None and cancel_event.is_set():
            raise GoFileCancelled()
        if not is_within(final_path, root):
            failures.append(f'{final_path.name}: refused, outside the download folder')
            return
        if final_path.exists():
            return
        # Bytes from an earlier run (or an earlier attempt) count as done.
        resumed = part_path.stat().st_size if part_path.exists() else 0
        if resumed:
            progress.add_bytes(resumed)
        headers = dict(EXTENDED_HEADERS)
        headers['Referer'] = link if link.endswith('/') else link + '/'
        headers['Origin'] = link
        headers['Cookie'] = f'accountToken={token}'
        counted_total = None
        last_error = 'download failed'
        for attempt in range(1, MAX_ATTEMPTS + 1):
            if cancel_event is not None and cancel_event.is_set():
                raise GoFileCancelled()
            try:
                offset = part_path.stat().st_size if part_path.exists() else 0
                request_headers = dict(headers)
                if offset:
                    request_headers['Range'] = f'bytes={offset}-'
                with requests.get(link, headers=request_headers, stream=True,
                                  timeout=(10, 30)) as response:
                    status = response.status_code
                    if status == 416 and offset:
                        # The old part file does not match this file: start over.
                        progress.add_bytes(-offset)
                        part_path.unlink(missing_ok=True)
                        last_error = 'HTTP 416'
                        if attempt < MAX_ATTEMPTS:
                            raise requests.RequestException(last_error)
                        failures.append(f'{final_path.name}: {last_error}')
                        return
                    if status not in (200, 206):
                        if status in RETRY_STATUSES and attempt < MAX_ATTEMPTS:
                            last_error = f'HTTP {status}'
                            raise requests.RequestException(last_error)
                        failures.append(f'{final_path.name}: HTTP {status}')
                        return
                    if status == 206:
                        total = _total_from_range(response.headers.get('Content-Range', ''))
                        if total <= 0:
                            try:
                                total = offset + int(response.headers.get('Content-Length', -1))
                            except ValueError:
                                total = -1
                        mode = 'ab'
                    else:
                        if offset:
                            # The server ignored Range: rewrite the file from zero.
                            progress.add_bytes(-offset)
                        try:
                            total = int(response.headers.get('Content-Length', -1))
                        except ValueError:
                            total = -1
                        mode = 'wb'
                    if total > 0 and counted_total is None:
                        counted_total = total
                        progress.add_total(total)
                    expected = None
                    if total > 0:
                        expected = total - offset if mode == 'ab' else total
                    final_path.parent.mkdir(parents=True, exist_ok=True)
                    received = 0
                    start_t = time.monotonic()
                    with part_path.open(mode) as fh:
                        chunks = response.iter_content(
                            chunk_size=_chunk_size(total if total > 0 else 0))
                        for chunk in chunks:
                            if cancel_event is not None and cancel_event.is_set():
                                raise GoFileCancelled()
                            if chunk:
                                fh.write(chunk)
                                progress.add_bytes(len(chunk))
                                received += len(chunk)
                                if ratelimit and ratelimit > 0:
                                    due = received / ratelimit - (time.monotonic() - start_t)
                                    if due > 0.02:
                                        if cancel_event is not None and cancel_event.wait(min(due, 0.5)):
                                            raise GoFileCancelled()
                                        elif cancel_event is None:
                                            time.sleep(min(due, 0.5))
                    part_size = part_path.stat().st_size
                    if expected is not None and received < expected:
                        raise requests.RequestException('connection closed early')
                    if total > 0 and part_size < total:
                        raise requests.RequestException('file incomplete')
                    part_path.replace(final_path)
                    part_path = None  # renamed: nothing left to clean up
                    return
            except GoFileCancelled:
                raise
            except (requests.RequestException, OSError) as exc:
                last_error = str(exc) or 'download failed'
                if attempt >= MAX_ATTEMPTS:
                    break
                if cancel_event is not None:
                    if cancel_event.wait(RETRY_DELAY):
                        raise GoFileCancelled()
                else:
                    time.sleep(RETRY_DELAY)
        failures.append(f'{final_path.name}: {last_error}')
    except GoFileCancelled:
        # Cancel removes the unfinished .part file.
        try:
            part_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise
    finally:
        progress.file_done()


def download_gofile(url, output_dir, password=None, on_progress=None, cancel_event=None, ratelimit=None):
    """Download a GoFile link into <output_dir>/<content_id>/...

    on_progress(snapshot) is called with a dict: done_bytes, total_bytes,
    files_done, files_total, speed. Unfinished files are kept as .part and
    resumed with HTTP Range on the next try or the next run.
    cancel_event: optional threading.Event; when set, stops and raises GoFileCancelled.
    Returns {'content_id', 'count', 'name'}; 'name' is set for a single file.
    Raises GoFilePasswordRequired, GoFileCancelled or GoFileError on failure.
    """
    content_id = get_content_id(url)
    if not content_id:
        raise GoFileError('This is not a GoFile link.')
    password_hash = (
        hashlib.sha256(password.encode('utf-8')).hexdigest() if password else None)
    output_dir = Path(output_dir)
    files = []
    failures = []

    def cancelled():
        return cancel_event is not None and cancel_event.is_set()

    if cancelled():
        raise GoFileCancelled()
    with requests.Session() as session:
        token = _get_account_token(session)
        if cancelled():
            raise GoFileCancelled()
        data = _fetch_content(session, token, content_id, password_hash)
        if cancelled():
            raise GoFileCancelled()
        _collect(data, Path(), files, session, token, password_hash)
    if not files:
        raise GoFileError('This GoFile link has no files.')
    files = _unique_paths(files)
    root_dir = output_dir / content_id
    progress = _Progress(len(files), on_progress)
    per_worker_rate = (int(ratelimit) / min(MAX_WORKERS, len(files))) if (ratelimit and int(ratelimit) > 0) else None
    with ThreadPoolExecutor(max_workers=MAX_WORKERS) as pool:
        futures = [
            pool.submit(_download_file, token, link, root_dir / rel_path,
                        output_dir, progress, failures, cancel_event, per_worker_rate)
            for rel_path, link in files
        ]
        try:
            for future in futures:
                future.result()
        except GoFileCancelled:
            for future in futures:
                future.cancel()
            raise
    if cancelled():
        raise GoFileCancelled()
    if failures:
        if len(failures) == 1:
            raise GoFileError(f'Download failed: {failures[0]}')
        raise GoFileError(
            f'{len(failures)} of {len(files)} files failed. First: {failures[0]}')
    return {
        'content_id': content_id,
        'count': len(files),
        'name': files[0][0].name if len(files) == 1 else None,
    }
