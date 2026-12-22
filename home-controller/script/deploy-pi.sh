#!/bin/bash

# Get the directory of the script
SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

# Configuration
# Pick whichever hostname currently resolves and answers on port 22 — `pi` over VPN, `pi.local` on LAN.
host=
for candidate in pi pi.local; do
    if nc -z -w 2 "$candidate" 22 2>/dev/null; then
        host=$candidate
        break
    fi
done
if [ -z "$host" ]; then
    echo "Neither 'pi' nor 'pi.local' is reachable on port 22." >&2
    exit 1
fi
echo "Using host: $host"
version=0.1.0

# Paths
BUILD_DIR="$SCRIPT_DIR/../app/build/distributions"
DEPLOY_DIR="/usr/local/bin/homeAutomation"

# Deployment
scp "$BUILD_DIR/home-controller-$version.tar" "$SCRIPT_DIR/runJar-debug.sh" "pi@$host:$DEPLOY_DIR/" || exit

# The restart loses the state of the lights: save it and set the lights again afterwards.
lights=$(mktemp)
if ! python3 "$SCRIPT_DIR/lights_state.py" save "$lights" --host "$host"; then
    echo "The lights could not be saved, they are not set again after the restart." >&2
    rm -f "$lights"
    lights=
fi

ssh -l pi "$host" < "$SCRIPT_DIR/finish-deploy.sh"

if [ -n "$lights" ]; then
    python3 "$SCRIPT_DIR/lights_state.py" restore "$lights" --host "$host" ||
        echo "Some lights could not be set again, see above." >&2
    rm -f "$lights"
fi
