package org.chuma.homecontroller.extensions.external.tablet;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.chuma.homecontroller.extensions.external.tablet.TabletApi.TabletApiException;

/** Against a local HTTP server that answers like FreeKiosk 2.0.0; no request goes to a real tablet. */
public class FreeKioskClientTest {
    private record Reply(int code, String body) {
    }

    private final Map<String, Reply> replies = new HashMap<>();
    // answered first, before the reply of the path
    private final Map<String, Deque<Reply>> firstReplies = new HashMap<>();
    private final List<String> requests = new ArrayList<>();
    private HttpServer server;
    private FreeKioskClient client;

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath()
                    + " key=" + exchange.getRequestHeaders().getFirst("X-Api-Key") + (body.isEmpty() ? "" : " " + body));
            String path = exchange.getRequestURI().getPath();
            Deque<Reply> first = firstReplies.get(path);
            Reply reply = (first != null && !first.isEmpty()) ? first.poll()
                    : replies.getOrDefault(path, new Reply(404, "{\"success\":false}"));
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.code(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        client = new FreeKioskClient("http://127.0.0.1:" + server.getAddress().getPort() + "/", "secret", Duration.ofSeconds(1));
    }

    @After
    public void tearDown() {
        server.stop(0);
    }

    @Test
    public void testStatus() throws Exception {
        replies.put("/api/status", new Reply(200, """
                {"success":true,"data":{"battery":{"level":100,"charging":true,"plugged":"ac"},
                "screen":{"on":false,"brightness":50},"webview":{"currentUrl":"http://pi/tablet","loading":false}}}"""));
        TabletApi.Status status = client.status();
        Assert.assertEquals(new TabletApi.Status(true, false, "http://pi/tablet"), status);
        Assert.assertEquals(List.of("GET /api/status key=secret"), requests);
    }

    @Test
    public void testStatusWithMissingFields() throws Exception {
        replies.put("/api/status", new Reply(200, "{\"success\":true,\"data\":{}}"));
        Assert.assertEquals(new TabletApi.Status(false, false, null), client.status());
    }

    @Test
    public void testPluggedValues() {
        Assert.assertTrue(FreeKioskClient.isPlugged(JsonParser.parseString("\"ac\"")));
        Assert.assertTrue(FreeKioskClient.isPlugged(JsonParser.parseString("\"USB\"")));
        Assert.assertTrue(FreeKioskClient.isPlugged(JsonParser.parseString("true")));
        Assert.assertFalse(FreeKioskClient.isPlugged(JsonParser.parseString("\"none\"")));
        Assert.assertFalse(FreeKioskClient.isPlugged(JsonParser.parseString("\"\"")));
        Assert.assertFalse(FreeKioskClient.isPlugged(JsonParser.parseString("false")));
        Assert.assertFalse(FreeKioskClient.isPlugged(JsonParser.parseString("0")));
        Assert.assertFalse(FreeKioskClient.isPlugged(null));
    }

    @Test
    public void testCommandExecuted() throws Exception {
        replies.put("/api/screen/off", new Reply(200, "{\"success\":true,\"data\":{\"executed\":true,\"command\":\"screenOff\"}}"));
        client.screenOff();
        Assert.assertEquals(List.of("GET /api/screen/off key=secret"), requests);
    }

    @Test
    public void testCommandNotExecutedFails() {
        replies.put("/api/screen/on", new Reply(200,
                "{\"success\":true,\"data\":{\"executed\":false,\"command\":\"screenOn\",\"error\":\"no privilege\"}}"));
        TabletApiException e = Assert.assertThrows(TabletApiException.class, () -> client.screenOn());
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("no privilege"));
    }

    @Test
    public void testLoadUrlSendsJson() throws Exception {
        replies.put("/api/url", new Reply(200, "{\"success\":true,\"data\":{\"executed\":true,\"command\":\"setUrl\"}}"));
        client.loadUrl("http://pi/tablet");
        Assert.assertEquals(List.of("POST /api/url key=secret {\"url\":\"http://pi/tablet\"}"), requests);
    }

    @Test
    public void testInFront() throws Exception {
        replies.put("/api/screenshot", new Reply(200, "PNG"));
        Assert.assertTrue(client.isInFront());
        replies.put("/api/screenshot", new Reply(503, "{\"success\":false,\"error\":\"Accessibility service is not enabled\"}"));
        Assert.assertFalse(client.isInFront());
        replies.put("/api/screenshot", new Reply(401, "{}"));
        Assert.assertThrows(TabletApiException.class, () -> client.isInFront());
    }

    @Test
    public void testWaitForInFrontRightAfterScreenOn() throws Exception {
        firstReplies.put("/api/screenshot", new ArrayDeque<>(List.of(new Reply(503, "{}"), new Reply(503, "{}"))));
        replies.put("/api/screenshot", new Reply(200, "PNG"));
        Assert.assertTrue(client.waitForInFront(Duration.ofSeconds(5)));
        Assert.assertEquals(3, requests.size());
    }

    @Test
    public void testWaitForInFrontTimesOut() throws Exception {
        replies.put("/api/screenshot", new Reply(503, "{}"));
        Assert.assertFalse(client.waitForInFront(Duration.ofMillis(600)));
        Assert.assertTrue("asked again before giving up", requests.size() >= 2);
    }

    @Test
    public void testWaitForScreen() throws Exception {
        replies.put("/api/screen", new Reply(200, "{\"success\":true,\"data\":{\"on\":true,\"brightness\":50}}"));
        Assert.assertTrue(client.waitForScreen(true, Duration.ofSeconds(1)));
        Assert.assertFalse(client.waitForScreen(false, Duration.ZERO));
    }

    @Test
    public void testHttpErrorIsNotRetried() {
        Assert.assertThrows(TabletApiException.class, () -> client.status());
        Assert.assertEquals(1, requests.size());
    }

    @Test
    public void testParseUrl() {
        Assert.assertEquals("tablet", FreeKioskClient.parseUrl("http://tablet:8080").getHost());
        Assert.assertEquals("192.0.2.10", FreeKioskClient.parseUrl(" https://192.0.2.10:8080/ ").getHost());
        for (String url : List.of("192.0.2.10:8080", "tablet:8080", "tablet", "ftp://tablet", "http://", "http://ta blet:8080")) {
            IllegalArgumentException e = Assert.assertThrows(url, IllegalArgumentException.class,
                    () -> FreeKioskClient.parseUrl(url));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains(url));
        }
        Assert.assertThrows(IllegalArgumentException.class,
                () -> new FreeKioskClient("192.0.2.10:8080", null, Duration.ZERO));
    }

    @Test
    public void testUrlOptionValidator() {
        UrlOptionValidator validator = new UrlOptionValidator("tablet.api.url");
        validator.optionChanged("tablet.api.url", "http://tablet:8080");
        validator.optionChanged("tablet.api.url", "");
        validator.optionChanged("another.option", "192.0.2.10:8080");
        IllegalArgumentException e = Assert.assertThrows(IllegalArgumentException.class,
                () -> validator.optionChanged("tablet.api.url", "192.0.2.10:8080"));
        Assert.assertEquals("tablet.api.url: Invalid URL '192.0.2.10:8080', expected http://host:port", e.getMessage());
    }

    @Test
    public void testUnreachableTabletFailsAfterDeadline() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }
        FreeKioskClient unreachable = new FreeKioskClient("http://127.0.0.1:" + closedPort, null, Duration.ZERO);
        TabletApiException e = Assert.assertThrows(TabletApiException.class, unreachable::status);
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("no answer after 1 attempts"));
    }
}
