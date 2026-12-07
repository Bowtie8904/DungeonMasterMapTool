package dmmt.online;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OnlineServerClientLogTest extends OnlineServerTestBase {

    private HttpResponse<String> clientLog(String cookie, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/client-log"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) request.header("Cookie", cookie);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void writesALoggedInPlayersWarningsToTheHostLogOnOneLine() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { lines.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(PlayerSessions.class.getName());
        logger.addHandler(handler);
        try {
            assertEquals(401, clientLog(null, "{\"level\":\"warn\",\"message\":\"nobody\"}").statusCode());
            String cookie = cookie();
            assertEquals(204, clientLog(cookie,
                    "{\"level\":\"error\",\"message\":\"boom\\nforged line\",\"page\":\"sheet\"}").statusCode());
            assertTrue(lines.stream().noneMatch(line -> line.contains("nobody")));
            assertTrue(lines.stream().anyMatch(line -> line.startsWith("Client error (Alice, sheet): ")
                    && line.endsWith("boom forged line")), lines.toString());
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    void logsTheButtonsAPlayerPressedByName() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { lines.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(PlayerSessions.class.getName());
        logger.addHandler(handler);
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + port + "/api/client-actions"))
                    .header("Cookie", cookie())
                    .POST(HttpRequest.BodyPublishers.ofString("{\"page\":\"sheet\",\"actions\":["
                            + "{\"label\":\"Spend Hope\",\"context\":\"Roll Agility\"},{\"label\":\"Close\"}]}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(204, response.statusCode());
            assertTrue(lines.contains("Alice pressed 'Spend Hope' in Roll Agility (sheet)"), lines.toString());
            assertTrue(lines.contains("Alice pressed 'Close' (sheet)"), lines.toString());
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    void refusesLinesBeyondThePerMinuteLimit() throws Exception {
        String cookie = cookie();
        for (int i = 0; i < PlayerSessions.CLIENT_LOG_LINES_PER_MINUTE; i++)
            assertEquals(204, clientLog(cookie, "{\"level\":\"warn\",\"message\":\"line " + i + "\"}").statusCode());
        assertEquals(429, clientLog(cookie, "{\"level\":\"warn\",\"message\":\"one too many\"}").statusCode());
    }
}
