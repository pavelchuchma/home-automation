package org.chuma.homecontroller.app.servlet.rest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.slf4j.LoggerFactory;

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
    private static final String LOCAL_ADDRESS = "127.0.0.1";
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

    /** Collects what a logger writes, at every level, while the test runs. */
    private static class LogWatch extends AppenderBase<ILoggingEvent> {
        private final List<String> lines = new CopyOnWriteArrayList<>();
        private final Logger logger;
        private final Level levelBefore;

        LogWatch(Class<?> loggerOf) {
            logger = (Logger) LoggerFactory.getLogger(loggerOf.getName());
            levelBefore = logger.getLevel();
            logger.setLevel(Level.DEBUG);
            start();
            logger.addAppender(this);
        }

        @Override
        protected void append(ILoggingEvent event) {
            lines.add(event.getLevel() + " " + event.getFormattedMessage());
        }

        List<String> lines(String prefix) {
            return lines.stream().filter(line -> line.startsWith(prefix)).toList();
        }

        boolean waitFor(String prefix) throws InterruptedException {
            for (int i = 0; i < 500 && lines(prefix).isEmpty(); i++) {
                Thread.sleep(10);
            }
            return !lines(prefix).isEmpty();
        }

        void close() {
            logger.detachAppender(this);
            logger.setLevel(levelBefore);
        }
    }

    private final List<String> calls = new ArrayList<>();
    private final List<String> cameraRequests = new CopyOnWriteArrayList<>();
    // counted down when the fake camera cannot write any more
    private final CountDownLatch cameraConnectionClosed = new CountDownLatch(1);
    private final ExecutorService cameraExecutor = Executors.newCachedThreadPool();
    private final AtomicInteger cameraStatus = new AtomicInteger(200);
    private final List<LogWatch> logWatches = new ArrayList<>();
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
        logWatches.forEach(LogWatch::close);
    }

    private LogWatch watchLog(Class<?> loggerOf) {
        LogWatch watch = new LogWatch(loggerOf);
        logWatches.add(watch);
        return watch;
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
        startCamera(DoorCameraHandlerTest::sendThreeFrames);
        startServer();
        HttpResponse<byte[]> response = sendStreamRequest("?connection=7", HttpResponse.BodyHandlers.ofByteArray());
        Assert.assertEquals(200, response.statusCode());
        Assert.assertEquals(CAMERA_CONTENT_TYPE, response.headers().firstValue("Content-Type").orElse(null));
        Assert.assertEquals("no-cache", response.headers().firstValue("Cache-Control").orElse(null));
        Assert.assertEquals(new String(FRAME, StandardCharsets.US_ASCII).repeat(3),
                new String(response.body(), StandardCharsets.US_ASCII));
        Assert.assertEquals("the query of the page stays here", List.of("GET /stream"), cameraRequests);
    }

    /** A page drops its connection every few seconds: that ends the request quietly, not as a failed one. */
    @Test
    public void pageThatLeavesClosesTheCameraConnection() throws Exception {
        LogWatch handlerLog = watchLog(DoorCameraHandler.class);
        LogWatch servletLog = watchLog(Servlet.class);
        startCamera(DoorCameraHandlerTest::sendFramesForever);
        startServer();
        HttpResponse<InputStream> response = sendStreamRequest("", HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            Assert.assertEquals(FRAME.length, body.readNBytes(FRAME.length).length);
        }
        Assert.assertTrue("the camera lost its client", cameraConnectionClosed.await(5, TimeUnit.SECONDS));
        Assert.assertTrue("the handler saw the page leave", handlerLog.waitFor("DEBUG Door camera stream: the page is gone"));
        Assert.assertEquals(List.of(), handlerLog.lines("WARN"));
        Assert.assertEquals(List.of(), servletLog.lines("ERROR"));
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
        cameraStatus.set(503);
        startCamera(DoorCameraHandlerTest::sendThreeFrames);
        startServer();
        Assert.assertEquals(502, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    /** The stream comes from the address that is set, wherever the camera points to. */
    @Test
    public void redirectOfTheCameraIsNotFollowed() throws Exception {
        cameraStatus.set(302);
        startCamera(DoorCameraHandlerTest::sendThreeFrames);
        startServer();
        Assert.assertEquals(502, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
        Assert.assertEquals(List.of("GET /stream"), cameraRequests);
    }

    /** A page asks again every few seconds while the camera is down: only the changes are warned about. */
    @Test
    public void cameraFailureIsLoggedOnce() throws Exception {
        LogWatch log = watchLog(DoorCameraHandler.class);
        cameraStatus.set(503);
        startCamera(DoorCameraHandlerTest::sendThreeFrames);
        startServer();
        for (int i = 0; i < 3; i++) {
            Assert.assertEquals(502, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        Assert.assertEquals(List.of("WARN Door camera stream: no answer of the camera: java.io.IOException: HTTP status 503"),
                log.lines("WARN"));
        Assert.assertEquals(List.of(), log.lines("INFO"));

        cameraStatus.set(200);
        for (int i = 0; i < 2; i++) {
            Assert.assertEquals(200, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
        }
        Assert.assertEquals(List.of("INFO Door camera stream: the camera sends again"), log.lines("INFO"));

        cameraStatus.set(503);
        Assert.assertEquals(502, sendStreamRequest("", HttpResponse.BodyHandlers.discarding()).statusCode());
        Assert.assertEquals(2, log.lines("WARN").size());
    }

    /** A camera that keeps the connection and sends nothing must not hold the page for ever. */
    @Test
    public void silentCameraEndsTheStream() throws Exception {
        LogWatch log = watchLog(DoorCameraHandler.class);
        cameraReadTimeout = Duration.ofSeconds(1);
        CountDownLatch pageDone = new CountDownLatch(1);
        startCamera(out -> {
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
        Assert.assertEquals(List.of("WARN Door camera stream: the camera stopped: java.net.SocketTimeoutException: Read timed out"),
                log.lines("WARN"));
        pageDone.countDown();
        Assert.assertTrue("the camera lost its client", cameraConnectionClosed.await(5, TimeUnit.SECONDS));
    }

    /**
     * The camera sends 100 frames a second, the page takes a tenth of that. It must get whole frames, fewer of
     * them, and each one fresh when its sending starts.
     */
    @Test
    public void slowPageGetsFewerFramesNotOldOnes() throws Exception {
        FrameSource camera = new FrameSource(20_000, 10);
        SlowPage page = new SlowPage(200_000, Duration.ofSeconds(2), camera);
        CountDownLatch cameraClosed = new CountDownLatch(1);
        Assert.assertThrows(IOException.class, () -> fakeHandler().passOn(camera, cameraClosed::countDown, page));
        Assert.assertTrue("the camera connection is closed", cameraClosed.await(5, TimeUnit.SECONDS));

        MjpegFrameReader frames = new MjpegFrameReader(new ByteArrayInputStream(page.received.toByteArray()));
        List<Integer> numbers = new ArrayList<>();
        byte[] frame;
        while ((frame = frames.readFrame()) != null) {
            numbers.add(camera.checkFrame(frame));
        }
        Assert.assertEquals("the stream starts with the first frame", 1, (int) numbers.get(0));
        for (int i = 1; i < numbers.size(); i++) {
            Assert.assertTrue("in order: " + numbers, numbers.get(i) > numbers.get(i - 1));
        }
        int last = numbers.get(numbers.size() - 1);
        Assert.assertTrue("the camera was read at its speed: " + numbers, last > 100);
        Assert.assertTrue("most frames were left out: " + numbers, numbers.size() < last / 3);
        Assert.assertTrue("frames behind the camera when their sending started: " + page.behind,
                page.behind.stream().skip(1).allMatch(behind -> behind <= 5));
    }

    /** A stream without frame lengths cannot be thinned: it is passed on as it comes, with one warning. */
    @Test
    public void streamWithoutFrameLengthsIsPassedOnWhole() throws Exception {
        LogWatch log = watchLog(DoorCameraHandler.class);
        String part = "--frame\r\nContent-Type: image/jpeg\r\n\r\nJPEG\r\n";
        startCamera(out -> {
            for (int i = 0; i < 3; i++) {
                out.write(part.getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
        });
        startServer();
        for (int i = 0; i < 2; i++) {
            HttpResponse<byte[]> response = sendStreamRequest("", HttpResponse.BodyHandlers.ofByteArray());
            Assert.assertEquals(part.repeat(3), new String(response.body(), StandardCharsets.US_ASCII));
        }
        Assert.assertEquals(List.of("WARN Door camera stream: not cut into frames, a slow page will see it late: "
                + "a part without Content-Length"), log.lines("WARN"));
    }

    @Test
    public void streamIsGetOnly() throws Exception {
        startCamera(DoorCameraHandlerTest::sendFramesForever);
        startServer();
        Assert.assertEquals(405, send(HttpClient.newHttpClient(), "POST", "/stream").statusCode());
        Assert.assertEquals(404, send(HttpClient.newHttpClient(), "GET", "/stream/x").statusCode());
        Assert.assertEquals(List.of(), cameraRequests);
    }

    /** Slowly enough for a page to take every frame. */
    private static void sendThreeFrames(OutputStream out) throws IOException, InterruptedException {
        for (int i = 0; i < 3; i++) {
            out.write(FRAME);
            out.flush();
            Thread.sleep(100);
        }
    }

    private static void sendFramesForever(OutputStream out) throws IOException, InterruptedException {
        while (true) {
            out.write(FRAME);
            out.flush();
            Thread.sleep(10);
        }
    }

    /** A camera stream without a network: numbered frames, one every few milliseconds. */
    private static class FrameSource extends InputStream {
        private final int pictureLength;
        private final int periodMs;
        private final long start = System.nanoTime();
        private volatile int number;
        private byte[] frame = "--frame\r\n".getBytes(StandardCharsets.US_ASCII);
        private int position;

        FrameSource(int pictureLength, int periodMs) {
            this.pictureLength = pictureLength;
            this.periodMs = periodMs;
        }

        int sent() {
            return number;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            read(one, 0, 1);
            return one[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (position == frame.length) {
                number++;
                long wait = start + TimeUnit.MILLISECONDS.toNanos((long) number * periodMs) - System.nanoTime();
                try {
                    TimeUnit.NANOSECONDS.sleep(Math.max(0, wait));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                byte[] picture = new byte[pictureLength];
                Arrays.fill(picture, (byte) number);
                byte[] numberText = String.format("%08d", number).getBytes(StandardCharsets.US_ASCII);
                System.arraycopy(numberText, 0, picture, 0, numberText.length);
                String headers = "Content-Type: image/jpeg\r\nContent-Length: " + pictureLength + "\r\n\r\n";
                frame = (headers + new String(picture, StandardCharsets.ISO_8859_1) + "\r\n--frame\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1);
                position = 0;
            }
            int count = Math.min(length, frame.length - position);
            System.arraycopy(frame, position, buffer, offset, count);
            position += count;
            return count;
        }

        /**
         * @return the number of a frame, after a check that the frame is whole
         */
        int checkFrame(byte[] frame) {
            String text = new String(frame, StandardCharsets.ISO_8859_1);
            int pictureStart = text.indexOf("\r\n\r\n") + 4;
            int frameNumber = Integer.parseInt(text.substring(pictureStart, pictureStart + 8));
            for (int i = pictureStart + 8; i < pictureStart + pictureLength; i++) {
                Assert.assertEquals("picture " + frameNumber + " is whole", (byte) frameNumber, frame[i]);
            }
            Assert.assertEquals("\r\n--frame\r\n", text.substring(pictureStart + pictureLength));
            return frameNumber;
        }
    }

    /** A page on a slow link: takes a given number of bytes a second, and is gone after a time. */
    private static class SlowPage extends OutputStream {
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        // for every frame: how many newer frames the camera had sent when the sending of this one started
        final List<Integer> behind = new ArrayList<>();
        private final long bytesPerSecond;
        private final long end;
        private final FrameSource camera;

        SlowPage(long bytesPerSecond, Duration time, FrameSource camera) {
            this.bytesPerSecond = bytesPerSecond;
            this.end = System.nanoTime() + time.toNanos();
            this.camera = camera;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] piece, int offset, int length) throws IOException {
            if (System.nanoTime() > end) {
                throw new IOException("the page is gone");
            }
            int sentBefore = camera.sent();
            try {
                TimeUnit.NANOSECONDS.sleep(length * 1_000_000_000L / bytesPerSecond);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            received.write(piece, offset, length);
            behind.add(sentBefore - camera.checkFrame(Arrays.copyOfRange(piece, offset, offset + length)));
        }
    }

    /** A camera on a local port: answers /stream with cameraStatus and the body. */
    private void startCamera(CameraBody body) throws IOException {
        camera = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        camera.setExecutor(cameraExecutor);
        camera.createContext("/stream", exchange -> serveCamera(exchange, body));
        camera.createContext("/elsewhere", exchange -> serveCamera(exchange, body));
        camera.start();
        cameraUrl = "http://localhost:" + camera.getAddress().getPort() + "/stream";
    }

    private void serveCamera(HttpExchange exchange, CameraBody body) {
        cameraRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
        try (exchange) {
            int status = "/elsewhere".equals(exchange.getRequestURI().getPath()) ? 200 : cameraStatus.get();
            exchange.getResponseHeaders().add("Content-Type", CAMERA_CONTENT_TYPE);
            if (status == 302) {
                exchange.getResponseHeaders().add("Location", "/elsewhere");
            }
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
        // on this address only: a port taken on every address may be one that another program holds on 127.0.0.1,
        // and the requests would go there
        ServerConnector connector = (ServerConnector) server.getConnectors()[0];
        connector.setHost(LOCAL_ADDRESS);
        server.start();
        address = LOCAL_ADDRESS + ":" + connector.getLocalPort();
    }

    private HttpResponse<String> send(HttpClient client, String method, String subPath) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + DoorCameraHandler.PATH + subPath))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
