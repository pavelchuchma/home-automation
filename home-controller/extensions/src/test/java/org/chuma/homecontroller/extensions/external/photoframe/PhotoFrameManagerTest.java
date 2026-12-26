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
        volatile boolean destroyed;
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
            destroyed = true;
            finish.countDown();
        }

        /** Ends the process normally. */
        void end() {
            finish.countDown();
        }
    }

    @Before
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("photo-frame-test");
        config = new PhotoFrameConfig(Path.of("/opt/app/script/photoFrame.py"), Path.of("/cfg/folders.txt"), dir,
                LocalTime.of(4, 0), 360, 3, LocalTime.of(4, 0), 1920, 1200, 20480, 10);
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
        processes.get(0).end();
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

        processes.get(0).end();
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

    private static final String DAY_A = "2026-03-24";
    private static final String DAY_B = "f-0123456789ab";
    private static final String PHOTO_1 = "111111111111";
    private static final String PHOTO_2 = "222222222222";
    private static final String PHOTO_3 = "333333333333";

    private static List<String> tail(List<String> command) {
        return command.subList(command.indexOf(command.contains("prepare-day") ? "prepare-day" : "prepare-day-set"),
                command.size());
    }

    @Test
    public void dayCommands() throws InterruptedException {
        PhotoFrameManager manager = manager(false);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        awaitStarted(1);
        Assert.assertEquals(List.of("nice", "-n", "10", "python3", "/opt/app/script/photoFrame.py", "--dir", dir.toString()),
                started.get(0).subList(0, 7));
        Assert.assertEquals(List.of("prepare-day", "--day-key", DAY_A, "--from", PHOTO_1, "--before", "10", "--after", "10"),
                tail(started.get(0)));
        Assert.assertEquals(List.of("prepare-day", "--day-key", DAY_B, "--from", PHOTO_2, "--before", "0", "--after", "10"),
                tail(manager.dayCommand(DAY_B, PHOTO_2, 0, 10)));
        processes.get(0).end();
        awaitIdle(manager);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BACKWARD);
        awaitStarted(2);
        Assert.assertEquals(List.of("--before", "10", "--after", "0"), started.get(1).subList(started.get(1).size() - 4, started.get(1).size()));
    }

    @Test
    public void malformedDayRequestsAreRefused() {
        PhotoFrameManager manager = manager(true);
        for (String[] request : new String[][]{{"../x", PHOTO_1}, {"2026-3-24", PHOTO_1}, {null, PHOTO_1},
                {DAY_A, "11111111111"}, {DAY_A, "ABCDEF012345"}, {DAY_A, "1111111111111"}, {DAY_A, null}}) {
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> manager.prepareDay(request[0], request[1], PhotoFrameManager.Direction.BOTH));
        }
        Assert.assertFalse(manager.isRunning());
    }

    @Test
    public void batchOfTheSameDayWaitsAndANewerOneReplacesIt() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        awaitStarted(1);
        manager.prepareDay(DAY_A, PHOTO_2, PhotoFrameManager.Direction.FORWARD);
        manager.prepareDay(DAY_A, PHOTO_3, PhotoFrameManager.Direction.FORWARD);
        Assert.assertTrue(manager.isDayBusy(DAY_A));
        Assert.assertFalse(manager.isDayBusy(DAY_B));
        Thread.sleep(50);
        Assert.assertEquals(1, processes.size());
        Assert.assertFalse(processes.get(0).destroyed);

        processes.get(0).end();
        awaitStarted(2);
        Assert.assertTrue(started.get(1).contains(PHOTO_3));
        processes.get(1).end();
        awaitIdle(manager);
        Assert.assertEquals(2, started.size());
        Assert.assertFalse(manager.isDayBusy(DAY_A));
    }

    @Test
    public void sameBatchTwiceRunsOnce() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        awaitStarted(1);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        processes.get(0).end();
        awaitIdle(manager);
        Assert.assertEquals(1, started.size());
    }

    @Test
    public void batchOfAnotherDayStopsTheRunningBatch() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        awaitStarted(1);
        manager.prepareDay(DAY_B, PHOTO_2, PhotoFrameManager.Direction.BOTH);
        Assert.assertFalse(manager.isDayBusy(DAY_A));
        Assert.assertTrue(manager.isDayBusy(DAY_B));
        awaitStarted(2);
        Assert.assertTrue(processes.get(0).destroyed);
        Assert.assertTrue(started.get(1).contains(DAY_B));
        processes.get(1).end();
        awaitIdle(manager);
    }

    @Test
    public void batchWaitsForTheDaySetWhichIsNeverStopped() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        Assert.assertTrue(manager.prepareDaySet());
        awaitStarted(1);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        manager.prepareDay(DAY_B, PHOTO_2, PhotoFrameManager.Direction.BOTH);
        Assert.assertTrue(manager.isDayBusy(DAY_B));
        Thread.sleep(50);
        Assert.assertEquals(1, processes.size());
        Assert.assertFalse(processes.get(0).destroyed);

        processes.get(0).end();
        awaitStarted(2);
        Assert.assertTrue(started.get(1).contains(DAY_B));
        processes.get(1).end();
        awaitIdle(manager);
        Assert.assertEquals(2, started.size());
    }

    @Test
    public void daySetAskedForDuringABatchRunsNextBeforeTheWaitingBatch() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        awaitStarted(1);
        Assert.assertTrue(manager.prepareDaySet());
        Assert.assertFalse("one waiting daily set is enough", manager.prepareDaySet());
        manager.prepareDay(DAY_A, PHOTO_2, PhotoFrameManager.Direction.FORWARD);

        processes.get(0).end();
        awaitStarted(2);
        Assert.assertTrue(started.get(1).contains("prepare-day-set"));
        Assert.assertFalse(processes.get(0).destroyed);
        processes.get(1).end();
        awaitStarted(3);
        Assert.assertTrue(started.get(2).contains(PHOTO_2));
        processes.get(2).end();
        awaitIdle(manager);
    }

    @Test
    public void blockCommand() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.blockPhoto(DAY_A, PHOTO_1);
        awaitStarted(1);
        Assert.assertEquals(List.of("block-photo", "--folders", "/cfg/folders.txt", "--day-key", DAY_A, "--id", PHOTO_1),
                started.get(0).subList(started.get(0).indexOf("block-photo"), started.get(0).size()));
        Assert.assertEquals(List.of("--dir", dir.toString()), started.get(0).subList(7, 9));
        Assert.assertFalse("a block is not a batch of the day", manager.isDayBusy(DAY_A));
        processes.get(0).end();
        awaitIdle(manager);
    }

    @Test
    public void malformedBlocksAreRefused() {
        PhotoFrameManager manager = manager(true);
        for (String[] request : new String[][]{{"../x", PHOTO_1}, {null, PHOTO_1}, {DAY_A, "../../etc/x"}, {DAY_A, null}}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> manager.blockPhoto(request[0], request[1]));
        }
        Assert.assertFalse(manager.isRunning());
    }

    @Test
    public void blocksWaitForTheBatchAndRunFirstInTheirOrder() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.prepareDay(DAY_A, PHOTO_1, PhotoFrameManager.Direction.BOTH);
        awaitStarted(1);
        Assert.assertTrue(manager.prepareDaySet());
        manager.prepareDay(DAY_A, PHOTO_2, PhotoFrameManager.Direction.FORWARD);
        manager.blockPhoto(DAY_A, PHOTO_1);
        manager.blockPhoto(DAY_B, PHOTO_3);
        manager.blockPhoto(DAY_A, PHOTO_1);
        Thread.sleep(50);
        Assert.assertEquals(1, processes.size());
        Assert.assertFalse(processes.get(0).destroyed);

        String[][] expected = {{"block-photo", PHOTO_1}, {"block-photo", PHOTO_3}, {"block-photo", PHOTO_1},
                {"prepare-day-set", "--count"}, {"prepare-day", PHOTO_2}};
        for (int i = 0; i < expected.length; i++) {
            processes.get(i).end();
            awaitStarted(i + 2);
            Assert.assertTrue(started.get(i + 1).toString(), started.get(i + 1).containsAll(List.of(expected[i])));
        }
        processes.get(expected.length).end();
        awaitIdle(manager);
        Assert.assertEquals(expected.length + 1, started.size());
    }

    @Test
    public void daySetAskedForDuringABlockRunsAfterIt() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        manager.blockPhoto(DAY_A, PHOTO_1);
        awaitStarted(1);
        Assert.assertTrue(manager.prepareDaySet());
        Assert.assertFalse("one waiting daily set is enough", manager.prepareDaySet());
        processes.get(0).end();
        awaitStarted(2);
        Assert.assertTrue(started.get(1).contains("prepare-day-set"));
        manager.blockPhoto(DAY_B, PHOTO_2);
        Thread.sleep(50);
        Assert.assertFalse("the daily set is never stopped", processes.get(1).destroyed);
        processes.get(1).end();
        awaitStarted(3);
        Assert.assertTrue(started.get(2).contains("block-photo"));
        processes.get(2).end();
        awaitIdle(manager);
    }

    @Test
    public void rotationTellsItsState() throws InterruptedException {
        PhotoFrameManager manager = manager(true);
        long first = manager.rotatePhoto(DAY_A, PHOTO_1, 90);
        long second = manager.rotatePhoto(DAY_A, PHOTO_1, 270);
        Assert.assertNotEquals(first, second);
        awaitStarted(1);
        Assert.assertEquals(List.of("rotate-photo", "--day-key", DAY_A, "--id", PHOTO_1, "--degrees", "90"),
                started.get(0).subList(started.get(0).indexOf("rotate-photo"), started.get(0).size()));
        Assert.assertEquals(PhotoFrameManager.RotationState.RUNNING, manager.rotationState(first));
        processes.get(0).end();
        awaitStarted(2);
        Assert.assertEquals(PhotoFrameManager.RotationState.DONE, manager.rotationState(first));
        Assert.assertEquals(PhotoFrameManager.RotationState.RUNNING, manager.rotationState(second));
        processes.get(1).end();
        awaitIdle(manager);
        Assert.assertEquals(PhotoFrameManager.RotationState.DONE, manager.rotationState(second));
        Assert.assertNull(manager.rotationState(1));
    }

    @Test
    public void rotationThatFails() throws InterruptedException {
        PhotoFrameManager manager = new PhotoFrameManager(config, command -> {
            throw new IOException("no python");
        }, true);
        long ticket = manager.rotatePhoto(DAY_A, PHOTO_1, 90);
        awaitIdle(manager);
        Assert.assertEquals(PhotoFrameManager.RotationState.FAILED, manager.rotationState(ticket));
    }

    @Test
    public void rotationStateFollowsTheExitCode() throws InterruptedException {
        int[] exitCodes = {1, PhotoFrameManager.EXIT_NOT_SHOWN};
        PhotoFrameManager manager = new PhotoFrameManager(config, command -> {
            FakeProcess process = new FakeProcess(exitCodes[processes.size()], "");
            processes.add(process);
            process.end();
            return process;
        }, true);
        long failed = manager.rotatePhoto(DAY_A, PHOTO_1, 90);
        long notShown = manager.rotatePhoto(DAY_A, PHOTO_1, 90);
        awaitStarted(2);
        awaitIdle(manager);
        Assert.assertEquals(PhotoFrameManager.RotationState.FAILED, manager.rotationState(failed));
        Assert.assertEquals(PhotoFrameManager.RotationState.NOT_SHOWN, manager.rotationState(notShown));
    }

    @Test
    public void malformedRotationsAreRefused() {
        PhotoFrameManager manager = manager(true);
        Assert.assertThrows(IllegalArgumentException.class, () -> manager.rotatePhoto("../x", PHOTO_1, 90));
        Assert.assertThrows(IllegalArgumentException.class, () -> manager.rotatePhoto(DAY_A, null, 90));
        for (int degrees : new int[]{0, 45, -90, 360}) {
            Assert.assertThrows(IllegalArgumentException.class, () -> manager.rotatePhoto(DAY_A, PHOTO_1, degrees));
        }
        Assert.assertFalse(manager.isRunning());
    }
}
