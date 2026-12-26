"""Tests of app/src/main/dist/script/photoFrame.py.

Run from the home-controller directory: python3 -m unittest discover -s app/src/test/python
"""
import datetime
import json
import os
import pathlib
import random
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..', '..', 'main', 'dist', 'script'))
import photoFrame as pf  # noqa: E402

try:
    from PIL import Image
except ImportError:
    Image = None

DAY_END = datetime.time(4, 0)
SCRIPT_DIR = os.path.join(os.path.dirname(__file__), '..', '..', 'main', 'dist', 'script')
# a folder name in Latin-2, as os.walk returns it, and the same name as the page gets it
RAW_NAME = os.fsdecode(b'Dovolen\xe1 2004')
SHOWN_NAME = 'Dovolen\ufffd 2004'


def touch(path, content=b''):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'wb') as f:
        f.write(content)


def silent(_message):
    pass


class FolderRulesTest(unittest.TestCase):
    rules = pf.FolderRules.parse([
        '# shown',
        '/photos/Akce',
        '/photos/Rodinka/',
        '',
        '!/photos/Rodinka/private',
        '/photos/Rodinka/private/ok',
        '/photos/Akce/2020',
        'relative/path',
    ], silent)

    def test_longest_match_wins(self):
        self.assertTrue(self.rules.is_included('/photos/Akce'))
        self.assertTrue(self.rules.is_included('/photos/Akce/2019/trip'))
        self.assertTrue(self.rules.is_included('/photos/Rodinka/a'))
        self.assertFalse(self.rules.is_included('/photos/Rodinka/private'))
        self.assertFalse(self.rules.is_included('/photos/Rodinka/private/x'))
        self.assertTrue(self.rules.is_included('/photos/Rodinka/private/ok/y'))

    def test_unmatched_folder_is_not_shown(self):
        self.assertFalse(self.rules.is_included('/photos'))
        self.assertFalse(self.rules.is_included('/photos/Other'))
        self.assertFalse(self.rules.is_included('/photos/AkceX'))
        self.assertFalse(self.rules.is_included('/relative/path'))

    def test_roots_skip_folders_below_an_included_one(self):
        self.assertEqual(['/photos/Akce', '/photos/Rodinka'], self.rules.roots())

    def test_folder_named_with_exclamation_mark(self):
        rules = pf.FolderRules.parse(['/photos/!incoming', '!/photos/!incoming/old'], silent)
        self.assertTrue(rules.is_included('/photos/!incoming/a'))
        self.assertFalse(rules.is_included('/photos/!incoming/old'))

    def test_blocked_file_names(self):
        messages = []
        rules = pf.FolderRules.parse(
            ['/photos', '!2026-03-01 10.00.00.jpg', ' !DSC1.JPG ', '!!odd.jpg', '!', '!relative/x.jpg'], messages.append)
        self.assertEqual({'2026-03-01 10.00.00.jpg', 'DSC1.JPG', '!odd.jpg'}, rules.blocked_names)
        self.assertEqual({'/photos': True}, rules.rules)
        self.assertEqual(['folder config line 5 ignored, not an absolute path: !',
                          'folder config line 6 ignored, not an absolute path: !relative/x.jpg'], messages)


class WalkTest(unittest.TestCase):
    def test_walk(self):
        with tempfile.TemporaryDirectory() as root:
            for name in ['a/1.jpg', 'a/2.JPEG', 'a/3.png', 'a/.4.jpg', 'a/.hidden/5.jpg',
                         'a/private/6.jpg', 'a/private/ok/7.jpg', 'b/8.jpg']:
                touch(os.path.join(root, name))
            rules = pf.FolderRules.parse([
                f'{root}/a', f'!{root}/a/private', f'{root}/a/private/ok', f'{root}/missing'], silent)
            messages = []
            found = sorted(os.path.relpath(p, root) for p in pf.walk_photos(rules, messages.append))
            self.assertEqual(['a/1.jpg', 'a/2.JPEG', 'a/private/ok/7.jpg'], found)
            self.assertEqual([f'folder not found: {root}/missing'], messages)

    def test_blocked_name_is_skipped_in_every_folder(self):
        with tempfile.TemporaryDirectory() as root:
            for name in ['a/1.jpg', 'a/2.jpg', 'a/sub/1.jpg', 'a/upper/1.JPG']:
                touch(os.path.join(root, name))
            rules = pf.FolderRules.parse([f'{root}/a', '!1.jpg'], silent)
            found = sorted(os.path.relpath(p, root) for p in pf.walk_photos(rules, silent))
            self.assertEqual(['a/2.jpg', 'a/upper/1.JPG'], found)


class NameTest(unittest.TestCase):
    def test_formats(self):
        expected = datetime.datetime(2004, 6, 11, 20, 57, 46)
        self.assertEqual(expected, pf.parse_name_time('2004_06_11-20_57_46.jpg'))
        self.assertEqual(expected, pf.parse_name_time('2004-06-11 20.57.46.jpg'))
        self.assertEqual(expected, pf.parse_name_time('20040611_205746.jpg'))
        self.assertEqual(expected, pf.parse_name_time('20040611_205746_HDR.jpg'))

    def test_no_date(self):
        self.assertIsNone(pf.parse_name_time('DSC08571.JPG'))
        self.assertIsNone(pf.parse_name_time('strom 143.JPG'))
        self.assertIsNone(pf.parse_name_time('IMG_20040611_205746.jpg'))
        self.assertIsNone(pf.parse_name_time('2004_13_11-20_57_46.jpg'))

    def test_day_ends_at_four(self):
        self.assertEqual('2026-03-23', pf.day_key_of(datetime.datetime(2026, 3, 24, 3, 59, 59), DAY_END))
        self.assertEqual('2026-03-24', pf.day_key_of(datetime.datetime(2026, 3, 24, 4, 0, 0), DAY_END))
        self.assertEqual('2026-02-28', pf.day_key_of(datetime.datetime(2026, 3, 1, 1, 0), DAY_END))

    def test_photo_keys(self):
        dated = pf.make_photo('/p/trip/2026-03-24 02.00.00.jpg', DAY_END)
        self.assertEqual(pf.Photo('2026-03-23', '2026-03-24T02:00:00', '/p/trip/2026-03-24 02.00.00.jpg'), dated)
        undated = pf.make_photo('/p/trip/DSC1.JPG', DAY_END)
        self.assertRegex(undated.day_key, r'^f-[0-9a-f]{12}$')
        self.assertEqual(undated.day_key, pf.make_photo('/p/trip/DSC2.JPG', DAY_END).day_key)
        self.assertNotEqual(undated.day_key, pf.make_photo('/p/other/DSC1.JPG', DAY_END).day_key)
        self.assertEqual('', undated.time)
        self.assertRegex(pf.photo_id('/p/trip/DSC1.JPG'), r'^[0-9a-f]{12}$')
        self.assertEqual(pf.photo_id('/p/trip/DSC1.JPG'), pf.photo_id('/p/trip/DSC1.JPG'))


class PhotoIdTest(unittest.TestCase):
    def test_ids_as_in_home_controller(self):
        """The same paths and ids as PhotoIndexTest.java: both sides must hash alike."""
        self.assertEqual('7963f4955fd1', pf.photo_id('/mnt/photos/Rodinka/2026Q1/2026-03-24 10.15.00.jpg'))
        self.assertEqual('07c9b83a8906', pf.photo_id('/mnt/photos/Rodinka/2026Q1/2026-03-24 18.40.12.jpg'))
        self.assertEqual('379a11ba194e', pf.photo_id(os.fsdecode(b'/mnt/photos/Dovolen\xe1 2004/DSC08571.JPG')))


class FolderNameTest(unittest.TestCase):
    def test_folder_with_its_parent(self):
        self.assertEqual('Rodinka/2005Q4', pf.folder_name('/mnt/photos/Rodinka/2005Q4/DSC1.JPG'))

    def test_folder_right_below_the_root(self):
        self.assertEqual('trip', pf.folder_name('/trip/DSC1.JPG'))


