package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.eclipse.jetty.server.Request;

import org.chuma.homecontroller.app.servlet.Handler;
import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.controller.action.Action;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController;

/**
 * The buttons of the door camera view on the tablet page: Home and the door opener. A GET gives the state of the
 * view, for debugging; the page gets it over the web socket.
 */
public class DoorCameraHandler implements Handler {
    public static final String PATH = "/rest/doorcamera";
    static final String HOME = "/home";
    static final String OPEN = "/open";

    private final DoorCameraController controller;
    private final Action doorOpener;
    private final String streamUrl;

    /**
     * @param doorOpener the action that opens the door
     * @param streamUrl address of the camera stream, as the tablet reaches it
     */
    public DoorCameraHandler(DoorCameraController controller, Action doorOpener, String streamUrl) {
        this.controller = controller;
        this.doorOpener = doorOpener;
        this.streamUrl = streamUrl;
    }

    @Override
    public String getPath() {
        return PATH;
    }

    @Override
    public void handle(String target, Request request, HttpServletResponse response) throws IOException {
        int status = perform(request.getMethod(), target.substring(PATH.length()));
        if (status == HttpServletResponse.SC_OK) {
            byte[] body = stateJson(controller.getState(), streamUrl).getBytes(StandardCharsets.UTF_8);
            response.setContentType(PhotoFrameHandler.JSON);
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
     * The message for the tablet page: {"show", "reason": "ring" | "movement" | "door_opener" | null, "streamUrl"}.
     * The address goes with a hidden view too, for the view on demand.
     */
    public static String stateJson(DoorCameraController.State state, String streamUrl) {
        JsonWriter json = new JsonWriter(false);
        json.startObject();
        json.addAttribute("show", state.show());
        json.addAttribute("reason", (state.reason() != null) ? state.reason().name().toLowerCase(Locale.ROOT) : null);
        json.addAttribute("streamUrl", streamUrl);
        json.close();
        return json.toString();
    }
}
