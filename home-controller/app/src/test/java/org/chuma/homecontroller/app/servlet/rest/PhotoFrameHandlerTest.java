package org.chuma.homecontroller.app.servlet.rest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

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
}
