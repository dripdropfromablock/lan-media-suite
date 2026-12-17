"""All-in-one desktop UI for vidsbro/vidrible/tribunvideo, GoFile, and phone LAN sharing.

Copy or drag in a supported link: it fills the box automatically. Downloads
start only when Download is clicked (or Enter is pressed). Extra links from a
multi-link copy or drop go to the queue and run one after another. Built-in LAN
sharing lets your phone stream saved videos from the same window.

Usage:
    python vidsbro_gui.py [--custom-path <path>]
"""

import argparse
import ctypes
import html
import os
import queue
import random
import re
import socket
import subprocess
import sys
import tempfile
import threading
import tkinter as tk
import urllib.request
import webbrowser
from datetime import datetime
from pathlib import Path
from tkinter import filedialog, messagebox, simpledialog, ttk
from urllib.parse import unquote

try:
    from tkinterdnd2 import DND_FILES, DND_TEXT, Tk as DnDTk
except Exception:  # not installed or tkdnd cannot load: no drag and drop
    DND_FILES = None
    DND_TEXT = None
    DnDTk = None
DROP_TYPES = ('DND_HTML', DND_TEXT, 'DND_URL', DND_FILES) if DND_TEXT else ()

try:
    import qrcode
except Exception:  # QR code button shows a clear message when missing
    qrcode = None

try:
    from win_tray import WinTray
except Exception:
    WinTray = None

from common import (
    APP_VERSION, FROZEN, VidsbroCancelled, add_history, already_downloaded,
    download_app_update, download_url, download_vidsbro_folder,
    fetch_latest_app_release, find_project_file, get_lan_ip, get_output_dir,
    is_supported_url, is_vidsbro_folder_url, launch_windows_self_update,
    latest_yt_dlp_version, load_history, load_queue, load_settings, log_failure,
    notify, resolve_subfolder, save_queue, save_settings, version_tuple,
    yt_dlp_bundled_version)
from gofile import GoFileCancelled, GoFilePasswordRequired, download_gofile, is_gofile_url
from media_server import MediaServer

LINK_RE = re.compile(
    r'https?://(?:www\.)?(?:(?:vidsbro\.com|vidrible\.com|tribunvideo\.com)/(?:d|e|f)/[A-Za-z0-9]+'
    r'|gofile\.io/d/[A-Za-z0-9]+)', re.I)
CLIPBOARD_POLL_MS = 350
SERVER_PORT = 8080
MAX_CONCURRENT_SINGLE = 3
MUTEX_NAME = 'Local\\VidsbroDownloader_SingleInstance'
WINDOW_TITLE = 'Media Downloader'

# Swiss minimal dark slate palette (all text/border contrast verified >= 3:1 / 4.5:1)
BG = '#0F131A'
SURFACE = '#171C26'
FIELD = '#1E2533'
BTN_SUBTLE = '#232B3B'
BTN_SUBTLE_HOVER = '#2D374B'
DIVIDER = '#252E3F'
BORDER = '#64748B'
SURFACE_BORDER = '#283244'
TEXT = '#F1F5F9'
MUTED = '#94A3B8'
ACCENT = '#38BDF8'
ACCENT_HOVER = '#7DD3FC'
ACCENT_TEXT = '#0B111A'
DISABLED_BG = '#232B3B'
DISABLED_FG = '#94A3B8'
OK = '#4ADE80'
ERR = '#FCA5A5'
WARN = '#FBBF24'
SELECT_BG = '#334155'

RATE_OPTIONS = [
    (0, 'Unlimited'),
    (2 * 1024 * 1024, '2 MB/s'),
    (5 * 1024 * 1024, '5 MB/s'),
    (10 * 1024 * 1024, '10 MB/s'),
]

WINDOW_W = 500
WINDOW_H = 268
HINT = 'Copy or drag in a link to prepare a download.'
DOMAINS_HINT = 'Supports vidsbro.com · vidrible.com · tribunvideo.com · gofile.io'


def _valid_link(url):
    return is_supported_url(url) or is_gofile_url(url)


def _human_size(n):
    n = float(n)
    for unit in ('B', 'KiB', 'MiB', 'GiB'):
        if n < 1024 or unit == 'GiB':
            return f'{n:.1f} {unit}' if unit != 'B' else f'{int(n)} B'
        n /= 1024


def _short_path(path, limit=34):
    text = str(path)
    if len(text) <= limit:
        return text
    parts = Path(text).parts
    if len(parts) >= 2:
        tail = os.path.join(*parts[-2:])
        if len(tail) + 4 <= limit:
            return f'...\\{tail}'
    return '...' + text[-(limit - 3):]


def _port_open(port, host='127.0.0.1', timeout=0.05):
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True
    except OSError:
        return False


def _windows_toasts_enabled():
    """Return True when Windows toast notifications are turned on."""
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                            r'Software\Microsoft\Windows\CurrentVersion\PushNotifications') as key:
            enabled, _ = winreg.QueryValueEx(key, 'ToastEnabled')
            if not enabled:
                return False
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                            r'Software\Microsoft\Windows\CurrentVersion\Notifications\Settings') as key:
            global_on, _ = winreg.QueryValueEx(key, 'NOC_GLOBAL_SETTING_TOASTS_ENABLED')
            return bool(global_on)
    except OSError:
        return True
    except Exception:
        return True


def _acquire_single_instance(name=MUTEX_NAME, title=WINDOW_TITLE):
    """Return a mutex handle, True (no check possible), or None if already running."""
    try:
        kernel32 = ctypes.windll.kernel32
        kernel32.CreateMutexW.restype = ctypes.c_void_p
        kernel32.CreateMutexW.argtypes = (ctypes.c_void_p, ctypes.c_bool, ctypes.c_wchar_p)
        handle = kernel32.CreateMutexW(None, False, name)
        if not handle:
            return True
        if kernel32.GetLastError() == 183:  # ERROR_ALREADY_EXISTS
            try:
                user32 = ctypes.windll.user32
                hwnd = user32.FindWindowW(None, title)
                if hwnd:
                    user32.ShowWindow(hwnd, 9)  # SW_RESTORE
                    user32.SetForegroundWindow(hwnd)
            except Exception:
                pass
            return None
        return handle
    except Exception:
        return True


class _CollectLogger:
    """yt-dlp logger that keeps error messages for the status line."""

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


