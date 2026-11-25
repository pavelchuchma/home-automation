package org.chuma.homecontroller.extensions.external.photoframe;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class PhotoFrameManagerTest {
    private Path dir;
    private PhotoFrameConfig config;
    private final List<List<String>> started = new CopyOnWriteArrayList<>();
    private final List<FakeProcess> processes = new CopyOnWriteArrayList<>();

    static class FakeProcess extends Process {
        final CountDownLatch finish = new CountDownLatch(1);
        final int exitCode;
        final InputStream output;

        FakeProcess(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return output;
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            finish.await();
            return exitCode;
        }

        @Override
        public int exitValue() {
            if (finish.getCount() > 0) {
                throw new IllegalThreadStateException();
            }
            return exitCode;
        }

        @Override
        public void destroy() {
            finish.countDown();
        }
    }

    @Before
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("photo-frame-test");
        config = new PhotoFrameConfig(Path.of("/opt/app/script/photoFrame.py"), Path.of("/cfg/folders.txt"), dir,
                LocalTime.of(4, 0), 360, 3, LocalTime.of(4, 0), 1920, 1200, 20480);
    }

    @After
    public void tearDown() throws IOException {
        processes.forEach(FakeProcess::destroy);
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    private PhotoFrameManager manager(boolean linux) {
        return new PhotoFrameManager(config, command -> {
            started.add(command);
            FakeProcess process = new FakeProcess(0, "line 1\nline 2\n");
            processes.add(process);
            return process;
        }, linux);
    }

    private void awaitStarted(int count) throws InterruptedException {
        for (int i = 0; i < 500 && processes.size() < count; i++) {
            Thread.sleep(10);
        }
        Assert.assertEquals(count, processes.size());
    }

    private static void awaitIdle(PhotoFrameManager manager) throws InterruptedException {
        for (int i = 0; i < 500 && manager.isRunning(); i++) {
            Thread.sleep(10);
        }
        Assert.assertFalse("still running", manager.isRunning());
    }

    @Test
    public void daySetCommandOnLinux() {
        Assert.assertEquals(List.of("nice", "-n", "10", "ionice", "-c3", "python3", "/opt/app/script/photoFrame.py",
                        "--dir", dir.toString(), "--size", "1920x1200", "--day-end", "04:00", "--cache-limit-mb", "20480",
                        "prepare-day-set", "--folders", "/cfg/folders.txt", "--count", "360", "--per-day", "3"),
                manager(true).daySetCommand());
    }

    @Test
    public void noIoniceOutsideLinux() {
        List<String> command = manager(false).daySetCommand();
        Assert.assertEquals(List.of("nice", "-n", "10", "python3"), command.subList(0, 4));
        Assert.assertFalse(command.contains("ionice"));
    }

    @Test
    public void firstSetPreparedWhenThereIsNone() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        Assert.assertTrue(manager.prepareFirstSet());
        Assert.assertTrue(manager.isRunning());
        awaitStarted(1);
        processes.get(0).destroy();
        awaitIdle(manager);
        Assert.assertEquals(1, started.size());
    }

    @Test
    public void noRunAtStartUpWhenASetExists() throws IOException {
        Files.writeString(dir.resolve(PhotoFrameManager.CURRENT_SET_FILE), "sets/2026-11-24.json\n");
        PhotoFrameManager manager = manager(true);
        Assert.assertFalse(manager.prepareFirstSet());
        Assert.assertFalse(manager.isRunning());
        Assert.assertTrue(started.isEmpty());
    }

    @Test
    public void oneProcessAtATime() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        Assert.assertTrue(manager.prepareDaySet());
        Assert.assertFalse(manager.prepareDaySet());
        awaitStarted(1);
        Assert.assertTrue(manager.isRunning());

        processes.get(0).destroy();
        awaitIdle(manager);
        Assert.assertTrue(manager.prepareDaySet());
        awaitStarted(2);
    }

    @Test
    public void slotFreedWhenTheProcessDoesNotStart() throws InterruptedException {
        PhotoFrameManager manager = new PhotoFrameManager(config, command -> {
            throw new IOException("python3 not found");
        }, true);
        Assert.assertTrue(manager.prepareDaySet());
        awaitIdle(manager);
        Assert.assertTrue(manager.prepareDaySet());
    }

    @Test
    public void scriptFoundInTheSourceTree() {
        Path script = PhotoFrameManager.locateScript();
        Assert.assertTrue(script.toString(), Files.isRegularFile(script));
        Assert.assertTrue(script.toString(), script.endsWith(Path.of(PhotoFrameManager.DEV_SCRIPT_DIR, PhotoFrameManager.SCRIPT_NAME)));
    }

    private static Path touch(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, "");
    }

    @Test
    public void scriptOfTheDistribution() throws IOException {
        Path home = dir.resolve("home-controller-0.1.0");
        Path jar = touch(home.resolve("lib/extensions-0.1.0.jar"));
        Path script = touch(home.resolve("script/photoFrame.py"));
        Assert.assertEquals(script, PhotoFrameManager.locateScript(jar));
    }

    @Test
    public void scriptNextToABuildJarIsSearchedInTheSourceTree() throws IOException {
        // the IDE runs the app with extensions/build/libs/extensions-0.1.0.jar
        Path jar = touch(dir.resolve("extensions/build/libs/extensions-0.1.0.jar"));
        Path script = touch(dir.resolve("app/src/main/dist/script/photoFrame.py"));
        Assert.assertEquals(script, PhotoFrameManager.locateScript(jar));
    }
}
