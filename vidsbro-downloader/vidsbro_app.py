"""Entry point for VidsbroDownloader.exe.

Double-click: paste links one at a time.
With links as arguments: download them directly.

Usage:
    VidsbroDownloader.exe [url ...] [--custom-path <path>]
"""

import argparse
import sys

from common import LOG_FILE, download_any, get_output_dir, is_valid_url, log_failure


def parse_args(argv):
    parser = argparse.ArgumentParser(
        prog='VidsbroDownloader',
        description='Download videos from vidsbro.com, vidrible.com, tribunvideo.com and GoFile links.')
    parser.add_argument('urls', nargs='*', help='video or GoFile links (optional)')
    parser.add_argument('--custom-path', metavar='PATH',
                        help='save files to <PATH>/Downloads instead of the default folder')
    return parser.parse_args(argv)


def run_one(url, output_dir):
    """Download one link. Returns True on success."""
    if not is_valid_url(url):
        print('This link is not from vidsbro.com, vidrible.com, tribunvideo.com or gofile.io.')
        print('Examples: https://vidsbro.com/d/xxxxxxxxxxxx  https://gofile.io/d/xxxxxxxx')
        return False
    print(f'Link: {url}', flush=True)
    if download_any(url, output_dir):
        print('Download finished.')
        return True
    log_failure(url)
    print('Download failed. See the message above.')
    print(f'The link was written to: {LOG_FILE}')
    print('Tip: check that the link works in a browser and that VPN or WARP is off.')
    return False


def interactive(output_dir):
    print('Media Downloader')
    print(f'Save folder: {output_dir}')
    print()
    print('Paste a vidsbro.com, vidrible.com, tribunvideo.com, or gofile.io link,')
    print('then press Enter. Press Enter with no link to quit.')
    print()
    ok = True
    while True:
        try:
            url = input('Link: ').strip()
        except (EOFError, KeyboardInterrupt):
            print()
            break
        if not url:
            break
        print()
        if not run_one(url, output_dir):
            ok = False
        print()
    try:
        input('Press Enter to close.')
    except (EOFError, KeyboardInterrupt):
        pass
    return ok


def main(argv=None):
    args = parse_args(sys.argv[1:] if argv is None else argv)
    output_dir = get_output_dir(args.custom_path)
    if not args.urls:
        return 0 if interactive(output_dir) else 1
    results = [run_one(url, output_dir) for url in args.urls]
    return 0 if all(results) else 1


if __name__ == '__main__':
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print('\nStopped.')
        sys.exit(130)
