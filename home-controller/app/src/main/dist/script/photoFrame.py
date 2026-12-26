#!/usr/bin/env python3
"""Prepares the photos of the photo frame on the wall tablet.

Commands:

  prepare-day-set  walks the photo folders, writes the index, refreshes the GeoNames data,
                   draws the daily set, resizes its photos into the cache and switches to
                   the new set
  prepare-day      writes the photo list of one day from the index and resizes a batch of
                   its photos around a given photo, nearest first
  block-photo      blocks a photo for good: adds its file name to the folder config and takes
                   the photo out of the index, the active set and the cache
  rotate-photo     turns the original of a photo by its EXIF orientation, without touching the
                   image data, and makes its resized photo again

The script is the only writer under the photo-frame directory; home-controller only reads
there. Layout of that directory:

  index                    every photo of the included folders: dayKey <tab> time <tab> path
  current                  name of the manifest of the active daily set, e.g. sets/2026-11-25.json
  sets/<date>.json         manifest of a daily set
  cache/<dayKey>/<id>.jpg  resized photos
  cache/<dayKey>/ready.jsonl  one JSON line per resized photo (id, size, EXIF orientation, date, location),
                           or {"id": ..., "failed": true} for a photo that cannot be read
  cache/<dayKey>/day.json  photos of the day in order (id, time, folder), written by prepare-day
  geonames/                cities500.txt and countryInfo.txt, downloaded by prepare-day-set
                           from download.geonames.org when missing or older than 60 days
  lock                     held by a running command

Needs Python 3.9 and Pillow (apt install python3-pil). See doc/photo-frame.md.
"""
from __future__ import annotations

import argparse
import datetime
import fcntl
import hashlib
import itertools
import json
import math
import os
import random
import re
import resource
import shutil
import signal
import struct
import sys
import time
import urllib.request
import zipfile
from typing import Callable, Dict, Iterable, Iterator, List, NamedTuple, Optional, Set, Tuple

PHOTO_EXTENSIONS = ('.jpg', '.jpeg')
JPEG_QUALITY = 85
MAX_LOCATION_DISTANCE_KM = 100.0
GEONAMES_URL = 'https://download.geonames.org/export/dump/'
GEONAMES_CITIES = 'cities500.txt'
GEONAMES_COUNTRIES = 'countryInfo.txt'
GEONAMES_ZIP = 'cities500.zip'
GEONAMES_MAX_AGE_DAYS = 60
DOWNLOAD_TIMEOUT_SECONDS = 300
# a file read while it was being copied fails only once
FAILED_RETRY_DAYS = 7
EXIT_FAILED = 1
EXIT_LOCK_BUSY = 3
EXIT_STOPPED = 4
EXIT_NOT_SHOWN = 5
DAY_KEY_PATTERN = re.compile(r'\d{4}-\d{2}-\d{2}|f-[0-9a-f]{12}')
PHOTO_ID_PATTERN = re.compile(r'[0-9a-f]{12}')
# EXIF orientations, each shown turned by 90 degrees clockwise against the one before it; the second row is mirrored
ORIENTATION_CYCLES = ((1, 6, 3, 8), (2, 7, 4, 5))
ORIENTATION_TAG = 0x0112
EXIF_HEADER = b'Exif\0\0'
XMP_HEADER = b'http://ns.adobe.com/xap/1.0/\0'
XMP_ORIENTATION = re.compile(rb'''(tiff:Orientation(?:\s*=\s*["']|>))[1-8](?=["'<])''')

# The three date formats of the file names: 2004_06_11-20_57_46, 2014-05-22 23.39.56, 20200908_083910.
NAME_PATTERNS = (
    re.compile(r'(\d{4})_(\d{2})_(\d{2})-(\d{2})_(\d{2})_(\d{2})'),
    re.compile(r'(\d{4})-(\d{2})-(\d{2}) (\d{2})\.(\d{2})\.(\d{2})'),
    re.compile(r'(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})'),
)

Log = Callable[[str], None]


def log_stdout(message: str) -> None:
    print(message, flush=True)


def display_text(text: str) -> str:
    """A file name as text for the page: its bytes that are not UTF-8 become U+FFFD."""
    return text.encode('utf-8', 'surrogateescape').decode('utf-8', 'replace')


def folder_name(path: str) -> str:
    """Folder of a photo with its parent, e.g. 'Rodinka/2005Q4', for the caption."""
    folder = os.path.dirname(path)
    names = [os.path.basename(os.path.dirname(folder)), os.path.basename(folder)]
    return display_text('/'.join(name for name in names if name))


class PhotoFrameError(Exception):
    pass


class LockBusy(Exception):
    pass


class Stopped(BaseException):
    """Raised by SIGTERM; a BaseException, so the resize of one photo does not swallow it."""


class RotatedNotShown(Exception):
    """The original of a photo is rotated, but its resized photo or the active set is not."""


# ---------------------------------------------------------------------------------------------
# Folder config


class FolderRules:
    """Absolute folder paths, a leading '!' excludes; the longest matching path wins.

    A '!' with a file name instead of a path blocks the photos of that name in every folder.
    """

    def __init__(self, rules: Dict[str, bool], blocked_names: Iterable[str] = ()):
        self.rules = rules
        self.blocked_names = set(blocked_names)

    @staticmethod
    def parse(lines: Iterable[str], log: Log = log_stdout) -> FolderRules:
        rules: Dict[str, bool] = {}
        blocked_names: Set[str] = set()
        for number, raw in enumerate(lines, 1):
            line = raw.strip()
            if not line or line.startswith('#'):
                continue
            included = not line.startswith('!')
            path = line if included else line[1:]
            if not included and path and '/' not in path:
                blocked_names.add(path)
                continue
            if not path.startswith('/'):
                log(f'folder config line {number} ignored, not an absolute path: {line}')
                continue
            rules[os.path.normpath(path)] = included
        return FolderRules(rules, blocked_names)

    @staticmethod
    def read(path: str, log: Log = log_stdout) -> FolderRules:
        with open(path, encoding='utf-8', errors='surrogateescape') as f:
            return FolderRules.parse(f, log)

    @staticmethod
    def _is_under(path: str, folder: str) -> bool:
        return path == folder or path.startswith(folder.rstrip('/') + '/')

    def is_included(self, path: str) -> bool:
        best = None
        for folder in self.rules:
            if self._is_under(path, folder) and (best is None or len(folder) > len(best)):
                best = folder
        return best is not None and self.rules[best]

    def has_included_below(self, path: str) -> bool:
        return any(included and folder != path and self._is_under(folder, path)
                   for folder, included in self.rules.items())

    def roots(self) -> List[str]:
        """Included folders that are not below another included folder."""
        included = [folder for folder, inc in self.rules.items() if inc]
        return sorted(folder for folder in included
                      if not any(other != folder and self._is_under(folder, other) for other in included))


