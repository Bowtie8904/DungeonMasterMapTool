package dmmt.testkit;

import dmmt.online.AssetRegistry;
import dmmt.online.Campaign;
import dmmt.online.CampaignStore;
import dmmt.online.OnlineSessionServer;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A started {@link OnlineSessionServer} for a test, with an HTTP client for its routes: player login, session cookies and
 * WebSocket connections. Every player the test logs in must have the password {@link #PASSWORD}.
 */
public final class OnlineServerHarness {
    /** The password tests give their players. */
    public static final String PASSWORD = "secret";

    private final OnlineSessionServer server;
    private final String address;
    private final HttpClient http = HttpClient.newHttpClient();

    /**
     * Starts a server for {@code campaign} with room for {@code maxPlayers}, its asset cache under {@code temp}. Pass port 0
     * for any free port, or {@link #freePort()} when the test restarts the server and expects the same port again.
     */
    public OnlineServerHarness(Path temp, CampaignStore store, Campaign campaign, int port, int maxPlayers, String address,
                               OnlineSessionServer.Host host) {
        OnlineSessionServer.Config config = new OnlineSessionServer.Config(port, "Game", maxPlayers, 65536, 50, 100, 3, 60);
        this.server = new OnlineSessionServer(config, campaign, store, new AssetRegistry(temp.resolve("cache"), 2048, store), host);
        this.address = address;
        server.start();
    }

    /** A port that is free now; the server keeps it across stop and start. */
    public static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    public OnlineSessionServer server() {
        return server;
    }

    public int port() {
        return server.port();
    }

    public HttpClient http() {
        return http;
    }

    /** {@code http://address:port} followed by {@code path}. */
    public URI uri(String path) {
        return URI.create("http://" + address + ":" + port() + path);
    }

    public void stop() {
        server.stop();
    }

    public HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** {@code GET path} with optional header name/value pairs. */
    public HttpResponse<String> get(String path, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        if (headers.length > 0) builder.headers(headers);
        return send(builder.build());
    }

    /** {@code POST /api/login} for a player. */
    public HttpResponse<String> login(String playerId, String password) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(uri("/api/login"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"playerId\":\"" + playerId + "\",\"password\":\"" + password + "\"}"))
                .build());
    }

    /** Logs a player in with {@link #PASSWORD} and returns the HttpOnly session cookie ({@code name=value}). */
    public String cookie(String playerId) throws IOException, InterruptedException {
        HttpResponse<String> response = login(playerId, PASSWORD);
        assertEquals(200, response.statusCode(), response.body());
        String header = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(header.contains("HttpOnly"));
        return header.substring(0, header.indexOf(';'));
    }

    /** A player's WebSocket with the session cookie. */
    public WebSocket connect(String cookie, WsInbox inbox) {
        return http.newWebSocketBuilder().header("Cookie", cookie)
                .buildAsync(URI.create("ws://" + address + ":" + port() + "/ws"), inbox).orTimeout(5, TimeUnit.SECONDS).join();
    }

    /** The DM chat page's WebSocket with its grant token. */
    public WebSocket connectDmChat(String token, WsInbox inbox) {
        return http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://" + address + ":" + port() + "/ws?dm-chat=" + token), inbox)
                .orTimeout(5, TimeUnit.SECONDS).join();
    }
}
