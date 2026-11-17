#!/usr/bin/env python3
"""Wakes the tablet and shows a page in FreeKiosk; reloads it when it is already shown."""

import argparse
import sys

from freekiosk import FreeKiosk, FreeKioskError, load_config, same_page


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("url", nargs="?", help="page to show (default: page_url from tablet.local.ini)")
    args = parser.parse_args()

    config = load_config()
    url = args.url or config.get("page_url")
    if not url:
        sys.exit("No page URL: pass it as an argument or set page_url in tablet.local.ini.")

    kiosk = FreeKiosk.from_config(config)
    try:
        kiosk.screen_on()
        if not kiosk.wait_for_screen(on=True):
            print("Warning: screen still reports off", file=sys.stderr)
        if same_page(kiosk.current_url(), url):
            kiosk.reload()
            print(f"Screen on, reloaded {url}")
        else:
            kiosk.load_url(url)
            print(f"Screen on, loaded {url}")
    except FreeKioskError as e:
        sys.exit(f"Error: {e}")


if __name__ == "__main__":
    main()