def walk_photos(rules: FolderRules, log: Log = log_stdout) -> Iterator[str]:
    """Paths of the JPEG files in the included folders. Hidden and blocked files and hidden folders are skipped."""
    for root in rules.roots():
        if not os.path.isdir(root):
            log(f'folder not found: {root}')
            continue
        for dir_path, dir_names, file_names in os.walk(root, onerror=lambda e: log(f'cannot list: {e}')):
            dir_names[:] = sorted(
                name for name in dir_names
                if not name.startswith('.')
                and (rules.is_included(os.path.join(dir_path, name))
                     or rules.has_included_below(os.path.join(dir_path, name))))
            if not rules.is_included(dir_path):
                continue
            for name in sorted(file_names):
                if (not name.startswith('.') and name.lower().endswith(PHOTO_EXTENSIONS)
                        and name not in rules.blocked_names):
                    yield os.path.join(dir_path, name)


# ---------------------------------------------------------------------------------------------
# Index


class Photo(NamedTuple):
    day_key: str
    time: str  # ISO date and time from the file name, '' when the name has none
    path: str


def parse_name_time(name: str) -> Optional[datetime.datetime]:
    for pattern in NAME_PATTERNS:
        match = pattern.match(name)
        if match:
            try:
                return datetime.datetime(*(int(group) for group in match.groups()))
            except ValueError:
                return None
    return None


def short_hash(text: str) -> str:
    return hashlib.sha1(text.encode('utf-8', 'surrogateescape')).hexdigest()[:12]


def photo_id(path: str) -> str:
    return short_hash(path)


def folder_day_key(folder: str) -> str:
    return 'f-' + short_hash(folder)


def day_key_of(taken: datetime.datetime, day_end: datetime.time) -> str:
    """A photo taken before the end of the day belongs to the previous day."""
    shift = datetime.timedelta(hours=day_end.hour, minutes=day_end.minute)
    return (taken - shift).date().isoformat()


def make_photo(path: str, day_end: datetime.time) -> Photo:
    taken = parse_name_time(os.path.basename(path))
    if taken is None:
        return Photo(folder_day_key(os.path.dirname(path)), '', path)
    return Photo(day_key_of(taken, day_end), taken.isoformat(), path)


def scan_photos(rules: FolderRules, day_end: datetime.time, log: Log = log_stdout) -> List[Photo]:
    photos = []
    for path in walk_photos(rules, log):
        if '\t' in path or '\n' in path:
            log(f'skipped, tab or newline in the path: {path!r}')
            continue
        photos.append(make_photo(path, day_end))
    photos.sort()
    return photos


def write_index(path: str, photos: List[Photo]) -> None:
    tmp = path + '.tmp'
    with open(tmp, 'w', encoding='utf-8', errors='surrogateescape') as f:
        for photo in photos:
            f.write(f'{photo.day_key}\t{photo.time}\t{photo.path}\n')
    os.replace(tmp, path)


def read_index_day(path: str, day_key: str) -> List[Photo]:
    """The photos of one day in index order."""
    photos = []
    with open(path, encoding='utf-8', errors='surrogateescape') as f:
        for line in f:
            if line.startswith(day_key + '\t'):
                fields = line.rstrip('\n').split('\t')
                if len(fields) == 3:
                    photos.append(Photo(*fields))
    return photos


def group_by_day(photos: Iterable[Photo]) -> Dict[str, List[Photo]]:
    groups: Dict[str, List[Photo]] = {}
    for photo in photos:
        groups.setdefault(photo.day_key, []).append(photo)
    return groups


def draw(groups: Dict[str, List[Photo]], per_day: int, rng: random.Random) -> Iterator[Photo]:
    """Random day first, then a random photo of it, at most per_day photos of one day.

    Yields until every day is used up, so the caller takes spare candidates for photos that
    cannot be read.
    """
    remaining: Dict[str, List[Photo]] = {}
    taken: Dict[str, int] = {}
    keys = sorted(groups)
    while keys:
        i = rng.randrange(len(keys))
        key = keys[i]
        if key not in remaining:
            remaining[key] = list(groups[key])
            taken[key] = 0
        photos = remaining[key]
        photo = photos.pop(rng.randrange(len(photos)))
        taken[key] += 1
        if taken[key] >= per_day or not photos:
            keys[i] = keys[-1]
            keys.pop()
        yield photo


# ---------------------------------------------------------------------------------------------
# EXIF and resize


class ExifInfo(NamedTuple):
    orientation: int
    taken: Optional[str]  # ISO date and time
    gps: Optional[Tuple[float, float]]


def _rational(value) -> float:
    if isinstance(value, tuple) and len(value) == 2:  # (numerator, denominator) of old Pillow
        return value[0] / value[1]
    return float(value)


def _degrees(value) -> float:
    d, m, s = (_rational(part) for part in value)
    return d + m / 60.0 + s / 3600.0


def _text(value) -> str:
    if isinstance(value, bytes):
        value = value.decode('ascii', 'replace')
    return str(value).strip('\x00 ').upper()


def parse_gps(gps) -> Optional[Tuple[float, float]]:
    if not isinstance(gps, dict) or not all(tag in gps for tag in (1, 2, 3, 4)):
        return None
    try:
        lat = _degrees(gps[2]) * (-1 if _text(gps[1]) == 'S' else 1)
        lon = _degrees(gps[4]) * (-1 if _text(gps[3]) == 'W' else 1)
    except (TypeError, ValueError, ZeroDivisionError):
        return None
    if not (-90 <= lat <= 90 and -180 <= lon <= 180) or (lat == 0 and lon == 0):
        return None
    return lat, lon


def parse_exif_time(value) -> Optional[str]:
    if value is None:
        return None
    try:
        return datetime.datetime.strptime(_text(value), '%Y:%m:%d %H:%M:%S').isoformat()
    except ValueError:
        return None


def read_exif(image) -> ExifInfo:
    try:
        exif = image._getexif() or {}
    except Exception:
        exif = {}
    orientation = exif.get(0x0112)
    return ExifInfo(
        orientation if isinstance(orientation, int) else 1,
        parse_exif_time(exif.get(0x9003) or exif.get(0x0132)),  # DateTimeOriginal, DateTime
        parse_gps(exif.get(0x8825)),
    )


