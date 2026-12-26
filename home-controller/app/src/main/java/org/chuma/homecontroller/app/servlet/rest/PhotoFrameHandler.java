package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jetty.server.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.app.servlet.Handler;
import org.chuma.homecontroller.extensions.external.photoframe.PhotoFrameManager;
import org.chuma.homecontroller.extensions.external.photoframe.PhotoIndex;
import org.chuma.homecontroller.extensions.external.tablet.TabletScreenController;

/**
 * Serves the photo frame files written by photoFrame.py: the manifest of the current daily set, the resized photos
 * and the state of a day; passes the batch requests of the day view, the blocks and the rotations of a photo to
 * {@link PhotoFrameManager} and the signs of life of the tablet page to {@link TabletScreenController}. The JSON is
 * sent as the script wrote it. For a phone it makes the download link of a photo and serves the original, which
 * it finds in the index of the script.
 */
public class PhotoFrameHandler implements Handler {
    static Logger log = LoggerFactory.getLogger(PhotoFrameHandler.class.getName());
    public static final String PATH = "/rest/photoframe";
    static final String CURRENT_SET_FILE = "current";
    private static final Pattern SET_FILE = Pattern.compile("sets/\\d{4}-\\d{2}-\\d{2}\\.json");
    private static final Pattern PHOTO = Pattern.compile(
            "/photo/(\\d{4}-\\d{2}-\\d{2}|f-[0-9a-f]{12})/([0-9a-f]{12})\\.jpg");
    private static final Pattern ORIGINAL = Pattern.compile(
            "/original/(\\d{4}-\\d{2}-\\d{2}|f-[0-9a-f]{12})/([0-9a-f]{12})\\.jpg");
    static final String DAY = "/day";
    static final String PREPARE_DAY = "/day/prepare";
    static final String BLOCK = "/block";
    static final String ROTATE = "/rotate";
    static final String SHARE = "/share";
    static final String TOUCH = "/touch";
    static final String JSON = "application/json;charset=utf-8";
    static final String NO_CACHE = "no-cache";
    // a photo changes only by a rotation, and the page then asks for it with another orientation in the query
    static final String CACHE_FOREVER = "public, max-age=31536000, immutable";

