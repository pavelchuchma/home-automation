package org.chuma.homecontroller.app.servlet.rest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import org.chuma.homecontroller.extensions.external.photoframe.PhotoFrameConfig;
import org.chuma.homecontroller.extensions.external.photoframe.PhotoFrameManager;

public class PhotoFrameHandlerTest {
    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();
    private Path dir;

    @Before
    public void setUp() throws IOException {
        dir = tempDir.getRoot().toPath();
        Files.createDirectories(dir.resolve("sets"));
        Files.writeString(dir.resolve("sets/2026-11-24.json"), "{\"id\": \"x\"}");
        Files.createDirectories(dir.resolve("cache/2026-03-24"));
        Files.write(dir.resolve("cache/2026-03-24/0123456789ab.jpg"), new byte[]{1, 2, 3});
        Files.createDirectories(dir.resolve("cache/f-abcdef012345"));
        Files.write(dir.resolve("cache/f-abcdef012345/ba9876543210.jpg"), new byte[]{4});
    }

    private void setCurrent(String content) throws IOException {
        Files.writeString(dir.resolve(PhotoFrameHandler.CURRENT_SET_FILE), content);
    }

    @Test
    public void currentSet() throws IOException {
        setCurrent("sets/2026-11-24.json\n");
        PhotoFrameHandler.Reply reply = PhotoFrameHandler.route(dir, "/set");
        Assert.assertNotNull(reply);
        Assert.assertEquals(dir.resolve("sets/2026-11-24.json"), reply.file());
        Assert.assertEquals("application/json;charset=utf-8", reply.contentType());
        Assert.assertEquals(PhotoFrameHandler.NO_CACHE, reply.cacheControl());
    }

    @Test
    public void noSetYet() throws IOException {
        Assert.assertNull(PhotoFrameHandler.route(dir, "/set"));
    }

    @Test
    public void currentPointsToAMissingManifest() throws IOException {
        setCurrent("sets/2026-11-25.json\n");
        Assert.assertNull(PhotoFrameHandler.route(dir, "/set"));
    }

    @Test
    public void currentWithAnUnexpectedPathIsRefused() throws IOException {
        setCurrent("../app.properties\n");
        Assert.assertNull(PhotoFrameHandler.route(dir, "/set"));
        setCurrent("sets/../../x.json\n");
        Assert.assertNull(PhotoFrameHandler.route(dir, "/set"));
    }

    @Test
    public void photoOfADatedDay() throws IOException {
        PhotoFrameHandler.Reply reply = PhotoFrameHandler.route(dir, "/photo/2026-03-24/0123456789ab.jpg");
        Assert.assertNotNull(reply);
        Assert.assertEquals(dir.resolve("cache/2026-03-24/0123456789ab.jpg"), reply.file());
        Assert.assertEquals("image/jpeg", reply.contentType());
        Assert.assertEquals(PhotoFrameHandler.CACHE_FOREVER, reply.cacheControl());
    }

    @Test
    public void photoOfAnUndatedFolder() throws IOException {
        PhotoFrameHandler.Reply reply = PhotoFrameHandler.route(dir, "/photo/f-abcdef012345/ba9876543210.jpg");
        Assert.assertNotNull(reply);
        Assert.assertEquals(dir.resolve("cache/f-abcdef012345/ba9876543210.jpg"), reply.file());
    }

    @Test
    public void missingPhoto() throws IOException {
        Assert.assertNull(PhotoFrameHandler.route(dir, "/photo/2026-03-24/ffffffffffff.jpg"));
    }

    @Test
    public void malformedRequestsAreRefused() throws IOException {
        for (String subPath : new String[]{"", "/", "/sets", "/photo/2026-03-24/0123456789AB.jpg",
                "/photo/../2026-03-24/0123456789ab.jpg", "/photo/2026-03-24/../0123456789ab.jpg",
                "/photo/2026-03-24/0123456789ab.jpg/x", "/photo/x/0123456789ab.jpg", "/photo/2026-03-24/ready.jsonl",
                "/photo/f-abcdef01234/ba9876543210.jpg"}) {
            Assert.assertNull(subPath, PhotoFrameHandler.route(dir, subPath));
        }
    }

    @Test
    public void signOfLifeReason() {
        Assert.assertTrue(PhotoFrameHandler.isTouch("touch"));
        Assert.assertTrue("a page still cached sends no reason", PhotoFrameHandler.isTouch(null));
        Assert.assertFalse(PhotoFrameHandler.isTouch("load"));
        Assert.assertFalse(PhotoFrameHandler.isTouch("visible"));
        Assert.assertThrows(IllegalArgumentException.class, () -> PhotoFrameHandler.isTouch("other"));
    }

    @Test
    public void dayNotPreparedYet() throws IOException {
        Assert.assertEquals("{\"key\":\"2026-03-25\",\"running\":true,\"day\":null,\"ready\":[]}",
                PhotoFrameHandler.dayStatus(dir, "2026-03-25", true));
    }

    @Test
    public void dayWithReadyPhotos() throws IOException {
        Path dayDir = dir.resolve("cache/2026-03-24");
        Files.writeString(dayDir.resolve("day.json"), "{\n \"key\": \"2026-03-24\",\n \"photos\": []\n}\n");
        Files.writeString(dayDir.resolve("ready.jsonl"), """
                {"id": "0123456789ab", "w": 1600, "h": 1200, "taken": null, "location": "Brno, Czechia"}
                broken
                {"id": "ba9876543210", "failed": true}
                {"id": "111111111111", "w""");
        Assert.assertEquals("{\"key\":\"2026-03-24\",\"running\":false,"
                        + "\"day\":{\n \"key\": \"2026-03-24\",\n \"photos\": []\n},\"ready\":["
                        + "{\"id\": \"0123456789ab\", \"w\": 1600, \"h\": 1200, \"taken\": null, \"location\": \"Brno, Czechia\"},"
                        + "{\"id\": \"ba9876543210\", \"failed\": true}]}",
                PhotoFrameHandler.dayStatus(dir, "2026-03-24", false));
    }

    @Test
    public void prepareDayStartsABatch() throws InterruptedException {
        List<List<String>> started = new CopyOnWriteArrayList<>();
        PhotoFrameConfig config = new PhotoFrameConfig(Path.of("photoFrame.py"), Path.of("folders.txt"), dir,
                LocalTime.of(4, 0), 360, 3, LocalTime.of(4, 0), 1920, 1200, 20480, 10);
        PhotoFrameManager manager = new PhotoFrameManager(config, command -> {
            started.add(command);
            throw new IOException("not started in the test");
        }, true);
        PhotoFrameHandler.prepareDay(manager, "2026-03-24", "0123456789ab", "forward");
        for (int i = 0; i < 500 && manager.isRunning(); i++) {
            Thread.sleep(10);
        }
        Assert.assertEquals(1, started.size());
        List<String> command = started.get(0);
        Assert.assertEquals(List.of("prepare-day", "--day-key", "2026-03-24", "--from", "0123456789ab", "--before", "0",
                "--after", "10"), command.subList(command.indexOf("prepare-day"), command.size()));

        for (String[] request : new String[][]{{"2026-03-24", "0123456789ab", null},
                {"2026-03-24", "0123456789ab", "sideways"}, {"../x", "0123456789ab", "both"},
                {"2026-03-24", null, "both"}}) {
            Assert.assertThrows(IllegalArgumentException.class,
                    () -> PhotoFrameHandler.prepareDay(manager, request[0], request[1], request[2]));
        }
        Assert.assertEquals(1, started.size());
    }
}