def resize_photo(source: str, target: str, max_size: Tuple[int, int]) -> Tuple[Tuple[int, int], ExifInfo]:
    """Writes the photo turned upright and fitted into max_size as JPEG; returns its size and EXIF."""
    from PIL import Image, ImageOps

    tmp = target + '.tmp'
    try:
        with Image.open(source) as image:
            exif = read_exif(image)
            stored_w, stored_h = image.size
            shown_w, shown_h = (stored_h, stored_w) if exif.orientation in (5, 6, 7, 8) else (stored_w, stored_h)
            scale = min(max_size[0] / shown_w, max_size[1] / shown_h, 1.0)
            # Decodes the JPEG at a reduced scale, still at least the target size.
            image.draft('RGB', (max(1, round(stored_w * scale)), max(1, round(stored_h * scale))))
            upright = ImageOps.exif_transpose(image)
            upright.thumbnail(max_size, Image.LANCZOS)
            upright.convert('RGB').save(tmp, 'JPEG', quality=JPEG_QUALITY)
            size = upright.size
        os.replace(tmp, target)
        return size, exif
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)


# ---------------------------------------------------------------------------------------------
# Location


class GeoNames:
    """Nearest place of the GeoNames cities500 table, loaded on the first lookup."""

    def __init__(self, directory: str, log: Log = log_stdout):
        self.directory = directory
        self.log = log
        self.grid: Optional[Dict[Tuple[int, int], List[Tuple[float, float, str, str]]]] = None
        self.countries: Dict[str, str] = {}

    def load(self) -> None:
        """Reads the table now instead of at the first lookup."""
        if self.grid is None:
            self._load()

    @property
    def has_data(self) -> bool:
        self.load()
        return bool(self.grid)

    def _load(self) -> None:
        self.grid = {}
        cities = os.path.join(self.directory, GEONAMES_CITIES)
        if not os.path.exists(cities):
            self.log(f'no GeoNames data in {self.directory}, photos get no location')
            return
        try:
            grid, countries = self._read(cities, os.path.join(self.directory, GEONAMES_COUNTRIES))
        except ValueError as e:
            # deleted, so the next nightly run downloads it again
            self.log(f'GeoNames data in {self.directory} is damaged and deleted, photos get no location: '
                     f'{type(e).__name__}: {e}')
            try:
                clear_geonames(self.directory)
            except OSError as error:
                self.log(f'cannot delete the GeoNames data: {error}')
            return
        except OSError as e:
            self.log(f'cannot read the GeoNames data in {self.directory}, photos get no location: {e}')
            return
        self.grid, self.countries = grid, countries

    @staticmethod
    def _read(cities: str, countries: str):
        grid: Dict[Tuple[int, int], List[Tuple[float, float, str, str]]] = {}
        names: Dict[str, str] = {}
        with open(cities, encoding='utf-8') as f:
            for line in f:
                fields = line.split('\t')
                if len(fields) < 9:
                    continue
                lat, lon = float(fields[4]), float(fields[5])
                grid.setdefault((math.floor(lat), math.floor(lon)), []).append((lat, lon, fields[1], fields[8]))
        if os.path.exists(countries):
            with open(countries, encoding='utf-8') as f:
                for line in f:
                    fields = line.rstrip('\n').split('\t')
                    if not line.startswith('#') and len(fields) > 4:
                        names[fields[0]] = fields[4]
        return grid, names

    def lookup(self, lat: float, lon: float) -> Optional[str]:
        self.load()
        if not self.grid:
            return None
        cell_lat, cell_lon = math.floor(lat), math.floor(lon)
        # A ring of cells is at least this far from the photo.
        cell_km = 111.0 * max(math.cos(math.radians(min(abs(lat) + 1, 89))), 0.1)
        best: Optional[Tuple[float, str, str]] = None
        for ring in range(0, 4):
            for d_lat in range(-ring, ring + 1):
                for d_lon in range(-ring, ring + 1):
                    if max(abs(d_lat), abs(d_lon)) != ring:
                        continue
                    for p_lat, p_lon, name, country in self.grid.get((cell_lat + d_lat, cell_lon + d_lon), ()):
                        distance = haversine_km(lat, lon, p_lat, p_lon)
                        if best is None or distance < best[0]:
                            best = (distance, name, country)
            if best is not None and best[0] <= ring * cell_km:
                break
        if best is None or best[0] > MAX_LOCATION_DISTANCE_KM:
            return None
        return f'{best[1]}, {self.countries.get(best[2], best[2])}'


def haversine_km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    p1, p2 = math.radians(lat1), math.radians(lat2)
    a = (math.sin((p2 - p1) / 2) ** 2
         + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2)
    return 2 * 6371.0 * math.asin(math.sqrt(min(1.0, a)))


def geonames_valid(directory: str, max_age_days: float, now: float) -> bool:
    cities = os.path.join(directory, GEONAMES_CITIES)
    return (os.path.exists(cities) and os.path.exists(os.path.join(directory, GEONAMES_COUNTRIES))
            and now - os.path.getmtime(cities) < max_age_days * 86400)


def clear_geonames(directory: str) -> None:
    """Deletes the GeoNames files written by this script, leaves anything else in the folder."""
    if not os.path.isdir(directory):
        return
    for name in os.listdir(directory):
        if name in (GEONAMES_CITIES, GEONAMES_COUNTRIES, GEONAMES_ZIP) or name.endswith('.tmp'):
            os.remove(os.path.join(directory, name))


def download(url: str, path: str, deadline: float) -> None:
    with urllib.request.urlopen(url, timeout=60) as response, open(path, 'wb') as f:
        while True:
            if time.monotonic() > deadline:
                raise PhotoFrameError(f'download of {url} took longer than {DOWNLOAD_TIMEOUT_SECONDS} s')
            chunk = response.read(1 << 16)
            if not chunk:
                return
            f.write(chunk)