    private final Path dir;
    private final PhotoFrameManager manager;
    private final TabletScreenController screenController;
    private final ExecutorService readAhead = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "PhotoFrameReadAhead");
        thread.setDaemon(true);
        return thread;
    });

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
        if (ROTATE.equals(subPath)) {
            handleRotate(request, response);
            return;
        }
        if (SHARE.equals(subPath)) {
            handleShare(request, response);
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
            sendJson(response, dayStatus(dir, dayKey, manager.isDayBusy(dayKey)));
            return;
        }
        Matcher original = ORIGINAL.matcher(subPath);
        if (original.matches()) {
            handleOriginal(request, response, original.group(1), original.group(2));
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

    /** POST turns the original of a photo and answers with a ticket; GET tells the state of the ticket. */
    private void handleRotate(Request request, HttpServletResponse response) throws IOException {
        boolean post = "POST".equals(request.getMethod());
        if (!post && !"GET".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String json;
        try {
            json = post ? startRotation(request) : rotationState(request.getParameter("ticket"));
        } catch (IllegalArgumentException e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            return;
        }
        if (json == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        sendJson(response, json);
    }

    private String startRotation(Request request) {
        String dayKey = request.getParameter("key");
        String photoId = request.getParameter("id");
        String degrees = request.getParameter("degrees");
        long ticket = manager.rotatePhoto(dayKey, photoId, Integer.parseInt(degrees));
        log.info("Photo frame: rotation of photo {} of day {} by {} degrees asked for from {}", photoId, dayKey,
                degrees, request.getRemoteAddr());
        return "{\"ticket\":" + ticket + "}";
    }

    private String rotationState(String ticket) {
        PhotoFrameManager.RotationState state = manager.rotationState(Long.parseLong(ticket));
        return (state == null) ? null : "{\"state\":\"" + state.name().toLowerCase(Locale.ROOT) + "\"}";
    }

    private static void sendJson(HttpServletResponse response, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        response.setContentType(JSON);
        response.setHeader("Cache-Control", NO_CACHE);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    /** The page asks for the download link of the original of a photo, which it shows as a QR code. */
    private void handleShare(Request request, HttpServletResponse response) throws IOException {
        if (!"POST".equals(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        String dayKey = request.getParameter("key");
        String photoId = request.getParameter("id");
        if (dayKey == null || !PhotoFrameManager.DAY_KEY.matcher(dayKey).matches()
                || photoId == null || !PhotoFrameManager.PHOTO_ID.matcher(photoId).matches()) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid day key or photo id");
            return;
        }
        Path file = PhotoIndex.find(dir.resolve(PhotoIndex.FILE), dayKey, photoId);
        if (file == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        readAhead(file);
        log.info("Photo frame: download link of photo {} of day {} made for {}", photoId, dayKey,
                request.getRemoteAddr());
        String url = downloadUrl(linkHost(request.getLocalAddr()), request.getLocalPort(), dayKey, photoId);
        sendJson(response, "{\"url\":\"" + url + "\"}");
    }

    /** Reads the original through: its disk spins up and the file is in memory before the phone asks for it. */
    private void readAhead(Path file) {
        readAhead.execute(() -> {
            try (InputStream in = Files.newInputStream(file)) {
                in.transferTo(OutputStream.nullOutputStream());
            } catch (IOException e) {
                log.debug("Photo frame: reading {} ahead failed: {}", file, e.toString());
            }
        });
    }

    /**
     * The host of the download link: the address the request came to, which is numeric and on the network of the
     * page. For a request over IPv6 it is the IPv4 address of the same network interface, as a phone cannot open
     * a link-local IPv6 address.
     *
     * @param localAddress as the server gives it, IPv6 in brackets and with its scope
     */
    static String linkHost(String localAddress) {
        if (!localAddress.contains(":")) {
            return localAddress;
        }
        String address = localAddress.replaceAll("^\\[|]$", "");
        try {
            NetworkInterface networkInterface = NetworkInterface.getByInetAddress(InetAddress.getByName(address));
            if (networkInterface != null) {
                for (InetAddress candidate : Collections.list(networkInterface.getInetAddresses())) {
                    if (candidate instanceof Inet4Address) {
                        return candidate.getHostAddress();
                    }
                }
            }
        } catch (IOException e) {
            log.debug("Photo frame: no network interface found for {}: {}", localAddress, e.toString());
        }
        return '[' + address.replaceAll("%.*", "") + ']';
    }

    static String downloadUrl(String host, int localPort, String dayKey, String photoId) {
        return "http://" + host + (localPort == 80 ? "" : ":" + localPort) + PATH + "/original/" + dayKey + '/'
                + photoId + ".jpg";
    }

    /** The original of a photo, for a phone that scanned the QR code. */
    private void handleOriginal(Request request, HttpServletResponse response, String dayKey, String photoId)
            throws IOException {
        Path file = PhotoIndex.find(dir.resolve(PhotoIndex.FILE), dayKey, photoId);
        if (file == null || !Files.isRegularFile(file)) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        long start = System.nanoTime();
        long size;
        try (InputStream in = Files.newInputStream(file)) {
            size = Files.size(file);
            response.setContentType("image/jpeg");
            response.setHeader("Cache-Control", NO_CACHE);
            response.setHeader("Content-Disposition",
                    contentDisposition(file.getFileName().toString(), showsInline(request.getHeader("User-Agent"))));
            response.setContentLengthLong(size);
            try {
                in.transferTo(response.getOutputStream());
            } catch (IOException e) {
                log.warn("Photo frame: original of photo {} of day {} not sent whole to {}: {}", photoId, dayKey,
                        request.getRemoteAddr(), e.toString());
                return;
            }
        } catch (NoSuchFileException e) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        log.info("Photo frame: original of photo {} of day {} ({} MB) sent to {} in {} s", photoId, dayKey,
                String.format(Locale.ROOT, "%.1f", size / 1e6), request.getRemoteAddr(),
                (System.nanoTime() - start) / 1_000_000_000);
    }

    /** An iPhone saves a photo it shows to its gallery, but a download goes to its files. */
    static boolean showsInline(String userAgent) {
        return userAgent != null
                && (userAgent.contains("iPhone") || userAgent.contains("iPad") || userAgent.contains("iPod"));
    }

    /** The header that names the file: as it is where it is ASCII, and in the UTF-8 form of RFC 5987. */
    static String contentDisposition(String fileName, boolean inline) {
        StringBuilder ascii = new StringBuilder();
        for (char c : fileName.toCharArray()) {
            ascii.append(c >= 0x20 && c < 0x7f && c != '"' && c != '\\' ? c : '_');
        }
        StringBuilder encoded = new StringBuilder();
        for (byte b : fileName.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if (c < 0x80 && (Character.isLetterOrDigit(c) || "-._~".indexOf(c) >= 0)) {
                encoded.append((char) c);
            } else {
                encoded.append(String.format(Locale.ROOT, "%%%02X", c));
            }
        }
        return (inline ? "inline" : "attachment") + "; filename=\"" + ascii + "\"; filename*=UTF-8''" + encoded;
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
