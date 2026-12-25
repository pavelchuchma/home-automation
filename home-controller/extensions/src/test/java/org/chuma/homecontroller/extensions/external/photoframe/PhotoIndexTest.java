package org.chuma.homecontroller.extensions.external.photoframe;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PhotoIndexTest {
    // the same paths and ids as PhotoIdTest in test_photo_frame.py: both sides must hash alike
    private static final String PHOTO = "/mnt/photos/Rodinka/2026Q1/2026-03-24 10.15.00.jpg";
    private static final String PHOTO_ID = "7963f4955fd1";
    private static final String EVENING = "/mnt/photos/Rodinka/2026Q1/2026-03-24 18.40.12.jpg";
    private static final String EVENING_ID = "07c9b83a8906";
    private static final byte[] LATIN2_PHOTO = "/mnt/photos/Dovolená 2004/DSC08571.JPG"
            .getBytes(StandardCharsets.ISO_8859_1);
    private static final String LATIN2_ID = "379a11ba194e";
    private static final String LATIN2_DAY = "f-0123456789ab";

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();
    private Path index;

    @Before
    public void setUp() throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write("2026-03-23\t2026-03-23T09:00:00\t/mnt/photos/Rodinka/2026Q1/2026-03-23 09.00.00.jpg\n"
                .getBytes(StandardCharsets.UTF_8));
        content.write(("2026-03-24\t2026-03-24T10:15:00\t" + PHOTO + "\n").getBytes(StandardCharsets.UTF_8));
        content.write(("2026-03-24\t2026-03-24T18:40:12\t" + EVENING + "\n").getBytes(StandardCharsets.UTF_8));
        content.write((LATIN2_DAY + "\t\t").getBytes(StandardCharsets.UTF_8));
        content.write(LATIN2_PHOTO);
        content.write('\n');
        index = tempDir.getRoot().toPath().resolve(PhotoIndex.FILE);
        Files.write(index, content.toByteArray());
    }

    @Test
    public void idAsInTheScript() {
        Assert.assertEquals(PHOTO_ID, PhotoIndex.photoId(PHOTO.getBytes(StandardCharsets.UTF_8)));
        Assert.assertEquals(LATIN2_ID, PhotoIndex.photoId(LATIN2_PHOTO));
    }

    @Test
    public void photoOfADay() throws IOException {
        Assert.assertEquals(Path.of(PHOTO), PhotoIndex.find(index, "2026-03-24", PHOTO_ID));
        Assert.assertEquals(Path.of(EVENING), PhotoIndex.find(index, "2026-03-24", EVENING_ID));
    }

    @Test
    public void photoOfAnotherDayIsNotFound() throws IOException {
        Assert.assertNull(PhotoIndex.find(index, "2026-03-23", PHOTO_ID));
        Assert.assertNull(PhotoIndex.find(index, "2026-03-25", PHOTO_ID));
        Assert.assertNull(PhotoIndex.find(index, "2026-03-24", "0123456789ab"));
    }

    @Test
    public void pathThatIsNotUtf8IsFoundByItsBytes() throws IOException {
        Assert.assertNotNull(PhotoIndex.find(index, LATIN2_DAY, LATIN2_ID));
    }

    @Test
    public void noIndexYet() throws IOException {
        Assert.assertNull(PhotoIndex.find(index.resolveSibling("missing"), "2026-03-24", PHOTO_ID));
    }
}
