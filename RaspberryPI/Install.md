# Raspberry Pi Installation & Configuration Guide

Manual configuration steps applied on top of a stock Raspberry Pi OS image
(target: Pi 4 Model B, 2 GB RAM, Raspberry Pi OS Lite 64-bit, Debian 12
Bookworm) so the machine can be rebuilt from scratch.

Only steps that must be done **by hand on the Pi** belong here. Anything
deployed from a repo (home-controller distribution and its JVM options, the
Grafana/InfluxDB compose stack and its container limits) is configuration-as-code
in git and is installed by the respective `deploy*.sh` scripts — do not
duplicate it in this document, and do not edit those copies on the Pi.

Every new installation or configuration step on the Pi is added here in the same
change as the code that needs it (rule in `home-controller/CLAUDE.md`).

Sections 1–7 are the base installation (merged on 2026-11-24 from
`home-controller/doc/rpi-installation.md`, first written in January 2024),
sections 8–13 the memory hardening after the August 2026 incident, sections
14–16 the cron jobs and the photo frame. A second Pi with Debian 13 is described
in `home-controller/doc/rpi-oa-installation.md`.

## 1. Base system

```bash
sudo apt update
sudo apt upgrade
sudo apt install python3-pip authbind samba samba-common-bin mpd
```

The January 2024 guide also installed `openjdk-17-jre`; it is still installed
but no longer used.

### Java 21

home-controller needs Java 21, which Debian 12 does not package. The Pi runs
Eclipse Temurin 21.0.8+9 (aarch64 JDK tarball from adoptium.net) unpacked in
`/opt/java/jdk-21.0.8+9` and registered as the `java` alternative in manual
mode. The original commands were not recorded; these reproduce the state found
on the Pi on 2026-11-24:

```bash
sudo mkdir -p /opt/java
sudo tar -xzf OpenJDK21U-jdk_aarch64_linux_hotspot_21.0.8_9.tar.gz -C /opt/java
sudo update-alternatives --install /usr/bin/java java /opt/java/jdk-21.0.8+9/bin/java 2100
sudo update-alternatives --set java /opt/java/jdk-21.0.8+9/bin/java
java -version   # openjdk version "21.0.8" ... Temurin
```

## 2. Allow port 80 for user pi

