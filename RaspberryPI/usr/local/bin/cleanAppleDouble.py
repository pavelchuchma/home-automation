#!/usr/bin/env python3
"""Delete the AppleDouble files (._<name>) that the macOS NFS client leaves on a disk.

Without --delete it only lists what it would delete. A file is deleted only when all of
these hold; anything else is left alone:

- its name starts with "._" and it is a regular file (no symlink, directory or device),
  on the same filesystem as the root (no descent into another mount);
- it is between 26 bytes and 1 MiB;
- it parses as AppleDouble version 2: magic 0x00051607, version 0x00020000, 1-16 entries
  with known entry IDs, every entry within the file;
- it carries no real resource fork: the resource fork entry is missing, empty, or the
  286-byte blank fork macOS writes ("This resource fork intentionally left blank").
  A real resource fork is data of its own, so such a file is kept and reported;
- it is still the same file (device, inode, size, mtime) right before the unlink.

Exit code: 0 done, 1 the root is not a mount point or could not be read, 2 bad arguments.
"""

import argparse
import os
import stat
import struct
import sys

MAGIC = 0x00051607
VERSION = 0x00020000
HEADER_SIZE = 26
ENTRY_SIZE = 12
MAX_ENTRIES = 16
MIN_SIZE = HEADER_SIZE
MAX_SIZE = 1024 * 1024
RESOURCE_FORK_ID = 2
KNOWN_ENTRY_IDS = range(1, 16)

_BLANK_FORK_HEADER = bytes.fromhex('00000100' '00000100' '00000000' '0000001e')
BLANK_RESOURCE_FORK = ((_BLANK_FORK_HEADER + b'This resource fork intentionally left blank   ').ljust(256, b'\0')
                       + _BLANK_FORK_HEADER + bytes.fromhex('00000000' '0000' '0000' '001c' '001e' 'ffff'))
assert len(BLANK_RESOURCE_FORK) == 286


def check_apple_double(data: bytes) -> str | None:
    """Returns None when data is a removable AppleDouble file, otherwise why it is not."""
    size = len(data)
    if size < HEADER_SIZE:
        return 'too short for an AppleDouble header'
    magic, version = struct.unpack_from('>II', data, 0)
    if magic != MAGIC:
        return f'magic {magic:#010x} is not AppleDouble'
    if version != VERSION:
        return f'AppleDouble version {version:#010x} is not 2'
    (count,) = struct.unpack_from('>H', data, 24)
    if not 1 <= count <= MAX_ENTRIES:
        return f'{count} entries'
    header_end = HEADER_SIZE + count * ENTRY_SIZE
    if header_end > size:
        return 'entry table runs past the end of the file'
    for i in range(count):
        entry_id, offset, length = struct.unpack_from('>III', data, HEADER_SIZE + i * ENTRY_SIZE)
        if entry_id not in KNOWN_ENTRY_IDS:
            return f'unknown entry ID {entry_id}'
        if offset < header_end or offset + length > size:
            return f'entry {entry_id} lies outside the file'
        if entry_id == RESOURCE_FORK_ID and length > 0 \
                and data[offset:offset + length] != BLANK_RESOURCE_FORK:
            return f'holds a real resource fork ({length} bytes)'
    return None


def same_file(a: os.stat_result, b: os.stat_result) -> bool:
    return (a.st_dev, a.st_ino, a.st_size, a.st_mtime_ns) == (b.st_dev, b.st_ino, b.st_size, b.st_mtime_ns)


def device_of(path: str) -> int | None:
    try:
        return os.lstat(path).st_dev
    except OSError:
        return None


def examine(path: str, root_dev: int) -> tuple[str | None, os.stat_result | None]:
    """Returns (reason to keep, None) or (None, stat of the file to delete)."""
    try:
        st = os.lstat(path)
    except OSError as e:
        return f'cannot stat: {e.strerror}', None
    if not stat.S_ISREG(st.st_mode):
        return 'not a regular file', None
    if st.st_dev != root_dev:
        return 'on another filesystem', None
    if not MIN_SIZE <= st.st_size <= MAX_SIZE:
        return f'size {st.st_size} out of range', None
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    except OSError as e:
        return f'cannot open: {e.strerror}', None
    try:
        if not same_file(os.fstat(fd), st):
            return 'changed while being checked', None
        data = os.read(fd, MAX_SIZE + 1)
    finally:
        os.close(fd)
    if len(data) != st.st_size:
        return 'changed while being read', None
    return check_apple_double(data), st


def clean(root: str, delete: bool, out=sys.stdout) -> int:
    root = os.path.abspath(root)
    if not os.path.ismount(root):
        print(f'ABORT: {root} is not a mount point', file=out)
        return 1
    try:
        root_dev = os.lstat(root).st_dev
    except OSError as e:
        print(f'ABORT: cannot stat {root}: {e.strerror}', file=out)
        return 1

    deleted = kept = failed = 0
    unreadable = []
    action = 'deleted' if delete else 'would delete'
    for dir_path, dir_names, file_names in os.walk(root, onerror=unreadable.append):
        # Directories on another filesystem are not walked at all.
        dir_names[:] = [d for d in dir_names if device_of(os.path.join(dir_path, d)) == root_dev]
        for name in file_names:
            if not name.startswith('._') or name == '._':
                continue
            path = os.path.join(dir_path, name)
            reason, st = examine(path, root_dev)
            if reason is not None:
                kept += 1
                print(f'kept: {path}: {reason}', file=out)
                continue
            if delete:
                try:
                    if not same_file(os.lstat(path), st):
                        kept += 1
                        print(f'kept: {path}: changed before the delete', file=out)
                        continue
                    os.unlink(path)
                except OSError as e:
                    failed += 1
                    print(f'failed: {path}: {e.strerror}', file=out)
                    continue
            deleted += 1
            print(f'{action}: {path}', file=out)
    summary = f'AppleDouble cleanup of {root}: {action} {deleted}, kept {kept}, failed {failed}'
    if unreadable:
        summary += f', {len(unreadable)} directories not readable (first: {unreadable[0]})'
    print(summary, file=out)
    return 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description='Delete macOS AppleDouble files (._*) under a mount point.')
    parser.add_argument('root', help='mount point to clean, e.g. /mnt/External4T')
    parser.add_argument('--delete', action='store_true', help='really delete; without it the files are only listed')
    args = parser.parse_args(argv)
    return clean(args.root, args.delete)


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