class DisplayTextTest(unittest.TestCase):
    def test_unicode_stays(self):
        for name in ('Dovolená 2004', 'Huyện Bảo Lâm', '写真 📷'):
            self.assertEqual(name, pf.display_text(name))

    def test_bytes_that_are_not_utf8_are_replaced(self):
        self.assertEqual(SHOWN_NAME, pf.display_text(RAW_NAME))
        self.assertEqual(f'photos/{SHOWN_NAME}', pf.folder_name(f'/photos/{RAW_NAME}/DSC1.JPG'))

    def test_day_list_of_such_a_folder(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, 'day.json')
            photo = pf.make_photo(f'/photos/{RAW_NAME}/2026-03-01 10.00.00.jpg', DAY_END)
            pf.write_day_list(path, photo.day_key, [photo])
            with open(path, encoding='utf-8') as f:
                self.assertEqual([f'photos/{SHOWN_NAME}'], [p['folder'] for p in json.load(f)['photos']])

    def test_folder_config_with_such_a_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            config = os.path.join(tmp, 'folders')
            with open(config, 'wb') as f:
                f.write(b'/photos/Dovolen\xe1 2004\n')
            self.assertTrue(pf.FolderRules.read(config, silent).is_included(f'/photos/{RAW_NAME}/x'))

    def test_log_line_with_such_a_path(self):
        code = ('import os, sys; sys.path.insert(0, sys.argv[1]); import photoFrame as pf; '
                "pf.configure_output(); pf.log_stdout('cannot resize ' + os.fsdecode(b'/p/Dovolen\\xe1/x.jpg'))")
        result = subprocess.run([sys.executable, '-c', code, SCRIPT_DIR], capture_output=True,
                                env={**os.environ, 'PYTHONIOENCODING': 'utf-8'})
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(b'cannot resize /p/Dovolen\\udce1/x.jpg\n', result.stdout)


class DrawTest(unittest.TestCase):
    def test_at_most_per_day_photos_of_one_day(self):
        groups = {'big': [pf.Photo('big', '', f'/big/{i}') for i in range(100)]}
        for day in range(10):
            groups[f'd{day}'] = [pf.Photo(f'd{day}', '', f'/d{day}')]
        drawn = list(pf.draw(groups, 3, random.Random(1)))
        self.assertEqual(13, len(drawn))
        self.assertEqual(3, sum(1 for p in drawn if p.day_key == 'big'))
        self.assertEqual(len(drawn), len(set(drawn)))

    def test_same_seed_same_draw(self):
        groups = {f'd{d}': [pf.Photo(f'd{d}', '', f'/d{d}/{i}') for i in range(5)] for d in range(20)}
        self.assertEqual(list(pf.draw(groups, 3, random.Random(7))), list(pf.draw(groups, 3, random.Random(7))))

    def test_days_are_drawn_evenly(self):
        groups = {'big': [pf.Photo('big', '', f'/big/{i}') for i in range(1000)],
                  'small': [pf.Photo('small', '', f'/small/{i}') for i in range(1000)]}
        first = [next(pf.draw(groups, 1, random.Random(seed))).day_key for seed in range(200)]
        self.assertGreater(first.count('small'), 60)
        self.assertGreater(first.count('big'), 60)


class ExifTest(unittest.TestCase):
    def test_gps(self):
        gps = {1: 'N', 2: (50.0, 5.0, 0.0), 3: b'W', 4: ((14, 1), (30, 1), (0, 1))}
        lat, lon = pf.parse_gps(gps)
        self.assertAlmostEqual(50.0833, lat, places=3)
        self.assertAlmostEqual(-14.5, lon, places=3)
        self.assertIsNone(pf.parse_gps({1: 'N', 2: (0, 0, 0), 3: 'E', 4: (0, 0, 0)}))
        self.assertIsNone(pf.parse_gps({1: 'N', 2: ((1, 0), (0, 1), (0, 1)), 3: 'E', 4: (1, 0, 0)}))
        self.assertIsNone(pf.parse_gps({1: 'N'}))

    def test_time(self):
        self.assertEqual('2020-01-02T03:04:05', pf.parse_exif_time('2020:01:02 03:04:05\x00'))
        self.assertIsNone(pf.parse_exif_time('0000:00:00 00:00:00'))
        self.assertIsNone(pf.parse_exif_time(None))


class GeoNamesTest(unittest.TestCase):
    def test_nearest_place(self):
        with tempfile.TemporaryDirectory() as root:
            write_geonames(root)
            geo = pf.GeoNames(root, silent)
            self.assertEqual('Prague, Czechia', geo.lookup(50.08, 14.43))
            self.assertEqual('Hallstatt, Austria', geo.lookup(47.55, 13.62))
            self.assertEqual('Brno, Czechia', geo.lookup(48.95, 16.6))  # nearest is in another cell
            self.assertIsNone(geo.lookup(0.0, -30.0))  # too far from any place

    def test_no_data(self):
        with tempfile.TemporaryDirectory() as root:
            messages = []
            self.assertIsNone(pf.GeoNames(root, messages.append).lookup(50, 14))
            self.assertEqual(1, len(messages))

    def test_damaged_data_is_deleted(self):
        for damage in (b'1\tX\tX\t\tnot a number\t14.4\tP\tPPL\tCZ\n', b'1\tPraha \xff\xfe\t'):
            with self.subTest(damage=damage), tempfile.TemporaryDirectory() as root:
                write_geonames(root)
                with open(os.path.join(root, 'cities500.txt'), 'ab') as f:
                    f.write(damage)
                messages = []
                geo = pf.GeoNames(root, messages.append)
                self.assertIsNone(geo.lookup(50.08, 14.43))
                self.assertIsNone(geo.lookup(47.55, 13.62))
                self.assertFalse(geo.has_data)
                self.assertEqual(1, len(messages), messages)
                self.assertIn('damaged', messages[0])
                self.assertEqual([], os.listdir(root))


def write_geonames(directory):
    places = [('Prague', 50.088, 14.421, 'CZ'), ('Hallstatt', 47.562, 13.649, 'AT'), ('Brno', 49.195, 16.608, 'CZ')]
    with open(os.path.join(directory, 'cities500.txt'), 'w', encoding='utf-8') as f:
        for i, (name, lat, lon, country) in enumerate(places):
            f.write('\t'.join([str(i), name, name, '', str(lat), str(lon), 'P', 'PPL', country] + [''] * 10) + '\n')
    with open(os.path.join(directory, 'countryInfo.txt'), 'w', encoding='utf-8') as f:
        f.write('#ISO\tISO3\tISO-Numeric\tfips\tCountry\n')
        f.write('CZ\tCZE\t203\tEZ\tCzechia\n')
        f.write('AT\tAUT\t040\tAU\tAustria\n')


def make_geonames_source(directory):
    """The download folder of GeoNames as a file:// URL: cities500.zip and countryInfo.txt."""
    os.makedirs(directory, exist_ok=True)
    write_geonames(directory)
    cities = os.path.join(directory, 'cities500.txt')
    with zipfile.ZipFile(os.path.join(directory, 'cities500.zip'), 'w') as z:
        z.write(cities, 'cities500.txt')
    os.remove(cities)
    return pathlib.Path(directory).as_uri() + '/'


class GeoNamesRefreshTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.url = make_geonames_source(os.path.join(self.tmp.name, 'source'))
        self.no_source = pathlib.Path(self.tmp.name, 'offline').as_uri() + '/'
        self.dir = os.path.join(self.tmp.name, 'geonames')
        self.messages = []

    def tearDown(self):
        self.tmp.cleanup()

    def refresh(self, url):
        pf.refresh_geonames(self.dir, url, 60, self.messages.append)

    def age(self, days):
        stamp = time.time() - days * 86400
        for name in os.listdir(self.dir):
            os.utime(os.path.join(self.dir, name), (stamp, stamp))

    def test_missing_data_is_downloaded_and_unpacked(self):
        self.refresh(self.url)
        self.assertEqual(['cities500.txt', 'countryInfo.txt'], sorted(os.listdir(self.dir)))
        self.assertEqual('Prague, Czechia', pf.GeoNames(self.dir, silent).lookup(50.08, 14.43))

    def test_fresh_data_is_kept(self):
        self.refresh(self.url)
        self.age(59)
        self.refresh(self.no_source)
        self.assertEqual(['cities500.txt', 'countryInfo.txt'], sorted(os.listdir(self.dir)))
        self.assertEqual(1, len(self.messages), self.messages)

    def test_old_data_is_deleted_before_the_download(self):
        self.refresh(self.url)
        self.age(61)
        self.refresh(self.no_source)
        self.assertEqual([], os.listdir(self.dir))
        self.assertIn('older than 60 days', self.messages[1])
        self.assertIn('download failed', self.messages[2])
        self.assertIsNone(pf.GeoNames(self.dir, silent).lookup(50.08, 14.43))

    def test_old_data_is_replaced(self):
        self.refresh(self.url)
        self.age(61)
        self.refresh(self.url)
        self.assertLess(time.time() - os.path.getmtime(os.path.join(self.dir, 'cities500.txt')), 60)

    def test_incomplete_data_and_manual_zip_are_replaced(self):
        os.makedirs(self.dir)
        touch(os.path.join(self.dir, 'cities500.zip'), b'old manual download')
        touch(os.path.join(self.dir, 'countryInfo.txt'))
        touch(os.path.join(self.dir, 'cities500.txt.tmp'))
        touch(os.path.join(self.dir, 'README'))
        self.refresh(self.url)
        self.assertEqual(['README', 'cities500.txt', 'countryInfo.txt'], sorted(os.listdir(self.dir)))

    def test_broken_archive_leaves_no_data(self):
        broken = os.path.join(self.tmp.name, 'broken')
        os.makedirs(broken)
        touch(os.path.join(broken, 'cities500.zip'), b'not a zip')
        touch(os.path.join(broken, 'countryInfo.txt'))
        self.refresh(pathlib.Path(broken).as_uri() + '/')
        self.assertEqual([], os.listdir(self.dir))
        self.assertIn('BadZipFile', self.messages[-1])


class EvictTest(unittest.TestCase):
    def test_oldest_days_go_first_and_set_days_stay(self):
        with tempfile.TemporaryDirectory() as root:
            now = time.time()
            for age, day in enumerate(['new', 'mid', 'old', 'oldest-protected']):
                touch(os.path.join(root, day, 'a.jpg'), b'x' * 1000)
                touch(os.path.join(root, day, 'ready.jsonl'))
                os.utime(os.path.join(root, day, 'ready.jsonl'), (now - age * 100, now - age * 100))
            cache = pf.Cache(root, (10, 10), pf.GeoNames(root, silent), silent)
            cache.evict(3000, {'oldest-protected'})
            self.assertEqual(['mid', 'new', 'oldest-protected'], sorted(os.listdir(root)))
            cache.evict(5000, set())
            self.assertEqual(['mid', 'new', 'oldest-protected'], sorted(os.listdir(root)))


class LockTest(unittest.TestCase):
    def test_second_command_waits_then_gives_up(self):
        with tempfile.TemporaryDirectory() as root:
            path = os.path.join(root, 'lock')
            with pf.Lock(path, 0):
                with self.assertRaises(pf.LockBusy):
                    with pf.Lock(path, 0):
                        pass
            with pf.Lock(path, 0):
                pass


def save_photo(path, size, orientation=1, gps=None, taken=None):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    exif = Image.Exif()
    exif[0x0112] = orientation
    # IFDs set as dicts; Pillow 9.4 (Debian 12) does not save what get_ifd() returns for a new Exif.
    if gps:
        exif[0x8825] = {1: 'N', 2: (gps[0], 0.0, 0.0), 3: 'E', 4: (gps[1], 0.0, 0.0)}
    if taken:
        exif[0x8769] = {0x9003: taken}
    Image.new('RGB', size, (120, 60, 30)).save(path, exif=exif)


@unittest.skipIf(Image is None, 'Pillow is not installed')
class ResizeTest(unittest.TestCase):
    def test_rotated_photo_fits_the_screen(self):
        with tempfile.TemporaryDirectory() as root:
            source, target = os.path.join(root, 'in.jpg'), os.path.join(root, 'out.jpg')
            save_photo(source, (4000, 3000), orientation=6, gps=(50.0, 14.0), taken='2020:01:02 03:04:05')
            size, exif = pf.resize_photo(source, target, (1920, 1200))
            self.assertEqual((900, 1200), size)
            self.assertEqual('2020-01-02T03:04:05', exif.taken)
            self.assertEqual((50.0, 14.0), exif.gps)
            with Image.open(target) as out:
                self.assertEqual((900, 1200), out.size)
            self.assertEqual(['in.jpg', 'out.jpg'], sorted(os.listdir(root)))

    def test_small_photo_is_not_enlarged(self):
        with tempfile.TemporaryDirectory() as root:
            source, target = os.path.join(root, 'in.jpg'), os.path.join(root, 'out.jpg')
            save_photo(source, (800, 600))
            self.assertEqual((800, 600), pf.resize_photo(source, target, (1920, 1200))[0])

    def test_broken_file_leaves_nothing(self):
        with tempfile.TemporaryDirectory() as root:
            source, target = os.path.join(root, 'in.jpg'), os.path.join(root, 'out.jpg')
            touch(source, b'not a jpeg')
            with self.assertRaises(Exception):
                pf.resize_photo(source, target, (1920, 1200))
            self.assertEqual(['in.jpg'], os.listdir(root))


