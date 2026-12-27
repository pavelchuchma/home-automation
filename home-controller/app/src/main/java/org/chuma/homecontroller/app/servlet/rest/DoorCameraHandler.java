package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletResponse;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.StandardSocketOptions;
import java.net.URI;
import java.net.URL;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jetty.server.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.app.servlet.Handler;
import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.controller.action.Action;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController;

/**
 * The door camera for the pages: the buttons Home and door opener of the view on the tablet page, the state of that
 * view (the tablet page gets it over the web socket too), and the camera stream, passed through for every page.
 * A page on a link slower than the stream gets fewer frames, not old ones.
 */
public class DoorCameraHandler implements Handler {
    public static final String PATH = "/rest/doorcamera";
    static final String HOME = "/home";
    static final String OPEN = "/open";
    static final String STREAM = "/stream";
    /** The stream as the pages reach it; they put the address of this server in front. */
    public static final String STREAM_PATH = PATH + STREAM;
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final int BUFFER_SIZE = 32 * 1024;
    // what waits in the send buffer of a slow page is old when it arrives, so the buffer holds a part of a frame only
    static final int SEND_BUFFER_SIZE = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(DoorCameraHandler.class);

    private final DoorCameraController controller;
    private final Action doorOpener;
    private final URL cameraStreamUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    // the last connection got no picture; a page asks again every few seconds, so only the change is logged
    private final AtomicBoolean cameraDown = new AtomicBoolean();
    private final AtomicBoolean noFramesWarned = new AtomicBoolean();
    private final ExecutorService cameraReaders = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "DoorCameraStream");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * @param doorOpener the action that opens the door
     * @param cameraStreamUrl address of the camera stream, as this server reaches it
     */
    public DoorCameraHandler(DoorCameraController controller, Action doorOpener, String cameraStreamUrl) {
        this(controller, doorOpener, cameraStreamUrl, CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    /**
     * @param readTimeout a camera that sends nothing for this long ends the stream
     */
    DoorCameraHandler(DoorCameraController controller, Action doorOpener, String cameraStreamUrl,
                      Duration connectTimeout, Duration readTimeout) {
        this.controller = controller;
        this.doorOpener = doorOpener;
        try {
            this.cameraStreamUrl = URI.create(cameraStreamUrl).toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("Invalid camera stream address " + cameraStreamUrl, e);
        }
        this.connectTimeoutMs = (int) connectTimeout.toMillis();
        this.readTimeoutMs = (int) readTimeout.toMillis();
    }

    @Override
    public String getPath() {
        return PATH;
    }

    @Override
    public void handle(String target, Request request, HttpServletResponse response) throws IOException {
        String subPath = target.substring(PATH.length());
        if (STREAM.equals(subPath)) {
            if ("GET".equals(request.getMethod())) {
                sendStream(request, response);
            } else {
                response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            }
            return;
        }
        int status = perform(request.getMethod(), subPath);
        if (status == HttpServletResponse.SC_OK) {
            byte[] body = stateJson(controller.getState()).getBytes(StandardCharsets.UTF_8);
            response.setContentType(PhotoFrameHandler.JSON);
            // read also by a console that is served from another address
            response.setHeader("Access-Control-Allow-Origin", "*");
            response.setHeader("Cache-Control", PhotoFrameHandler.NO_CACHE);
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        } else if (status == HttpServletResponse.SC_NO_CONTENT) {
            response.setStatus(status);
        } else {
            response.sendError(status);
        }
    }

    /**
     * @param subPath the part of the target after {@link #PATH}
     * @return the HTTP status; 200 = the state is to be sent
     */
    int perform(String method, String subPath) {
        if (subPath.isEmpty()) {
            return "GET".equals(method) ? HttpServletResponse.SC_OK : HttpServletResponse.SC_METHOD_NOT_ALLOWED;
        }
        if (!HOME.equals(subPath) && !OPEN.equals(subPath)) {
            return HttpServletResponse.SC_NOT_FOUND;
        }
        if (!"POST".equals(method)) {
            return HttpServletResponse.SC_METHOD_NOT_ALLOWED;
        }
        if (HOME.equals(subPath)) {
            controller.home();
        } else {
            doorOpener.perform(-1);
            controller.doorOpened();
        }
        return HttpServletResponse.SC_NO_CONTENT;
    }

    /**
     * Passes the camera stream on until the page or the camera ends it. Nothing is thrown: a page drops its
     * connection every few seconds, which is no error.
     */
    private void sendStream(Request request, HttpServletResponse response) {
        try {
            HttpURLConnection camera = null;
            InputStream in;
            String contentType;
            try {
                camera = (HttpURLConnection) cameraStreamUrl.openConnection(Proxy.NO_PROXY);
                camera.setConnectTimeout(connectTimeoutMs);
                camera.setReadTimeout(readTimeoutMs);
                camera.setInstanceFollowRedirects(false);
                int status = camera.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP status " + status);
                }
                in = camera.getInputStream();
                contentType = camera.getContentType();
            } catch (IOException e) {
                if (camera != null) {
                    camera.disconnect();
                }
                logCameraFailure("no answer of the camera", e);
                response.sendError(HttpServletResponse.SC_BAD_GATEWAY);
                return;
            }
            response.setContentType(contentType);
            response.setHeader("Cache-Control", PhotoFrameHandler.NO_CACHE);
            limitSendBuffer(request);
            passOn(in, camera::disconnect, response.getOutputStream());
        } catch (IOException e) {
            log.debug("Door camera stream: the page is gone: {}", e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Passes the stream on until the camera or the page ends it. The camera is read on a thread of its own, which
     * closes the camera when it is done.
     *
     * @throws IOException the page is gone
     */
    void passOn(InputStream cameraIn, Runnable closeCamera, OutputStream out) throws IOException, InterruptedException {
        FrameSlot slot = new FrameSlot();
        cameraReaders.execute(() -> readCamera(cameraIn, closeCamera, slot));
        try {
            byte[] piece;
            while ((piece = slot.take()) != null) {
                // sent at once, so no frame waits in a buffer of this server
                out.write(piece);
                out.flush();
            }
        } finally {
            slot.close();
        }
    }

    /**
     * Reads the camera as fast as it sends, frame by frame, and leaves each frame for the page. A frame the page
     * did not take before the next one came is left out. A stream that cannot be cut into frames is passed on whole.
     */
    private void readCamera(InputStream cameraIn, Runnable closeCamera, FrameSlot slot) {
        InputStream in = new BufferedInputStream(cameraIn, BUFFER_SIZE);
        MjpegFrameReader frames = new MjpegFrameReader(in);
        try {
            try {
                // the first frame opens the stream, so the page must get it
                boolean first = true;
                byte[] frame;
                while ((frame = frames.readFrame()) != null) {
                    cameraSends();
                    if (!slot.offer(frame, !first)) {
                        return;
                    }
                    first = false;
                }
                slot.offer(frames.pending(), false);
                log.debug("Door camera stream: ended by the camera");
            } catch (MjpegFrameReader.FormatException e) {
                if (noFramesWarned.compareAndSet(false, true)) {
                    log.warn("Door camera stream: not cut into frames, a slow page will see it late: {}", e.getMessage());
                }
                copyWhole(frames.pending(), in, slot);
            }
        } catch (IOException e) {
            if (!slot.isClosed()) {
                logCameraFailure("the camera stopped", e);
                offerQuietly(slot, frames.pending());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            slot.close();
            closeCamera.run();
        }
    }

    /** Every byte goes to the page, and the camera is read only as fast as the page takes it. */
    private void copyWhole(byte[] readSoFar, InputStream in, FrameSlot slot) throws IOException, InterruptedException {
        if (!slot.offer(readSoFar, false)) {
            return;
        }
        byte[] buffer = new byte[BUFFER_SIZE];
        int length;
        while ((length = in.read(buffer)) >= 0) {
            cameraSends();
            if (!slot.offer(Arrays.copyOf(buffer, length), false)) {
                return;
            }
        }
        log.debug("Door camera stream: ended by the camera");
    }

    private static void offerQuietly(FrameSlot slot, byte[] piece) {
        try {
            slot.offer(piece, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void cameraSends() {
        if (cameraDown.compareAndSet(true, false)) {
            log.info("Door camera stream: the camera sends again");
        }
    }

    private static void limitSendBuffer(Request request) {
        if (request.getHttpChannel().getEndPoint().getTransport() instanceof SocketChannel channel) {
            try {
                channel.setOption(StandardSocketOptions.SO_SNDBUF, SEND_BUFFER_SIZE);
            } catch (IOException e) {
                log.debug("Door camera stream: the send buffer stays as it is: {}", e.toString());
            }
        }
    }

    /**
     * One place for what the camera reader has for the page. A frame that still waits there is replaced by the next
     * one; a piece that must reach the page is waited for.
     */
    private static final class FrameSlot {
        private byte[] piece;
        private boolean replaceable;
        private boolean closed;

        /**
         * @param mayBeLeftOut the piece is a whole frame, so the stream holds without it
         * @return false: closed, the piece was not taken
         */
        synchronized boolean offer(byte[] newPiece, boolean mayBeLeftOut) throws InterruptedException {
            if (newPiece.length == 0) {
                return !closed;
            }
            while (piece != null && !replaceable && !closed) {
                wait();
            }
            if (closed) {
                return false;
            }
            piece = newPiece;
            replaceable = mayBeLeftOut;
            notifyAll();
            return true;
        }

        /**
         * @return null: closed and nothing is left
         */
        synchronized byte[] take() throws InterruptedException {
            while (piece == null && !closed) {
                wait();
            }
            byte[] taken = piece;
            piece = null;
            notifyAll();
            return taken;
        }

        synchronized void close() {
            closed = true;
            notifyAll();
        }

        synchronized boolean isClosed() {
            return closed;
        }
    }

    /** A WARN for the first failure after a connection that got a picture, DEBUG for those that follow. */
    private void logCameraFailure(String what, IOException e) {
        if (cameraDown.compareAndSet(false, true)) {
            log.warn("Door camera stream: {}: {}", what, e.toString());
        } else {
            log.debug("Door camera stream: still failing, {}: {}", what, e.toString());
        }
    }

    /**
     * The message for the pages: {"show", "reason": "ring" | "movement" | "door_opener" | null, "streamUrl"}.
     * The stream path goes with a hidden view too, for the view on demand.
     */
    public static String stateJson(DoorCameraController.State state) {
        JsonWriter json = new JsonWriter(false);
        json.startObject();
        json.addAttribute("show", state.show());
        json.addAttribute("reason", (state.reason() != null) ? state.reason().name().toLowerCase(Locale.ROOT) : null);
        json.addAttribute("streamUrl", STREAM_PATH);
        json.close();
        return json.toString();
    }
}