def refresh_geonames(directory: str, base_url: str, max_age_days: float, log: Log = log_stdout,
                     now: Optional[float] = None) -> None:
    """Keeps the GeoNames files no older than max_age_days.

    Missing, incomplete or old data is deleted first and then downloaded again, so the run
    never goes on silently with old data. A failed download leaves no data: the photos get
    no location and the next run tries again.
    """
    if geonames_valid(directory, max_age_days, time.time() if now is None else now):
        return
    if os.path.isdir(directory) and os.listdir(directory):
        log(f'GeoNames data missing, incomplete or older than {max_age_days:g} days, deleted')
    clear_geonames(directory)
    os.makedirs(directory, exist_ok=True)
    archive = os.path.join(directory, GEONAMES_ZIP + '.tmp')
    cities = os.path.join(directory, GEONAMES_CITIES)
    countries = os.path.join(directory, GEONAMES_COUNTRIES)
    deadline = time.monotonic() + DOWNLOAD_TIMEOUT_SECONDS
    try:
        download(base_url + GEONAMES_ZIP, archive, deadline)
        with zipfile.ZipFile(archive) as z, z.open(GEONAMES_CITIES) as src, open(cities + '.tmp', 'wb') as dst:
            shutil.copyfileobj(src, dst)
        download(base_url + GEONAMES_COUNTRIES, countries + '.tmp', deadline)
        os.replace(countries + '.tmp', countries)
        # Written last: its presence and time mark complete data.
        os.replace(cities + '.tmp', cities)
        log(f'GeoNames data downloaded from {base_url}')
    except Exception as e:
        log(f'GeoNames download failed, photos get no location: {type(e).__name__}: {e}')
        clear_geonames(directory)
    finally:
        if os.path.exists(archive):
            os.remove(archive)


# ---------------------------------------------------------------------------------------------
# Cache of resized photos


def is_lasting_failure(error: BaseException) -> bool:
    """A broken or huge file fails again next time; a missing file or a disk error may not."""
    return not (isinstance(error, OSError) and error.errno is not None)


class Cache:
    """cache/<dayKey>/<id>.jpg plus ready.jsonl; a photo is ready when both its file and line exist.

    A later line of a photo replaces an earlier one. A photo that cannot be read gets a failed line
    and is tried again after FAILED_RETRY_DAYS. A photo resized without GeoNames data keeps its
    position in 'gps' until its place is looked up.
    """

    def __init__(self, root: str, max_size: Tuple[int, int], geo: GeoNames, log: Log = log_stdout):
        self.root = root
        self.max_size = max_size
        self.geo = geo
        self.log = log
        self._ready: Dict[str, Dict[str, dict]] = {}
        self._failed: Dict[str, Set[str]] = {}

    def day_dir(self, day_key: str) -> str:
        return os.path.join(self.root, day_key)

    def _load(self, day_key: str) -> None:
        records: Dict[str, dict] = {}
        failed: Set[str] = set()
        day_dir = self.day_dir(day_key)
        try:
            with open(os.path.join(day_dir, 'ready.jsonl'), encoding='utf-8') as f:
                for line in f:
                    try:
                        record = json.loads(line)
                    except ValueError:
                        continue
                    if not isinstance(record, dict) or not isinstance(record.get('id'), str):
                        continue
                    if record.get('failed'):
                        at = record.get('at')
                        if isinstance(at, (int, float)) and time.time() - at < FAILED_RETRY_DAYS * 86400:
                            failed.add(record['id'])
                        else:
                            failed.discard(record['id'])
                    elif os.path.exists(os.path.join(day_dir, f'{record["id"]}.jpg')):
                        records[record['id']] = record
                        failed.discard(record['id'])
        except FileNotFoundError:
            pass
        self._ready[day_key] = records
        self._failed[day_key] = failed

    def ready(self, day_key: str) -> Dict[str, dict]:
        if day_key not in self._ready:
            self._load(day_key)
        return self._ready[day_key]

    def failed(self, day_key: str) -> Set[str]:
        if day_key not in self._failed:
            self._load(day_key)
        return self._failed[day_key]

    def is_done(self, photo: Photo) -> bool:
        pid = photo_id(photo.path)
        return pid in self.ready(photo.day_key) or pid in self.failed(photo.day_key)

    def _append(self, day_key: str, record: dict) -> None:
        with open(os.path.join(self.day_dir(day_key), 'ready.jsonl'), 'a', encoding='utf-8') as f:
            f.write(json.dumps(record, ensure_ascii=False) + '\n')

    def ensure(self, photo: Photo) -> Optional[dict]:
        """The ready record of the photo; resizes it when missing. None when it cannot be read."""
        pid = photo_id(photo.path)
        records = self.ready(photo.day_key)
        if pid in records:
            return self._with_location(photo.day_key, records[pid])
        failed = self.failed(photo.day_key)
        if pid in failed:
            return None
        day_dir = self.day_dir(photo.day_key)
        os.makedirs(day_dir, exist_ok=True)
        try:
            (width, height), exif = resize_photo(photo.path, os.path.join(day_dir, pid + '.jpg'), self.max_size)
        except Exception as e:  # a broken or huge file, MemoryError under the address-space limit
            self.log(f'cannot resize {photo.path}: {type(e).__name__}: {e}')
            if is_lasting_failure(e):
                self._append(photo.day_key, {'id': pid, 'failed': True, 'at': int(time.time())})
                failed.add(pid)
            return None
        record = {
            'id': pid,
            'w': width,
            'h': height,
            'o': exif.orientation,
            'taken': exif.taken,
            'location': self.geo.lookup(*exif.gps) if exif.gps else None,
        }
        if exif.gps and not self.geo.has_data:
            record['gps'] = list(exif.gps)
        self._append(photo.day_key, record)
        records[pid] = record
        return record

    def renew(self, photo: Photo) -> Optional[dict]:
        """Resizes the photo again after a turn of its original; None when it was not resized before."""
        pid = photo_id(photo.path)
        old = self.ready(photo.day_key).get(pid)
        if old is None:
            return None
        (width, height), exif = resize_photo(
            photo.path, os.path.join(self.day_dir(photo.day_key), pid + '.jpg'), self.max_size)
        record = {**old, 'w': width, 'h': height, 'o': exif.orientation}
        self._append(photo.day_key, record)
        self._ready[photo.day_key][pid] = record
        return record

    def _with_location(self, day_key: str, record: dict) -> dict:
        """Looks up the place of a photo resized without GeoNames data, once the data is there."""
        gps = record.get('gps')
        if (not isinstance(gps, list) or len(gps) != 2
                or not all(isinstance(value, (int, float)) for value in gps) or not self.geo.has_data):
            return record
        record = {key: value for key, value in record.items() if key != 'gps'}
        record['location'] = self.geo.lookup(*gps)
        self._append(day_key, record)
        self._ready[day_key][record['id']] = record
        return record

    def touch(self, day_key: str) -> None:
        """Marks the day as used now, which keeps it from the eviction."""
        try:
            os.utime(os.path.join(self.day_dir(day_key), 'ready.jsonl'))
        except FileNotFoundError:
            pass

    def evict(self, limit_bytes: int, protected: Set[str]) -> None:
        """Deletes the days used longest ago until the cache fits the limit."""
        if not os.path.isdir(self.root):
            return
        days = []
        total = 0
        for entry in os.scandir(self.root):
            if not entry.is_dir():
                continue
            size = sum(f.stat().st_size for f in os.scandir(entry.path) if f.is_file())
            ready = os.path.join(entry.path, 'ready.jsonl')
            used = os.stat(ready).st_mtime if os.path.exists(ready) else entry.stat().st_mtime
            days.append((used, entry.name, size))
            total += size
        evicted = 0
        for used, name, size in sorted(days):
            if total <= limit_bytes:
                break
            if name in protected:
                continue
            shutil.rmtree(os.path.join(self.root, name))
            self._ready.pop(name, None)
            self._failed.pop(name, None)
            total -= size
            evicted += 1
        if evicted:
            self.log(f'cache: {evicted} days deleted, {total / 1e9:.1f} GB left')


