import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.PasswordHasher;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Load test for Online Play: simulated players that log in to a running host and play like a busy table (token moves,
 * pings, drawings, chat, plain and duality rolls with their Hope rewards, HP/Stress/Hope changes, sheet saves), measuring
 * how long the host takes to answer. Run it through
 * {@code run-bots.ps1}, which puts the application's classes and dependencies on the class path.
 *
 * <ul>
 *   <li>{@code setup <source campaign id>} copies a campaign under {@code dmmap-campaigns} into a new throwaway
 *   campaign ("Load test - ...") in which every player's password is their name. The new campaign's id goes to
 *   {@code target/loadtest/campaign.properties}.</li>
 *   <li>{@code run [--url http://localhost:PORT] [--minutes 3] [--players N]} plays against the hosted load-test
 *   campaign and prints the round-trip times it saw. Every sheet note, drawing and token position a bot changes is
 *   put back when it stops. By default every player but the last is a bot, so that player can log in from a browser.</li>
 *   <li>{@code pad-history <messages>} grows the load-test campaign's chat history with older chat lines; run it while the
 *   campaign is not hosted.</li>
 * </ul>
 *
 * <p>Physical dice: each bot tells the host its page can throw ({@code diceReady}, as a hidden page, so the host prefers a
 * real visible page to stream the tray to the DM app) and answers each throw it rolled with random faces about
 * {@link #SETTLE_MS} after the throw message, roughly when real dice come to rest. A real browser page simulates the same
 * throws, so on the DM's tray a bot's dice can land on other faces than its roll card shows.
 */
public final class OnlineLoadBots {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** How long after a throw message a bot reports its faces (about how long real dice roll). */
    static final long SETTLE_MS = 2500;
    private static final java.util.concurrent.ScheduledExecutorService DICE =
            java.util.concurrent.Executors.newScheduledThreadPool(2, r -> {
                Thread thread = new Thread(r, "bot-dice");
                thread.setDaemon(true);
                return thread;
            });
    private static final Path PROPERTIES = Path.of("target", "loadtest", "campaign.properties");
    private static final Map<String, List<Long>> SAMPLES = new ConcurrentHashMap<>();
    private static final AtomicInteger ERRORS = new AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicBoolean sheetProblemShown = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean rewardProblemShown = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean trackProblemShown = new java.util.concurrent.atomic.AtomicBoolean();

    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && args[0].equals("setup")) setup(args[1], args.length >= 3 ? Path.of(args[2]) : Path.of("dmmap-campaigns"));
        else if (args.length >= 1 && args[0].equals("run")) run(args);
        else if (args.length >= 2 && args[0].equals("pad-history")) padHistory(Integer.parseInt(args[1]));
        else {
            System.err.println("Usage: setup <source campaign id> [campaigns dir] | run [--url URL] [--minutes N] [--players N]"
                    + " | pad-history <total messages>");
            System.exit(2);
        }
    }

    // ---- setup ----

    private static void setup(String sourceId, Path campaigns) throws IOException {
        Path source = campaigns.resolve(sourceId);
        if (!Files.isRegularFile(source.resolve("campaign.json"))) throw new IOException("No campaign at " + source);
        String id = UUID.randomUUID().toString();
        Path target = campaigns.resolve(id);
        try (var walk = Files.walk(source)) {
            for (Path from : (Iterable<Path>) walk::iterator) {
                Path rel = source.relativize(from);
                String name = rel.getFileName() == null ? "" : rel.getFileName().toString();
                if (name.equals("sheet-transfer.json") || name.endsWith(".tmp")) continue;
                Path to = target.resolve(rel.toString());
                if (Files.isDirectory(from)) Files.createDirectories(to);
                else Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        ObjectNode campaign = (ObjectNode) MAPPER.readTree(target.resolve("campaign.json").toFile());
        campaign.put("id", id);
        campaign.put("name", "Load test - " + campaign.path("name").asText());
        for (JsonNode player : campaign.path("players"))
            ((ObjectNode) player).put("passwordHash", PasswordHasher.hash(player.path("name").asText()));
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(target.resolve("campaign.json").toFile(), campaign);
        Properties props = new Properties();
        props.setProperty("campaignId", id);
        Files.createDirectories(PROPERTIES.getParent());
        try (var out = Files.newBufferedWriter(PROPERTIES)) {
            props.store(out, "Online load test campaign (throwaway; delete its folder under dmmap-campaigns when done)");
        }
        System.out.println("Created campaign '" + campaign.path("name").asText() + "' (" + id + ") with "
                + campaign.path("players").size() + " players and " + campaign.path("actors").size() + " actors.");
        System.out.println("Each player's password is their name.");
    }

    /**
     * The load-test campaign: from {@code target/loadtest/campaign.properties}, or, when a clean build removed that file, the
     * newest campaign under {@code dmmap-campaigns} whose name starts with "Load test - ".
     */
    private static Properties loadTestProperties() throws IOException {
        Properties props = new Properties();
        if (Files.isRegularFile(PROPERTIES)) {
            try (var in = Files.newBufferedReader(PROPERTIES)) {
                props.load(in);
            }
            return props;
        }
        Path newest = null;
        try (var folders = Files.list(Path.of("dmmap-campaigns"))) {
            for (Path folder : (Iterable<Path>) folders::iterator) {
                Path file = folder.resolve("campaign.json");
                if (!Files.isRegularFile(file) || !MAPPER.readTree(file.toFile()).path("name").asText().startsWith("Load test - "))
                    continue;
                if (newest == null || Files.getLastModifiedTime(file).compareTo(Files.getLastModifiedTime(newest.resolve("campaign.json"))) > 0)
                    newest = folder;
            }
        }
        if (newest == null) throw new IOException("No load-test campaign found; run setup first.");
        props.setProperty("campaignId", newest.getFileName().toString());
        return props;
    }

    // ---- pad-history ----

    /**
     * Grows the load-test campaign's chat history to {@code total} messages by adding older chat lines before the existing
     * ones, so a run measures roll-card updates (which rewrite the whole history file) at the size of a long campaign. Run
     * it while the campaign is not hosted.
     */
    private static void padHistory(int total) throws IOException {
        Properties props = loadTestProperties();
        Path folder = Path.of("dmmap-campaigns", props.getProperty("campaignId"));
        JsonNode campaign = MAPPER.readTree(folder.resolve("campaign.json").toFile());
        if (!campaign.path("name").asText().startsWith("Load test - "))
            throw new IllegalStateException("Not a load-test campaign: " + folder);
        Path history = folder.resolve("history.jsonl");
        List<String> lines = Files.isRegularFile(history) ? Files.readAllLines(history, StandardCharsets.UTF_8) : List.of();
        lines = lines.stream().filter(line -> !line.isBlank()).toList();
        int missing = total - lines.size();
        if (missing <= 0) {
            System.out.println("The history already has " + lines.size() + " messages.");
            return;
        }
        long firstId = Long.MAX_VALUE, firstTs = System.currentTimeMillis();
        for (String line : lines) {
            JsonNode entry = MAPPER.readTree(line);
            if (entry.path("id").isNumber()) firstId = Math.min(firstId, entry.path("id").asLong());
            if (entry.path("ts").isNumber()) firstTs = Math.min(firstTs, entry.path("ts").asLong());
        }
        if (firstId == Long.MAX_VALUE) firstId = firstTs;
        List<JsonNode> players = new ArrayList<>();
        campaign.path("players").forEach(players::add);
        List<String> padded = new ArrayList<>(total);
        for (int i = 0; i < missing; i++) {
            JsonNode player = players.get(i % players.size());
            ObjectNode entry = MAPPER.createObjectNode().put("id", firstId - missing + i).put("type", "chat")
                    .put("ts", firstTs - (long) (missing - i) * 1000).put("fromId", player.path("id").asText())
                    .put("from", player.path("name").asText())
                    // About as long as an average stored message (roll cards with breakdowns are larger than chat).
                    .put("text", "Padding message " + i + " so the history is as long as a campaign after months of play. "
                            + "The quick brown fox jumps over the lazy dog. ".repeat(10));
            padded.add(entry.toString());
        }
        padded.addAll(lines);
        Path temp = history.resolveSibling("history.jsonl.tmp");
        Files.write(temp, padded, StandardCharsets.UTF_8);
        Files.move(temp, history, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        System.out.printf(Locale.ROOT, "History now has %d messages (%.1f MB).%n", padded.size(), Files.size(history) / 1e6);
    }

    // ---- run ----

    private static void run(String[] args) throws Exception {
        String url = "http://localhost:8080";
        double minutes = 3;
        int players = -1;
        for (int i = 1; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "--url" -> url = args[i + 1].replaceAll("/+$", "");
                case "--minutes" -> minutes = Double.parseDouble(args[i + 1]);
                case "--players" -> players = Integer.parseInt(args[i + 1]);
                default -> throw new IllegalArgumentException("Unknown option " + args[i]);
            }
        }
        Properties props = loadTestProperties();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        JsonNode session = MAPPER.readTree(http.send(HttpRequest.newBuilder(URI.create(url + "/api/session")).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        if (!session.path("campaignName").asText().startsWith("Load test - "))
            throw new IllegalStateException("The host is hosting '" + session.path("campaignName").asText()
                    + "', not the load-test campaign. Host the 'Load test - ...' campaign first.");
        // By default one player account stays free for a real browser page, which simulates and streams the dice. The
        // session lists only accounts nobody is logged in to: when one is missing, that page is already connected.
        int listed = session.path("players").size();
        Path campaignFile = Path.of("dmmap-campaigns", props.getProperty("campaignId"), "campaign.json");
        int all = Files.isRegularFile(campaignFile) ? MAPPER.readTree(campaignFile.toFile()).path("players").size() : listed;
        int count = players >= 0 ? players : listed < all ? listed : Math.max(1, listed - 1);
        List<Bot> bots = new ArrayList<>();
        for (JsonNode player : session.path("players")) {
            if (bots.size() >= count) {
                System.out.println("Left free for a browser page: " + player.path("name").asText());
                continue;
            }
            bots.add(new Bot(url, player.path("id").asText(), player.path("name").asText(), player.path("name").asText()));
        }
        System.out.printf(Locale.ROOT, "Starting %d bots against %s for %.1f minutes%n", bots.size(), url, minutes);
        for (Bot bot : bots) bot.connect();
        long end = System.currentTimeMillis() + (long) (minutes * 60_000);
        List<Thread> threads = new ArrayList<>();
        for (Bot bot : bots) {
            Thread thread = Thread.ofVirtual().start(() -> bot.play(end));
            threads.add(thread);
        }
        Thread burst = Thread.ofVirtual().start(() -> combatBursts(bots, end));
        long lastReport = System.currentTimeMillis();
        while (System.currentTimeMillis() < end) {
            Thread.sleep(1000);
            if (System.currentTimeMillis() - lastReport >= 30_000) {
                lastReport = System.currentTimeMillis();
                report("progress");
            }
        }
        for (Thread thread : threads) thread.join();
        burst.join();
        System.out.println("Cleaning up (sheet notes and tracks, drawings, token positions)...");
        for (Bot bot : bots) bot.cleanUp();
        report("final");
    }

    /** Every 30 seconds every bot rolls at once, like initiative or a Group Action. */
    private static void combatBursts(List<Bot> bots, long end) {
        try {
            while (System.currentTimeMillis() + 30_000 < end) {
                Thread.sleep(30_000);
                for (Bot bot : bots) bot.roll();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    static void sample(String name, long nanos) {
        SAMPLES.computeIfAbsent(name, key -> new CopyOnWriteArrayList<>()).add(nanos);
    }

    private static void report(String title) {
        System.out.printf(Locale.ROOT, "%n== %s: round trips seen by the bots (ms) ==%n", title);
        System.out.printf(Locale.ROOT, "%-28s %7s %7s %7s %7s %7s%n", "action", "count", "p50", "p95", "max", "lost");
        for (var entry : new java.util.TreeMap<>(SAMPLES).entrySet()) {
            List<Long> values = new ArrayList<>(entry.getValue());
            values.sort(null);
            long lost = values.stream().filter(v -> v < 0).count();
            values.removeIf(v -> v < 0);
            if (values.isEmpty()) {
                System.out.printf(Locale.ROOT, "%-28s %7d %7s %7s %7s %7d%n", entry.getKey(), 0, "-", "-", "-", lost);
                continue;
            }
            System.out.printf(Locale.ROOT, "%-28s %7d %7d %7d %7d %7d%n", entry.getKey(), values.size(),
                    values.get(values.size() / 2) / 1_000_000, values.get((int) (values.size() * 0.95)) / 1_000_000,
                    values.getLast() / 1_000_000, lost);
        }
        System.out.println("errors reported by the host: " + ERRORS.get());
    }

    /** One simulated player: a login, a game socket, and the things that player changed (to put back). */
    private static final class Bot implements WebSocket.Listener {
        private final String url;
        private final String playerId;
        private final String name;
        private final String password;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        private final Map<String, long[]> pendingCommands = new ConcurrentHashMap<>();
        private final Map<String, String> commandNames = new ConcurrentHashMap<>();
        private final List<Long> pendingRolls = new CopyOnWriteArrayList<>();
        private final List<Long> pendingChats = new CopyOnWriteArrayList<>();
        private final Map<String, double[]> tokenStart = new ConcurrentHashMap<>();
        private final Map<String, double[]> tokenNow = new ConcurrentHashMap<>();
        private final List<String> drawings = new CopyOnWriteArrayList<>();
        private final Map<String, String> originalNotes = new ConcurrentHashMap<>();
        private final Map<String, ObjectNode> originalTracks = new ConcurrentHashMap<>();
        private final List<String> actorIds = new CopyOnWriteArrayList<>();
        private final AtomicLong commandNumber = new AtomicLong();
        private final StringBuilder partial = new StringBuilder();
        private volatile String mapId;
        private volatile String levelId;
        private volatile double cell = 70;
        private volatile String cookie;
        private volatile WebSocket socket;

        Bot(String url, String playerId, String name, String password) {
            this.url = url;
            this.playerId = playerId;
            this.name = name;
            this.password = password;
        }

        void connect() throws Exception {
            ObjectNode body = MAPPER.createObjectNode().put("playerId", playerId).put("password", password);
            var response = http.send(HttpRequest.newBuilder(URI.create(url + "/api/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException(name + ": login failed (" + response.statusCode() + ")");
            String setCookie = response.headers().firstValue("Set-Cookie").orElseThrow();
            cookie = setCookie.substring(0, setCookie.indexOf(';'));
            socket = http.newWebSocketBuilder().header("Cookie", cookie)
                    .buildAsync(URI.create(url.replaceFirst("^http", "ws") + "/ws"), this).get(10, TimeUnit.SECONDS);
            send(MAPPER.createObjectNode().put("type", "diceReady").put("ready", true).put("visible", false));
            System.out.println(name + " connected");
        }

        // ---- incoming ----

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                try {
                    onMessage(MAPPER.readTree(text));
                } catch (IOException | RuntimeException e) {
                    System.err.println(name + ": unreadable message: " + e);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            System.err.println(name + ": socket closed " + statusCode + " " + reason);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            System.err.println(name + ": socket error " + error);
        }

        private void onMessage(JsonNode msg) {
            long now = System.nanoTime();
            switch (msg.path("type").asText()) {
                case "ping" -> send(MAPPER.createObjectNode().put("type", "pong").put("id", msg.path("id").asLong()));
                case "snapshot" -> onSnapshot(msg.path("state"));
                case "ack", "reject" -> {
                    long[] sent = pendingCommands.remove(msg.path("cmdId").asText());
                    String command = commandNames.remove(msg.path("cmdId").asText());
                    if (sent != null) sample(command + ("reject".equals(msg.path("type").asText()) ? " (rejected)" : ""), now - sent[0]);
                }
                case "diceThrow" -> onThrow(msg, now);
                case "roll" -> {
                    if (!playerId.equals(msg.path("fromId").asText())) return;
                    if (!pendingRolls.isEmpty()) sample("roll -> card", now - pendingRolls.removeFirst());
                    // A Hope or critical duality result: claim its reward, as the roll card's button does.
                    if ("duality".equals(msg.path("kind").asText()) && msg.path("rewardClaimed").isBoolean()
                            && !msg.path("rewardClaimed").asBoolean()
                            && msg.path("rolls").path(0).asInt() >= msg.path("rolls").path(1).asInt()) {
                        String actorId = msg.path("actorId").asText();
                        long id = msg.path("id").asLong();
                        long ts = msg.path("ts").asLong();
                        Thread.ofVirtual().start(() -> claimReward(actorId, id, ts));
                    }
                }
                case "chat" -> {
                    if (playerId.equals(msg.path("fromId").asText()) && !pendingChats.isEmpty())
                        sample("chat -> message", now - pendingChats.removeFirst());
                }
                case "error" -> {
                    ERRORS.incrementAndGet();
                    System.err.println(name + ": host error: " + msg.path("message").asText());
                }
                default -> { }
            }
        }

        /** Answers a throw this bot rolled with random faces once its dice would have settled. */
        private void onThrow(JsonNode msg, long now) {
            if (!playerId.equals(msg.path("rollerId").asText())) return;
            if (!pendingRolls.isEmpty()) sample("roll -> throw starts", now - pendingRolls.getFirst());
            ArrayNode values = MAPPER.createArrayNode();
            for (JsonNode die : msg.path("dice")) values.add(1 + ThreadLocalRandom.current().nextInt(Math.max(1, die.path("sides").asInt(6))));
            ObjectNode result = MAPPER.createObjectNode().put("type", "diceResult").put("throwId", msg.path("throwId").asText());
            result.set("values", values);
            DICE.schedule(() -> send(result), SETTLE_MS + ThreadLocalRandom.current().nextLong(500), TimeUnit.MILLISECONDS);
        }

        private void onSnapshot(JsonNode state) {
            mapId = state.path("mapId").asText();
            levelId = state.path("levelId").asText();
            double size = state.path("grid").path("pixelsPerCell").asDouble(0);
            if (size > 0) cell = size;
            tokenNow.clear();
            for (JsonNode token : state.path("tokens")) {
                boolean mine = false;
                for (JsonNode by : token.path("controlledBy")) mine |= playerId.equals(by.asText());
                if (!mine) continue;
                String id = token.path("id").asText();
                double[] at = {token.path("x").asDouble(), token.path("y").asDouble()};
                tokenStart.putIfAbsent(id, at.clone());
                tokenNow.put(id, at);
            }
            for (JsonNode actor : state.path("actors")) {
                String id = actor.path("id").asText();
                if (playerId.equals(actor.path("ownerId").asText()) && !actorIds.contains(id)) actorIds.add(id);
            }
        }

        // ---- outgoing ----

        private synchronized void send(ObjectNode msg) {
            try {
                socket.sendText(msg.toString(), true).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                System.err.println(name + ": send failed: " + e);
            }
        }

        private void command(String label, ObjectNode msg) {
            String cmdId = playerId.substring(0, 6) + "-" + commandNumber.incrementAndGet();
            // "type" first, as the browser sends it.
            ObjectNode out = MAPPER.createObjectNode().put("type", "command").put("cmdId", cmdId);
            out.setAll(msg);
            commandNames.put(cmdId, label);
            pendingCommands.put(cmdId, new long[]{System.nanoTime()});
            send(out);
        }

        void play(long end) {
            var random = ThreadLocalRandom.current();
            long nextMove = now() + random.nextLong(1000, 4000);
            long nextPing = now() + random.nextLong(3000, 9000);
            long nextRoll = now() + random.nextLong(5000, 15000);
            long nextChat = now() + random.nextLong(5000, 20000);
            long nextSheet = now() + random.nextLong(10000, 25000);
            long nextDrawing = now() + random.nextLong(10000, 30000);
            long nextTrack = now() + random.nextLong(4000, 12000);
            try {
                while (now() < end) {
                    long t = now();
                    if (t >= nextMove) { moveToken(); nextMove = t + random.nextLong(1500, 5000); }
                    if (t >= nextPing) { ping(); nextPing = t + random.nextLong(6000, 15000); }
                    if (t >= nextRoll) { roll(); nextRoll = t + random.nextLong(10000, 25000); }
                    if (t >= nextChat) { chat(); nextChat = t + random.nextLong(10000, 30000); }
                    if (t >= nextSheet) { saveSheet(); nextSheet = t + random.nextLong(15000, 40000); }
                    if (t >= nextDrawing) { drawing(); nextDrawing = t + random.nextLong(20000, 45000); }
                    if (t >= nextTrack) { adjustTrack(); nextTrack = t + random.nextLong(8000, 20000); }
                    Thread.sleep(100);
                }
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            for (var entry : pendingCommands.entrySet()) sample(commandNames.getOrDefault(entry.getKey(), "?"), -1);
        }

        private static long now() {
            return System.currentTimeMillis();
        }

        private void moveToken() {
            if (tokenNow.isEmpty() || mapId == null) return;
            var entry = new ArrayList<>(tokenNow.entrySet()).get(ThreadLocalRandom.current().nextInt(tokenNow.size()));
            double[] start = tokenStart.get(entry.getKey());
            double[] at = entry.getValue();
            // A step of one cell, staying within two cells of where the token started.
            double dx = cell * (ThreadLocalRandom.current().nextInt(3) - 1);
            double dy = cell * (ThreadLocalRandom.current().nextInt(3) - 1);
            double x = Math.abs(at[0] + dx - start[0]) > 2 * cell ? start[0] : at[0] + dx;
            double y = Math.abs(at[1] + dy - start[1]) > 2 * cell ? start[1] : at[1] + dy;
            at[0] = x;
            at[1] = y;
            command("moveToken", MAPPER.createObjectNode().put("kind", "moveToken").put("tokenId", entry.getKey())
                    .put("x", x).put("y", y).put("mapKey", mapId + "/" + levelId));
        }

        private void ping() {
            if (mapId == null) return;
            double[] at = tokenNow.values().stream().findFirst().orElse(new double[]{cell * 5, cell * 5});
            command("mapPing", MAPPER.createObjectNode().put("kind", "mapPing").put("x", at[0] + cell).put("y", at[1])
                    .put("mapId", mapId).put("levelId", levelId));
        }

        /** Most rolls are a character's duality roll (Hope and Fear dice); the rest are plain dice in chat. */
        void roll() {
            pendingRolls.add(System.nanoTime());
            if (actorIds.isEmpty() || ThreadLocalRandom.current().nextInt(10) >= 6) {
                send(MAPPER.createObjectNode().put("type", "roll").put("expression", "2d12+1"));
                return;
            }
            String actorId = actorIds.get(ThreadLocalRandom.current().nextInt(actorIds.size()));
            send(MAPPER.createObjectNode().put("type", "roll").put("kind", "duality").put("actorId", actorId)
                    .put("expression", "2d12+1").put("label", "Load test roll"));
        }

        private void claimReward(String actorId, long id, long ts) {
            try {
                ObjectNode body = MAPPER.createObjectNode().put("actorId", actorId);
                body.putObject("roll").put("id", id).put("ts", ts);
                long begun = System.nanoTime();
                var response = http.send(HttpRequest.newBuilder(URI.create(url + "/api/roll-reward")).header("Cookie", cookie)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
                sample("roll reward" + (response.statusCode() == 200 ? "" : " (" + response.statusCode() + ")"), System.nanoTime() - begun);
                if (response.statusCode() != 200 && rewardProblemShown.compareAndSet(false, true))
                    System.err.println(name + ": roll reward -> " + response.statusCode() + " " + response.body());
            } catch (IOException e) {
                System.err.println(name + ": roll reward failed: " + e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private static final List<String> TRACKS = List.of("hp", "stress", "hope");

        /**
         * Marks or clears one HP, Stress or Hope as the sheet's autosave sends it: a compact patch of that track, versioned.
         * Each track stays within its slots; {@link #cleanUp} puts the tracks back as they were.
         */
        private void adjustTrack() {
            if (actorIds.isEmpty()) return;
            String actorId = actorIds.get(ThreadLocalRandom.current().nextInt(actorIds.size()));
            try {
                JsonNode state = getSheet(actorId);
                if (state == null || !(state.path("sheet") instanceof ObjectNode sheet)) return;
                ObjectNode saved = MAPPER.createObjectNode();
                for (String track : TRACKS) if (sheet.path(track).isObject()) saved.set(track, sheet.get(track).deepCopy());
                originalTracks.putIfAbsent(actorId, saved);
                String track = TRACKS.get(ThreadLocalRandom.current().nextInt(TRACKS.size()));
                if (!(sheet.path(track) instanceof ObjectNode value)) return;
                int slots = value.path("slots").asInt(0);
                int on = value.path("on").asInt(0);
                if (slots <= 0) return;
                int next = on == 0 ? 1 : on >= slots ? on - 1 : on + (ThreadLocalRandom.current().nextBoolean() ? 1 : -1);
                ObjectNode changed = value.deepCopy().put("on", next);
                long begun = System.nanoTime();
                int status = patchSheet(actorId, state.path("version").asText(), Map.of(track, changed));
                sample("track change (" + track + ")" + (status == 200 ? "" : " (" + status + ")"), System.nanoTime() - begun);
            } catch (IOException e) {
                System.err.println(name + ": track change failed: " + e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private JsonNode getSheet(String actorId) throws IOException, InterruptedException {
            long begun = System.nanoTime();
            var got = http.send(HttpRequest.newBuilder(URI.create(url + "/api/sheet/" + actorId)).header("Cookie", cookie).build(),
                    HttpResponse.BodyHandlers.ofString());
            sample("sheet GET" + (got.statusCode() == 200 ? "" : " (" + got.statusCode() + ")"), System.nanoTime() - begun);
            return got.statusCode() == 200 ? MAPPER.readTree(got.body()) : null;
        }

        /** Saves changed top-level sheet fields as a compact patch (what the sheet's autosave sends); returns the status. */
        private int patchSheet(String actorId, String version, Map<String, JsonNode> fields) throws IOException, InterruptedException {
            ObjectNode patch = MAPPER.createObjectNode();
            ObjectNode changed = patch.putObject("fields");
            fields.forEach(changed::set);
            patch.putArray("removed");
            var put = http.send(HttpRequest.newBuilder(URI.create(url + "/api/sheet/" + actorId)).header("Cookie", cookie)
                    .header("Content-Type", "application/json").header("If-Match", version).header("X-DMMT-Sheet-Patch", "1")
                    .PUT(HttpRequest.BodyPublishers.ofString(patch.toString(), StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (put.statusCode() != 200 && trackProblemShown.compareAndSet(false, true))
                System.err.println(name + ": sheet patch -> " + put.statusCode() + " " + put.body());
            return put.statusCode();
        }

        private void chat() {
            pendingChats.add(System.nanoTime());
            send(MAPPER.createObjectNode().put("type", "chat").put("text", "Load test message " + commandNumber.incrementAndGet()));
        }

        private void drawing() {
            if (mapId == null) return;
            if (!drawings.isEmpty()) {
                String id = drawings.removeFirst();
                command("drawing delete", MAPPER.createObjectNode().put("kind", "drawing").put("action", "delete").put("id", id)
                        .put("mapId", mapId).put("levelId", levelId));
                return;
            }
            String id = "loadtest-" + UUID.randomUUID();
            double[] at = tokenNow.values().stream().findFirst().orElse(new double[]{cell * 5, cell * 5});
            ObjectNode shape = MAPPER.createObjectNode().put("type", "line").put("color", "#ff00ff").put("x", 0).put("y", 0)
                    .put("width", 0).put("height", 0).put("radius", 0).put("strokeWidth", 4).put("alpha", 1);
            ArrayNode points = shape.putArray("points");
            points.add(at[0]).add(at[1]).add(at[0] + 2 * cell).add(at[1] + cell);
            ObjectNode msg = MAPPER.createObjectNode().put("kind", "drawing").put("action", "create").put("id", id)
                    .put("mapId", mapId).put("levelId", levelId);
            msg.set("shape", shape);
            drawings.add(id);
            command("drawing create", msg);
        }

        private void saveSheet() {
            if (actorIds.isEmpty()) return;
            String actorId = actorIds.get(ThreadLocalRandom.current().nextInt(actorIds.size()));
            try {
                long begun = System.nanoTime();
                var got = http.send(HttpRequest.newBuilder(URI.create(url + "/api/sheet/" + actorId)).header("Cookie", cookie).build(),
                        HttpResponse.BodyHandlers.ofString());
                sample("sheet GET" + (got.statusCode() == 200 ? "" : " (" + got.statusCode() + ")"), System.nanoTime() - begun);
                if (got.statusCode() != 200) {
                    if (sheetProblemShown.compareAndSet(false, true))
                        System.err.println(name + ": sheet GET -> " + got.statusCode() + " " + got.body());
                    return;
                }
                JsonNode state = MAPPER.readTree(got.body());
                if (!(state.path("sheet") instanceof ObjectNode sheet)) return;
                originalNotes.putIfAbsent(actorId, sheet.path("notes").asText(""));
                sheet.put("notes", originalNotes.get(actorId) + " [load test " + commandNumber.incrementAndGet() + "]");
                long saving = System.nanoTime();
                var put = http.send(HttpRequest.newBuilder(URI.create(url + "/api/sheet/" + actorId)).header("Cookie", cookie)
                        .header("Content-Type", "application/json").header("If-Match", state.path("version").asText())
                        .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString(), StandardCharsets.UTF_8)).build(),
                        HttpResponse.BodyHandlers.ofString());
                sample("sheet PUT" + (put.statusCode() == 200 ? "" : " (" + put.statusCode() + ")"), System.nanoTime() - saving);
            } catch (IOException e) {
                System.err.println(name + ": sheet save failed: " + e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        void cleanUp() {
            try {
                for (String id : drawings)
                    command("drawing delete", MAPPER.createObjectNode().put("kind", "drawing").put("action", "delete").put("id", id)
                            .put("mapId", mapId).put("levelId", levelId));
                for (var entry : tokenStart.entrySet())
                    command("moveToken", MAPPER.createObjectNode().put("kind", "moveToken").put("tokenId", entry.getKey())
                            .put("x", entry.getValue()[0]).put("y", entry.getValue()[1]).put("mapKey", mapId + "/" + levelId));
                for (var entry : originalNotes.entrySet()) restoreNotes(entry.getKey(), entry.getValue());
                for (var entry : originalTracks.entrySet()) {
                    JsonNode state = getSheet(entry.getKey());
                    if (state == null) continue;
                    Map<String, JsonNode> fields = new java.util.LinkedHashMap<>();
                    entry.getValue().fields().forEachRemaining(field -> fields.put(field.getKey(), field.getValue()));
                    patchSheet(entry.getKey(), state.path("version").asText(), fields);
                }
                Thread.sleep(1500);
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
                http.send(HttpRequest.newBuilder(URI.create(url + "/api/logout")).header("Cookie", cookie)
                        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            } catch (Exception e) {
                System.err.println(name + ": clean-up failed: " + e);
            }
        }

        private void restoreNotes(String actorId, String notes) throws IOException, InterruptedException {
            var got = http.send(HttpRequest.newBuilder(URI.create(url + "/api/sheet/" + actorId)).header("Cookie", cookie).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode state = MAPPER.readTree(got.body());
            if (!(state.path("sheet") instanceof ObjectNode sheet)) return;
            sheet.put("notes", notes);
            http.send(HttpRequest.newBuilder(URI.create(url + "/api/sheet/" + actorId)).header("Cookie", cookie)
                    .header("Content-Type", "application/json").header("If-Match", state.path("version").asText())
                    .PUT(HttpRequest.BodyPublishers.ofString(sheet.toString(), StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.discarding());
        }
    }
}