@unittest.skipIf(Image is None, 'Pillow is not installed')
class PrepareDaySetTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        self.photos = os.path.join(self.root, 'photos')
        self.frame = os.path.join(self.root, 'frame')
        self.geonames_url = make_geonames_source(os.path.join(self.root, 'geonames-source'))
        for day in range(1, 6):
            for hour in (10, 11, 12, 13):
                save_photo(os.path.join(self.photos, 'trip', f'2026-03-0{day} {hour}.00.00.jpg'), (64, 48))
        save_photo(os.path.join(self.photos, 'trip', '2026_03_01-12_30_00.jpg'), (64, 48), gps=(50.088, 14.421))
        save_photo(os.path.join(self.photos, 'old', 'DSC1.JPG'), (48, 64), taken='2001:05:06 07:08:09')
        touch(os.path.join(self.photos, 'old', 'DSC2.JPG'), b'broken')
        touch(os.path.join(self.photos, 'private', '2026-03-01 10.00.00.jpg'), b'never read')
        self.config = os.path.join(self.root, 'folders')
        with open(self.config, 'w') as f:
            f.write(f'{self.photos}\n!{self.photos}/private\n')

    def tearDown(self):
        self.tmp.cleanup()

    def run_set(self, count, now, seed=1):
        return pf.prepare_day_set(self.config, self.frame, count, 3, DAY_END, (32, 32), 10 ** 9,
                                  seed=seed, now=now, geonames_url=self.geonames_url, log=silent)

    def test_set_index_and_pointer(self):
        manifest_path = self.run_set(12, datetime.datetime(2026, 11, 25, 4, 0, 5))
        with open(manifest_path) as f:
            manifest = json.load(f)
        self.assertEqual('2026-11-25T04:00:05', manifest['id'])
        photos = manifest['photos']
        self.assertEqual(12, len(photos))
        for day in {p['day'] for p in photos}:
            self.assertLessEqual(sum(1 for p in photos if p['day'] == day), 3)
        for p in photos:
            self.assertTrue(os.path.exists(os.path.join(self.frame, 'cache', p['day'], p['id'] + '.jpg')))
            self.assertLessEqual(max(p['w'], p['h']), 32)
            self.assertNotIn(self.photos, json.dumps(p))
        with open(os.path.join(self.frame, 'current')) as f:
            self.assertEqual('sets/2026-11-25.json\n', f.read())

        with open(os.path.join(self.frame, 'index')) as f:
            lines = [line.rstrip('\n').split('\t') for line in f]
        self.assertEqual(23, len(lines))
        self.assertEqual(sorted(lines), lines)
        self.assertNotIn('private', ''.join(line[2] for line in lines))
        self.assertIn(['2026-03-01', '2026-03-01T12:30:00', f'{self.photos}/trip/2026_03_01-12_30_00.jpg'], lines)

    def located(self, manifest_path):
        with open(manifest_path) as f:
            return {p['time']: p['location'] for p in json.load(f)['photos'] if p['time'] == '2026-03-01T12:30:00'}

    def test_location_is_looked_up_after_a_night_without_geonames(self):
        source = self.geonames_url
        self.geonames_url = pathlib.Path(self.root, 'offline').as_uri() + '/'
        self.assertEqual({'2026-03-01T12:30:00': None},
                         self.located(self.run_set(100, datetime.datetime(2026, 11, 25, 4, 0))))
        self.geonames_url = source
        self.assertEqual({'2026-03-01T12:30:00': 'Prague, Czechia'},
                         self.located(self.run_set(100, datetime.datetime(2026, 11, 26, 4, 0))))
        with open(os.path.join(self.frame, 'cache', '2026-03-01', 'ready.jsonl')) as f:
            lines = [json.loads(line) for line in f]
        pid = pf.photo_id(os.path.join(self.photos, 'trip', '2026_03_01-12_30_00.jpg'))
        self.assertEqual([(None, [50.088, 14.421]), ('Prague, Czechia', None)],
                         [(r['location'], r.get('gps')) for r in lines if r['id'] == pid])
        # nothing more is written for it
        self.run_set(100, datetime.datetime(2026, 11, 27, 4, 0))
        with open(os.path.join(self.frame, 'cache', '2026-03-01', 'ready.jsonl')) as f:
            self.assertEqual(len(lines), len(f.readlines()))

    def test_damaged_geonames_data_does_not_fail_the_run(self):
        geonames = os.path.join(self.frame, 'geonames')
        os.makedirs(geonames)
        write_geonames(geonames)
        with open(os.path.join(geonames, 'cities500.txt'), 'a') as f:
            f.write('9\tX\tX\t\tnot a number\t14.4\tP\tPPL\tCZ\n')
        messages = []
        manifest_path = pf.prepare_day_set(self.config, self.frame, 100, 3, DAY_END, (32, 32), 10 ** 9, seed=1,
                                           now=datetime.datetime(2026, 11, 25, 4, 0),
                                           geonames_url=self.geonames_url, log=messages.append)
        self.assertEqual({'2026-03-01T12:30:00': None}, self.located(manifest_path))
        self.assertEqual(1, sum(1 for m in messages if 'damaged' in m), messages)
        self.assertEqual([], os.listdir(geonames))
        # the next night downloads the data again and the photo gets its place
        self.assertEqual({'2026-03-01T12:30:00': 'Prague, Czechia'},
                         self.located(self.run_set(100, datetime.datetime(2026, 11, 26, 4, 0))))

    def test_all_photos_with_broken_one_skipped(self):
        manifest_path = self.run_set(100, datetime.datetime(2026, 11, 25, 4, 0))
        with open(manifest_path) as f:
            photos = json.load(f)['photos']
        # 5 days of 5 and 4 photos at most 3 each, plus the readable undated photo.
        self.assertEqual(16, len(photos))
        undated = [p for p in photos if p['day'].startswith('f-')]
        self.assertEqual([('2001-05-06T07:08:09', 'photos/old')], [(p['time'], p['folder']) for p in undated])
        located = [p for p in photos if p['location']]
        for p in located:
            self.assertEqual(('2026-03-01T12:30:00', 'Prague, Czechia'), (p['time'], p['location']))

    def test_new_set_replaces_the_old_one_and_reuses_the_cache(self):
        self.run_set(12, datetime.datetime(2026, 11, 25, 4, 0))
        before = {os.path.join(d, f): os.stat(os.path.join(d, f)).st_mtime_ns
                  for d, _, files in os.walk(os.path.join(self.frame, 'cache')) for f in files if f.endswith('.jpg')}
        self.run_set(12, datetime.datetime(2026, 11, 26, 4, 0))
        self.assertEqual(['2026-11-26.json'], os.listdir(os.path.join(self.frame, 'sets')))
        for path, mtime in before.items():
            self.assertEqual(mtime, os.stat(path).st_mtime_ns, path)

    def test_flash_drive_is_read_before_the_first_write(self):
        events = []

        def recorded(name, function):
            def wrapper(*args, **kwargs):
                events.append(name)
                return function(*args, **kwargs)
            return wrapper

        originals = {'state': pf.Cache._load, 'geonames': pf.GeoNames._load, 'size': pf.Cache.evict}
        resize, write_index = pf.resize_photo, pf.write_index
        pf.Cache._load = recorded('state', originals['state'])
        pf.GeoNames._load = recorded('geonames', originals['geonames'])
        pf.Cache.evict = recorded('size', originals['size'])
        pf.resize_photo = recorded('write', resize)
        pf.write_index = recorded('write', write_index)
        try:
            # the second run finds the cache of the first one
            for day in (25, 26):
                del events[:]
                self.run_set(100, datetime.datetime(2026, 11, day, 4, 0))
                first_write = events.index('write')
                self.assertEqual({'state', 'geonames', 'size'}, set(events[:first_write]), events)
                self.assertEqual({'write'}, set(events[first_write:]), events)
        finally:
            pf.Cache._load, pf.GeoNames._load, pf.Cache.evict = originals['state'], originals['geonames'], originals['size']
            pf.resize_photo, pf.write_index = resize, write_index

    def test_cache_limit_keeps_the_days_of_the_shown_and_the_new_set(self):
        def set_days(manifest_path):
            with open(manifest_path) as f:
                return {p['day'] for p in json.load(f)['photos']}

        cache = os.path.join(self.frame, 'cache')
        first = self.run_set(2, datetime.datetime(2026, 11, 25, 4, 0), seed=1)
        shown = set_days(first)
        with open(first) as f:
            shown_photos = json.load(f)['photos']
        # the day view filled the cache of every day
        with open(os.path.join(self.frame, 'index')) as f:
            index = [line.rstrip('\n').split('\t') for line in f]
        for day_key in {line[0] for line in index}:
            path = next(line[2] for line in index if line[0] == day_key and 'DSC2' not in line[2])
            pf.prepare_day(self.frame, day_key, pf.photo_id(path), 0, 0, (32, 32), silent)
        self.assertEqual(6, len(os.listdir(cache)))

        messages = []
        second = pf.prepare_day_set(self.config, self.frame, 2, 3, DAY_END, (32, 32), 0, seed=2,
                                    now=datetime.datetime(2026, 11, 26, 4, 0), geonames_url=self.geonames_url,
                                    log=messages.append)
        new = set_days(second)
        self.assertEqual(shown | new, set(os.listdir(cache)))
        self.assertLess(len(shown | new), 6)
        for p in shown_photos:
            self.assertTrue(os.path.exists(os.path.join(cache, p['day'], p['id'] + '.jpg')))
        self.assertTrue(any(m.startswith('cache: ') and ' days deleted' in m for m in messages), messages)
        self.assertTrue(any(m.startswith('flash drive: state of ') for m in messages), messages)

    def test_failure_keeps_the_previous_set(self):
        self.run_set(12, datetime.datetime(2026, 11, 25, 4, 0))
        with open(self.config, 'w') as f:
            f.write(f'{self.root}/unmounted\n')
        with self.assertRaises(pf.PhotoFrameError):
            self.run_set(12, datetime.datetime(2026, 11, 26, 4, 0))
        with open(os.path.join(self.frame, 'current')) as f:
            self.assertEqual('sets/2026-11-25.json\n', f.read())
        self.assertEqual(['2026-11-25.json'], os.listdir(os.path.join(self.frame, 'sets')))

    def test_folder_name_that_is_not_utf8(self):
        folder = os.path.join(self.photos, RAW_NAME)
        try:
            save_photo(os.path.join(folder, '2026-03-09 10.00.00.jpg'), (64, 48))
        except OSError as e:
            self.skipTest(f'this file system refuses such a name: {e}')
        touch(os.path.join(folder, '2026-03-09 11.00.00.jpg'), b'broken')
        messages = []
        code = pf.main(['--dir', self.frame, '--size', '32x32', '--memory-limit-mb', '0',
                        'prepare-day-set', '--folders', self.config, '--count', '100',
                        '--geonames-url', self.geonames_url], messages.append)
        self.assertEqual(0, code, messages)
        with open(os.path.join(self.frame, 'current')) as f:
            manifest_path = os.path.join(self.frame, f.read().strip())
        with open(manifest_path, encoding='utf-8') as f:
            entry = next(p for p in json.load(f)['photos'] if p['day'] == '2026-03-09')
        self.assertEqual(f'photos/{SHOWN_NAME}', entry['folder'])

        code = pf.main(['--dir', self.frame, '--size', '32x32', '--memory-limit-mb', '0',
                        'prepare-day', '--day-key', '2026-03-09', '--from', entry['id']], messages.append)
        self.assertEqual(0, code, messages)
        with open(os.path.join(self.frame, 'cache', '2026-03-09', 'day.json'), encoding='utf-8') as f:
            self.assertEqual([f'photos/{SHOWN_NAME}'] * 2, [p['folder'] for p in json.load(f)['photos']])

    def test_command_line(self):
        messages = []
        code = pf.main(['--dir', self.frame, '--size', '32x32', '--memory-limit-mb', '0',
                        'prepare-day-set', '--folders', self.config, '--count', '5', '--seed', '3',
                        '--geonames-url', self.geonames_url], messages.append)
        self.assertEqual(0, code, messages)
        self.assertTrue(messages[-1].startswith('set '), messages)
        self.assertTrue(any(m.startswith('GeoNames data downloaded') for m in messages), messages)
        with pf.Lock(os.path.join(self.frame, 'lock'), 0):
            code = pf.main(['--dir', self.frame, '--lock-wait', '0', '--memory-limit-mb', '0',
                            'prepare-day-set', '--folders', self.config,
                            '--geonames-url', self.geonames_url], messages.append)
        self.assertEqual(pf.EXIT_LOCK_BUSY, code)