# ---------------------------------------------------------------------------------------------
# Lock


class Lock:
    """One lock file for every command, so two runs never resize at the same time."""

    def __init__(self, path: str, wait_seconds: float):
        self.path = path
        self.wait_seconds = wait_seconds
        self.fd: Optional[int] = None

    def __enter__(self) -> Lock:
        self.fd = os.open(self.path, os.O_RDWR | os.O_CREAT, 0o644)
        deadline = time.monotonic() + self.wait_seconds
        while True:
            try:
                fcntl.flock(self.fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return self
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    os.close(self.fd)
                    self.fd = None
                    raise LockBusy(self.path)
                time.sleep(1)

    def __exit__(self, *exc) -> None:
        if self.fd is not None:
            fcntl.flock(self.fd, fcntl.LOCK_UN)
            os.close(self.fd)
            self.fd = None


# ---------------------------------------------------------------------------------------------
# prepare-day-set


def write_json(path: str, data) -> None:
    tmp = path + '.tmp'
    with open(tmp, 'w', encoding='utf-8') as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    os.replace(tmp, path)


def write_text(path: str, text: str) -> None:
    tmp = path + '.tmp'
    with open(tmp, 'w', encoding='utf-8') as f:
        f.write(text)
    os.replace(tmp, path)


def read_active_set(frame_dir: str) -> Optional[Tuple[str, dict]]:
    """Path and content of the manifest of the active set, None when there is no set."""
    try:
        with open(os.path.join(frame_dir, 'current'), encoding='utf-8') as f:
            path = os.path.join(frame_dir, f.read().strip())
        with open(path, encoding='utf-8') as f:
            return path, json.load(f)
    except FileNotFoundError:
        return None


def prepare_day_set(folder_config: str, frame_dir: str, count: int, per_day: int,
                    day_end: datetime.time, max_size: Tuple[int, int], cache_limit_bytes: int,
                    seed: Optional[int] = None, now: Optional[datetime.datetime] = None,
                    geonames_url: str = GEONAMES_URL, geonames_max_age_days: float = GEONAMES_MAX_AGE_DAYS,
                    log: Log = log_stdout) -> str:
    """Prepares the daily set and switches to it; returns the manifest path.

    On any failure the previous set stays active. Everything the run needs from the flash drive is
    read before its first write there: a read that waits behind the write-back of the resized
    photos takes seconds on a slow drive.
    """
    started = time.monotonic()
    now = now or datetime.datetime.now()
    os.makedirs(frame_dir, exist_ok=True)
    rules = FolderRules.read(folder_config, log)
    photos = scan_photos(rules, day_end, log)
    if not photos:
        raise PhotoFrameError(f'no photos found in the folders of {folder_config}')
    groups = group_by_day(photos)
    log(f'index: {len(photos)} photos, {len(groups)} days and undated folders, '
        f'{time.monotonic() - started:.0f} s')

    geonames_dir = os.path.join(frame_dir, 'geonames')
    refresh_geonames(geonames_dir, geonames_url, geonames_max_age_days, log)
    geo = GeoNames(geonames_dir, log)
    cache = Cache(os.path.join(frame_dir, 'cache'), max_size, geo, log)
    candidates = draw(groups, per_day, random.Random(seed))
    drawn = list(itertools.islice(candidates, count))

    reading = time.monotonic()
    drawn_days = {photo.day_key for photo in drawn}
    for day_key in drawn_days:
        cache.ready(day_key)
    geo.load()
    active = read_active_set(frame_dir)
    shown_days = {entry['day'] for entry in active[1]['photos']} if active else set()
    # the limit is checked before the photos of this run are added
    cache.evict(cache_limit_bytes, drawn_days | shown_days)
    log(f'flash drive: state of {len(drawn_days)} days and the cache size read, '
        f'{time.monotonic() - reading:.0f} s')

    write_index(os.path.join(frame_dir, 'index'), photos)
    entries = []
    failed = 0
    for photo in itertools.chain(drawn, candidates):
        if len(entries) >= count:
            break
        record = cache.ensure(photo)
        if record is None:
            failed += 1
            continue
        entries.append({
            'id': record['id'],
            'day': photo.day_key,
            'time': photo.time or record.get('taken'),
            'folder': folder_name(photo.path),
            'location': record.get('location'),
            'w': record['w'],
            'h': record['h'],
            'o': record.get('o'),
        })
        if len(entries) % 50 == 0:
            log(f'set: {len(entries)} of {count} photos ready')
    if not entries:
        raise PhotoFrameError('no photo of the set could be resized')

    sets_dir = os.path.join(frame_dir, 'sets')
    os.makedirs(sets_dir, exist_ok=True)
    name = now.date().isoformat() + '.json'
    write_json(os.path.join(sets_dir, name), {
        'id': now.isoformat(timespec='seconds'),
        'size': list(max_size),
        'photos': entries,
    })
    write_text(os.path.join(frame_dir, 'current'), f'sets/{name}\n')
    for other in os.listdir(sets_dir):
        if other != name:
            os.remove(os.path.join(sets_dir, other))

    for day_key in {entry['day'] for entry in entries}:
        cache.touch(day_key)
    log(f'set {name}: {len(entries)} photos, {failed} unreadable, {time.monotonic() - started:.0f} s')
    return os.path.join(sets_dir, name)


# ---------------------------------------------------------------------------------------------
# prepare-day


def batch_order(count: int, start: int, before: int, after: int) -> List[int]:
    """Indices of a batch: the start photo, then the nearest first, the next photo before the previous one."""
    order = [start]
    for distance in range(1, max(before, after) + 1):
        if distance <= after and start + distance < count:
            order.append(start + distance)
        if distance <= before and start - distance >= 0:
            order.append(start - distance)
    return order


def write_day_list(path: str, day_key: str, photos: List[Photo]) -> None:
    """Writes day.json when it differs, e.g. after the phone import added photos to the day."""
    data = {
        'key': day_key,
        'photos': [{'id': photo_id(p.path), 'time': p.time or None, 'folder': folder_name(p.path)}
                   for p in photos],
    }
    try:
        with open(path, encoding='utf-8') as f:
            if json.load(f) == data:
                return
    except (OSError, ValueError):
        pass
    write_json(path, data)


def prepare_day(frame_dir: str, day_key: str, from_id: str, before: int, after: int,
                max_size: Tuple[int, int], log: Log = log_stdout) -> None:
    """Writes the photo list of the day and resizes the photo from_id and its neighbours.

    Reads only the index and the photos of the batch; photos already done are skipped.
    """
    started = time.monotonic()
    if not DAY_KEY_PATTERN.fullmatch(day_key) or not PHOTO_ID_PATTERN.fullmatch(from_id):
        raise PhotoFrameError(f'invalid day key {day_key!r} or photo id {from_id!r}')
    photos = read_index_day(os.path.join(frame_dir, 'index'), day_key)
    if not photos:
        raise PhotoFrameError(f'day {day_key} is not in the index')
    cache = Cache(os.path.join(frame_dir, 'cache'), max_size, GeoNames(os.path.join(frame_dir, 'geonames'), log), log)
    day_dir = cache.day_dir(day_key)
    os.makedirs(day_dir, exist_ok=True)
    write_day_list(os.path.join(day_dir, 'day.json'), day_key, photos)

    ids = [photo_id(p.path) for p in photos]
    if from_id in ids:
        start = ids.index(from_id)
    else:
        log(f'photo {from_id} is not in day {day_key}, starting at its first photo')
        start = 0
    resized = failed = 0
    for i in batch_order(len(photos), start, before, after):
        done = cache.is_done(photos[i])
        record = cache.ensure(photos[i])
        if done:
            continue
        if record is None:
            failed += 1
        else:
            resized += 1
    cache.touch(day_key)
    log(f'day {day_key}: {resized} photos resized, {failed} unreadable, photo {start + 1} of {len(photos)}, '
        f'{time.monotonic() - started:.1f} s')


# ---------------------------------------------------------------------------------------------
# block-photo


def add_blocked_name(folder_config: str, name: str) -> bool:
    """Appends '!name' to the folder config; returns False when the name is blocked there already."""
    if FolderRules.parse(['!' + name], lambda _message: None).blocked_names != {name}:
        raise PhotoFrameError(f'a file of this name cannot be blocked: {name!r}')
    with open(folder_config, 'r+', encoding='utf-8', errors='surrogateescape') as f:
        text = f.read()
        if name in FolderRules.parse(text.splitlines(), lambda _message: None).blocked_names:
            return False
        f.write(('' if not text or text.endswith('\n') else '\n') + f'!{name}\n')
    return True


def remove_from_index(path: str, name: str) -> List[Photo]:
    """Takes the photos of the file name out of the index and returns them."""
    removed = []
    tmp = path + '.tmp'
    with open(path, encoding='utf-8', errors='surrogateescape') as source, \
            open(tmp, 'w', encoding='utf-8', errors='surrogateescape') as target:
        for line in source:
            fields = line.rstrip('\n').split('\t')
            if len(fields) == 3 and os.path.basename(fields[2]) == name:
                removed.append(Photo(*fields))
            else:
                target.write(line)
    os.replace(tmp, path)
    return removed


def remove_from_set(frame_dir: str, ids: Set[str]) -> int:
    """Takes the photos out of the active set, which keeps its id; returns how many it had."""
    active = read_active_set(frame_dir)
    if active is None:
        return 0
    manifest_path, manifest = active
    photos = [entry for entry in manifest['photos'] if entry['id'] not in ids]
    removed = len(manifest['photos']) - len(photos)
    if removed:
        manifest['photos'] = photos
        write_json(manifest_path, manifest)
    return removed


def find_in_index(frame_dir: str, day_key: str, pid: str) -> Photo:
    if not DAY_KEY_PATTERN.fullmatch(day_key) or not PHOTO_ID_PATTERN.fullmatch(pid):
        raise PhotoFrameError(f'invalid day key {day_key!r} or photo id {pid!r}')
    for photo in read_index_day(os.path.join(frame_dir, 'index'), day_key):
        if photo_id(photo.path) == pid:
            return photo
    raise PhotoFrameError(f'photo {pid} is not in day {day_key} of the index')


def block_photo(folder_config: str, frame_dir: str, day_key: str, pid: str, log: Log = log_stdout) -> None:
    """Blocks the photo of the day with the id, and every other photo of the same file name.

    The folder config is written first, so a failure later leaves the photo blocked from the next
    daily set on.
    """
    index_path = os.path.join(frame_dir, 'index')
    name = os.path.basename(find_in_index(frame_dir, day_key, pid).path)
    added = add_blocked_name(folder_config, name)
    removed = remove_from_index(index_path, name)
    from_set = remove_from_set(frame_dir, {photo_id(p.path) for p in removed})
    for day in {p.day_key for p in removed}:
        day_dir = os.path.join(frame_dir, 'cache', day)
        if not os.path.isdir(day_dir):
            continue
        for p in removed:
            if p.day_key == day:
                try:
                    os.remove(os.path.join(day_dir, photo_id(p.path) + '.jpg'))
                except FileNotFoundError:
                    pass
        day_json = os.path.join(day_dir, 'day.json')
        if os.path.exists(day_json):
            left = read_index_day(index_path, day)
            if left:
                write_day_list(day_json, day, left)
            else:
                os.remove(day_json)
    log(f'blocked {name}: {"added to" if added else "already in"} {folder_config}, '
        f'{len(removed)} taken out of the index, {from_set} out of the set')


# ---------------------------------------------------------------------------------------------
# rotate-photo


def turned_orientation(orientation: int, degrees: int) -> int:
    """The EXIF orientation that shows the photo turned clockwise by the degrees."""
    for cycle in ORIENTATION_CYCLES:
        if orientation in cycle:
            return cycle[(cycle.index(orientation) + degrees // 90) % 4]
    return turned_orientation(1, degrees)  # a value outside the standard is shown as 1


def read_orientation(path: str) -> Tuple[int, Tuple[int, int]]:
    """The orientation that the resize uses, and the stored size."""
    from PIL import Image

    with Image.open(path) as image:
        return image.getexif().get(0x0112, 1), image.size


def jpeg_segments(data: bytes) -> Iterator[Tuple[int, int, int]]:
    """Marker, start and end of every segment before the image data; the last one starts the scans."""
    if data[:2] != b'\xff\xd8':
        raise PhotoFrameError('not a JPEG')
    pos = 2
    while pos + 4 <= len(data) and data[pos] == 0xFF:
        marker = data[pos + 1]
        if marker == 0xFF:  # fill byte
            pos += 1
            continue
        end = pos + 2 + int.from_bytes(data[pos + 2:pos + 4], 'big')
        yield marker, pos, end
        if marker == 0xDA:
            return
        pos = end
    raise PhotoFrameError('damaged JPEG')


def without_metadata(data: bytes) -> bytes:
    """The JPEG without its APPn and comment segments."""
    parts = []
    for marker, start, end in jpeg_segments(data):
        if marker == 0xDA:
            parts.append(data[start:])
        elif not (0xE0 <= marker <= 0xEF or marker == 0xFE):
            parts.append(data[start:end])
    return b''.join(parts)


def tiff_with_orientation(tiff: bytes, orientation: int) -> bytes:
    """The EXIF block with the orientation; everything else stays at its place, damaged or not.

    A missing tag needs a longer IFD0: a copy of it goes to the end of the block, so no offset changes.
    """
    order = {b'II': '<', b'MM': '>'}.get(tiff[:2])
    if order is None or len(tiff) < 8:
        raise PhotoFrameError('damaged EXIF')
    ifd = struct.unpack_from(order + 'I', tiff, 4)[0]
    if ifd + 2 > len(tiff):
        raise PhotoFrameError('damaged EXIF')
    count = struct.unpack_from(order + 'H', tiff, ifd)[0]
    end = ifd + 2 + 12 * count
    if end > len(tiff):
        raise PhotoFrameError('damaged EXIF')
    entries = [tiff[pos:pos + 12] for pos in range(ifd + 2, end, 12)]
    tags = [struct.unpack_from(order + 'H', entry)[0] for entry in entries]
    new_entry = struct.pack(order + 'HHIHH', ORIENTATION_TAG, 3, 1, orientation, 0)
    if ORIENTATION_TAG in tags:
        entries = [new_entry if tag == ORIENTATION_TAG else entry for tag, entry in zip(tags, entries)]
        return tiff[:ifd + 2] + b''.join(entries) + tiff[end:]
    entries.insert(sum(tag < ORIENTATION_TAG for tag in tags), new_entry)
    next_ifd = tiff[end:end + 4].ljust(4, b'\0')
    tiff += b'\0' * (len(tiff) % 2)
    return (tiff[:4] + struct.pack(order + 'I', len(tiff)) + tiff[8:]
            + struct.pack(order + 'H', len(entries)) + b''.join(entries) + next_ifd)


def jpeg_with_orientation(data: bytes, orientation: int) -> bytes:
    """The JPEG with the EXIF orientation, and with the one of XMP where it has one."""
    parts = [data[:2]]
    insert_at = 1  # EXIF of a photo that has none: in front, but after JFIF
    exif_found = False
    for marker, start, end in jpeg_segments(data):
        segment = data[start:end]
        if marker == 0xDA:
            parts.append(data[start:])
        elif marker == 0xE1 and segment[4:10] == EXIF_HEADER and not exif_found:
            exif_found = True
            parts.append(exif_segment(tiff_with_orientation(segment[10:], orientation)))
        elif marker == 0xE1 and segment[4:].startswith(XMP_HEADER):
            parts.append(XMP_ORIENTATION.sub(b'\\g<1>%d' % orientation, segment))
        else:
            parts.append(segment)
            if marker == 0xE0 and insert_at == len(parts) - 1:
                insert_at = len(parts)
    if not exif_found:
        empty = b'MM\0*' + struct.pack('>IHI', 8, 0, 0)
        parts.insert(insert_at, exif_segment(tiff_with_orientation(empty, orientation)))
    return b''.join(parts)


def exif_segment(tiff: bytes) -> bytes:
    length = 2 + len(EXIF_HEADER) + len(tiff)
    if length > 0xFFFF:
        raise PhotoFrameError('no room for the orientation in EXIF')
    return b'\xff\xe1' + struct.pack('>H', length) + EXIF_HEADER + tiff


def keep_owner(source: str, target: str, log: Log) -> None:
    """Gives the target the owner and the group of the source, or the group alone when the owner cannot be set."""
    st = os.stat(source)
    for uid in (st.st_uid, -1):
        try:
            os.chown(target, uid, st.st_gid)
            return
        except PermissionError:
            pass
    log(f'{source} does not keep its owner {st.st_uid}:{st.st_gid}, this user may not set it')


def write_orientation(path: str, orientation: int, log: Log = log_stdout) -> None:
    """Replaces the photo by a copy with the orientation; its times, mode and owner stay.

    The copy is checked before it takes the place of the photo, so a failure leaves the photo as it was.
    """
    path = os.path.realpath(path)  # a link stays a link, its target is replaced
    folder, name = os.path.split(path)
    tmp = os.path.join(folder, '.rotate-' + name)  # hidden, so no scan of the folder takes it
    with open(path, 'rb') as f:
        data = f.read()
    try:
        with open(tmp, 'wb') as f:
            f.write(jpeg_with_orientation(data, orientation))
            f.flush()
            os.fsync(f.fileno())
        with open(tmp, 'rb') as f:
            same_image = without_metadata(f.read()) == without_metadata(data)
        if not same_image or read_orientation(tmp) != (orientation, read_orientation(path)[1]):
            raise PhotoFrameError('the copy with the new orientation is wrong')
        keep_owner(path, tmp, log)
        shutil.copystat(path, tmp)
        os.replace(tmp, path)
    except PhotoFrameError as e:
        raise PhotoFrameError(f'{path} left as it was: {e}')
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)


def update_in_set(frame_dir: str, record: dict) -> None:
    """Takes the size and the orientation of the photo over to the active set, which keeps its id."""
    active = read_active_set(frame_dir)
    if active is None:
        return
    manifest_path, manifest = active
    entries = [entry for entry in manifest['photos'] if entry['id'] == record['id']]
    for entry in entries:
        entry.update({key: record[key] for key in ('w', 'h', 'o')})
    if entries:
        write_json(manifest_path, manifest)


def rotate_photo(frame_dir: str, day_key: str, pid: str, degrees: int, max_size: Tuple[int, int],
                 log: Log = log_stdout) -> None:
    """Turns the original of the photo clockwise by the degrees and makes its resized photo again.

    Raises RotatedNotShown for a failure after the original is rotated.
    """
    photo = find_in_index(frame_dir, day_key, pid)
    before = read_orientation(photo.path)[0]
    after = turned_orientation(before, degrees)
    write_orientation(photo.path, after, log)
    log(f'rotated {photo.path} by {degrees} degrees, orientation {before} -> {after}')
    cache_dir = os.path.join(frame_dir, 'cache')
    resized = False
    try:
        record = Cache(cache_dir, max_size, GeoNames(os.path.join(frame_dir, 'geonames'), log), log).renew(photo)
        resized = True
        if record is not None:
            update_in_set(frame_dir, record)
    except BaseException as e:  # Stopped as well
        if not resized:
            drop_resized(cache_dir, photo, log)
        raise RotatedNotShown(f'{photo.path} is rotated, the frame does not show it yet: {type(e).__name__}: {e}')


def drop_resized(cache_dir: str, photo: Photo, log: Log) -> None:
    """Deletes the resized photo: its record does not count without it, so the photo is resized again."""
    try:
        os.remove(os.path.join(cache_dir, photo.day_key, photo_id(photo.path) + '.jpg'))
    except FileNotFoundError:
        pass
    except OSError as e:
        log(f'old resized photo of {photo.path} not deleted: {e}')


# ---------------------------------------------------------------------------------------------
# Command line


def parse_size(text: str) -> Tuple[int, int]:
    match = re.fullmatch(r'(\d+)x(\d+)', text)
    if not match:
        raise argparse.ArgumentTypeError(f'expected WIDTHxHEIGHT, got {text}')
    return int(match.group(1)), int(match.group(2))


def parse_time(text: str) -> datetime.time:
    try:
        return datetime.datetime.strptime(text, '%H:%M').time()
    except ValueError:
        raise argparse.ArgumentTypeError(f'expected HH:MM, got {text}')


def limit_memory(megabytes: int, log: Log) -> None:
    """Caps the address space, so a broken or huge image fails here instead of starving the Pi."""
    if megabytes <= 0:
        return
    limit = megabytes * 1024 * 1024
    try:
        resource.setrlimit(resource.RLIMIT_AS, (limit, limit))
    except (ValueError, OSError) as e:
        log(f'memory limit not set: {e}')


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description='Prepares the photos of the photo frame.')
    parser.add_argument('--dir', required=True, help='photo-frame directory on the flash drive')
    parser.add_argument('--size', type=parse_size, default=(1920, 1200), help='photo size, WIDTHxHEIGHT')
    parser.add_argument('--day-end', type=parse_time, default=datetime.time(4, 0),
                        help='photos taken before this time belong to the previous day, HH:MM')
    parser.add_argument('--cache-limit-mb', type=int, default=20480, help='size limit of the cache')
    parser.add_argument('--memory-limit-mb', type=int, default=600, help='address-space limit, 0 = none')
    parser.add_argument('--lock-wait', type=float, default=600, help='seconds to wait for a running command')
    commands = parser.add_subparsers(dest='command', required=True)

    day_set = commands.add_parser('prepare-day-set', help='draw, resize and switch to a new daily set')
    day_set.add_argument('--folders', required=True, help='folder config file')
    day_set.add_argument('--count', type=int, default=360, help='photos in the set')
    day_set.add_argument('--per-day', type=int, default=3, help='most photos of one day in the set')
    day_set.add_argument('--seed', type=int, help='random seed, for tests')
    day_set.add_argument('--geonames-url', default=GEONAMES_URL, help='where the GeoNames files are downloaded from')
    day_set.add_argument('--geonames-max-age-days', type=float, default=GEONAMES_MAX_AGE_DAYS,
                         help='older GeoNames data is deleted and downloaded again')

    day = commands.add_parser('prepare-day', help='write the photo list of a day and resize a batch of it')
    day.add_argument('--day-key', required=True, help='day key from the index, e.g. 2026-03-24 or f-<12 hex>')
    day.add_argument('--from', dest='from_id', required=True, help='id of the photo the viewer is at')
    day.add_argument('--before', type=int, default=10, help='photos before it to resize')
    day.add_argument('--after', type=int, default=10, help='photos after it to resize')

    block = commands.add_parser('block-photo', help='block a photo for good, by its file name')
    block.add_argument('--folders', required=True, help='folder config file, gets the line !<file name>')
    block.add_argument('--day-key', required=True, help='day key of the photo')
    block.add_argument('--id', dest='photo_id', required=True, help='id of the photo')

    rotate = commands.add_parser('rotate-photo', help='turn the original of a photo by its EXIF orientation')
    rotate.add_argument('--day-key', required=True, help='day key of the photo')
    rotate.add_argument('--id', dest='photo_id', required=True, help='id of the photo')
    rotate.add_argument('--degrees', type=int, choices=(90, 180, 270), required=True, help='clockwise')
    return parser


def main(argv: Optional[List[str]] = None, log: Log = log_stdout) -> int:
    args = build_parser().parse_args(argv)
    limit_memory(args.memory_limit_mb, log)
    os.makedirs(args.dir, exist_ok=True)
    try:
        with Lock(os.path.join(args.dir, 'lock'), args.lock_wait):
            if args.command == 'prepare-day-set':
                prepare_day_set(args.folders, args.dir, args.count, args.per_day, args.day_end, args.size,
                                args.cache_limit_mb * 1024 * 1024, args.seed,
                                geonames_url=args.geonames_url, geonames_max_age_days=args.geonames_max_age_days,
                                log=log)
            elif args.command == 'prepare-day':
                prepare_day(args.dir, args.day_key, args.from_id, args.before, args.after, args.size, log)
            elif args.command == 'block-photo':
                block_photo(args.folders, args.dir, args.day_key, args.photo_id, log)
            elif args.command == 'rotate-photo':
                rotate_photo(args.dir, args.day_key, args.photo_id, args.degrees, args.size, log)
    except LockBusy as e:
        log(f'another photoFrame.py command holds {e}')
        return EXIT_LOCK_BUSY
    except Stopped:
        log('stopped')
        return EXIT_STOPPED
    except RotatedNotShown as e:
        log(f'not shown: {e}')
        return EXIT_NOT_SHOWN
    except (PhotoFrameError, OSError) as e:
        log(f'failed: {e}')
        return EXIT_FAILED
    return 0


def on_sigterm(_signal, _frame) -> None:
    raise Stopped()


def configure_output() -> None:
    """A path with bytes that are not UTF-8 is printed with escapes instead of failing the run."""
    sys.stdout.reconfigure(errors='backslashreplace')


if __name__ == '__main__':
    configure_output()
    # home-controller stops a batch of a day nobody looks at any more
    signal.signal(signal.SIGTERM, on_sigterm)
    sys.exit(main())
