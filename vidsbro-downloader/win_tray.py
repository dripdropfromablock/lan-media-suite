"""Minimal zero-dependency Windows system tray helper using Win32 Shell_NotifyIconW."""

import os
import threading

if os.name == 'nt':
    import ctypes
    from ctypes import wintypes

    user32 = ctypes.windll.user32
    shell32 = ctypes.windll.shell32
    gdi32 = ctypes.windll.gdi32
    kernel32 = ctypes.windll.kernel32

    LRESULT = ctypes.c_ssize_t
    WPARAM = ctypes.c_size_t
    LPARAM = ctypes.c_ssize_t
    WNDPROC = ctypes.WINFUNCTYPE(LRESULT, wintypes.HWND, wintypes.UINT, WPARAM, LPARAM)

    user32.DefWindowProcW.argtypes = (wintypes.HWND, wintypes.UINT, WPARAM, LPARAM)
    user32.DefWindowProcW.restype = LRESULT
    user32.CreateWindowExW.argtypes = (
        wintypes.DWORD, wintypes.LPCWSTR, wintypes.LPCWSTR, wintypes.DWORD,
        ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
        wintypes.HWND, wintypes.HMENU, wintypes.HINSTANCE, wintypes.LPVOID,
    )
    user32.CreateWindowExW.restype = wintypes.HWND
    user32.PostMessageW.argtypes = (wintypes.HWND, wintypes.UINT, WPARAM, LPARAM)
    user32.SetForegroundWindow.argtypes = (wintypes.HWND,)
    user32.TrackPopupMenu.argtypes = (
        wintypes.HMENU, wintypes.UINT, ctypes.c_int, ctypes.c_int,
        ctypes.c_int, wintypes.HWND, ctypes.c_void_p,
    )
    kernel32.GetModuleHandleW.argtypes = (wintypes.LPCWSTR,)
    kernel32.GetModuleHandleW.restype = wintypes.HINSTANCE

    WM_USER = 0x0400
    WM_TRAY = WM_USER + 20
    WM_CLOSE = 0x0010
    WM_DESTROY = 0x0002
    WM_COMMAND = 0x0111
    WM_LBUTTONUP = 0x0202
    WM_RBUTTONUP = 0x0205
    NIM_ADD = 0x00000000
    NIM_DELETE = 0x00000002
    NIF_MESSAGE = 0x00000001
    NIF_ICON = 0x00000002
    NIF_TIP = 0x00000004
    TPM_RIGHTBUTTON = 0x0002
    MF_STRING = 0x0000
    MF_SEPARATOR = 0x0800

    class WNDCLASSEXW(ctypes.Structure):
        _fields_ = [
            ('cbSize', wintypes.UINT),
            ('style', wintypes.UINT),
            ('lpfnWndProc', WNDPROC),
            ('cbClsExtra', ctypes.c_int),
            ('cbWndExtra', ctypes.c_int),
            ('hInstance', wintypes.HINSTANCE),
            ('hIcon', wintypes.HICON),
            ('hCursor', wintypes.HANDLE),
            ('hbrBackground', wintypes.HBRUSH),
            ('lpszMenuName', wintypes.LPCWSTR),
            ('lpszClassName', wintypes.LPCWSTR),
            ('hIconSm', wintypes.HICON),
        ]

    class NOTIFYICONDATAW(ctypes.Structure):
        _fields_ = [
            ('cbSize', wintypes.DWORD),
            ('hWnd', wintypes.HWND),
            ('uID', wintypes.UINT),
            ('uFlags', wintypes.UINT),
            ('uCallbackMessage', wintypes.UINT),
            ('hIcon', wintypes.HICON),
            ('szTip', wintypes.WCHAR * 128),
            ('dwState', wintypes.DWORD),
            ('dwStateMask', wintypes.DWORD),
            ('szInfo', wintypes.WCHAR * 256),
            ('uTimeoutOrVersion', wintypes.UINT),
            ('szInfoTitle', wintypes.WCHAR * 64),
            ('dwInfoFlags', wintypes.DWORD),
            ('guidItem', ctypes.c_byte * 16),
            ('hBalloonIcon', wintypes.HICON),
        ]

    class ICONINFO(ctypes.Structure):
        _fields_ = [
            ('fIcon', wintypes.BOOL),
            ('xHotspot', wintypes.DWORD),
            ('yHotspot', wintypes.DWORD),
            ('hbmMask', wintypes.HBITMAP),
            ('hbmColor', wintypes.HBITMAP),
        ]


