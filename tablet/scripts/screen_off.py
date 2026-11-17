#!/usr/bin/env python3
"""Turns the tablet screen off through FreeKiosk (a real screen off needs Device Admin)."""

import argparse
import sys

from freekiosk import FreeKiosk, FreeKioskError, load_config


def main() -> None:
    argparse.ArgumentParser(description=__doc__).parse_args()
    kiosk = FreeKiosk.from_config(load_config())
    try:
        kiosk.screen_off()
        if kiosk.wait_for_screen(on=False):
            print("Screen off")
        else:
            sys.exit("Error: screen still reports on (is FreeKiosk a Device Admin?)")
    except FreeKioskError as e:
        sys.exit(f"Error: {e}")


if __name__ == "__main__":
    main()