class BatchOrderTest(unittest.TestCase):
    def test_nearest_first_next_before_previous(self):
        self.assertEqual([5, 6, 4, 7, 3, 8], pf.batch_order(10, 5, 2, 3))

    def test_ends_of_the_day(self):
        self.assertEqual([0, 1, 2, 3], pf.batch_order(5, 0, 3, 3))
        self.assertEqual([4, 3, 2, 1, 0], pf.batch_order(5, 4, 10, 0))
        self.assertEqual([0], pf.batch_order(1, 0, 10, 10))


@unittest.skipIf(Image is None, 'Pillow is not installed')
class PrepareDayTest(unittest.TestCase):
    KEY = '2026-03-01'

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.photos = os.path.join(self.tmp.name, 'photos', 'trip')
        self.frame = os.path.join(self.tmp.name, 'frame')
        os.makedirs(self.frame)
        self.paths = [os.path.join(self.photos, f'2026-03-01 1{i}.00.00.jpg') for i in range(8)]
        for path in self.paths:
            save_photo(path, (64, 48))
        touch(self.paths[3], b'broken')
        save_photo(os.path.join(self.photos, '2026-03-02 10.00.00.jpg'), (64, 48))
        self.write_index()
        self.messages = []

    def tearDown(self):
        self.tmp.cleanup()

    def write_index(self):
        rules = pf.FolderRules.parse([os.path.dirname(self.photos)], silent)
        pf.write_index(os.path.join(self.frame, 'index'), pf.scan_photos(rules, DAY_END, silent))

    def run_day(self, from_index, before, after, from_id=None):
        pf.prepare_day(self.frame, self.KEY, from_id or pf.photo_id(self.paths[from_index]), before, after, (32, 32),
                       self.messages.append)

    def day_dir(self):
        return os.path.join(self.frame, 'cache', self.KEY)

    def ready_lines(self):
        with open(os.path.join(self.day_dir(), 'ready.jsonl')) as f:
            return [json.loads(line) for line in f]

    def resized(self):
        return sorted(name for name in os.listdir(self.day_dir()) if name.endswith('.jpg'))

    def expected(self, *indices):
        return sorted(pf.photo_id(self.paths[i]) + '.jpg' for i in indices)

    def test_day_list_without_paths(self):
        self.run_day(5, 1, 1)
        with open(os.path.join(self.day_dir(), 'day.json')) as f:
            day = json.load(f)
        self.assertEqual(self.KEY, day['key'])
        self.assertEqual([pf.photo_id(p) for p in self.paths], [p['id'] for p in day['photos']])
        self.assertEqual({'id': pf.photo_id(self.paths[0]), 'time': '2026-03-01T10:00:00', 'folder': 'photos/trip'},
                         day['photos'][0])
        self.assertNotIn(self.tmp.name, json.dumps(day))

    def test_batch_around_the_photo(self):
        self.run_day(5, 1, 2)
        self.assertEqual(self.expected(4, 5, 6, 7), self.resized())
        self.assertEqual([pf.photo_id(self.paths[i]) for i in (5, 6, 4, 7)], [r['id'] for r in self.ready_lines()])
        self.assertTrue(self.messages[-1].startswith('day 2026-03-01: 4 photos resized, 0 unreadable, photo 6 of 8'),
                        self.messages)

    def test_broken_photo_is_marked_and_not_tried_again(self):
        self.run_day(4, 2, 0)
        self.assertEqual(self.expected(2, 4), self.resized())
        failed = [r for r in self.ready_lines() if r.get('failed')]
        self.assertEqual([{'id': pf.photo_id(self.paths[3]), 'failed': True}],
                         [{k: v for k, v in r.items() if k != 'at'} for r in failed])
        self.assertAlmostEqual(time.time(), failed[0]['at'], delta=60)
        self.run_day(2, 0, 2)
        self.assertEqual(1, sum(1 for r in self.ready_lines() if r.get('failed')))
        self.assertTrue(self.messages[-1].startswith('day 2026-03-01: 0 photos resized, 0 unreadable'), self.messages)

    def age_failed_lines(self, at):
        """Rewrites the failed lines as written at the given time; None leaves the time out."""
        lines = self.ready_lines()
        with open(os.path.join(self.day_dir(), 'ready.jsonl'), 'w') as f:
            for record in lines:
                if record.get('failed'):
                    record = {'id': record['id'], 'failed': True}
                    if at is not None:
                        record['at'] = at
                f.write(json.dumps(record) + '\n')

    def test_failed_photo_is_tried_again_after_a_week(self):
        for at in (time.time() - 8 * 86400, None):
            with self.subTest(at=at):
                shutil.rmtree(self.day_dir(), ignore_errors=True)
                touch(self.paths[3], b'broken')
                self.run_day(3, 0, 0)
                self.age_failed_lines(at)
                # still broken: a new failed line, and no third try right after it
                self.run_day(3, 0, 0)
                self.assertTrue(self.messages[-1].startswith('day 2026-03-01: 0 photos resized, 1 unreadable'),
                                self.messages)
                self.run_day(3, 0, 0)
                self.assertTrue(self.messages[-1].startswith('day 2026-03-01: 0 photos resized, 0 unreadable'),
                                self.messages)
                self.assertEqual(2, sum(1 for r in self.ready_lines() if r.get('failed')))
                # readable now and old enough again
                self.age_failed_lines(at)
                save_photo(self.paths[3], (64, 48))
                self.run_day(3, 0, 0)
                self.assertEqual(self.expected(3), self.resized())
                cache = pf.Cache(os.path.join(self.frame, 'cache'), (32, 32), pf.GeoNames(self.frame, silent), silent)
                pid = pf.photo_id(self.paths[3])
                self.assertIn(pid, cache.ready(self.KEY))
                self.assertNotIn(pid, cache.failed(self.KEY))

    def test_failed_photo_is_not_tried_again_within_a_week(self):
        self.run_day(3, 0, 0)
        self.age_failed_lines(time.time() - 6 * 86400)
        save_photo(self.paths[3], (64, 48))
        self.run_day(3, 0, 0)
        self.assertEqual([], self.resized())

    def test_location_is_looked_up_once_the_geonames_data_is_there(self):
        save_photo(self.paths[0], (64, 48), gps=(50.088, 14.421))
        self.run_day(0, 0, 0)
        self.assertEqual([(None, [50.088, 14.421])], [(r['location'], r.get('gps')) for r in self.ready_lines()])
        geonames = os.path.join(self.frame, 'geonames')
        os.makedirs(geonames)
        write_geonames(geonames)
        self.run_day(0, 0, 0)
        self.assertEqual([(None, [50.088, 14.421]), ('Prague, Czechia', None)],
                         [(r['location'], r.get('gps')) for r in self.ready_lines()])
        self.assertTrue(self.messages[-1].startswith('day 2026-03-01: 0 photos resized, 0 unreadable'), self.messages)
        self.run_day(0, 0, 0)
        self.assertEqual(2, len(self.ready_lines()))

    def test_missing_source_file_is_not_marked_failed(self):
        os.remove(self.paths[1])
        self.run_day(1, 0, 0)
        self.assertFalse(os.path.exists(os.path.join(self.day_dir(), 'ready.jsonl')))

    def test_unknown_photo_starts_at_the_first_one(self):
        self.run_day(0, 0, 1, from_id='0123456789ab')
        self.assertEqual(self.expected(0, 1), self.resized())

    def test_unknown_day_fails(self):
        with self.assertRaises(pf.PhotoFrameError):
            pf.prepare_day(self.frame, '2026-03-05', '0123456789ab', 1, 1, (32, 32), silent)
        with self.assertRaises(pf.PhotoFrameError):
            pf.prepare_day(self.frame, '../x', '0123456789ab', 1, 1, (32, 32), silent)

    def test_day_list_follows_the_index(self):
        self.run_day(0, 0, 0)
        day_json = os.path.join(self.day_dir(), 'day.json')
        os.utime(day_json, (1, 1))
        self.run_day(0, 0, 0)
        self.assertEqual(1, os.path.getmtime(day_json))
        save_photo(os.path.join(self.photos, '2026-03-01 20.00.00.jpg'), (64, 48))
        self.write_index()
        self.run_day(0, 0, 0)
        with open(day_json) as f:
            self.assertEqual(9, len(json.load(f)['photos']))

    def test_command_line(self):
        code = pf.main(['--dir', self.frame, '--size', '32x32', '--memory-limit-mb', '0', 'prepare-day',
                        '--day-key', self.KEY, '--from', pf.photo_id(self.paths[0]), '--before', '0', '--after', '1'],
                       self.messages.append)
        self.assertEqual(0, code, self.messages)
        self.assertEqual(self.expected(0, 1), self.resized())

    def test_sigterm_stops_the_script(self):
        script = os.path.join(os.path.dirname(__file__), '..', '..', 'main', 'dist', 'script', 'photoFrame.py')
        with pf.Lock(os.path.join(self.frame, 'lock'), 0):
            process = subprocess.Popen(
                [sys.executable, script, '--dir', self.frame, '--memory-limit-mb', '0', 'prepare-day', '--day-key', self.KEY,
                 '--from', pf.photo_id(self.paths[0])], stdout=subprocess.PIPE, text=True)
            time.sleep(1)  # waits for the lock now
            process.terminate()
            output, _ = process.communicate(timeout=10)
        self.assertEqual(pf.EXIT_STOPPED, process.returncode, output)
        self.assertEqual('stopped\n', output)