def _make_tray_icon():
    """Draw a minimal 16x16 dark-slate + cyan play icon in memory."""
    w, h = 16, 16
    px = bytearray(w * h * 4)
    # BGRA byte order
    bg = (0x26, 0x1C, 0x17, 0xFF)
    accent = (0xF8, 0xBD, 0x38, 0xFF)
    for y in range(h):
        for x in range(w):
            i = (y * w + x) * 4
            # Small centered right-pointing triangle inside 16x16 badge
            in_tri = 5 <= x <= 11 and abs(y - 7.5) <= (11 - x) * 0.65
            px[i:i + 4] = accent if in_tri else bg
    buf = (ctypes.c_ubyte * len(px)).from_buffer(px)
    hbm_color = gdi32.CreateBitmap(w, h, 1, 32, buf)
    mask_buf = (ctypes.c_ubyte * ((w // 8) * h))()
    hbm_mask = gdi32.CreateBitmap(w, h, 1, 1, mask_buf)
    info = ICONINFO(True, 0, 0, hbm_mask, hbm_color)
    hicon = user32.CreateIconIndirect(ctypes.byref(info))
    gdi32.DeleteObject(hbm_color)
    gdi32.DeleteObject(hbm_mask)
    return hicon


class WinTray:
    """Background system tray icon controller for Windows."""

    def __init__(self, tooltip, on_action):
        self.tooltip = str(tooltip or 'Media Downloader')[:120]
        self.on_action = on_action
        self._hwnd = None
        self._hicon = None
        self._nid = None
        self._thread = None
        self._ready = threading.Event()
        self._started = False
        self._wndproc = None

    def start(self):
        if os.name != 'nt':
            return False
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()
        self._ready.wait(timeout=2)
        return self._started

    def _run(self):
        try:
            hinst = kernel32.GetModuleHandleW(None)
            cls_name = f'VidsbroTray_{os.getpid()}_{id(self)}'

            def wndproc(hwnd, msg, wparam, lparam):
                if msg == WM_TRAY:
                    if lparam == WM_LBUTTONUP:
                        self.on_action('show')
                    elif lparam == WM_RBUTTONUP:
                        self._show_menu(hwnd)
                    return 0
                if msg == WM_COMMAND:
                    cmd = wparam & 0xFFFF
                    actions = {1001: 'show', 1002: 'toggle_server', 1003: 'toggle_pause', 1004: 'quit'}
                    if cmd in actions:
                        self.on_action(actions[cmd])
                    return 0
                if msg == WM_CLOSE:
                    user32.DestroyWindow(hwnd)
                    return 0
                if msg == WM_DESTROY:
                    if self._nid is not None:
                        shell32.Shell_NotifyIconW(NIM_DELETE, ctypes.byref(self._nid))
                    user32.PostQuitMessage(0)
                    return 0
                return user32.DefWindowProcW(hwnd, msg, wparam, lparam)

            self._wndproc = WNDPROC(wndproc)
            wc = WNDCLASSEXW()
            wc.cbSize = ctypes.sizeof(WNDCLASSEXW)
            wc.lpfnWndProc = self._wndproc
            wc.hInstance = hinst
            wc.lpszClassName = cls_name
            user32.RegisterClassExW(ctypes.byref(wc))

            hwnd = user32.CreateWindowExW(0, cls_name, cls_name, 0, 0, 0, 0, 0, 0, 0, hinst, None)
            if not hwnd:
                return
            self._hwnd = hwnd
            self._hicon = _make_tray_icon() or user32.LoadIconW(0, 32512)
            nid = NOTIFYICONDATAW()
            nid.cbSize = ctypes.sizeof(NOTIFYICONDATAW)
            nid.hWnd = hwnd
            nid.uID = 1
            nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP
            nid.uCallbackMessage = WM_TRAY
            nid.hIcon = self._hicon
            nid.szTip = self.tooltip
            self._nid = nid
            self._started = bool(shell32.Shell_NotifyIconW(NIM_ADD, ctypes.byref(nid)))
        except Exception:
            self._started = False
        finally:
            self._ready.set()

        if not self._started:
            return
        msg = wintypes.MSG()
        while user32.GetMessageW(ctypes.byref(msg), 0, 0, 0) > 0:
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))
        if self._hicon:
            user32.DestroyIcon(self._hicon)
            self._hicon = None

    def _show_menu(self, hwnd):
        menu = user32.CreatePopupMenu()
        if not menu:
            return
        user32.AppendMenuW(menu, MF_STRING, 1001, 'Open Media Downloader')
        user32.AppendMenuW(menu, MF_STRING, 1002, 'Toggle Phone Sharing')
        user32.AppendMenuW(menu, MF_STRING, 1003, 'Pause / Resume Queue')
        user32.AppendMenuW(menu, MF_SEPARATOR, 0, None)
        user32.AppendMenuW(menu, MF_STRING, 1004, 'Quit')
        pt = wintypes.POINT()
        user32.GetCursorPos(ctypes.byref(pt))
        user32.SetForegroundWindow(hwnd)
        user32.TrackPopupMenu(menu, TPM_RIGHTBUTTON, pt.x, pt.y, 0, hwnd, None)
        user32.DestroyMenu(menu)

    def stop(self):
        if self._hwnd:
            try:
                user32.PostMessageW(self._hwnd, WM_CLOSE, 0, 0)
            except Exception:
                pass
            self._hwnd = None
