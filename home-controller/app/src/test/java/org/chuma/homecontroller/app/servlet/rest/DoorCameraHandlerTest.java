package org.chuma.homecontroller.app.servlet.rest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import org.chuma.homecontroller.app.servlet.Handler;
import org.chuma.homecontroller.app.servlet.Servlet;
import org.chuma.homecontroller.app.servlet.ws.DoorCameraWebSocketHandler;
import org.chuma.homecontroller.app.servlet.ws.WebSocketHandler;
import org.chuma.homecontroller.controller.action.GenericCodeAction;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController.Reason;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController.State;

public class DoorCameraHandlerTest {
    private static final String STREAM_URL = "http://192.0.2.20:8080/stream";
    private static final DoorCameraController.Config CONFIG = new DoorCameraController.Config(
            Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(30), Duration.ofMinutes(3),
            Duration.ofMinutes(3), Duration.ofSeconds(60));
    private static final String HIDDEN = "{\"show\":false,\"reason\":null,\"streamUrl\":\"" + STREAM_URL + "\"}";
    private static final String RING = "{\"show\":true,\"reason\":\"ring\",\"streamUrl\":\"" + STREAM_URL + "\"}";
    private static final String DOOR_OPENER = "{\"show\":true,\"reason\":\"door_opener\",\"streamUrl\":\"" + STREAM_URL + "\"}";

    /** Records the calls instead of queueing them. */
    static class FakeController extends DoorCameraController {
        final List<String> calls;

        FakeController(List<String> calls) {
            super(CONFIG, null, Clock.systemDefaultZone());
            this.calls = calls;
        }

        @Override
        public void home() {
            calls.add("home");
        }

        @Override
        public void doorOpened() {
            calls.add("doorOpened");
        }
    }

    private final List<String> calls = new ArrayList<>();
    private DoorCameraController controller;
    private Server server;
    private String address;

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop();
        }
        if (controller != null) {
            controller.stop();
        }
    }

    private DoorCameraHandler fakeHandler() {
        return new DoorCameraHandler(new FakeController(calls), new GenericCodeAction(t -> calls.add("open")), STREAM_URL);
    }

    @Test
    public void stateJson() {
        Assert.assertEquals(HIDDEN, DoorCameraHandler.stateJson(new State(false, null), STREAM_URL));
        Assert.assertEquals(RING, DoorCameraHandler.stateJson(new State(true, Reason.RING), STREAM_URL));
        Assert.assertEquals(DOOR_OPENER, DoorCameraHandler.stateJson(new State(true, Reason.DOOR_OPENER), STREAM_URL));
    }

    @Test
    public void homeGoesToTheController() {
        Assert.assertEquals(204, fakeHandler().perform("POST", "/home"));
        Assert.assertEquals(List.of("home"), calls);
    }

    @Test
    public void openRunsTheDoorOpenerAndExtendsTheView() {
        Assert.assertEquals(204, fakeHandler().perform("POST", "/open"));
        Assert.assertEquals(List.of("open", "doorOpened"), calls);
    }

    @Test
    public void otherMethodsAndPathsDoNothing() {
        DoorCameraHandler handler = fakeHandler();
        Assert.assertEquals(200, handler.perform("GET", ""));
        Assert.assertEquals(405, handler.perform("POST", ""));
        Assert.assertEquals(405, handler.perform("GET", "/home"));
        Assert.assertEquals(405, handler.perform("GET", "/open"));
        Assert.assertEquals(404, handler.perform("POST", "/other"));
        Assert.assertEquals(404, handler.perform("POST", "/open/x"));
        Assert.assertEquals(List.of(), calls);
    }

    /** The handlers in a local server with the real controller: REST, and the state over the web socket. */
    @Test
    public void pageFollowsTheControllerOverTheWebSocket() throws Exception {
        startServer();
        HttpClient client = HttpClient.newHttpClient();
        Assert.assertEquals(HIDDEN, send(client, "GET", "").body());

        BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        WebSocket socket = client.newWebSocketBuilder()
                .buildAsync(URI.create("ws://" + address + "/web-socket/tablet"), new WebSocket.Listener() {
                    private final StringBuilder text = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        text.append(data);
                        if (last) {
                            messages.add(text.toString());
                            text.setLength(0);
                        }
                        webSocket.request(1);
                        return null;
                    }
                }).get(5, TimeUnit.SECONDS);
        Assert.assertEquals("the state right after the connection", HIDDEN, messages.poll(5, TimeUnit.SECONDS));

        controller.ring();
        Assert.assertEquals(RING, messages.poll(5, TimeUnit.SECONDS));
        Assert.assertEquals(RING, send(client, "GET", "").body());

        socket.sendText("state", true).get(5, TimeUnit.SECONDS);
        Assert.assertEquals("the answer to a state request", RING, messages.poll(5, TimeUnit.SECONDS));

        Assert.assertEquals(204, send(client, "POST", "/open").statusCode());
        Assert.assertEquals(List.of("open"), calls);
        Assert.assertEquals(204, send(client, "POST", "/home").statusCode());
        Assert.assertEquals(HIDDEN, messages.poll(5, TimeUnit.SECONDS));

        Assert.assertEquals(204, send(client, "POST", "/open").statusCode());
        Assert.assertEquals(DOOR_OPENER, messages.poll(5, TimeUnit.SECONDS));

        Assert.assertEquals(405, send(client, "GET", "/home").statusCode());
        Assert.assertEquals(404, send(client, "POST", "/other").statusCode());
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(5, TimeUnit.SECONDS);
    }

    /** A page that hears nothing for minutes is pinged, so the server does not close its connection as idle. */
    @Test
    public void silentPageIsPinged() throws Exception {
        startServer(Duration.ofMillis(100));
        CountDownLatch pings = new CountDownLatch(3);
        WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://" + address + "/web-socket/tablet"), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
                        pings.countDown();
                        webSocket.request(1);
                        return null;
                    }
                }).get(5, TimeUnit.SECONDS);
        Assert.assertTrue("pinged again and again", pings.await(5, TimeUnit.SECONDS));
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(5, TimeUnit.SECONDS);
    }

    private void startServer() throws Exception {
        startServer(Duration.ofMinutes(1));
    }

    private void startServer(Duration pingPeriod) throws Exception {
        controller = new DoorCameraController(CONFIG, null, Clock.systemDefaultZone());
        controller.start();
        List<Handler> handlers = List.of(
                new DoorCameraHandler(controller, new GenericCodeAction(t -> calls.add("open")), STREAM_URL));
        List<WebSocketHandler> wsHandlers = List.of(new DoorCameraWebSocketHandler(controller, STREAM_URL, pingPeriod));
        server = Servlet.createServer(new Servlet(handlers, "/", wsHandlers), 0);
        server.start();
        address = "localhost:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort();
    }

    private HttpResponse<String> send(HttpClient client, String method, String subPath) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + DoorCameraHandler.PATH + subPath))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