[source](http://www.2ality.com/2010/07/running-tomcat-on-port-80-in-user.html)
Set up `authbind` and allow access to port `80` to user `pi`:

```bash
sudo touch /etc/authbind/byport/80
sudo chmod 500 /etc/authbind/byport/80
sudo chown pi /etc/authbind/byport/80
```

## 3. Fixed USB serial port names

[source](https://www.freva.com/assign-fixed-usb-port-names-to-your-raspberry-pi/)
The default mapping of USB devices to `/dev/ttyUSB*` is random and may change
after boot. Expected devices:

- `ttyUSB_CH340` - USB/serial for the PIC bridge
- `ttyUSB_FT232R` - RS485 for the HVAC control (set in the options)

List USB devices to find attributes usable for the binding:

```bash
dmesg | grep ttyUSB
ls -l /dev/ttyUSB*
```

List the properties of the selected port:

```bash
udevadm info --name=/dev/ttyUSB0 --attribute-walk
```

Create `/etc/udev/rules.d/10-usb-serial.rules` with rules like these:

```
SUBSYSTEM=="tty", ATTRS{idProduct}=="7523", ATTRS{idVendor}=="1a86", SYMLINK+="ttyUSB_CH340"
SUBSYSTEM=="tty", ATTRS{idProduct}=="6001", ATTRS{idVendor}=="0403", SYMLINK+="ttyUSB_FT232R"
```

Apply and verify the mapping:

```bash
sudo udevadm trigger
ls -l /dev/ttyUSB*
```

## 4. Home automation service

The service script is `etc/init.d/homeAutomation` in this directory.

```bash
sudo mkdir /usr/local/bin/homeAutomation/
sudo chmod 2777 /usr/local/bin/homeAutomation/
```

Copy `etc/init.d/homeAutomation` from this directory to `/etc/init.d/homeAutomation`
on the Pi, then register and start the service:

```bash
sudo chmod 755 /etc/init.d/homeAutomation
sudo chown root:root /etc/init.d/homeAutomation
sudo update-rc.d homeAutomation defaults
sudo systemctl restart homeAutomation.service
```

The application itself is installed by `home-controller/script/deploy-pi.sh`.
It runs as user `pi`.

## 5. USB disks

[source](https://raspberrytips.com/mount-usb-drive-raspberry-pi/)
List the attached drives:

```bash
sudo ls -l /dev/disk/by-uuid/
```

Create the mount points (`/mnt/External1T`, `/mnt/External4T`,
`/mnt/External4T-2`, `/mnt/flash`) and add the drives to `/etc/fstab`. State
on 2026-12-22:

```
UUID=81f0103c-84c3-4970-b3ec-8f213d1fb4cf  /mnt/External1T  ext4  defaults,noatime,nofail,x-systemd.automount,x-systemd.device-timeout=20s  0  2
UUID=bf188997-0e5a-4d85-bb79-019b218d894e  /mnt/External4T  ext4  defaults,noatime,nofail,x-systemd.automount,x-systemd.device-timeout=20s  0  2
UUID=a50117c3-6361-4f01-90a6-2752a0d350e2  /mnt/External4T-2  ext4  defaults,noatime,nofail,x-systemd.automount,x-systemd.device-timeout=20s  0  2
UUID=af525804-774a-4b05-8cf9-610a0e3db619  /mnt/flash  f2fs  defaults,noatime,nofail,x-systemd.automount,x-systemd.device-timeout=20s  0  0
```

- The UUIDs belong to the current drives; take the new ones from
  `/dev/disk/by-uuid/` after replacing a drive.
- `x-systemd.automount` mounts a drive on the first access; `nofail` and the
  device timeout keep a missing drive from blocking the boot.
- `/mnt/flash` is the 30 GB USB flash drive of the photo frame (section 16),
  formatted as F2FS. Its root directory belongs to user `pi`, so
  home-controller can write there.

Apply:

```bash
sudo systemctl daemon-reload
sudo mount -a
```

### A drive that dropped out (Input/output error)

Symptom: `ls /mnt/External1T` (or another drive) fails with `Input/output error`,
and `findmnt /mnt/External1T` still shows the old device, e.g. `/dev/sdb1`, while
`lsblk` lists the drive under a new name (`sdd1`). The kernel log has
`USB disconnect`, `EXT4-fs (sdb1): shut down requested` and, later,
`error -5 reading directory block`.

Cause: when a drive disappears, systemd tries to unmount it, but the unmount
fails with `target is busy` when a process (e.g. `smbd` serving the share) has a
file open on it. The dead mount stays, and the automount does nothing while
something is mounted there, so the drive stays dead until somebody notices
(`journalctl -k`, `journalctl -u 'mnt-*.mount'`). On 2026-11-03 this left the
backup drive dead for three weeks; `backup_external.sh` only wrote the error to
its log.

Recovery, shown for `External1T`; the unit name is the mount path with `/`
replaced by `-` (`/mnt/External4T-2` → `mnt-External4T\x2d2`, see
`systemd-escape -p`):

```bash
lsblk -o NAME,SIZE,UUID,MOUNTPOINT                # the new device of the drive's UUID (fstab)
sudo systemctl stop mnt-External1T.automount      # nothing may mount it during the check;
                                                  # this also drops the dead mount
sudo umount -l /mnt/External1T                    # only if findmnt still shows the old device
sudo fsck.ext4 -n -f /dev/sdd1                    # read-only check of the new device
sudo systemctl start mnt-External1T.automount
ls /mnt/External1T                                # mounts it; ext4 replays its journal
findmnt /mnt/External1T                           # must show the new device
```

- Run a repairing `fsck.ext4 -f` (without `-n`) on the unmounted device only
  when the read-only check reports errors.
- A drive that was unplugged cleanly a moment ago needs only
  `sudo umount -l <mount point>` and an access.
- `umount -l` detaches the mount at once even while files are open; the
  processes holding them get errors until they close them.

## 6. Samba server

[source](https://pimylifeup.com/raspberry-pi-samba/)
Set the Samba password of user `pi`:

```bash
sudo smbpasswd -a pi
```

`pi` is the only Samba user (`sudo pdbedit -L`). The macOS mount scripts take
its password from the login keychain.

Add the shares to `/etc/samba/smb.conf`. Every client writes as `pi`, so the
files belong to the same user as those written on the Pi or over NFS
(section 17):

```
[External1T]
   path = /mnt/External1T
   browseable = yes
   writeable = yes
   guest ok = no
   create mask = 0775
   directory mask = 0775
   force user = pi

[External4T]
   path = /mnt/External4T
   browseable = yes
   writeable = yes
   guest ok = no
   create mask = 0775
   directory mask = 0775
   force user = pi

[External4T-2]
   path = /mnt/External4T-2
   browseable = yes
   writeable = yes
   guest ok = no
   create mask = 0775
   directory mask = 0775
   force user = pi
```

Add these to the `[global]` section, next to the Debian defaults (`workgroup`,
logging, `server role`, PAM password sync, `map to guest = bad user`,
`usershare allow guests`):

```
   change notify = no

   unix charset = UTF-8
   dos charset = CP852

   vfs objects = catia fruit streams_xattr
   fruit:metadata = stream
   fruit:model = MacSamba
   fruit:posix_rename = yes
   fruit:veto_appledouble = yes
   fruit:wipe_intentionally_left_blank_rfork = yes
   fruit:delete_empty_adfiles = yes

   server min protocol = SMB2_10
   server max protocol = SMB3
   client signing = disabled
   server signing = disabled
   socket options = TCP_NODELAY IPTOS_LOWDELAY
   use sendfile = yes
   aio read size = 1
   aio write size = 1
   aio max threads = 4
   min receivefile size = 16384
   max xmit = 65535
   name resolve order = host bcast
   kernel oplocks = yes
   posix locking = yes
   strict locking = no
   oplocks = yes
   level2 oplocks = yes
```

- `change notify = no` — see section 12.
- `vfs objects = catia fruit streams_xattr` with the `fruit:` options — for
  the Mac: its extended attributes and resource forks go to ext4 xattrs, so
  no `._*` files come from Samba (unlike NFS, section 17).
- The rest tunes the protocol and the throughput.

Check and apply:

```bash
sudo cp /etc/samba/smb.conf /etc/samba/smb.conf.bak-$(date +%Y%m%d-%H%M%S)
sudo testparm -s                     # must load cleanly
sudo systemctl restart smbd
```

## 7. MPD

Runtime setup and troubleshooting: `home-controller/doc/mpd.md`.

Enable the mpd service:

```bash
sudo systemctl enable --now mpd
```

Copy your playlist to `/var/lib/mpd/playlists/` and update its permissions:

```bash
cp /tmp/cro1-128.mp3.m3u /var/lib/mpd/playlists/
sudo chmod 666 /var/lib/mpd/playlists/cro1-128.mp3.m3u
```

In `/etc/mpd.conf` enable logging, add the `audio_output` of the external sound
card and bind the server to all network interfaces:

```
audio_output {
        type            "alsa"
        name            "Kuchyn"
        device          "front:CARD=carino,DEV=0"        # optional
        format          "44100:16:2"    # optional
        mixer_device    "default"       # optional
        mixer_control   "PCM"           # optional
        mixer_index     "0"             # optional
}

#replace existing value
bind_to_address         "any"
```

Restart mpd:

```bash
sudo systemctl restart mpd.service
```

## Background — why the memory tuning exists

On 2026-08-03 the Pi degraded into a "livelock": a large Samba file transfer
onto the USB-attached disk filled the page cache with dirty pages while
InfluxDB + Grafana + the home-controller JVM already occupied most of the
1.34 GB usable RAM. The kernel never reached the OOM-killer threshold; instead
it kept reclaiming executable pages, so every *new* process (sshd, cron jobs,
Docker health checks) took minutes to hours to start while long-running hot
processes kept working. Only a power cycle recovered the system.

The steps below give the kernel room to breathe (zram), stop bulk writes from
eating RAM (dirty limits), add a guard that kills a hog before the system
freezes (earlyoom), and make container memory limits actually enforceable
(memory cgroup).

## 8. zram swap

zram creates a compressed block device in RAM used as swap. Swapped-out pages
are compressed (~3:1 for typical data) instead of written to the SD card:
swap-in/out latency drops from SD-card milliseconds to CPU microseconds, and
the SD card suffers no write wear. With `PERCENT=25` on a 2 GB Pi the swap
device advertises ~460 MB and physically costs ~150 MB RAM at 3:1 compression.

```bash
sudo apt install zram-tools
```

Set `/etc/default/zramswap` to:

```
ALGO=zstd
PERCENT=25
```

Disable the legacy 200 MB SD-card swap file (zram replaces it):

```bash
sudo systemctl disable --now dphys-swapfile
sudo systemctl restart zramswap
```

Verify:

```bash
swapon --show     # expect /dev/zram0, ~460M, prio 100; no /var/swap
zramctl           # shows algorithm, compressed vs. uncompressed size
```

Note: zram is not extra RAM — the compressed pool itself consumes memory, and
incompressible pages compress ~1:1. It widens the safety margin; it does not
remove the need for the OOM guard in section 10.

## 9. Dirty page cache limits

By default Linux allows dirty (written but not yet flushed) file data to grow
to 20% of RAM (~270 MB on this Pi) before throttling writers. A bulk write
over Samba onto a slow USB disk therefore floods RAM with dirty pages faster
than the disk drains them — this was the direct trigger of the 2026-08-03
incident.

Create `/etc/sysctl.d/99-writeback.conf`:

```
# Cap dirty page cache so bulk writes to slow USB disks cannot exhaust RAM.
# Background writeback starts at 32 MB; writers are blocked at 128 MB.
vm.dirty_background_bytes = 33554432
vm.dirty_bytes = 134217728
```

Apply without reboot:

```bash
sudo sysctl --system
```

Verify:

```bash
sysctl vm.dirty_background_bytes vm.dirty_bytes
# during a large transfer, "Dirty:" in /proc/meminfo should stay <= ~128 MB
grep Dirty /proc/meminfo
```

Trade-off: sequential bulk writes are throttled earlier, so a huge transfer
takes somewhat longer end-to-end. Interactive responsiveness of the rest of
the system is preserved, which is the priority on this machine.

## 10. earlyoom — userspace OOM guard

When memory pressure builds up gradually, the kernel OOM killer may never
fire: the system livelocks (reclaiming executable pages over and over) while
technically still having a few free pages. `earlyoom` watches free memory +
swap from userspace and SIGTERMs (then SIGKILLs) the process with the highest
memory usage before the machine becomes unresponsive.

```bash
sudo apt install earlyoom
```

Set `/etc/default/earlyoom` to:

```
EARLYOOM_ARGS="-m 5 -s 10 --prefer (^|/)(influxd|rsync)$ --avoid (^|/)(home-controller|java|sshd|systemd|init)$"
```

- `-m 5 -s 10` — act when free RAM < 5% and free swap < 10%.
- `--prefer` — sacrifice InfluxDB (Docker restarts it automatically thanks to
  `restart: unless-stopped`) or a running rsync backup (re-runs next night)
  first.
- `--avoid` — never kill the home-controller JVM, sshd, or systemd.
- Do NOT put shell quotes around the regexes: systemd expands
  `$EARLYOOM_ARGS` without shell quote processing, so quotes would become
  literal characters. The regexes contain no whitespace, so none are needed.

```bash
sudo systemctl enable --now earlyoom
sudo systemctl restart earlyoom
```

Verify — the startup lines must echo both regexes back:

```bash
systemctl is-active earlyoom
journalctl -u earlyoom --no-pager | grep -iE "Preferring|avoid killing"
#   Preferring to kill process names that match regex '(^|/)(influxd|rsync)$'
#   Will avoid killing process names that match regex '(^|/)(home-...)$'
```

## 11. Memory cgroup controller

Raspberry Pi OS ships with the **memory cgroup controller disabled** to save a
little RAM. Without it, container memory limits are silently ignored — a
`docker compose up` only prints a warning that is easy to miss ("Your kernel
does not support memory limit capabilities or the cgroup is not mounted.
Limitation discarded.") and `docker inspect <name> --format '{{.HostConfig.Memory}}'`
reports `0`.

Check first:

```bash
cat /sys/fs/cgroup/cgroup.controllers   # must contain "memory"
```

If `memory` is absent, append the two parameters to the **single line** in
`/boot/firmware/cmdline.txt` (keep everything on one line — a stray newline
makes the Pi unbootable, so back the file up first):

```bash
sudo cp /boot/firmware/cmdline.txt /boot/firmware/cmdline.txt.bak
sudo sed -i 's/$/ cgroup_enable=memory cgroup_memory=1/' /boot/firmware/cmdline.txt
cat /boot/firmware/cmdline.txt          # sanity-check: still ONE line
```

**A reboot is required.** After the reboot:

```bash
cat /sys/fs/cgroup/cgroup.controllers   # now includes "memory"
```

Then **force-recreate the containers**. Docker discards a memory limit at
container *creation* time, so containers created while the controller was
missing keep `Memory=0` forever — and a plain `docker compose up -d` will not
fix them: the compose file has not changed, so its config hash still matches
and compose reports the containers as up to date (verified with
`docker compose up --dry-run -d`, which prints "Running" instead of
"Recreate"). Restarting them, or rebooting again, does not help either.

```bash
cd ~/grafana && docker compose up -d --force-recreate
docker inspect influxdb grafana --format '{{.Name}} Memory={{.HostConfig.Memory}}'
# expect 419430400 (400m) for both containers, not 0
docker stats --no-stream    # LIMIT column shows the configured caps
```

Cost: memory accounting adds roughly 1% RAM overhead — negligible compared to
having an unbounded database container.

## 12. Samba change notification

`smbd` spawns a helper process, `smbd-notifyd`, which keeps the entire
change-notify database **in memory** (no tdb on disk) — one record per watched
path per client. macOS Finder registers recursive watches over whatever it has
open, and an inotify watch also fires for changes made *locally*, outside SMB,
so a nightly rsync across a watched tree floods notifyd too. With the large
media trees on the `External*` shares the record count explodes.

Two things then compound. Samba allocates those records through talloc in many
small chunks, so they all come from the `brk` heap rather than `mmap`; glibc can
only shrink a `brk` heap when its *top* is free, so a single live record pins
everything below it. The peak therefore becomes permanent — the process never
gives the memory back, even after every client disconnects.

Measured on 2026-08-16, 12 days after the previous restart, with **zero clients
connected**:

```
VmHWM:  1306664 kB    # peak RSS = 1.28 GB on a 1.8 GB host
VmRSS:   813556 kB    # still held, flat over 90 s - not a running leak
VmSwap:  409748 kB    # occupying the entire zram device
```

The 813 MB was pure `[heap]` (confirmed via `/proc/<pid>/smaps`), which is what
had filled zram to 100% and left the host with no reclaimable headroom.

Fix — disable change notify in the `[global]` section of `/etc/samba/smb.conf`:

```
   change notify = no
```

```bash
sudo cp /etc/samba/smb.conf /etc/samba/smb.conf.bak-$(date +%Y%m%d-%H%M%S)
sudo testparm -s                     # must load cleanly before restarting
sudo systemctl restart smbd
```

Verify:

```bash
testparm -s -v 2>/dev/null | grep -i 'change notify'   # change notify = No
ps -eo pid,rss,comm | grep notifyd                     # ~12 MB, and stays there
```

Trade-off: Finder/Explorer no longer auto-refresh when files change on the
server and need a manual refresh. On a home NAS that is an acceptable price for
roughly 800 MB of RAM. Note that `man smb.conf` says of this parameter *"You
should never need to change this parameter"* — that advice assumes a host with
enough RAM, not a 1.8 GB Pi where the helper claimed two thirds of it.

Alternatives considered and rejected: `MemoryMax=` on `smbd.service` caps the
whole slice, so hitting the limit could OOM-kill the main `smbd` mid-transfer
rather than notifyd; a periodic `systemctl restart smbd` treats the symptom and
still lets the peak recur between restarts.

Not yet verified: that notifyd stays small **during** a large transfer. The
mechanism says it should, since there is nothing left to register, but this
needs confirming after the next bulk copy or nightly backup.

## 13. Grafana container memory limit

The 250m cap originally given to Grafana in `grafana/docker-compose.yml` was
too tight for Grafana 13, which runs unified storage, a bleve search index and
an authz-grpc-server. The Go heap alone filled the cap:

```
memory.current  262021120 / max 262144000    # 99.95% of the limit
anon            239 MB of the 250 MB         # ~17 MB left for page cache
memory.events   max = 51758                  # times the cgroup hit its ceiling
```

With no room for page cache the kernel kept evicting and re-reading Grafana's
own binary from the SD card: ~280 major faults/s and a sustained ~40 MB/s read
on `mmcblk0`, which pushed host iowait to 55–78% and load to ~6.8 while the CPU
sat idle. Dashboard queries took minutes and returned HTTP 400 with
`context canceled`.

Note the failure mode: a `mem_limit` that is merely *too small* does not
produce a clean OOM kill and restart. The container never gets killed — it
livelocks inside its own cgroup and hammers the SD card indefinitely. Check
`memory.events` (field `max`) rather than assuming a non-zero `oom_kill` is the
only sign of trouble:

```bash
CG=$(docker inspect grafana --format '{{.Id}}')
cat /sys/fs/cgroup/system.slice/docker-$CG.scope/memory.events
```

Raised to 400m (`mem_limit` in the compose file, which is configuration-as-code
— edit it in git and redeploy, not on the Pi). Grafana then settles at ~270 MB
of 400 MB, `memory.events max` stays at 0 and major faults drop to 0.

## 14. Weather forecast cron jobs

Copy `usr/local/bin/homeAutomation/downloadForecast.sh` and `archiveForecast.sh`
from this directory to the same path on the Pi (no deploy script copies them),
make them executable and add to the crontab of user `pi`:

```
42 * * * * /usr/local/bin/homeAutomation/downloadForecast.sh
15 1 1 * * /usr/local/bin/homeAutomation/archiveForecast.sh >> /usr/local/bin/homeAutomation/out/weather-archive/archive.log 2>&1
```

What they do and the data format: `home-controller/doc/weather-forecast.md`.

## 15. Home automation backup

`usr/local/bin/homeAutomation/backupHomeAutomation.sh` copies `/usr/local/bin/homeAutomation`
(`cfg/`, logs, `out/weather/`, `out/weather-archive/`) to `/mnt/External4T/backup/pi/homeAutomation/`
with `rsync -a` and no `--delete`, so files removed from the SD card stay in the backup. The
deployed application (`home-controller-*`) is skipped because it can be rebuilt from git.
It aborts if `/mnt/External4T` is not mounted or `backup/.backup_marker` is missing. It runs at
23:30, before `/usr/local/bin/backup_external.sh` (00:00) mirrors `/mnt/External4T/backup/` to the
1T disk, so the data ends up on both disks. Copy it like the forecast scripts and add to the
crontab of user `pi`:

```
30 23 * * * /usr/local/bin/homeAutomation/backupHomeAutomation.sh >> /home/pi/backupHomeAutomation.log 2>&1
```

The external disks must be in `/etc/fstab` with `x-systemd.automount`, see section 5.

## 16. Photo frame

The photo frame of the wall tablet resizes photos with the Python script
`photoFrame.py` that comes with the home-controller distribution. Plan and
details: `home-controller/doc/todo/008-photo-frame.md`.

Pillow for the script (Pillow 9.4.0 on Debian 12):

```bash
sudo apt install python3-pil
```

User `pi` must be able to write the photo folders: ↺ ↻ on the tablet rotate the original.

The flash drive `/mnt/flash` must be mounted as in section 5. It is formatted
as F2FS, not FAT: the drive is fast only where it appends, and a write into a
place written earlier takes about a second. On vfat every photo added to an
existing day folder of the cache made such writes, and a nightly run took 18
to 30 minutes; on F2FS, which only appends, it takes about 3 minutes. To
format a new or replaced drive (it deletes everything on it; the cache, the
index and the GeoNames files are made again by the next run):

```bash
sudo apt install f2fs-tools
sudo systemctl stop mnt-flash.automount mnt-flash.mount
sudo sfdisk --part-type /dev/sdX 1 83      # the flash drive, see lsblk
sudo mkfs.f2fs -f -l flash /dev/sdX1
sudo blkid /dev/sdX1                       # the UUID for /etc/fstab, section 5
sudo systemctl daemon-reload
sudo systemctl start mnt-flash.automount
sudo chown pi:pi /mnt/flash
```

Nothing to install for the place names of the captions: the nightly run
downloads the GeoNames files (`cities500.zip`, unpacked, and `countryInfo.txt`)
from download.geonames.org into `/mnt/flash/photo-frame/geonames/` when they are
missing or older than 60 days. It needs internet access at 04:00; without it
the photos get no location and the next night tries again.

home-controller starts the script every night at 04:00, and right after its
own start only when there is no daily set yet. The script runs as user `pi`
and must read the photo folders.

The folder config file says which photo folders are shown:
`/usr/local/bin/homeAutomation/cfg/photo-frame-folders.cfg` (the path is set
in `PiConfigurator`, `cfg/` is in the backup of section 15). One absolute
path per line; `!` in front excludes a
folder; the longest matching path wins; `#` starts a comment. `!` with a file
name blocks the photos of that name in every folder; home-controller appends
such a line when 🚫 is pressed on the tablet, so user `pi` must be able to
write the file:

```bash
cat > /usr/local/bin/homeAutomation/cfg/photo-frame-folders.cfg <<'EOF'
# shown
/mnt/External4T-2/photos-work/Akce
/mnt/External4T-2/photos-work/Rodinka
# not shown
!/mnt/External4T-2/photos-work/Rodinka/private
EOF
```

Without the file the nightly run fails with an error in the application log
and the previous set stays. To make the first set without waiting for 04:00,
delete `/mnt/flash/photo-frame/current` (if there is one) and restart
home-controller.

### Wall tablet screen control

home-controller turns the tablet screen off 10 minutes after the last presence
(PIRs `pirJid`, `pirObyv`, `pirSch`, or a touch on the tablet page) and on
again at the next one, never between 01:00 and 06:00. It needs the FreeKiosk
REST API of the tablet (`tablet/doc/freekiosk.md` at the repo root) in
`/usr/local/bin/homeAutomation/cfg/app.properties`:

```properties
# FreeKiosk on the tablet; empty = no screen control
tablet.api.url=http://<tablet-ip>:8080
# X-Api-Key, empty while FreeKiosk has no key set
tablet.api.key=
# the page the tablet shows; loaded after a wake when another one is shown
tablet.page.url=http://<pi-ip>/tablet
```

Restart home-controller afterwards. The log then says `Tablet screen control
started`. The tablet needs a fixed address (DHCP reservation): a sign of life
of the tablet page is recognised by it.

### Door camera view on the wall tablet

home-controller shows the door camera on the tablet when the door bell rings
or the PIR at the entrance sees movement
(`home-controller/doc/door-camera.md`). It needs the stream of the camera Pi
in `/usr/local/bin/homeAutomation/cfg/app.properties`:

```properties
# MJPEG stream of the door camera as home-controller reaches it; empty = no door camera view
doorCamera.streamUrl=http://<camera-ip>:8080/stream
```

Use the IP address of the camera Pi's Ethernet interface. Since 2026-12-27
home-controller passes the stream on to the pages (`/rest/doorcamera/stream`),
so only this Pi has to reach that address; the value is the same as before. Give
that interface a fixed address first (DHCP reservation on the router). Restart
home-controller afterwards.
The log then says `Door camera control started`; the tablet page finds the
camera within 30 s without a reload.

2026-12-06: not set on the Pi yet; it comes with the deploy of the door camera
view (todo 008, step 6 of the camera plan).

2026-12-07: set on the Pi to the Ethernet address of the camera Pi, and
home-controller restarted. The value was saved through the application, which
checks the URL and writes the file itself:

```shell
cp -p cfg/app.properties cfg/app.properties.bak.$(date +%Y%m%d-%H%M%S)
curl -X POST --data-urlencode 'doorCamera.streamUrl=http://<camera-ip>:8080/stream' http://localhost/rest/options/save
sudo /etc/init.d/homeAutomation restart
```

That address is reserved on the router, like the address of the tablet (owner,
2026-12-07).

## 17. NFS server

`External4T` and `External4T-2` are exported over NFS next to Samba (section 6),
as a faster way for the Mac to work with many small files. Samba stays: the two
run side by side on the same directory.

```bash
sudo apt install nfs-kernel-server     # nfs-common and rpcbind are already there
sudo cp /etc/exports /etc/exports.bak-$(date +%Y%m%d-%H%M%S)
echo '/mnt/External4T <lan-subnet>(rw,async,insecure,no_subtree_check,all_squash,anonuid=1000,anongid=1000)' | sudo tee -a /etc/exports
echo '/mnt/External4T-2 <lan-subnet>(rw,async,insecure,no_subtree_check,all_squash,anonuid=1000,anongid=1000)' | sudo tee -a /etc/exports
sudo exportfs -ra
sudo exportfs -v                       # both exports with the options above
```

`<lan-subnet>` is the home LAN in CIDR form (`192.168.x.0/22`). The options:

- `all_squash,anonuid=1000,anongid=1000` — every client acts as `pi`, like
  `force user = pi` in Samba. The Mac user has uid 502, so without this the files
  would belong to a user that does not exist on the Pi. Access is controlled
  only by the client address; there is no password.
- `insecure` — the macOS client connects from a port above 1024 unless mounted
  with `resvport`, and a Finder mount (`nfs://…`) does not use it.
- `async` — the server confirms a write before it is on the disk, as Samba does
  by default. The dirty page limits of section 9 apply to NFS writes too.

NFSv3 is enough: the macOS client speaks NFSv4.0 and 4.1 (`man mount_nfs`),
but not 4.2, and those give it nothing here. The kernel server runs 8 `nfsd`
threads (the default in `/etc/nfs.conf`); they cost almost no memory.

Mount on the Mac (no `sudo` needed for a directory the user owns):

```bash
mkdir -p ~/mnt/External4T
mount -t nfs -o rw,vers=3,tcp,nfc,rwsize=1048576,locallocks,intr pi.local:/mnt/External4T ~/mnt/External4T
```

`External4T-2` is mounted the same way on `~/mnt/External4T-2`.

- `rw` — writes leave `._*` files (see the caveat below); the nightly
  cleanup deletes them. Many files are still written faster with `rsync`.
- `nfc` — the Mac sends file names in NFC, the form Samba and the Linux tools
  use. Without it names with diacritics are written decomposed (NFD) and look
  the same but do not match.
- `rwsize=1048576` — the default 32 KB block reads a large file at about half
  the speed (measured below).
- `locallocks` — file locks stay on the Mac; `rpc.statd`/NLM are not needed.

Caveat — AppleDouble files: NFSv3 has no extended attributes, so whenever the
Mac sets one on a file over NFS it stores it in a second file `._<name>` next
to it. That happens when a file is written by a process under a third-party
app (IntelliJ, Claude Code and every shell or tool started from them get
`com.apple.provenance` on every file they create; Finder and screenshots do
not), when a file that already carries attributes is copied (quarantine of
downloads, Finder tags, `FinderInfo`, screenshot metadata, resource forks),
and when an attribute is set later (a Finder tag or comment). Reading and
browsing create none. The Mac renames and deletes `._<name>` together with
the file; a rename or delete done on the Pi leaves it orphaned. Such a write
costs twice the round trips, and the `._*` files stay on the disk where MPD
and the backups see them (`photoFrame.py` skips every name that starts with a
dot). Samba stores the same
attribute in an ext4 xattr (`streams_xattr`), so no `._*` files come from
there. There is no way around it from either side: `mount_nfs` has no option
for it on NFSv3; its `namedattr` (NFSv4 named attributes) needs `OPENATTR`,
which the Linux server does not implement; and the Linux server's own xattr
support (RFC 8276) is NFSv4.2 only, which macOS does not speak. The `._*`
files written over NFS are deleted every night, see below. Many files are
written faster with `rsync -a <src>/ pi@pi.local:/mnt/External4T/<dst>/` over
ssh, which creates none.

### Nightly cleanup of the AppleDouble files

`usr/local/bin/cleanAppleDouble.py` deletes the `._*` files on the whole
disk given to it. `usr/local/bin/backup_external.sh` (section 15) runs it on
`External4T` and `External4T-2` as its first step after the mount and marker
checks, before the mirror to the 1T disk, so the files do not reach the backup.
`External4T-2` is not backed up; it is cleaned there only so the files do not
pile up. A failed cleanup only writes a
`WARNING` to the log and the backup runs anyway.

A file is deleted only when all of these hold; anything else is kept and listed
as `kept: <path>: <reason>`:

- its name starts with `._`, it is a regular file (no symlink or directory) and
  it lies on the same filesystem as the mount point it was given;
- it has 26 bytes to 1 MiB and parses as AppleDouble version 2 (magic
  `00051607`, version `00020000`, 1–16 entries with known IDs, every entry
  inside the file);
- it holds no real resource fork: the resource fork entry is missing, empty or
  the 286-byte blank fork macOS writes. A real resource fork is data of its own;
- it is still the same file (inode, size, mtime) right before the delete.

The deleted files carry only attributes: `com.apple.provenance`, quarantine,
last use date, "open with", and Finder tags or comments when there are any. The
first dry run on 2026-12-13 found 92 such files (none with tags or resource
forks, one orphan) and nothing it would keep.

Without `--delete` the script only lists what it would delete:

```bash
python3 -I /usr/local/bin/cleanAppleDouble.py /mnt/External4T          # dry run
```

One summary line per disk goes to `/home/pi/rsync_external_backup.log`:
`AppleDouble cleanup of /mnt/External4T: deleted N, kept N, failed N`, with the
number of directories it may not read (the Grafana backups owned by root).

Install, from the repo root (`backup_external.sh` runs from the crontab of user
`pi` at 00:00, section 15):

```bash
scp RaspberryPI/usr/local/bin/cleanAppleDouble.py RaspberryPI/usr/local/bin/backup_external.sh pi@pi.local:/tmp/
ssh pi@pi.local 'sudo cp /usr/local/bin/backup_external.sh /usr/local/bin/backup_external.sh.bak-$(date +%Y%m%d) &&
  sudo install -m 755 /tmp/cleanAppleDouble.py /tmp/backup_external.sh /usr/local/bin/'
```

### .DS_Store files

Finder keeps the view settings of a folder (icon layout, sort order, window
size) in a `.DS_Store` file in it, over SMB and NFS alike. On the Mac it is told
not to write them on network and USB disks; it then does not remember the view
of such folders:

```bash
defaults write com.apple.desktopservices DSDontWriteNetworkStores -bool true
defaults write com.apple.desktopservices DSDontWriteUSBStores -bool true
killall Finder
```

The 16 files already on `External4T` were deleted once on 2026-12-13 (14 with
the `Bud1` header of the format, 2 empty). Files that still turn up are listed
on the Pi with `find /mnt/External4T -xdev -name .DS_Store`.

Measured on 2026-12-12 from the Mac over Wi-Fi (round trip to the Pi ~3 ms),
the same share mounted over SMB 3.1.1 and NFSv3 with the options above; 1000
files of 1–64 KB in 20 directories (32 MB) and one 256 MB file, median of 3
rounds. The server page cache was warm for reads, so the disk is left out.

| Test | SMB | NFS | |
|------|-----|-----|---|
| `stat` of every file (cold client cache) | 7.1 s | 0.2 s | NFS 35× faster: `READDIRPLUS` brings the attributes with the listing |
| read every small file | 24.5 s | 9.6 s | NFS 2.6× faster |
| write the small files | 53.7 s | 54.7 s | the same; NFS writes a `._*` file for each |
| delete them | 28.6 s | 37.2 s | NFS slower; it deletes the `._*` files too |
| read the large file | 77 MB/s | 61 MB/s | |
| write the large file (with `fsync`) | 69 MB/s | 36 MB/s | the same with client `async` or `wsize=131072` |
| small files, `rsync -a` over ssh | — | — | 5.3 s, 10× faster than either mount |
| small files, `tar \| ssh` | — | — | 3.3 s |

A small-file write costs about 54 ms on either protocol, ~18 round trips. For
the large file the 32 KB default block read at 36 MB/s, 64 KB at 50 MB/s,
128 KB at 64 MB/s and 1 MB at 68 MB/s.

Kernel panic on the Mac (macOS 26.7.3), 2026-12-12 15:05: `Kernel data abort`
(null pointer) in `kernel_task`, with `com.apple.filesystems.nfs` the only
kext in the backtrace. No NFS share was mounted at that moment. In the
hour before, the share had been mounted and unmounted about ten times for
the measurements, once with `umount` failing on `Resource busy` and the next
`mount` failing on `Operation not permitted`. The likely cause is the Mac's
NFS client tripping over a mount left half torn down. The cause is not
proven, but it counts against using NFS on the Mac.

Unmount with `diskutil unmount ~/mnt/External4T`, not `umount`: on 2026-12-13
`umount` failed with `Resource busy` although `sudo lsof` showed no open file
on the mount, and `diskutil unmount` (not forced) then succeeded at once. It
first asks the Disk Arbitration clients such as Spotlight and Finder to let go.
Never force the unmount of an NFS mount.

The next `diskutil unmount` the same day, started from `far2l` with a panel
open in the share, failed and left the mount half torn down: it was gone from
`mount` and `nfsstat -m`, but every access to `~/mnt/External4T` hung in the
kernel (state `U`), and so did `diskarbitrationd`, Finder and `far2l`; only a
reboot of the Mac cleared it. So before an unmount, move every `far2l` panel
and Finder window out of the share (`lsof` does not show a directory that is
only watched), and mount and unmount as rarely as possible.

Not yet verified: that the export comes up after a reboot. `/mnt/External4T`
is an automount (section 5), and `exportfs` at boot should trigger it.

## Change log

| Date | Change | Reason |
|------|--------|--------|
| 2026-08-04 | Applied and verified all of §8–§11 (then numbered §1–§4): zram swap, dirty page limits, earlyoom, memory cgroup controller (rebooted; containers force-recreated, limits now enforced at 400m/250m) | Post-mortem of the 2026-08-03 memory livelock |
| 2026-08-16 | §12 `change notify = no` in smb.conf + smbd restart; §13 Grafana `mem_limit` 250m → 400m and container force-recreated | `smbd-notifyd` held 813 MB RSS + 410 MB swap (1.28 GB peak) with no clients connected, filling zram to 100%; Grafana thrashed inside its 250m cgroup at ~40 MB/s off the SD card. Available RAM 218 MB → 1051 MB, load 6.8 → 0.8, iowait 55–78% → 0–2% |
| 2026-11-24 | Merged the base installation from `home-controller/doc/rpi-installation.md` as §1–§7 (Java 21 and `fstab` updated to the state of the Pi); the existing §1–§8 renumbered to §8–§15; §16 photo frame: `apt install python3-pil`; GeoNames is downloaded by the script itself | One installation guide for the Pi; photo frame (todo 008) |
| 2026-11-24 | §16: the folder config file `cfg/photo-frame-folders.txt`; home-controller starts the script at 04:00 | Photo frame (todo 008), step 3 |
| 2026-11-25 | §5: recovery of a drive that dropped out; `External1T` (dead since 2026-11-03, `fsck -n` clean) and `External4T` (unplugged by hand) remounted that way | `backup_external.sh` had failed every night since 2026-11-04 with `Input/output error` |
| 2026-11-26 | §16: `tablet.api.url`, `tablet.api.key`, `tablet.page.url` in `cfg/app.properties` | Photo frame (todo 008), step 7: screen control of the wall tablet |
| 2026-12-06 | §16: `doorCamera.streamUrl` in `cfg/app.properties` described; not set on the Pi yet | Door camera view on the wall tablet (todo 008, camera plan); the option is set with its deploy |
| 2026-12-07 | §16: `doorCamera.streamUrl` set in `cfg/app.properties` (saved over `/rest/options/save`), home-controller restarted | The door camera view is turned on; the build with it was deployed on 2026-12-06 |
| 2026-12-12 | §17: `nfs-kernel-server` installed, `/mnt/External4T` exported to the LAN over NFSv3 | Samba is slow for the Mac on many small files; measured against NFS |
| 2026-12-13 | §17: `cleanAppleDouble.py` added as the first step of `backup_external.sh`; both scripts now in the repo | The Mac's NFS client leaves `._*` files on the disk and they went to the backup |
| 2026-12-13 | §17: Finder on the Mac stops writing `.DS_Store` on network and USB disks; the existing ones on `External4T` deleted | Finder litter on the shared disk and in its backup |
| 2026-12-18 | §6 brought in line with `/etc/samba/smb.conf` on the Pi: the `External4T-2` share, `force user = pi` and masks 0775 on all shares, the `[global]` settings beyond the Debian defaults; nothing changed on the Pi | The section still showed the first setup (two shares, masks 0777) |
| 2026-12-18 | §17: `/mnt/External4T-2` exported over NFSv3 with the same options; `backup_external.sh` cleans the `._*` files on it too | The Mac mounts the second 4T disk the same way as `External4T` |
| 2026-12-22 | §16: the folder config file renamed to `cfg/photo-frame-folders.cfg`; its folders now are `Akce` and `Rodinka` under `/mnt/External4T-2/photos-work` (owner) | The photo frame shows the photos of the second 4T disk; a `.cfg` name for a config file |
| 2026-12-22 | §5, §16: `f2fs-tools` installed (the package also rebuilt the initramfs images); `/mnt/flash` formatted as F2FS (label `flash`, partition type 83), new UUID in `/etc/fstab` without the vfat options, old file kept as `/etc/fstab.bak.20261222`; root directory owned by `pi`. The cache, the index and GeoNames were made again | On vfat a write into an existing day folder took about 2 s on this drive and a nightly run 18 to 30 minutes; measured on F2FS: 36 ms and a run of 188 s |
| 2026-12-22 | §16: the folder config file also holds `!<file name>` lines, appended by home-controller for photos blocked on the tablet; nothing to set up on the Pi | Photo frame (todo 008), blocking a photo |
| 2026-12-27 | §16: `doorCamera.streamUrl` is now the address for home-controller, not for the tablet; the value on the Pi stays | The pages get the stream through home-controller (todo 018) |

## Open hardware issue

The power supply reports `Undervoltage detected!` during the boot current
spike (seen on the 2026-08-04 morning boots; `vcgencmd get_throttled` returned
`0x50000`). It caused a failed boot — red LED only, no green activity — while
two USB disks were attached and spinning up. Replace the PSU with an official
5.1 V / 3 A unit (and its cable), and power USB disks from a self-powered hub.
Unrelated to the memory livelock above.

2026-11-25: still open, and it drops drives. On 2026-11-03 23:39:56 plugging in
the bus-powered WD Elements 2620 gave `Undervoltage detected!`, and in the same
second the WD My Book (`External1T`, powered from 12 V) disconnected; its mount
stayed dead for three weeks (section 5). On 2026-11-25 `Undervoltage detected!`
repeated every 20–30 s after a drive was replugged, and `vcgencmd get_throttled`
returned `0x50005` (under-voltage and throttling right now).
