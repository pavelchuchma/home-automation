package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jetty.server.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.app.servlet.Handler;

/**
 * Serves the photo frame files written by photoFrame.py: the manifest of the current daily set and the resized
 * photos. Reads files only; the JSON is sent as the script wrote it.
 */
public class PhotoFrameHandler implements Handler {
    static Logger log = LoggerFactory.getLogger(PhotoFrameHandler.class.getName());
    public static final String PATH = "/rest/photoframe";
    static final String CURRENT_SET_FILE = "current";
    private static final Pattern SET_FILE = Pattern.compile("sets/\\d{4}-\\d{2}-\\d{2}\\.json");
    private static final Pattern PHOTO = Pattern.compile(
            "/photo/(\\d{4}-\\d{2}-\\d{2}|f-[0-9a-f]{12})/([0-9a-f]{12})\\.jpg");
    static final String NO_CACHE = "no-cache";
    // a photo id never changes its content
    static final String CACHE_FOREVER = "public, max-age=31536000, immutable";

    private final Path dir;

    public PhotoFrameHandler(Path dir) {
        this.dir = dir;
    }

    @Override
    public String getPath() {
        return PATH;
    }

    @Override
    public void handle(String target, Request request, HttpServletResponse response) throws IOException {
        if (!"GET".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        Reply reply = route(dir, target.substring(PATH.length()));
        if (reply == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        try (InputStream in = Files.newInputStream(reply.file())) {
            response.setContentType(reply.contentType());
            response.setHeader("Cache-Control", reply.cacheControl());
            response.setContentLengthLong(Files.size(reply.file()));
            OutputStream out = response.getOutputStream();
            in.transferTo(out);
        } catch (NoSuchFileException e) {
            // the nightly run deleted the previous manifest in the meantime
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }

    /**
     * @param subPath the part of the target after {@link #PATH}
     * @return the file to send, or null when the request is unknown or the file does not exist
     */
    static Reply route(Path dir, String subPath) throws IOException {
        if ("/set".equals(subPath)) {
            Path current = dir.resolve(CURRENT_SET_FILE);
            if (!Files.isRegularFile(current)) {
                return null;
            }
            String setFile = Files.readString(current, StandardCharsets.UTF_8).trim();
            if (!SET_FILE.matcher(setFile).matches()) {
                log.warn("Photo frame: unexpected content of {}: '{}'", current, setFile);
                return null;
            }
            return existing(new Reply(dir.resolve(setFile), "application/json;charset=utf-8", NO_CACHE));
        }
        Matcher photo = PHOTO.matcher(subPath);
        if (photo.matches()) {
            Path file = dir.resolve("cache").resolve(photo.group(1)).resolve(photo.group(2) + ".jpg");
            return existing(new Reply(file, "image/jpeg", CACHE_FOREVER));
        }
        return null;
    }

    private static Reply existing(Reply reply) {
        return Files.isRegularFile(reply.file()) ? reply : null;
    }

    record Reply(Path file, String contentType, String cacheControl) {
    }
}
