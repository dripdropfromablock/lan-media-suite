// LAN video server: serves a folder in place, with HTTP Range support.
import http from 'node:http';
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';

process.title = 'GoFileDownloads server';

const legacyDir = path.join(os.homedir(), 'Documents', 'GoFileDownloader', 'Downloads');
const ROOT = path.resolve(
  process.env.MEDIA_DIR || (fs.existsSync(legacyDir) ? legacyDir : path.join(os.homedir(), 'Downloads', 'MediaDownloader'))
);
const PORT = Number.parseInt(process.env.PORT, 10) || 8080;

const TYPES = {
  '.mp4': 'video/mp4', '.m4v': 'video/x-m4v', '.mov': 'video/quicktime',
  '.mkv': 'video/x-matroska', '.webm': 'video/webm', '.avi': 'video/x-msvideo',
  '.mpg': 'video/mpeg', '.mpeg': 'video/mpeg', '.ts': 'video/mp2t',
  '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png',
  '.gif': 'image/gif', '.webp': 'image/webp',
  '.txt': 'text/plain; charset=utf-8', '.srt': 'text/plain; charset=utf-8',
  '.vtt': 'text/vtt; charset=utf-8', '.json': 'application/json; charset=utf-8',
};

const esc = (s) => s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const isVideo = (name) => (TYPES[path.extname(name).toLowerCase()] || '').startsWith('video/');
const byName = (a, b) => a.localeCompare(b, 'ja');

function human(n) {
  if (n < 1024) return n + ' B';
  const u = ['KB', 'MB', 'GB', 'TB'];
  let i = -1;
  do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
  return n.toFixed(n < 10 ? 1 : 0) + ' ' + u[i];
}

// Request path -> real path inside ROOT, or null when the path is not allowed.
// Every segment must be one plain name, so "..", a drive or a UNC path cannot escape.
function resolveSafe(rawPath) {
  let names;
  try {
    names = rawPath.split('/').filter(Boolean).map((s) => decodeURIComponent(s));
  } catch {
    return null;
  }
  for (const name of names) {
    if (name === '.' || name === '..') return null;
    if (name.includes('\0') || name.includes('/') || name.includes('\\')) return null;
  }
  const abs = path.join(ROOT, ...names);
  const rel = path.relative(ROOT, abs);
  if (rel.startsWith('..') || path.isAbsolute(rel)) return null;
  return abs;
}

const CSS = `
:root{color-scheme:dark}
*{box-sizing:border-box}
body{margin:0;font-family:system-ui,-apple-system,"Segoe UI",sans-serif;background:#0d1117;color:#e6edf3}
header{position:sticky;top:0;background:#0d1117f2;backdrop-filter:blur(8px);border-bottom:1px solid #21262d;padding:14px 16px}
h1{font-size:17px;margin:0 0 3px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.sub{margin:0;font-size:12px;color:#8b949e}
.crumbs{padding:10px 16px 4px;font-size:13px;color:#8b949e;overflow-x:auto;white-space:nowrap}
.crumbs a{color:#58a6ff;text-decoration:none}
ul{list-style:none;margin:0;padding:0 8px 28px}
li a{display:flex;gap:12px;align-items:center;padding:13px 10px;border-bottom:1px solid #161b22;text-decoration:none;color:#e6edf3}
li a:active{background:#161b22}
.ic{flex:0 0 26px;text-align:center;font-size:18px}
.name{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:14px}
.size{flex:0 0 auto;font-size:11px;color:#8b949e}
.empty{padding:24px 16px;color:#8b949e;font-size:14px;margin:0}
footer{padding:0 16px 28px;font-size:11px;color:#6e7681}
`;

function renderListing(parts, dirs, files, total) {
  let acc = '';
  let crumbs = '<a href="/">Home</a>';
  for (const name of parts) {
    acc += '/' + encodeURIComponent(name);
    crumbs += ' <span>/</span> <a href="' + acc + '/">' + esc(name) + '</a>';
  }
  const row = (href, icon, name, size) =>
    '<li><a href="' + href + '"><span class="ic">' + icon + '</span>' +
    '<span class="name">' + esc(name) + '</span>' +
    (size ? '<span class="size">' + size + '</span>' : '') + '</a></li>';
  const rows = dirs.map((name) => row(encodeURIComponent(name) + '/', '📁', name, ''));
  for (const f of files) rows.push(row(encodeURIComponent(f.name), isVideo(f.name) ? '🎬' : '📄', f.name, human(f.size)));
  const body = rows.length ? rows.join('') : '<li><p class="empty">This folder is empty.</p></li>';
  const title = parts.length ? parts[parts.length - 1] : 'Videos';
  return '<!doctype html><html lang="en"><head><meta charset="utf-8">' +
    '<meta name="viewport" content="width=device-width,initial-scale=1"><title>' + esc(title) + '</title>' +
    '<style>' + CSS + '</style></head><body><header><h1>' + esc(title) + '</h1>' +
    '<p class="sub">' + dirs.length + ' folders \u00b7 ' + files.length + ' files \u00b7 ' + human(total) + '</p></header>' +
    '<div class="crumbs">' + crumbs + '</div><ul>' + body + '</ul>' +
    '<footer>Local network only. Stop it from the app or press Ctrl+C on the PC.</footer></body></html>';
}

function sendText(res, code, text, extra) {
  res.writeHead(code, { 'Content-Type': 'text/plain; charset=utf-8', ...extra });
  res.end(text);
}