class DownloaderApp:
    def __init__(self, root, output_dir):
        self.root = root
        self.output_dir = Path(output_dir)
        settings = load_settings()
        pin = str(settings.get('server_pin') or '').strip()
        if not pin:
            pin = str(random.randint(1000, 9999))
            settings['server_pin'] = pin
            save_settings(settings)
        self.server_pin = pin
        self.ratelimit = int(settings.get('ratelimit') or 0)
        self.queue_on_copy = bool(settings.get('queue_on_copy', False))

        self.downloading = False
        self._cancelling = False
        self.current_url = ''
        self.active_runs = {}
        self._next_run_id = 0
        self._batch_saved = 0
        self._batch_skipped = 0
        self._batch_failed = 0
        self._last_saved_text = ''
        self._last_error_text = ''
        self.queue = load_queue()
        self.queue_paused = False
        self.queue_visible = bool(self.queue)
        self.failed_queue = []
        self._height = WINDOW_H
        self.last_seq = None
        self.last_text = None
        self.events = queue.Queue()
        self.media_server = None
        self.base_port = int(os.environ.get('PORT') or SERVER_PORT)
        self.server_port = self.base_port
        self._external_media = False
        self._probe_busy = False
        self._init_server_done = False
        self._fw_blocked = False
        self._fw_check_busy = False
        self.history_win = None
        self.history_entries = []
        self.history_displayed = []
        self.history_selected = None
        self.history_search_var = None
        self.qr_win = None
        self._queue_lock = threading.Lock()
        self._queue_snapshot = {'paused': False, 'active': [], 'queued': [], 'failed': []}
        self.tray = None
        self._tray_notified = False
        self._shutting_down = False
        self.update_latest = ''
        self.update_current = ''
        self.app_update = None
        self._app_updating = False
        self._checking_updates = False

        self.link_var = tk.StringVar()
        self.subfolder_var = tk.StringVar()
        self.status_var = tk.StringVar(
            value=(f'Restored {len(self.queue)} queued link(s). Press Download to start.'
                   if self.queue else HINT))
        self.queue_var = tk.StringVar()
        self.folder_var = tk.StringVar(value=_short_path(self.output_dir))
        self.phone_url_var = tk.StringVar(value='Checking...')
        self.pin_var = tk.StringVar(value=f'PIN: {self.server_pin}')

        root.title(WINDOW_TITLE)
        root.configure(bg=BG)
        root.resizable(False, False)
        self._center(WINDOW_W, WINDOW_H)

        self._build()
        self._enable_drop()
        self._refresh_queue_ui()
        if self.queue_visible:
            self._show_queue_drawer(True)
        self.link_var.trace_add('write', self._on_link_change)
        self.root.protocol('WM_DELETE_WINDOW', self._on_close)
        self.root.after(CLIPBOARD_POLL_MS, self._poll_clipboard)
        self.root.after(100, self._drain_events)
        self.root.after(120, self._init_server)
        self.root.after(1500, self._tick_server)
        self.root.after(1200, self._start_update_check)
        self._init_tray()
        self.root.bind('<Destroy>', self._on_root_destroy)

    def _center(self, w, h):
        sw = self.root.winfo_screenwidth()
        sh = self.root.winfo_screenheight()
        x = max(0, (sw - w) // 2)
        y = max(0, (sh - h) // 3)
        self.root.geometry(f'{w}x{h}+{x}+{y}')

    def _pill_button(self, parent, text, command, padx=10, pady=4, bg=BTN_SUBTLE):
        btn = tk.Button(
            parent, text=text, command=command, font=('Segoe UI', 8, 'bold'),
            bg=bg, fg=TEXT, activebackground=BTN_SUBTLE_HOVER, activeforeground=TEXT,
            disabledforeground=MUTED, relief='flat', bd=0, cursor='hand2',
            highlightthickness=1, highlightbackground=SURFACE_BORDER,
            highlightcolor=ACCENT, padx=padx, pady=pady, takefocus=1)
        btn.bind('<Enter>', lambda _e: btn.cget('state') == 'normal' and btn.config(bg=BTN_SUBTLE_HOVER))
        btn.bind('<Leave>', lambda _e: btn.cget('state') == 'normal' and btn.config(bg=bg))
        return btn

    def _build(self):
        wrap = self.wrap = tk.Frame(self.root, bg=BG, padx=18, pady=14)
        wrap.pack(fill='both', expand=True)

        # Header: product title + subtle top actions
        head = tk.Frame(wrap, bg=BG)
        head.pack(fill='x', pady=(0, 12))
        tk.Label(head, text='Media Downloader', font=('Segoe UI', 11, 'bold'),
                 bg=BG, fg=TEXT).pack(side='left')
        self.history_btn = self._pill_button(head, 'History', self._open_history, bg=SURFACE)
        self.history_btn.pack(side='right')
        self.queue_toggle_btn = self._pill_button(head, 'Queue', self._toggle_queue_drawer, bg=SURFACE)
        self.queue_toggle_btn.pack(side='right', padx=(0, 6))
        self.update_btn = tk.Button(
            head, text='Update available', command=self._show_update_info,
            font=('Segoe UI', 8, 'bold'), bg=SURFACE, fg=ACCENT,
            activebackground=BTN_SUBTLE_HOVER, activeforeground=ACCENT_HOVER,
            relief='flat', bd=0, cursor='hand2', highlightthickness=1,
            highlightbackground=SURFACE_BORDER, highlightcolor=ACCENT, padx=8, pady=4, takefocus=1)
        self.update_btn.bind('<Enter>', lambda _e: self.update_btn.config(bg=BTN_SUBTLE_HOVER))
        self.update_btn.bind('<Leave>', lambda _e: self.update_btn.config(bg=SURFACE))

        # Primary Zone: Link Input + Queue Add + Download CTA
        entry_row = tk.Frame(wrap, bg=BG)
        entry_row.pack(fill='x')

        self.entry = tk.Entry(
            entry_row, textvariable=self.link_var, font=('Segoe UI', 10),
            bg=FIELD, fg=TEXT, insertbackground=TEXT,
            disabledbackground=DISABLED_BG, disabledforeground=MUTED,
            relief='flat', highlightthickness=1, highlightbackground=BORDER,
            highlightcolor=ACCENT, width=1)
        self.entry.pack(side='left', fill='x', expand=True, ipady=8)
        self.entry.bind('<Return>', lambda _e: self._start_download())
        self.entry.bind('<<Paste>>', self._on_paste)

        self.add_q_btn = self._pill_button(
            entry_row, '+ Q', self._add_entry_to_queue, padx=9, pady=7, bg=BTN_SUBTLE)
        self.add_q_btn.config(state='disabled', cursor='arrow')
        self.add_q_btn.pack(side='left', padx=(8, 0))

        self.download_btn = tk.Button(
            entry_row, text='Download', command=self._start_download,
            font=('Segoe UI', 10, 'bold'), bg=DISABLED_BG, fg=DISABLED_FG,
            activebackground=ACCENT_HOVER, activeforeground=ACCENT_TEXT,
            disabledforeground=DISABLED_FG, relief='flat', bd=0,
            highlightthickness=2, highlightbackground=BG, highlightcolor=TEXT,
            cursor='arrow', padx=14, pady=5, state='disabled', takefocus=1)
        self.download_btn.pack(side='left', padx=(6, 0))
        self.download_btn.bind('<Enter>', self._on_dl_hover_enter)
        self.download_btn.bind('<Leave>', self._on_dl_hover_leave)

        # Status + inline queue action
        status_row = tk.Frame(wrap, bg=BG)
        status_row.pack(fill='x', pady=(10, 6))
        self.status = tk.Label(
            status_row, textvariable=self.status_var, font=('Segoe UI', 9),
            bg=BG, fg=MUTED, anchor='w', justify='left',
            wraplength=WINDOW_W - 40)
        self.status.pack(side='left', fill='x', expand=True)
        self.queue_btn = tk.Button(
            status_row, textvariable=self.queue_var, command=self._clear_queue,
            font=('Segoe UI', 8, 'bold'), bg=BG, fg=ACCENT,
            activebackground=BG, activeforeground=ACCENT_HOVER,
            relief='flat', bd=0, cursor='hand2', highlightthickness=1,
            highlightbackground=BG, highlightcolor=ACCENT, padx=4, pady=1, takefocus=1)

        style = ttk.Style(self.root)
        try:
            style.theme_use('clam')
        except tk.TclError:
            pass
        style.configure('Media.Horizontal.TProgressbar', troughcolor=FIELD,
                        background=ACCENT, bordercolor=FIELD,
                        lightcolor=ACCENT, darkcolor=ACCENT, thickness=6)
        self.progress = ttk.Progressbar(
            wrap, style='Media.Horizontal.TProgressbar', mode='determinate',
            maximum=100, value=0)
        self.progress.pack(fill='x', pady=(0, 10))

        # Collapsible Queue Drawer (packed cleanly before Secondary Card when open)
        self.queue_card = tk.Frame(wrap, bg=SURFACE, highlightthickness=1,
                                   highlightbackground=SURFACE_BORDER, padx=10, pady=8)
        q_top = tk.Frame(self.queue_card, bg=SURFACE)
        q_top.pack(fill='x')
        self.q_summary_lbl = tk.Label(
            q_top, text='Queue', font=('Segoe UI', 8, 'bold'), bg=SURFACE, fg=TEXT)
        self.q_summary_lbl.pack(side='left')
        self.q_clear_btn = self._pill_button(q_top, 'Clear', self._clear_queue, padx=7, pady=2)
        self.q_clear_btn.pack(side='right')
        self.q_retry_btn = self._pill_button(q_top, 'Retry failed', self._retry_failed, padx=7, pady=2)
        self.q_retry_btn.pack(side='right', padx=(0, 5))
        self.q_pause_btn = self._pill_button(q_top, 'Pause', self._toggle_pause_queue, padx=7, pady=2)
        self.q_pause_btn.pack(side='right', padx=(0, 5))
        self.q_clip_btn = self._pill_button(
            q_top, 'Auto-queue' if self.queue_on_copy else 'Auto-queue: Off',
            self._toggle_queue_on_copy, padx=7, pady=2)
        self.q_clip_btn.config(fg=ACCENT if self.queue_on_copy else MUTED)
        self.q_clip_btn.pack(side='right', padx=(0, 5))

        q_opts = tk.Frame(self.queue_card, bg=SURFACE)
        q_opts.pack(fill='x', pady=(6, 6))
        tk.Label(q_opts, text='Subfolder:', font=('Segoe UI', 8), bg=SURFACE, fg=MUTED).pack(side='left')
        self.subfolder_entry = tk.Entry(
            q_opts, textvariable=self.subfolder_var, font=('Segoe UI', 8),
            bg=FIELD, fg=TEXT, insertbackground=TEXT, relief='flat',
            highlightthickness=1, highlightbackground=SURFACE_BORDER,
            highlightcolor=ACCENT, width=16)
        self.subfolder_entry.pack(side='left', fill='x', expand=True, padx=(5, 8), ipady=2)
        tk.Label(q_opts, text='Limit:', font=('Segoe UI', 8), bg=SURFACE, fg=MUTED).pack(side='left')
        self.rate_btn = self._pill_button(
            q_opts, self._rate_label(), self._cycle_ratelimit, padx=7, pady=2)
        self.rate_btn.pack(side='left', padx=(4, 0))

        q_list_wrap = tk.Frame(self.queue_card, bg=SURFACE)
        q_list_wrap.pack(fill='x')
        self.queue_list = tk.Listbox(
            q_list_wrap, height=4, font=('Segoe UI', 8), bg=FIELD, fg=TEXT,
            selectbackground=SELECT_BG, selectforeground=TEXT, activestyle='none',
            relief='flat', highlightthickness=1, highlightbackground=SURFACE_BORDER,
            highlightcolor=ACCENT, exportselection=False)
        self.queue_list.pack(side='left', fill='x', expand=True)
        q_acts = tk.Frame(q_list_wrap, bg=SURFACE)
        q_acts.pack(side='right', fill='y', padx=(6, 0))
        self.q_up_btn = self._pill_button(q_acts, 'Up', lambda: self._move_queued(-1), padx=6, pady=1)
        self.q_up_btn.pack(fill='x', pady=(0, 3))
        self.q_dn_btn = self._pill_button(q_acts, 'Dn', lambda: self._move_queued(1), padx=6, pady=1)
        self.q_dn_btn.pack(fill='x', pady=(0, 3))
        self.q_rm_btn = self._pill_button(q_acts, 'Cancel/Rm', self._remove_selected_item, padx=6, pady=1)
        self.q_rm_btn.config(fg=ERR)
        self.q_rm_btn.pack(fill='x')

        # Secondary Zone: Phone Sharing & Folder (one clean card)
        card = self.secondary_card = tk.Frame(
            wrap, bg=SURFACE, highlightthickness=1,
            highlightbackground=SURFACE_BORDER, padx=12, pady=10)
        card.pack(fill='x')

        phone_row = tk.Frame(card, bg=SURFACE)
        phone_row.pack(fill='x')

        self.server_btn = self._pill_button(
            phone_row, '\u25cb Phone: Off', self._toggle_server, padx=9, pady=4)
        self.server_btn.pack(side='left')

        self.qr_btn = self._pill_button(phone_row, 'QR', self._show_qr, padx=10, pady=4)
        self.qr_btn.config(state='disabled', cursor='arrow')
        self.qr_btn.pack(side='right')

        self.pin_btn = self._pill_button(phone_row, self.pin_var.get(), self._change_pin, padx=7, pady=4)
        self.pin_btn.config(fg=MUTED)
        self.pin_btn.pack(side='right', padx=(0, 6))

        self.phone_url_btn = tk.Button(
            phone_row, textvariable=self.phone_url_var, command=self._copy_phone_url,
            font=('Segoe UI', 9), bg=SURFACE, fg=MUTED,
            activebackground=SURFACE, activeforeground=TEXT,
            relief='flat', bd=0, cursor='arrow', anchor='w',
            highlightthickness=1, highlightbackground=SURFACE, highlightcolor=ACCENT,
            padx=6, pady=2, state='disabled', takefocus=1)
        self.phone_url_btn.pack(side='left', fill='x', expand=True, padx=(8, 4))
        self.phone_url_btn.bind(
            '<Enter>', lambda _e: self.phone_url_btn.cget('state') == 'normal' and self.phone_url_btn.config(fg=ACCENT))
        self.phone_url_btn.bind(
            '<Leave>', lambda _e: self.phone_url_btn.cget('state') == 'normal' and self.phone_url_btn.config(fg=TEXT))

        self.fw_banner = tk.Frame(card, bg=SURFACE)
        tk.Label(self.fw_banner, text='Windows Firewall may block Wi-Fi access on this port.',
                 font=('Segoe UI', 8), bg=SURFACE, fg=WARN, anchor='w').pack(side='left', fill='x', expand=True)
        self.fw_btn = self._pill_button(self.fw_banner, 'Allow Wi-Fi', self._fix_firewall, padx=8, pady=2)
        self.fw_btn.config(fg=WARN)
        self.fw_btn.pack(side='right', padx=(8, 0))

        self.phone_divider = tk.Frame(card, bg=DIVIDER, height=1)
        self.phone_divider.pack(fill='x', pady=9)

        folder_row = tk.Frame(card, bg=SURFACE)
        folder_row.pack(fill='x')

        tk.Label(folder_row, text='Folder:', font=('Segoe UI', 8, 'bold'),
                 bg=SURFACE, fg=MUTED).pack(side='left')
        tk.Label(folder_row, textvariable=self.folder_var, font=('Segoe UI', 9),
                 bg=SURFACE, fg=TEXT, anchor='w').pack(side='left', fill='x', expand=True, padx=(5, 8))

        self.folder_btn = self._pill_button(folder_row, 'Change', self._change_folder, padx=9, pady=3)
        self.folder_btn.pack(side='right')
        self.open_btn = self._pill_button(folder_row, 'Open', self._open_folder, padx=9, pady=3)
        self.open_btn.pack(side='right', padx=(0, 6))

        # Quiet domains footer + version / check-update link
        footer_row = tk.Frame(wrap, bg=BG)
        footer_row.pack(fill='x', pady=(10, 0))
        self.domains_lbl = tk.Label(footer_row, text=DOMAINS_HINT, font=('Segoe UI', 8),
                                    bg=BG, fg=MUTED, anchor='w')
        self.domains_lbl.pack(side='left', fill='x', expand=True)
        self.ver_btn = tk.Button(
            footer_row, text=f'v{APP_VERSION}',
            command=lambda: self._start_update_check(manual=True),
            font=('Segoe UI', 8), bg=BG, fg=MUTED,
            activebackground=BG, activeforeground=ACCENT,
            relief='flat', bd=0, cursor='hand2', padx=4, pady=0, takefocus=1)
        self.ver_btn.pack(side='right')
        self.ver_btn.bind('<Enter>', lambda _e: self.ver_btn.config(fg=ACCENT))
        self.ver_btn.bind('<Leave>', lambda _e: self.ver_btn.config(fg=MUTED))

    # ----- status, buttons and window size --------------------------------

    def _on_dl_hover_enter(self, _e):
        if self.downloading and not self._cancelling:
            self.download_btn.config(bg=BTN_SUBTLE_HOVER)
        elif not self.downloading and self.download_btn.cget('state') == 'normal':
            self.download_btn.config(bg=ACCENT_HOVER)

    def _on_dl_hover_leave(self, _e):
        if self.downloading and not self._cancelling:
            self.download_btn.config(bg=DISABLED_BG)
        elif not self.downloading and self.download_btn.cget('state') == 'normal':
            self.download_btn.config(bg=ACCENT)

    def _set_status(self, text, color):
        self.status_var.set(text)
        self.status.config(fg=color)
        self._fit_window()

    def _fit_window(self):
        # Grow only as much as needed for wrapped status text.
        self.root.update_idletasks()
        needed = max(WINDOW_H, self.wrap.winfo_reqheight())
        if needed != self._height:
            self._height = needed
            self.root.geometry(f'{WINDOW_W}x{needed}')

    def _sync_action_buttons(self):
        has_entry = bool(self._entry_links())
        if not self.downloading:
            can_dl = has_entry or bool(self.queue)
            self._set_download_enabled(can_dl)
            self.add_q_btn.config(
                state='normal' if has_entry else 'disabled',
                cursor='hand2' if has_entry else 'arrow')
        else:
            self.add_q_btn.config(
                state='normal' if has_entry else 'disabled',
                cursor='hand2' if has_entry else 'arrow')

    def _set_download_enabled(self, enabled):
        self.download_btn.config(
            text='Download', command=self._start_download,
            state='normal' if enabled else 'disabled',
            bg=ACCENT if enabled else DISABLED_BG,
            fg=ACCENT_TEXT if enabled else DISABLED_FG,
            activebackground=ACCENT_HOVER if enabled else DISABLED_BG,
            activeforeground=ACCENT_TEXT if enabled else DISABLED_FG,
            disabledforeground=DISABLED_FG,
            cursor='hand2' if enabled else 'arrow')

    def _set_cancel_mode(self):
        self.download_btn.config(
            text='Cancel', command=self._cancel_download, state='normal',
            bg=DISABLED_BG, fg=ERR, activebackground=BTN_SUBTLE_HOVER,
            activeforeground=ERR, cursor='hand2')

    # ----- drag and drop ----------------------------------------------------

    def _enable_drop(self):
        if not DROP_TYPES or not getattr(self.root, 'TkdndVersion', None):
            return

        def register(widget):
            try:
                widget.drop_target_register(*DROP_TYPES)
                widget.dnd_bind('<<DropEnter>>', self._on_drop_enter)
                widget.dnd_bind('<<DropLeave>>', self._on_drop_leave)
                widget.dnd_bind('<<Drop>>', self._on_drop)
            except tk.TclError:
                pass
            for child in widget.winfo_children():
                register(child)

        register(self.root)

    def _on_drop_enter(self, _event):
        self.entry.config(highlightbackground=ACCENT)
        return 'copy'

    def _on_drop_leave(self, _event):
        self.entry.config(highlightbackground=BORDER)

    def _links_from_dropped_files(self, data):
        try:
            items = self.root.tk.splitlist(data)
        except tk.TclError:
            return []
        found = []
        for item in items:
            path = Path(str(item))
            if path.suffix.lower() not in ('.url', '.txt') or not path.is_file():
                continue
            try:
                if path.stat().st_size > 512 * 1024:
                    continue
                content = path.read_text(encoding='utf-8', errors='replace')
            except OSError:
                continue
            for url in self._extract_links(content):
                if url not in found:
                    found.append(url)
        return found

    def _on_drop(self, event):
        self.entry.config(highlightbackground=BORDER)
        raw = str(event.data or '')
        links = self._extract_links(raw) or self._links_from_dropped_files(raw)
        if links:
            self._accept_links(links)
        elif not self.downloading:
            self._set_status('Dropped item has no supported link.', ERR)
        return 'copy'

    def _on_paste(self, _event=None):
        try:
            text = self.root.clipboard_get()
        except tk.TclError:
            return None
        if '\n' in text or '\r' in text:
            links = self._extract_links(text)
            if links:
                self._accept_links(links)
                return 'break'
        return None

    # ----- links and queue --------------------------------------------------

    def _extract_links(self, text):
        raw = str(text or '').replace('\x00', '')
        candidates = []
        # CF_HTML wraps the dragged element in StartFragment/EndFragment while
        # SourceURL may point to a different page; prefer the fragment first.
        frag = re.search(r'<!--StartFragment-->(.*?)<!--EndFragment-->', raw, re.S | re.I)
        if frag:
            candidates.append(frag.group(1))
        no_source = re.sub(r'^SourceURL:.*$', '', raw, flags=re.M | re.I)
        if no_source != raw:
            candidates.append(no_source)
        candidates.append(raw)

        for chunk in candidates:
            unescaped = html.unescape(chunk)
            for probe in (unescaped, unquote(unescaped)):
                seen = []
                for match in LINK_RE.finditer(probe):
                    url = match.group(0)
                    if url not in seen:
                        seen.append(url)
                if seen:
                    return seen
        return []

    def _entry_links(self):
        raw = self.link_var.get().strip()
        if not raw:
            return []
        links = self._extract_links(raw)
        if links:
            return links
        return [raw] if _valid_link(raw) else []

    def _enqueue(self, links, subfolder=None, allow_entry=False):
        added = 0
        sub = self.subfolder_var.get().strip() if subfolder is None else str(subfolder).strip()
        active_urls = {run['url'] for run in self.active_runs.values()}
        queued_urls = {item['url'] for item in self.queue}
        entry_val = self.link_var.get().strip()
        for url in links:
            if not _valid_link(url):
                continue
            if url in active_urls or url == self.current_url or url in queued_urls:
                continue
            if not allow_entry and url == entry_val:
                continue
            self.queue.append({'url': url, 'subfolder': sub})
            queued_urls.add(url)
            added += 1
        if added:
            save_queue(self.queue)
            self._update_queue_label()
            if (len(self.queue) > 1 or self.downloading) and not self.queue_visible:
                self._show_queue_drawer(True)
        return added

    def _rate_label(self):
        for val, lbl in RATE_OPTIONS:
            if val == self.ratelimit:
                return lbl
        return 'Unlimited'

    def _cycle_ratelimit(self):
        idx = next((i for i, (v, _) in enumerate(RATE_OPTIONS) if v == self.ratelimit), 0)
        self.ratelimit = RATE_OPTIONS[(idx + 1) % len(RATE_OPTIONS)][0]
        self.rate_btn.config(text=self._rate_label())
        settings = load_settings()
        settings['ratelimit'] = self.ratelimit
        save_settings(settings)

    def _toggle_queue_on_copy(self):
        self.queue_on_copy = not self.queue_on_copy
        self.q_clip_btn.config(
            text='Auto-queue' if self.queue_on_copy else 'Auto-queue: Off',
            fg=ACCENT if self.queue_on_copy else MUTED)
        settings = load_settings()
        settings['queue_on_copy'] = self.queue_on_copy
        save_settings(settings)

    def _toggle_pause_queue(self):
        self.queue_paused = not self.queue_paused
        self._refresh_queue_ui()
        if not self.queue_paused and not self._cancelling:
            self._pump_queue()
            if not self.downloading and not self.active_runs:
                self._set_status('Queue resumed.', TEXT)
        else:
            self._set_status('Queue paused. Active downloads continue.', MUTED)

    def _toggle_queue_drawer(self):
        self._show_queue_drawer(not self.queue_visible)

    def _show_queue_drawer(self, show):
        self.queue_visible = bool(show)
        if self.queue_visible:
            if not self.queue_card.winfo_manager():
                self.queue_card.pack(fill='x', pady=(0, 10), before=self.secondary_card)
        else:
            if self.queue_card.winfo_manager():
                self.queue_card.pack_forget()
        self._refresh_queue_ui()
        self._fit_window()

    def _refresh_queue_ui(self):
        waiting = len(self.queue)
        active = len(self.active_runs)
        total = active + waiting
        self.queue_toggle_btn.config(
            text=f'Queue ({total})' if total else 'Queue',
            fg=ACCENT if (total or self.queue_visible) else TEXT)
        self.q_summary_lbl.config(
            text=f'{active} active · {waiting} queued' if (active or waiting) else 'Queue empty')
        self.q_pause_btn.config(
            text='Resume' if self.queue_paused else 'Pause',
            fg=WARN if self.queue_paused else TEXT)
        self.q_retry_btn.config(
            state='normal' if self.failed_queue else 'disabled',
            cursor='hand2' if self.failed_queue else 'arrow',
            text=f'Retry ({len(self.failed_queue)})' if self.failed_queue else 'Retry failed')
        self.q_clear_btn.config(
            state='normal' if waiting else 'disabled',
            cursor='hand2' if waiting else 'arrow')

        sel = self.queue_list.curselection()
        sel_idx = sel[0] if sel else None
        rows = []
        row_map = []
        for run_id, run in self.active_runs.items():
            kind = run['kind'].capitalize()
            short = run['url'].replace('https://', '').replace('http://', '')
            if len(short) > 36:
                short = short[:33] + '...'
            sub = f" -> {run['subfolder']}" if run.get('subfolder') else ''
            sp = f" · {_human_size(run['speed'])}/s" if run.get('speed') else ''
            rows.append(f"[Active {run['percent']:.0f}%{sp}] {kind}: {short}{sub}")
            row_map.append(('active', run_id))
        tag = 'Paused' if self.queue_paused else 'Queued'
        for idx, item in enumerate(self.queue):
            url = item['url']
            kind = self._link_kind(url).capitalize()
            short = url.replace('https://', '').replace('http://', '')
            if len(short) > 40:
                short = short[:37] + '...'
            sub = f" -> {item['subfolder']}" if item.get('subfolder') else ''
            rows.append(f"[{tag}] {kind}: {short}{sub}")
            row_map.append(('waiting', idx))
        if not rows:
            rows = ['  Queue is empty. Copy or drop links above.']
        self._q_row_map = row_map
        cur_items = list(self.queue_list.get(0, 'end'))
        if cur_items != rows:
            self.queue_list.delete(0, 'end')
            for r in rows:
                self.queue_list.insert('end', r)
            if sel_idx is not None and sel_idx < len(rows) and self._q_row_map:
                self.queue_list.selection_set(sel_idx)
        self._sync_action_buttons()
        self._sync_queue_snapshot()

    def _sync_queue_snapshot(self):
        with self._queue_lock:
            self._queue_snapshot = {
                'paused': bool(self.queue_paused),
                'active': [
                    {
                        'id': str(rid),
                        'url': run['url'],
                        'kind': run['kind'],
                        'percent': round(float(run.get('percent') or 0), 1),
                        'speed': int(run.get('speed') or 0),
                        'subfolder': run.get('subfolder') or '',
                    }
                    for rid, run in self.active_runs.items()
                ],
                'queued': [
                    {
                        'index': idx,
                        'url': item['url'],
                        'kind': self._link_kind(item['url']),
                        'subfolder': item.get('subfolder') or '',
                    }
                    for idx, item in enumerate(self.queue)
                ],
                'failed': [
                    {
                        'index': idx,
                        'url': item['url'],
                        'kind': self._link_kind(item['url']),
                        'subfolder': item.get('subfolder') or '',
                    }
                    for idx, item in enumerate(self.failed_queue)
                ],
            }

    def _move_queued(self, delta):
        sel = self.queue_list.curselection()
        if not sel or sel[0] >= len(getattr(self, '_q_row_map', [])):
            return
        kind, ref = self._q_row_map[sel[0]]
        if kind != 'waiting':
            return
        ni = ref + delta
        if 0 <= ni < len(self.queue):
            self.queue[ref], self.queue[ni] = self.queue[ni], self.queue[ref]
            save_queue(self.queue)
            self._refresh_queue_ui()
            target_row = sel[0] + delta
            self.queue_list.selection_clear(0, 'end')
            self.queue_list.selection_set(target_row)

    def _remove_selected_item(self):
        sel = self.queue_list.curselection()
        if not sel or sel[0] >= len(getattr(self, '_q_row_map', [])):
            return
        kind, ref = self._q_row_map[sel[0]]
        if kind == 'waiting':
            if 0 <= ref < len(self.queue):
                self.queue.pop(ref)
                save_queue(self.queue)
                self._refresh_queue_ui()
        elif kind == 'active':
            run = self.active_runs.get(ref)
            if run and run.get('cancel_event'):
                run['cancel_event'].set()
                self._set_status('Cancelling selected download...', TEXT)

    def _retry_failed(self):
        if not self.failed_queue:
            return
        items = list(self.failed_queue)
        self.failed_queue.clear()
        added = 0
        for item in items:
            added += self._enqueue([item['url']], subfolder=item.get('subfolder', ''), allow_entry=True)
        self.queue_paused = False
        self._refresh_queue_ui()
        self._pump_queue()
        self._set_status(f'Re-queued {added} failed item(s).', TEXT)

    def _add_entry_to_queue(self):
        links = self._entry_links()
        if not links:
            return
        added = self._enqueue(links, allow_entry=True)
        if not self.downloading:
            self.link_var.set('')
        self._sync_action_buttons()
        self._set_status(f'Added {added} link(s) to queue.' if added else 'Link is already queued.', TEXT)

    def _update_queue_label(self):
        self._refresh_queue_ui()
        if self.queue and not self.queue_visible:
            self.queue_var.set(f'Clear queue ({len(self.queue)})')
            self.status.config(wraplength=WINDOW_W - 145)
            if not self.queue_btn.winfo_manager():
                self.queue_btn.pack(side='right', padx=(8, 0))
        else:
            self.queue_var.set('')
            self.status.config(wraplength=WINDOW_W - 40)
            if self.queue_btn.winfo_manager():
                self.queue_btn.pack_forget()
        self._fit_window()

    def _clear_queue(self):
        if not self.queue:
            return
        self.queue.clear()
        save_queue(self.queue)
        self._update_queue_label()
        if not self.downloading:
            self._set_status('Queue cleared.', MUTED)

    def _accept_links(self, links, subfolder=None):
        """Put the first link in the box; queue the rest (or all when busy / auto-queue)."""
        links = [url for url in links if _valid_link(url)]
        if not links:
            return 0
        if self.downloading or self.queue_on_copy:
            added = self._enqueue(links, subfolder=subfolder, allow_entry=True)
            if not self.queue_paused:
                self._pump_queue()
            if added:
                noun = 'link' if added == 1 else 'links'
                if len(self.active_runs) > 1:
                    self._set_status(f'Added to downloads ({len(self.active_runs)} active).', TEXT)
                else:
                    self._set_status(f'Added {added} {noun} to queue.', TEXT)
            else:
                self._set_status('Link is already queued.', MUTED)
            return added
        first, rest = links[0], links[1:]
        if rest:
            self._enqueue(rest, subfolder=subfolder)
        if first != self.link_var.get().strip():
            self.link_var.set(first)
        return 1

    def _on_link_change(self, *_args):
        if self.downloading:
            self._sync_action_buttons()
            return
        valid = bool(self._entry_links())
        self._sync_action_buttons()
        self.progress['value'] = 0
        if valid:
            self._set_status('Link ready. Press Download or + Q.', TEXT)
        else:
            self._set_status(HINT, MUTED)

    def _clipboard_seq(self):
        try:
            return ctypes.windll.user32.GetClipboardSequenceNumber()
        except Exception:
            return None

    def _poll_clipboard(self):
        try:
            if not self.downloading or self.queue_on_copy:
                seq = self._clipboard_seq()
                try:
                    text = self.root.clipboard_get()
                except tk.TclError:
                    text = ''
                changed = (seq != self.last_seq) if seq is not None else (text != self.last_text)
                self.last_seq = seq
                self.last_text = text
                if changed and text:
                    links = self._extract_links(text)
                    if links and (self.queue_on_copy or links[0] != self.link_var.get().strip()):
                        self._accept_links(links)
        finally:
            self.root.after(CLIPBOARD_POLL_MS, self._poll_clipboard)

    # ----- download ---------------------------------------------------------

    @staticmethod
    def _link_kind(url):
        if is_gofile_url(url):
            return 'gofile'
        if is_vidsbro_folder_url(url):
            return 'folder'
        return 'single'

    def _can_start_kind(self, kind):
        if self._cancelling or self.queue_paused:
            return False
        if not self.active_runs:
            return True
        if kind != 'single':
            return False
        if any(run['kind'] != 'single' for run in self.active_runs.values()):
            return False
        return len(self.active_runs) < MAX_CONCURRENT_SINGLE

    def _pump_queue(self):
        while self.queue and not self.queue_paused and self._can_start_kind(self._link_kind(self.queue[0]['url'])):
            item = self.queue.pop(0)
            save_queue(self.queue)
            self._update_queue_label()
            self._launch(item['url'], subfolder=item.get('subfolder', ''))

    def _start_download(self):
        if self.downloading:
            return
        self.queue_paused = False
        links = self._entry_links()
        sub = self.subfolder_var.get().strip()
        if links:
            if len(links) > 1:
                self._enqueue(links[1:], subfolder=sub)
            self._launch(links[0], subfolder=sub)
            self._pump_queue()
            return
        if self.queue:
            self._pump_queue()
            return
        self._set_status(HINT, MUTED)

    def _launch(self, url, password=None, subfolder='', force=False):
        target_dir = resolve_subfolder(self.output_dir, subfolder)
        kind = self._link_kind(url)
        if not force and kind == 'single':
            dup = already_downloaded(url, target_dir)
            if dup is not None:
                if not self.active_runs:
                    self._batch_saved = 0
                    self._batch_skipped = 1
                    self._batch_failed = 0
                    self._last_saved_text = f'Already saved: {dup.name}'
                    self._last_error_text = ''
                    self._finish_batch()
                else:
                    self._batch_skipped += 1
                    self._last_saved_text = f'Already saved: {dup.name}'
                    self._pump_queue()
                return

        was_idle = not self.active_runs
        self._next_run_id += 1
        run_id = self._next_run_id
        cancel_ev = threading.Event()
        if was_idle:
            self._batch_saved = 0
            self._batch_skipped = 0
            self._batch_failed = 0
            self._last_saved_text = ''
            self._last_error_text = ''
            self._cancelling = False
        self.active_runs[run_id] = {
            'url': url, 'subfolder': subfolder, 'kind': kind,
            'percent': 0.0, 'speed': 0.0, 'cancel_event': cancel_ev,
        }
        self.current_url = url if len(self.active_runs) == 1 else ''
        self.downloading = True
        self.entry.config(state='disabled')
        self._set_cancel_mode()
        self._refresh_queue_ui()
        if was_idle:
            self.progress['value'] = 0
            self._set_status('Starting download...', TEXT)
        if kind == 'gofile':
            target, args = self._gofile_worker, (run_id, url, password, cancel_ev, target_dir)
        elif kind == 'folder':
            target, args = self._vidsbro_folder_worker, (run_id, url, cancel_ev, target_dir)
        else:
            target, args = self._download_worker, (run_id, url, cancel_ev, target_dir)
        threading.Thread(target=target, args=args, daemon=True).start()

    def _cancel_download(self):
        if not self.downloading or self._cancelling:
            return
        self._cancelling = True
        for run in self.active_runs.values():
            run['cancel_event'].set()
        if self.queue:
            self.queue_paused = True
        self._update_queue_label()
        self.download_btn.config(state='disabled', bg=DISABLED_BG, fg=DISABLED_FG)
        self._set_status('Cancelling...', TEXT)

    @staticmethod
    def _cleanup_partials(paths):
        for value in paths:
            try:
                path = Path(value)
                if path.name.lower().endswith(('.part', '.ytdl')):
                    path.unlink(missing_ok=True)
            except OSError:
                pass

    def _download_worker(self, run_id, url, cancel_event, target_dir):
        logger = _CollectLogger()
        finished = {}
        partials = set()

        def hook(d):
            if d.get('status') == 'finished':
                info = d.get('info_dict') or {}
                finished['file'] = (
                    d.get('filename') or info.get('filepath')
                    or info.get('_filename') or '')
            for key in ('tmpfilename', 'filename'):
                value = d.get(key)
                if value:
                    partials.add(value)
            info = d.get('info_dict') or {}
            for key in ('filepath', '_filename'):
                value = info.get(key)
                if value:
                    partials.add(value)
            self.events.put(('progress', {**d, 'run_id': run_id}))

        try:
            ok = download_url(url, target_dir, progress_hooks=[hook],
                              logger=logger, cancel_event=cancel_event,
                              ratelimit=self.ratelimit or None)
        except Exception as exc:  # keep the window usable on any surprise error
            if cancel_event.is_set():
                self._cleanup_partials(partials)
                self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            else:
                self.events.put(('error', {'run_id': run_id, 'url': url, 'msg': str(exc) or 'Download failed.'}))
            return
        if cancel_event.is_set():
            self._cleanup_partials(partials)
            self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            return
        if ok:
            path = finished.get('file') or ''
            name = Path(path).name if path else ''
            self.events.put(('saved', {
                'run_id': run_id,
                'url': url,
                'text': f'Saved: {name}' if name else 'Download finished.',
                'name': name or 'Video',
                'path': path or str(target_dir),
                'kind': 'file' if path else 'folder'}))
        else:
            msg = logger.errors[-1] if logger.errors else 'Download failed.'
            self.events.put(('error', {'run_id': run_id, 'url': url, 'msg': msg}))

    def _vidsbro_folder_worker(self, run_id, url, cancel_event, target_dir):
        def on_progress(info):
            self.events.put(('progress', {**info, 'run_id': run_id}))

        try:
            result = download_vidsbro_folder(
                url, target_dir, on_progress=on_progress, cancel_event=cancel_event,
                ratelimit=self.ratelimit or None)
        except VidsbroCancelled:
            self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            return
        except Exception as exc:
            if cancel_event.is_set():
                self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            else:
                self.events.put(('error', {'run_id': run_id, 'url': url, 'msg': str(exc) or 'Folder download failed.'}))
            return

        folder_name = Path(result['path']).name
        saved, skipped, failed = result['count'], result['skipped'], result['failed']
        noun = 'video' if saved == 1 else 'videos'
        if failed:
            text = f'Saved {saved} {noun} ({failed} failed) to {folder_name}'
        elif saved and skipped:
            text = f'Saved: {saved} {noun} to {folder_name} ({skipped} already existed)'
        elif saved:
            text = f'Saved: {saved} {noun} to {folder_name}'
        else:
            text = f'Already downloaded: {skipped} videos in {folder_name}'
        self.events.put(('saved', {
            'run_id': run_id,
            'url': url,
            'text': text,
            'name': f"{result['title']} ({saved + skipped} videos)",
            'path': result['path'],
            'kind': 'folder'}))

    def _gofile_worker(self, run_id, url, password, cancel_event, target_dir):
        def on_progress(info):
            self.events.put(('progress', {
                'run_id': run_id,
                'status': 'downloading',
                'downloaded_bytes': info['done_bytes'],
                'total_bytes': info['total_bytes'],
                'speed': info['speed'],
                'files_done': info['files_done'],
                'files_total': info['files_total'],
            }))

        try:
            result = download_gofile(url, target_dir, password=password,
                                     on_progress=on_progress, cancel_event=cancel_event,
                                     ratelimit=self.ratelimit or None)
        except GoFileCancelled:
            self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            return
        except GoFilePasswordRequired as exc:
            if cancel_event.is_set():
                self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            else:
                self.events.put(('password', {'run_id': run_id, 'url': url, 'msg': str(exc)}))
            return
        except Exception as exc:  # GoFileError or any surprise error
            if cancel_event.is_set():
                self.events.put(('cancelled', {'run_id': run_id, 'url': url}))
            else:
                self.events.put(('error', {'run_id': run_id, 'url': url, 'msg': str(exc) or 'Download failed.'}))
            return
        if result['count'] == 1 and result.get('name'):
            text = f"Saved: {result['name']}"
            name = result['name']
        else:
            text = f"Saved: {result['count']} files to {result['content_id']}"
            name = f"{result['count']} files ({result['content_id']})"
        self.events.put(('saved', {
            'run_id': run_id, 'url': url, 'text': text, 'name': name,
            'path': str(target_dir / result['content_id']), 'kind': 'folder'}))

    def _ask_password(self, data):
        run_id = data.get('run_id') if isinstance(data, dict) else None
        url = data.get('url', self.current_url) if isinstance(data, dict) else self.current_url
        message = data.get('msg', '') if isinstance(data, dict) else str(data)
        run = self.active_runs.pop(run_id, None)
        subfolder = run.get('subfolder', '') if run else ''
        if self._cancelling or not self.downloading:
            self._on_cancelled({'run_id': run_id, 'url': url})
            return
        password = simpledialog.askstring('GoFile password', message, show='*',
                                          parent=self.root)
        if not password:
            if self._cancelling:
                self._on_cancelled({'run_id': run_id, 'url': url})
            else:
                self._on_error({'run_id': run_id, 'url': url,
                                'msg': 'Password required. The link was not downloaded.'})
            return
        self._launch(url, password, subfolder=subfolder, force=True)

    def _drain_events(self):
        try:
            while True:
                kind, data = self.events.get_nowait()
                if kind == 'progress':
                    self._on_progress(data)
                elif kind == 'password':
                    self._ask_password(data)
                elif kind == 'saved':
                    self._on_saved(data)
                elif kind == 'error':
                    self._on_error(data)
                elif kind == 'cancelled':
                    self._on_cancelled(data)
                elif kind == 'update':
                    self._show_update_ready(data)
                elif kind == 'app_update':
                    self._on_app_update_found(data)
                elif kind == 'app_update_done':
                    self._on_app_update_check_done(data)
                elif kind == 'app_update_progress':
                    self._on_app_update_progress(data)
                elif kind == 'app_update_installed':
                    self._on_app_update_downloaded(data)
                elif kind == 'app_update_error':
                    self._on_app_update_error(data)
                elif kind == 'remote_enqueue':
                    added = self._enqueue(
                        data.get('links') or [],
                        subfolder=data.get('subfolder', ''),
                        allow_entry=True)
                    if not self.queue_paused:
                        self._pump_queue()
                    if added:
                        self._set_status(f'Queued {added} link(s) from phone.', OK)
                elif kind == 'queue_action':
                    self._apply_remote_queue_action(data)
                elif kind == 'tray_action':
                    self._apply_tray_action(data)
                elif kind == 'firewall_check':
                    self._fw_blocked = bool(data)
                    self._update_server_ui()
                elif kind == 'server_probe':
                    self._probe_busy = False
                    if not self._own_server_alive():
                        self._external_media = bool(data)
                    if not self._init_server_done:
                        self._init_server_done = True
                        if not self._external_media and load_settings().get('phone_server', True):
                            self._start_server(quiet=True)
                    self._update_server_ui()
        except queue.Empty:
            pass
        self.root.after(100, self._drain_events)

    def _on_progress(self, d):
        if not self.downloading or self._cancelling:
            return
        status = d.get('status')
        if status == 'scanning':
            page = d.get('page', 1)
            pages = d.get('pages_total', 1)
            self.progress['value'] = 0
            suffix = f' page {page}/{pages}' if pages > 1 else ''
            self._set_status(f'Reading folder...{suffix}', TEXT)
            return

        run = self.active_runs.get(d.get('run_id'))
        if status == 'downloading':
            got = d.get('downloaded_bytes') or 0
            total = d.get('total_bytes') or d.get('total_bytes_estimate') or 0
            files_done = d.get('files_done')
            files_total = d.get('files_total')
            overall = d.get('overall_percent')
            if overall is not None:
                percent = d.get('file_percent') or 0
                bar_pct = overall
            else:
                if total > 0:
                    percent = got / total * 100
                elif files_total:
                    percent = files_done / files_total * 100
                else:
                    percent = 0
                bar_pct = percent

            speed = d.get('speed') or 0
            if run is not None:
                run['percent'] = max(0.0, min(100.0, bar_pct))
                run['speed'] = speed
            if self.queue_visible:
                self._refresh_queue_ui()
            else:
                self._sync_queue_snapshot()

            if len(self.active_runs) > 1:
                avg_pct = sum(r['percent'] for r in self.active_runs.values()) / len(self.active_runs)
                total_speed = sum(r['speed'] for r in self.active_runs.values() if r['speed'])
                self.progress['value'] = max(0, min(100, avg_pct))
                text = f'Downloading {len(self.active_runs)} videos... {avg_pct:.0f}%'
                if total_speed:
                    text += f'  \u00b7  {_human_size(total_speed)}/s'
                self._set_status(text, TEXT)
                return

            self.progress['value'] = max(0, min(100, bar_pct))
            if files_total and files_total > 1:
                text = f'Downloading {files_done}/{files_total} files... {percent:.0f}%'
            else:
                text = f'Downloading... {percent:.0f}%'
            if speed:
                text += f'  \u00b7  {_human_size(speed)}/s'
            self._set_status(text, TEXT)
        elif status == 'finished':
            if run is not None:
                run['percent'] = 100.0
                run['speed'] = 0.0
            if self.queue_visible:
                self._refresh_queue_ui()
            if len(self.active_runs) <= 1:
                self.progress['value'] = 100
                self._set_status('Downloading... 100%', TEXT)

    def _reset_run(self):
        self.downloading = False
        self._cancelling = False
        self.current_url = ''
        self.entry.config(state='normal')
        self._refresh_queue_ui()

    def _record_history(self, entry):
        add_history(entry)
        if self.history_win is not None and self.history_win.winfo_exists():
            self._fill_history_list()

    def _finish_batch(self):
        saved, skipped, failed = self._batch_saved, self._batch_skipped, self._batch_failed
        last_ok, last_err = self._last_saved_text, self._last_error_text
        self._reset_run()
        if saved or skipped:
            self.link_var.set('')
            self.progress['value'] = 100
            if saved == 1 and not failed and not skipped:
                self._set_status(last_ok or 'Download finished.', OK)
            elif skipped and not saved and not failed:
                self._set_status(last_ok if skipped == 1 else f'Skipped {skipped} already saved videos.', MUTED)
            else:
                parts = []
                if saved:
                    parts.append(f'{saved} saved')
                if skipped:
                    parts.append(f'{skipped} already existed')
                if failed:
                    parts.append(f'{failed} failed')
                self._set_status('Batch finished: ' + ', '.join(parts) + '.', OK if not failed else TEXT)
        else:
            self._sync_action_buttons()
            self.progress['value'] = 0
            self._set_status('Failed: ' + (last_err or 'Download failed.'), ERR)

    def _on_saved(self, data):
        run_id = data.get('run_id')
        self.active_runs.pop(run_id, None)
        text = data.get('text', 'Download finished.')
        url = data.get('url', '')
        self._batch_saved += 1
        self._last_saved_text = text
        self._record_history({
            'time': datetime.now().strftime('%Y-%m-%d %H:%M'), 'url': url,
            'status': 'saved', 'name': data.get('name', ''),
            'path': data.get('path', ''), 'error': ''})
        message = text[7:] if text.startswith('Saved: ') else text
        self._notify_finished(message, data.get('path', ''))
        if self._cancelling:
            if not self.active_runs:
                self._on_cancelled({'url': url})
            return
        self._pump_queue()
        if not self.active_runs:
            self._finish_batch()
        else:
            self._refresh_queue_ui()

    def _notify_finished(self, message, path=''):
        if _windows_toasts_enabled():
            threading.Thread(target=notify, args=('Download finished', message, path),
                             daemon=True).start()
        else:
            self._show_fallback_toast(message, path)

    def _show_fallback_toast(self, message, path=''):
        old = getattr(self, 'toast_win', None)
        if old is not None:
            try:
                old.destroy()
            except tk.TclError:
                pass
        win = self.toast_win = tk.Toplevel(self.root)
        win.overrideredirect(True)
        win.attributes('-topmost', True)
        win.configure(bg=BG)
        outer = tk.Frame(win, bg=SURFACE, highlightthickness=1,
                         highlightbackground=ACCENT, padx=14, pady=10)
        outer.pack(fill='both', expand=True)
        tk.Label(outer, text='Download finished', font=('Segoe UI', 10, 'bold'),
                 bg=SURFACE, fg=TEXT, anchor='w').pack(fill='x')
        tk.Label(outer, text=message, font=('Segoe UI', 9), bg=SURFACE, fg=MUTED,
                 anchor='w', justify='left', wraplength=280).pack(fill='x', pady=(3, 0))
        tk.Label(outer, text='Click to open', font=('Segoe UI', 8), bg=SURFACE,
                 fg=ACCENT, anchor='w').pack(fill='x', pady=(6, 0))

        def close(_event=None):
            try:
                win.destroy()
            except tk.TclError:
                pass
            if getattr(self, 'toast_win', None) is win:
                self.toast_win = None

        def open_path(_event=None):
            close()
            if path:
                try:
                    target = Path(path)
                    if target.exists():
                        os.startfile(str(target))
                    elif target.parent.exists():
                        os.startfile(str(target.parent))
                except OSError:
                    pass

        for widget in (win, outer, *outer.winfo_children()):
            widget.bind('<Button-1>', open_path)
        win.update_idletasks()
        width = max(win.winfo_reqwidth(), 220)
        height = win.winfo_reqheight()
        x = max(0, win.winfo_screenwidth() - width - 20)
        y = max(0, win.winfo_screenheight() - height - 70)
        win.geometry(f'{width}x{height}+{x}+{y}')
        win.after(5000, close)

    def _on_error(self, data):
        run_id = data.get('run_id') if isinstance(data, dict) else None
        run = self.active_runs.pop(run_id, None)
        msg = data.get('msg', '') if isinstance(data, dict) else str(data)
        url = data.get('url', '') if isinstance(data, dict) else self.current_url
        short = self._short_error(msg)
        self._batch_failed += 1
        self._last_error_text = short
        if url:
            sub = run.get('subfolder', '') if run else ''
            self.failed_queue.append({'url': url, 'subfolder': sub, 'error': short})
            log_failure(url, short[:80] or 'download failed')
            self._record_history({
                'time': datetime.now().strftime('%Y-%m-%d %H:%M'), 'url': url,
                'status': 'failed', 'name': '', 'path': '', 'error': str(msg)[:500]})
        if self._cancelling:
            if not self.active_runs:
                self._on_cancelled({'url': url})
            return
        self._pump_queue()
        if not self.active_runs:
            self._finish_batch()
        else:
            self._refresh_queue_ui()

    def _on_cancelled(self, data):
        run_id = data.get('run_id') if isinstance(data, dict) else None
        self.active_runs.pop(run_id, None)
        if self.active_runs:
            self._refresh_queue_ui()
            return
        was_cancel_all = self._cancelling
        self._reset_run()
        if not was_cancel_all:
            self._pump_queue()
        if not self.active_runs:
            self._sync_action_buttons()
            self.progress['value'] = 0
            msg = 'Cancelled. Waiting items paused.' if (was_cancel_all and self.queue) else 'Cancelled.'
            self._set_status(msg, TEXT)

    @staticmethod
    def _short_error(msg):
        text = re.sub(r'\s+', ' ', str(msg)).strip()
        text = re.sub(r'^ERROR:\s*', '', text)
        text = re.sub(r'^\[[^\]]+\]\s+\S+:\s*', '', text)
        text = re.sub(r'^Download failed:\s*', '', text, flags=re.I)
        if len(text) > 110:
            text = text[:107] + '...'
        return text or 'Download failed.'

    # ----- folder, embedded phone server, QR --------------------------------

    def _open_folder(self):
        try:
            self.output_dir.mkdir(parents=True, exist_ok=True)
            os.startfile(str(self.output_dir))
        except OSError as exc:
            self._set_status(f'Could not open folder: {exc}', ERR)

    def _change_folder(self):
        try:
            chosen = filedialog.askdirectory(
                parent=self.root, initialdir=str(self.output_dir),
                title='Choose save folder', mustexist=False)
        except Exception as exc:
            self._set_status(f'Could not open folder picker: {exc}', ERR)
            return
        if not chosen:
            return
        self.output_dir = Path(chosen)
        self.output_dir.mkdir(parents=True, exist_ok=True)
        self.folder_var.set(_short_path(self.output_dir))
        settings = load_settings()
        settings['save_dir'] = str(self.output_dir)
        save_settings(settings)
        if self._own_server_alive():
            self.media_server.set_root(self.output_dir)
        self._set_status(f'Save folder: {self.output_dir}', TEXT)

    def _own_server_alive(self):
        return self.media_server is not None and self.media_server.alive()

    def _server_running(self):
        return self._own_server_alive() or self._external_media

    @staticmethod
    def _probe_media_server(port):
        if not _port_open(port):
            return False
        try:
            with urllib.request.urlopen(f'http://127.0.0.1:{port}/', timeout=0.6) as response:
                if response.headers.get('X-Media-Server') == 'gofile-downloads':
                    return True
                body = response.read(12000).decode('utf-8', 'replace')
            return 'Local network only.' in body
        except Exception:
            return False

    def _phone_port(self):
        return self.server_port if self._own_server_alive() else self.base_port

    def _phone_address(self):
        return f'http://{get_lan_ip()}:{self._phone_port()}/'

    def _update_server_ui(self):
        running = self._server_running()
        if self._own_server_alive():
            self.server_btn.config(text='\u25cf Phone: On', fg=OK)
            self.phone_url_var.set(self._phone_address())
            self.phone_url_btn.config(fg=TEXT, state='normal', cursor='hand2')
        elif self._external_media:
            self.server_btn.config(text='\u25cf Phone: External', fg=OK)
            self.phone_url_var.set(self._phone_address())
            self.phone_url_btn.config(fg=TEXT, state='normal', cursor='hand2')
        else:
            self.server_btn.config(text='\u25cb Phone: Off', fg=MUTED)
            self.phone_url_var.set('Not sharing' if self._init_server_done else 'Starting...')
            self.phone_url_btn.config(fg=MUTED, state='disabled', cursor='arrow')
        if running and self._fw_blocked:
            if not self.fw_banner.winfo_manager():
                self.fw_banner.pack(fill='x', pady=(7, 0), before=self.phone_divider)
                self._fit_window()
        else:
            if self.fw_banner.winfo_manager():
                self.fw_banner.pack_forget()
                self._fit_window()
        self.qr_btn.config(
            state='normal' if running else 'disabled',
            cursor='hand2' if running else 'arrow')

    def _on_remote_enqueue(self, links, subfolder=''):
        valid = [u for u in links if _valid_link(u)]
        if not valid:
            return 0
        self.events.put(('remote_enqueue', {'links': valid, 'subfolder': subfolder}))
        return len(valid)

    def _get_queue_status(self):
        with self._queue_lock:
            snap = self._queue_snapshot
            return {
                'paused': snap['paused'],
                'active': list(snap['active']),
                'queued': list(snap['queued']),
                'failed': list(snap['failed']),
            }

    def _on_remote_queue_action(self, action, item_id=None, index=None):
        self.events.put(('queue_action', {'action': action, 'id': item_id, 'index': index}))
        return True

    def _apply_remote_queue_action(self, data):
        action = str(data.get('action') or '')
        if action == 'pause':
            self.queue_paused = True
            self._refresh_queue_ui()
            self._set_status('Queue paused from phone.', MUTED)
        elif action == 'resume':
            self.queue_paused = False
            self._refresh_queue_ui()
            if not self._cancelling:
                self._pump_queue()
            self._set_status('Queue resumed from phone.', TEXT)
        elif action == 'retry_failed':
            self._retry_failed()
        elif action == 'clear':
            self._clear_queue()
        elif action == 'cancel':
            try:
                rid = int(data.get('id'))
            except (TypeError, ValueError):
                return
            run = self.active_runs.get(rid)
            if run and run.get('cancel_event'):
                run['cancel_event'].set()
                self._set_status('Cancelling active download from phone...', TEXT)
        elif action in ('remove', 'move_up', 'move_down'):
            try:
                idx = int(data.get('index'))
            except (TypeError, ValueError):
                return
            if not (0 <= idx < len(self.queue)):
                return
            if action == 'remove':
                self.queue.pop(idx)
            elif action == 'move_up' and idx > 0:
                self.queue[idx], self.queue[idx - 1] = self.queue[idx - 1], self.queue[idx]
            elif action == 'move_down' and idx + 1 < len(self.queue):
                self.queue[idx], self.queue[idx + 1] = self.queue[idx + 1], self.queue[idx]
            save_queue(self.queue)
            self._refresh_queue_ui()

    def _change_pin(self):
        val = simpledialog.askstring(
            'Phone pairing PIN',
            '4-8 digit PIN (leave empty to turn off PIN):',
            initialvalue=self.server_pin,
            parent=self.root)
        if val is None:
            return
        clean = val.strip()
        if clean and (len(clean) > 12 or not clean.isdigit()):
            self._set_status('PIN must be digits only (e.g. 4 digits).', ERR)
            return
        self.server_pin = clean
        self.pin_var.set(f'PIN: {clean}' if clean else 'PIN: Off')
        self.pin_btn.config(text=self.pin_var.get())
        settings = load_settings()
        settings['server_pin'] = clean
        save_settings(settings)
        if self._own_server_alive():
            self.media_server.set_pin(clean)
        self._set_status(f'Phone PIN updated ({clean or "off"}).', TEXT)

    def _check_firewall_async(self, port):
        if self._fw_check_busy or os.name != 'nt':
            return
        self._fw_check_busy = True

        def worker():
            blocked = False
            try:
                ps = (
                    "$p = " + str(int(port)) + "; "
                    "$profiles = Get-NetConnectionProfile -ErrorAction SilentlyContinue | Where-Object { $_.NetworkCategory -ne 'DomainAuthenticated' }; "
                    "$need = if ($profiles | Where-Object { $_.NetworkCategory -eq 'Public' }) { 'Public' } else { 'Private' }; "
                    "$rules = Get-NetFirewallRule -Enabled True -Direction Inbound -Action Allow -ErrorAction SilentlyContinue | Where-Object { "
                    "$pf = $_ | Get-NetFirewallPortFilter -ErrorAction SilentlyContinue; "
                    "$pf -and ($pf.Protocol -eq 'TCP' -or $pf.Protocol -eq 'Any') -and ($pf.LocalPort -eq $p -or $pf.LocalPort -contains \"$p\" -or $pf.LocalPort -eq 'Any') -and "
                    "(($_.Profile -band 4) -or ($_.Profile -eq 'Any') -or ($_.Profile.ToString() -match $need) -or ($_.Profile.ToString() -eq 'NotApplicable')) "
                    "}; "
                    "$fw = Get-NetFirewallProfile -Name $need -ErrorAction SilentlyContinue; "
                    "if ($fw -and $fw.Enabled -and -not $rules) { 'BLOCKED' } else { 'OK' }"
                )
                flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
                res = subprocess.run(
                    ['powershell', '-NoProfile', '-Command', ps],
                    capture_output=True, text=True, timeout=6, creationflags=flags)
                if 'BLOCKED' in (res.stdout or ''):
                    blocked = True
            except Exception:
                blocked = False
            finally:
                self._fw_check_busy = False
            self.events.put(('firewall_check', blocked))

        threading.Thread(target=worker, daemon=True).start()

    def _fix_firewall(self):
        port = self._phone_port()
        rule_name = f'Media Downloader LAN {port}'
        cmd = (
            f'Start-Process netsh -Verb RunAs -Wait -ArgumentList '
            f'\'advfirewall firewall add rule name="{rule_name}" dir=in action=allow '
            f'protocol=TCP localport={port} profile=private,public\''
        )
        try:
            flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
            subprocess.Popen(['powershell', '-NoProfile', '-Command', cmd], creationflags=flags)
            self._fw_blocked = False
            self._update_server_ui()
            self._set_status(f'Approve Windows prompt to allow Wi-Fi port {port}.', TEXT)
            self.root.after(4000, lambda: self._own_server_alive() and self._check_firewall_async(port))
        except Exception as exc:
            self._set_status(f'Firewall update failed: {exc}', ERR)

    def _probe_async(self):
        if self._own_server_alive() or self._probe_busy:
            return
        self._probe_busy = True

        def probe():
            found = self._probe_media_server(self.base_port)
            self.events.put(('server_probe', found))

        threading.Thread(target=probe, daemon=True).start()

    def _init_server(self):
        self._probe_async()

    def _tick_server(self):
        try:
            if self.media_server is not None and not self.media_server.alive():
                self.media_server = None
                self.server_port = self.base_port
            if not self._own_server_alive():
                self._probe_async()
            self._update_server_ui()
        finally:
            self.root.after(1500, self._tick_server)

    def _pick_server_port(self):
        for port in [self.base_port, *range(self.base_port + 1, self.base_port + 21)]:
            if port > 65535:
                break
            if _port_open(port):
                continue
            try:
                with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
                    sock.bind(('0.0.0.0', port))
                return port
            except OSError:
                continue
        return None

    def _save_phone_pref(self, enabled):
        settings = load_settings()
        settings['phone_server'] = bool(enabled)
        save_settings(settings)

    def _toggle_server(self):
        if self._own_server_alive():
            self._stop_server()
            self._save_phone_pref(False)
            self._set_status('Phone sharing turned off.', MUTED)
        elif self._external_media:
            self._set_status(
                f'Phone server is already running externally on port {self.base_port}.', TEXT)
        else:
            self._save_phone_pref(True)
            self._start_server()
        self._update_server_ui()

    def _start_server(self, quiet=False):
        self._init_server_done = True
        port = self._pick_server_port()
        if port is None:
            if not quiet:
                self._set_status('Phone sharing needs a free port near 8080.', ERR)
            return
        try:
            self.output_dir.mkdir(parents=True, exist_ok=True)
            self.media_server = MediaServer(
                self.output_dir, port=port, pin=self.server_pin,
                on_enqueue=self._on_remote_enqueue,
                get_queue_status=self._get_queue_status,
                on_queue_action=self._on_remote_queue_action).start()
        except OSError as exc:
            self.media_server = None
            if not quiet:
                self._set_status(f'Could not start phone sharing: {exc}', ERR)
            return
        self.server_port = self.media_server.port
        self._external_media = False
        self._probe_busy = False
        self._check_firewall_async(self.server_port)
        if not quiet:
            self._set_status(f'Phone sharing on: {self._phone_address()}', OK)
        self._update_server_ui()

    def _stop_server(self):
        srv = self.media_server
        self.media_server = None
        if srv is not None:
            try:
                srv.stop()
            except Exception:
                pass
        self.server_port = self.base_port
        self._external_media = False
        self._probe_busy = False

    def _copy_to_clipboard(self, text):
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self.root.update_idletasks()
        self.last_seq = self._clipboard_seq()
        self.last_text = text

    def _copy_phone_url(self):
        if not self._server_running():
            return
        url = self._phone_address()
        self._copy_to_clipboard(url)
        self._set_status(f'Copied phone URL: {url}', TEXT)

    def _show_qr(self):
        if not self._server_running():
            self._set_status('Turn Phone sharing on first.', MUTED)
            return
        if qrcode is None:
            self._set_status('QR code needs the qrcode package.', ERR)
            return
        address = self._phone_address()
        qr_payload = f'{address}#pin={self.server_pin}' if self.server_pin else address
        try:
            qr = qrcode.QRCode(border=2, box_size=1)
            qr.add_data(qr_payload)
            qr.make(fit=True)
            matrix = qr.get_matrix()
        except Exception as exc:
            self._set_status(f'Could not make QR code: {exc}', ERR)
            return
        scale = 6
        size = len(matrix) * scale
        image = tk.PhotoImage(width=size, height=size)
        image.put('#ffffff', to=(0, 0, size, size))
        for y, row in enumerate(matrix):
            for x, dark in enumerate(row):
                if dark:
                    image.put('#000000', to=(x * scale, y * scale, (x + 1) * scale, (y + 1) * scale))
        if self.qr_win is not None and self.qr_win.winfo_exists():
            self.qr_win.destroy()
        win = self.qr_win = tk.Toplevel(self.root)
        win.title('Phone access')
        win.configure(bg=BG)
        win.resizable(False, False)
        win.transient(self.root)
        frame = tk.Frame(win, bg=BG, padx=18, pady=16)
        frame.pack()
        tk.Label(frame, text=address, font=('Segoe UI', 10, 'bold'),
                 bg=BG, fg=TEXT).pack(pady=(0, 4))
        pin_text = f'Phone PIN: {self.server_pin}' if self.server_pin else 'Phone PIN: Off'
        tk.Label(frame, text=pin_text, font=('Segoe UI', 9, 'bold'),
                 bg=BG, fg=ACCENT).pack(pady=(0, 10))
        tk.Label(frame, image=image, bg=BG, bd=0).pack()
        win._qr_image = image
        tk.Label(frame, text='Scan with LAN Media or your phone camera on Wi-Fi.',
                 font=('Segoe UI', 8), bg=BG, fg=MUTED).pack(pady=(12, 10))
        btns = tk.Frame(frame, bg=BG)
        btns.pack()
        self._pill_button(btns, 'Copy link', lambda: self._copy_to_clipboard(address), padx=12, pady=5).pack(side='left', padx=(0, 8))
        self._pill_button(btns, 'Close', win.destroy, padx=12, pady=5).pack(side='left')
        win.update_idletasks()
        rx, ry = self.root.winfo_rootx(), self.root.winfo_rooty()
        w = win.winfo_reqwidth()
        win.geometry(f'+{max(0, rx + (WINDOW_W - w) // 2)}+{max(0, ry + 20)}')
        win.lift()
        win.focus_force()

    # ----- history window ---------------------------------------------------

    def _open_history(self):
        if self.history_win is not None and self.history_win.winfo_exists():
            self.history_win.lift()
            self.history_win.focus_force()
            return
        win = self.history_win = tk.Toplevel(self.root)
        win.title('Download history')
        win.configure(bg=BG)
        win.geometry('560x360')
        win.minsize(480, 300)
        win.transient(self.root)
        frame = tk.Frame(win, bg=BG, padx=16, pady=14)
        frame.pack(fill='both', expand=True)

        search_row = tk.Frame(frame, bg=BG)
        search_row.pack(fill='x', pady=(0, 8))
        tk.Label(search_row, text='Search:', font=('Segoe UI', 9), bg=BG, fg=MUTED).pack(side='left', padx=(0, 8))
        self.history_search_var = tk.StringVar()
        search_entry = tk.Entry(
            search_row, textvariable=self.history_search_var, font=('Segoe UI', 9),
            bg=FIELD, fg=TEXT, insertbackground=TEXT, selectbackground=SELECT_BG,
            relief='flat', highlightthickness=1, highlightbackground=BORDER,
            highlightcolor=ACCENT)
        search_entry.pack(side='left', fill='x', expand=True, ipady=4)
        self.history_search_var.trace_add('write', lambda *_: self._fill_history_list())

        list_frame = tk.Frame(frame, bg=BG)
        list_frame.pack(fill='both', expand=True)
        self.history_list = tk.Listbox(
            list_frame, font=('Segoe UI', 9), bg=SURFACE, fg=TEXT,
            selectbackground=SELECT_BG, selectforeground=TEXT, activestyle='none',
            relief='flat', highlightthickness=1, highlightbackground=BORDER,
            highlightcolor=ACCENT, exportselection=False)
        scroll = tk.Scrollbar(
            list_frame, command=self.history_list.yview, bg=BG, troughcolor=BG,
            activebackground=BORDER, relief='flat', bd=0, highlightthickness=0, width=10)
        self.history_list.config(yscrollcommand=scroll.set)
        scroll.pack(side='right', fill='y', padx=(6, 0))
        self.history_list.pack(side='left', fill='both', expand=True)
        self.history_list.bind('<<ListboxSelect>>', self._on_history_select)
        self.history_list.bind('<Double-Button-1>', lambda _e: self._history_open())

        self.history_detail = tk.Text(
            frame, height=4, font=('Segoe UI', 8), bg=SURFACE, fg=MUTED,
            relief='flat', highlightthickness=1, highlightbackground=SURFACE_BORDER,
            wrap='word', padx=8, pady=6, insertbackground=TEXT, cursor='arrow')
        self.history_detail.pack(fill='x', pady=(10, 8))
        self.history_detail.config(state='disabled')

        btns = tk.Frame(frame, bg=BG)
        btns.pack(fill='x')
        self.history_open_btn = self._pill_button(btns, 'Open', self._history_open, padx=10, pady=4)
        self.history_open_btn.pack(side='left', padx=(0, 6))
        self.history_folder_btn = self._pill_button(btns, 'Open folder', self._history_open_folder, padx=10, pady=4)
        self.history_folder_btn.pack(side='left', padx=(0, 6))
        self.history_again_btn = self._pill_button(btns, 'Download again', self._history_download_again, padx=10, pady=4)
        self.history_again_btn.pack(side='left', padx=(0, 6))
        self.history_link_btn = self._pill_button(btns, 'Use link', self._history_use_link, padx=10, pady=4)
        self.history_link_btn.pack(side='left')
        self._pill_button(btns, 'Close', self._close_history, padx=10, pady=4).pack(side='right')

        win.bind('<Destroy>', self._on_history_destroy)
        self._fill_history_list()
        win.lift()
        win.focus_force()

    def _on_history_destroy(self, event):
        if event.widget is self.history_win:
            self.history_win = None

    def _fill_history_list(self):
        if self.history_win is None or not self.history_win.winfo_exists():
            return
        self.history_entries = load_history()
        query = (self.history_search_var.get().strip().lower() if self.history_search_var is not None else '')
        if query:
            self.history_displayed = [
                item for item in self.history_entries
                if query in str(item.get('name') or '').lower()
                or query in str(item.get('url') or '').lower()
                or query in str(item.get('path') or '').lower()
            ]
        else:
            self.history_displayed = list(self.history_entries)
        self.history_list.delete(0, 'end')
        self.history_selected = None
        if not self.history_displayed:
            msg = '  No matching history entries.' if query and self.history_entries else '  No downloads yet.'
            self.history_list.insert('end', msg)
        for item in self.history_displayed:
            ok = item.get('status') == 'saved'
            label = str(item.get('name') or item.get('url') or '')
            if len(label) > 52:
                label = label[:49] + '...'
            when = str(item.get('time', ''))
            self.history_list.insert('end', f"  {when}   {'Saved' if ok else 'Failed'}   {label}")
        self._history_show_details('')

    def _history_show_details(self, text):
        self.history_detail.config(state='normal')
        self.history_detail.delete('1.0', 'end')
        self.history_detail.insert('1.0', text)
        self.history_detail.config(state='disabled')

    def _on_history_select(self, _event=None):
        selection = self.history_list.curselection()
        if not selection or selection[0] >= len(self.history_displayed):
            self.history_selected = None
            self._history_show_details('')
            return
        entry = self.history_displayed[selection[0]]
        self.history_selected = entry
        lines = [f"{entry.get('time', '')}   {'Saved' if entry.get('status') == 'saved' else 'Failed'}"]
        if entry.get('url'):
            lines.append('Link: ' + str(entry['url']))
        if entry.get('path'):
            lines.append('Folder: ' + str(entry['path']))
        if entry.get('status') != 'saved' and entry.get('error'):
            lines.append('Error: ' + str(entry['error']))
        self._history_show_details('\n'.join(lines))

    def _history_open(self):
        entry = self.history_selected
        if not entry or entry.get('status') != 'saved' or not entry.get('path'):
            self._set_status('This entry has no saved file.', ERR)
            return
        path = Path(entry['path'])
        try:
            if path.exists():
                os.startfile(str(path))
            elif path.parent.exists():
                os.startfile(str(path.parent))
            else:
                self._set_status('The saved file is no longer there.', ERR)
        except OSError as exc:
            self._set_status(f'Could not open: {exc}', ERR)

    def _history_open_folder(self):
        entry = self.history_selected
        if not entry:
            return
        path = Path(entry['path']) if entry.get('path') else None
        folder = None
        if path is not None:
            folder = path if path.is_dir() else path.parent
        if folder is None or not folder.exists():
            folder = self.output_dir
        try:
            folder.mkdir(parents=True, exist_ok=True)
            os.startfile(str(folder))
        except OSError as exc:
            self._set_status(f'Could not open folder: {exc}', ERR)

    def _history_download_again(self):
        entry = self.history_selected
        url = str(entry.get('url') or '') if entry else ''
        if not url:
            return
        self._close_history()
        if self.downloading:
            added = self._enqueue([url], allow_entry=True)
            self._pump_queue()
            self._set_status('Added to downloads.' if added else 'Link is already queued.', TEXT)
        else:
            self._launch(url, force=True)
            self._pump_queue()

    def _history_use_link(self):
        entry = self.history_selected
        url = str(entry.get('url') or '') if entry else ''
        if not url:
            return
        self._close_history()
        self.link_var.set(url)
        if not self.downloading:
            self.root.lift()
            self.entry.focus_set()

    def _close_history(self):
        if self.history_win is not None and self.history_win.winfo_exists():
            self.history_win.destroy()

    # ----- update notice & self-update --------------------------------------

    def _start_update_check(self, manual=False):
        if self._checking_updates or self._app_updating:
            return
        self._checking_updates = True
        if manual:
            self.ver_btn.config(text='Checking...')
            if not self.downloading:
                self._set_status('Checking GitHub for updates...', MUTED)

        def worker():
            try:
                rel = fetch_latest_app_release(APP_VERSION)
                if rel:
                    self.events.put(('app_update', (rel, manual)))
                    return
                if manual:
                    self.events.put(('app_update_done', ('none', None)))
                    return
            except Exception as exc:
                if manual:
                    self.events.put(('app_update_done', ('err', str(exc))))
                    return
            # Silent startup fallback: notice newer yt-dlp releases for source runs.
            latest = latest_yt_dlp_version()
            current = yt_dlp_bundled_version()
            if latest and current and version_tuple(latest) > version_tuple(current):
                self.events.put(('update', (latest, current)))
            else:
                self.events.put(('app_update_done', ('silent', None)))

        threading.Thread(target=worker, daemon=True).start()

    def _on_app_update_found(self, data):
        rel, manual = data
        self._checking_updates = False
        self.ver_btn.config(text=f'v{APP_VERSION}')
        self.app_update = rel
        self.update_btn.config(text=f"Update {rel['tag']}")
        if not self.update_btn.winfo_manager():
            self.update_btn.pack(side='right', padx=(0, 8))
        self._fit_window()
        if manual:
            self._show_update_info()

    def _on_app_update_check_done(self, data):
        kind, msg = data
        self._checking_updates = False
        self.ver_btn.config(text=f'v{APP_VERSION}')
        if kind == 'none' and not self.downloading:
            self._set_status(f'Up to date (v{APP_VERSION}).', OK)
        elif kind == 'err' and not self.downloading:
            self._set_status(f'Update check failed: {msg}', ERR)

    def _show_update_ready(self, info):
        self._checking_updates = False
        self.update_latest, self.update_current = info
        if not self.app_update:
            self.update_btn.config(text='Update yt-dlp')
            if not self.update_btn.winfo_manager():
                self.update_btn.pack(side='right', padx=(0, 8))
            self._fit_window()

    def _show_update_info(self, _event=None):
        if self.app_update:
            if self._app_updating:
                return
            rel = self.app_update
            size_txt = f" ({_human_size(rel['size'])})" if rel.get('size') else ''
            if FROZEN:
                ok = messagebox.askyesno(
                    'App update available',
                    f"{rel['tag']} is available (current: v{APP_VERSION}){size_txt}.\n\n"
                    'Download and install this update automatically now?',
                    parent=self.root)
                if not ok:
                    return
                if self.downloading:
                    messagebox.showinfo(
                        'Download running',
                        'Wait for the active download to finish or pause before installing the update.',
                        parent=self.root)
                    return
                self._app_updating = True
                self.update_btn.config(state='disabled', text='Updating...')
                self._set_status(f"Downloading update {rel['tag']}...", TEXT)
                dest = Path(tempfile.gettempdir()) / rel['name']

                def dl_worker():
                    try:
                        def on_prog(got, total):
                            self.events.put(('app_update_progress', (got, total, rel['tag'])))
                        download_app_update(rel['url'], dest, rel.get('sha256'), on_progress=on_prog)
                        self.events.put(('app_update_installed', dest))
                    except Exception as exc:
                        self.events.put(('app_update_error', str(exc)))

                threading.Thread(target=dl_worker, daemon=True).start()
            else:
                url = rel.get('html_url') or 'https://github.com/dripdropfromablock/lan-media-suite/releases'
                if messagebox.askyesno(
                    'App update available',
                    f"{rel['tag']} is available (current: v{APP_VERSION}).\n\n"
                    'You are running from Python source. Open the GitHub Release page?',
                    parent=self.root):
                    webbrowser.open(url)
            return

        script = find_project_file('rebuild.ps1')
        hint = f'Close the app, then run {script or "rebuild.ps1"}.'
        messagebox.showinfo(
            'Update available',
            f'yt-dlp {self.update_latest} is available.\n'
            f'This app has yt-dlp {self.update_current}.\n\n{hint}',
            parent=self.root)

    def _on_app_update_progress(self, data):
        got, total, tag = data
        if not self._app_updating:
            return
        if total > 0:
            pct = int(got * 100 / total)
            self.progress['value'] = pct
            self._set_status(f'Downloading {tag}... {pct}%', TEXT)
        else:
            self._set_status(f'Downloading {tag}... {_human_size(got)}', TEXT)

    def _on_app_update_downloaded(self, new_exe):
        self._app_updating = False
        try:
            launch_windows_self_update(new_exe, Path(sys.executable))
            self._quit_app()
        except Exception as exc:
            self.update_btn.config(state='normal', text='Update ready')
            self._set_status(f'Could not launch updater: {exc}', ERR)

    def _on_app_update_error(self, msg):
        self._app_updating = False
        tag = self.app_update['tag'] if self.app_update else 'available'
        self.update_btn.config(state='normal', text=f'Update {tag}')
        self._set_status(f'Update download failed: {msg}', ERR)

    def _init_tray(self):
        if WinTray is None:
            return
        tray = WinTray('Media Downloader', lambda act: self.events.put(('tray_action', act)))
        if tray.start():
            self.tray = tray

    def _apply_tray_action(self, action):
        if action == 'show':
            self.root.deiconify()
            self.root.lift()
            self.root.focus_force()
        elif action == 'toggle_server':
            self._toggle_server()
        elif action == 'toggle_pause':
            self._toggle_pause_queue()
        elif action == 'quit':
            self._quit_app()

    def _on_root_destroy(self, event):
        if event.widget is self.root and not self._shutting_down:
            self._shutting_down = True
            if self.tray is not None:
                self.tray.stop()
                self.tray = None

    def _quit_app(self):
        self._shutting_down = True
        if self.tray is not None:
            self.tray.stop()
            self.tray = None
        self._stop_server()
        self.root.destroy()

    def _on_close(self):
        if self.tray is not None and (self._own_server_alive() or self.downloading or self.queue):
            self.root.withdraw()
            if not self._tray_notified:
                self._tray_notified = True
                notify('Media Downloader', 'Minimized to tray. Right-click tray icon to open or quit.')
            return
        self._quit_app()


def main():
    # Windowed PyInstaller builds have no stdout/stderr.
    if sys.stdout is None:
        sys.stdout = open(os.devnull, 'w', encoding='utf-8')
    if sys.stderr is None:
        sys.stderr = open(os.devnull, 'w', encoding='utf-8')
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:
        pass

    parser = argparse.ArgumentParser(description='Media Downloader UI')
    parser.add_argument('--custom-path', metavar='PATH',
                        help='save files to <PATH>/Downloads instead of the default folder')
    args = parser.parse_args()

    mutex = _acquire_single_instance()
    if mutex is None:
        return  # already running: the old window was brought to the front

    root = None
    if DnDTk is not None:
        try:
            root = DnDTk()
        except Exception:
            root = None
    if root is None:
        root = tk.Tk()
    DownloaderApp(root, get_output_dir(args.custom_path))
    root.mainloop()


if __name__ == '__main__':
    main()
