package org.chuma.homecontroller.app.servlet.rest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
    private static final String STREAM_PATH = "/rest/doorcamera/stream";
    private static final String CAMERA_CONTENT_TYPE = "multipart/x-mixed-replace;boundary=frame";
    private static final byte[] FRAME = ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: 4\r\n\r\n"
            + "JPEG\r\n").getBytes(StandardCharsets.US_ASCII);
    private static final DoorCameraController.Config CONFIG = new DoorCameraController.Config(
            Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(30), Duration.ofMinutes(3),
            Duration.ofMinutes(3), Duration.ofSeconds(60));
    private static final String HIDDEN = "{\"show\":false,\"reason\":null,\"streamUrl\":\"" + STREAM_PATH + "\"}";
    private static final String RING = "{\"show\":true,\"reason\":\"ring\",\"streamUrl\":\"" + STREAM_PATH + "\"}";
    private static final String DOOR_OPENER = "{\"show\":true,\"reason\":\"door_opener\",\"streamUrl\":\"" + STREAM_PATH + "\"}";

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

    /** What the fake camera does after the headers. */
    private interface CameraBody {
        void send(OutputStream out) throws IOException, InterruptedException;
    }

    private final List<String> calls = new ArrayList<>();
    private final List<String> cameraRequests = new CopyOnWriteArrayList<>();
    // counted down when the fake camera cannot write any more
    private final CountDownLatch cameraConnectionClosed = new CountDownLatch(1);
    private final ExecutorService cameraExecutor = Executors.newCachedThreadPool();
    private DoorCameraController controller;
    private Server server;
    private HttpServer camera;
    private String address;
    private String cameraUrl = STREAM_URL;
    private Duration cameraReadTimeout = DoorCameraHandler.READ_TIMEOUT;

    @After
    public void tearDown() throws Exception {
        if (server != null) {
            server.stop();
        }
        if (controller != null) {
            controller.stop();
        }
        if (camera != null) {
            camera.stop(0);
        }
        cameraExecutor.shutdownNow();
    }

    private DoorCameraHandler fakeHandler() {
        return new DoorCameraHandler(new FakeController(calls), new GenericCodeAction(t -> calls.add("open")), STREAM_URL);
    }

    @Test
    public void stateJson() {
        Assert.assertEquals(HIDDEN, DoorCameraHandler.stateJson(new State(false, null)));
        Assert.assertEquals(RING, DoorCameraHandler.stateJson(new State(true, Reason.RING)));
        Assert.assertEquals(DOOR_OPENER, DoorCameraHandler.stateJson(new State(true, Reason.DOOR_OPENER)));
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

    /** The page gets what the camera sends, under the content type of the camera. */
    @Test
    public void streamIsPassedOn() throws Exception {
        startCamera(200, out -> {
            for (int i = 0; i < 3; i++) {
                out.write(FRAME);
                out.flush();
            }
        });
        startServer();
        HttpResponse<byte[]> response = sendStreamRequest("?connection=7", HttpResponse.BodyHandlers.ofByteArray());
        Assert.assertEquals(200, response.statusCode());
        Assert.assertEquals(CAMERA_CONTENT_TYPE, response.headers().firstValue("Content-Type").orElse(null));
        Assert.assertEquals("no-cache", response.headers().firstValue("Cache-Control").orElse(null));
        Assert.assertEquals(new String(FRAME, StandardCharsets.US_ASCII).repeat(3),
                new String(response.body(), StandardCharsets.US_ASCII));
        Assert.assertEquals("the query of the page stays here", List.of("GET /stream"), cameraRequests);
    }

    @Test
    public void pageThatLeavesClosesTheCameraConnection() throws Exception {
        startCamera(200, DoorCameraHandlerTest::sendFramesForever);
        startServer();
        HttpResponse<InputStream> response = sendStreamRequest("", HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            Assert.assertEquals(FRAME.length, body.readNBytes(FRAME.length).length);
        }
        Assert.assertTrue("the camera lost its client", cameraConnectionClosed.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void cameraThatDoesNotAnswerGives502() throws Exception {
        try (ServerSocket freePort = new ServerSocket(0)) {
            cameraUrl = "http://localhost:" + freePort.getLocalPort() + "/stream";
        }
        startServer();
        Assert.assertEquals(502, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test
    public void cameraErrorGives502() throws Exception {
        startCamera(503, out -> {
        });
        startServer();
        Assert.assertEquals(502, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    /** A camera that keeps the connection and sends nothing must not hold the page for ever. */
    @Test
    public void silentCameraEndsTheStream() throws Exception {
        cameraReadTimeout = Duration.ofMillis(300);
        CountDownLatch pageDone = new CountDownLatch(1);
        startCamera(200, out -> {
            out.write(FRAME);
            out.flush();
            pageDone.await();
            // a connection closed by the other side is found only by a write
            sendFramesForever(out);
        });
        startServer();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + STREAM_PATH)).build();
        HttpResponse<byte[]> response = HttpClient.newHttpClient()
                .sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).get(5, TimeUnit.SECONDS);
        Assert.assertArrayEquals(FRAME, response.body());
        pageDone.countDown();
        Assert.assertTrue("the camera lost its client", cameraConnectionClosed.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void streamIsGetOnly() throws Exception {
        startCamera(200, DoorCameraHandlerTest::sendFramesForever);
        startServer();
        Assert.assertEquals(405, send(HttpClient.newHttpClient(), "POST", "/stream").statusCode());
        Assert.assertEquals(404, send(HttpClient.newHttpClient(), "GET", "/stream/x").statusCode());
        Assert.assertEquals(List.of(), cameraRequests);
    }

    private static void sendFramesForever(OutputStream out) throws IOException, InterruptedException {
        while (true) {
            out.write(FRAME);
            out.flush();
            Thread.sleep(10);
        }
    }

    /** A camera on a local port: answers /stream with the status and the body. */
    private void startCamera(int status, CameraBody body) throws IOException {
        camera = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        camera.setExecutor(cameraExecutor);
        camera.createContext("/stream", exchange -> serveCamera(exchange, status, body));
        camera.start();
        cameraUrl = "http://localhost:" + camera.getAddress().getPort() + "/stream";
    }

    private void serveCamera(HttpExchange exchange, int status, CameraBody body) {
        cameraRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
        try (exchange) {
            exchange.getResponseHeaders().add("Content-Type", CAMERA_CONTENT_TYPE);
            exchange.sendResponseHeaders(status, 0);
            body.send(exchange.getResponseBody());
        } catch (IOException e) {
            cameraConnectionClosed.countDown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private <T> HttpResponse<T> sendStreamRequest(String query, HttpResponse.BodyHandler<T> bodyHandler) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + STREAM_PATH + query)).build();
        return HttpClient.newHttpClient().send(request, bodyHandler);
    }

    private void startServer() throws Exception {
        startServer(Duration.ofMinutes(1));
    }

    private void startServer(Duration pingPeriod) throws Exception {
        controller = new DoorCameraController(CONFIG, null, Clock.systemDefaultZone());
        controller.start();
        List<Handler> handlers = List.of(
                new DoorCameraHandler(controller, new GenericCodeAction(t -> calls.add("open")), cameraUrl,
                        DoorCameraHandler.CONNECT_TIMEOUT, cameraReadTimeout));
        List<WebSocketHandler> wsHandlers = List.of(new DoorCameraWebSocketHandler(controller, pingPeriod));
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
