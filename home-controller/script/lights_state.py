#!/usr/bin/env python3
"""Saves the PWM lights of a running home-controller and sets them again after its restart.

    lights_state.py save FILE       before the application is stopped
    lights_state.py restore FILE    after it started again

Only lights that were on are set again; a light that was off is left as it is.
"""
import argparse
import json
import socket
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HOSTS = ('pi', 'pi.local')
START_TIMEOUT_SECONDS = 180
ROUNDS = 5
TOLERANCE = 0.02


def find_host(wait_seconds: float) -> str:
    """The first host that answers on port 80; right after a restart the application needs a while."""
    deadline = time.monotonic() + wait_seconds
    while True:
        for host in HOSTS:
            try:
                socket.create_connection((host, 80), timeout=2).close()
                return host
            except OSError:
                continue
        if time.monotonic() > deadline:
            raise SystemExit(f'none of {", ".join(HOSTS)} answers on port 80')
        time.sleep(3)


def read_lights(host: str) -> dict:
    with urllib.request.urlopen(f'http://{host}/rest/pwmLights/status', timeout=10) as response:
        return {light['id']: light for light in json.load(response)['pwmLights']}


def save(host: str, path: str) -> None:
    lights = read_lights(host)
    state = {light_id: {'name': light['name'], 'val': light['val']} for light_id, light in lights.items()}
    with open(path, 'w', encoding='utf-8') as f:
        json.dump(state, f, ensure_ascii=False, indent=2)
    on = [f'{light["name"]} {light["val"]:g}' for light in state.values() if light['val'] > 0]
    print(f'{len(state)} lights saved to {path}, {len(on)} on' + (': ' + ', '.join(on) if on else ''))


def wait_for_application(host: str) -> dict:
    deadline = time.monotonic() + START_TIMEOUT_SECONDS
    while True:
        try:
            return read_lights(host)
        except (OSError, ValueError, KeyError) as e:
            if time.monotonic() > deadline:
                raise SystemExit(f'the application does not answer after {START_TIMEOUT_SECONDS} s: {e}')
            time.sleep(3)


def restore(host: str, path: str) -> None:
    with open(path, encoding='utf-8') as f:
        wanted = {light_id: light for light_id, light in json.load(f).items() if light['val'] > 0}
    if not wanted:
        print('no light was on, nothing to set')
        return
    lights = wait_for_application(host)
    different = {}
    for attempt in range(ROUNDS):
        different = {light_id: light for light_id, light in wanted.items()
                     if light_id in lights and abs(lights[light_id]['val'] - light['val']) > TOLERANCE}
        if not different:
            break
        for light_id, light in different.items():
            query = urllib.parse.urlencode({'id': light_id, 'val': light['val']})
            urllib.request.urlopen(f'http://{host}/rest/pwmLights/action?{query}', timeout=10).close()
        time.sleep(3)
        lights = wait_for_application(host)
    for light_id, light in wanted.items():
        if light_id not in lights:
            print(f'{light["name"]} ({light_id}): no such light any more')
        elif light_id in different:
            print(f'{light["name"]} ({light_id}): NOT set, wanted {light["val"]:g}, is {lights[light_id]["val"]:g}')
        else:
            print(f'{light["name"]} ({light_id}): {lights[light_id]["val"]:g}')
    if different:
        sys.exit(1)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('command', choices=('save', 'restore'))
    parser.add_argument('file')
    parser.add_argument('--host', help=f'default: the first of {", ".join(HOSTS)} that answers')
    args = parser.parse_args()
    host = args.host or find_host(START_TIMEOUT_SECONDS if args.command == 'restore' else 0)
    try:
        if args.command == 'save':
            save(host, args.file)
        else:
            restore(host, args.file)
    except (OSError, ValueError, KeyError) as e:
        raise SystemExit(f'{args.command} failed: {type(e).__name__}: {e}')


if __name__ == '__main__':
    main()
