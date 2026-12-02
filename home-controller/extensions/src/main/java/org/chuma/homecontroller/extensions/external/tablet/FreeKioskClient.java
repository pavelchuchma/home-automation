package org.chuma.homecontroller.extensions.external.tablet;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client of the FreeKiosk REST API on the wall tablet (see tablet/doc/freekiosk.md). A tablet asleep for hours
 * ignores requests for most of a minute, so every call is retried until {@link #retryDeadline}.
 */
public class FreeKioskClient implements TabletApi {
    static Logger log = LoggerFactory.getLogger(FreeKioskClient.class.getName());

    public static final Duration DEFAULT_RETRY_DEADLINE = Duration.ofSeconds(60);
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    static final long RETRY_PAUSE_MS = 2_000;
    static final long SCREEN_POLL_MS = 500;
    // values of battery.plugged while on a charger; "ac" seen on the wall charger
    private static final Set<String> PLUGGED_VALUES = Set.of("ac", "usb", "wireless", "dock");

    private final String baseUrl;
    private final String apiKey;
    private final Duration retryDeadline;
    private final HttpClient httpClient;

    /**
     * @param apiUrl e.g. http://tablet:8080
     * @param apiKey the X-Api-Key value, null when FreeKiosk has none set
     */
    public FreeKioskClient(String apiUrl, String apiKey, Duration retryDeadline) {
        this.baseUrl = parseUrl(apiUrl).toString().replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.retryDeadline = retryDeadline;
        httpClient = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
    }

    /**
     * @throws IllegalArgumentException when the text is not an http(s) URL with a host
     */
    public static URI parseUrl(String url) {
        try {
            URI uri = new URI(url.trim());
            String scheme = uri.getScheme();
            if (uri.getHost() != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                return uri;
            }
        } catch (URISyntaxException e) {
            // reported below
        }
        throw new IllegalArgumentException("Invalid URL '" + url + "', expected http://host:port");
    }

    @Override
    public Status status() throws TabletApiException {
        JsonObject data = call("GET", "/api/status", null);
        return new Status(
                isPlugged(member(data, "battery", "plugged")),
                isTrue(member(data, "screen", "on")),
                string(member(data, "webview", "currentUrl")));
    }

    @Override
    public void screenOn() throws TabletApiException {
        command("GET", "/api/screen/on", null);
    }

    @Override
    public void screenOff() throws TabletApiException {
        command("GET", "/api/screen/off", null);
    }

    /** 200 with FreeKiosk in front, 503 with another app in front or with the screen off. */
    @Override
    public boolean isInFront() throws TabletApiException {
        int code = send(request("GET", "/api/screenshot", null), HttpResponse.BodyHandlers.discarding()).statusCode();
        if (code == 200) {
            return true;
        }
        if (code == 503) {
            return false;
        }
        throw new TabletApiException("GET /api/screenshot: HTTP " + code);
    }

    @Override
    public boolean waitForInFront(Duration timeout) throws TabletApiException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!isInFront()) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            pause(SCREEN_POLL_MS);
        }
        return true;
    }

    @Override
    public void loadUrl(String url) throws TabletApiException {
        JsonObject body = new JsonObject();
        body.addProperty("url", url);
        command("POST", "/api/url", body.toString());
    }

    @Override
    public boolean waitForScreen(boolean on, Duration timeout) throws TabletApiException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            if (isTrue(call("GET", "/api/screen", null).get("on")) == on) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            pause(SCREEN_POLL_MS);
        }
    }

    /** A failed command still answers HTTP 200 with success true, so data.executed decides. */
    private void command(String method, String path, String body) throws TabletApiException {
        JsonObject data = call(method, path, body);
        if (!isTrue(data.get("executed"))) {
            throw new TabletApiException(method + " " + path + ": not executed: " + data.get("error"));
        }
    }

    private JsonObject call(String method, String path, String body) throws TabletApiException {
        HttpResponse<String> response = send(request(method, path, body), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new TabletApiException(method + " " + path + ": HTTP " + response.statusCode());
        }
        return parseData(method + " " + path, response.body());
    }

    static JsonObject parseData(String what, String body) throws TabletApiException {
        try {
            JsonObject payload = JsonParser.parseString(body).getAsJsonObject();
            if (!isTrue(payload.get("success"))) {
                throw new TabletApiException(what + ": " + body);
            }
            JsonElement data = payload.get("data");
            return (data != null && data.isJsonObject()) ? data.getAsJsonObject() : new JsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new TabletApiException(what + ": not JSON: " + body, e);
        }
    }

    private HttpRequest request(String method, String path, String body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(REQUEST_TIMEOUT);
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        if (apiKey != null) {
            builder.header("X-Api-Key", apiKey);
        }
        return builder.build();
    }

    /** Sends the request, repeating it while the tablet does not answer, until the retry deadline. */
    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws TabletApiException {
        String what = request.method() + " " + request.uri().getPath();
        long deadline = System.nanoTime() + retryDeadline.toNanos();
        int attempt = 0;
        while (true) {
            attempt++;
            try {
                return httpClient.send(request, handler);
            } catch (IOException e) {
                if (System.nanoTime() >= deadline) {
                    throw new TabletApiException(what + ": no answer after " + attempt + " attempts (" + e + ")", e);
                }
                log.debug("{}: no answer ({}), retrying", what, e.toString());
                pause(RETRY_PAUSE_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TabletApiException(what + ": interrupted", e);
            }
        }
    }

    private static void pause(long millis) throws TabletApiException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TabletApiException("interrupted", e);
        }
    }

    /** battery.plugged is the kind of charger ("ac") or something else when unplugged; a boolean is accepted too. */
    static boolean isPlugged(JsonElement value) {
        if (value == null || !value.isJsonPrimitive()) {
            return false;
        }
        JsonPrimitive p = value.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return p.getAsBoolean();
        }
        if (p.isNumber()) {
            return p.getAsInt() != 0;
        }
        return PLUGGED_VALUES.contains(p.getAsString().toLowerCase(Locale.ROOT));
    }

    private static boolean isTrue(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static JsonElement member(JsonObject data, String object, String field) {
        JsonElement o = data.get(object);
        return (o != null && o.isJsonObject()) ? o.getAsJsonObject().get(field) : null;
    }

    private static String string(JsonElement value) {
        return (value != null && value.isJsonPrimitive()) ? value.getAsString() : null;
    }
}
