"""Download one video from vidsbro/vidrible/tribunvideo or one GoFile link.

Usage:
    python downloader.py <url> [--custom-path <path>]
"""

import argparse
import sys

from common import LOG_FILE, download_any, get_output_dir, is_valid_url, log_failure


def main():
    parser = argparse.ArgumentParser(
        description='Download a video from vidsbro.com, vidrible.com, tribunvideo.com or a GoFile link.')
    parser.add_argument(
        'url',
        help='link, for example https://vidsbro.com/d/xxxxxxxxxxxx '
             'or https://gofile.io/d/xxxxxxxx')
    parser.add_argument('--custom-path', metavar='PATH',
                        help='save the file to <PATH>/Downloads instead of the default folder')
    args = parser.parse_args()

    if not is_valid_url(args.url):
        print('This link is not from vidsbro.com, vidrible.com, tribunvideo.com or gofile.io.')
        print('Examples: https://vidsbro.com/d/xxxxxxxxxxxx  https://gofile.io/d/xxxxxxxx')
        sys.exit(2)

    output_dir = get_output_dir(args.custom_path)
    print(f'Saving to: {output_dir}')
    print()
    if download_any(args.url, output_dir):
        print()
        print('Download finished.')
        return

    log_failure(args.url)
    print()
    print('Download failed. See the message above.')
    print(f'The link was written to: {LOG_FILE}')
    sys.exit(1)


if __name__ == '__main__':
    try:
        main()
    except KeyboardInterrupt:
        print('\nStopped.')
        sys.exit(130)
