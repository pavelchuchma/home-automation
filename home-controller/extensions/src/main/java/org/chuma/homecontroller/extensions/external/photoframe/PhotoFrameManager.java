package org.chuma.homecontroller.extensions.external.photoframe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.extensions.external.inverter.Scheduler;

/**
 * Runs photoFrame.py: the nightly preparation of the daily set, and right after start-up only when there is
 * no set at all. Never catches up a missed night, which would wake the photo disks during the day.
 * <p>
 * One script process at a time; the script also holds its own lock file.
 */
public class PhotoFrameManager {
    static Logger log = LoggerFactory.getLogger(PhotoFrameManager.class.getName());
    static final String SCRIPT_NAME = "photoFrame.py";
    static final String DEV_SCRIPT_DIR = "app/src/main/dist/script";
    static final String CURRENT_SET_FILE = "current";
    static final int EXIT_LOCK_BUSY = 3;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private final PhotoFrameConfig config;
    private final ProcessStarter processStarter;
    private final boolean linux;
    private final Object slotLock = new Object();
    private String running;

    public PhotoFrameManager(PhotoFrameConfig config) {
        this(config, PhotoFrameManager::startProcess, System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux"));
    }

    PhotoFrameManager(PhotoFrameConfig config, ProcessStarter processStarter, boolean linux) {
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
     * Starts the preparation of a new daily set in the background.
     *
     * @return false when another script process is running; the request is then dropped
     */
    public boolean prepareDaySet() {
        return submit("prepare-day-set", daySetCommand());
    }

    public boolean isRunning() {
        synchronized (slotLock) {
            return running != null;
        }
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

    private boolean submit(String name, List<String> command) {
        synchronized (slotLock) {
            if (running != null) {
                log.warn("Photo frame: {} not started, {} is still running", name, running);
                return false;
            }
            running = name;
        }
        Thread thread = new Thread(() -> {
            try {
                execute(name, command);
            } finally {
                synchronized (slotLock) {
                    running = null;
                }
            }
        }, "PhotoFrameScript");
        thread.setDaemon(true);
        thread.start();
        return true;
    }

    private void execute(String name, List<String> command) {
        long startNanos = System.nanoTime();
        log.info("Photo frame: starting {}", String.join(" ", command));
        try {
            Process process = processStarter.start(command);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null; ) {
                    log.info("{}: {}", SCRIPT_NAME, line);
                }
            }
            int exitCode = process.waitFor();
            long seconds = Math.round((System.nanoTime() - startNanos) / 1e9);
            if (exitCode == 0) {
                log.info("Photo frame: {} done in {} s", name, seconds);
            } else if (exitCode == EXIT_LOCK_BUSY) {
                log.warn("Photo frame: {} gave up after {} s, another photoFrame.py holds the lock", name, seconds);
            } else {
                log.error("Photo frame: {} failed with exit code {} after {} s", name, exitCode, seconds);
            }
        } catch (IOException e) {
            log.error("Photo frame: {} failed", name, e);
        } catch (InterruptedException e) {
            log.warn("Photo frame: interrupted while waiting for {}", name);
            Thread.currentThread().interrupt();
        }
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
}
