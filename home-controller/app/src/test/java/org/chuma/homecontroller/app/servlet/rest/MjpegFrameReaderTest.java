package org.chuma.homecontroller.app.servlet.rest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

public class MjpegFrameReaderTest {
    private static final String BOUNDARY_LINE = "--boundary\r\n";

    private static String part(String picture) {
        return "Content-Type: image/jpeg\r\nContent-Length: " + picture.length() + "\r\nX-Timestamp: 1.5\r\n\r\n"
                + picture + "\r\n" + BOUNDARY_LINE;
    }

    private static MjpegFrameReader reader(String stream) {
        return new MjpegFrameReader(new ByteArrayInputStream(stream.getBytes(StandardCharsets.ISO_8859_1)));
    }

    private static List<String> frames(MjpegFrameReader reader) throws IOException {
        List<String> frames = new ArrayList<>();
        byte[] frame;
        while ((frame = reader.readFrame()) != null) {
            frames.add(new String(frame, StandardCharsets.ISO_8859_1));
        }
        return frames;
    }

    @Test
    public void streamIsCutAfterTheBoundaryLines() throws IOException {
        MjpegFrameReader reader = reader(BOUNDARY_LINE + part("first") + part("second") + part(""));
        Assert.assertEquals(List.of(BOUNDARY_LINE + part("first"), part("second"), part("")), frames(reader));
        Assert.assertEquals(0, reader.pending().length);
    }

    /** The length of a picture is its Content-Length, whatever bytes it holds. */
    @Test
    public void pictureMayHoldABoundaryLine() throws IOException {
        String picture = "\r\n" + BOUNDARY_LINE + "Content-Length: 1\r\n\r\n";
        Assert.assertEquals(List.of(part(picture), part("next")), frames(reader(part(picture) + part("next"))));
    }

    @Test
    public void lengthHeaderInAnyCase() throws IOException {
        String frame = "content-length:3\r\n\r\nabc\r\n" + BOUNDARY_LINE;
        Assert.assertEquals(List.of(frame), frames(reader(frame)));
    }

    @Test
    public void bigPictureIsReadWhole() throws IOException {
        String picture = "x".repeat(300_000);
        Assert.assertEquals(List.of(part(picture)), frames(reader(part(picture))));
    }

    @Test
    public void frameCutOffByTheEndStaysPending() throws IOException {
        for (String rest : List.of("Content-Le", "Content-Length: 4\r\n\r\nJP", "Content-Length: 4\r\n\r\nJPEG\r\n",
                "Content-Length: 4\r\n\r\nJPEG\r\n--bound")) {
            MjpegFrameReader reader = reader(part("whole") + rest);
            Assert.assertEquals(List.of(part("whole")), frames(reader));
            Assert.assertEquals(rest, new String(reader.pending(), StandardCharsets.ISO_8859_1));
        }
    }

    @Test
    public void streamOfAnotherShapeIsRefused() throws IOException {
        assertRefused("Content-Type: image/jpeg\r\n\r\nJPEG", "a part without Content-Length",
                "Content-Type: image/jpeg\r\n\r\n");
        assertRefused("Content-Length: 4\r\n\r\nJPEGxx" + BOUNDARY_LINE, "no line end after a picture",
                "Content-Length: 4\r\n\r\nJPEGxx");
        assertRefused("Content-Length: 4\r\n\r\nJPEG\r\nContent-Type: x\r\n", "no boundary line after a picture",
                "Content-Length: 4\r\n\r\nJPEG\r\nContent-Type: x\r\n");
        assertRefused("Content-Length: 99999999\r\n\r\nJPEG", "a part of 99999999 bytes", "Content-Length: 99999999\r\n\r\n");
        String noHeaders = "x".repeat(MjpegFrameReader.MAX_HEADERS + 10);
        assertRefused(noHeaders, "no end of the part headers in 4096 bytes", noHeaders.substring(0, MjpegFrameReader.MAX_HEADERS));
    }

    /** Whatever happens, the frames and what stays pending are the stream as it came. */
    @Test
    public void nothingIsLostOfAStreamThatIsRefused() throws IOException {
        String stream = BOUNDARY_LINE + part("one") + part("two") + "Content-Type: image/jpeg\r\n\r\nrest of the stream";
        ByteArrayInputStream in = new ByteArrayInputStream(stream.getBytes(StandardCharsets.ISO_8859_1));
        MjpegFrameReader reader = new MjpegFrameReader(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(reader.readFrame());
        out.write(reader.readFrame());
        Assert.assertThrows(MjpegFrameReader.FormatException.class, reader::readFrame);
        out.write(reader.pending());
        out.write(in.readAllBytes());
        Assert.assertEquals(stream, out.toString(StandardCharsets.ISO_8859_1));
    }

    private static void assertRefused(String stream, String message, String pending) {
        MjpegFrameReader reader = reader(stream);
        MjpegFrameReader.FormatException e = Assert.assertThrows(MjpegFrameReader.FormatException.class, reader::readFrame);
        Assert.assertEquals(message, e.getMessage());
        Assert.assertEquals(pending, new String(reader.pending(), StandardCharsets.ISO_8859_1));
    }
}
