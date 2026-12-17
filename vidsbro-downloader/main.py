"""Download every link listed in URLs.txt (one link per line).

Links can be vidsbro.com, vidrible.com, tribunvideo.com videos or gofile.io links.

Usage:
    python main.py [--custom-path <path>]
"""

import argparse
import sys

from common import LOG_FILE, SCRIPT_DIR, download_any, get_output_dir, is_valid_url, log_failure

URLS_FILE = SCRIPT_DIR / 'URLs.txt'


def read_urls(path):
    if not path.exists():
        return []
    urls = []
    for raw in path.read_text(encoding='utf-8').splitlines():
        line = raw.strip()
        if line and not line.startswith('#'):
            urls.append(line)
    return urls


def main():
    parser = argparse.ArgumentParser(
        description='Download all links in URLs.txt (vidsbro/vidrible/tribunvideo videos or gofile.io links).')
    parser.add_argument('--custom-path', metavar='PATH',
                        help='save files to <PATH>/Downloads instead of the default folder')
    args = parser.parse_args()

    urls = read_urls(URLS_FILE)
    if not urls:
        print(f'No links found. Add one link per line to: {URLS_FILE}')
        sys.exit(1)

    output_dir = get_output_dir(args.custom_path)
    print(f'Saving to: {output_dir}')
    print(f'{len(urls)} link(s) to process.')
    print()

    failed = []
    for index, url in enumerate(urls, 1):
        print(f'[{index}/{len(urls)}] {url}')
        if not is_valid_url(url):
            print('Skipped: this link is not from vidsbro.com, vidrible.com, tribunvideo.com or gofile.io.')
            failed.append(url)
            log_failure(url, 'unsupported link')
        elif download_any(url, output_dir):
            print('Done.')
        else:
            failed.append(url)
            log_failure(url)
            print('Failed.')
        print()

    if failed:
        print(f'Finished with {len(failed)} failed link(s):')
        for url in failed:
            print('  ' + url)
        print(f'Failed links were written to: {LOG_FILE}')
        sys.exit(1)
    print(f'All {len(urls)} link(s) finished.')


if __name__ == '__main__':
    try:
        main()
    except KeyboardInterrupt:
        print('\nStopped.')
        sys.exit(130)
