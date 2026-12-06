package org.chuma.homecontroller.app.servlet.ws;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WebSocketAdapter;

import org.chuma.homecontroller.app.servlet.rest.DoorCameraHandler;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController;

/**
 * Tells the tablet pages whether to show the door camera: the state goes to every connected page on a change, to a
 * page when it connects, and as the answer to the text message "state".
 * <p>
 * The messages are sent on one thread, so a page that does not read cannot hold the door camera control up. Each
 * message carries the state at the moment it is sent, so a page never ends on an older one.
 */
public class DoorCameraWebSocketHandler extends AbstractWebSocketHandler implements DoorCameraController.Listener {
    public static final String PATH = "/tablet";
    static final String STATE_REQUEST = "state";

    private final DoorCameraController controller;
    private final String streamUrl;
    private final Set<Adapter> clients = ConcurrentHashMap.newKeySet();
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "DoorCameraWebSocket");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * @param streamUrl address of the camera stream, as the tablet reaches it
     */
    public DoorCameraWebSocketHandler(DoorCameraController controller, String streamUrl) {
        super(PATH);
        this.controller = controller;
        this.streamUrl = streamUrl;
        controller.setListener(this);
    }

    @Override
    public void changed(DoorCameraController.State state) {
        sender.execute(() -> {
            clients.removeIf(Adapter::isNotConnected);
            clients.forEach(this::sendState);
        });
    }

    private void sendState(Adapter client) {
        client.sendText(DoorCameraHandler.stateJson(controller.getState(), streamUrl));
    }

    @Override
    public WebSocketAdapter newAdapter() {
        return new Adapter();
    }

    private class Adapter extends AbstractWebSocketAdapter {
        @Override
        public void onWebSocketConnect(Session session) {
            super.onWebSocketConnect(session);
            clients.add(this);
            sender.execute(() -> sendState(this));
        }

        @Override
        public void onWebSocketClose(int statusCode, String reason) {
            clients.remove(this);
            super.onWebSocketClose(statusCode, reason);
        }

        @Override
        public void onWebSocketText(String message) {
            if (STATE_REQUEST.equals(message)) {
                sender.execute(() -> sendState(this));
            }
        }
    }
}