@unittest.skipUnless(Image, 'needs Pillow')
class BlockPhotoTest(unittest.TestCase):
    KEY = '2026-03-01'
    NAME = '2026-03-01 10.00.00.jpg'

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        self.photos = os.path.join(self.root, 'photos')
        self.frame = os.path.join(self.root, 'frame')
        for hour in (10, 11, 12, 13):
            save_photo(os.path.join(self.photos, 'trip', f'2026-03-01 {hour}.00.00.jpg'), (64, 48))
        self.blocked = os.path.join(self.photos, 'trip', self.NAME)
        # the same file name in another folder
        self.copy = os.path.join(self.photos, 'copy', self.NAME)
        save_photo(self.copy, (64, 48))
        save_photo(os.path.join(self.photos, 'trip', '2026-03-02 10.00.00.jpg'), (64, 48))
        self.undated = os.path.join(self.photos, 'old', 'DSC1.JPG')
        save_photo(self.undated, (48, 64))
        self.config = os.path.join(self.root, 'folders.cfg')
        with open(self.config, 'w') as f:
            f.write(f'# shown\n{self.photos}')
        self.geonames_url = make_geonames_source(os.path.join(self.root, 'geonames-source'))
        self.manifest_path = self.run_set()
        self.messages = []

    def tearDown(self):
        self.tmp.cleanup()

    def run_set(self):
        return pf.prepare_day_set(self.config, self.frame, 100, 10, DAY_END, (32, 32), 10 ** 9, seed=1,
                                  now=datetime.datetime(2026, 11, 25, 4, 0), geonames_url=self.geonames_url, log=silent)

    def block(self, path, day_key=None):
        pf.block_photo(self.config, self.frame, day_key or self.KEY, pf.photo_id(path), self.messages.append)

    def manifest(self):
        with open(self.manifest_path) as f:
            return json.load(f)

    def set_ids(self):
        return {p['id'] for p in self.manifest()['photos']}

    def index_paths(self):
        with open(os.path.join(self.frame, 'index')) as f:
            return [line.rstrip('\n').split('\t')[2] for line in f]

    def config_lines(self):
        with open(self.config) as f:
            return f.read().split('\n')

    def cached(self, path, day_key=None):
        return os.path.exists(os.path.join(self.frame, 'cache', day_key or self.KEY, pf.photo_id(path) + '.jpg'))

    def test_name_goes_to_the_folder_config(self):
        self.block(self.blocked)
        self.assertEqual(['# shown', self.photos, '!' + self.NAME, ''], self.config_lines())
        self.assertEqual([f'blocked {self.NAME}: added to {self.config}, 2 taken out of the index, 2 out of the set'],
                         self.messages)

    def test_photo_leaves_the_index_the_set_and_the_cache(self):
        set_id = self.manifest()['id']
        self.assertEqual(7, len(self.set_ids()))
        self.assertTrue(self.cached(self.blocked) and self.cached(self.copy))
        self.block(self.blocked)
        self.assertEqual(5, len(self.index_paths()))
        self.assertNotIn(self.NAME, [os.path.basename(p) for p in self.index_paths()])
        self.assertEqual(set_id, self.manifest()['id'])
        self.assertEqual(5, len(self.set_ids()))
        self.assertFalse({pf.photo_id(self.blocked), pf.photo_id(self.copy)} & self.set_ids())
        self.assertFalse(self.cached(self.blocked) or self.cached(self.copy))
        for path in self.index_paths():
            photo = pf.make_photo(path, DAY_END)
            self.assertTrue(self.cached(path, photo.day_key), path)

    def test_day_list_is_written_again(self):
        pf.prepare_day(self.frame, self.KEY, pf.photo_id(self.blocked), 0, 0, (32, 32), silent)
        day_json = os.path.join(self.frame, 'cache', self.KEY, 'day.json')
        with open(day_json) as f:
            self.assertEqual(5, len(json.load(f)['photos']))
        self.block(self.copy)
        with open(day_json) as f:
            ids = [p['id'] for p in json.load(f)['photos']]
        self.assertEqual(3, len(ids))
        self.assertNotIn(pf.photo_id(self.blocked), ids)

    def test_last_photo_of_a_day(self):
        key = pf.folder_day_key(os.path.dirname(self.undated))
        pf.prepare_day(self.frame, key, pf.photo_id(self.undated), 0, 0, (32, 32), silent)
        self.block(self.undated, key)
        self.assertFalse(os.path.exists(os.path.join(self.frame, 'cache', key, 'day.json')))
        self.assertFalse(self.cached(self.undated, key))
        with self.assertRaises(pf.PhotoFrameError):
            pf.prepare_day(self.frame, key, pf.photo_id(self.undated), 0, 0, (32, 32), silent)

    def test_blocked_photo_stays_out_of_the_next_set(self):
        self.block(self.blocked)
        self.manifest_path = self.run_set()
        self.assertEqual(5, len(self.index_paths()))
        self.assertEqual(5, len(self.set_ids()))
        self.assertNotIn(pf.photo_id(self.blocked), self.set_ids())

    def test_second_block_of_the_photo_fails(self):
        self.block(self.blocked)
        with self.assertRaises(pf.PhotoFrameError):
            self.block(self.blocked)
        self.assertEqual(1, self.config_lines().count('!' + self.NAME))

    def test_name_already_in_the_folder_config(self):
        with open(self.config, 'a') as f:
            f.write(f'\n!{self.NAME}\n')
        self.block(self.blocked)
        self.assertEqual(1, self.config_lines().count('!' + self.NAME))
        self.assertNotIn(self.blocked, self.index_paths())
        self.assertTrue(self.messages[0].startswith(f'blocked {self.NAME}: already in '), self.messages)

    def test_unknown_or_malformed_photo(self):
        for day_key, pid in [(self.KEY, '0123456789ab'), ('2026-03-09', pf.photo_id(self.blocked)),
                             ('../x', pf.photo_id(self.blocked)), (self.KEY, 'x')]:
            with self.assertRaises(pf.PhotoFrameError):
                pf.block_photo(self.config, self.frame, day_key, pid, silent)
        self.assertEqual(['# shown', self.photos], self.config_lines())
        self.assertEqual(7, len(self.index_paths()))

    def test_name_that_the_folder_config_cannot_hold(self):
        path = os.path.join(self.photos, 'trip', ' 2026-03-03 10.00.00.jpg')
        save_photo(path, (64, 48))
        self.run_set()
        with self.assertRaises(pf.PhotoFrameError):
            self.block(path, '2026-03-03')
        self.assertIn(path, self.index_paths())

    def test_command_line(self):
        arguments = ['--dir', self.frame, '--memory-limit-mb', '0', 'block-photo', '--folders', self.config,
                     '--day-key', self.KEY, '--id', pf.photo_id(self.blocked)]
        self.assertEqual(0, pf.main(arguments, self.messages.append), self.messages)
        self.assertIn('!' + self.NAME, self.config_lines())
        self.assertEqual(pf.EXIT_FAILED, pf.main(arguments, self.messages.append))
        self.assertTrue(self.messages[-1].startswith('failed: photo '), self.messages)


