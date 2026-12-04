package dmmt.testkit;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * A WebSocket listener that parses every text message as JSON. {@link #messages} is the queue that {@link #next} consumes;
 * {@link #all} keeps every message in arrival order. Waits return as soon as the message arrives, so the deadline
 * ({@link #DEADLINE}) only matters for a failing test and is generous for machines under load.
 */
public class WsInbox implements WebSocket.Listener {
    /** How long {@link #next} and {@link #find} wait for a message. */
    public static final Duration DEADLINE = Duration.ofSeconds(30);

    /** Messages not yet consumed by {@link #next}. */
    public final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();
    /** Every message received, in order. */
    public final List<JsonNode> all = new CopyOnWriteArrayList<>();
    /** Completes with the close status code, or -1 on an error. */
    public final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final StringBuilder buffer = new StringBuilder();

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        buffer.append(data);
        if (last) {
            JsonNode node = Json.json(buffer.toString());
            messages.add(node);
            all.add(node);
            buffer.setLength(0);
        }
        webSocket.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        closed.complete(statusCode);
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        closed.complete(-1);
    }

    /** The next message of {@code type}, consuming (and dropping) the messages before it. */
    public JsonNode next(String type) throws InterruptedException {
        return next(type, node -> true, "No " + type + " message");
    }

    /** The next message of {@code type} that matches, consuming (and dropping) the messages before it. */
    public JsonNode next(String type, Predicate<JsonNode> match, String failure) throws InterruptedException {
        long end = System.nanoTime() + DEADLINE.toNanos();
        while (System.nanoTime() < end) {
            JsonNode node = messages.poll(200, TimeUnit.MILLISECONDS);
            if (node != null && type.equals(node.path("type").asText()) && match.test(node)) return node;
        }
        throw new AssertionError(failure);
    }

    /** A matching message received at any time (also one {@link #next} dropped), waiting for it if needed. */
    public JsonNode find(String type, Predicate<JsonNode> match) throws InterruptedException {
        long end = System.nanoTime() + DEADLINE.toNanos();
        while (System.nanoTime() < end) {
            for (JsonNode node : all) if (type.equals(node.path("type").asText()) && match.test(node)) return node;
            Thread.sleep(10);
        }
        throw new AssertionError("No matching " + type + " message");
    }
}
