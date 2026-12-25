package org.chuma.homecontroller.app.servlet.rest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
import org.chuma.homecontroller.extensions.external.photoframe.PhotoIndex;

/** The download link of a photo and its original, over a local server. */
public class PhotoFrameDownloadTest {
    private static final String DAY = "2026-03-24";
    private static final byte[] CONTENT = {(byte) 0xff, (byte) 0xd8, 1, 2, 3, 4, 5};

    @Rule
    public TemporaryFolder tempDir = new TemporaryFolder();
    private final HttpClient client = HttpClient.newHttpClient();
    private Server server;
    private String address;
    private Path photo;
    private String photoId;
    private String goneId;

    @Before
    public void setUp() throws Exception {
        Path dir = tempDir.newFolder("frame").toPath();
        photo = tempDir.newFolder("photos").toPath().resolve("2026-03-24 10.15.00.jpg");
        Files.write(photo, CONTENT);
        Path gone = photo.resolveSibling("2026-03-24 11.00.00.jpg");
        photoId = PhotoIndex.photoId(photo.toString().getBytes(StandardCharsets.UTF_8));
        goneId = PhotoIndex.photoId(gone.toString().getBytes(StandardCharsets.UTF_8));
        Files.writeString(dir.resolve(PhotoIndex.FILE), DAY + "\t2026-03-24T10:15:00\t" + photo + "\n"
                + DAY + "\t2026-03-24T11:00:00\t" + gone + "\n");

        List<Handler> handlers = List.of(new PhotoFrameHandler(dir, null, null));
        server = Servlet.createServer(new Servlet(handlers, "/", List.of()), 0);
        server.start();
        address = "127.0.0.1:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort();
    }

    @After
    public void tearDown() throws Exception {
        server.stop();
    }