@unittest.skipIf(Image is None, 'Pillow is not installed')
class OrientationTest(unittest.TestCase):
    def test_turns_match_the_pixels(self):
        from PIL import ImageOps
        stored = Image.new('L', (3, 2))
        stored.putdata([10, 20, 30, 40, 50, 60])

        def shown(orientation):
            image = stored.copy()
            image.getexif()[0x0112] = orientation
            return ImageOps.exif_transpose(image)

        turns = {90: Image.ROTATE_270, 180: Image.ROTATE_180, 270: Image.ROTATE_90}  # Pillow turns to the left
        for orientation in range(1, 9):
            for degrees, transpose in turns.items():
                expected = shown(orientation).transpose(transpose)
                actual = shown(pf.turned_orientation(orientation, degrees))
                self.assertEqual((expected.size, expected.tobytes()), (actual.size, actual.tobytes()),
                                 (orientation, degrees))

    def test_value_outside_the_standard_counts_as_upright(self):
        self.assertEqual(6, pf.turned_orientation(0, 90))
        self.assertEqual(8, pf.turned_orientation(9, 270))


class WriteOrientationTest(unittest.TestCase):
    REST = b'\xff\xdb\x00\x04\x01\x02' + b'\xff\xda\x00\x02scans\xff\xd9trailer'
    JFIF = b'\xff\xe0\x00\x07JFIF\0'

    @staticmethod
    def tiff(order, *entries, tail=b''):
        """An EXIF block with IFD0 at 8; an entry is tag, type, count, value."""
        return ((b'II*\0' if order == '<' else b'MM\0*') + struct.pack(order + 'IH', 8, len(entries))
                + b''.join(struct.pack(order + 'HHII', *entry) for entry in entries)
                + struct.pack(order + 'I', 77) + tail)

    def jpeg(self, *segments):
        return b'\xff\xd8' + b''.join(segments) + self.REST

    def test_only_the_value_changes(self):
        for order, before, after in (('<', 1, 6), ('>', 1 << 16, 6 << 16)):
            # the pointer of the maker notes leads out of the block, exiftool refuses such a photo
            broken = (0x927C, 932, 5, 0xFFFFFF)
            old = self.jpeg(self.JFIF, pf.exif_segment(self.tiff(order, (0x112, 3, 1, before), broken, tail=b'xyz')))
            new = self.jpeg(self.JFIF, pf.exif_segment(self.tiff(order, (0x112, 3, 1, after), broken, tail=b'xyz')))
            self.assertEqual(new, pf.jpeg_with_orientation(old, 6))

    def test_missing_tag_moves_nothing(self):
        for order in '<>':
            old = self.tiff(order, (0x10F, 4, 1, 5), (0x8769, 4, 1, 40), tail=b'odd')
            new = pf.tiff_with_orientation(old, 8)
            self.assertEqual(old[8:], new[8:len(old)])
            ifd = struct.unpack_from(order + 'I', new, 4)[0]
            self.assertEqual(0, ifd % 2)
            self.assertEqual((3, 0x10F, 0x112, 0x8769, 77), (
                *struct.unpack_from(order + 'H', new, ifd),
                *(struct.unpack_from(order + 'H', new, ifd + 2 + 12 * i)[0] for i in range(3)),
                *struct.unpack_from(order + 'I', new, ifd + 38)))

    def test_photo_without_exif(self):
        new = pf.jpeg_with_orientation(self.jpeg(self.JFIF), 6)
        self.assertTrue(new.startswith(b'\xff\xd8' + self.JFIF + b'\xff\xe1'))
        self.assertTrue(new.endswith(self.REST))
        self.assertTrue(pf.jpeg_with_orientation(self.jpeg(), 6).startswith(b'\xff\xd8\xff\xe1'))

    def test_xmp_orientation(self):
        def xmp(value):
            body = pf.XMP_HEADER + f'<a tiff:Orientation="{value}"/><tiff:Orientation>{value}</tiff:Orientation>'.encode()
            return b'\xff\xe1' + struct.pack('>H', len(body) + 2) + body
        self.assertIn(xmp(8), pf.jpeg_with_orientation(self.jpeg(xmp(1)), 8))

    def test_refused(self):
        full = pf.exif_segment(self.tiff('<', (0x10F, 4, 1, 5), tail=bytes(0xFFFF - 40)))
        for data in (b'GIF89a', b'\xff\xd8\xff\xdb', self.jpeg(full),
                     self.jpeg(pf.exif_segment(b'II*\0\xff\xff\0\0')), self.jpeg(pf.exif_segment(b'??'))):
            with self.assertRaises(pf.PhotoFrameError):
                pf.jpeg_with_orientation(data, 6)


