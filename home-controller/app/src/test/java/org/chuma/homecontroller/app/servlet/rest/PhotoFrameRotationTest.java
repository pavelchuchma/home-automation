package org.chuma.homecontroller.app.servlet.rest;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import org.chuma.homecontroller.app.servlet.Handler;
import org.chuma.homecontroller.app.servlet.Servlet;
import org.chuma.homecontroller.extensions.external.photoframe.PhotoFrameConfig;
import org.chuma.homecontroller.extensions.external.photoframe.PhotoFrameManager;

/** The rotation of a photo over a local server, with a script that never starts. */
public class PhotoFrameRotationTest {
    private static final String PHOTO = "key=2026-03-24&id=0123456789ab";

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();
    private final HttpClient client = HttpClient.newHttpClient();
    private PhotoFrameManager manager;
    private Server server;
    private String url;

    @Before
    public void setUp() throws Exception {
        Path dir = tempDir.getRoot().toPath();
        PhotoFrameConfig config = new PhotoFrameConfig(dir.resolve("photoFrame.py"), dir.resolve("folders.cfg"), dir,
                LocalTime.of(4, 0), 360, 3, LocalTime.of(4, 0), 1920, 1200, 100, 10);
        manager = new PhotoFrameManager(config, command -> {
            throw new IOException("no script in the test");
        }, true);
        List<Handler> handlers = List.of(new PhotoFrameHandler(dir, manager, null));
        server = Servlet.createServer(new Servlet(handlers, "/", List.of()), 0);
        server.start();
        url = "http://127.0.0.1:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort()
                + PhotoFrameHandler.PATH + PhotoFrameHandler.ROTATE;
    }

    @After
    public void tearDown() throws Exception {
        server.stop();
    }

    private HttpResponse<String> send(String method, String query) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url + "?" + query))
                .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    public void ticketTellsTheState() throws Exception {
        HttpResponse<String> started = send("POST", PHOTO + "&degrees=90");
        Assert.assertEquals(200, started.statusCode());
        Matcher ticket = Pattern.compile("\\{\"ticket\":(\\d+)}").matcher(started.body());
        Assert.assertTrue(started.body(), ticket.matches());
        for (int i = 0; i < 500 && manager.isRunning(); i++) {
            Thread.sleep(10);
        }
        Assert.assertEquals("{\"state\":\"failed\"}", send("GET", "ticket=" + ticket.group(1)).body());
        Assert.assertEquals(404, send("GET", "ticket=1").statusCode());
    }

    @Test
    public void malformedRequestsAreRefused() throws Exception {
        for (String query : new String[]{PHOTO, PHOTO + "&degrees=45", PHOTO + "&degrees=x", "degrees=90",
                "key=..%2Fx&id=0123456789ab&degrees=90"}) {
            Assert.assertEquals(query, 400, send("POST", query).statusCode());
        }
        Assert.assertEquals(400, send("GET", "").statusCode());
        Assert.assertEquals(405, send("DELETE", PHOTO).statusCode());
    }
}