async function handleDirectory(req, res, abs, rawPath, parts) {
  if (!rawPath.endsWith('/')) {
    res.writeHead(301, { Location: rawPath + '/' });
    return res.end();
  }
  const entries = await fsp.readdir(abs, { withFileTypes: true });
  const dirs = [];
  const files = [];
  for (const e of entries) {
    if (e.isDirectory()) {
      dirs.push(e.name);
    } else if (e.isFile()) {
      const st = await fsp.stat(path.join(abs, e.name)).catch(() => null);
      files.push({ name: e.name, size: st ? st.size : 0, mtime: st ? Math.floor(st.mtimeMs / 1000) : 0 });
    }
  }
  dirs.sort(byName);
  files.sort((a, b) => byName(a.name, b.name));
  const total = files.reduce((n, f) => n + f.size, 0);
  if (new URL(req.url, 'http://localhost').searchParams.get('json') === '1') {
    const base = '/' + parts.map(encodeURIComponent).join('/') + (parts.length ? '/' : '');
    res.writeHead(200, {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-cache',
      'X-Media-Server': 'gofile-downloads',
    });
    return res.end(JSON.stringify({
      title: parts.length ? parts[parts.length - 1] : 'Saved Videos',
      path: base,
      dirs: dirs.map((d) => ({ name: d, path: base + encodeURIComponent(d) + '/' })),
      files: files.map((f) => ({ name: f.name, path: base + encodeURIComponent(f.name), size: f.size, mtime: f.mtime, video: isVideo(f.name) })),
    }));
  }
  res.writeHead(200, {
    'Content-Type': 'text/html; charset=utf-8',
    'Cache-Control': 'no-cache',
    'X-Media-Server': 'gofile-downloads',
  });
  res.end(renderListing(parts, dirs, files, total));
}

function handleFile(req, res, abs, stat) {
  const size = stat.size;
  const headers = {
    'Content-Type': TYPES[path.extname(abs).toLowerCase()] || 'application/octet-stream',
    'Accept-Ranges': 'bytes',
    'Cache-Control': 'no-cache',
  };

  // Only one range is read. A malformed header is ignored and the whole file is sent,
  // which is allowed and is kinder to odd clients than a 416.
  const m = /^bytes=(\d*)-(\d*)$/.exec(String(req.headers.range || '').trim());
  const asked = Boolean(m) && !(m[1] === '' && m[2] === '');
  let start = 0;
  let end = size - 1;

  if (asked) {
    start = m[1] === '' ? size - Number(m[2]) : Number(m[1]);
    end = m[1] === '' || m[2] === '' ? size - 1 : Number(m[2]);
    start = Math.max(0, start);
    end = Math.min(end, size - 1);
    if (start >= size || start > end) {
      res.writeHead(416, { 'Accept-Ranges': 'bytes', 'Content-Range': 'bytes */' + size });
      return res.end();
    }
    headers['Content-Range'] = 'bytes ' + start + '-' + end + '/' + size;
  }

  headers['Content-Length'] = size === 0 ? 0 : end - start + 1;
  res.writeHead(asked ? 206 : 200, headers);
  if (req.method === 'HEAD' || size === 0) return res.end();

  const stream = fs.createReadStream(abs, { start, end });
  stream.on('error', () => res.destroy());
  res.on('close', () => stream.destroy());
  stream.pipe(res);
}

async function handle(req, res) {
  let rawPath;
  try {
    rawPath = new URL(req.url, 'http://localhost').pathname;
  } catch {
    return sendText(res, 400, 'Bad request');
  }
  if (rawPath === '/favicon.ico') {
    res.writeHead(204);
    return res.end();
  }
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    return sendText(res, 405, 'Method not allowed', { Allow: 'GET, HEAD' });
  }

  const abs = resolveSafe(rawPath);
  if (!abs) return sendText(res, 400, 'Bad path');

  const parts = path.relative(ROOT, abs).split(path.sep).filter(Boolean);
  const shown = ('/' + parts.join('/')).replace(/[\u0000-\u001f]/g, '?');
  console.log(new Date().toLocaleTimeString(), req.method, shown, req.headers.range ? '(range)' : '');

  try {
    const stat = await fsp.stat(abs);
    if (stat.isDirectory()) return await handleDirectory(req, res, abs, rawPath, parts);
    if (stat.isFile()) return handleFile(req, res, abs, stat);
    return sendText(res, 404, 'Not found');
  } catch (err) {
    if (err && err.code === 'ENOENT') return sendText(res, 404, 'Not found');
    if (err && (err.code === 'EACCES' || err.code === 'EPERM')) return sendText(res, 403, 'Not allowed');
    console.error(err);
    return sendText(res, 500, 'Server error');
  }
}

const server = http.createServer((req, res) => {
  handle(req, res).catch((err) => {
    console.error(err);
    try {
      if (res.headersSent) res.destroy();
      else sendText(res, 500, 'Server error');
    } catch {
      res.destroy();
    }
  });
});

const rootStat = fs.statSync(ROOT, { throwIfNoEntry: false });
if (!rootStat || !rootStat.isDirectory()) {
  console.error('Folder not found: ' + ROOT);
  process.exit(1);
}

server.listen(PORT, '0.0.0.0', () => {
  const urls = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const i of list || []) {
      if (i.family === 'IPv4' && !i.internal && !i.address.startsWith('169.254.')) urls.push(i.address);
    }
  }
  console.log('');
  console.log('GoFileDownloads is running');
  console.log('  Folder: ' + ROOT);
  console.log('  On PC:  http://127.0.0.1:' + PORT);
  for (const u of urls) console.log('  Phone:  http://' + u + ':' + PORT);
  console.log('');
  console.log('Anyone on this Wi-Fi can open this page. Stop with Ctrl+C.');
  console.log('');
});

server.on('error', (err) => {
  if (err.code === 'EADDRINUSE') {
    console.error('Port ' + PORT + ' is busy. Another copy of this server may be open. Close it, then start again.');
  } else {
    console.error(err);
  }
  process.exit(1);
});