@unittest.skipIf(Image is None, 'Pillow is not installed')
class RotatePhotoTest(unittest.TestCase):
    KEY = '2026-03-01'

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = self.tmp.name
        self.photos = os.path.join(self.root, 'photos')
        self.frame = os.path.join(self.root, 'frame')
        self.photo = os.path.join(self.photos, '2026-03-01 10.00.00.jpg')
        save_photo(self.photo, (64, 48), taken='2026:03:01 10:00:00')
        self.plain = os.path.join(self.photos, '2026-03-01 11.00.00.jpg')
        Image.new('RGB', (64, 48), (10, 200, 30)).save(self.plain)  # no EXIF at all
        os.utime(self.photo, (1_000_000_000, 1_000_000_000))
        self.config = os.path.join(self.root, 'folders.cfg')
        with open(self.config, 'w') as f:
            f.write(self.photos)
        url = make_geonames_source(os.path.join(self.root, 'geonames-source'))
        self.manifest_path = pf.prepare_day_set(self.config, self.frame, 100, 10, DAY_END, (32, 32), 10 ** 9, seed=1,
                                                now=datetime.datetime(2026, 11, 25, 4, 0), geonames_url=url, log=silent)

    def tearDown(self):
        self.tmp.cleanup()

    def rotate(self, path, degrees):
        pf.rotate_photo(self.frame, self.KEY, pf.photo_id(path), degrees, (32, 32), silent)

    def entry(self, path):
        with open(self.manifest_path) as f:
            return next(p for p in json.load(f)['photos'] if p['id'] == pf.photo_id(path))

    def cached_size(self, path):
        with Image.open(os.path.join(self.frame, 'cache', self.KEY, pf.photo_id(path) + '.jpg')) as image:
            return image.size

    def test_original_cache_and_set(self):
        backup = os.path.join(self.root, 'backup.jpg')
        os.link(self.photo, backup)
        with open(self.photo, 'rb') as f:
            data = pf.without_metadata(f.read())
        self.assertEqual((32, 24), self.cached_size(self.photo))
        self.rotate(self.photo, 90)
        self.assertEqual((6, (64, 48)), pf.read_orientation(self.photo))
        with open(self.photo, 'rb') as f:
            self.assertEqual(data, pf.without_metadata(f.read()))
        self.assertEqual(1_000_000_000, os.stat(self.photo).st_mtime)
        with Image.open(self.photo) as image:
            self.assertEqual('2026-03-01T10:00:00', pf.read_exif(image).taken)
        self.assertEqual((24, 32), self.cached_size(self.photo))
        entry = self.entry(self.photo)
        self.assertEqual((24, 32, 6), (entry['w'], entry['h'], entry['o']))
        self.assertEqual(1, self.entry(self.plain)['o'])
        self.assertEqual((1, (64, 48)), pf.read_orientation(backup))
        self.assertEqual(sorted([os.path.basename(self.photo), os.path.basename(self.plain)]),
                         sorted(os.listdir(self.photos)))

    def test_rotations_add_up(self):
        for degrees, orientation in ((90, 6), (180, 8), (90, 1), (270, 8)):
            self.rotate(self.photo, degrees)
            self.assertEqual(orientation, pf.read_orientation(self.photo)[0])

    def test_photo_without_exif(self):
        self.rotate(self.plain, 270)
        self.assertEqual(8, pf.read_orientation(self.plain)[0])
        self.assertEqual((24, 32), self.cached_size(self.plain))

    def test_photo_that_is_not_resized(self):
        shutil.rmtree(os.path.join(self.frame, 'cache'))
        self.rotate(self.photo, 90)
        self.assertEqual(6, pf.read_orientation(self.photo)[0])

    def test_failure_leaves_the_photo(self):
        with open(self.photo, 'rb') as f:
            data = f.read()
        damaged = data.replace(b'Exif\0\0MM', b'Exif\0\0XX').replace(b'Exif\0\0II', b'Exif\0\0XX')
        self.assertNotEqual(data, damaged)
        with open(self.photo, 'wb') as f:
            f.write(damaged)
        with self.assertRaises(pf.PhotoFrameError):
            self.rotate(self.photo, 90)
        with open(self.photo, 'rb') as f:
            self.assertEqual(damaged, f.read())
        self.assertEqual(2, len(os.listdir(self.photos)))
        self.assertEqual((32, 24), self.cached_size(self.photo))

    def test_failure_after_the_rotation(self):
        for error in (OSError('flash drive'), pf.Stopped()):
            before = pf.read_orientation(self.photo)[0]
            with mock.patch.object(pf, 'resize_photo', side_effect=error):
                with self.assertRaises(pf.RotatedNotShown):
                    self.rotate(self.photo, 90)
            self.assertEqual(pf.turned_orientation(before, 90), pf.read_orientation(self.photo)[0])
            # the old resized photo is gone, so the next use of the photo resizes it again
            cache = pf.Cache(os.path.join(self.frame, 'cache'), (32, 32), pf.GeoNames(self.root, silent), silent)
            self.assertNotIn(pf.photo_id(self.photo), cache.ready(self.KEY))
            record = cache.ensure(pf.find_in_index(self.frame, self.KEY, pf.photo_id(self.photo)))
            self.assertEqual(pf.read_orientation(self.photo)[0], record['o'])

    def test_failure_of_the_set_keeps_the_resized_photo(self):
        with mock.patch.object(pf, 'update_in_set', side_effect=OSError('flash drive')):
            with self.assertRaises(pf.RotatedNotShown):
                self.rotate(self.photo, 90)
        self.assertEqual(6, pf.read_orientation(self.photo)[0])
        self.assertEqual((24, 32), self.cached_size(self.photo))

    def test_failure_after_the_rotation_has_its_exit_code(self):
        messages = []
        arguments = ['--dir', self.frame, '--size', '32x32', '--memory-limit-mb', '0', 'rotate-photo',
                     '--day-key', self.KEY, '--id', pf.photo_id(self.photo), '--degrees', '90']
        with mock.patch.object(pf, 'resize_photo', side_effect=OSError('flash drive')):
            self.assertEqual(pf.EXIT_NOT_SHOWN, pf.main(arguments, messages.append))
        self.assertTrue(messages[-1].startswith(f'not shown: {self.photo} is rotated'), messages)

    def test_owner_stays(self):
        st = os.stat(self.photo)
        with mock.patch.object(pf.os, 'chown') as chown:
            pf.write_orientation(self.photo, 6, silent)
        chown.assert_called_once_with(os.path.join(os.path.realpath(self.photos), '.rotate-2026-03-01 10.00.00.jpg'),
                                      st.st_uid, st.st_gid)

    def test_owner_that_cannot_be_set(self):
        messages = []
        with mock.patch.object(pf.os, 'chown', side_effect=[PermissionError(), None]) as chown:
            pf.write_orientation(self.photo, 6, messages.append)
        self.assertEqual((-1, os.stat(self.photo).st_gid), chown.call_args.args[1:])
        self.assertEqual([], messages)
        with mock.patch.object(pf.os, 'chown', side_effect=PermissionError()):
            pf.write_orientation(self.photo, 3, messages.append)
        self.assertEqual(3, pf.read_orientation(self.photo)[0])
        self.assertEqual(1, len(messages), messages)
        self.assertIn('does not keep its owner', messages[0])

    def test_link_stays_a_link(self):
        link = os.path.join(self.root, 'link.jpg')
        os.symlink(self.photo, link)
        pf.write_orientation(link, 6, silent)
        self.assertTrue(os.path.islink(link))
        self.assertEqual(6, pf.read_orientation(self.photo)[0])

    def test_command_line(self):
        messages = []
        arguments = ['--dir', self.frame, '--size', '32x32', '--memory-limit-mb', '0', 'rotate-photo',
                     '--day-key', self.KEY, '--id', pf.photo_id(self.photo), '--degrees', '180']
        self.assertEqual(0, pf.main(arguments, messages.append), messages)
        self.assertEqual([f'rotated {self.photo} by 180 degrees, orientation 1 -> 3'], messages)
        os.remove(self.photo)
        self.assertEqual(pf.EXIT_FAILED, pf.main(arguments, messages.append))


if __name__ == '__main__':
    unittest.main()
