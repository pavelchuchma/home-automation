package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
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
    // about half a frame of the camera
    private static final int BUFFER_SIZE = 32 * 1024;
    private static final Logger log = LoggerFactory.getLogger(DoorCameraHandler.class);

    private final DoorCameraController controller;
    private final Action doorOpener;
    private final URL cameraStreamUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    // the last connection got no picture; a page asks again every few seconds, so only the change is logged
    private final AtomicBoolean cameraDown = new AtomicBoolean();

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
                sendStream(response);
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
    private void sendStream(HttpServletResponse response) {
        HttpURLConnection camera = null;
        try {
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
                logCameraFailure("no answer of the camera", e);
                response.sendError(HttpServletResponse.SC_BAD_GATEWAY);
                return;
            }
            response.setContentType(contentType);
            response.setHeader("Cache-Control", PhotoFrameHandler.NO_CACHE);
            copyStream(in, response.getOutputStream());
        } catch (IOException e) {
            log.debug("Door camera stream: the page is gone: {}", e.toString());
        } finally {
            if (camera != null) {
                camera.disconnect();
            }
        }
    }

    /**
     * Every piece is sent at once, so no frame waits in a buffer.
     *
     * @throws IOException the page is gone
     */
    private void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        while (true) {
            int length;
            try {
                length = in.read(buffer);
            } catch (IOException e) {
                logCameraFailure("the camera stopped", e);
                return;
            }
            if (length < 0) {
                log.debug("Door camera stream: ended by the camera");
                return;
            }
            if (cameraDown.compareAndSet(true, false)) {
                log.info("Door camera stream: the camera sends again");
            }
            out.write(buffer, 0, length);
            out.flush();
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
