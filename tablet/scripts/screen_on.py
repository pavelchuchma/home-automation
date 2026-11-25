#!/usr/bin/env python3
"""Turns the tablet screen on through FreeKiosk without reloading the page."""

import argparse
import sys

from freekiosk import FreeKiosk, FreeKioskError, load_config


def main() -> None:
    argparse.ArgumentParser(description=__doc__).parse_args()
    kiosk = FreeKiosk.from_config(load_config())
    try:
        kiosk.screen_on()
        if kiosk.wait_for_screen(on=True):
            print("Screen on")
        else:
            sys.exit("Error: screen still reports off")
    except FreeKioskError as e:
        sys.exit(f"Error: {e}")


if __name__ == "__main__":
    main()