    private HttpResponse<byte[]> send(String method, String url, String userAgent) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (userAgent != null) {
            request.header("User-Agent", userAgent);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> share(String method, String query) throws Exception {
        return send(method, "http://" + address + PhotoFrameHandler.PATH + PhotoFrameHandler.SHARE + query, null);
    }

    private String originalUrl(String id) {
        return "http://" + address + PhotoFrameHandler.PATH + "/original/" + DAY + "/" + id + ".jpg";
    }

    @Test
    public void linkWithTheNumericAddressLeadsToTheOriginal() throws Exception {
        HttpResponse<byte[]> link = share("POST", "?key=" + DAY + "&id=" + photoId);
        Assert.assertEquals(200, link.statusCode());
        Assert.assertEquals("{\"url\":\"" + originalUrl(photoId) + "\"}",
                new String(link.body(), StandardCharsets.UTF_8));

        HttpResponse<byte[]> original = send("GET", originalUrl(photoId), null);
        Assert.assertEquals(200, original.statusCode());
        Assert.assertArrayEquals(CONTENT, original.body());
        Assert.assertEquals("image/jpeg", original.headers().firstValue("Content-Type").orElse(null));
        Assert.assertEquals("attachment; filename=\"2026-03-24 10.15.00.jpg\"; "
                        + "filename*=UTF-8''2026-03-24%2010.15.00.jpg",
                original.headers().firstValue("Content-Disposition").orElse(null));
    }

    @Test
    public void iPhoneGetsThePhotoShown() throws Exception {
        HttpResponse<byte[]> original = send("GET", originalUrl(photoId),
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Safari/604.1");
        Assert.assertEquals(200, original.statusCode());
        Assert.assertTrue(original.headers().firstValue("Content-Disposition").orElse("").startsWith("inline; "));
    }

    @Test
    public void noLinkForAPhotoThatIsNotInTheIndex() throws Exception {
        Assert.assertEquals(404, share("POST", "?key=" + DAY + "&id=0123456789ab").statusCode());
        Assert.assertEquals(404, share("POST", "?key=2026-03-25&id=" + photoId).statusCode());
    }

    @Test
    public void malformedLinkRequestsAreRefused() throws Exception {
        Assert.assertEquals(400, share("POST", "?key=" + DAY).statusCode());
        Assert.assertEquals(400, share("POST", "?key=..%2Fx&id=" + photoId).statusCode());
        Assert.assertEquals(400, share("POST", "?key=" + DAY + "&id=" + photoId + "x").statusCode());
        Assert.assertEquals(405, share("GET", "?key=" + DAY + "&id=" + photoId).statusCode());
    }

    @Test
    public void originalThatIsGoneOrUnknown() throws Exception {
        Assert.assertEquals(404, send("GET", originalUrl(goneId), null).statusCode());
        Assert.assertEquals(404, send("GET", originalUrl("0123456789ab"), null).statusCode());
        Assert.assertEquals(405, send("POST", originalUrl(photoId), null).statusCode());
        // a path is never taken from the request
        Assert.assertEquals(404, send("GET", "http://" + address + PhotoFrameHandler.PATH + "/original/" + DAY
                + "/..%2F..%2Fapp.properties", null).statusCode());
    }

    @Test
    public void linkAddress() {
        Assert.assertEquals("http://192.0.2.10/rest/photoframe/original/2026-03-24/0123456789ab.jpg",
                PhotoFrameHandler.downloadUrl("192.0.2.10", 80, DAY, "0123456789ab"));
        Assert.assertEquals("http://192.0.2.10:8080/rest/photoframe/original/f-abcdef012345/0123456789ab.jpg",
                PhotoFrameHandler.downloadUrl("192.0.2.10", 8080, "f-abcdef012345", "0123456789ab"));
    }

    @Test
    public void linkHostIsAnIpv4AddressWherePossible() {
        Assert.assertEquals("192.0.2.10", PhotoFrameHandler.linkHost("192.0.2.10"));
        // a request over IPv6: the IPv4 address of the same network interface
        Assert.assertEquals("127.0.0.1", PhotoFrameHandler.linkHost("[0:0:0:0:0:0:0:1]"));
        Assert.assertEquals("127.0.0.1", PhotoFrameHandler.linkHost("[0:0:0:0:0:0:0:1%1]"));
        // an address of no interface here stays, without its scope
        Assert.assertEquals("[2001:db8:0:0:0:0:0:1]", PhotoFrameHandler.linkHost("[2001:db8:0:0:0:0:0:1%2]"));
    }

    @Test
    public void linkOfARequestOverIpv6() throws Exception {
        int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
        HttpResponse<byte[]> link = send("POST", "http://[::1]:" + port + PhotoFrameHandler.PATH
                + PhotoFrameHandler.SHARE + "?key=" + DAY + "&id=" + photoId, null);
        Assert.assertEquals(200, link.statusCode());
        Assert.assertEquals("{\"url\":\"" + originalUrl(photoId) + "\"}",
                new String(link.body(), StandardCharsets.UTF_8));
    }

    @Test
    public void fileNameInTheHeader() {
        Assert.assertEquals("attachment; filename=\"DSC08571.JPG\"; filename*=UTF-8''DSC08571.JPG",
                PhotoFrameHandler.contentDisposition("DSC08571.JPG", false));
        Assert.assertEquals("inline; filename=\"Dovolen_ _2004_.jpg\"; "
                        + "filename*=UTF-8''Dovolen%C3%A1%20%222004%22.jpg",
                PhotoFrameHandler.contentDisposition("Dovolená \"2004\".jpg", true));
    }

    @Test
    public void whoGetsThePhotoShown() {
        Assert.assertTrue(PhotoFrameHandler.showsInline("Mozilla/5.0 (iPad; CPU OS 17_0 like Mac OS X)"));
        Assert.assertFalse(PhotoFrameHandler.showsInline("Mozilla/5.0 (Linux; Android 14; Pixel 8) Chrome/131.0"));
        Assert.assertFalse(PhotoFrameHandler.showsInline(null));
    }
}
