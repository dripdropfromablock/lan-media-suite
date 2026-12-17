"""yt-dlp extractor plugin for vidsbro.com, vidrible.com and tribunvideo.com.

The page does not hold the video link directly. It loads a player frame,
which loads a player page (stream.php), which holds a single MP4 source.
Each step gives a fresh, short-lived token, so the link must be resolved
again for every download.
"""

import re
from html import unescape
from urllib.parse import urljoin

from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.utils import ExtractorError

_BASE = 'https://vidsbro.com'


class VidsbroIE(InfoExtractor):
    IE_NAME = 'vidsbro'
    IE_DESC = 'vidsbro.com, vidrible.com and tribunvideo.com'
    _VALID_URL = r'https?://(?:www\.)?(?:vidsbro\.com|vidrible\.com|tribunvideo\.com)/(?:d|e)/(?P<id>[A-Za-z0-9]+)'

    def _real_extract(self, url):
        video_id = self._match_id(url)

        # vidrible.com and tribunvideo.com only show a script redirect to
        # vidsbro.com, so always load the canonical vidsbro.com page.
        page_url = f'{_BASE}/d/{video_id}'
        webpage = self._download_webpage(page_url, video_id, 'Downloading video page', fatal=False)
        if not webpage:
            raise ExtractorError('The video page could not be loaded', expected=True, video_id=video_id)
        if 'Page no longer exists' in webpage or '404 Page Not Found' in webpage:
            raise ExtractorError('This video was removed or does not exist', expected=True, video_id=video_id)

        frame_path = self._search_regex(
            r"var\s+SRC\s*=\s*'([^']+)'", webpage, 'player frame', default=None)
        if not frame_path:
            raise ExtractorError('Could not find the player link on the page', video_id=video_id)
        frame_url = urljoin(page_url, unescape(frame_path))
        frame = self._download_webpage(
            frame_url, video_id, 'Downloading player frame', headers={'Referer': page_url})

        # The player link is either HTML-escaped in a prefetch link (&amp;)
        # or has JavaScript escapes (\u0026) inside the inline script.
        frame_text = unescape(frame.replace('\\u0026', '&'))
        stream_url = self._search_regex(
            r'((?:https?:)?//[^"\'\s<>]+/stream\.php\?[^"\'\s<>]+|/stream\.php\?[^"\'\s<>]+)',
            frame_text, 'video player page')
        stream_url = urljoin(_BASE + '/', stream_url)
        stream_page = self._download_webpage(
            stream_url, video_id, 'Downloading video player', headers={'Referer': frame_url})

        video_url = self._search_regex(
            r'<source\b[^>]*\bsrc="([^"]+)"', stream_page, 'video file')
        video_url = urljoin(stream_url, unescape(video_url))

        title = self._search_regex(
            r'<title>([^<]+)</title>', stream_page, 'title', default=video_id)
        title = unescape(title).strip() or video_id

        thumbnail = self._search_regex(
            r'<video\b[^>]*\bposter="([^"]+)"', stream_page, 'thumbnail', default=None)

        return {
            'id': video_id,
            'title': title,
            'url': video_url,
            'ext': 'mp4',
            'thumbnail': urljoin(stream_url, unescape(thumbnail)) if thumbnail else None,
            # The video CDN returns 403 without a Referer from the site.
            'http_headers': {'Referer': _BASE + '/'},
        }
