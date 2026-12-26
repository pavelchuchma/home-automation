package org.chuma.homecontroller.extensions.external.photoframe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.extensions.external.inverter.Scheduler;

/**
 * Runs photoFrame.py: the nightly preparation of the daily set, and right after start-up only when there is
 * no set at all. Never catches up a missed night, which would wake the photo disks during the day. The day view
 * of the page asks for batches of one day, blocks photos and turns their originals.
 * <p>
 * One script process at a time; the script also holds its own lock file. Rules of the slot:
 * <ul>
 *     <li>a batch asked for while another process runs waits; a newer batch replaces the waiting one;</li>
 *     <li>a waiting batch of another day stops the running batch, at most one photo of work is lost;</li>
 *     <li>the daily set is never stopped; asked for during a batch, it runs next, before a waiting batch;</li>
 *     <li>an edit of a photo (block, rotation) is never dropped or stopped; the waiting ones run first, in their order.</li>
 * </ul>
 */
public class PhotoFrameManager {
    static Logger log = LoggerFactory.getLogger(PhotoFrameManager.class.getName());
    static final String SCRIPT_NAME = "photoFrame.py";
    static final String DEV_SCRIPT_DIR = "app/src/main/dist/script";
    static final String CURRENT_SET_FILE = "current";
    static final int EXIT_LOCK_BUSY = 3;
    static final int EXIT_NOT_SHOWN = 5;
    private static final int NOT_ENDED = -1;
    public static final Pattern DAY_KEY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}|f-[0-9a-f]{12}");
    public static final Pattern PHOTO_ID = Pattern.compile("[0-9a-f]{12}");
    private static final Set<Integer> ROTATIONS = Set.of(90, 180, 270);
    static final int KEPT_ROTATIONS = 50;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private final PhotoFrameConfig config;
    private final ProcessStarter processStarter;
    private final boolean linux;
    private final Object slotLock = new Object();
    // guarded by slotLock
    private Job running;
    private Job waitingBatch;
    private boolean daySetWaiting;
    private final Deque<Job> waitingEdits = new ArrayDeque<>();
    // state of the last rotations by their ticket
    private final Map<Long, RotationState> rotations = new LinkedHashMap<>();
    // starts at the time, so a page never meets a ticket of the application before a restart
    private long lastTicket = System.currentTimeMillis();

    public enum RotationState {
        RUNNING,
        DONE,
        /** The original is as it was. */
        FAILED,
        /** The original is rotated, but the frame does not have the rotated photo. */
        NOT_SHOWN;

        static RotationState of(int exitCode) {
            return (exitCode == 0) ? DONE : (exitCode == EXIT_NOT_SHOWN) ? NOT_SHOWN : FAILED;
        }
    }

    /** Which photos of the day a batch resizes, relative to the photo it starts from. */
    public enum Direction {
        BOTH, FORWARD, BACKWARD
    }

    public PhotoFrameManager(PhotoFrameConfig config) {
        this(config, PhotoFrameManager::startProcess, System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux"));
    }

    public PhotoFrameManager(PhotoFrameConfig config, ProcessStarter processStarter, boolean linux) {
        this.config = config;
        this.processStarter = processStarter;
        this.linux = linux;
    }

    public void start() {
        Scheduler.getInstance().scheduleTask(config.nightlyRun(), this::prepareDaySet);
        log.info("Photo frame: daily set at {} in {}, script {}", config.nightlyRun(), config.dir(), config.script());
        // the check may wait for the automount of the flash drive, so it does not hold up the start-up
        new Thread(this::prepareFirstSet, "PhotoFrameStart").start();
    }

    /**
     * Starts the preparation when there is no daily set at all (first install).
     *
     * @return true when it was started
     */
    boolean prepareFirstSet() {
        if (Files.exists(config.dir().resolve(CURRENT_SET_FILE))) {
            return false;
        }
        log.info("Photo frame: no daily set in {}, preparing one now", config.dir());
        return prepareDaySet();
    }

    /**
     * Starts the preparation of a new daily set in the background, or after a running batch.
     *
     * @return false when the daily set is already running or waiting; the request is then dropped
     */
    public boolean prepareDaySet() {
        return submit(daySetJob());
    }

    private Job daySetJob() {
        return new Job(Kind.DAY_SET, "prepare-day-set", daySetCommand(), null);
    }

    /**
     * Asks for a batch of the day view: the photos around {@code fromId} in the given direction, see the rules of
     * the slot.
     *
     * @throws IllegalArgumentException for a malformed day key or photo id
     */
    public void prepareDay(String dayKey, String fromId, Direction direction) {
        validate(dayKey, fromId);
        int before = (direction == Direction.FORWARD) ? 0 : config.batchSize();
        int after = (direction == Direction.BACKWARD) ? 0 : config.batchSize();
        submit(new Job(Kind.BATCH, "prepare-day " + dayKey, dayCommand(dayKey, fromId, before, after), dayKey));
    }

    /**
     * Blocks the photo for good: the script adds its file name to the folder config and takes the photo out of
     * the index, the active set and the cache.
     *
     * @throws IllegalArgumentException for a malformed day key or photo id
     */
    public void blockPhoto(String dayKey, String photoId) {
        validate(dayKey, photoId);
        submit(new Job(Kind.EDIT, "block-photo " + dayKey + " " + photoId, blockCommand(dayKey, photoId), null));
    }

    /**
     * Turns the original of the photo clockwise, see rotate-photo of the script.
     *
     * @param degrees 90, 180 or 270
     * @return ticket for {@link #rotationState(long)}
     * @throws IllegalArgumentException for a malformed day key or photo id, or other degrees
     */
    public long rotatePhoto(String dayKey, String photoId, int degrees) {
        validate(dayKey, photoId);
        if (!ROTATIONS.contains(degrees)) {
            throw new IllegalArgumentException("Invalid degrees: " + degrees);
        }
        synchronized (slotLock) {
            long ticket = ++lastTicket;
            rotations.put(ticket, RotationState.RUNNING);
            if (rotations.size() > KEPT_ROTATIONS) {
                rotations.remove(rotations.keySet().iterator().next());
            }
            Job job = new Job(Kind.EDIT, "rotate-photo " + dayKey + " " + photoId,
                    rotateCommand(dayKey, photoId, degrees), null);
            job.ticket = ticket;
            submit(job);
            return ticket;
        }
    }

    /** @return null for an unknown ticket: too old, or from before a restart */
    public RotationState rotationState(long ticket) {
        synchronized (slotLock) {
            return rotations.get(ticket);
        }
    }

    private static void validate(String dayKey, String photoId) {
        if (dayKey == null || !DAY_KEY.matcher(dayKey).matches()) {
            throw new IllegalArgumentException("Invalid day key: " + dayKey);
        }
        if (photoId == null || !PHOTO_ID.matcher(photoId).matches()) {
            throw new IllegalArgumentException("Invalid photo id: " + photoId);
        }
    }

    public boolean isRunning() {
        synchronized (slotLock) {
            return running != null;
        }
    }

    /** @return true while a batch of the day runs or waits */
    public boolean isDayBusy(String dayKey) {
        synchronized (slotLock) {
            return (running != null && dayKey.equals(running.dayKey) && !running.stopped)
                    || (waitingBatch != null && dayKey.equals(waitingBatch.dayKey));
        }
    }

    List<String> dayCommand(String dayKey, String fromId, int before, int after) {
        List<String> command = scriptCommand();
        command.addAll(List.of("prepare-day",
                "--day-key", dayKey,
                "--from", fromId,
                "--before", Integer.toString(before),
                "--after", Integer.toString(after)));
        return command;
    }

    List<String> blockCommand(String dayKey, String photoId) {
        List<String> command = scriptCommand();
        command.addAll(List.of("block-photo",
                "--folders", config.folderConfig().toString(),
                "--day-key", dayKey,
                "--id", photoId));
        return command;
    }

    List<String> rotateCommand(String dayKey, String photoId, int degrees) {
        List<String> command = scriptCommand();
        command.addAll(List.of("rotate-photo",
                "--day-key", dayKey,
                "--id", photoId,
                "--degrees", Integer.toString(degrees)));
        return command;
    }

    List<String> daySetCommand() {
        List<String> command = scriptCommand();
        command.addAll(List.of("prepare-day-set",
                "--folders", config.folderConfig().toString(),
                "--count", Integer.toString(config.setSize()),
                "--per-day", Integer.toString(config.maxPerDay())));
        return command;
    }

    private List<String> scriptCommand() {
        List<String> command = new ArrayList<>(List.of("nice", "-n", "10"));
        if (linux) {
            command.addAll(List.of("ionice", "-c3"));
        }
        command.addAll(List.of("python3", config.script().toString(),
                "--dir", config.dir().toString(),
                "--size", config.width() + "x" + config.height(),
                "--day-end", config.dayEnd().format(TIME_FORMAT),
                "--cache-limit-mb", Integer.toString(config.cacheLimitMb())));
        return command;
    }

    private boolean submit(Job job) {
        synchronized (slotLock) {
            if (running == null) {
                startLocked(job);
                return true;
            }
            if (job.kind == Kind.EDIT) {
                waitingEdits.add(job);
                return true;
            }
            if (!job.isBatch()) {
                if (running.kind == Kind.DAY_SET || daySetWaiting) {
                    log.warn("Photo frame: {} not started, it is already running or waiting", job.name);
                    return false;
                }
                log.info("Photo frame: {} waits for {}", job.name, running.name);
                daySetWaiting = true;
                return true;
            }
            if (job.command.equals(running.command) && !running.stopped) {
                // the same batch is running already
                return true;
            }
            waitingBatch = job;
            if (running.isBatch() && !running.dayKey.equals(job.dayKey) && !running.stopped) {
                log.info("Photo frame: stopping {}, {} asked for", running.name, job.name);
                running.stopped = true;
                if (running.process != null) {
                    running.process.destroy();
                }
            }
            return true;
        }
    }

    private void startLocked(Job job) {
        running = job;
        Thread thread = new Thread(() -> {
            int exitCode = NOT_ENDED;
            try {
                exitCode = execute(job);
            } finally {
                synchronized (slotLock) {
                    running = null;
                    if (job.ticket != null) {
                        rotations.replace(job.ticket, RotationState.of(exitCode));
                    }
                    Job next = waitingEdits.poll();
                    if (next == null && daySetWaiting) {
                        daySetWaiting = false;
                        next = daySetJob();
                    } else if (next == null && waitingBatch != null) {
                        next = waitingBatch;
                        waitingBatch = null;
                    }
                    if (next != null) {
                        startLocked(next);
                    }
                }
            }
        }, "PhotoFrameScript");
        thread.setDaemon(true);
        thread.start();
    }

    /** @return exit code of the script, NOT_ENDED when it did not start or was not waited for */
    private int execute(Job job) {
        long startNanos = System.nanoTime();
        log.info("Photo frame: starting {}", String.join(" ", job.command));
        try {
            Process process = processStarter.start(job.command);
            synchronized (slotLock) {
                job.process = process;
                if (job.stopped) {
                    process.destroy();
                }
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null; ) {
                    log.info("{}: {}", SCRIPT_NAME, line);
                }
            }
            int exitCode = process.waitFor();
            long seconds = Math.round((System.nanoTime() - startNanos) / 1e9);
            boolean stopped;
            synchronized (slotLock) {
                stopped = job.stopped;
            }
            if (exitCode == 0) {
                log.info("Photo frame: {} done in {} s", job.name, seconds);
            } else if (stopped) {
                log.info("Photo frame: {} stopped after {} s", job.name, seconds);
            } else if (exitCode == EXIT_LOCK_BUSY) {
                log.warn("Photo frame: {} gave up after {} s, another photoFrame.py holds the lock", job.name, seconds);
            } else if (exitCode == EXIT_NOT_SHOWN) {
                log.warn("Photo frame: {} changed the original, but not the photo of the frame, after {} s", job.name,
                        seconds);
            } else {
                log.error("Photo frame: {} failed with exit code {} after {} s", job.name, exitCode, seconds);
            }
            return exitCode;
        } catch (IOException e) {
            log.error("Photo frame: {} failed", job.name, e);
        } catch (InterruptedException e) {
            log.warn("Photo frame: interrupted while waiting for {}", job.name);
            Thread.currentThread().interrupt();
        }
        return NOT_ENDED;
    }

    private static Process startProcess(List<String> command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("PYTHONIOENCODING", "utf-8");
        return builder.start();
    }

    /**
     * Finds photoFrame.py: {@code <app home>/script/} in the distribution (this class is in {@code <app home>/lib/}),
     * otherwise the source tree around the compiled classes or the jar, for a run from the IDE. Never fails the start-up:
     * a script that is not there makes only the runs fail.
     */
    public static Path locateScript() {
        Path code;
        try {
            code = Path.of(PhotoFrameManager.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | RuntimeException e) {
            log.error("Photo frame: cannot find the location of the application classes", e);
            return Path.of(DEV_SCRIPT_DIR, SCRIPT_NAME).toAbsolutePath();
        }
        return locateScript(code);
    }

    /**
     * @param code the jar or the classes directory of this class
     */
    static Path locateScript(Path code) {
        if (Files.isRegularFile(code)) {
            Path script = code.getParent().resolveSibling("script").resolve(SCRIPT_NAME);
            // a jar of the build directory (run from the IDE) has no script next to it
            if (Files.isRegularFile(script)) {
                return script;
            }
        }
        for (Path dir = code; dir != null; dir = dir.getParent()) {
            Path script = dir.resolve(DEV_SCRIPT_DIR).resolve(SCRIPT_NAME);
            if (Files.isRegularFile(script)) {
                return script;
            }
        }
        log.error("Photo frame: {} not found above {}", SCRIPT_NAME, code);
        return Path.of(DEV_SCRIPT_DIR, SCRIPT_NAME).toAbsolutePath();
    }

    /** Starts the script process, with stderr merged into stdout. Replaced by a fake in tests. */
    public interface ProcessStarter {
        Process start(List<String> command) throws IOException;
    }

    private enum Kind {
        DAY_SET, BATCH, EDIT
    }

    /** One script run; only a batch has the day key. */
    private static final class Job {
        final Kind kind;
        final String name;
        final List<String> command;
        final String dayKey;
        // set only for a rotation
        Long ticket;
        // guarded by slotLock
        Process process;
        boolean stopped;

        Job(Kind kind, String name, List<String> command, String dayKey) {
            this.kind = kind;
            this.name = name;
            this.command = command;
            this.dayKey = dayKey;
        }

        boolean isBatch() {
            return kind == Kind.BATCH;
        }
    }
}
