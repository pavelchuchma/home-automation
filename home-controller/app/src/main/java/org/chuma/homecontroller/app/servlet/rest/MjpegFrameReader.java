package org.chuma.homecontroller.app.servlet.rest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cuts an MJPEG stream (multipart/x-mixed-replace) into frames. A frame is the headers of a part, its picture and the
 * boundary line after it, so a stream stays valid when whole frames are left out, and a page that draws a picture
 * when its boundary line arrives still gets the two together. The first frame holds the boundary line that opens
 * the stream. The length of a picture comes from its Content-Length header.
 */
final class MjpegFrameReader {
    /** The stream is not made of parts with a Content-Length; {@link #pending()} holds what was read of it. */
    static final class FormatException extends IOException {
        FormatException(String message) {
            super(message);
        }
    }

    static final int MAX_HEADERS = 4096;
    static final int MAX_BOUNDARY_LINE = 256;
    static final int MAX_PICTURE = 8 * 1024 * 1024;
    private static final byte[] HEADERS_END = "\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LINE_END = "\r\n".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern CONTENT_LENGTH =
            Pattern.compile("^content-length:[ \\t]*(\\d{1,9})[ \\t]*\\r?$", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);

    private final InputStream in;
    // the frame that is being read
    private byte[] buffer = new byte[64 * 1024];
    private int size;

    /**
     * @param in read byte by byte in places, so it should be buffered
     */
    MjpegFrameReader(InputStream in) {
        this.in = in;
    }

    /**
     * @return the next frame; null at the end of the stream, {@link #pending()} then holds a frame that was cut off
     * @throws FormatException the stream cannot be cut into frames
     */
    byte[] readFrame() throws IOException {
        size = 0;
        if (!readThrough(HEADERS_END, MAX_HEADERS, "part headers")) {
            return null;
        }
        Matcher length = CONTENT_LENGTH.matcher(new String(buffer, 0, size, StandardCharsets.ISO_8859_1));
        if (!length.find()) {
            throw new FormatException("a part without Content-Length");
        }
        int pictureLength = Integer.parseInt(length.group(1));
        if (pictureLength > MAX_PICTURE) {
            throw new FormatException("a part of " + pictureLength + " bytes");
        }
        if (!readBytes(pictureLength + LINE_END.length)) {
            return null;
        }
        if (!endsWith(LINE_END)) {
            throw new FormatException("no line end after a picture");
        }
        int lineStart = size;
        if (!readThrough(LINE_END, MAX_BOUNDARY_LINE, "boundary line")) {
            return null;
        }
        if (buffer[lineStart] != '-' || buffer[lineStart + 1] != '-') {
            throw new FormatException("no boundary line after a picture");
        }
        byte[] frame = Arrays.copyOf(buffer, size);
        size = 0;
        return frame;
    }

    /** What was read since the last whole frame. */
    byte[] pending() {
        return Arrays.copyOf(buffer, size);
    }

    /**
     * Reads up to and including the given bytes.
     *
     * @return false: the stream ended first
     */
    private boolean readThrough(byte[] end, int max, String what) throws IOException {
        int start = size;
        while (size - start < end.length || !endsWith(end)) {
            if (size - start >= max) {
                throw new FormatException("no end of the " + what + " in " + max + " bytes");
            }
            int value = in.read();
            if (value < 0) {
                return false;
            }
            ensureCapacity(size + 1);
            buffer[size++] = (byte) value;
        }
        return true;
    }

    /**
     * @return false: the stream ended first
     */
    private boolean readBytes(int count) throws IOException {
        ensureCapacity(size + count);
        int read = in.readNBytes(buffer, size, count);
        size += read;
        return read == count;
    }

    private boolean endsWith(byte[] end) {
        return size >= end.length && Arrays.equals(buffer, size - end.length, size, end, 0, end.length);
    }

    private void ensureCapacity(int capacity) {
        if (capacity > buffer.length) {
            buffer = Arrays.copyOf(buffer, Math.max(capacity, buffer.length * 2));
        }
    }
}
