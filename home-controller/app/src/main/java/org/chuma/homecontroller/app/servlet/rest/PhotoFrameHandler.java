package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jetty.server.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.app.servlet.Handler;
import org.chuma.homecontroller.extensions.external.photoframe.PhotoFrameManager;
import org.chuma.homecontroller.extensions.external.tablet.TabletScreenController;

/**
 * Serves the photo frame files written by photoFrame.py: the manifest of the current daily set, the resized photos
 * and the state of a day; passes the batch requests of the day view and the blocks of a photo to
 * {@link PhotoFrameManager} and the signs of life of the tablet page to {@link TabletScreenController}. The JSON is
 * sent as the script wrote it.
 */
public class PhotoFrameHandler implements Handler {
    static Logger log = LoggerFactory.getLogger(PhotoFrameHandler.class.getName());
    public static final String PATH = "/rest/photoframe";
    static final String CURRENT_SET_FILE = "current";
    private static final Pattern SET_FILE = Pattern.compile("sets/\\d{4}-\\d{2}-\\d{2}\\.json");
    private static final Pattern PHOTO = Pattern.compile(
            "/photo/(\\d{4}-\\d{2}-\\d{2}|f-[0-9a-f]{12})/([0-9a-f]{12})\\.jpg");
    static final String DAY = "/day";
    static final String PREPARE_DAY = "/day/prepare";
    static final String BLOCK = "/block";
    static final String TOUCH = "/touch";
    static final String JSON = "application/json;charset=utf-8";
    static final String NO_CACHE = "no-cache";
    // a photo id never changes its content
    static final String CACHE_FOREVER = "public, max-age=31536000, immutable";

    private final Path dir;
    private final PhotoFrameManager manager;
    private final TabletScreenController screenController;

    /**
     * @param screenController null when the tablet screen is not controlled
     */
    public PhotoFrameHandler(Path dir, PhotoFrameManager manager, TabletScreenController screenController) {
        this.dir = dir;
        this.manager = manager;
        this.screenController = screenController;
    }

    @Override
    public String getPath() {
        return PATH;
    }

    @Override
    public void handle(String target, Request request, HttpServletResponse response) throws IOException {
        String subPath = target.substring(PATH.length());
        if (PREPARE_DAY.equals(subPath)) {
            handlePrepareDay(request, response);
            return;
        }
        if (BLOCK.equals(subPath)) {
            handleBlock(request, response);
            return;
        }
        if (TOUCH.equals(subPath)) {
            handleTouch(request, response);
            return;
        }
        if (!"GET".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (DAY.equals(subPath)) {
            String dayKey = request.getParameter("key");
            if (dayKey == null || !PhotoFrameManager.DAY_KEY.matcher(dayKey).matches()) {
                response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid day key");
                return;
            }
            byte[] body = dayStatus(dir, dayKey, manager.isDayBusy(dayKey)).getBytes(StandardCharsets.UTF_8);
            response.setContentType(JSON);
            response.setHeader("Cache-Control", NO_CACHE);
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
            return;
        }
        Reply reply = route(dir, subPath);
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

    private void handlePrepareDay(Request request, HttpServletResponse response) throws IOException {
        if (!"POST".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        try {
            prepareDay(manager, request.getParameter("key"), request.getParameter("from"), request.getParameter("dir"));
        } catch (IllegalArgumentException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            return;
        }
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    /** The page blocks a photo for good; it names the photo by its day and id, never by a path. */
    private void handleBlock(Request request, HttpServletResponse response) throws IOException {
        if (!"POST".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String dayKey = request.getParameter("key");
        String photoId = request.getParameter("id");
        try {
            manager.blockPhoto(dayKey, photoId);
        } catch (IllegalArgumentException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            return;
        }
        log.info("Photo frame: photo {} of day {} blocked from {}", photoId, dayKey, request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    /** The tablet page loaded, became visible or was touched. */
    private void handleTouch(Request request, HttpServletResponse response) throws IOException {
        if (!"POST".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        boolean touch;
        try {
            touch = isTouch(request.getParameter("reason"));
        } catch (IllegalArgumentException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            return;
        }
        if (screenController != null) {
            screenController.onPageSignal(request.getRemoteAddr(), touch);
        }
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    /**
     * @param reason of the sign of life: load, visible or touch; null (a page still cached) counts as a touch
     */
    static boolean isTouch(String reason) {
        if (reason == null || "touch".equals(reason)) {
            return true;
        }
        if ("load".equals(reason) || "visible".equals(reason)) {
            return false;
        }
        throw new IllegalArgumentException("Invalid reason");
    }

    static void prepareDay(PhotoFrameManager manager, String dayKey, String fromId, String direction) {
        if (direction == null) {
            throw new IllegalArgumentException("Missing dir");
        }
        manager.prepareDay(dayKey, fromId, PhotoFrameManager.Direction.valueOf(direction.toUpperCase(Locale.ROOT)));
    }

    /**
     * The state of a day for the day view: {"key", "running", "day": day.json or null, "ready": [lines of
     * ready.jsonl]}. A line that is not complete yet (the script is appending it) is left out.
     */
    static String dayStatus(Path dir, String dayKey, boolean running) throws IOException {
        Path dayDir = dir.resolve("cache").resolve(dayKey);
        String day = readOrNull(dayDir.resolve("day.json"));
        StringBuilder json = new StringBuilder()
                .append("{\"key\":\"").append(dayKey)
                .append("\",\"running\":").append(running)
                .append(",\"day\":").append((day != null && day.trim().startsWith("{")) ? day.trim() : "null")
                .append(",\"ready\":[");
        String ready = readOrNull(dayDir.resolve("ready.jsonl"));
        if (ready != null) {
            String[] lines = ready.split("\n", -1);
            String separator = "";
            // the last element follows the last newline: empty, or a line still being written
            for (int i = 0; i < lines.length - 1; i++) {
                String line = lines[i].trim();
                if (line.startsWith("{") && line.endsWith("}")) {
                    json.append(separator).append(line);
                    separator = ",";
                }
            }
        }
        return json.append("]}").toString();
    }

    private static String readOrNull(Path file) throws IOException {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return null;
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
            return existing(new Reply(dir.resolve(setFile), JSON, NO_CACHE));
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
