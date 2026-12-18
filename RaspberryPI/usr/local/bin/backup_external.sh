#!/bin/bash
# Mirrors /mnt/External4T/backup/ to the 1T disk. Before that, deletes the AppleDouble files (._*)
# the Mac's NFS client leaves on the whole External4T and External4T-2 disks.
LOGFILE="/home/pi/rsync_external_backup.log"
SRC="/mnt/External4T/backup/"
DEST="/mnt/External1T/External4T.bak/backup/"
SRC_MOUNT="/mnt/External4T"
DEST_MOUNT="/mnt/External1T"
CLEAN_MOUNTS=("$SRC_MOUNT" "/mnt/External4T-2")
MARKER="$SRC/.backup_marker"

echo "=== $(date) ===" >> "$LOGFILE"

# Safeguard 1: both disks must be mounted
if ! mountpoint -q "$SRC_MOUNT"; then
    echo "ABORT: source $SRC_MOUNT is not mounted" >> "$LOGFILE"
    exit 1
fi
if ! mountpoint -q "$DEST_MOUNT"; then
    echo "ABORT: destination $DEST_MOUNT is not mounted" >> "$LOGFILE"
    exit 1
fi

# Safeguard 2: the source must hold the expected marker (also guards against an empty or wrong disk)
if [ ! -f "$MARKER" ]; then
    echo "ABORT: marker $MARKER missing - source not the expected backup volume" >> "$LOGFILE"
    exit 1
fi

# A failed cleanup must not stop the backup.
for mnt in "${CLEAN_MOUNTS[@]}"; do
    if ! nice -n 19 /usr/bin/python3 -I /usr/local/bin/cleanAppleDouble.py --delete "$mnt" >> "$LOGFILE" 2>&1; then
        echo "WARNING: AppleDouble cleanup of $mnt failed, backing up anyway" >> "$LOGFILE"
    fi
done

/usr/bin/rsync -av --delete "$SRC" "$DEST" >> "$LOGFILE" 2>&1
