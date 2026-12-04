package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.MitigationRules;
import dmmt.online.automation.SourceAutomation;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The Online Play host: HTTP login, asset and sheet endpoints plus the WebSocket game channel (protocol 3.41.4).
 * It never touches JavaFX; the application feeds it states with {@link #publish} and answers moves through
 * {@link Host}.
 */
public final class OnlineSessionServer {
    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(OnlineSessionServer.class.getName());
    public record Config(int port, String sessionName, int maxPlayers, int maxMessageBytes, int changeLogSize,
                         int maxDice, int loginMaxFailures, int loginLockoutSeconds) {
    }

    /** {@code x}/{@code y} are the token's authoritative position on rejection (NaN when unknown). */
    public record MoveResult(boolean ok, String reason, double x, double y) {
        public static MoveResult accepted() {
            return new MoveResult(true, null, Double.NaN, Double.NaN);
        }

        public static MoveResult rejected(String reason) {
            return new MoveResult(false, reason, Double.NaN, Double.NaN);
        }

        public static MoveResult rejected(String reason, double x, double y) {
            return new MoveResult(false, reason, x, y);
        }
    }

    /** Callbacks into the application; may be invoked from server threads. */
    public interface Host {
        default boolean supportsMapPings() { return false; }

        default CompletableFuture<MoveResult> mapPing(String playerId, String mapId, String levelId, double x, double y) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Map pings are unavailable on this host"));
        }

        default boolean supportsDrawing() { return false; }
        default boolean supportsTokenRotation() { return false; }
        default boolean supportsPortalControls() { return false; }

        default CompletableFuture<MoveResult> togglePortal(String playerId, String id, String mapId, String levelId) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Portal controls are unavailable on this host"));
        }

        default CompletableFuture<MoveResult> rotateToken(String playerId, String tokenId, String mapId,
                                                           String levelId, double rotationDeg) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Token rotation is unavailable on this host"));
        }

        default boolean supportsTokenConditions() { return false; }

        default CompletableFuture<MoveResult> setTokenCondition(String playerId, String tokenId, String mapId,
                                                                 String levelId, String type, String name,
                                                                 String conditionId, String iconId, boolean enabled) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Token conditions are unavailable on this host"));
        }

        default void measurementsChanged() { }

        /** Folder with the Daggerheart compendium JSON files (docs/DAGGERHEART_DATA.md); null disables it. */
        default java.nio.file.Path compendiumDirectory() { return null; }

        default CompletableFuture<MoveResult> editDrawing(String playerId, JsonNode command) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Drawing is unavailable on this host"));
        }
        /** Validates and applies a move on the application thread. */
        CompletableFuture<MoveResult> moveToken(String playerId, String tokenId, double x, double y);

        /** The map key is captured before a move is dispatched to the application thread. */
        default CompletableFuture<MoveResult> moveToken(String playerId, String tokenId, double x, double y,
                                                        String mapKey) {
            return moveToken(playerId, tokenId, x, y);
        }

        void rosterChanged();

        void campaignChanged(Campaign campaign);

        /** A chat, roll or deletion event that reached the DM (public or whispered to/from the DM). */
        void dmMessage(JsonNode message);

        /** The stock of transfer offers made by this actor may have changed; may run on a server thread. */
        default void cardStockChanged(String actorId) { }
        default void actorSheetChanged(String actorId) { }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> DIFF_CATEGORIES = List.of("images", "walls", "doors", "lights", "lighting",
            "weather", "dmFog", "fogGrid", "actors", "grid", "overlays", "texts", "view", "pings", "indoor",
            "effectTextures", "penWidthCells", "fear", "countdowns");
    private static final int MAX_FOG_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CHAT_CHARS = 1000;

    private final Config config;
    private final CampaignStore store;
    private final HostCatalog hostCatalog = new HostCatalog();
    private final ThreadLocal<SheetOperation> sheetOperation = new ThreadLocal<>();
    private volatile SheetDiagnostics lastSheetDiagnostics = new SheetDiagnostics(0, 0, 0);

    record SheetDiagnostics(int hydrations, int hydrationCacheHits, int normalizations) { }

    SheetDiagnostics sheetDiagnostics() {
        return lastSheetDiagnostics;
    }

    HostCatalog.Diagnostics catalogDiagnostics() {
        return hostCatalog.diagnostics();
    }

    private static final class SheetOperation {
        HostCatalog.Snapshot catalogs;
        final Map<String, HydratedSheet> sheets = new java.util.HashMap<>();
        int hydrations;
        int hydrationCacheHits;
        int normalizations;
    }

    private record HydratedSheet(String stored, ObjectNode sheet) { }

    private void withSheetOperation(Context ctx, io.javalin.http.Handler handler) throws Exception {
        sheetOperation.set(new SheetOperation());
        try {
            handler.handle(ctx);
        } finally {
            SheetOperation operation = sheetOperation.get();
            if (operation != null) lastSheetDiagnostics = new SheetDiagnostics(operation.hydrations,
                    operation.hydrationCacheHits, operation.normalizations);
            sheetOperation.remove();
        }
    }

    private HostCatalog.Snapshot catalogs() throws IOException {
        SheetOperation operation = sheetOperation.get();
        if (operation == null) return hostCatalog.snapshot(host.compendiumDirectory());
        if (operation.catalogs == null) operation.catalogs = hostCatalog.snapshot(host.compendiumDirectory());
        return operation.catalogs;
    }
    private final CampaignNotes notes;
    private final Object handoutsLock = new Object();
    private CampaignHandouts handouts;
    private final AssetRegistry assets;
    private final Host host;
    private final LoginRateLimiter limiter;
    /** Task TX2c: the hosting session's texts, read once when hosting starts (TextCatalog.current while it hosts, GET /api/texts). */
    private volatile TextCatalog texts;
    private final SecureRandom secureRandom = new SecureRandom();
    private final String dmCompendiumToken = java.util.UUID.randomUUID() + "-" + java.util.UUID.randomUUID();
    private String sessionId = java.util.UUID.randomUUID().toString();
    private final Random diceRandom = new Random();
    private final Map<String, String> sessions = new ConcurrentHashMap<>();
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final ChatActionReports chatActions = new ChatActionReports();
    private final Map<String, LoginClaim> loginClaims = new java.util.HashMap<>();
    private final Set<String> sessionRolls = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, ObjectNode> invisibilityRolls = new java.util.LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ObjectNode> eldest) {
            return size() > 512;
        }
    };

    private record LoginClaim(String token, long expiresAt) {
    }

    static final long LOGIN_RESERVATION_MILLIS = 30_000;
    /** How long an unconnected login keeps its player reserved; tests shorten it instead of waiting the full time. */
    volatile long loginReservationMillis = LOGIN_RESERVATION_MILLIS;

    /** Published state of one map; players assigned to the same map share its sequence, delta log and measurements. */
    private static final class MapChannel {
        final String key;
        ObjectNode current;
        long seq;
        final Deque<long[]> logSeqs = new ArrayDeque<>();
        final Deque<String> logJson = new ArrayDeque<>();
        final Map<String, OnlineMeasurement> measurements = new java.util.LinkedHashMap<>();

        MapChannel(String key, ObjectNode state, long seq) {
            this.key = key;
            this.current = state;
            this.seq = seq;
        }
    }

    private volatile Campaign campaign;
    private volatile boolean paused;
    private volatile String audioJson;
    private Javalin app;
    /** Serializes {@link #start()} and {@link #stop()}; taken before the server's own monitor. */
    private final Object lifecycle = new Object();
    private final Map<String, MapChannel> channels = new java.util.LinkedHashMap<>();
    /** Explicit player map assignments; players without one (or whose map is not published) use {@link #defaultMapKey}. */
    private final Map<String, String> playerMapKeys = new java.util.HashMap<>();
    private String defaultMapKey;
    /** The DM's open map; DM measurement edits target its channel. */
    private String dmMapKey;
    /** Highest sequence number handed out so far; new channels continue above it. */
    private long seqHigh;
    private long chatId;
    private final Map<String, JsonNode> sharedCards = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, JsonNode> eldest) {
            return size() > 512;
        }
    };
    private static final int OUTBOX_MAX_MESSAGES = 512;
    private static final long OUTBOX_MAX_BYTES = 8L * 1024 * 1024;
    private final Map<String, OnlineOutbox> outboxes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> publishedRosterPing = new java.util.HashMap<>();
    private volatile java.util.concurrent.ExecutorService sendExecutor;
    private static final class Client {
        final WsContext ctx;
        final String playerId;
        final String playerName;
        String dmActorId;
        String dmToken;
        boolean fullSheets;
        volatile long pingId;
        volatile long pingSentNanos;
        /** Last measured round trip in milliseconds; -1 until the first pong. */
        volatile long rttMs = -1;

        Client(WsContext ctx, String playerId, String playerName) {
            this.ctx = ctx;
            this.playerId = playerId;
            this.playerName = playerName;
        }
    }

    private record DmSheetGrant(String actorId, String ownerId) { }
    private final Map<String, DmSheetGrant> dmSheetGrants = new java.util.concurrent.ConcurrentHashMap<>();

    public synchronized String dmSheetUrl(String actorId) {
        Campaign.Actor actor = campaign == null ? null : campaign.actor(actorId);
        if (!isRunning() || actor == null || campaign.player(actor.getOwnerId()) == null)
            throw new IllegalArgumentException("Start hosting this actor's campaign and assign it to a player before opening its sheet.");
        String token = java.util.UUID.randomUUID().toString();
        dmSheetGrants.put(token, new DmSheetGrant(actorId, actor.getOwnerId()));
        return "http://127.0.0.1:" + port() + "/sheet/" + actorId + "?dm-sheet=1#" + token;
    }

    public synchronized void revokeDmSheet(String url) {
        String token = java.net.URI.create(url).getFragment();
        DmSheetGrant grant = dmSheetGrants.remove(token);
        if (grant == null) return;
        for (Client client : new ArrayList<>(clients.values()))
            if (token.equals(client.dmToken)) closeAfterFlush(client.ctx, 1001, "DM sheet closed");
    }

    private DmSheetGrant dmSheetGrant(String address, String token) {
        if (!("127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address)))
            return null;
        DmSheetGrant grant = token == null ? null : dmSheetGrants.get(token);
        Campaign.Actor actor = grant == null || campaign == null ? null : campaign.actor(grant.actorId());
        return actor != null && grant.ownerId().equals(actor.getOwnerId())
                && campaign.player(grant.ownerId()) != null ? grant : null;
    }

    /**
     * Task DC2: the DM's own chat page (docs/dm-chat/protocol.md). One random token per hosting session, created on start and
     * dropped on stop; only loopback connections that present it are accepted. Its connections are kept apart from
     * {@link #clients}: they are no player, so they never count for the roster, {@code maxPlayers} or login claims.
     */
    private volatile String dmChatToken;
    private record DmChatClient(WsContext ctx, String token) { }
    private final Map<String, DmChatClient> dmChatClients = new ConcurrentHashMap<>();
    static final int DM_CHAT_HISTORY = 200;

    /** A local-only capability for the DM's embedded chat page; never include this URL in invite links or snapshots. */
    public String dmChatUrl() {
        String token = dmChatToken;
        if (!isRunning() || token == null) throw new IllegalStateException("Start hosting a campaign before opening the chat.");
        return "http://127.0.0.1:" + port() + "/?dm-chat=1#" + token;
    }

    /** Whether a connection from {@code address} presenting {@code token} is the hosting DM's chat page. */
    boolean dmChatAuthorized(String address, String token) {
        String expected = dmChatToken;
        if (expected == null || token == null || address == null) return false;
        if (!("127.0.0.1".equals(address) || "::1".equals(address) || "0:0:0:0:0:0:0:1".equals(address))) return false;
        return java.security.MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    private boolean isDmChat(Context ctx) {
        String authorization = ctx.header("Authorization");
        return authorization != null && authorization.startsWith("Bearer ")
                && dmChatAuthorized(ctx.req().getRemoteAddr(), authorization.substring(7));
    }

    private String newDmChatToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static final long PING_INTERVAL_SECONDS = 3;
    private java.util.concurrent.ScheduledExecutorService pinger;
    private long pingCounter;

    public OnlineSessionServer(Config config, Campaign campaign, CampaignStore store, AssetRegistry assets, Host host) {
        this.config = config;
        this.campaign = campaign;
        this.store = store;
        this.notes = new CampaignNotes(store.root());
        this.chatId = Math.max(System.currentTimeMillis(), store.historyTail(campaign.getId(), Integer.MAX_VALUE)
                .stream().mapToLong(m -> m.path("id").asLong()).max().orElse(0));
        this.assets = assets;
        this.host = host;
        this.limiter = new LoginRateLimiter(config.loginMaxFailures(), config.loginLockoutSeconds() * 1000L);
    }

    // ---- lifecycle ----

    public void start() {
        synchronized (lifecycle) {
            startLocked();
        }
    }

    private synchronized void startLocked() {
        if (app != null) {
            return;
        }
        // Task TX2a/TX2c: the shared texts file of the catalog folder must be valid before hosting starts; an invalid file is
        // reported here (TextCatalog.InvalidTexts names the file), never replaced by wording in code. A folder without one gets a
        // copy of the shipped file (user decision 2026-12-04, logged). Without a catalog folder (none configured or created) hosting
        // runs without catalogs and with the shipped texts. The texts are read once here: the host's phrases and GET /api/texts use
        // this snapshot for the whole session, so the host and every page agree; edits count from the next hosting start.
        TextCatalog snapshot = TextCatalog.forHosting(host.compendiumDirectory());
        texts = snapshot;
        TextCatalog.useHosting(snapshot);
        sessionId = java.util.UUID.randomUUID().toString();
        dmSheetGrants.clear();
        dmChatClients.clear();
        dmChatToken = newDmChatToken();
        sessionRolls.clear();
        Javalin javalin = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
            cfg.http.maxRequestSize = 12L * 1024 * 1024;
            cfg.jetty.modifyWebSocketServletFactory(factory -> factory.setMaxTextMessageSize(config.maxMessageBytes()));
            cfg.staticFiles.add(files -> {
                files.directory = "/web";
                files.location = Location.CLASSPATH;
                files.hostedPath = "/";
            });
            cfg.jetty.modifyServletContextHandler(handler -> handler.addFilter(
                    new org.eclipse.jetty.servlet.FilterHolder(new jakarta.servlet.Filter() {
                        @Override
                        public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res,
                                             jakarta.servlet.FilterChain chain) throws IOException, jakarta.servlet.ServletException {
                            jakarta.servlet.http.HttpServletRequest request = (jakarta.servlet.http.HttpServletRequest) req;
                            if (playerOf(cookieValue(request.getHeader("Cookie"))) == null
                                    && dmSheetGrant(request.getRemoteAddr(), request.getParameter("dm-sheet")) == null
                                    && !dmChatAuthorized(request.getRemoteAddr(), request.getParameter("dm-chat"))) {
                                ((jakarta.servlet.http.HttpServletResponse) res).sendError(401, "Login required");
                                return;
                            }
                            chain.doFilter(req, res);
                        }
                    }), "/ws", java.util.EnumSet.of(jakarta.servlet.DispatcherType.REQUEST)));
        });
        javalin.get("/api/session", this::handleSession);
        javalin.post("/api/login", this::handleLogin);
        javalin.post("/api/logout", this::handleLogout);
        javalin.get("/api/preferences", ctx -> handlePreferences(ctx, false));
        javalin.put("/api/preferences", ctx -> handlePreferences(ctx, true));
        javalin.get("/api/sheet/{id}", ctx -> withSheetOperation(ctx, this::handleSheet));
        javalin.get("/api/copycat/{id}", ctx -> withSheetOperation(ctx, this::handleCopycatCandidates));
        javalin.get("/api/splendor/{id}", ctx -> withSheetOperation(ctx, this::handleSplendorCandidates));
        javalin.put("/api/sheet/{id}", ctx -> withSheetOperation(ctx, this::handleSheetSave));
        javalin.post("/api/sheet/{id}/demiplane", this::handleDemiplaneImport);
        javalin.post("/api/feature", ctx -> withSheetOperation(ctx, this::handleFeature));
        javalin.post("/api/death-move", ctx -> withSheetOperation(ctx, this::handleDeathMove));
        javalin.get("/api/death-move/{id}", ctx -> withSheetOperation(ctx, this::handleDeathOptions));
        javalin.post("/api/death-recovery", ctx -> withSheetOperation(ctx, this::handleDeathRecovery));
        javalin.post("/api/roll-reward", ctx -> withSheetOperation(ctx, this::handleRollReward));
        javalin.post("/api/automation/batch", ctx -> withSheetOperation(ctx, this::handleAutomationBatch));
        javalin.post("/api/damage-taken", ctx -> withSheetOperation(ctx, this::handleDamageTaken));
        javalin.get("/api/notes", ctx -> handleNotes(ctx, "list"));
        javalin.get("/api/notes/content", ctx -> handleNotes(ctx, "read"));
        javalin.post("/api/notes", ctx -> handleNotes(ctx, "edit"));
        javalin.get("/api/handouts", this::handleHandoutList);
        javalin.get("/api/handouts/{id}", this::handleHandoutImage);
        javalin.post("/api/chat-cards", ctx -> withSheetOperation(ctx, this::handleShareCard));
        javalin.get("/api/chat-cards/{id}", ctx -> withSheetOperation(ctx, this::handleCardStock));
        javalin.post("/api/chat-cards/{id}/grab", ctx -> withSheetOperation(ctx, this::handleGrabCard));
        javalin.get("/api/texts", this::handleTexts);
        javalin.get("/api/compendium", this::handleCompendiumIndex);
        javalin.get("/api/compendium/{category}", this::handleCompendiumCategory);
        javalin.get("/api/dm/compendium/actors", this::handleDmCompendiumActors);
        javalin.get("/api/dm/catalog/{category}", this::handleCatalogCopy);
        javalin.post("/api/dm/catalog/{category}/convert", this::handleCatalogCopyConversion);
        javalin.post("/api/dm/catalog/{category}/entries", ctx -> handleCatalogEntry(ctx, "create"));
        javalin.get("/api/dm/catalog/{category}/entries/{id}", ctx -> handleCatalogEntry(ctx, "read"));
        javalin.put("/api/dm/catalog/{category}/entries/{id}", ctx -> handleCatalogEntry(ctx, "overwrite"));
        javalin.post("/api/dm/compendium/add", ctx -> withSheetOperation(ctx, request -> handleDmCompendiumAction(request, false)));
        javalin.post("/api/dm/compendium/link", ctx -> withSheetOperation(ctx, request -> handleDmCompendiumAction(request, true)));
        javalin.put("/api/actors/{id}/artwork", this::handleArtwork);
        javalin.get("/api/actors/{id}/artwork", this::handleArtworkSettings);
        javalin.get("/a/{name}", this::handleAsset);
        javalin.get("/t/{key}/{level}/{tile}", this::handleTile);
        javalin.get("/sheet/{id}", this::serveIndex);
        javalin.get("/", this::serveIndex);
        javalin.ws("/ws", ws -> {
            ws.onConnect(this::onConnect);
            ws.onMessage(ctx -> {
                sheetOperation.set(new SheetOperation());
                try {
                    onMessage(ctx, ctx.message());
                } catch (Exception e) {
                    sendTo(ctx, error("Request failed"));
                } finally {
                    sheetOperation.remove();
                }
            });
            ws.onClose(ctx -> onDisconnect(ctx.sessionId()));
        });
        javalin.start(config.port());
        app = javalin;
        java.util.concurrent.atomic.AtomicInteger senderIds = new java.util.concurrent.atomic.AtomicInteger();
        sendExecutor = java.util.concurrent.Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "online-send-" + senderIds.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        pinger = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "online-ping");
            thread.setDaemon(true);
            return thread;
        });
        pinger.scheduleWithFixedDelay(this::pingClients, 1, PING_INTERVAL_SECONDS,
                java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Sends an application-level ping; the browser answers with {@code pong} so the DM sees each player's latency. */
    synchronized void pingClients() {
        for (Client client : clients.values()) {
            long id = ++pingCounter;
            client.pingId = id;
            client.pingSentNanos = System.nanoTime();
            sendTo(client.ctx, "{\"type\":\"ping\",\"id\":" + id + "}");
        }
        // Keeps the DM chat page's socket from idling out; it needs no answer.
        sendToDmChat("{\"type\":\"ping\",\"id\":0}");
    }

    private synchronized void onPong(Client client, long id) {
        if (id != 0 && id == client.pingId && client.pingSentNanos != 0) {
            client.rttMs = Math.max(0, (System.nanoTime() - client.pingSentNanos) / 1_000_000L);
            client.pingSentNanos = 0;
            publishRosterIfPingChanged();
        }
    }

    /**
     * Stops the listener. The server's monitor is released while the send threads drain and while Jetty stops: Jetty's
     * worker threads run {@link #onDisconnect} (synchronized) as the sockets close, and the thread pool's stop joins those
     * workers, so holding the monitor across {@code app.stop()} made every stop with open sockets wait out the pool's
     * stop timeout. {@link #lifecycle} keeps {@link #start()} and {@code stop()} from interleaving.
     */
    public void stop() {
        synchronized (lifecycle) {
            Javalin stopping;
            java.util.concurrent.ExecutorService sender;
            synchronized (this) {
                if (app == null) {
                    return;
                }
                stopping = app;
                if (pinger != null) {
                    pinger.shutdownNow();
                    pinger = null;
                }
                broadcast("{\"type\":\"kicked\",\"reason\":\"Session ended\"}");
                for (Client client : new ArrayList<>(clients.values())) {
                    try {
                        closeAfterFlush(client.ctx, 1001, "Session ended");
                    } catch (RuntimeException ignored) {
                        // already closed
                    }
                }
                clients.clear();
                dmChatToken = null;
                for (DmChatClient chat : new ArrayList<>(dmChatClients.values())) {
                    try {
                        sendTo(chat.ctx(), "{\"type\":\"kicked\",\"reason\":\"Session ended\"}");
                        closeAfterFlush(chat.ctx(), 1001, "Session ended");
                    } catch (RuntimeException ignored) {
                        // already closed
                    }
                }
                dmChatClients.clear();
                if (texts != null) TextCatalog.releaseHosting(texts);
                sender = sendExecutor;
                sendExecutor = null;
                if (sender != null) sender.shutdown();
            }
            if (sender != null) {
                try {
                    // Lets the session-ended notice and close frames reach the browsers before the listener stops.
                    sender.awaitTermination(1, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            synchronized (this) {
                outboxes.clear();
                dmSheetGrants.clear();
                sessions.clear();
                loginClaims.clear();
                sessionRolls.clear();
            }
            stopping.stop();
            synchronized (this) {
                app = null;
                clients.clear();
                dmChatClients.clear();
                dmChatToken = null;
                outboxes.clear();
                dmSheetGrants.clear();
                sessions.clear();
                loginClaims.clear();
                sessionRolls.clear();
                channels.clear();
                playerMapKeys.clear();
                defaultMapKey = null;
                dmMapKey = null;
                host.measurementsChanged();
            }
        }
    }

    public boolean isRunning() {
        return app != null;
    }

    public int port() {
        return app == null ? config.port() : app.port();
    }

    /** A local-only capability for the embedded DM window; never include this URL in invite links or snapshots. */
    public String dmCompendiumUrl() {
        if (!isRunning()) throw new IllegalStateException("Start hosting a campaign before opening the compendium.");
        return "http://127.0.0.1:" + port() + "/?dm-compendium=1#" + dmCompendiumToken;
    }

    private boolean isDmCompendium(Context ctx) {
        String address = ctx.req().getRemoteAddr();
        return ("127.0.0.1".equals(address) || "::1".equals(address)
                || "0:0:0:0:0:0:0:1".equals(address))
                && ("Bearer " + dmCompendiumToken).equals(ctx.header("Authorization"));
    }

    private boolean requireDmCompendium(Context ctx) {
        if (isDmCompendium(ctx)) return true;
        json(ctx, 403, errorBody("Only the hosting DM can use this compendium control."));
        return false;
    }

    private synchronized void handleDmCompendiumActors(Context ctx) {
        if (!requireDmCompendium(ctx)) return;
        ArrayNode actors = MAPPER.createArrayNode();
        for (Campaign.Actor actor : campaign.getActors()) {
            Campaign.Player owner = campaign.player(actor.getOwnerId());
            if (owner != null)
                actors.addObject().put("id", actor.getId()).put("name", actor.getName() + " (" + owner.getName() + ")");
        }
        json(ctx, 200, actors);
    }

    /** "Customize copy" support: reads a copyable catalog (the combined envelope and its revision). Copies are saved as new entries. */
    private synchronized void handleCatalogCopy(Context ctx) {
        if (!requireDmCompendium(ctx)) return;
        ctx.header("Cache-Control", "no-store");
        String category = ctx.pathParam("category");
        try {
            CatalogFiles.Document document = CatalogFiles.readCopyable(host.compendiumDirectory(), category);
            ObjectNode response = MAPPER.createObjectNode().put("revision", document.revision());
            response.set("file", document.file());
            json(ctx, 200, response);
        } catch (CatalogFiles.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the " + category + " catalog."));
        }
    }

    /**
     * Task CE3: the hosting DM's entry saves (any category). {@code read}: {@code GET .../entries/{id}} returns
     * {@code {id, file, revision, entry}}, the revision being the sha256 of the entry file. {@code overwrite}:
     * {@code PUT .../entries/{id}} with {@code {revision, entry}} replaces the entry in its file (same id; 409 when the file
     * changed since that revision; 400 with {@code diagnostics} when the validator rejects it) after backing the old file up.
     * {@code create}: {@code POST .../entries} with {@code {name, entry}} saves a separate entry under a required, unique name
     * with an id derived from it. Writes answer {@code {id, file, revision, backup?}}, drop the cached category and broadcast
     * {@code catalogChanged}, so every compendium reloads and open sheets request current rules (linked rows follow).
     */
    private synchronized void handleCatalogEntry(Context ctx, String action) {
        if (!requireDmCompendium(ctx)) return;
        ctx.header("Cache-Control", "no-store");
        String category = ctx.pathParam("category");
        java.nio.file.Path directory = host.compendiumDirectory();
        try {
            if ("read".equals(action)) {
                CatalogFiles.Entry entry = CatalogFiles.readEntry(directory, category, ctx.pathParam("id"));
                ObjectNode response = MAPPER.createObjectNode().put("id", ctx.pathParam("id")).put("file", entry.file())
                        .put("revision", entry.revision());
                response.set("entry", entry.entry());
                json(ctx, 200, response);
                return;
            }
            if (ctx.bodyAsBytes().length > CatalogFiles.MAX_BYTES) {
                json(ctx, 413, errorBody("The entry is too large."));
                return;
            }
            JsonNode request;
            try {
                request = MAPPER.readTree(ctx.body());
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new CatalogFiles.Rejected(400, "Invalid entry request JSON.");
            }
            if (request == null || !(request.get("entry") instanceof ObjectNode entry))
                throw new CatalogFiles.Rejected(400, "Specify the entry to save.");
            CatalogFiles.Saved saved;
            try {
                if ("overwrite".equals(action)) {
                    if (!request.path("revision").isTextual())
                        throw new CatalogFiles.Rejected(400, "Specify the revision of the entry file the changes started from.");
                    saved = CatalogFiles.overwriteEntry(directory, category, ctx.pathParam("id"), request.path("revision").asText(), entry);
                } else {
                    if (!request.path("name").isTextual()) throw new CatalogFiles.Rejected(400, "Enter a name for the new entry.");
                    saved = CatalogFiles.createEntry(directory, category, request.path("name").asText(), entry);
                }
            } finally {
                hostCatalog.invalidate(directory, category);
            }
            broadcast(MAPPER.createObjectNode().put("type", "catalogChanged").toString());
            ObjectNode response = MAPPER.createObjectNode().put("id", saved.id()).put("file", saved.file()).put("revision", saved.revision());
            if (saved.backup() != null) response.put("backup", saved.backup());
            json(ctx, 200, response);
        } catch (CatalogFiles.Rejected e) {
            ObjectNode body = errorBody(e.getMessage());
            if (e.diagnostics() != null) body.set("diagnostics", e.diagnostics());
            json(ctx, e.status(), body);
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read or atomically update the " + category
                    + " catalog. Check that the Daggerheart data folder is writable."));
        }
    }

    /**
     * Task Q2: the DM compendium's one-time automation v2 conversion of customized copies (CatalogFiles.convertCopies). Hosting
     * DM only, like Customize copy; every client then reloads the compendium, so both runtimes read the converted copies.
     */
    private synchronized void handleCatalogCopyConversion(Context ctx) {
        if (!requireDmCompendium(ctx)) return;
        ctx.header("Cache-Control", "no-store");
        String category = ctx.pathParam("category");
        try {
            if (ctx.bodyAsBytes().length > CatalogFiles.MAX_BYTES) {
                json(ctx, 413, errorBody("The conversion request is too large."));
                return;
            }
            JsonNode request;
            try {
                request = MAPPER.readTree(ctx.body());
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new CatalogFiles.Rejected(400, "Invalid conversion request JSON.");
            }
            if (request == null || !request.path("revision").isTextual() || !request.path("conversions").isArray())
                throw new CatalogFiles.Rejected(400, "Specify the conversions and the catalog file revision.");
            CatalogFiles.CopyConversion result;
            try {
                result = CatalogFiles.convertCopies(host.compendiumDirectory(), category,
                        request.path("revision").asText(), request.path("conversions"));
            } finally {
                hostCatalog.invalidate(host.compendiumDirectory(), category);
            }
            broadcast(MAPPER.createObjectNode().put("type", "catalogChanged").toString());
            ObjectNode response = MAPPER.createObjectNode().put("revision", result.document().revision());
            result.converted().forEach(response.putArray("converted")::add);
            result.refused().forEach(response.putArray("refused")::add);
            json(ctx, 200, response);
        } catch (CatalogFiles.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read or atomically update the " + category
                    + " catalog. Check that the Daggerheart data folder is writable."));
        }
    }

    private void refreshCatalogSheet(ObjectNode sheet) throws IOException {
        refreshCatalogSheet(sheet, null);
    }

    /**
     * Task R2 (P4 carried item 2): the catalog copy is the source of truth for every source the catalog indexes, so the
     * sheet-scope reads (stat totals, save checks) and the action-scope reads ({@link #sourceAutomation}) of one source never
     * see different versions. {@code CatalogSheets} already refreshes linked rows; a row it does not refresh (no catalog link,
     * a renamed or hand-added row) whose stored copy differs from the catalog copy while either of them is v2 takes the
     * catalog copy. Two differing v1 copies are left as they are (pre-R2 behaviour: v1 totals do not change), custom
     * inventory rows keep their own automation, and a linked row keeps an override CatalogSheets kept on a version switch
     * (task G3g's explicit token-light overrides): its totals then read that override while actions read the catalog copy.
     */
    /** {@code snapshot}: the hydration's one catalog snapshot (outside a sheet operation each catalogs() call reads every file). */
    private static void preferCatalogCopies(ObjectNode sheet, HostCatalog.Snapshot snapshot) {
        preferCatalogCopies(sheet, (key, name) -> {
            try {
                return snapshot.automation(key, name, null);
            } catch (IOException e) {
                throw new IllegalArgumentException(catalogError(e));
            }
        });
    }

    /** {@link #preferCatalogCopies(ObjectNode)} with the catalog lookup ({@code (usage key, name) -> copy or null}) supplied. */
    static void preferCatalogCopies(ObjectNode sheet, java.util.function.BiFunction<String, String, JsonNode> catalogCopy) {
        for (String[] row : new String[][] {{"features", "feat"}, {"heritage", "feat"}, {"loadout", "card"}, {"vault", "card"},
                {"activeWeapons", "weapon"}, {"carriedWeapons", "weapon"}, {"activeArmor", "armor"}, {"carriedArmor", "armor"},
                {"inventory", "item"}}) {
            JsonNode values = sheet.path(row[0]);
            for (JsonNode entry : values.isArray() ? values : values.isObject() ? List.of(values) : List.<JsonNode>of()) {
                // Rows CatalogSheets links to a catalog entry follow its rules (an override is kept whole on a version switch).
                // Task Z1: a linked grant's item is named after the card that created it, never a copy of it.
                if (!(entry instanceof ObjectNode object) || object.path("custom").asBoolean() || object.has("generated")
                        || object.has("catalog") || object.has(LinkedGrants.ITEM)) continue;
                String name = object.path("name").asText("");
                JsonNode catalog = catalogCopy.apply(row[1] + ":" + name, name);
                if (catalog == null || !catalog.isObject()) continue;
                JsonNode stored = object.get("automation");
                boolean v2 = SourceAutomation.of(catalog).isV2() || SourceAutomation.of(stored).isV2();
                if (v2 && (stored == null || !dmmt.online.automation.Js.deepEqual(stored, catalog)))
                    object.set("automation", catalog.deepCopy());
            }
        }
    }

    /** Refreshes the sheet's catalog rows; returns the learned features it lost because the GM removed them from their entry. */
    private List<RemovedFeatures.Removed> refreshCatalogSheet(ObjectNode sheet, JsonNode previous) throws IOException {
        // Task Q2: saved v1 DM effects that convert become their v2 instances in every hydrated copy and in every saved sheet
        // (a compact save patches the raw stored sheet), so the host, the browser (which loads the hydrated sheet) and the DM
        // effect protection always see the same instance. Deterministic and cached; the stored file converges on its next save.
        DmCustomEffects.migrateStored(sheet);
        java.nio.file.Path directory = host.compendiumDirectory();
        if (directory == null || !java.nio.file.Files.isDirectory(directory)) {
            return SheetReferences.resolve(sheet, List.of());
        }
        HostCatalog.Snapshot snapshot = catalogs();
        List<RemovedFeatures.Removed> removed = snapshot.refresh(sheet, previous);
        preferCatalogCopies(sheet, snapshot);
        // Task TX3c: an effect applied before its definition declared its party grant takes it from the catalog copy.
        PartyGrants.migrateStored(sheet, snapshot::automation);
        for (String location : List.of("loadout", "vault"))
            for (JsonNode node : sheet.path(location)) {
                if (!(node instanceof ObjectNode card) || !"Copycat".equals(card.path("name").asText())
                        || !card.path("borrowedCard").isObject()) continue;
                ObjectNode borrowed = (ObjectNode) card.path("borrowedCard");
                JsonNode definition = catalogDomainCard(borrowed.path("card").path("name").asText());
                if (definition == null) { CopycatCards.clear(sheet, card); continue; }
                ObjectNode canonical = CopycatCards.prepare(definition, sheet);
                // The copied card's Banish difficulty is card data (v1 field; a v2 card migrates it into its saved state,
                // task N2): it is kept whatever the automation version, never dropped.
                if (borrowed.path("card").has("banishDifficulty"))
                    canonical.set("banishDifficulty", borrowed.path("card").get("banishDifficulty"));
                borrowed.set("card", canonical);
            }
        assignMissingInstanceIds(sheet);
        return removed;
    }

    /** Removals already told about, by actor and feature (a sheet is hydrated many times before its next save drops the row). */
    private final Set<String> reportedRemovals = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * A character lost learned features the GM removed from their catalog entries: logged once, and the player who owns the
     * character (and the GM) get a whisper in chat saying so, once per host run.
     */
    private void reportRemovedFeatures(String actorId, List<RemovedFeatures.Removed> removed) {
        Campaign c = campaign;
        Campaign.Actor actor = c == null ? null : c.actor(actorId);
        for (RemovedFeatures.Removed feature : removed) {
            if (!reportedRemovals.add(actorId + "/" + feature.key())) continue;
            LOG.info("Character " + actorId + " lost the feature \"" + feature.feature() + "\" of " + feature.category() + "/"
                    + feature.entryId() + ": the catalog entry no longer has it.");
            if (actor == null || actor.getOwnerId() == null || c.player(actor.getOwnerId()) == null) continue;
            String text = TextCatalog.sharedText("notice.featureRemoved", Map.of("character", actor.getName(),
                    "feature", feature.feature(), "entry", feature.entryName()));
            deliver(chatMessage("dm", "DM", actor.getOwnerId(), clip(text)), actor.getOwnerId());
        }
    }

    /**
     * Task R3: a character saved before its rows had instance IDs now holds v2 catalog copies (including a Copycat card's
     * borrowed card, swapped in above); host folds skip a v2 source without one. Assign them exactly as the browser will
     * (deterministic), so host stat reads work at once.
     */
    static void assignMissingInstanceIds(ObjectNode sheet) {
        if (dmmt.online.automation.SavedAutomationState.hasUnassignedV2Row(sheet))
            dmmt.online.automation.SavedAutomationState.assignInstanceIds(sheet);
    }

    private JsonNode compendiumDocument(String category) throws IOException {
        if (host.compendiumDirectory() == null || !COMPENDIUM_NAME.matcher(category).matches())
            throw new IllegalArgumentException("Unknown compendium category.");
        JsonNode document = catalogs().document(category);
        if (document == null) throw new IllegalArgumentException("Unknown compendium category.");
        return document;
    }

    private synchronized void handleDmCompendiumAction(Context ctx, boolean link) {
        if (!requireDmCompendium(ctx)) return;
        if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
            json(ctx, 413, errorBody("Compendium request is too large."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject())
                throw new IllegalArgumentException("Invalid compendium request.");
            String category = request.path("category").asText();
            JsonNode document = compendiumDocument(category);
            JsonNode entry = CompendiumEntries.entry(document, request.path("entryId").asText());
            if (link) {
                ObjectNode item = ChatCards.compendiumItem(document, entry.path("id").asText());
                publishSharedCard("dm", "DM", "", "Compendium - " + document.path("label").asText(),
                        "feature", item, 0, "", true);
                json(ctx, 200, MAPPER.createObjectNode().put("linked", true));
            } else {
                Campaign.Actor actor = campaign.actor(request.path("actorId").asText());
                if (actor == null || campaign.player(actor.getOwnerId()) == null)
                    throw new IllegalArgumentException("Choose a player-owned campaign character.");
                ObjectNode sheet = storedSheet(actor.getId());
                ObjectNode before = sheet.deepCopy();
                String target = CompendiumEntries.add(sheet, category, entry);
                refreshCatalogSheet(sheet, before);
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
                if ("domain-cards".equals(category))
                    sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
                if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SHEET_BYTES)
                    throw new IllegalArgumentException("The receiving character sheet is too large.");
                store.saveSheet(campaign.getId(), actor.getId(), sheet.toString());
                inventoryChanged(actor, sheet);
                json(ctx, 200, MAPPER.createObjectNode().put("target", target));
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid compendium request or data."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the compendium or save the character sheet/chat link."));
        }
    }

    // ---- state publication ----

    public synchronized void setCampaign(Campaign campaign) {
        boolean switched = this.campaign != null && !this.campaign.getId().equals(campaign.getId());
        if (switched) dmSheetGrants.clear();
        this.campaign = campaign;
        sharedCards.clear();
        if (switched) for (DmChatClient chat : dmChatClients.values()) sendTo(chat.ctx(), dmChatHistoryJson());
        publishRoster();
        host.rosterChanged();
    }

    public Campaign campaign() {
        return campaign;
    }

    // ---- handouts ----

    /** The handout library of the hosted campaign; players see it filtered by their grants. */
    public CampaignHandouts handouts() {
        Campaign c = campaign;
        synchronized (handoutsLock) {
            if (handouts == null || !handouts.campaignId().equals(c.getId())) {
                handouts = new CampaignHandouts(store.root(), c.getId());
                handouts.addListener(this::publishHandouts);
            }
            return handouts;
        }
    }

    /** Sends every connected player their own filtered handout list; {@code showId} also opens that image for all. */
    private void publishHandouts(String showId) {
        CampaignHandouts library = handouts();
        for (Client client : clients.values()) {
            sendHandouts(library, client);
        }
        if (showId != null) {
            try {
                CampaignHandouts.FileEntry entry = library.find(showId);
                if (entry != null) {
                    broadcast(MAPPER.createObjectNode().put("type", "handoutShow").put("id", entry.id)
                            .put("name", entry.name).toString());
                }
            } catch (IOException ignored) {
            }
        }
    }

    private void sendHandouts(CampaignHandouts library, Client client) {
        try {
            sendTo(client.ctx, handoutsJson(library.listFor(client.playerId)));
        } catch (IOException ignored) {
        }
    }

    static String handoutsJson(CampaignHandouts.Listing listing) {
        ObjectNode message = MAPPER.createObjectNode().put("type", "handouts");
        ArrayNode folders = message.putArray("folders");
        listing.folders().forEach(folders::add);
        ArrayNode files = message.putArray("files");
        for (CampaignHandouts.FileEntry f : listing.files()) {
            files.addObject().put("id", f.id).put("name", f.name).put("folder", f.folder).put("ext", f.ext).put("size", f.size);
        }
        return message.toString();
    }

    private void handleHandoutList(Context ctx) {
        String player = requirePlayer(ctx);
        if (player == null) return;
        ctx.header("Cache-Control", "no-store");
        try {
            ctx.contentType("application/json").result(handoutsJson(handouts().listFor(player)));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the handouts."));
        }
    }

    private void handleHandoutImage(Context ctx) {
        String player = requirePlayer(ctx);
        if (player == null) return;
        String id = ctx.pathParam("id");
        if (!CampaignStore.safeId(id)) {
            json(ctx, 404, errorBody("Unknown handout."));
            return;
        }
        try {
            CampaignHandouts library = handouts();
            CampaignHandouts.FileEntry entry = library.find(id);
            java.nio.file.Path file = library.open(id, player, false);
            ctx.header("Cache-Control", "private, no-cache");
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.contentType(CampaignHandouts.contentType(entry.ext));
            ctx.result(java.nio.file.Files.newInputStream(file));
        } catch (CampaignHandouts.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the handout."));
        }
    }

    public boolean isPaused() {
        return paused;
    }

    /** Publishes the music and effects state to every browser; late joiners receive the latest one on connect. */
    public synchronized void publishAudio(ObjectNode audio) {
        ObjectNode message = audio.deepCopy();
        message.put("type", "audio");
        audioJson = message.toString();
        broadcast(audioJson);
    }

    public synchronized void setPaused(boolean paused) {
        this.paused = paused;
        for (MapChannel channel : channels.values()) channel.current.put("paused", paused);
        broadcast("{\"type\":\"pause\",\"paused\":" + paused + "}");
    }

    /** Sequence of the DM's open map (or the default map when the DM's map has no players). */
    public synchronized long seq() {
        MapChannel channel = channels.get(dmMapKey);
        if (channel == null) channel = channels.get(defaultMapKey);
        return channel == null ? 0 : channel.seq;
    }

    private synchronized long seq(Client client) {
        MapChannel channel = channelOf(client);
        return channel == null ? 0 : channel.seq;
    }

    /** Map keys currently published to at least one assigned player or the default map. */
    public synchronized Set<String> publishedMapKeys() {
        return Set.copyOf(channels.keySet());
    }

    /** True when players can currently see the given map, so DM measurements on it are shared. */
    public synchronized boolean isPublished(String mapKey) {
        return mapKey != null && channels.containsKey(mapKey);
    }

    /** Key of the map the given player currently sees, or null before anything is published. */
    public synchronized String mapKeyOf(String playerId) {
        String assigned = playerId == null ? null : playerMapKeys.get(playerId);
        if (assigned != null && channels.containsKey(assigned)) return assigned;
        return channels.containsKey(defaultMapKey) ? defaultMapKey : null;
    }

    /**
     * Publishes the latest host state of a single map that all players share. A different map key sends fresh
     * snapshots; otherwise the changes against the previous state are serialised once and broadcast as one delta.
     */
    public synchronized void publish(ObjectNode state, String mapKey) {
        publishMaps(Map.of(mapKey, state), Map.of(), mapKey, mapKey);
    }

    /**
     * Publishes every map players are on. {@code assignments} maps player ids to map keys; unassigned players, and
     * players whose map is not in {@code states}, see {@code defaultKey}. Players whose map changes receive a fresh
     * snapshot; players that stay receive deltas of their own map only.
     */
    public synchronized void publishMaps(Map<String, ObjectNode> states, Map<String, String> assignments,
                                         String defaultKey, String dmKey) {
        if (!states.containsKey(defaultKey)) throw new IllegalArgumentException("The default map must be published.");
        Map<Client, String> before = new java.util.HashMap<>();
        for (Client client : clients.values()) before.put(client, channelKey(client));
        playerMapKeys.clear();
        playerMapKeys.putAll(assignments);
        defaultMapKey = defaultKey;
        String previousDmKey = dmMapKey;
        dmMapKey = dmKey;
        boolean measurementsChanged = !java.util.Objects.equals(previousDmKey, dmKey);
        if (channels.keySet().retainAll(states.keySet())) measurementsChanged = true;
        List<MapChannel> created = new ArrayList<>();
        for (var entry : states.entrySet()) {
            ObjectNode state = entry.getValue();
            state.put("paused", paused);
            if (!channels.containsKey(entry.getKey())) {
                MapChannel channel = new MapChannel(entry.getKey(), state, ++seqHigh);
                channels.put(entry.getKey(), channel);
                created.add(channel);
                measurementsChanged = true;
            }
        }
        Set<Client> moved = new java.util.HashSet<>();
        for (Client client : clients.values()) {
            if (!java.util.Objects.equals(before.get(client), channelKey(client))) moved.add(client);
        }
        for (var entry : states.entrySet()) {
            MapChannel channel = channels.get(entry.getKey());
            if (!created.contains(channel)) publishDelta(channel, entry.getValue(), moved);
        }
        for (Client client : moved) {
            sendTo(client.ctx, snapshotJson(client));
            sendTo(client.ctx, measurementsJson(channelOf(client)));
        }
        if (measurementsChanged) host.measurementsChanged();
    }

    /** Applies a campaign-wide change (fear, countdowns) to every published map. */
    private synchronized void patchAllMaps(java.util.function.Consumer<ObjectNode> patch) {
        for (MapChannel channel : List.copyOf(channels.values())) {
            ObjectNode next = channel.current.deepCopy();
            patch.accept(next);
            publishDelta(channel, next, Set.of());
        }
    }

    private void publishDelta(MapChannel channel, ObjectNode state, Set<Client> excluded) {
        ArrayNode ops = MAPPER.createArrayNode();
        for (String category : DIFF_CATEGORIES) {
            JsonNode before = channel.current.get(category);
            JsonNode after = state.get(category);
            if (before == null ? after != null : !before.equals(after)) {
                ObjectNode op = ops.addObject();
                op.put("op", "set").put("path", category);
                op.set("value", after == null ? MAPPER.nullNode() : after);
            }
        }
        ObjectNode tokenOp = diffTokens(channel.current.get("tokens"), state.get("tokens"));
        if (tokenOp != null) {
            ops.add(tokenOp);
        }
        channel.current = state;
        if (ops.isEmpty()) {
            return;
        }
        channel.seq++;
        seqHigh = Math.max(seqHigh, channel.seq);
        ObjectNode delta = MAPPER.createObjectNode();
        delta.put("type", "delta").put("seq", channel.seq);
        delta.set("ops", ops);
        String json = delta.toString();
        channel.logSeqs.addLast(new long[]{channel.seq});
        channel.logJson.addLast(json);
        while (channel.logJson.size() > Math.max(1, config.changeLogSize())) {
            channel.logSeqs.removeFirst();
            channel.logJson.removeFirst();
        }
        for (Client client : clients.values()) {
            if (!excluded.contains(client) && channel.key.equals(channelKey(client))) sendTo(client.ctx, json);
        }
    }

    /** Key of the published map a connection sees, or null before anything is published. */
    private String channelKey(Client client) {
        return mapKeyOf(client.playerId);
    }

    private MapChannel channelOf(Client client) {
        String key = channelKey(client);
        return key == null ? null : channels.get(key);
    }

    private void sendToChannel(MapChannel channel, String json) {
        for (Client client : clients.values()) {
            if (channel.key.equals(channelKey(client))) sendTo(client.ctx, json);
        }
    }

    private static ObjectNode diffTokens(JsonNode before, JsonNode after) {
        Map<String, JsonNode> old = new java.util.HashMap<>();
        if (before != null) {
            before.forEach(t -> old.put(t.path("id").asText(), t));
        }
        ArrayNode upsert = MAPPER.createArrayNode();
        Set<String> seen = new LinkedHashSet<>();
        if (after != null) {
            for (JsonNode token : after) {
                String id = token.path("id").asText();
                seen.add(id);
                if (!token.equals(old.get(id))) {
                    upsert.add(token);
                }
            }
        }
        ArrayNode remove = MAPPER.createArrayNode();
        old.keySet().stream().filter(id -> !seen.contains(id)).sorted().forEach(remove::add);
        if (upsert.isEmpty() && remove.isEmpty()) {
            return null;
        }
        ObjectNode op = MAPPER.createObjectNode();
        op.put("op", "tokens");
        op.set("upsert", upsert);
        op.set("remove", remove);
        return op;
    }

    private String snapshotJson(Client client) {
        MapChannel channel = channelOf(client);
        ObjectNode state = channel.current.deepCopy();
        state.put("paused", paused);
        Campaign c = campaign;
        if (c != null) {
            ArrayNode tail = state.putArray("chatTail");
            for (JsonNode entry : store.historyTail(c.getId(), 50)) {
                String to = entry.path("toId").asText("");
                if (to.isEmpty() || client.playerId.equals(to) || client.playerId.equals(entry.path("fromId").asText())) {
                    registerChatArtwork(entry);
                    tail.add(playerView(entry));
                }
            }
        }
        String mapId = state.path("mapId").asText();
        String levelId = state.path("levelId").asText();
        if (c != null && CampaignStore.safeId(mapId) && CampaignStore.safeId(levelId)) {
            BitSet memory = store.loadFog(c.getId(), client.playerId, mapId, levelId);
            if (!memory.isEmpty()) {
                state.putObject("fogMemory").put("cells", encodeBits(memory));
            }
        }
        ObjectNode message = MAPPER.createObjectNode();
        message.put("type", "snapshot").put("seq", channel.seq);
        message.set("state", state);
        return message.toString();
    }

    // ---- roster ----

    /** {@code pingMs} is the best round trip among the player's connections, or -1 while unknown. */
    public record RosterEntry(String playerId, String playerName, int connections, long pingMs, String chatIdentity,
                              String color, String pronouns) {
        public RosterEntry(String playerId, String playerName, int connections, long pingMs, String chatIdentity,
                           String color) {
            this(playerId, playerName, connections, pingMs, chatIdentity, color, "");
        }
    }

    public List<RosterEntry> roster() {
        Map<String, long[]> stats = new java.util.LinkedHashMap<>();
        Map<String, String> names = new java.util.HashMap<>();
        for (Client client : clients.values()) {
            if (client.dmActorId != null) continue;
            long[] s = stats.computeIfAbsent(client.playerId, k -> new long[]{0, -1});
            s[0]++;
            if (client.rttMs >= 0 && (s[1] < 0 || client.rttMs < s[1])) {
                s[1] = client.rttMs;
            }
            names.put(client.playerId, client.playerName);
        }
        List<RosterEntry> result = new ArrayList<>();
        stats.forEach((id, s) -> {
            Campaign.Player player = campaign.player(id);
            if (player != null) {
                Campaign.Actor actor = chatActor(id);
                result.add(new RosterEntry(id, names.get(id), (int) s[0], s[1],
                        actor == null ? "" : actor.getName(), player.getColor(), rosterPronouns(actor)));
            }
        });
        return result;
    }

    private String rosterPronouns(Campaign.Actor actor) {
        if (actor == null) return "";
        try {
            String stored = store.loadSheet(campaign.getId(), actor.getId());
            return stored == null ? "" : sheetPronouns(MAPPER.readTree(stored));
        } catch (IOException e) {
            LOG.log(java.util.logging.Level.WARNING, "Could not read pronouns for actor " + actor.getId(), e);
            return "";
        }
    }

    private static String sheetPronouns(JsonNode sheet) {
        if (sheet == null) return "";
        JsonNode description = sheet.path("description").path("Pronouns");
        String background = description.isTextual() ? description.asText() : "";
        if (!background.isBlank()) return background;
        JsonNode pronouns = sheet.path("pronouns");
        String value = pronouns.isTextual() ? pronouns.asText() : "";
        return value.isBlank() ? "" : value;
    }

    private synchronized void publishRoster() {
        List<RosterEntry> entries = roster();
        ObjectNode out = MAPPER.createObjectNode().put("type", "roster");
        out.put("dmColor", campaign.getDmColor());
        out.set("players", MAPPER.valueToTree(entries));
        publishedRosterPing.clear();
        for (RosterEntry entry : entries) publishedRosterPing.put(entry.playerId(), entry.pingMs());
        broadcast(out.toString());
        sendToDmChat(out.toString());
    }

    private void publishRosterIfPingChanged() {
        Map<String, Long> currentPing = new java.util.HashMap<>();
        for (Client connected : clients.values()) {
            if (connected.dmActorId != null) continue;
            currentPing.merge(connected.playerId, connected.rttMs,
                    (before, next) -> before < 0 || next >= 0 && next < before ? next : before);
        }
        for (Map.Entry<String, Long> entry : currentPing.entrySet()) {
            Long previous = publishedRosterPing.get(entry.getKey());
            if (previous == null || rosterPingChanged(previous, entry.getValue())) {
                publishRoster();
                return;
            }
        }
    }

    static boolean rosterPingChanged(long previous, long current) {
        if ((previous < 0) != (current < 0)) return true;
        return previous >= 0 && Math.abs(previous - current) >= 20;
    }

    /** Measurements on the DM's open map; empty while no players are on it. */
    public synchronized List<OnlineMeasurement> measurements() {
        MapChannel channel = channels.get(dmMapKey);
        return channel == null ? List.of() : List.copyOf(channel.measurements.values());
    }

    /** DM edits bypass player ownership, but still target only the DM's open map. */
    public synchronized void dmMeasurement(OnlineMeasurement value, boolean delete) {
        MapChannel channel = channels.get(dmMapKey);
        if (channel == null || !channel.measurements.containsKey(value.id())) return;
        if (delete) channel.measurements.remove(value.id());
        else channel.measurements.put(value.id(), value);
        publishMeasurements(channel);
        host.measurementsChanged();
    }

    /** DM-created measurement (new or updated); returns false when the map has no players or the limit is reached. */
    public synchronized boolean dmMeasurementUpsert(OnlineMeasurement value) {
        MapChannel channel = channels.get(dmMapKey);
        if (channel == null) return false;
        if (!channel.measurements.containsKey(value.id()) && channel.measurements.size() >= 500) return false;
        channel.measurements.put(value.id(), value);
        publishMeasurements(channel);
        host.measurementsChanged();
        return true;
    }

    private synchronized void publishMeasurements(MapChannel channel) {
        sendToChannel(channel, measurementsJson(channel));
    }

    private String measurementsJson(MapChannel channel) {
        ObjectNode out = MAPPER.createObjectNode().put("type", "measurements")
                .put("mapKey", channel == null ? null : channel.key);
        out.set("items", MAPPER.valueToTree(channel == null ? List.of() : channel.measurements.values()));
        return out.toString();
    }

    private synchronized void onMeasurement(Client client, JsonNode msg) {
        String cmdId = msg.path("cmdId").asText("");
        MapChannel channel = channelOf(client);
        try {
            if (paused) throw new IllegalArgumentException("paused");
            if (channel == null || !channel.key.equals(msg.path("mapKey").asText())) {
                throw new IllegalArgumentException("Map changed");
            }
            Map<String, OnlineMeasurement> measurements = channel.measurements;
            String id = msg.path("id").asText("");
            OnlineMeasurement before = measurements.get(id);
            if (before != null && !before.ownerId().equals(client.playerId)) {
                throw new IllegalArgumentException("Only the owner or DM may edit this measurement");
            }
            String action = msg.path("action").asText("");
            if ("delete".equals(action)) {
                if (before == null) throw new IllegalArgumentException("Measurement not found");
                measurements.remove(id);
            } else if ("upsert".equals(action)) {
                if (before == null && measurements.size() >= 500) {
                    throw new IllegalArgumentException("Measurement limit reached; delete old measurements");
                }
                measurements.put(id, OnlineMeasurement.parse(msg, client.playerId,
                        before == null ? campaign.player(client.playerId).getColor() : before.color()));
            } else throw new IllegalArgumentException("Unknown measurement action");
            publishMeasurements(channel);
            host.measurementsChanged();
        } catch (IllegalArgumentException ex) {
            sendTo(client.ctx, reject(cmdId, ex.getMessage(), null));
            sendTo(client.ctx, measurementsJson(channel));
        }
    }

    /** Ends all connections and login sessions of a player (kick, password reset). */
    public synchronized void kick(String playerId, String reason) {
        sessions.values().removeIf(playerId::equals);
        loginClaims.remove(playerId);
        for (Client client : new ArrayList<>(clients.values())) {
            if (client.dmActorId == null && client.playerId.equals(playerId)) {
                sendTo(client.ctx, "{\"type\":\"kicked\",\"reason\":" + MAPPER.valueToTree(reason) + "}");
                clients.remove(client.ctx.sessionId());
                closeAfterFlush(client.ctx, 1008, reason);
            }
        }
        host.rosterChanged();
        publishRoster();
    }

    /** Recent chat the DM may see: public messages and whispers to or from the DM, with secret rolls unmasked. */
    public List<JsonNode> dmHistory(int limit) {
        Campaign c = campaign;
        List<JsonNode> result = new ArrayList<>();
        if (c == null) {
            return result;
        }
        for (JsonNode entry : store.historyTail(c.getId(), limit)) {
            String to = entry.path("toId").asText("");
            if (to.isEmpty() || "dm".equals(to) || "dm".equals(entry.path("fromId").asText())) {
                ObjectNode copy = ((ObjectNode) entry).deepCopy();
                copy.set("dmActions", chatActions.summary(new ChatActionReports.Ref(entry.path("id").asLong(), entry.path("ts").asLong())));
                result.add(copy);
            }
        }
        return result;
    }

    /** DM chat message, public or whispered to one player. */
    public void dmChat(String text, String toPlayerId) {
        if (text == null || text.isBlank()) {
            return;
        }
        ObjectNode message = chatMessage("dm", "DM", toPlayerId, clip(text));
        deliver(message, toPlayerId);
    }

    /** Sends a public, clickable reaction-roll prompt without publishing a target Difficulty. */
    public void dmReactionPrompt(String trait) {
        if (!List.of("Strength", "Agility", "Finesse", "Instinct", "Presence", "Knowledge").contains(trait)) {
            throw new IllegalArgumentException("Unsupported reaction trait.");
        }
        ObjectNode message = chatMessage("dm", "DM", null, TextCatalog.sharedText("chat.reactionPrompt", Map.of("trait", trait)));
        message.set("reactionPrompt", MAPPER.createObjectNode().put("trait", trait));
        deliver(message, null);
    }

    /** Links an adversary feature in the public chat as a plain-text card; returns an error message or {@code null}. */
    public synchronized String dmShareAdversaryFeature(String adversary, String name, String classification, String text) {
        if (campaign == null) return "No online session is running.";
        if (name == null || name.isBlank()) return "The feature has no name.";
        String plain = text == null ? "" : text.replaceAll("\\[([^\\]]+)]\\([^)\\s]*\\)", "$1")
                .replace("**", "").replace("__", "")
                .replaceAll("[ \\t\\u00A0]+", " ").replaceAll("\\s*\\n\\s*", "\n").strip();
        ObjectNode item = MAPPER.createObjectNode().put("name", name.strip())
                .put("source", "Adversary - " + adversary).put("text", plain);
        ArrayNode badges = item.putArray("badges");
        if (classification != null && !classification.isBlank()) badges.add(classification.strip());
        ArrayNode sections = item.putArray("sections");
        if (!plain.isEmpty()) sections.addObject().put("text", plain);
        try {
            publishSharedCard("dm", "DM", "", "Adversary - " + adversary, "feature", item, 0, "", true);
            return null;
        } catch (IOException e) {
            return "Could not post the feature to the chat: " + e.getMessage();
        }
    }

    /** Host-only moderation; deliberately not exposed through any player HTTP or socket command. */
    public synchronized String dmDeleteMessage(long id, long timestamp) {
        Campaign c = campaign;
        if (c == null) {
            return "No online session is running.";
        }
        JsonNode entry = dmHistory(Integer.MAX_VALUE).stream()
                .filter(m -> m.path("id").asLong(-1) == id && m.path("ts").asLong() == timestamp)
                .findFirst().orElse(null);
        if (entry == null) {
            return "Chat message no longer exists or is not visible to the DM.";
        }
        try {
            store.deleteHistoryEntry(c.getId(), id, timestamp);
        } catch (IOException e) {
            return "Could not delete chat message: " + e.getMessage();
        }
        sharedCards.values().removeIf(m -> m.path("id").asLong(-1) == id && m.path("ts").asLong() == timestamp);
        ObjectNode deleted = MAPPER.createObjectNode().put("type", "chatDeleted").put("id", id).put("ts", timestamp);
        String to = entry.path("toId").asText("");
        String from = entry.path("fromId").asText("");
        for (Client client : clients.values()) {
            if (to.isEmpty() || to.equals(client.playerId) || from.equals(client.playerId)) {
                sendTo(client.ctx, deleted.toString());
            }
        }
        toDm(deleted);
        chatActions.delete(new ChatActionReports.Ref(id, timestamp));
        return null;
    }

    /**
     * DM dice roll, public or whispered. A secret roll is shown to players with the dice but no numbers: the
     * message carries {@code secret:true}, zeroed dice and total, and an expression without modifiers. The real
     * values live in {@code secretReal}, which is persisted for the DM but never sent to a player.
     *
     * @return an error message, or {@code null} when the roll was made
     */
    public String dmRoll(String expression, String toPlayerId, boolean secret) {
        DiceRoller.Result result;
        try {
            result = DiceRoller.roll(expression, config.maxDice(), diceRandom);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String to = toPlayerId == null || toPlayerId.isEmpty() ? null : toPlayerId;
        if (to != null && clients.values().stream().noneMatch(client -> to.equals(client.playerId))) {
            return "Whisper recipient is offline. Choose another recipient.";
        }
        ObjectNode out = MAPPER.createObjectNode();
        synchronized (this) {
            out.put("id", ++chatId);
        }
        out.put("type", "roll").put("ts", System.currentTimeMillis());
        out.put("fromId", "dm").put("from", "DM");
        putRecipient(out, to);
        ArrayNode rolls = MAPPER.createArrayNode();
        result.rolls().forEach(rolls::add);
        if (secret) {
            out.put("secret", true);
            out.put("expression", maskExpression(result.expression()));
            ArrayNode hidden = out.putArray("rolls");
            result.rolls().forEach(v -> hidden.add(0));
            out.put("total", 0);
            ObjectNode real = out.putObject("secretReal");
            real.put("expression", result.expression());
            real.set("rolls", rolls);
            real.put("total", result.total());
        } else {
            out.put("expression", result.expression());
            out.set("rolls", rolls);
            out.put("total", result.total());
        }
        deliver(out, to);
        return null;
    }

    private static final java.util.regex.Pattern DICE_TERM =
            java.util.regex.Pattern.compile("([+-]?)(\\d*d\\d+(?:kh\\d+)?)");

    /** Keeps only the dice terms of an expression, so a secret roll does not leak its modifiers. */
    static String maskExpression(String expression) {
        StringBuilder out = new StringBuilder();
        java.util.regex.Matcher matcher = DICE_TERM.matcher(expression);
        while (matcher.find()) {
            if (out.isEmpty()) {
                out.append("-".equals(matcher.group(1)) ? "-" : "").append(matcher.group(2));
            } else {
                out.append("-".equals(matcher.group(1)) ? "-" : "+").append(matcher.group(2));
            }
        }
        return out.isEmpty() ? "?" : out.toString();
    }

    /** The message as players may see it: without the DM-only real values of a secret roll. */
    static JsonNode playerView(JsonNode message) {
        if (message.has("secretReal") && message instanceof ObjectNode node) {
            ObjectNode copy = node.deepCopy();
            copy.remove("secretReal");
            return copy;
        }
        return message;
    }

    // ---- HTTP ----

    private static String cookieValue(String header) {
        if (header == null) {
            return null;
        }
        for (String part : header.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(OnlineProtocol.COOKIE + "=")) {
                return trimmed.substring(OnlineProtocol.COOKIE.length() + 1);
            }
        }
        return null;
    }

    private String playerOf(String token) {
        return token == null ? null : sessions.get(token);
    }

    private LoginClaim loginClaim(String playerId) {
        LoginClaim claim = loginClaims.get(playerId);
        if (claim != null && claim.expiresAt() <= System.currentTimeMillis()) {
            loginClaims.remove(playerId);
            return null;
        }
        return claim;
    }

    private synchronized void onDisconnect(String sessionId) {
        OnlineOutbox outbox = outboxes.remove(sessionId);
        if (outbox != null) outbox.discard();
        if (dmChatClients.remove(sessionId) != null) return;
        Client removed = clients.remove(sessionId);
        if (removed != null) {
            if (removed.dmActorId != null) return;
            chatActions.disconnect(sessionId).forEach(this::toDm);
            if (clients.values().stream().noneMatch(client -> client.dmActorId == null && client.playerId.equals(removed.playerId))) {
                loginClaims.remove(removed.playerId);
            }
            host.rosterChanged();
            publishRoster();
        }
    }

    private void json(Context ctx, int status, JsonNode body) {
        ctx.status(status).contentType("application/json").result(body.toString());
    }

    private ObjectNode errorBody(String message) {
        return MAPPER.createObjectNode().put("error", message);
    }

    private synchronized void handleSession(Context ctx) {
        Campaign c = campaign;
        ObjectNode body = MAPPER.createObjectNode();
        body.put("protocol", OnlineProtocol.VERSION);
        body.put("sessionName", config.sessionName());
        body.put("campaignName", c == null ? "" : c.getName());
        body.put("paused", paused);
        body.put("maxPlayers", config.maxPlayers());
        ArrayNode players = body.putArray("players");
        if (c != null) {
            for (Campaign.Player player : c.getPlayers()) {
                if (loginClaim(player.getId()) == null) {
                    players.addObject().put("id", player.getId()).put("name", player.getName());
                }
            }
        }
        ctx.header("Cache-Control", "no-store");
        json(ctx, 200, body);
    }

    /**
     * Address used for login rate limiting. A local tunnel such as cloudflared makes every request arrive from
     * loopback, so the client address Cloudflare reports is trusted only on loopback connections.
     */
    static String loginClientAddress(String remoteAddr, String cfConnectingIp) {
        String remote = remoteAddr == null ? "" : remoteAddr;
        if (!isLoopbackLiteral(remote) || cfConnectingIp == null) {
            return remote;
        }
        String forwarded = cfConnectingIp.strip();
        if (forwarded.isEmpty() || forwarded.length() > 45 || !forwarded.matches("[0-9A-Fa-f:.]+")) {
            return remote;
        }
        return "cf:" + forwarded.toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean isLoopbackLiteral(String address) {
        String a = address.startsWith("[") && address.endsWith("]") ? address.substring(1, address.length() - 1) : address;
        return a.startsWith("127.") || a.equals("::1") || a.equals("0:0:0:0:0:0:0:1") || a.startsWith("::ffff:127.");
    }

    private void handleLogin(Context ctx) {
        JsonNode body;
        try {
            body = MAPPER.readTree(ctx.body());
        } catch (IOException e) {
            json(ctx, 400, errorBody("Invalid request"));
            return;
        }
        String playerId = body.path("playerId").asText("");
        String password = body.path("password").asText("");
        String ipKey = "ip:" + loginClientAddress(ctx.req().getRemoteAddr(), ctx.header("CF-Connecting-IP"));
        String playerKey = "player:" + playerId;
        long wait = Math.max(limiter.retryAfterSeconds(ipKey), limiter.retryAfterSeconds(playerKey));
        if (wait > 0) {
            ObjectNode out = errorBody("Too many failed attempts");
            out.put("retryAfterSeconds", wait);
            ctx.header("Retry-After", String.valueOf(wait));
            json(ctx, 429, out);
            return;
        }
        Campaign c = campaign;
        Campaign.Player player = c == null ? null : c.player(playerId);
        boolean ok = player != null && PasswordHasher.verify(password, player.getPasswordHash());
        if (!ok) {
            limiter.recordFailure(ipKey);
            limiter.recordFailure(playerKey);
            json(ctx, 401, errorBody("Wrong player or password"));
            return;
        }
        limiter.recordSuccess(ipKey);
        limiter.recordSuccess(playerKey);
        synchronized (this) {
            LoginClaim claim = loginClaim(playerId);
            String existingToken = ctx.cookie(OnlineProtocol.COOKIE);
            if (claim != null && !claim.token().equals(existingToken)) {
                json(ctx, 409, errorBody("This player account is already connected. Choose another player."));
                return;
            }
            String token;
            if (claim != null) {
                token = claim.token();
            } else {
                byte[] raw = new byte[32];
                secureRandom.nextBytes(raw);
                token = HexFormat.of().formatHex(raw);
                sessions.values().removeIf(playerId::equals);
                sessions.put(token, playerId);
            }
            long expiresAt = claim != null && claim.expiresAt() == Long.MAX_VALUE
                    ? Long.MAX_VALUE : System.currentTimeMillis() + loginReservationMillis;
            loginClaims.put(playerId, new LoginClaim(token, expiresAt));
            ctx.header("Set-Cookie", OnlineProtocol.COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict");
            json(ctx, 200, MAPPER.createObjectNode().put("playerId", player.getId()).put("playerName", player.getName()));
        }
    }

    private synchronized void handleLogout(Context ctx) {
        String token = ctx.cookie(OnlineProtocol.COOKIE);
        String playerId = playerOf(token);
        if (playerId != null) {
            kick(playerId, "Logged out");
        }
        ctx.header("Set-Cookie", OnlineProtocol.COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
        json(ctx, 200, MAPPER.createObjectNode().put("ok", true));
    }

    private String requirePlayer(Context ctx) {
        String authorization = ctx.header("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            DmSheetGrant grant = dmSheetGrant(ctx.req().getRemoteAddr(), authorization.substring(7));
            if (grant != null) {
                String path = ctx.path();
                if (path.equals("/api/preferences") || path.equals("/api/sheet/" + grant.actorId())
                        || path.equals("/api/sheet/" + grant.actorId() + "/demiplane")
                        || path.equals("/api/actors/" + grant.actorId() + "/artwork")
                        || path.equals("/api/copycat/" + grant.actorId())
                        || path.equals("/api/splendor/" + grant.actorId())
                        || path.equals("/api/death-move/" + grant.actorId())
                        || path.startsWith("/api/compendium") || path.equals("/api/texts") || path.startsWith("/a/") || path.startsWith("/t/"))
                    return grant.ownerId();
                if (List.of("/api/feature", "/api/death-move", "/api/death-recovery", "/api/damage-taken",
                        "/api/chat-cards", "/api/roll-reward", "/api/automation/batch").contains(path)) {
                    try {
                        JsonNode body = MAPPER.readTree(ctx.body());
                        if (body != null && grant.actorId().equals(body.path("actorId").asText())) return grant.ownerId();
                    } catch (IOException e) {
                        json(ctx, 400, errorBody("Invalid character sheet request."));
                        return null;
                    }
                }
                json(ctx, 403, errorBody("This DM sheet can only control its own character."));
                return null;
            }
            json(ctx, 403, errorBody("The DM sheet session has expired. Close and reopen it while hosting."));
            return null;
        }
        String playerId = playerOf(ctx.cookie(OnlineProtocol.COOKIE));
        if (playerId == null) {
            json(ctx, 401, errorBody("Login required"));
            return null;
        }
        String path = ctx.path();
        String actorId = null;
        if ("PUT".equals(ctx.method().name()) && (path.startsWith("/api/sheet/") || path.startsWith("/api/actors/"))) {
            actorId = ctx.pathParam("id");
        } else if (List.of("/api/feature", "/api/death-move", "/api/death-recovery", "/api/damage-taken",
                "/api/chat-cards", "/api/roll-reward", "/api/automation/batch").contains(path)
                || path.startsWith("/api/chat-cards/") && path.endsWith("/grab")) {
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request != null) actorId = request.path("actorId").asText(null);
            } catch (IOException e) {
                json(ctx, 400, errorBody("Invalid character request."));
                return null;
            }
        }
        Campaign.Actor actor = campaign == null ? null : campaign.actor(actorId);
        if (actor != null && actor.isDisabled()) {
            json(ctx, 403, errorBody("This actor is disabled and its sheet is read-only."));
            return null;
        }
        return playerId;
    }

    private synchronized void handlePreferences(Context ctx, boolean save) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        ctx.header("Cache-Control", "no-store");
        String authorization = ctx.header("Authorization");
        boolean dm = authorization != null && authorization.startsWith("Bearer ");
        Campaign.Player player = dm ? null : campaign.player(playerId);
        if (!dm && player == null) {
            json(ctx, 403, errorBody("The player account is no longer available."));
            return;
        }
        String previous = dm ? campaign.getDmDomainCardView() : player.getDomainCardView();
        if (save) {
            try {
                JsonNode request = MAPPER.readTree(ctx.body());
                JsonNode value = request == null ? null : request.get("domainCardView");
                if (value == null || !value.isTextual() || !List.of("card", "list").contains(value.asText())) {
                    json(ctx, 400, errorBody("Domain card view must be card or list."));
                    return;
                }
                if (dm) campaign.setDmDomainCardView(value.asText());
                else player.setDomainCardView(value.asText());
            } catch (IOException e) {
                json(ctx, 400, errorBody("Invalid preference request."));
                return;
            }
            try {
                store.save(campaign);
            } catch (IOException e) {
                if (dm) campaign.setDmDomainCardView(previous);
                else player.setDomainCardView(previous);
                json(ctx, 500, errorBody("Could not save the domain card view preference: " + e.getMessage()));
                return;
            }
        }
        String view = dm ? campaign.getDmDomainCardView() : player.getDomainCardView();
        json(ctx, 200, MAPPER.createObjectNode()
                .put("userId", dm ? "dm:" + campaign.getId() : playerId)
                .put("domainCardView", "list".equals(view) ? "list" : "card"));
    }

    private static final java.util.regex.Pattern COMPENDIUM_NAME = java.util.regex.Pattern.compile("[a-z0-9-]{1,64}");

    private synchronized void handleNotes(Context ctx, String operation) {
        String player = requirePlayer(ctx);
        if (player == null) return;
        ctx.header("Cache-Control", "no-store");
        Campaign c = campaign;
        if (c == null || c.player(player) == null) {
            json(ctx, 403, errorBody("Campaign player is unavailable."));
            return;
        }
        try {
            Object result;
            if ("list".equals(operation)) {
                result = notes.list(c.getId(), player);
            } else if ("read".equals(operation)) {
                result = notes.read(c.getId(), player, ctx.queryParam("path"));
            } else {
                if (ctx.bodyAsBytes().length > CampaignNotes.MAX_TEXT_BYTES * 6 + 4096) {
                    json(ctx, 413, errorBody("Note request is too large."));
                    return;
                }
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject())
                    throw new CampaignNotes.Rejected(400, "Invalid note request.");
                String path = noteString(request, "path");
                result = switch (noteString(request, "action")) {
                    case "create" -> {
                        if (!request.path("folder").isBoolean())
                            throw new CampaignNotes.Rejected(400, "Specify whether to create a note or folder.");
                        yield notes.create(c.getId(), player, path, noteString(request, "name"), request.path("folder").asBoolean());
                    }
                    case "rename" -> notes.rename(c.getId(), player, path, noteString(request, "name"));
                    case "delete" -> {
                        notes.delete(c.getId(), player, path);
                        yield Map.of("ok", true);
                    }
                    case "save" -> notes.save(c.getId(), player, path, noteString(request, "text"), noteString(request, "revision"));
                    default -> throw new CampaignNotes.Rejected(400, "Unknown notes action.");
                };
            }
            json(ctx, 200, MAPPER.valueToTree(result));
        } catch (CampaignNotes.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid note request JSON."));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not access campaign notes. Your changes were not confirmed; reload before retrying."));
        }
    }

    private static String noteString(JsonNode request, String field) {
        if (!request.path(field).isTextual())
            throw new CampaignNotes.Rejected(400, "Missing or invalid notes field: " + field);
        return request.path(field).textValue();
    }

    private void handleCompendiumIndex(Context ctx) {
        if (!isDmCompendium(ctx) && requirePlayer(ctx) == null) {
            return;
        }
        ArrayNode categories = MAPPER.createArrayNode();
        HostCatalog.Snapshot catalogs;
        try {
            catalogs = catalogs();
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read catalog revisions."));
            return;
        }
        for (String name : catalogs.categories()) {
            if (!COMPENDIUM_NAME.matcher(name).matches()) continue;
            try {
                ObjectNode category = catalogs.summary(name);
                if (category != null) categories.add(category);
            } catch (IOException ignored) {
                // A malformed homebrew file is skipped, never served from a stale revision.
            }
        }
        ObjectNode body = MAPPER.createObjectNode();
        body.set("categories", categories);
        // The DM window polls the index; a content revision picks up direct JSON file edits.
        if (isDmCompendium(ctx)) {
            try {
                StringBuilder revisions = new StringBuilder();
                for (String category : CatalogFiles.CATEGORIES) {
                    String revision = catalogs.revision(category);
                    if (revision != null) revisions.append(category).append(revision);
                }
                body.put("revision", CampaignStore.sha256(revisions.toString().getBytes(StandardCharsets.UTF_8)));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not read catalog revisions."));
                return;
            }
        }
        if (catalogNotModified(ctx, CampaignStore.sha256(body.toString().getBytes(StandardCharsets.UTF_8)))) return;
        json(ctx, 200, body);
    }

    private boolean catalogNotModified(Context ctx, String revision) {
        String etag = "\"" + revision + "\"";
        ctx.header("Cache-Control", "private, no-cache");
        ctx.header("Vary", "Cookie, Authorization");
        ctx.header("ETag", etag);
        String matches = ctx.header("If-None-Match");
        if (matches != null) for (String match : matches.split(",")) {
            String value = match.strip();
            if (value.startsWith("W/")) value = value.substring(2);
            if (etag.equals(value) || "*".equals(value)) {
                ctx.status(304);
                return true;
            }
        }
        return false;
    }

    /**
     * Task TX2a: the shared texts file ({@code texts.json} of the catalog folder, validated by {@link TextCatalog}) for players, the
     * DM's compendium and DM-opened sheets, with the catalogs' revision headers. Task TX2c: the session's snapshot the host itself
     * uses (read when hosting started), so pages and host agree for the whole session.
     */
    private void handleTexts(Context ctx) {
        if (!isDmCompendium(ctx) && !isDmChat(ctx) && requirePlayer(ctx) == null) {
            return;
        }
        try {
            byte[] bytes = (texts != null ? texts : TextCatalog.current()).bytes();
            if (catalogNotModified(ctx, CampaignStore.sha256(bytes))) return;
            ctx.status(200).contentType("application/json").result(bytes);
        } catch (TextCatalog.InvalidTexts e) {
            LOG.warning(e.getMessage());
            json(ctx, 500, errorBody(e.getMessage()));
        }
    }

    private void handleCompendiumCategory(Context ctx) {
        if (!isDmCompendium(ctx) && requirePlayer(ctx) == null) {
            return;
        }
        String name = ctx.pathParam("category");
        if (host.compendiumDirectory() == null || !COMPENDIUM_NAME.matcher(name).matches()) {
            json(ctx, 404, errorBody("Unknown compendium category"));
            return;
        }
        try {
            HostCatalog.Snapshot catalogs = catalogs();
            byte[] bytes = catalogs.bytes(name);
            if (bytes == null) {
                json(ctx, 404, errorBody("Unknown compendium category"));
                return;
            }
            if (catalogNotModified(ctx, catalogs.revision(name))) return;
            ctx.status(200).contentType("application/json").result(bytes);
        } catch (IOException e) {
            json(ctx, 500, errorBody("Compendium unavailable"));
        }
    }

    private synchronized void handleSheet(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) {
            return;
        }
        Campaign c = campaign;
        Campaign.Actor actor = c == null ? null : c.actor(ctx.pathParam("id"));
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            json(ctx, 404, errorBody("Unknown actor"));
            return;
        }
        ctx.header("Cache-Control", "no-store");
        try {
            Map<String, ObjectNode> grants = new java.util.LinkedHashMap<>();
            normalizeDeathChanges(grants);
            if (!grants.isEmpty()) {
                persistFeatureSheets(grants, null, false);
                for (var entry : grants.entrySet()) sendFeatureState(c.actor(entry.getKey()), entry.getValue());
            }
            json(ctx, 200, sheetState(actor));
        } catch (SheetReferences.MissingReference e) {
            json(ctx, 500, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the character sheet."));
            return;
        }
    }

    private ObjectNode sheetState(Campaign.Actor actor) throws IOException {
        String stored = store.loadSheet(campaign.getId(), actor.getId());
        ObjectNode body = MAPPER.createObjectNode().put("actorId", actor.getId()).put("saved", true)
                .put("name", actor.getName()).put("testingCharacter", actor.isTestingCharacter())
                .put("disabled", actor.isDisabled()).put("version", sheetVersion(stored, actor));
        if (stored == null) body.putNull("sheet");
        else {
            ObjectNode sheet = hydrateSheet(actor.getId(), stored);
            setSheetName(sheet, actor.getName());
            body.set("sheet", sheet);
        }
        return body;
    }

    private void actionResponse(Context ctx, String playerId, Campaign.Actor actor) {
        ObjectNode response = MAPPER.createObjectNode().put("ok", true);
        if ("1".equals(ctx.header("X-DMMT-Sheet-Response")) && actor != null
                && playerId.equals(actor.getOwnerId())) {
            try {
                ObjectNode state = sheetState(actor);
                ObjectNode representation = response.putObject("sheetState");
                for (String field : List.of("actorId", "version", "sheet", "testingCharacter"))
                    representation.set(field, state.get(field));
            } catch (IOException | RuntimeException e) {
                // The action is already committed. Fall back to the legacy refresh, never report a failed mutation.
                LOG.log(java.util.logging.Level.WARNING, "Could not include the committed sheet response", e);
            }
        }
        ctx.header("Cache-Control", "no-store");
        json(ctx, 200, response);
    }

    static final int MAX_SHEET_BYTES = 1024 * 1024;
    private final java.util.concurrent.Semaphore demiplaneDownloads = new java.util.concurrent.Semaphore(2);

    private void handleDemiplaneImport(Context ctx) {
        ctx.header("Cache-Control", "no-store");
        synchronized (this) {
            String playerId = requirePlayer(ctx);
            if (playerId == null) return;
            Campaign.Actor actor = campaign == null ? null : campaign.actor(ctx.pathParam("id"));
            if (actor == null || !playerId.equals(actor.getOwnerId()) || actor.isDisabled()) {
                json(ctx, 403, errorBody("Only an enabled actor's owner can import its character."));
                return;
            }
            try {
                String stored = store.loadSheet(campaign.getId(), actor.getId());
                JsonNode sheet = stored == null ? MAPPER.createObjectNode() : MAPPER.readTree(stored);
                if (!sheet.path("className").asText("").isBlank()
                        || sheet.path("mancer").path("done").asBoolean(false)) {
                    json(ctx, 409, errorBody("Import is only available before creating this character."));
                    return;
                }
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not check the actor's current sheet."));
                return;
            }
        }
        if (ctx.bodyAsBytes().length > 4096) {
            json(ctx, 413, errorBody("The import link is too long."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.path("url").isTextual())
                throw new IllegalArgumentException("Enter a Demiplane character link.");
            if (!demiplaneDownloads.tryAcquire()) {
                json(ctx, 429, errorBody("Other character imports are in progress. Try again shortly."));
                return;
            }
            try { json(ctx, 200, DemiplaneImport.fetch(request.path("url").textValue())); }
            finally { demiplaneDownloads.release(); }
        } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid import request: " + e.getMessage()));
        } catch (IOException e) {
            json(ctx, 502, errorBody("Could not import from Demiplane: " + e.getMessage()));
        }
    }

    private synchronized void handleSheetSave(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) {
            return;
        }
        Campaign c = campaign;
        Campaign.Actor actor = c == null ? null : c.actor(ctx.pathParam("id"));
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            json(ctx, 403, errorBody("Not your actor"));
            return;
        }
        byte[] bytes = ctx.bodyAsBytes();
        if (bytes.length > MAX_SHEET_BYTES) {
            json(ctx, 413, errorBody("Sheet is too large"));
            return;
        }
        try {
            JsonNode sheet = MAPPER.readTree(bytes);
            if (sheet == null || !sheet.isObject()) {
                json(ctx, 400, errorBody("Sheet must be a JSON object"));
                return;
            }
            String expected = ctx.header("If-Match");
            boolean patch = "1".equals(ctx.header("X-DMMT-Sheet-Patch"));
            if (patch && expected == null) {
                json(ctx, 428, errorBody("A compact sheet save requires If-Match. Reload the sheet before saving."));
                return;
            }
            if (patch && !expected.matches("\"[0-9a-f]{64}\"")) {
                json(ctx, 400, errorBody("Invalid sheet version. Reload the sheet before saving."));
                return;
            }
            String stored = store.loadSheet(c.getId(), actor.getId());
            ObjectNode previous = stored == null ? MAPPER.createObjectNode() : hydrateSheet(actor.getId(), stored);
            String previousVersion = sheetVersion(stored, actor);
            if (expected != null && !expected.equals(previousVersion)) {
                ObjectNode conflict = errorBody("The character sheet changed in another window. Latest sheet loaded; please reapply your edit.");
                setSheetName(previous, actor.getName());
                conflict.set("sheet", previous);
                conflict.put("version", previousVersion);
                json(ctx, 409, conflict);
                return;
            }
            if (patch) {
                ObjectNode original = stored == null ? MAPPER.createObjectNode() : (ObjectNode) MAPPER.readTree(stored);
                sheet = applySheetPatch(original, sheet);
                if (MAPPER.writeValueAsBytes(sheet).length > MAX_SHEET_BYTES) {
                    json(ctx, 413, errorBody("Sheet is too large"));
                    return;
                }
            }
            refreshCatalogSheet((ObjectNode) sheet, previous);
            if (sheet.path("inventoryRevision").asLong(0) != previous.path("inventoryRevision").asLong(0)
                    || sheet.path("compendiumRevision").asLong(0) != previous.path("compendiumRevision").asLong(0)
                    || sheet.path("featureRevision").asLong(0) != previous.path("featureRevision").asLong(0)) {
                ObjectNode conflict = errorBody("Inventory, domain cards or feature state changed on the host. Refresh the sheet before saving.");
                conflict.set("sheet", previous);
                json(ctx, 409, conflict);
                return;
            }
            CopycatCards.preserveSave((ObjectNode) sheet, previous);
            SpecialCardActions.preserveSave((ObjectNode) sheet, previous, actor.isTestingCharacter(), expected != null);
            SplendorActions.preserveSave((ObjectNode) sheet, previous);
            DmEffectProtection.validate(previous, sheet, null);
            BoneValorRules.validateSave(previous, (ObjectNode) sheet);
            String problem = CharacterSheetRules.problem(sheet, previous, actor.isTestingCharacter(), c);
            if (problem != null) {
                json(ctx, 403, errorBody(problem));
                return;
            }
            ObjectNode saved = (ObjectNode) sheet;
            JsonNode requestedName = saved.get("name");
            if (requestedName != null && (!requestedName.isTextual() || requestedName.asText().isBlank())) {
                json(ctx, 400, errorBody("Character name must not be empty."));
                return;
            }
            String name = actor.getName();
            if (requestedName != null && (expected != null || !requestedName.asText().equals(previous.path("name").asText()))
                    && !requestedName.asText().equals(actor.getName())) {
                name = requestedName.asText().trim();
            }
            setSheetName(saved, name);
            boolean renamed = !name.equals(actor.getName());
            validateDeathSave(saved, previous);
            LinkedGrants.validateSave(saved, previous);
            if (!saved.has("scars") && previous.has("scars"))
                saved.set("scars", previous.get("scars"));
            JsonNode scars = saved.path("scars");
            if (!scars.isMissingNode() && (!scars.isInt() || scars.asInt() < 0
                    || scars.asInt() > saved.path("hope").path("total").asInt(6))) {
                json(ctx, 400, errorBody("Scars must be a whole number between zero and the total Hope slots."));
                return;
            }
            saved.remove("transferClaims");
            if (previous.has("transferClaims"))
                saved.set("transferClaims", previous.get("transferClaims"));
            ObjectNode beforeNormalization = saved.deepCopy();
            Map<String, ObjectNode> changes = new java.util.LinkedHashMap<>();
            changes.put(actor.getId(), saved);
            List<String> deathReports = normalizeDeathChanges(changes);
            if (!saved.equals(beforeNormalization) || changes.size() > 1
                    || saved.path("longRestRevision").asLong() != previous.path("longRestRevision").asLong()
                    || !saved.path("pendingDeathRoll").equals(previous.path("pendingDeathRoll"))) {
                ObjectNode report = deathReports.isEmpty() ? null : deathStateMessage(playerId, campaign.player(playerId).getName(),
                        actor.getName(), deathReports);
                persistFeatureSheets(changes, report, report != null, null, renamed ? actor : null, name);
                for (var entry : changes.entrySet()) sendFeatureState(c.actor(entry.getKey()), entry.getValue());
                if (report != null) deliver(report, null, false);
            } else {
                if (renamed) store.renameActor(c, actor, name, saved);
                else store.saveSheet(c.getId(), actor.getId(), saved.toString());
                host.actorSheetChanged(actor.getId());
            }
            if (renamed || !sheetPronouns(saved).equals(sheetPronouns(previous))) {
                publishRoster();
                host.rosterChanged();
            }
            if (renamed) {
                host.campaignChanged(c);
            }
            stockChanged(actor.getId());
            ctx.header("Cache-Control", "no-store");
            json(ctx, 200, sheetState(actor));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid sheet"));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (SheetReferences.MissingReference e) {
            json(ctx, 500, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read or save the character sheet."));
        }
    }

    private static String sheetVersion(String stored, Campaign.Actor actor) {
        return "\"" + CampaignStore.sha256((stored == null ? "actor:" + actor.getName() : stored)
                .getBytes(StandardCharsets.UTF_8)) + "\"";
    }

    static ObjectNode applySheetPatch(ObjectNode original, JsonNode patch) {
        if (!(patch.path("fields") instanceof ObjectNode fields) || !patch.path("removed").isArray()
                || patch.size() != 2)
            throw new IllegalArgumentException("A compact sheet save requires fields and removed.");
        ObjectNode result = original.deepCopy();
        Set<String> removed = new java.util.HashSet<>();
        for (JsonNode key : patch.path("removed")) {
            if (!key.isTextual() || !sheetPatchKey(key.asText()) || !removed.add(key.asText())
                    || fields.has(key.asText()))
                throw new IllegalArgumentException("Invalid removed sheet field.");
            result.remove(key.asText());
        }
        var updates = fields.fields();
        while (updates.hasNext()) {
            var entry = updates.next();
            if (!sheetPatchKey(entry.getKey())) throw new IllegalArgumentException("Invalid changed sheet field.");
            result.set(entry.getKey(), entry.getValue().deepCopy());
        }
        return result;
    }

    private static boolean sheetPatchKey(String key) {
        return !key.isBlank() && key.length() <= 256 && key.chars().noneMatch(Character::isISOControl)
                && !List.of("__proto__", "prototype", "constructor").contains(key);
    }

    static void setSheetName(ObjectNode sheet, String name) {
        sheet.put("name", name);
        if (sheet.path("description") instanceof ObjectNode description) description.put("Name", name);
    }

    /** Rename from the desktop actor tree under the same lock as sheet saves. */
    public synchronized void renameActor(String actorId, String name) throws IOException {
        Campaign.Actor actor = campaign.actor(actorId);
        if (actor == null) throw new IllegalArgumentException("Unknown actor.");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Enter a name.");
        String stored = store.loadSheet(campaign.getId(), actorId);
        ObjectNode sheet = stored == null ? null : (ObjectNode) MAPPER.readTree(stored);
        if (sheet != null) setSheetName(sheet, name);
        store.renameActor(campaign, actor, name, sheet);
        sheetChanged(actorId);
        publishRoster();
        host.campaignChanged(campaign);
    }

    public synchronized void sheetChanged(String actorId) {
        sheetChanged(actorId, null);
    }

    /** {@link #sheetChanged(String)} with the sheet just saved, when the caller has it (task K7: no read of the store). */
    private synchronized void sheetChanged(String actorId, JsonNode saved) {
        Campaign.Actor actor = campaign.actor(actorId);
        if (actor == null) return;
        host.actorSheetChanged(actorId);
        ObjectNode notification = MAPPER.createObjectNode().put("type", "sheetChanged").put("actorId", actorId);
        try {
            notification.put("version", sheetVersion(store.loadSheet(campaign.getId(), actorId), actor));
        } catch (IOException ignored) {
            // Legacy notifications remain useful when a version cannot be read.
        }
        String message = notification.toString();
        for (Client client : clients.values())
            if (client.fullSheets && actor.getOwnerId() != null && actor.getOwnerId().equals(client.playerId)
                    && (client.dmActorId == null || client.dmActorId.equals(actorId)))
                sendTo(client.ctx, message);
        broadcastLinkedActor(actor, saved);
    }

    /**
     * Task K7: the host-linked copies of the campaign's party members by actor ID, kept in memory while clients are connected
     * (built from the store when the first client joins) and updated from each saved sheet.
     */
    private final Map<String, ObjectNode> linkedCopies = new java.util.LinkedHashMap<>();
    private String linkedCampaignId;

    private boolean linkedMember(Campaign.Actor actor) {
        return !actor.isDisabled() && actor.getOwnerId() != null && campaign.player(actor.getOwnerId()) != null;
    }

    /** The host-linked copy of an active party member from its sheet (the store's when {@code sheet} is null), or null. */
    private ObjectNode linkedActor(Campaign.Actor actor, JsonNode sheet) {
        if (!linkedMember(actor)) return null;
        try {
            if (sheet == null) {
                String stored = store.loadSheet(campaign.getId(), actor.getId());
                if (stored == null) return null;
                sheet = MAPPER.readTree(stored);
            }
            // Task K8: a sheet without character data (one an effect started, selectTargets "anyActor") gets no copy, so the sheet knows
            // the character by identity only and offers it to anyActor alone, not as a party or allActors member.
            if (!LinkedActors.hasCharacter(sheet)) return null;
            ObjectNode copy = LinkedActors.snapshot(actor.getId(), actor.getName(), sheet);
            // Task Z5: the character's spent limited uses (restoreUse), as v1 Invigoration's listing named them. They go only to the
            // character's own player and to players of a character that can restore a use (linkedActorsMessage).
            copy.set("spentUses", linkedSpentUses(sheet));
            if (holdsRestoreUse(sheet)) linkedRestorers.add(actor.getId());
            else linkedRestorers.remove(actor.getId());
            return copy;
        } catch (IOException e) {
            return null;
        }
    }

    /** Task Z5: the party members whose sheet holds a source with a {@code restoreUse} step (they see every copy's spent uses). */
    private final Set<String> linkedRestorers = new java.util.HashSet<>();

    /**
     * Task Z5: whether a sheet holds a source that declares a {@code restoreUse} step: in its own automation, or in the catalog
     * automation of one of its domain cards (a stored sheet may keep a catalog card's automation as a reference).
     */
    private boolean holdsRestoreUse(JsonNode sheet) {
        if (sheet.toString().contains("\"restoreUse\"")) return true;
        for (String field : List.of("loadout", "vault"))
            for (JsonNode card : sheet.path(field)) {
                String name = card.path("name").asText("");
                if (name.isBlank()) continue;
                try {
                    if (catalogAutomation("card:" + name, name, MAPPER.nullNode()).toString().contains("\"restoreUse\"")) return true;
                } catch (IllegalArgumentException e) {
                    // An unreadable catalog grants nothing here.
                }
            }
        return false;
    }

    /** Task Z5: the most spent limited uses a host-linked copy lists. */
    static final int MAX_LINKED_SPENT_USES = 200;

    /**
     * Task Z5: the spent limited uses of a sheet as Invigoration lists them (`splendorLimitedFeature`: the v2 counters of a rest,
     * scene or session period, with the source's name, the uses spent and their maximum), without the text. A use of a DM-managed
     * effect is left out, so no player learns that effect's name. Task M3: v1 {@code usage} entries are no longer listed.
     */
    private ArrayNode linkedSpentUses(JsonNode sheet) {
        ArrayNode out = MAPPER.createArrayNode();
        if (!(sheet instanceof ObjectNode node)) return out;
        for (String key : SplendorActions.v2CounterKeys(sheet)) {
            if (out.size() >= MAX_LINKED_SPENT_USES) break;
            if (SplendorActions.dmManagedUse(sheet, key)) continue;
            ObjectNode feature;
            try {
                feature = splendorLimitedFeature(node, key);
            } catch (RuntimeException e) {
                // A use the listing cannot read (a malformed saved entry) is left out; the copy of the rest of the sheet still goes out.
                continue;
            }
            if (feature == null) continue;
            feature.remove("text");
            out.add(feature);
        }
        return out;
    }

    /** The current copies, rebuilt from the store when the campaign changed or no client held them. */
    private Map<String, ObjectNode> linkedCopies() {
        if (!campaign.getId().equals(linkedCampaignId)) {
            linkedCopies.clear();
            linkedRestorers.clear();
            // A copy of the actor list: the desktop host edits the campaign's actors on its own thread.
            for (Campaign.Actor actor : campaign.getActors().toArray(Campaign.Actor[]::new)) {
                ObjectNode copy = linkedActor(actor, null);
                if (copy != null) linkedCopies.put(actor.getId(), copy);
            }
            linkedCampaignId = campaign.getId();
        }
        return linkedCopies;
    }

    /**
     * Task K7: after a change of an actor's sheet every client gets the full set of copies under one outbox key, so a newer set
     * replaces one still queued and a burst of saves queues one message per connection. Runs under the server lock, as the set a
     * joining client gets (onConnect), so no older copy can follow a newer one.
     */
    private void broadcastLinkedActor(Campaign.Actor actor, JsonNode saved) {
        if (clients.isEmpty()) {
            linkedCampaignId = null;
            return;
        }
        Map<String, ObjectNode> copies = linkedCopies();
        ObjectNode copy = linkedActor(actor, saved);
        if (copy == null) {
            copies.remove(actor.getId());
            linkedRestorers.remove(actor.getId());
        } else copies.put(actor.getId(), copy);
        Map<String, String> messages = new java.util.HashMap<>();
        for (Client client : clients.values())
            sendLatestTo(client.ctx, LINKED_ACTORS_KEY, messages.computeIfAbsent(client.playerId, this::linkedActorsMessage));
    }

    private static final String LINKED_ACTORS_KEY = "linkedActors";

    /**
     * Task K7: the full set of host-linked copies (on joining and after each sheet change) for the player {@code playerId}. Task Z5: a
     * copy's spent uses are kept for the character's own player and, when the player has a character that can restore a use
     * ({@code restoreUse}), for every copy; otherwise they are left out.
     */
    private String linkedActorsMessage(String playerId) {
        Map<String, ObjectNode> copies = linkedCopies();
        Set<String> own = new java.util.HashSet<>();
        for (Campaign.Actor actor : campaign.getActors().toArray(Campaign.Actor[]::new))
            if (playerId != null && playerId.equals(actor.getOwnerId())) own.add(actor.getId());
        boolean restorer = own.stream().anyMatch(linkedRestorers::contains);
        List<ObjectNode> list = new ArrayList<>();
        copies.forEach((id, copy) -> {
            if (restorer || own.contains(id) || !copy.has("spentUses")) list.add(copy);
            else {
                ObjectNode hidden = copy.deepCopy();
                hidden.remove("spentUses");
                list.add(hidden);
            }
        });
        return LinkedActors.message(list, List.of(), true).toString();
    }

    private void validateDeathSave(ObjectNode saved, ObjectNode previous) {
        int permanent = previous.path("permanentHp").asInt();
        if (saved.has("permanentHp") && (!saved.path("permanentHp").isInt() || saved.path("permanentHp").asInt() != permanent))
            throw new IllegalArgumentException(TextCatalog.sharedText("sheet.blocked.permanentHp"));
        if (permanent > saved.path("hp").path("slots").asInt())
            throw new IllegalArgumentException("The HP track cannot have fewer slots than permanently marked HP.");
        if (previous.has("permanentHp")) saved.set("permanentHp", previous.get("permanentHp"));
        if (previous.has("spectralBlocked")) saved.set("spectralBlocked", previous.get("spectralBlocked"));
        saved.remove("pendingDeathRoll");
        if (previous.path("pendingDeathRoll").isObject()
                && saved.path("hp").path("on").asInt() >= previous.path("hp").path("on").asInt()
                && saved.path("stress").path("on").asInt() >= previous.path("stress").path("on").asInt())
            saved.set("pendingDeathRoll", previous.get("pendingDeathRoll"));
        int rest = DeathMoves.integer(saved, "longRestRevision", previous.path("longRestRevision").asInt());
        int oldRest = previous.path("longRestRevision").asInt();
        if (rest < oldRest || (long) rest > (long) oldRest + 1)
            throw new IllegalArgumentException("Refresh the sheet before reporting another long rest.");
        if (saved.has("longRestRevision") || previous.has("longRestRevision")) saved.put("longRestRevision", rest);
        boolean completedRest = rest == oldRest + 1
                || saved.path("shortRestsInRow").asInt() == previous.path("shortRestsInRow").asInt() + 1
                && saved.path("shortRestsInRow").asInt() <= 3;
        if (!completedRest) {
            for (JsonNode effect : previous.path("effects")) {
                if (effect.path("lockedHp").asInt() <= 0) continue;
                boolean retained = false;
                for (JsonNode current : saved.path("effects"))
                    if (effect.path("id").equals(current.path("id")) && effect.equals(current)) retained = true;
                if (!retained) throw new IllegalArgumentException(TextCatalog.sharedText("sheet.blocked.lockedHp", Map.of("effect", effect.path("name").asText())));
            }
        }
        if (saved.path("resources").has("death-mask")) {
            int tokens = DeathMoves.integer(saved.path("resources"), "death-mask", 0);
            if (tokens > 4) throw new IllegalArgumentException(TextCatalog.sharedText("sheet.blocked.deathMask"));
        }
    }

    private List<DeathMoves.Source> deathSources(ObjectNode sheet) throws IOException {
        return deathSources(sheet, new ArrayList<>());
    }

    /** Task RD4: the death-move sources; a source the host cannot use is left out and its problem logged and added to {@code problems}. */
    private List<DeathMoves.Source> deathSources(ObjectNode sheet, List<String> problems) throws IOException {
        java.nio.file.Path directory = host.compendiumDirectory();
        HostCatalog.Snapshot catalogs = directory == null ? null : catalogs();
        if (catalogs != null) catalogs.requireReadable();
        List<DeathMoves.Source> sources = deathSources(sheet, catalogs == null ? null : catalogs::automation, problems);
        JsonNode copycat = CopycatCards.activeCard(sheet, "Copycat");
        if (copycat != null && copycat.path("borrowedCard").isObject()) {
            String name = copycat.path("borrowedCard").path("card").path("name").asText();
            String key = "card:Copycat/" + name;
            // Task RD4: a borrowed v2 card's death move too (its saved state is the Copycat row's `<instance>/borrowed` record).
            String instance = copycat.path("instanceId").asText("");
            DeathMoves.Source borrowed = DeathMoves.source(key, name, featureSource(sheet, key).path("automation"), copycat, "domain-cards",
                    instance.isEmpty() ? "" : instance + "/borrowed", "borrowed", problems);
            if (borrowed != null) sources.add(borrowed);
        }
        for (String problem : problems) LOG.warning("Death moves: " + problem);
        return sources;
    }

    /**
     * The sheet's death-move sources other than Copycat's borrowed card, read as before R2 (P4 carried item 3): with a
     * compendium folder only the catalog copy counts, found by name in file order ({@code catalogByName}, null without a
     * folder, when the stored copy is read), so a hand-added row's stored {@code deathMove} does not count. The copy is read
     * through the P4 accessor: (task RD4) a v2 copy's death-move declaration, which wins over a stored copy as any catalog copy
     * does ({@link DeathMoves#source}; an invalid v2 copy or, task M3, a v1 copy is left out with its problem).
     */
    static List<DeathMoves.Source> deathSources(JsonNode sheet, java.util.function.Function<String, JsonNode> catalogByName) {
        return deathSources(sheet, catalogByName, new ArrayList<>());
    }

    static List<DeathMoves.Source> deathSources(JsonNode sheet, java.util.function.Function<String, JsonNode> catalogByName, List<String> problems) {
        List<DeathMoves.Source> sources = new ArrayList<>();
        for (String field : List.of("features", "heritage", "loadout", "activeArmor", "inventory")) {
            JsonNode values = sheet.path(field);
            Iterable<JsonNode> entries = values.isArray() ? values : values.isObject() ? List.of(values) : List.of();
            for (JsonNode entry : entries) {
                if ("inventory".equals(field) && entry.path("qty").asInt() <= 0) continue;
                String name = entry.path("name").asText();
                String kind = "loadout".equals(field) ? "card" : "activeArmor".equals(field) ? "armor"
                        : "inventory".equals(field) ? "item" : "feat";
                String category = "loadout".equals(field) ? "domain-cards" : "activeArmor".equals(field) ? "armor"
                        : "inventory".equals(field) ? ("consumable".equals(entry.path("type").asText()) ? "consumables" : "items")
                        : featureCategory(entry);
                String sourceKind = "loadout".equals(field) ? "card" : "activeArmor".equals(field) ? "armor"
                        : "inventory".equals(field) ? "item" : "heritage".equals(field) ? "heritage" : "feature";
                DeathMoves.Source source = DeathMoves.source(kind + ":" + name, name,
                        catalogByName == null ? entry.path("automation") : catalogByName.apply(name), entry, category,
                        entry.path("instanceId").asText(""), sourceKind, problems);
                if (source != null) sources.add(source);
            }
        }
        return sources;
    }

    private synchronized void handleDeathOptions(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        try {
            Campaign.Actor actor = ownedActor(playerId, ctx.pathParam("id"));
            ObjectNode sheet = storedSheet(actor.getId());
            List<String> problems = new ArrayList<>();
            List<DeathMoves.Source> sources = deathSources(sheet, problems);
            json(ctx, 200, DeathMoves.options(sheet, sources, problems));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not load death-move options. Check the host's Daggerheart configurations."));
        }
    }

    private synchronized void handleDeathRecovery(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
            json(ctx, 413, errorBody("Death recovery request is too large."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject() || !request.path("roll").isObject())
                throw new IllegalArgumentException("Invalid death recovery request.");
            Campaign.Actor actor = ownedActor(playerId, request.path("actorId").asText());
            ObjectNode sheet = storedSheet(actor.getId());
            ObjectNode roll = findHistoryRoll(request.path("roll"));
            if (!playerId.equals(roll.path("fromId").asText()) || !actor.getId().equals(roll.path("actorId").asText()))
                throw new IllegalArgumentException("Only the character who made this death roll can resolve it.");
            JsonNode pending = sheet.path("pendingDeathRoll");
            if (!pending.isObject() || pending.path("id").asLong(-1) != roll.path("id").asLong()
                    || pending.path("ts").asLong(-1) != roll.path("ts").asLong())
                throw new IllegalArgumentException("That death roll is no longer pending.");
            DeathMoves.Source undying = deathSources(sheet).stream().filter(s -> "undying".equals(s.kind())).findFirst().orElse(null);
            DeathMoves.recover(sheet, roll, request, undying);
            commitFeatureSheets(Map.of(actor.getId(), sheet), roll);
            sendFeatureState(actor, sheet);
            broadcastRollUpdate(roll);
            actionResponse(ctx, playerId, actor);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid death recovery request."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not save the death recovery."));
        }
    }

    private synchronized void handleDeathMove(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
            json(ctx, 413, errorBody("Death move request is too large."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject())
                throw new IllegalArgumentException("Invalid death move request.");
            if (campaign == null) throw new IllegalArgumentException("No online session is running.");
            Campaign.Actor actor = campaign.actor(request.path("actorId").asText());
            if (actor == null || !playerId.equals(actor.getOwnerId())) {
                json(ctx, 403, errorBody("Not your actor."));
                return;
            }
            ObjectNode sheet = storedSheet(actor.getId());
            String move = request.path("move").asText();
            Map<String, ObjectNode> normalized = new java.util.LinkedHashMap<>();
            normalized.put(actor.getId(), sheet);
            List<String> pendingReports = normalizeDeathChanges(normalized);
            if (!pendingReports.isEmpty()) {
                ObjectNode report = deathStateMessage(playerId, campaign.player(playerId).getName(), actor.getName(), pendingReports);
                persistFeatureSheets(normalized, report, true);
                for (var entry : normalized.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
                deliver(report, null, false);
                if (sheet.path("hp").path("on").asInt() < sheet.path("hp").path("slots").asInt()) {
                    actionResponse(ctx, playerId, actor);
                    return;
                }
            }
            DeathMoves.Result result = DeathMoves.take(sheet, request, deathSources(sheet), diceRandom);
            ObjectNode message;
            if (result.dice() == null) {
                message = chatMessage(playerId, campaign.player(playerId).getName(), null,
                        ChatReportMarkers.actionReport(TextCatalog.sharedText("death.reportTitle", Map.of("label", result.title())), actor.getName(),
                                List.of(TextTemplates.otherActorLine(actor.getName(), result.consequence()))));
                message.put(ChatReportMarkers.DEATH_MOVE_REPORT, true);
            } else {
                ObjectNode source = MAPPER.createObjectNode().put("name", result.title())
                        .put("source", TextCatalog.sharedText("death.rollSource")).put("text", result.consequence());
                message = featureRollMessage(actor, source, TextCatalog.sharedText("death.rollLabel", Map.of("actor", actor.getName(), "label", result.title())), result.dice());
                message.put("from", chatName(playerId, campaign.player(playerId).getName()));
                if (List.of("risk", "avoid").contains(move)) message.put("deathMove", move);
                message.putObject("featureRoll").put("name", result.title()).put("result", result.dice().total())
                        .put("consequence", result.consequence());
                message.set("breakdown", MAPPER.valueToTree(DiceRoller.breakdown(result.dice(), result.contributions(), 2)));
                if (result.deathResult() != null) {
                    message.set("deathResult", result.deathResult());
                    message.put("outcome", result.deathResult().path("outcome").asText());
                    if (!"fear".equals(result.deathResult().path("outcome").asText()) || result.deathResult().path("undying").asBoolean())
                        sheet.putObject("pendingDeathRoll").put("id", message.path("id").asLong()).put("ts", message.path("ts").asLong());
                }
            }
            commitFeatureSheets(Map.of(actor.getId(), sheet), message, true);
            sendFeatureState(actor, sheet);
            deliver(message, null, false);
            actionResponse(ctx, playerId, actor);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid death move request."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not save the death move."));
        }
    }

    private synchronized void handleCopycatCandidates(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        try {
            Campaign.Actor borrower = ownedActor(playerId, ctx.pathParam("id"));
            if (borrower.isDisabled()) throw new IllegalArgumentException("This actor is disabled.");
            ObjectNode own = storedSheet(borrower.getId());
            if (CopycatCards.activeCard(own, "Copycat") == null)
                throw new IllegalArgumentException("Copycat must be in your active loadout.");
            Map<String, ObjectNode> unique = new java.util.TreeMap<>();
            for (Campaign.Actor actor : campaign.getActors()) {
                if (actor.isDisabled() || actor.getId().equals(borrower.getId())) continue;
                for (JsonNode loaded : storedSheet(actor.getId()).path("loadout")) {
                    String name = loaded.path("name").asText();
                    JsonNode catalog = catalogDomainCard(name);
                    if (catalog == null || "Copycat".equals(name) || catalog.path("level").asInt() < 1 || catalog.path("level").asInt() > 8) continue;
                    ObjectNode candidate = MAPPER.createObjectNode().put("actorId", actor.getId()).put("actorName", actor.getName());
                    ObjectNode card = CopycatCards.prepare(catalog, own);
                    // Candidates display ordinary rules; the embedded rules are namespaced only on activation.
                    card.set("automation", catalog.path("automation"));
                    if (catalog.has("spells")) card.set("spells", catalog.path("spells"));
                    candidate.set("card", card);
                    unique.putIfAbsent(name, candidate);
                }
            }
            ArrayNode cards = MAPPER.createArrayNode();
            unique.values().stream().sorted(java.util.Comparator.comparingInt(card -> card.path("card").path("level").asInt()))
                    .forEach(cards::add);
            ObjectNode response = MAPPER.createObjectNode();
            response.set("cards", cards);
            ctx.header("Cache-Control", "no-store");
            json(ctx, 200, response);
        } catch (IllegalArgumentException e) { json(ctx, 400, errorBody(e.getMessage())); }
        catch (IOException e) { json(ctx, 500, errorBody("Could not load Copycat candidates.")); }
    }

    /**
     * Gives {@code copycat} (a Copycat card row of {@code sheet}) a copy of the catalog card {@code catalog} lent by
     * {@code source}, after ending the card it borrowed before (effects, pools, uses and a v2 card's saved state), for the v2
     * {@code borrowCard} operation.
     */
    private void installBorrowedCard(ObjectNode sheet, ObjectNode copycat, Campaign.Actor source, JsonNode catalog) {
        CopycatCards.clear(sheet, copycat);
        ObjectNode embedded = CopycatCards.prepare(catalog, sheet);
        ObjectNode borrowed = copycat.putObject("borrowedCard").put("sourceActorId", source.getId()).put("sourceActorName", source.getName());
        borrowed.set("card", embedded);
        List<JsonNode> copiedSources = new ArrayList<>();
        copiedSources.add(embedded);
        embedded.path("spells").forEach(copiedSources::add);
        // A v2 copied card's pools need no seeding: the fold reads an absent `Copycat/<card>/<pool>` value as the declaring
        // resource's initial value (PassiveStatFold.poolValue). Task M3: a copied card still in v1 form fails visibly.
        for (JsonNode copiedSource : copiedSources)
            SourceAutomation.of(copiedSource.path("automation")).requireCurrent(copiedSource.path("name").asText(""));
        sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
    }

    /**
     * Task J3: a v2 batch's {@code borrowCard} operation. The card row is the acting character's own Copycat (the key names its
     * instance ID); the lender and the card are checked against the host's own sheets and catalog, as v1's action does, and the
     * level the browser charged for must be the catalog's. The batch's own operations pay for it and spend its use.
     */
    private void applyBorrowing(Campaign.Actor borrower, ObjectNode sheet, AutomationBatch.Borrowing borrowing) throws IOException {
        String actorId = borrower.getId();
        ObjectNode copycat = null;
        for (JsonNode node : sheet.path("loadout"))
            if (node instanceof ObjectNode card && "Copycat".equals(card.path("name").asText())
                    && borrowing.source().equals(card.path("instanceId").asText())) copycat = card;
        if (copycat == null) throw new AutomationBatch.Rejection(400, "Copycat must be in your active loadout.", actorId);
        Campaign.Actor source = campaign.actor(borrowing.actor());
        if (source == null || source.isDisabled() || source.getId().equals(actorId) || "Copycat".equals(borrowing.card()))
            throw new AutomationBatch.Rejection(400, "Choose a domain card from another actor's active loadout.", actorId);
        if (CopycatCards.activeCard(storedSheet(source.getId()), borrowing.card()) == null)
            throw new AutomationBatch.Rejection(409, "The source has vaulted or removed that card. Choose again.", actorId);
        JsonNode catalog = catalogDomainCard(borrowing.card());
        if (catalog == null) throw new AutomationBatch.Rejection(400, "The copied card is no longer in the domain catalog.", actorId);
        int level = catalog.path("level").asInt();
        if (level < 1 || level > borrowing.maxLevel() || level != borrowing.level())
            throw new AutomationBatch.Rejection(409, "That card's level changed. Choose again.", actorId);
        installBorrowedCard(sheet, copycat, source, catalog);
    }

    /**
     * Task I6: a v2 batch's {@code replaceAncestry} operation, applied with the served ancestry catalog as the browser's
     * {@code replaceAncestry} applies it (v1 Shapeshifter); rows it adds get instance IDs as a hydration assigns them.
     */
    private void applyAncestryChange(String actorId, ObjectNode sheet, AutomationBatch.AncestryChange change) throws IOException {
        JsonNode document = host.compendiumDirectory() == null ? null : catalogs().document("ancestries");
        if (document == null || !document.path("entries").isArray())
            throw new AutomationBatch.Rejection(409, "The ancestry catalog is not available on the host.", actorId);
        try {
            AncestryReplacement.apply(sheet, document.path("entries"), change.ancestry(), change.feature());
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(400, e.getMessage(), actorId);
        }
        assignMissingInstanceIds(sheet);
    }

    private synchronized void handleSplendorCandidates(Context ctx) {
        String player = requirePlayer(ctx);
        if (player == null) return;
        try {
            Campaign.Actor caster = ownedActor(player, ctx.pathParam("id"));
            if (caster.isDisabled()) throw new IllegalArgumentException("This character is disabled.");
            ObjectNode response = MAPPER.createObjectNode();
            ArrayNode allies = response.putArray("allies"), features = response.putArray("features");
            for (Campaign.Actor actor : campaign.getActors()) {
                if (actor.isDisabled() || !hasPlayerSheet(actor)) continue;
                ObjectNode sheet = storedSheet(actor.getId());
                if (!actor.getId().equals(caster.getId()))
                    allies.addObject().put("actorId", actor.getId()).put("actorName", actor.getName())
                            .put("hp", DeathMoves.recoverableHp(sheet));
                // Task K7 (the R2 carried item): a v2 source keeps its uses in its saved automation state, listed by its counters
                // (task M3: v1 `usage` entries are no longer listed).
                for (String key : SplendorActions.v2CounterKeys(sheet)) {
                    ObjectNode feature = splendorLimitedFeature(sheet, key);
                    if (feature != null) {
                        feature.put("actorId", actor.getId()).put("actorName", actor.getName());
                        features.add(feature);
                    }
                }
            }
            ctx.header("Cache-Control", "no-store");
            json(ctx, 200, response);
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read Splendor choices."));
        }
    }

    /** A v2 counter's spent use as Splendor and Invigoration list it ({@link SplendorActions#v2LimitedFeature}), or null. */
    private ObjectNode splendorLimitedFeature(ObjectNode sheet, String key) {
        return key.startsWith(SplendorActions.V2_COUNTER) ? SplendorActions.v2LimitedFeature(sheet, key) : null;
    }

    /** Most request IDs of applied automation batches the server remembers (per campaign and character), oldest dropped first. */
    static final int APPLIED_BATCH_MEMORY = 1000;
    private final Set<String> appliedAutomationBatches = java.util.Collections.newSetFromMap(new java.util.LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) { return size() > APPLIED_BATCH_MEMORY; }
    });

    /** An "ACTION USED" chat message of an automation batch, in the sheet's report format. */
    private ObjectNode actionMessage(String playerId, String sender, String actorId, String title, String actorName,
                                     List<String> lines, ObjectNode rollSource) {
        String text = clip(ChatReportMarkers.actionReport(title, actorName, lines));
        ObjectNode message = chatMessage(playerId, sender, null, text);
        message.put("actorId", actorId);
        message.set("rollSource", rollSource.deepCopy());
        return message;
    }

    private synchronized void handleAutomationBatch(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        if (ctx.bodyAsBytes().length > AutomationBatch.MAX_BATCH_BYTES) {
            json(ctx, 413, errorBody("Automation batch is too large; split the workflow into a smaller action."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject())
                throw new AutomationBatch.Rejection(400, "Automation batch must be a JSON object.", null);
            Campaign c = campaign;
            if (c == null) throw new AutomationBatch.Rejection(400, "No online session is running.", null);
            String actorId = request.path("actorId").asText("");
            Campaign.Actor sourceActor;
            try {
                sourceActor = ownedActor(playerId, actorId);
            } catch (IllegalArgumentException e) {
                throw new AutomationBatch.Rejection(403, e.getMessage(), actorId);
            }
            if (sourceActor.isDisabled())
                throw new AutomationBatch.Rejection(403, "This character is disabled.", actorId);
            // A request ID is applied at most once: a client resending a batch whose answer it lost gets success, and nothing
            // is applied or posted again.
            AutomationBatch.checkVersion(request, actorId);
            String requestId = AutomationBatch.requestId(request, actorId);
            String appliedKey = requestId == null ? null : c.getId() + "\n" + actorId + "\n" + requestId;
            if (appliedKey != null && appliedAutomationBatches.contains(appliedKey)) {
                actionResponse(ctx, playerId, sourceActor);
                return;
            }

            // Task G3b2: a claim of another character's chat benefit, checked as v1 checks a claim and recorded on the report. It is
            // checked first, so a disabled or sheetless inviting character is refused with v1's message, not as a missing target.
            ClaimContext claim = request.has("claim") ? claimContext(request, sourceActor) : null;
            Map<String, ObjectNode> changedSheets = new java.util.LinkedHashMap<>();
            changedSheets.put(actorId, storedSheet(actorId));
            for (String targetId : automationBatchTargetIds(request)) {
                if (targetId.equals(actorId)) continue;
                Campaign.Actor target = c.actor(targetId);
                if (target == null || target.isDisabled())
                    throw new AutomationBatch.Rejection(403, "Choose an active character as the workflow target.", actorId);
                String stored = store.loadSheet(c.getId(), targetId);
                // Task K8: an actor without a saved sheet (an NPC token, a selectTargets "anyActor" target) can receive effects, which
                // start its sheet as v1's host did (storedSheet); nothing else can change it.
                if (stored == null && effectsOnly(request, targetId)) {
                    changedSheets.put(targetId, MAPPER.createObjectNode());
                    continue;
                }
                if (stored == null)
                    throw new AutomationBatch.Rejection(403, "The target character has no saved sheet and cannot be changed.", actorId);
                changedSheets.put(targetId, hydrateSheet(targetId, stored));
            }
            // Task K8: an effect the caster holds on one character at a time (stacking replaceSourceEverywhere, v1 exclusiveSource)
            // leaves every active character's saved sheet, as v1's host swept every actor: the sheets that hold one join the batch,
            // which removes it there (AutomationBatch.removeCasterEffects).
            List<String[]> everywhere = replacedEverywhere(request);
            if (!everywhere.isEmpty())
                for (Campaign.Actor other : c.getActors()) {
                    if (other.isDisabled() || changedSheets.containsKey(other.getId())) continue;
                    String stored = store.loadSheet(c.getId(), other.getId());
                    if (stored == null) continue;
                    ObjectNode sheet = hydrateSheet(other.getId(), stored);
                    ObjectNode probe = sheet.deepCopy();
                    boolean holds = false;
                    String caster = claim == null ? actorId : claim.claim().sourceActorId();
                    for (String[] replaced : everywhere) holds |= AutomationBatch.removeCasterEffects(probe, replaced[0], replaced[1], caster);
                    if (holds) changedSheets.put(other.getId(), sheet);
                }

            // The workflow source's v2 rules, and another declared source's (the other runs of a batch, F1): an after-roll rule's
            // run must name its roll, which it claims and whose audience and scope it is checked against (G2b).
            ObjectNode acting = changedSheets.get(actorId);
            String workflowKey = request.path("source").path("key").asText("");
            SourceAutomation.V2 rules = batchSourceRules(acting, workflowKey, request.path("source").path("name").asText(""));
            java.util.function.Function<String, SourceAutomation.V2> others =
                    key -> batchSourceRules(acting, key, request.path("sources").path(key).path("name").asText(""));
            Map<String, java.util.Optional<SourceAutomation.V2>> read = new java.util.HashMap<>();
            java.util.function.Function<String, SourceAutomation.V2> rulesOfSource = key -> key.equals(workflowKey) ? rules
                    : read.computeIfAbsent(key, k -> java.util.Optional.ofNullable(others.apply(k))).orElse(null);
            AutomationBatch.PostedRoll posted = null;
            if (request.has("roll")) {
                ObjectNode roll = findSessionRoll(request.path("roll"));
                requireVisibleRoll(sourceActor, roll);
                // Task K8: audience otherPlayer, as v1's otherPlayerOnly compares the poster with the acting character's owner.
                boolean otherPlayer = sourceActor.getOwnerId() == null || !sourceActor.getOwnerId().equals(roll.path("fromId").asText(""));
                posted = new AutomationBatch.PostedRoll(roll.deepCopy(), rules, config.maxDice(), diceRandom, others,
                        roll.path("actorId").asText(""), rollIdentity(roll), otherPlayer);
            }
            // The sheet before the batch: a claim that leaves it unchanged is refused, and an invitation names its source as the
            // batch found it (a consumable's last use removes its row, G3d).
            ObjectNode actingBefore = acting.deepCopy();
            // An unstored spell of a domain card is accepted only when the catalog indexes it, as batchSourceRules reads it.
            AutomationBatch.Result batch = AutomationBatch.apply(request, actorId, changedSheets, c.getFear(), posted,
                    CharacterSheetRules.disabledActors(c),
                    (card, spell) -> catalogAutomation("card:" + card + "/" + spell, spell, null) != null,
                    claim == null ? rulesOfSource : null, claim == null ? null : claim.claim());
            // Task J3: the cards the batch borrows are installed from the host's own sheets and catalog, in the same transaction.
            for (AutomationBatch.Borrowing borrowing : batch.borrowings()) applyBorrowing(sourceActor, acting, borrowing);
            // Task I6: the ancestry the batch replaces, from the host's own ancestry catalog, in the same transaction.
            for (AutomationBatch.AncestryChange change : batch.ancestries()) applyAncestryChange(actorId, acting, change);
            // Task Z2 (v1 restReroll): the rest report die the batch rerolled, applied to the stored report and the resting
            // character's track in the batch's transaction; v1's report lines follow the run's report.
            ObjectNode rerolledReport = null;
            List<String> rerollLines = new ArrayList<>();
            for (AutomationBatch.RestReroll reroll : batch.restRerolls()) {
                ObjectNode report;
                Campaign.Actor recipient;
                try {
                    report = restReport(reroll.messageId(), reroll.messageTs());
                    recipient = restRecipient(report);
                } catch (IllegalArgumentException e) {
                    throw new AutomationBatch.Rejection(400, e.getMessage(), actorId);
                }
                ObjectNode die;
                try {
                    die = restDie(report, reroll.die());
                } catch (IllegalArgumentException e) {
                    throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
                }
                if (die.path("value").asInt() != reroll.previous() || !die.path("expression").asText().equals(reroll.expression()))
                    throw new AutomationBatch.Rejection(409, "That downtime die changed. Reopen the report and try again.", actorId);
                ObjectNode recipientSheet = null;
                if (die.has("resource")) {
                    recipientSheet = changedSheets.get(recipient.getId());
                    if (recipientSheet == null) {
                        recipientSheet = storedSheet(recipient.getId());
                        changedSheets.put(recipient.getId(), recipientSheet);
                    }
                }
                String feature = request.path("sources").path(reroll.source()).path("name").asText("Feature");
                try {
                    rerollLines.addAll(applyRestDieReroll(report, die, reroll.rolled(), recipient, recipientSheet, feature, sourceActor.getName()));
                } catch (IllegalArgumentException e) {
                    throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
                }
                rerolledReport = report;
            }
            // v1 refuses a claim that changes nothing on the claimant's sheet.
            if (claim != null && acting.equals(actingBefore))
                throw new AutomationBatch.Rejection(409, "No benefit available: already at maximum Hope or nothing to clear.", actorId);
            // Task K9: a claimed effect that requires the inviting character's effect is tied to the instance the invitation recorded,
            // which the character must still hold (v1: "That circle has ended").
            if (claim != null) {
                String inviterId = claim.claim().sourceActorId();
                try {
                    LinkedGrants.claimSourceEffects(acting, actingBefore, claim.message().path("actionBenefits"),
                            changedSheets.containsKey(inviterId) ? changedSheets.get(inviterId) : storedSheet(inviterId));
                } catch (IllegalArgumentException e) {
                    throw new AutomationBatch.Rejection(409, e.getMessage(), actorId);
                }
            }
            // Task K1: the help of a help rule, given in the batch's transaction (the ally's help effect, the helper's Evasion and the
            // Help an Ally announcement, as v1's help request gives them); the batch posts the announcement instead of a report.
            List<ObjectNode> helpMessages = new ArrayList<>();
            for (AutomationBatch.Help help : batch.helps()) {
                Campaign.Actor ally = c.actor(help.ally());
                if (ally == null || ally.isDisabled() || !hasPlayerSheet(ally))
                    throw new AutomationBatch.Rejection(403, "Choose an active ally with a saved player character sheet.", actorId);
                String feature = request.path("sources").path(help.source()).path("name").asText("");
                helpMessages.add(giveHelp(sourceActor, acting, ally, changedSheets.get(help.ally()), feature.isBlank() ? null : feature,
                        help.die(), help.spellcastOnly(), help.hopeSpent()));
            }
            List<String> deathReports = normalizeDeathChanges(changedSheets);
            for (ObjectNode sheet : changedSheets.values()) {
                reconcileCapacity(sheet);
                DeathMoves.sync(sheet);
                sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
                if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SHEET_BYTES)
                    throw new IllegalArgumentException("The character sheet is too large.");
            }
            String sourceName = request.path("source").path("name").asText("Automation");
            // AutomationBatch.apply checked the required label (task TX2b).
            String label = request.path("label").asText();
            Campaign.Player player = c.player(playerId);
            String sender = player == null ? sourceActor.getName() : player.getName();
            ObjectNode defaultSource = MAPPER.createObjectNode().put("name", sourceName).put("text", "")
                    .put("source", request.path("source").path("key").asText(""));
            List<ObjectNode> messages = new ArrayList<>();
            if (batch.messages() == null) {
                // Without client reports: one message titled by the label, with the report and roll lines.
                List<String> reportLines = new ArrayList<>(batch.reports());
                reportLines.addAll(rerollLines);
                reportLines.addAll(deathReports);
                if (reportLines.isEmpty()) reportLines.add("Workflow completed.");
                messages.add(actionMessage(playerId, sender, actorId, label, sourceActor.getName(), reportLines, defaultSource));
            } else {
                // The client's reports are the record; an empty list posts nothing unless a death move needs reporting.
                // The host's lines about the posted roll it changed (new faces and totals the client cannot know) follow the
                // report of the run that made them: the sheet sends one report per run, in run order. Lines of runs without
                // a report of their own follow the last report.
                List<AutomationBatch.Message> reports = batch.messages();
                List<List<String>> postedLines = batch.postedReports();
                for (int i = 0; i < reports.size(); i++) {
                    AutomationBatch.Message report = reports.get(i);
                    List<String> lines = new ArrayList<>(report.lines());
                    // Task G3c: the Hope the inviting character's live sheet really gained, where its report snapshot differed.
                    if (claim != null && !batch.inviterGains().isEmpty()) {
                        Campaign.Actor inviter = c.actor(claim.claim().sourceActorId());
                        // Task TX2a: the line is rebuilt from the change (TextTemplates mirrors the browser's wording), not edited.
                        for (AutomationBatch.InviterGain gain : batch.inviterGains()) {
                            if (inviter == null || !"gain".equals(gain.operation())) continue;
                            String reported = TextTemplates.trackGainLine(inviter.getName(), gain.track(), gain.reported());
                            String applied = TextTemplates.trackGainLine(inviter.getName(), gain.track(), gain.applied());
                            lines.replaceAll(line -> line.equals(reported) ? applied : line);
                        }
                        // Task TX4: a claim rule's own report step that states the gain (Share the Burden: "...; Caster gained 1 Hope.")
                        // is restated from its template and values with the applied amount (AutomationBatch.LineCorrection).
                        for (AutomationBatch.LineCorrection correction : batch.lineCorrections())
                            lines.replaceAll(line -> line.equals(correction.reported()) ? correction.applied() : line);
                    }
                    if (i < postedLines.size()) lines.addAll(postedLines.get(i));
                    if (i == reports.size() - 1) for (int j = reports.size(); j < postedLines.size(); j++) lines.addAll(postedLines.get(j));
                    if (i == reports.size() - 1) lines.addAll(rerollLines);
                    ObjectNode message = actionMessage(playerId, sender, actorId, report.title(), sourceActor.getName(), lines,
                            report.rollSource() == null ? defaultSource : report.rollSource());
                    // Task G2e: a v2 chat follow-up (v1 followUpAction/chatDamage), resolved by the batch through the source's
                    // v2 automation, is attached as v1's actionFollowUp with the v2 source key and rule its button runs.
                    if (report.followUp() != null) message.set("actionFollowUp", report.followUp().deepCopy());
                    // Task G3b2: the claims the run's rule invites, resolved by the batch through the source's v2 automation,
                    // attached as v1's actionBenefits with the v2 source and rule each option runs.
                    if (report.invite() != null) attachInvite(message, sourceActor, actingBefore, report.invite(), acting);
                    messages.add(message);
                }
                // Without a client report (an empty list), the host's posted-roll lines and death results still get the default message.
                List<String> unreported = new ArrayList<>();
                if (reports.isEmpty()) postedLines.forEach(unreported::addAll);
                if (reports.isEmpty()) unreported.addAll(rerollLines);
                unreported.addAll(deathReports);
                if (!unreported.isEmpty()) messages.add(actionMessage(playerId, sender, actorId, label,
                        sourceActor.getName(), unreported, defaultSource));
            }
            if (!messages.isEmpty()) {
                var rollOperations = messages.getFirst().putArray("automationRolls");
                for (JsonNode operation : request.path("operations")) {
                    if (Set.of("roll", "chatRoll", "damageRoll", "table", "editDice", "requestRoll")
                            .contains(operation.path("type").asText()) && operation.has("roll"))
                        rollOperations.add(operation.deepCopy());
                }
            }

            // Task K1: the Help an Ally announcement follows the batch's messages (a help rule posts no report of its own).
            messages.addAll(helpMessages);
            // Task H1: rolls the batch posts again without some of their dice (repostRoll) follow its messages, in the same
            // store transaction; the batch is the request that makes them visible, so no host round trip precedes them.
            List<ObjectNode> reposted = new ArrayList<>();
            for (ObjectNode copy : batch.reposted()) {
                copy.put("id", nextChatId()).put("type", "roll").put("ts", System.currentTimeMillis());
                reposted.add(copy);
            }
            // Task I5: chat rolls the host rolls itself (requestChatRoll {host: true}) are posted with the batch, in its transaction, so a
            // rejected batch posts no roll; their card line reads the Fear the batch left ({fear}) and the total ({result}). Like
            // reposted rolls they are session rolls that after-roll rules can name.
            for (AutomationBatch.HostRoll hostRoll : batch.hostRolls())
                reposted.add(hostRollMessage(sourceActor, acting, hostRoll, defaultSource, batch.fear()));
            List<ObjectNode> persisted = new ArrayList<>(messages);
            persisted.addAll(reposted);
            // A claim's report message, with the claim recorded, is saved in the same transaction as the sheets (G3b2).
            ObjectNode replacement = batch.postedRoll() != null ? batch.postedRoll() : claim == null ? rerolledReport : claim.message();
            if (!batch.countdowns().isEmpty()) {
                // Task I5: countdowns the batch starts join the session's in the same transaction (v1 Mass Disguise's journal).
                List<Campaign.Countdown> countdowns = new ArrayList<>(c.getCountdowns());
                for (AutomationBatch.NewCountdown started : batch.countdowns())
                    countdowns.add(new Campaign.Countdown(java.util.UUID.randomUUID().toString(), started.name(), started.start(), started.start()));
                store.saveSheetsResultsAndCountdowns(c.getId(), changedSheets, replacement, List.copyOf(persisted), batch.fear(), countdowns);
                c.setFear(batch.fear());
                c.setCountdowns(countdowns);
                patchAllMaps(next -> {
                    next.put("fear", batch.fear());
                    next.set("countdowns", MAPPER.valueToTree(countdowns));
                });
                host.campaignChanged(c);
            } else if (batch.fearChanged()) {
                store.saveFearReward(c.getId(), changedSheets, replacement, List.copyOf(persisted), batch.fear());
                c.setFear(batch.fear());
                patchAllMaps(next -> next.put("fear", batch.fear()));
                host.campaignChanged(c);
            } else {
                store.saveSheetsAndResults(c.getId(), changedSheets, replacement, List.copyOf(persisted));
            }
            for (ObjectNode roll : reposted) sessionRolls.add(rollKey(roll.path("id").asLong(), roll.path("ts").asLong()));
            if (batch.postedRoll() != null) broadcastRollUpdate(batch.postedRoll());
            if (rerolledReport != null) broadcastChatUpdate(rerolledReport);
            if (claim != null) {
                if ("roll".equals(claim.message().path("type").asText())) broadcastRollUpdate(claim.message());
                else broadcastChatUpdate(claim.message());
            }
            batch.stockChanged().forEach(this::stockChanged);
            for (var entry : changedSheets.entrySet()) {
                Campaign.Actor actor = c.actor(entry.getKey());
                if (actor != null) sendFeatureState(actor, entry.getValue());
            }
            if (appliedKey != null) appliedAutomationBatches.add(appliedKey);
            for (ObjectNode message : messages) deliver(message, null, false);
            // A whispered roll's copy goes to the same recipients.
            for (ObjectNode roll : reposted) deliver(roll, roll.path("toId").asText(""), false);
            actionResponse(ctx, playerId, sourceActor);
        } catch (AutomationBatch.Rejection e) {
            ObjectNode body = errorBody(e.getMessage());
            if (e.status() == 409 && e.actorId() != null && campaign != null) {
                Campaign.Actor actor = campaign.actor(e.actorId());
                if (actor != null) {
                    try {
                        String stored = store.loadSheet(campaign.getId(), actor.getId());
                        ObjectNode latest = stored == null ? MAPPER.createObjectNode() : hydrateSheet(actor.getId(), stored);
                        setSheetName(latest, actor.getName());
                        body.set("sheet", latest);
                        body.put("version", sheetVersion(stored, actor));
                    } catch (IOException io) {
                        LOG.log(java.util.logging.Level.WARNING, "Could not include the latest sheet in an automation conflict", io);
                    }
                }
            }
            json(ctx, e.status(), body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid automation batch JSON."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not save the automation batch."));
        }
    }

    /**
     * A v2 after-roll rule reacts to a roll visible to its character's player, made by an active character (as v1's
     * `validateTrigger`); the rule's audience (self, ally or any) is checked against the roller by `AutomationBatch`.
     */
    private void requireVisibleRoll(Campaign.Actor actor, ObjectNode roll) {
        String recipient = roll.path("toId").asText("");
        if (roll.path("secret").asBoolean() || !recipient.isEmpty()
                && !actor.getOwnerId().equals(recipient) && !actor.getOwnerId().equals(roll.path("fromId").asText()))
            throw new AutomationBatch.Rejection(403, "This roll is not visible to you.", actor.getId());
        Campaign.Actor rolled = campaign.actor(roll.path("actorId").asText(""));
        if (rolled == null) throw new AutomationBatch.Rejection(403, "This roll is not linked to a character.", actor.getId());
        if (rolled.isDisabled()) throw new AutomationBatch.Rejection(403, "This roll's actor is disabled.", actor.getId());
    }

    /**
     * The sheet-derived identity of a roll (`RollIdentity`): the one the host stored on the roll when it was posted, else
     * (a roll posted before this host version) derived now from the roller's stored sheet.
     */
    private JsonNode rollIdentity(ObjectNode roll) throws IOException {
        if (roll.path("rollIdentity").isObject()) return roll.path("rollIdentity");
        Campaign.Actor rolled = campaign.actor(roll.path("actorId").asText(""));
        String stored = rolled == null ? null : store.loadSheet(campaign.getId(), rolled.getId());
        return stored == null ? MAPPER.createObjectNode() : RollIdentity.derive(hydrateSheet(rolled.getId(), stored), roll, CharacterSheetRules.disabledActors(campaign), campaign.getFear());
    }

    /**
     * The validated v2 automation of a batch's workflow source, read with the action-scope copy rule of the host automation
     * accessor (the catalog copy when the catalog indexes the source, else the stored copy), or null when the source is
     * not v2 or not a top-level row, effect or spell of the sheet.
     */
    private SourceAutomation.V2 batchSourceRules(ObjectNode sheet, String key, String name) {
        if (key.startsWith("effect:")) {
            // Task G3x: a feature an effect grants is the nested source "effect:<id>/feature:<index>" (task J1); its after-roll
            // rules claim a roll, and its claim rules and invitations are read, like any other v2 source's.
            int nested = key.indexOf("/feature:");
            String id = key.substring("effect:".length(), nested < 0 ? key.length() : nested);
            for (JsonNode effect : sheet.path("effects"))
                if (id.equals(effect.path("id").asText())) {
                    JsonNode row = effect;
                    if (nested >= 0) {
                        try { row = effect.path("features").get(Integer.parseInt(key.substring(nested + "/feature:".length()))); }
                        catch (NumberFormatException e) { row = null; }
                        if (row == null) return null;
                    }
                    SourceAutomation stored = SourceAutomation.of(row.path("automation"));
                    return stored.isV2() ? stored.v2("classes", row.path("name").asText(name), SourceAutomation.paramTypes(effect)) : null;
                }
            return null;
        }
        String root = key.split("/", 2)[0];
        String spell = key.startsWith(root + "/spell:") ? key.substring((root + "/spell:").length()) : null;
        if (!key.equals(root) && spell == null) return null;
        Map<String, String> prefixes = Map.of("features", "feat:", "heritage", "feat:", "loadout", "card:", "vault", "card:",
                "activeWeapons", "weapon:", "carriedWeapons", "weapon:", "activeArmor", "armor:", "carriedArmor", "armor:", "inventory", "item:");
        Map<String, String> categories = Map.of("feat:", "classes", "card:", "domain-cards", "weapon:", "weapons", "armor:", "armor", "item:", "items");
        for (var field : prefixes.entrySet()) {
            JsonNode value = sheet.path(field.getKey());
            for (JsonNode row : value.isArray() ? value : value.isObject() ? MAPPER.createArrayNode().add(value) : MAPPER.createArrayNode()) {
                if (!root.equals(row.path("instanceId").asText(null))) continue;
                String prefix = field.getValue();
                JsonNode linked = row.path("catalog").path("category");
                String category = linked.isTextual() && Set.of("ancestries", "armor", "classes", "communities", "consumables",
                        "domain-cards", "items", "transformations", "weapons").contains(linked.asText()) ? linked.asText() : categories.get(prefix);
                if ("heritage".equals(field.getKey()) && !linked.isTextual()) category = "ancestries";
                JsonNode stored = row.path("automation");
                String rowName = row.path("name").asText();
                String legacy = prefix + rowName;
                String sourceName = rowName;
                if (spell != null) {
                    stored = MAPPER.missingNode();
                    for (JsonNode candidate : row.path("spells"))
                        if (spell.equals(candidate.path("name").asText())) stored = candidate.path("automation");
                    legacy = "card:" + rowName + "/" + spell;
                    sourceName = spell;
                    category = "domain-cards";
                }
                SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation(legacy, sourceName, null), stored);
                return resolved.isV2() ? resolved.v2(category, sourceName) : null;
            }
        }
        return null;
    }

    /** Task K8: whether every operation of the batch that names {@code actorId} applies or removes one of its effects. */
    private static boolean effectsOnly(JsonNode request, String actorId) {
        for (JsonNode operation : request.path("operations")) {
            String type = operation.path("type").asText();
            boolean effect = "applyEffect".equals(type) || "removeEffect".equals(type);
            if (!effect && operation.toString().contains("\"" + actorId + "\"")) return false;
        }
        return true;
    }

    /** Task K8: the {key, source} of each effect a batch applies with stacking replaceSourceEverywhere. */
    private static List<String[]> replacedEverywhere(JsonNode request) {
        List<String[]> out = new ArrayList<>();
        for (JsonNode operation : request.path("operations"))
            if ("applyEffect".equals(operation.path("type").asText())
                    && "replaceSourceEverywhere".equals(operation.path("effect").path("stacking").asText()))
                out.add(new String[] {operation.path("effect").path("key").asText(), operation.path("source").asText()});
        return out;
    }

    private Set<String> automationBatchTargetIds(JsonNode request) {
        Set<String> ids = new java.util.LinkedHashSet<>();
        JsonNode operations = request.path("operations");
        if (!operations.isArray()) return ids;
        for (JsonNode operation : operations) {
            // Task K1: the ally a help rule helps.
            if ("helpAlly".equals(operation.path("type").asText()) && operation.path("ally").isTextual())
                ids.add(operation.path("ally").asText());
            if ("spend".equals(operation.path("type").asText()) || "change".equals(operation.path("type").asText())) {
                JsonNode ref = operation.path("resource").path("resource");
                if (ref.path("actor").isTextual()) ids.add(ref.path("actor").asText());
            } else if ("applyEffect".equals(operation.path("type").asText())
                    || "removeEffect".equals(operation.path("type").asText())
                    // Task Z5: the character whose spent use a rule restores.
                    || "restoreUse".equals(operation.path("type").asText())) {
                String holder = operation.path("holder").asText("");
                if (!holder.isBlank() && !holder.startsWith("entity:")) ids.add(holder);
            }
        }
        return ids;
    }

    private synchronized void handleFeature(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        int requestBytes = ctx.bodyAsBytes().length;
        if (requestBytes > (long) MAX_SHEET_BYTES + config.maxMessageBytes()) {
            json(ctx, 413, errorBody("Feature request is too large."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject())
                throw new IllegalArgumentException("Invalid feature request.");
            JsonNode transactionSheet = request.has("incomingDamage") ? request.path("incomingDamage").path("sheet")
                    : !request.has("transactionalRoll") && request.has("rest") ? request.path("rest").path("sheet") : null;
            int sheetBytes = transactionSheet != null && transactionSheet.isObject()
                    ? MAPPER.writeValueAsBytes(transactionSheet).length : 0;
            if (sheetBytes > MAX_SHEET_BYTES) {
                json(ctx, 413, errorBody("Sheet is too large"));
                return;
            }
            if (requestBytes - sheetBytes > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Feature request is too large."));
                return;
            }
            Campaign c = campaign;
            if (c == null) throw new IllegalArgumentException("No online session is running.");
            Campaign.Actor sourceActor = ownedActor(playerId, request.path("actorId").asText());
            if (sourceActor.isDisabled()) throw new IllegalArgumentException("This character is disabled.");
            boolean sheetSnapshotAction = request.has("incomingDamage") || request.has("rest");
            if (request.has("expectedSheetVersion")) {
                JsonNode expected = request.path("expectedSheetVersion");
                if (!sheetSnapshotAction || !expected.isTextual() || !expected.asText().matches("\"[0-9a-f]{64}\""))
                    throw new IllegalArgumentException("Invalid character sheet version.");
                String stored = store.loadSheet(c.getId(), sourceActor.getId());
                String actual = sheetVersion(stored, sourceActor);
                if (!expected.asText().equals(actual)) {
                    ObjectNode latest = stored == null ? MAPPER.createObjectNode() : hydrateSheet(sourceActor.getId(), stored);
                    setSheetName(latest, sourceActor.getName());
                    ObjectNode conflict = errorBody("The character sheet changed while this action was open. The action was not applied.");
                    conflict.set("sheet", latest);
                    conflict.put("version", actual);
                    json(ctx, 409, conflict);
                    return;
                }
            }
            if (request.has("incomingDamage")) {
                resolveBoneValorDamage(sourceActor, request.path("incomingDamage"));
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            if (request.has("helpAlly")) {
                resolveHelpAlly(sourceActor, request);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            if (request.has("transactionalRoll")) {
                resolveCardOptionRoll(sourceActor, request.path("transactionalRoll"));
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            if (request.has("rest")) {
                resolveBoneValorRest(sourceActor, request.path("rest"));
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            if (request.has("benefitId")) {
                claimActionBenefit(request, sourceActor);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            String key = request.path("key").asText("").strip();
            String actionId = request.path("actionId").asText("").strip();
            if (key.length() > 160 || actionId.isEmpty() || actionId.length() > 100)
                throw new IllegalArgumentException("Invalid feature action.");

            // Task M3: the host's v1 feature-action path is gone (actions, roll triggers, rest rerolls, Banish, checks and the
            // rest). A v2 source runs its actions through the automation batch (POST /api/automation/batch); a source still in v1
            // form fails visibly.
            JsonNode source = featureSource(storedSheet(sourceActor.getId()), key);
            String sourceName = source.path("name").asText("");
            SourceAutomation resolved = key.startsWith("effect:") ? SourceAutomation.of(source.path("automation"))
                    : sourceAutomation(key, sourceName, source.path("automation"));
            if (resolved.isV2())
                throw new IllegalArgumentException((sourceName.isEmpty() ? "This feature" : sourceName)
                        + " uses automation v2. Use its controls on the character sheet or the roll's chat card.");
            resolved.requireCurrent(sourceName);
            if (key.startsWith("effect:") && !source.has("key")) throw new IllegalArgumentException(SourceAutomation.legacyProblem(sourceName));
            throw new IllegalArgumentException("This feature action is no longer available.");
        } catch (FeatureIoException e) {
            json(ctx, 500, errorBody("Could not read the target character sheet."));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid feature request."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (AutomationBatch.Rejection e) {
            // Task Z2: a rest's operations on other characters are checked as a batch's (a stale copy answers 409).
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not save the feature action."));
        }
    }
    /**
     * Task M3: a transactional card roll carried v1 roll options ({@code hostOptions}) and v1 host-paid action rolls
     * ({@code hostAction}), which the host no longer runs: a v2 source's options and requested rolls commit through its automation
     * batch after the roll is sent. The request is refused with the problem of the source it names.
     */
    private void resolveCardOptionRoll(Campaign.Actor actor, JsonNode request) throws IOException {
        ObjectNode sheet = storedSheet(actor.getId());
        List<JsonNode> named = new ArrayList<>();
        request.path("hostOptions").forEach(named::add);
        if (request.path("hostAction").isObject()) named.add(request.path("hostAction"));
        for (JsonNode option : named) {
            String key = option.path("key").asText("");
            JsonNode source = featureSource(sheet, key);
            String name = source.path("name").asText("");
            (key.startsWith("effect:") ? SourceAutomation.of(source.path("automation"))
                    : sourceAutomation(key, name, source.path("automation"))).requireCurrent(name);
            if (key.startsWith("effect:") && !source.has("key")) throw new IllegalArgumentException(SourceAutomation.legacyProblem(name));
        }
        throw new IllegalArgumentException("This roll's options are no longer run by the host. Reopen the roll from the character sheet.");
    }

    private synchronized void resolveBoneValorDamage(Campaign.Actor actor, JsonNode request) throws IOException {
        ObjectNode before = storedSheet(actor.getId());
        if (!(request.path("sheet") instanceof ObjectNode next)) throw new IllegalArgumentException("Invalid damage result.");
        DmEffectProtection.validate(before, next, null);
        if (next.path("longRestRevision").asLong() != before.path("longRestRevision").asLong())
            throw new IllegalArgumentException("Incoming damage cannot advance a long rest.");
        SplendorActions.preserveSave(next, before);
        if (next.path("featureRevision").asLong() != before.path("featureRevision").asLong())
            throw new IllegalArgumentException("The character changed. Reopen incoming damage.");
        JsonNode result = request.path("result");
        JsonNode input = request.path("input");
        int armorUsed = result.path("armorUsed").asInt(-1), armorMarked = result.path("armorMarked").asInt(-1);
        int hp = result.path("hp").asInt(-1);
        if (!input.path("damage").isInt() || input.path("damage").asInt() < 1 || armorUsed < 0 || armorMarked < 0
                || armorMarked > armorUsed || hp < 0 || hp > 4
                || armorUsed > before.path("armorTrack").path("slots").asInt() - before.path("armorTrack").path("on").asInt())
            throw new IllegalArgumentException("Invalid committed damage or Armor Slots.");
        int fearGrant = 0;
        String fearSource = "Octarine Brace";
        boolean special = false;
        ObjectNode paidLimits = before.deepCopy();
        String report = request.path("report").asText();
        List<JsonNode> mitigations = new ArrayList<>();
        List<Integer> quantities = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JsonNode selected : result.path("applied")) {
            String key = selected.path("key").asText(), id = selected.path("id").asText();
            if (!ids.add(key + "/" + id)) throw new IllegalArgumentException("Duplicate mitigation option.");
            JsonNode auto;
            // Task L1: a v2 source's options are its damage.before rules, read through the P4 accessor in v1's option shape.
            SourceAutomation v2 = null;
            String v2Category = "classes", v2Name;
            if (key.startsWith("effect:")) {
                auto = null;
                for (JsonNode effect : before.path("effects"))
                    if (key.equals("effect:" + effect.path("id").asText())) auto = effect;
                if (auto == null) throw new IllegalArgumentException("The selected mitigation effect is no longer active.");
                v2Name = auto.path("name").asText("");
                SourceAutomation stored = SourceAutomation.of(auto.path("automation"));
                if (stored.isV2()) v2 = stored;
                // Task M3: a v1 effect instance's mitigation fields are no longer read.
                else throw new IllegalArgumentException(SourceAutomation.legacyProblem(v2Name));
            } else {
                JsonNode source = featureSource(before, key);
                v2Name = source.path("name").asText();
                SourceAutomation resolved = sourceAutomation(key, v2Name, source.path("automation")).requireCurrent(v2Name);
                auto = com.fasterxml.jackson.databind.node.MissingNode.getInstance();
                if (resolved.isV2()) {
                    v2 = resolved;
                    JsonNode linked = source.path("catalog").path("category");
                    v2Category = linked.isTextual() && Set.of("ancestries", "armor", "classes", "communities", "consumables",
                            "domain-cards", "items", "transformations", "weapons").contains(linked.asText()) ? linked.asText()
                            : key.startsWith("card:") ? "domain-cards" : key.startsWith("armor:") ? "armor"
                            : key.startsWith("weapon:") ? "weapons" : key.startsWith("item:") ? "items" : "classes";
                }
            }
            JsonNode option = null;
            if (v2 != null) option = MitigationRules.legacyOption(v2.v2(v2Category, v2Name.isBlank() ? "source" : v2Name), id);
            if (option == null || key.startsWith("card:") && !activeCardKey(before, key))
                throw new IllegalArgumentException("A selected mitigation is no longer available.");
            if (!option.path("passive").asBoolean() && !(input.path("selected") instanceof ArrayNode selectedIds
                    && containsText(selectedIds, key + "/" + id)))
                throw new IllegalArgumentException("The mitigation was not selected.");
            if (option.path("when").path("armor").asBoolean() && (!input.path("armor").asBoolean() || armorUsed < 1))
                throw new IllegalArgumentException("This mitigation requires marking Armor Slots.");
            if (option.path("when").path("markingHp").asBoolean() && result.path("hpBeforeReplace").asInt(hp) < 1)
                throw new IllegalArgumentException("This mitigation requires committed HP damage.");
            JsonNode limit = option.path("uses");
            if ("source".equals(limit.asText())) useFeatureLimit(paidLimits, key, auto.path("uses"));
            else if (limit.isObject()) useFeatureLimit(paidLimits, key + ":mitigation:" + id, limit);
            mitigations.add(option);
            int quantity = option.path("quantity").asBoolean() ? input.path("quantities").path(key + "/" + id).asInt(1) : 1;
            if (quantity < 1) throw new IllegalArgumentException("Invalid mitigation quantity.");
            quantities.add(quantity);
            if (option.path("when").path("avoidsAll").asBoolean() && (armorUsed < 1 || hp != 0
                    || result.path("hpBeforeReplace").asInt(hp) != 0 || result.path("negated").asBoolean()))
                throw new IllegalArgumentException("This mitigation requires Armor Slots to reduce the damage to nothing.");
            if (option.has("giveFear")) {
                fearGrant += option.path("giveFear").asInt();
                fearSource = option.path("label").asText(fearSource);
                special = true;
            }
            if (option.has("clearStress")) special = true;
            if (option.path("hiddenRoll").asBoolean()) {
                int count = CharacterSheetRules.proficiencyTotal(before, campaign);
                if (count < 1) throw new IllegalArgumentException("Unyielding Armor needs positive current Proficiency.");
                DiceRoller.Result dice = DiceRoller.roll(count + "d6", config.maxDice(), diceRandom);
                int saved = dice.rolls().contains(6) ? 1 : 0;
                int clientSaved = armorUsed - armorMarked;
                int difference = clientSaved - saved;
                next.withObject("/armorTrack").put("on", next.path("armorTrack").path("on").asInt() + difference);
                int shownMarked = armorMarked;
                armorMarked += difference;
                // Task TX2a: the option's and the Armor line of the client's report are found and rebuilt from the damage data
                // (TextTemplates words them as damage.ts does), not matched by an entry name or a pattern of the shown text.
                Integer shownQuantity = option.path("quantity").asBoolean() ? quantity : null;
                String label = option.path("label").asText();
                // Task TX2c: the lines are texts.json templates; the option's line is found around its client-rolled faces.
                String marker = "\u0000";
                String optionLine = "• " + TextTemplates.damageUsed(TextTemplates.mitigationWithDice(TextTemplates.mitigationUsed(label, shownQuantity, null), marker));
                String optionStart = optionLine.substring(0, optionLine.indexOf(marker));
                String optionEnd = optionLine.substring(optionLine.indexOf(marker) + marker.length());
                String armorLine = "• " + TextTemplates.damageUsed(TextTemplates.armorUsed(armorUsed, shownMarked));
                String[] reportLines = report.split("\n", -1);
                for (int i = 0; i < reportLines.length; i++) {
                    if (reportLines[i].startsWith(optionStart) && reportLines[i].endsWith(optionEnd)
                            && reportLines[i].length() > optionStart.length() + optionEnd.length())
                        reportLines[i] = "• " + TextTemplates.damageUsed(TextTemplates.mitigationUsed(label, shownQuantity, dice.rolls()));
                    else if (reportLines[i].equals(armorLine))
                        reportLines[i] = "• " + TextTemplates.damageUsed(TextTemplates.armorUsed(armorUsed, armorMarked));
                }
                report = String.join("\n", reportLines);
                special = true;
            }
        }
        if (!special || fearGrant < 0 || fearGrant > 1) throw new IllegalArgumentException("No Bone/Valor damage benefit selected.");
        if (paidLimits.has("usage")) next.set("usage", paidLimits.path("usage"));
        for (JsonNode option : mitigations) {
            for (var fields = option.path("armorCost").fields(); fields.hasNext();) {
                var cost = fields.next();
                int difference = armorMarked - result.path("armorMarked").asInt();
                if (difference == 0) continue;
                int amount = featureAmount(cost.getValue(), before) * difference;
                ObjectNode track = requireTrack(next, cost.getKey());
                track.put("on", track.path("on").asInt() + ("hope".equals(cost.getKey()) ? -amount : amount));
            }
        }
        BoneValorRules.validateDamage(before, next, hp);
        int stressCost = 0, hopeCost = 0, clearStress = 0, gainHope = 0;
        for (int i = 0; i < mitigations.size(); i++) {
            JsonNode option = mitigations.get(i);
            stressCost += mitigationAmount(option.path("cost").path("stress"), before, hp) * quantities.get(i)
                    + mitigationAmount(option.path("armorCost").path("stress"), before, hp) * armorMarked;
            hopeCost += mitigationAmount(option.path("cost").path("hope"), before, hp) * quantities.get(i)
                    + mitigationAmount(option.path("armorCost").path("hope"), before, hp) * armorMarked;
            if (hp > 0) clearStress += option.path("clearStress").asInt();
            gainHope += Math.max(0, option.path("gainHope").asInt());
            if (option.path("recoveryChoice").asBoolean()) {
                boolean recoverStress = "stress".equals(input.path("recovery").asText())
                        || !input.has("recovery") && before.path("hope").path("on").asInt() >= before.path("hope").path("slots").asInt();
                if (recoverStress) clearStress++;
                else gainHope++;
            }
        }
        int freeStress = before.path("stress").path("slots").asInt() - before.path("stress").path("on").asInt() - stressCost;
        for (JsonNode option : mitigations) {
            int marked = Math.min(Math.max(0, option.path("markStress").asInt()), Math.max(0, freeStress));
            stressCost += marked;
            freeStress -= marked;
        }
        int armorBeforeRewards = before.path("armorTrack").path("on").asInt() + armorMarked;
        dmmt.online.automation.PassiveStatFold rewardFold = null;
        for (JsonNode card : before.path("loadout")) {
            // Task L2c: a v2 card's damage.after rules (v1 conditionalDamageRewards), whose conditions read the committed damage.
            // Task M3: a loadout card still in v1 form fails visibly (its rewards are no longer read).
            SourceAutomation.of(card.path("automation")).requireCurrent(card.path("name").asText(""));
            if (SourceAutomation.of(card.path("automation")).isV2()) {
                for (JsonNode rule : card.path("automation").path("rules")) {
                    if (!"event".equals(rule.path("trigger").path("type").asText())
                            || !"damage.after".equals(rule.path("trigger").path("event").asText())) continue;
                    if (rewardFold == null)
                        rewardFold = CharacterSheetRules.lifecycleFold(before, campaign.getFear(), CharacterSheetRules.disabledActors(campaign));
                    boolean holds;
                    try {
                        holds = rewardFold.eventCondition(card.path("automation"), rule, Map.of("damage", Map.of(
                                "amount", (double) (result.path("negated").asBoolean() ? 0 : result.path("damage").asInt()),
                                "severity", (double) (result.path("negated").asBoolean() ? 0 : result.path("final").asInt()),
                                "markedHp", (double) hp, "type", input.path("type").asText("physical"),
                                // As v1's host reads noArmorMarked here: the committed Armor Slots the damage marked.
                                "armorMarked", (double) armorMarked)));
                    } catch (RuntimeException error) {
                        throw new IllegalArgumentException("This mitigation uses a value the host cannot apply.");
                    }
                    // An inactive card, or a reward whose condition fails, gives nothing (as the browser skips it).
                    if (!holds) continue;
                    int[] reward = MitigationRules.damageReward(rule);
                    gainHope += reward[0];
                    if (reward[1] > 0) {
                        int cleared = Math.min(armorBeforeRewards, reward[1]);
                        armorBeforeRewards -= cleared;
                        gainHope += overflowGain(before, next, reward[1], cleared);
                    }
                }
            }
        }
        if (stressCost > before.path("stress").path("slots").asInt() - before.path("stress").path("on").asInt()
                || hopeCost > before.path("hope").path("on").asInt())
            throw new IllegalArgumentException("Not enough Hope or unmarked Stress for the selected mitigation.");
        next.withObject("/stress").put("on", Math.max(0, before.path("stress").path("on").asInt() + stressCost - clearStress));
        next.withObject("/hope").put("on", Math.min(before.path("hope").path("slots").asInt(),
                before.path("hope").path("on").asInt() - hopeCost + gainHope));
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), next);
        // Task M3: v1's Zone of Protection effects (protectionZone) and v1 endOnSourceSevere/endOnDamage fields are no longer read.
        if (result.path("final").asInt() >= 3) {
            changed.putAll(removeSourceSevereEffects(actor, result.path("final").asInt()));
            // Task K2: the damaged sheet itself is saved from `next`, so its own v2 source ends run on it too.
            HostEffectLifecycle.afterSourceDamage(next, actor.getId(), actor.getId(), result.path("final").asInt(), campaign);
        }
        changed.put(actor.getId(), next);
        if (fearGrant > 0) report += "\n" + TextCatalog.sharedText("damage.gaveFear", Map.of("source", fearSource, "amount", fearGrant));
        ObjectNode message = chatMessage(actor.getOwnerId(), actor.getName(), null, report);
        message.put("actorId", actor.getId());
        message.put("incomingDamage", result.path("damage").asInt(input.path("damage").asInt()) > 0
                && !result.path("negated").asBoolean());
        int fear = campaign.getFear() + fearGrant;
        normalizeDeathChanges(changed);
        for (ObjectNode sheet : changed.values()) sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
        store.saveFearReward(campaign.getId(), changed, null, List.of(message), fear);
        campaign.setFear(fear);
        if (fearGrant > 0) patchAllMaps(snapshot -> snapshot.put("fear", fear));
        host.campaignChanged(campaign);
        for (var entry : changed.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        deliver(message, null, false);
    }

    private synchronized void resolveHelpAlly(Campaign.Actor actor, JsonNode request) throws IOException {
        Campaign.Actor ally = campaign.actor(request.path("targetActorId").asText());
        if (ally == null || ally.isDisabled() || actor.getId().equals(ally.getId()) || !hasPlayerSheet(ally))
            throw new IllegalArgumentException("Choose an active ally with a saved player character sheet.");
        ObjectNode sheet = storedSheet(actor.getId());
        ObjectNode target = storedSheet(ally.getId());
        // Task M3: this request is the standard Help an Ally (1 Hope, d6). A feature's help is a v2 help rule run through the
        // automation batch (task K1); the v1 helpAlly actions are gone.
        String key = request.path("key").asText();
        if (!key.isBlank()) {
            JsonNode source = featureSource(sheet, key);
            String name = source.path("name").asText("");
            sourceAutomation(key, name, source.path("automation")).requireCurrent(name);
            throw new IllegalArgumentException(TextCatalog.sharedText("help.blocked.gone"));
        }
        applyFeatureCost(sheet, MAPPER.createObjectNode().put("hope", 1));
        ObjectNode message = giveHelp(actor, sheet, ally, target, null, 6, false, 1);
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), sheet);
        changed.put(ally.getId(), target);
        commitFeatureSheets(changed, message, true);
        for (var entry : changed.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        deliver(message, null, false);
    }

    /**
     * Gives {@code ally} the help of {@code actor} and returns the Help an Ally announcement (not yet delivered): the help's own
     * {@code die} raised by the helper's help declarations, the helper's Experiences and the helper armor's Evasion. Task K1: the
     * ally's help effect is a v2 effect (`HelpAllyRules.v2Effect`), for a v1 help request and a v2 help rule's batch alike, so the
     * ally's roll with it is sent first through the ordinary roll path; the helper's v2 declarations are read (task M3: no v1 ones).
     * {@code feature} names the help's source (null for the standard help); {@code hopeCost} is the Hope it cost.
     */
    private ObjectNode giveHelp(Campaign.Actor actor, ObjectNode sheet, Campaign.Actor ally, ObjectNode target, String feature, int ownDie,
                                boolean spellcastOnly, int hopeCost) throws IOException {
        int die = helpAllyDie(sheet, ownDie);
        ObjectNode effect = HelpAllyRules.v2Effect("help-" + java.util.UUID.randomUUID(), actor.getId(), actor.getName(), die,
                spellcastOnly, helpExperiences(sheet));
        target.withArray("effects").add(effect);
        List<String> report = new ArrayList<>();
        report.add(TextCatalog.sharedText("help.announce." + (spellcastOnly ? "spellcast" : "action") + (hopeCost > 0 ? "Hope" : "NoHope"),
                Map.of("actor", actor.getName(), "ally", ally.getName(), "die", die, "amount", hopeCost)));
        int grantedEvasion = helperEvasion(sheet, target, hopeCost);
        if (grantedEvasion > 0) report.add(TextCatalog.sharedText("help.helperArmor", Map.of("amount", grantedEvasion)));
        ObjectNode message = chatMessage(actor.getOwnerId(), actor.getName(), null, String.join("\n", report));
        message.put("actorId", actor.getId());
        ObjectNode announcement = message.putObject("helpAlly").put("helper", actor.getName()).put("ally", ally.getName())
                .put("die", die).put("hopeSpent", hopeCost);
        if (feature != null) announcement.put("feature", feature);
        if (spellcastOnly) announcement.put("spellcastOnly", true);
        if (grantedEvasion > 0) announcement.put("evasion", grantedEvasion);
        return message;
    }

    /**
     * The helper's Experiences the ally may add (task K1's v2 {@code helpExperiences} marker on a loadout card), once per such card.
     */
    private List<HelpAllyRules.Experience> helpExperiences(ObjectNode sheet) {
        List<HelpAllyRules.Experience> experiences = new ArrayList<>();
        for (JsonNode card : sheet.path("loadout")) {
            String name = card.path("name").asText();
            String cardKey = "card:" + name;
            SourceAutomation automation = sourceAutomation(cardKey, name, card.path("automation"));
            boolean offers = automation.isV2() && automation.validate("domain-cards", name).valid()
                    && !automation.validate("domain-cards", name).automation().steps("passive", "helpExperiences").isEmpty();
            if (offers) experiences.addAll(HelpAllyRules.experiences(sheet.path("experiences")));
        }
        return experiences;
    }

    /**
     * The Evasion the helper's active armor gives both characters for this help (0 for none): task K1's v2 {@code helpEvasion}
     * marker, spending its counter while that has a use left. Only a help that cost Hope gives it. The Helper effects are added to
     * both sheets as v2 effect instances (a passive {@code modify} of Evasion until the end of the scene; task M3: no longer a
     * v1 instance with {@code modifiers}).
     */
    private int helperEvasion(ObjectNode sheet, ObjectNode target, int hopeCost) {
        JsonNode armor = sheet.path("activeArmor");
        if (!armor.isObject() || hopeCost <= 0) return 0;
        String armorName = armor.path("name").asText();
        SourceAutomation automation = sourceAutomation("armor:" + armorName, armorName, armor.path("automation"));
        int evasion = automation.isV2() ? spendHelpEvasion(sheet, armor, automation, armorName) : 0;
        if (evasion <= 0) return 0;
        for (ObjectNode recipient : List.of(sheet, target)) {
            String id = "helper-" + java.util.UUID.randomUUID();
            ObjectNode bonus = recipient.withArray("effects").addObject().put("id", id).put("key", id)
                    .put("name", TextCatalog.sharedText("help.evasion.name")).put("source", armorName).put("kind", "buff").put("stacking", "stack")
                    .put("until", "scene").put("text", TextCatalog.sharedText("help.evasion.text", Map.of("amount", evasion)));
            bonus.putObject("params");
            ObjectNode rule = bonus.putObject("automation").putArray("rules").addObject().put("id", "helper-evasion");
            rule.putObject("trigger").put("type", "passive");
            rule.putArray("steps").addObject().put("type", "modify").put("stat", "evasion").put("value", evasion);
        }
        return evasion;
    }

    /**
     * Task K1: a v2 armor's {@code helpEvasion {amount, counter}}: while the counter (a literal maximum) has a use left, spends one in
     * the armor's saved automation state and returns the amount; otherwise 0.
     */
    private static int spendHelpEvasion(ObjectNode sheet, JsonNode armor, SourceAutomation automation, String armorName) {
        SourceAutomation.Validation validation = automation.validate("armor", armorName);
        String instance = armor.path("instanceId").asText("");
        if (!validation.valid() || instance.isEmpty()) return 0;
        List<SourceAutomation.Step> markers = validation.automation().steps("passive", "helpEvasion");
        if (markers.isEmpty()) return 0;
        JsonNode marker = markers.getFirst().node();
        String counter = marker.path("counter").asText();
        JsonNode declaration = null;
        for (SourceAutomation.Declaration candidate : validation.automation().declarations().counters())
            if (candidate.id().equals(counter)) declaration = candidate.step().node();
        if (declaration == null || !declaration.path("max").isNumber()) return 0;
        if (!(sheet.path("automationState") instanceof ObjectNode state)) {
            ObjectNode created = sheet.putObject("automationState").put("version", 1);
            created.putObject("sources");
            return spendHelpEvasion(sheet, armor, automation, armorName);
        }
        if (state.path("version").asInt(-1) != 1) return 0;
        if (!(state.path("sources") instanceof ObjectNode sources)) return 0;
        if (!(sources.path(instance) instanceof ObjectNode record)) {
            ObjectNode created = sources.putObject(instance);
            created.putObject("source").put("kind", "armor").put("name", armorName);
            return spendHelpEvasion(sheet, armor, automation, armorName);
        }
        if (record.path("legacy").asBoolean(false)) return 0;
        ObjectNode counters = record.path("counters") instanceof ObjectNode existing ? existing : record.putObject("counters");
        int used = counters.path(counter).path("used").asInt(0);
        if (used >= declaration.path("max").asInt()) return 0;
        counters.putObject(counter).put("used", used + 1).put("per", declaration.path("per").asText());
        return marker.path("amount").asInt();
    }

    /**
     * The help's advantage die: its own {@code sides}, raised by (task K1) the {@code helpDie} declarations of the helper's active v2
     * sources whose rule condition holds. Task M3: v1 {@code helpAllyDie} overrides are no longer read.
     */
    private int helpAllyDie(ObjectNode sheet, int ownDie) {
        int sides = ownDie;
        // The v2 declarations, evaluated like the browser's (their rule condition reads the helper's tracks).
        for (dmmt.online.automation.PassiveStatFold.PassiveOperation operation : CharacterSheetRules.lifecycleFold(sheet, campaign.getFear(),
                CharacterSheetRules.disabledActors(campaign)).activePassiveOperations("helpDie"))
            if (HelpAllyRules.DICE.contains(operation.operation().path("die").asInt()))
                sides = Math.max(sides, operation.operation().path("die").asInt());
        return sides;
    }

    private boolean activeCardKey(ObjectNode sheet, String key) {
        if (key.equals("card:Resurrection") && sheet.path("resurrectionVaulted").asBoolean()) return false;
        for (JsonNode card : sheet.path("loadout"))
            if (!card.path("permanentlyVaulted").asBoolean()
                    && (key.equals("card:" + card.path("name").asText()) || key.startsWith("card:" + card.path("name").asText() + "/"))) return true;
        return false;
    }

    private synchronized void resolveBoneValorRest(Campaign.Actor actor, JsonNode request) throws IOException {
        ObjectNode before = storedSheet(actor.getId());
        if (!(request.path("sheet") instanceof ObjectNode next)) throw new IllegalArgumentException("Invalid rest sheet.");
        SplendorActions.preserveSave(next, before);
        String kind = request.path("kind").asText();
        if (!List.of("short", "long").contains(kind)) throw new IllegalArgumentException("Choose a short or long rest.");
        DmEffectProtection.validate(before, next, kind);
        if (next.path("featureRevision").asLong() != before.path("featureRevision").asLong())
            throw new IllegalArgumentException("The character changed. Reopen downtime.");
        String problem = CharacterSheetRules.problem(next, before, actor.isTestingCharacter(), campaign);
        if (problem != null) throw new IllegalArgumentException(problem);
        BoneValorRules.validateRest(before, next, request);
        refreshCatalogSheet(next);
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), next);
        List<String> report = new ArrayList<>();
        // As asText(default) did: a missing or null report gets the shared default.
        report.add(request.path("report").isMissingNode() || request.path("report").isNull()
                ? TextCatalog.sharedText("rest.completed") : request.path("report").asText());
        // Task Z2: the operations the rest's v2 rules staged on other characters, applied to their saved sheets in this transaction.
        if (request.path("result").has("allies")) applyRestAllies(actor, before, next, request.path("result").path("allies"), changed, report);
        // Task M3: v1 rest modifiers and passives of loadout cards (Armorer's repairAllies, Recovery's chooseAlly) are no longer
        // run: their v2 rest rules stage their changes on other characters (task Z2, applyRestAllies above).
        ObjectNode message = chatMessage(actor.getOwnerId(), actor.getName(), null, String.join("\n", report));
        message.put("actorId", actor.getId());
        for (JsonNode card : before.path("loadout")) {
            String key = "card:" + card.path("name").asText();
            // Task RD1: a v2 downtime action's restConfig forage.
            for (String move : hostDowntimeMoves(key, card, "domain-cards", "forage", request.path("picks")).keySet()) {
                long picks = java.util.stream.StreamSupport.stream(request.path("picks").spliterator(), false)
                        .filter(pick -> !pick.path("ally").asBoolean() && move.equals(pick.path("move").asText())).count();
                if (picks > 1) throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageOnce"));
                if (picks == 0) continue;
                ensureForageCapacity(next, actor.getId());
                DiceRoller.Result forage = DiceRoller.roll("1d6", config.maxDice(), diceRandom);
                int face = forage.total();
                // Task TX3c: the forage lines are shared texts, named by the card that forages (its name, not a literal).
                String forager = card.path("name").asText();
                report.add(TextCatalog.sharedText("rest.forage.roll", Map.of("source", forager, "dice", "1d6", "result", face)));
                if (face < 6) addForagedItem(next, actor.getId(), FORAGED_ITEMS.get(face - 1), report);
                else {
                    ArrayNode choices = MAPPER.createArrayNode();
                    for (String id : FORAGED_ITEMS) {
                        JsonNode item = foragedItem(id);
                        String label = TextCatalog.sharedText("rest.forage.option", Map.of("source", forager, "item", item.path("name").asText()));
                        ObjectNode choice = choices.addObject().put("id", id).put("label", label)
                                .put("sourceOnly", true).put("exclusiveClaim", true);
                        // Task TX2b: the option's button and report title are explicit, as a claim rule's are.
                        choice.putObject("texts").put("chatButton", label).put("reportTitle", label);
                        choice.putArray("steps").addObject().put("op", "inventory").put("itemId", id);
                    }
                    attachActionBenefits(message, actor, next, MAPPER.createObjectNode().put("allowSourceOwner", true), choices);
                    report.add(TextCatalog.sharedText("rest.forage.choose"));
                }
            }
        }
        craftRecipeConsumables(before, next, request.path("picks"), report);
        message.put("text", String.join("\n", report));
        if ("short".equals(kind) && request.path("result").path("dice").isArray()) message.set("restDice", request.path("result").path("dice"));
        commitFeatureSheets(changed, message, true);
        sessionRolls.add(rollKey(message.path("id").asLong(), message.path("ts").asLong()));
        for (var entry : changed.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        deliver(message, null, false);
    }

    private static final List<String> REST_EVENTS = List.of("rest.started", "rest.move", "rest.completed", "rest.ended");

    /**
     * Task Z2 (cross-actor rest operations): the operations the rest's v2 rules staged on other characters ({@code result.allies}:
     * per rule run its source, rule and operations, as the runtime records them), applied to those characters' saved sheets in the
     * rest's transaction through {@link AutomationBatch}, which refuses a change staged from a stale copy (409). Each run's rule must be
     * a rest rule (a rule on a rest event, or a downtime action) of a source of the resting character that declares the step with a
     * {@code target}; an operation on the resting character itself is refused (the rest's own changes are in its sheet). A v2
     * armor's {@code armor.cleared} rules run in the batch (task Z4).
     */
    private void applyRestAllies(Campaign.Actor actor, ObjectNode before, ObjectNode next, JsonNode allies, Map<String, ObjectNode> changed,
                                 List<String> report) throws IOException {
        String actorId = actor.getId();
        if (!allies.isArray() || allies.isEmpty() || allies.size() > AutomationBatch.MAX_RUNS)
            throw new AutomationBatch.Rejection(400, "Invalid rest operations on other characters.", actorId);
        ArrayNode operations = MAPPER.createArrayNode();
        ArrayNode runs = MAPPER.createArrayNode();
        ObjectNode sources = MAPPER.createObjectNode();
        JsonNode saved = next.path("automationState").path("sources");
        for (JsonNode run : allies) {
            String key = run.path("source").asText("");
            String ruleId = run.path("rule").asText("");
            String name = run.path("name").asText("");
            JsonNode ops = run.path("operations");
            if (key.isBlank() || ruleId.isBlank() || !ops.isArray() || ops.isEmpty())
                throw new AutomationBatch.Rejection(400, "Invalid rest operations on other characters.", actorId);
            SourceAutomation.V2 rules = batchSourceRules(before, key, name);
            JsonNode rule = null;
            if (rules != null)
                for (SourceAutomation.Rule candidate : rules.rules()) {
                    JsonNode trigger = candidate.node().path("trigger");
                    boolean restRule = "event".equals(trigger.path("type").asText()) && REST_EVENTS.contains(trigger.path("event").asText())
                            || "action".equals(trigger.path("type").asText()) && "downtime".equals(trigger.path("timing").asText());
                    if (candidate.id().equals(ruleId) && restRule) rule = candidate.node();
                }
            if (rule == null) throw new AutomationBatch.Rejection(403, "This rule cannot change other characters during a rest.", actorId);
            for (JsonNode op : ops) {
                String type = op.path("type").asText("");
                String target = "change".equals(type) ? op.path("resource").path("resource").path("actor").asText("") : op.path("holder").asText("");
                boolean declared = "change".equals(type) ? targetedStep(rule.path("steps"), "change")
                        : ("applyEffect".equals(type) || "removeEffect".equals(type)) && targetedStep(rule.path("steps"), "applyEffect");
                if (!declared) throw new AutomationBatch.Rejection(403, "This rule cannot change other characters that way during a rest.", actorId);
                if (target.isBlank() || target.equals(actorId) || target.startsWith("entity:"))
                    throw new AutomationBatch.Rejection(400, "A rest's own changes are in its sheet; its operations act on other characters only.", actorId);
                operations.add(op);
            }
            // Task TX2b: a run names its rule's label (required), never its ID.
            String label = run.path("label").asText("").strip();
            if (label.isEmpty()) throw new AutomationBatch.Rejection(400, "A rest run needs its rule's label.", actorId);
            runs.addObject().put("source", key).put("rule", ruleId).put("operations", ops.size())
                    .put("label", label.substring(0, Math.min(240, label.length())));
            if (!sources.has(key)) {
                ObjectNode declaration = sources.putObject(key);
                declaration.set("expected", saved.has(key) ? saved.get(key).deepCopy() : MAPPER.nullNode());
                declaration.put("kind", run.path("kind").asText("")).put("name", name);
            }
        }
        ObjectNode batch = MAPPER.createObjectNode().put("version", 1).put("actorId", actorId);
        String first = runs.get(0).path("source").asText();
        batch.putObject("source").put("key", first).put("name", sources.path(first).path("name").asText());
        batch.put("rule", runs.get(0).path("rule").asText());
        // Task TX2b: the batch's required label, its runs' rule labels joined as the browser joins a multi-run request's.
        List<String> labels = new ArrayList<>();
        runs.forEach(run -> labels.add(run.path("label").asText()));
        String joined = String.join(", ", labels);
        batch.put("label", joined.substring(0, Math.min(240, joined.length())));
        batch.set("sources", sources);
        batch.set("operations", operations);
        batch.set("runs", runs);
        batch.putArray("reports");
        Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>();
        sheets.put(actorId, next);
        for (String targetId : automationBatchTargetIds(batch)) {
            if (sheets.containsKey(targetId)) continue;
            Campaign.Actor target = campaign.actor(targetId);
            if (target == null || target.isDisabled() || !hasPlayerSheet(target))
                throw new AutomationBatch.Rejection(403, "Choose an active character with a saved sheet.", actorId);
            sheets.put(targetId, changed.containsKey(targetId) ? changed.get(targetId) : storedSheet(targetId));
        }
        AutomationBatch.Result result = AutomationBatch.apply(batch, actorId, sheets, campaign.getFear(), null,
                CharacterSheetRules.disabledActors(campaign), (card, spell) -> false,
                key -> batchSourceRules(next, key, sources.path(key).path("name").asText("")));
        for (var entry : sheets.entrySet())
            if (!entry.getKey().equals(actorId) && result.changedActors().contains(entry.getKey())) changed.put(entry.getKey(), entry.getValue());
        // Task Z4: the batch already ran a v2 armor's armor.cleared rules for each cleared ally (their lines are its reports).
        report.addAll(result.reports());
    }

    /** Task Z2: whether {@code steps} (nested ones included) hold a step of {@code type} with a {@code target}. */
    private static boolean targetedStep(JsonNode steps, String type) {
        for (JsonNode step : steps) {
            if (type.equals(step.path("type").asText()) && step.has("target")) return true;
            for (String nested : List.of("then", "else", "steps"))
                if (step.path(nested).isArray() && targetedStep(step.path(nested), type)) return true;
        }
        return false;
    }

    /**
     * Task RD1: the downtime moves of a sheet row that the host resolves at the rest, keyed by the move ID the rest dialog sends
     * ({@code act:<key>|<action or rule ID>}): {@code craft} (the consumable a recipe crafts) or {@code forage} (a forage roll), named
     * in the top-level {@code restConfig} of a v2 downtime action rule. Only a source one of the rest's {@code picks} names is read; an
     * invalid v2 source or (task M3) a source still in v1 form named that way refuses the rest (it is not silently skipped).
     */
    private Map<String, JsonNode> hostDowntimeMoves(String key, JsonNode row, String defaultCategory, String field, JsonNode picks) {
        Map<String, JsonNode> moves = new java.util.LinkedHashMap<>();
        boolean named = false;
        for (JsonNode pick : picks) named |= pick.path("move").asText().startsWith("act:" + key + "|");
        if (!named) return moves;
        String name = row.path("name").asText();
        SourceAutomation source = sourceAutomation(key, name, row.path("automation")).requireCurrent(name);
        if (!source.isV2()) return moves;
        JsonNode linked = row.path("catalog").path("category");
        String category = linked.isTextual() && Set.of("ancestries", "armor", "classes", "communities", "consumables",
                "domain-cards", "items", "transformations", "weapons").contains(linked.asText()) ? linked.asText() : defaultCategory;
        for (SourceAutomation.Rule rule : source.v2(category, name.isBlank() ? "source" : name).rules("action")) {
            if (!"downtime".equals(rule.node().path("trigger").path("timing").asText())) continue;
            for (JsonNode step : rule.steps()) {
                if (!"restConfig".equals(step.path("type").asText())) continue;
                if (step.has(field)) moves.put("act:" + key + "|" + rule.id(), step.get(field));
                break;
            }
        }
        return moves;
    }

    private static final List<String> FORAGED_ITEMS = List.of("foraged-food", "foraged-relic", "foraged-rune", "foraged-vial", "foraged-charm");

    private JsonNode foragedItem(String id) throws IOException {
        if (!FORAGED_ITEMS.contains(id)) throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageItem"));
        JsonNode consumables = host.compendiumDirectory() == null ? null : catalogs().document("consumables");
        if (consumables == null) throw new IllegalArgumentException(TextCatalog.sharedText("rest.error.compendiumUnavailable"));
        for (JsonNode entry : consumables.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageMissing"));
    }

    private void ensureForageCapacity(ObjectNode sheet, String actorId) throws IOException {
        int carried = 0;
        for (Campaign.Actor actor : campaign.getActors()) {
            if (!hasPlayerSheet(actor)) continue;
            JsonNode inventory = (actorId.equals(actor.getId()) ? sheet : storedSheet(actor.getId())).path("inventory");
            for (JsonNode item : inventory)
                // Task TX3c: a foraged consumable by its flag or its catalog id, not by its shown name.
                if (item.path("foraged").asBoolean() || FORAGED_ITEMS.contains(item.path("catalog").path("id").asText()))
                    carried = Math.addExact(carried, Math.max(0, item.path("qty").asInt()));
        }
        if (carried >= 5) throw new IllegalArgumentException(TextCatalog.sharedText("rest.blocked.forageCarry"));
    }

    private void addForagedItem(ObjectNode sheet, String actorId, String id, List<String> report) throws IOException {
        ensureForageCapacity(sheet, actorId);
        addCatalogConsumable(sheet, foragedItem(id), true, report);
    }

    /** Recipe downtime moves (`downtime.craft`): adds the crafted catalog consumable, respecting the per-item cap of 5. */
    private void craftRecipeConsumables(ObjectNode before, ObjectNode next, JsonNode picks, List<String> report) throws IOException {
        for (JsonNode recipe : before.path("inventory")) {
            if (recipe.path("custom").asBoolean() || recipe.path("qty").asInt() < 1) continue;
            String name = recipe.path("name").asText();
            String key = "item:" + name;
            // Task RD1: a v2 downtime action's restConfig craft.
            for (Map.Entry<String, JsonNode> crafted : hostDowntimeMoves(key, recipe, "consumable".equals(recipe.path("type").asText()) ? "consumables" : "items", "craft", picks).entrySet()) {
                String craft = crafted.getValue().asText("");
                if (craft.isBlank()) continue;
                String move = crafted.getKey();
                for (JsonNode pick : picks) {
                    if (pick.path("ally").asBoolean() || !move.equals(pick.path("move").asText())) continue;
                    JsonNode entry = consumableEntry(craft);
                    int carried = 0;
                    for (JsonNode item : next.path("inventory"))
                        if (!item.path("custom").asBoolean() && "consumable".equals(item.path("type").asText())
                                && entry.path("name").asText().equals(item.path("name").asText())) carried += Math.max(0, item.path("qty").asInt());
                    if (carried >= 5)
                        throw new IllegalArgumentException("You already carry 5 " + entry.path("name").asText() + ". Use or remove one before crafting.");
                    report.add(TextCatalog.sharedText("rest.crafted", Map.of("source", name, "item", entry.path("name").asText())));
                    addCatalogConsumable(next, entry, false, report);
                }
            }
        }
    }

    private JsonNode consumableEntry(String id) throws IOException {
        JsonNode consumables = catalogs().document("consumables");
        if (consumables != null) for (JsonNode entry : consumables.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new IllegalArgumentException(TextCatalog.sharedText("rest.error.craftedMissing"));
    }

    private void addCatalogConsumable(ObjectNode sheet, JsonNode entry, boolean foraged, List<String> report) {
        ObjectNode item = MAPPER.createObjectNode().put("name", entry.path("name").asText())
                .put("qty", 1).put("type", "consumable").put("note", entry.path("text").asText());
        if (foraged) item.put("foraged", true);
        else item.put("capped", true);
        if (entry.hasNonNull("image")) item.set("image", entry.get("image").deepCopy());
        item.set("automation", entry.path("automation").deepCopy());
        ObjectNode identity = ChatCards.identity(item);
        identity.remove(List.of("foraged", "capped", "image"));
        ObjectNode stack = null;
        for (JsonNode existing : sheet.withArray("inventory")) {
            if (!(existing instanceof ObjectNode object) || object.path("name").asText("").isBlank()) continue;
            ObjectNode existingIdentity = ChatCards.identity(object);
            existingIdentity.remove(List.of("catalog", "foraged", "capped", "image"));
            if (existingIdentity.equals(identity)) {
                stack = object;
                break;
            }
        }
        if (stack == null) sheet.withArray("inventory").add(item);
        else {
            stack.put("qty", Math.addExact(Math.max(0, stack.path("qty").asInt(1)), 1));
            if (foraged) stack.put("foraged", true);
        }
        sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
        report.add(TextCatalog.sharedText("rest.inventoryAdded", Map.of("item", entry.path("name").asText())));
    }

    /**
     * The critical-hit Proficiency a source adds to a manually marked critical (read through the P4 accessor): (task F4) the
     * critical-only {@code outgoingDamage} Proficiency of its automatic before-roll damage rules; the weapon's range is not checked
     * here. Task M3: a source still in v1 form fails visibly.
     */
    static int criticalProficiency(SourceAutomation automation, String category, String name) {
        automation.requireCurrent(name);
        if (!automation.isV2()) return 0;
        int total = 0;
        for (SourceAutomation.Rule source : automation.v2(category, name).rules("roll")) {
            JsonNode rule = source.node();
            JsonNode trigger = rule.path("trigger");
            if (!"roll".equals(trigger.path("type").asText()) || !"before".equals(trigger.path("phase").asText())
                    || !"damage".equals(trigger.path("on").asText()) || !"automatic".equals(trigger.path("activation").asText())) continue;
            for (JsonNode step : rule.path("steps"))
                if ("outgoingDamage".equals(step.path("type").asText()) && step.path("critical").asBoolean())
                    total += step.path("proficiency").asInt();
        }
        return total;
    }

    private static final class FeatureIoException extends RuntimeException {
        FeatureIoException(IOException cause) { super(cause); }
    }

    private boolean hasPlayerSheet(Campaign.Actor actor) throws IOException {
        return actor.getOwnerId() != null && campaign.player(actor.getOwnerId()) != null
                && store.loadSheet(campaign.getId(), actor.getId()) != null;
    }

    /**
     * The benefits the character's features add to the reports of the source tagged {@code key} (task G3b2: the claim rules of a v2
     * feature whose trigger is invited by that tag), as chat options. {@code except} skips that source instance. Task M3: v1
     * {@code actionBenefits} are no longer read.
     */
    private ArrayNode invitedClaims(ObjectNode sheet, String key, String except) {
        ArrayNode benefits = MAPPER.createArrayNode();
        for (JsonNode feature : sheet.path("features")) {
            String name = feature.path("name").asText();
            SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation("feat:" + name, name, null), feature.path("automation"));
            if (resolved.isV2()) {
                String instance = feature.path("instanceId").asText("");
                if (instance.isEmpty() || instance.equals(except)) continue;
                // An invalid v2 feature offers nothing here rather than failing every other action of the character; the sheet
                // reports the problem on the feature's row.
                SourceAutomation.Validation validation = resolved.validate(featureCategory(feature), name);
                if (!validation.valid()) {
                    LOG.warning("Ignoring the chat claims of invalid v2 feature " + name + ": " + validation.problem());
                    continue;
                }
                SourceAutomation.V2 rules = validation.automation();
                List<JsonNode> claims = new ArrayList<>();
                for (SourceAutomation.Rule rule : rules.rules("claim"))
                    if (key.equals(rule.node().path("trigger").path("invitedBy").asText(null))) claims.add(rule.node());
                benefits.addAll(claimOptions(instance, name, AutomationBatch.sourceKind((ObjectNode) sheet, instance),
                        featureCategory(feature), claims));
            }
        }
        return benefits;
    }

    private static String featureCategory(JsonNode feature) {
        JsonNode linked = feature.path("catalog").path("category");
        return linked.isTextual() && Set.of("ancestries", "classes", "communities", "transformations").contains(linked.asText())
                ? linked.asText() : "classes";
    }

    /**
     * Chat options of v2 claim rules (task G3b2) in v1's ChatBenefit wire shape ({id, label, texts, exclusiveClaim, sourceOnly,
     * steps: []}) plus the source instance key and rule; each carries its source ({name, kind, category, automation: {rules}} with
     * the offered claim rules) under "$source", which attachActionBenefits moves into the claims' sources.
     */
    private static ArrayNode claimOptions(String source, String name, String kind, String category, List<JsonNode> claims) {
        ArrayNode options = MAPPER.createArrayNode();
        if (claims.isEmpty()) return options;
        ObjectNode meta = MAPPER.createObjectNode().put("name", name).put("kind", kind).put("category", category);
        ArrayNode rules = meta.putObject("automation").putArray("rules");
        claims.forEach(rule -> rules.add(rule.deepCopy()));
        for (JsonNode rule : claims) {
            ObjectNode option = options.addObject().put("id", rule.path("id").asText()).put("label", rule.path("label").asText());
            if (rule.path("texts").isObject()) option.set("texts", rule.path("texts").deepCopy());
            if (rule.path("trigger").path("exclusive").asBoolean()) option.put("exclusiveClaim", true);
            if (rule.path("trigger").path("sourceOnly").asBoolean()) option.put("sourceOnly", true);
            option.putArray("steps");
            option.put("source", source).put("rule", rule.path("id").asText());
            option.set("$source", meta);
        }
        return options;
    }

    /**
     * Attaches a batch report's invitation (task G3b2) to its chat message as v1's actionBenefits: the inviting rule's claim rules,
     * then the claim rules other features of the character offer on reports of that source (v1 actionBenefits), with the
     * invitation's allowSourceOwner, maxClaims and excludeSourceActor, and the eligibility of v1's attachActionBenefits.
     */
    private void attachInvite(ObjectNode message, Campaign.Actor actor, ObjectNode sheet, AutomationBatch.Invite invite,
                              ObjectNode current) throws IOException {
        JsonNode spec = invite.invite();
        ArrayNode options = claimOptions(invite.source(), invite.name(), AutomationBatch.sourceKind(sheet, invite.source()),
                sourceCategory(sheet, invite.source()), invite.claims());
        String tag = legacySourceKey(sheet, invite.source());
        if (tag != null) options.addAll(invitedClaims(sheet, tag, invite.source()));
        if (options.isEmpty()) return;
        ObjectNode action = MAPPER.createObjectNode();
        if (spec.path("allowSourceOwner").asBoolean()) action.put("allowSourceOwner", true);
        if (spec.has("maxClaims")) action.put("chatBenefitLimit", spec.path("maxClaims").asInt());
        if (spec.path("excludeSourceActor").asBoolean()) action.put("excludeSourceActor", true);
        attachActionBenefits(message, actor, sheet, action, options);
        // Task G3c: a claim rule reads the inviting character's tracks as the report's posted them (event.claim.source); the host
        // applies a claim's change of the character to its live sheet.
        if (message.path("actionBenefits") instanceof ObjectNode claims) {
            // Task K9: the inviting character's current instance of each effect the claim rules require (v1 activationId).
            try {
                LinkedGrants.recordSourceEffects(claims, current);
            } catch (IllegalArgumentException e) {
                throw new AutomationBatch.Rejection(409, e.getMessage(), actor.getId());
            }
            ObjectNode tracks = MAPPER.createObjectNode();
            for (String track : List.of("hp", "stress", "armorTrack", "hope")) {
                JsonNode value = current.path(track);
                String name = "armorTrack".equals(track) ? "armor" : track;
                if ("hope".equals(track)) tracks.putObject(name).put("current", value.path("on").asInt()).put("max", value.path("slots").asInt());
                else tracks.putObject(name).put("marked", value.path("on").asInt()).put("max", value.path("slots").asInt());
            }
            claims.putObject("sourceActor").put("id", actor.getId()).put("name", actor.getName()).set("tracks", tracks);
        }
        sessionRolls.add(rollKey(message.path("id").asLong(), message.path("ts").asLong()));
    }

    /** The legacy usage key of a top-level sheet row or spell (`feat:`, `card:`, `weapon:`, `armor:`, `item:`), or null. */
    private static String legacySourceKey(ObjectNode sheet, String key) {
        String root = key.split("/", 2)[0];
        Map<String, String> prefixes = Map.of("features", "feat:", "heritage", "feat:", "loadout", "card:", "vault", "card:",
                "activeWeapons", "weapon:", "carriedWeapons", "weapon:", "activeArmor", "armor:", "carriedArmor", "armor:", "inventory", "item:");
        for (var field : prefixes.entrySet()) {
            JsonNode value = sheet.path(field.getKey());
            for (JsonNode row : value.isArray() ? value : value.isObject() ? MAPPER.createArrayNode().add(value) : MAPPER.createArrayNode()) {
                if (!root.equals(row.path("instanceId").asText(null))) continue;
                String name = field.getValue() + row.path("name").asText();
                if (key.equals(root)) return name;
                return key.startsWith(root + "/spell:") ? name + "/" + key.substring((root + "/spell:").length()) : null;
            }
        }
        return null;
    }

    /** The catalog category of a batch source of the sheet, as batchSourceRules reads it. */
    private static String sourceCategory(ObjectNode sheet, String key) {
        if (key.startsWith("effect:")) return "classes";
        if (key.contains("/spell:")) return "domain-cards";
        return switch (AutomationBatch.sourceKind(sheet, key)) {
            case "feature" -> "classes";
            case "heritage" -> "ancestries";
            case "card" -> "domain-cards";
            case "weapon" -> "weapons";
            case "armor" -> "armor";
            case "item" -> "items";
            default -> "classes";
        };
    }

    /** The key of an inviting character's source in a report's claims and in a claim batch (task G3b2). */
    static String claimSourceKey(String actorId, String sourceKey) {
        return "claim:" + actorId + ":" + sourceKey;
    }

    /** A claim batch's message, claim and inviting character (task G3b2). */
    private record ClaimContext(ObjectNode message, AutomationBatch.Claim claim) { }

    /**
     * Checks a claim batch (task G3b2) as v1's claimActionBenefit checks a claim, in the same order and with its messages: the
     * report is from this session and offers benefits, the claimant is eligible, its player has not claimed one yet, the claims
     * left (maxClaims), the source character (excludeSourceActor), the option, sourceOnly and an exclusive claim. The option must
     * be a v2 claim rule, the batch must run it, and its source is read from the inviting character's sheet through P4. Returns
     * a copy of the message with the claim recorded, for the batch to save in its transaction.
     */
    private ClaimContext claimContext(JsonNode request, Campaign.Actor actor) throws IOException {
        JsonNode value = request.path("claim");
        if (!value.isObject() || !value.path("message").isObject() || !value.path("benefit").isTextual())
            throw new AutomationBatch.Rejection(400, "A claim names its report and benefit.", actor.getId());
        JsonNode ref = value.path("message");
        long id = ref.path("id").asLong(-1), ts = ref.path("ts").asLong(-1);
        try {
            if (!sessionRolls.contains(rollKey(id, ts)))
                throw new IllegalArgumentException("That performance is not from this hosting session.");
            JsonNode history = store.historyEntry(campaign.getId(), id, ts);
            ObjectNode message = history instanceof ObjectNode object
                    && List.of("chat", "roll").contains(history.path("type").asText()) ? object.deepCopy() : null;
            if (message == null || !message.path("actionBenefits").isObject())
                throw new IllegalArgumentException("That message has no claimable benefit.");
            ObjectNode claims = (ObjectNode) message.path("actionBenefits");
            if (!containsText(claims.withArray("actorIds"), actor.getId())
                    || !claims.path("allowSourceOwner").asBoolean() && actor.getOwnerId().equals(message.path("fromId").asText()))
                throw new IllegalArgumentException("Choose an eligible ally who received this performance.");
            if (containsText(claims.withArray("claimedBy"), actor.getOwnerId()))
                throw new IllegalArgumentException("You already claimed a benefit from this performance.");
            if (claims.has("maxClaims") && claims.path("claimedBy").size() >= claims.path("maxClaims").asInt())
                throw new IllegalArgumentException("All conjured steeds from this cast are already claimed.");
            if (claims.path("excludeSourceActor").asBoolean() && actor.getId().equals(message.path("actorId").asText()))
                throw new IllegalArgumentException("The caster already has a conjured steed.");
            JsonNode benefit = null;
            for (JsonNode option : claims.path("options"))
                if (option.path("id").asText().equals(value.path("benefit").asText())) { benefit = option; break; }
            if (benefit == null) throw new IllegalArgumentException("That benefit is not available.");
            if (benefit.path("sourceOnly").asBoolean() && !actor.getId().equals(message.path("actorId").asText()))
                throw new IllegalArgumentException("Only the original caster can recover this payment.");
            if (benefit.path("exclusiveClaim").asBoolean() && !claims.withArray("claimedBy").isEmpty())
                throw new IllegalArgumentException("Another ally has already accepted this action.");
            if (!benefit.path("source").isTextual() || !benefit.path("rule").isTextual())
                throw new IllegalArgumentException("Claim this benefit with its own chat button.");
            String source = benefit.path("source").asText();
            if (!source.equals(request.path("source").path("key").asText()) || !benefit.path("rule").asText().equals(request.path("rule").asText()))
                throw new IllegalArgumentException("The claim does not run the claimed benefit.");
            Campaign.Actor caster = campaign.actor(message.path("actorId").asText());
            if (caster == null || caster.isDisabled() || store.loadSheet(campaign.getId(), caster.getId()) == null)
                throw new IllegalArgumentException("The source actor is disabled or no longer available.");
            // A rule that changes the inviting character cannot be claimed by that character (v1: Share the Burden).
            if (caster.getId().equals(actor.getId()) && java.util.stream.StreamSupport.stream(
                    claims.path("sources").path(source).path("automation").path("rules").spliterator(), false)
                    .anyMatch(rule -> rule.path("id").asText().equals(request.path("rule").asText()) && changesInvitingCharacter(rule)))
                throw new IllegalArgumentException("Choose another willing creature to transfer Stress.");
            // As v1 carries a benefit's steps in the report, the claim is authorized against the claim rules the host stored with
            // the report (not the caster's sheet, whose source may be used up or gone by now).
            JsonNode stored = claims.path("sources").path(source);
            SourceAutomation automation = SourceAutomation.of(stored.path("automation"));
            if (!stored.isObject() || !automation.isV2()) throw new IllegalArgumentException("That benefit is not available.");
            SourceAutomation.Validation rules = automation.validate(stored.path("category").asText("classes"), stored.path("name").asText());
            if (!rules.valid()) throw new IllegalArgumentException("That benefit is not available.");
            claims.withArray("claimedBy").add(actor.getOwnerId());
            return new ClaimContext(message, new AutomationBatch.Claim(caster.getId(), rules.automation(),
                    stored.path("kind").asText(), stored.path("name").asText()));
        } catch (IllegalArgumentException e) {
            throw new AutomationBatch.Rejection(409, e.getMessage(), actor.getId());
        }
    }

    /** Whether any step in the automation names the inviting character as its target (task G3c). */
    private static boolean changesInvitingCharacter(JsonNode node) {
        if ("event.claim.source".equals(node.path("target").path("expr").asText())) return true;
        for (JsonNode child : node) if (changesInvitingCharacter(child)) return true;
        return false;
    }

    private void attachActionBenefits(ObjectNode message, Campaign.Actor source, ObjectNode sheet,
                                      JsonNode action, ArrayNode benefits) throws IOException {
        benefits = benefits.deepCopy();
        // Task G3b2: the claim rules of v2 options travel once per source with the report, which is what a claim of them is
        // authorized against. A source is keyed by the inviting character and its instance key (claimSourceKey), since instance
        // keys are per sheet: two characters' sources never share a key, nor one with the claimant's own sources.
        ObjectNode v2Sources = MAPPER.createObjectNode();
        for (JsonNode benefit : benefits)
            if (benefit instanceof ObjectNode option && option.has("$source")) {
                String key = claimSourceKey(source.getId(), option.path("source").asText());
                option.put("source", key);
                v2Sources.set(key, option.remove("$source"));
            }
        // Task M5: the options are v2 claim rules (claimOptions, empty steps) or the host's own plain options (Forager's choice);
        // no catalog source offers v1 benefit steps any more (v1's activationId and stressCapacity are not needed).
        boolean self = false;
        for (JsonNode benefit : benefits) self |= benefit.path("sourceOnly").asBoolean();
        ObjectNode claims = message.putObject("actionBenefits").put("sessionId", sessionId);
        if (action.has("chatBenefitLimit")) claims.put("maxClaims", action.path("chatBenefitLimit").asInt());
        if (action.path("excludeSourceActor").asBoolean()) claims.put("excludeSourceActor", true);
        if (self || action.path("allowSourceOwner").asBoolean()) claims.put("allowSourceOwner", true);
        claims.set("options", benefits);
        if (!v2Sources.isEmpty()) claims.set("sources", v2Sources);
        claims.putArray("claimedBy");
        ArrayNode eligible = claims.putArray("actorIds");
        for (Campaign.Actor actor : campaign.getActors()) {
            if (actor.isDisabled() || !hasPlayerSheet(actor)) continue;
            boolean sourceActor = actor.getId().equals(source.getId());
            if (sourceActor && (self || action.path("allowSourceOwner").asBoolean()) || !sourceActor && (action.path("allowSourceOwner").asBoolean()
                    || !actor.getOwnerId().equals(source.getOwnerId()))) eligible.add(actor.getId());
        }
    }

    private void claimActionBenefit(JsonNode request, Campaign.Actor actor) throws IOException {
        ObjectNode sheet = storedSheet(actor.getId());
        JsonNode ref = request.path("roll");
        if (!sessionRolls.contains(rollKey(ref.path("id").asLong(-1), ref.path("ts").asLong(-1))))
            throw new IllegalArgumentException("That performance is not from this hosting session.");
        JsonNode history = store.historyEntry(campaign.getId(), ref.path("id").asLong(-1), ref.path("ts").asLong(-1));
        ObjectNode message = history instanceof ObjectNode object
                && List.of("chat", "roll").contains(history.path("type").asText()) ? object : null;
        if (message == null || !message.path("actionBenefits").isObject())
            throw new IllegalArgumentException("That message has no claimable benefit.");
        ObjectNode claims = (ObjectNode) message.path("actionBenefits");
        if (!containsText(claims.withArray("actorIds"), actor.getId())
                || !claims.path("allowSourceOwner").asBoolean() && actor.getOwnerId().equals(message.path("fromId").asText()))
            throw new IllegalArgumentException("Choose an eligible ally who received this performance.");
        if (containsText(claims.withArray("claimedBy"), actor.getOwnerId()))
            throw new IllegalArgumentException("You already claimed a benefit from this performance.");
        if (claims.has("maxClaims") && claims.path("claimedBy").size() >= claims.path("maxClaims").asInt())
            throw new IllegalArgumentException("All conjured steeds from this cast are already claimed.");
        if (claims.path("excludeSourceActor").asBoolean() && actor.getId().equals(message.path("actorId").asText()))
            throw new IllegalArgumentException("The caster already has a conjured steed.");
        JsonNode benefit = null;
        for (JsonNode option : claims.path("options"))
            if (option.path("id").asText().equals(request.path("benefitId").asText())) { benefit = option; break; }
        if (benefit == null) throw new IllegalArgumentException("That benefit is not available.");
        if (benefit.path("sourceOnly").asBoolean() && !actor.getId().equals(message.path("actorId").asText()))
            throw new IllegalArgumentException("Only the original caster can recover this payment.");
        if (benefit.path("exclusiveClaim").asBoolean() && !claims.withArray("claimedBy").isEmpty())
            throw new IllegalArgumentException("Another ally has already accepted this action.");
        // Task G3b2: a v2 claim rule runs on the claimant's sheet and commits as a claim batch.
        if (benefit.has("rule")) throw new IllegalArgumentException("Claim this benefit with its automation v2 button. Reload the page if it is missing.");
        ObjectNode before = sheet.deepCopy();
        List<String> lines = new ArrayList<>();
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), sheet);
        Campaign.Actor caster = campaign.actor(message.path("actorId").asText());
        if (caster == null || caster.isDisabled())
            throw new IllegalArgumentException("The source actor is disabled or no longer available.");
        // Task M5: only the host's own plain options reach here (Forager's choice of consumable: an inventory step, no cost, no
        // effect); v1 catalog benefits (costs, requiresSourceEffect effects, transferStress) are v2 claim rules.
        benefit = benefit.deepCopy();
        applyFeatureSteps(sheet, benefit.path("steps"), benefit.path("label").asText(), caster, "", lines);
        if (sheet.equals(before)) throw new IllegalArgumentException("No benefit available: already at maximum Hope or nothing to clear.");
        if (benefit.path("report").has("text")) lines.add(benefit.path("report").path("text").asText());
        claims.withArray("claimedBy").add(actor.getOwnerId());
        ObjectNode source = MAPPER.createObjectNode().put("name", benefit.path("label").asText());
        String benefitLabel = benefit.path("label").asText();
        applyConfiguredReport(benefit, lines, benefitLabel, benefitLabel, actor);
        ObjectNode report = actionReportMessage(actor, source, configuredTitle(benefit, textVars(actor, source, benefitLabel)), lines, null);
        List<String> deathReports = normalizeDeathChanges(changed);
        if (!deathReports.isEmpty()) report.put("text", report.path("text").asText() + "\n" + String.join("\n", deathReports));
        persistFeatureSheets(changed, message, false, report);
        for (var entry : changed.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        if ("roll".equals(message.path("type").asText())) broadcastRollUpdate(message);
        else broadcastChatUpdate(message);
        deliver(report, null, false);
    }

    /** A public short-rest report of this hosting session (the report a rest die reroll edits), from the stored history. */
    private ObjectNode restReport(long id, long ts) throws IOException {
        if (!sessionRolls.contains(rollKey(id, ts))) throw new IllegalArgumentException("That rest is not from this hosting session.");
        JsonNode entry = store.historyEntry(campaign.getId(), id, ts);
        ObjectNode message = entry instanceof ObjectNode object && "chat".equals(entry.path("type").asText()) ? object : null;
        if (message == null || !ChatReportMarkers.isShortRestReport(message.path("text").asText()) || message.has("toId"))
            throw new IllegalArgumentException("Choose a public short-rest report.");
        return message;
    }

    /** A die of a rest report that was not rerolled yet. */
    private static ObjectNode restDie(ObjectNode message, int index) {
        if (index < 0 || !(message.path("restDice").path(index) instanceof ObjectNode die))
            throw new IllegalArgumentException("Choose a downtime die on that report.");
        if (die.path("used").asBoolean()) throw new IllegalArgumentException("That downtime die was already rerolled.");
        return die;
    }

    /** The resting character of a rest report. */
    private Campaign.Actor restRecipient(ObjectNode message) {
        Campaign.Actor recipient = campaign.actor(message.path("actorId").asText());
        if (recipient == null || recipient.isDisabled()) throw new IllegalArgumentException("The resting character is disabled or no longer exists.");
        return recipient;
    }

    /**
     * Applies a rerolled rest die (v1 {@code restReroll}, and task Z2's {@code rerollRestDie}): the higher of its value and
     * {@code rolled} is kept, the recipient's track the die cleared ({@code recipientSheet}, when it has a resource) clears what the
     * kept value adds within the die's recovery and the recoverable track, the report's line shows both results and who rerolled, and
     * the die is marked used. Returns v1's action report lines.
     */
    static List<String> applyRestDieReroll(ObjectNode message, ObjectNode die, int rolled, Campaign.Actor recipient,
                                                   ObjectNode recipientSheet, String featureName, String rollerName) {
        int previous = die.path("value").asInt();
        int kept = Math.max(previous, rolled);
        int improvement = kept - previous;
        String[] lines = message.path("text").asText().split("\n", -1);
        int line = die.path("line").asInt() + 2;
        if (line >= lines.length) throw new IllegalArgumentException("That downtime die is not visible on the report.");
        // Task TX4: a die with its structured line is restated from it; the text edits below are read only for the dice of reports
        // stored before (legacy, no "text").
        ObjectNode structured = die.get("text") instanceof ObjectNode text ? restDieText(text) : null;
        String prefix = null;
        if (structured != null) {
            String shown = restDieLine(structured);
            if (!lines[line].endsWith(shown)) throw new IllegalArgumentException("That downtime die is not visible on the report.");
            prefix = lines[line].substring(0, lines[line].length() - shown.length());
        }
        ObjectNode values = structured == null ? null : (ObjectNode) structured.get("values");
        int applied = improvement;
        if (die.has("resource")) {
            ObjectNode track = requireTrack(recipientSheet, die.path("resource").asText());
            int recoverable = "hp".equals(die.path("resource").asText())
                    ? DeathMoves.recoverableHp(recipientSheet) : Math.max(0, track.path("on").asInt());
            applied = Math.min(improvement, Math.min(die.path("recovery").asInt(0), recoverable));
            track.put("on", track.path("on").asInt() - applied);
            die.put("recovery", Math.max(0, die.path("recovery").asInt() - applied));
            int beforeClear = die.path("cleared").asInt();
            if (values != null) {
                if (values.has("cleared")) values.put("cleared", String.valueOf(beforeClear + applied));
            } else lines[line] = lines[line].replaceFirst("(clears|cleared) " + beforeClear + "\\b", "$1 " + (beforeClear + applied));
            die.put("cleared", beforeClear + applied);
        } else if (improvement > 0) {
            if (values != null) {
                if (values.has("cleared")) values.put("cleared", String.valueOf(Integer.parseInt(values.path("cleared").asText()) + improvement));
            } else {
                var clears = java.util.regex.Pattern.compile("clears (\\d+)").matcher(lines[line]);
                if (clears.find()) lines[line] = clears.replaceFirst("clears " + (Integer.parseInt(clears.group(1)) + improvement));
            }
        }
        String rerolled = previous + "/" + rolled + ", kept " + kept;
        if (values != null) {
            values.put("roll", rerolled);
            lines[line] = prefix + restDieLine(structured);
            die.set("text", structured);
        } else lines[line] = lines[line].replaceFirst(java.util.regex.Pattern.quote(die.path("expression").asText() + " = " + previous) + "(?![\\d/])",
                java.util.regex.Matcher.quoteReplacement(die.path("expression").asText() + " = " + rerolled));
        lines[line] += " (" + featureName + ": " + rollerName + ")";
        die.put("value", kept).put("used", true);
        message.put("text", String.join("\n", lines));
        List<String> report = new ArrayList<>();
        report.add(TextCatalog.sharedText("rest.reroll.report", Map.of("actor", recipient.getName(), "dice", die.path("expression").asText(),
                "before", previous, "rolled", rolled, "kept", kept)));
        if (die.has("resource")) {
            String resource = TextCatalog.sharedText(switch (die.path("resource").asText()) {
                case "hp" -> "rest.reroll.resource.hp";
                case "armor" -> "rest.reroll.resource.armor";
                default -> "rest.reroll.resource.stress";
            });
            report.add(applied > 0 ? TextCatalog.sharedText("rest.reroll.cleared", Map.of("actor", recipient.getName(), "amount", applied, "resource", resource))
                    : TextCatalog.sharedText("rest.reroll.clearedNone", Map.of("resource", resource)));
        } else if (improvement == 0) {
            report.add(TextCatalog.sharedText("rest.reroll.noImprovement"));
        }
        return report;
    }

    /**
     * Task TX4: a rest die's structured report line ({@code RestDieText} in rest.ts), checked and copied: a template of at most 1000
     * characters and its values {@code roll} (the die's shown result) and optional {@code cleared} (a whole number), or null.
     */
    static ObjectNode restDieText(JsonNode raw) {
        if (!(raw instanceof ObjectNode text) || !text.path("template").isTextual() || text.path("template").asText().length() > 1000
                || !(text.path("values") instanceof ObjectNode values)) return null;
        for (var entry : values.properties())
            if (!Set.of("roll", "cleared").contains(entry.getKey()) || !entry.getValue().isTextual()) return null;
        if (!values.path("roll").isTextual() || values.path("roll").asText().length() > 100
                || values.has("cleared") && !values.path("cleared").asText().matches("\\d{1,4}")) return null;
        ObjectNode copy = MAPPER.createObjectNode().put("template", text.path("template").asText());
        ObjectNode filled = copy.putObject("values").put("roll", values.path("roll").asText());
        if (values.has("cleared")) filled.put("cleared", values.path("cleared").asText());
        return copy;
    }

    /** Task TX4: the report line a rest die's structured line fills to. */
    static String restDieLine(ObjectNode text) {
        Map<String, Object> values = new java.util.LinkedHashMap<>();
        text.path("values").properties().forEach(entry -> values.put(entry.getKey(), entry.getValue().asText()));
        return TextTemplates.format(text.path("template").asText(), values);
    }

    void broadcastChatUpdate(ObjectNode message) {
        ObjectNode update = MAPPER.createObjectNode().put("type", "chatUpdate");
        update.set("message", message);
        broadcast(update.toString());
        toDm(update);
    }

    private JsonNode featureSource(ObjectNode sheet, String key) {
        if (key.startsWith("card:Copycat/")) {
            JsonNode copycat = CopycatCards.activeCard(sheet, "Copycat");
            if (copycat == null || !copycat.path("borrowedCard").isObject())
                throw new IllegalArgumentException("Copycat has no active copied card. Copy it again after resting.");
            JsonNode borrowed = copycat.path("borrowedCard");
            String name = borrowed.path("card").path("name").asText();
            Campaign.Actor original = campaign.actor(borrowed.path("sourceActorId").asText());
            try {
                if (original == null || original.isDisabled() || CopycatCards.activeCard(storedSheet(original.getId()), name) == null)
                    throw new IllegalArgumentException("The copied card's source has vaulted or removed it.");
            } catch (IOException e) { throw new FeatureIoException(e); }
            JsonNode card = borrowed.path("card");
            try {
                JsonNode definition = catalogDomainCard(name);
                if (definition == null) throw new IllegalArgumentException("The copied card is no longer in the domain catalog.");
                ObjectNode canonical = CopycatCards.prepare(definition, sheet);
                // Card data, kept for v1 and v2 copies alike (task N2; a v2 card reads state.banishDifficulty).
                if (card.has("banishDifficulty")) canonical.set("banishDifficulty", card.get("banishDifficulty"));
                ((ObjectNode) borrowed).set("card", canonical);
                card = canonical;
            } catch (IOException e) { throw new FeatureIoException(e); }
            String cardKey = "card:Copycat/" + name;
            if (key.equals(cardKey)) return card;
            for (JsonNode spell : card.path("spells"))
                if (key.equals(cardKey + "/" + spell.path("name").asText())) return spell;
            throw new IllegalArgumentException("That spell is not part of the copied card.");
        }
        int separator = key.indexOf(':');
        if (separator <= 0) throw new IllegalArgumentException("Invalid feature source.");
        String kind = key.substring(0, separator);
        String name = key.substring(separator + 1);
        if ("effect".equals(kind)) {
            JsonNode effect = null;
            for (JsonNode candidate : sheet.path("effects"))
                if (name.equals(candidate.path("id").asText())) effect = candidate;
            if (effect == null) throw new IllegalArgumentException("The effect is no longer active.");
            Campaign.Actor effectSource = campaign.actor(effect.path("sourceActorId").asText());
            if (effectSource != null && effectSource.isDisabled())
                throw new IllegalArgumentException("The effect's source actor is disabled.");
            // Task M3: the effect instance itself (a v2 instance carries its rules in `automation`). The v1 shaping of an effect's
            // options, actions and roll triggers from its applying source (help, DM, card, dice-pool and consumable effects) is gone.
            return effect;
        }
        List<String> fields = switch (kind) {
            case "feat" -> List.of("features", "heritage");
            case "card" -> List.of("loadout", "vault");
            case "weapon" -> List.of("activeWeapons");
            case "armor" -> List.of("activeArmor");
            case "item" -> List.of("inventory");
            default -> List.of();
        };
        for (String field : fields) {
            JsonNode values = sheet.path(field);
            if (values.isArray()) {
                for (JsonNode value : values) {
                    if (name.equals(value.path("name").asText())) return value;
                    if ("card".equals(kind) && name.startsWith(value.path("name").asText() + "/")) {
                        String spellName = name.substring(value.path("name").asText().length() + 1);
                        for (JsonNode spell : value.path("spells"))
                            if (spellName.equals(spell.path("name").asText())) return spell;
                    }
                }
            } else if (values.isObject() && name.equals(values.path("name").asText())) {
                return values;
            }
        }
        if ("feat".equals(kind)) {
            for (JsonNode effect : sheet.path("effects"))
                for (JsonNode feature : effect.path("features"))
                    if (name.equals(feature.path("name").asText())) return feature;
        }
        throw new IllegalArgumentException("Feature not found on the source character.");
    }

    /**
     * The catalog copy of a source's automation (the action-scope copy rule of {@link SourceAutomation#resolve}), or
     * {@code fallback} when there is no compendium folder, the key is a Copycat borrowed card or the catalog does not index
     * the name. Task R2 (P4 carried item 1): a catalog that cannot be read fails the request with a visible error instead of
     * silently using the stored copy, which could be a stale v1 copy of a source the unreadable catalog holds as v2.
     */
    private JsonNode catalogAutomation(String key, String name, JsonNode fallback) {
        if (key.startsWith("card:Copycat/")) return fallback;
        java.nio.file.Path directory = host.compendiumDirectory();
        if (directory == null || name.isBlank()) return fallback;
        try {
            return catalogs().automation(key, name, fallback);
        } catch (IOException e) {
            throw new IllegalArgumentException(catalogError(e));
        }
    }

    /** The request error of a Daggerheart catalog file that cannot be read (task R2). */
    private static String catalogError(IOException error) {
        return "A Daggerheart catalog file on the host cannot be read, so catalog rules are unavailable. " + error.getMessage();
    }

    /** The P4 accessor for an action-scope read of a source identified by its usage key and name (task R2). */
    private SourceAutomation sourceAutomation(String key, String name, JsonNode stored) {
        return SourceAutomation.resolve(catalogAutomation(key, name, null), stored);
    }

    private ObjectNode findSessionRoll(JsonNode ref) throws IOException {
        long id = ref.path("id").asLong(-1);
        long ts = ref.path("ts").asLong(-1);
        if (id < 0 || ts < 0 || !sessionRolls.contains(rollKey(id, ts)))
            throw new IllegalArgumentException("That roll is no longer available for a feature reaction.");
        return findHistoryRoll(ref);
    }

    private ObjectNode findHistoryRoll(JsonNode ref) throws IOException {
        long id = ref.path("id").asLong(-1);
        long ts = ref.path("ts").asLong(-1);
        Campaign c = campaign;
        if (c == null) throw new IllegalArgumentException("No online session is running.");
        JsonNode entry = store.historyEntry(c.getId(), id, ts);
        if (entry instanceof ObjectNode object && "roll".equals(entry.path("type").asText())) return object;
        throw new IllegalArgumentException("That roll is no longer available for a feature reaction.");
    }

    private synchronized void handleRollReward(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
            json(ctx, 413, errorBody("Roll reward request is too large."));
            return;
        }
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject() || !request.path("roll").isObject())
                throw new IllegalArgumentException("Invalid roll reward request.");
            // Recover any interrupted reward transaction before looking up its claim marker.
            Campaign.Actor actor = ownedActor(playerId, request.path("actorId").asText());
            ObjectNode sheet = storedSheet(actor.getId());
            ObjectNode roll = findHistoryRoll(request.path("roll"));
            if (!playerId.equals(roll.path("fromId").asText()) || !actor.getId().equals(roll.path("actorId").asText()))
                throw new IllegalArgumentException("Only the original roller can claim this character's reward.");
            if (!"duality".equals(roll.path("kind").asText()) || !roll.path("rewardClaimed").isBoolean())
                throw new IllegalArgumentException("This roll does not support reward claims.");
            if (List.of(roll.path("source").asText("").split(",")).contains("reaction"))
                throw new IllegalArgumentException("Reaction rolls do not grant Hope or clear Stress.");
            if (roll.path("rewardClaimed").asBoolean())
                throw new IllegalArgumentException("This roll's reward was already claimed.");
            int hope = roll.path("rolls").path(0).asInt(0);
            int fear = roll.path("rolls").path(1).asInt(0);
            JsonNode originalDice = roll.path("originalDualityDice");
            int rolledHope = originalDice.isArray() ? originalDice.path(0).asInt(0) : hope;
            int rolledFear = originalDice.isArray() ? originalDice.path(1).asInt(0) : fear;
            String expression = roll.path("expression").asText();
            int hopeSides = expression.startsWith("1d20+") ? 20 : 12;
            int fearSides = expression.matches("^1d(?:12|20)\\+1d20.*") ? 20 : 12;
            if (rolledHope < 1 || rolledHope > hopeSides || rolledFear < 1 || rolledFear > fearSides)
                throw new IllegalArgumentException("This roll has no valid Hope and Fear dice.");
            boolean critical = hope == fear;
            boolean withHope = "hope".equals(roll.path("outcome").asText(hope > fear ? "hope" : "fear"));
            if (!critical && !withHope)
                throw new IllegalArgumentException("Only Hope or critical results have a reward.");
            // Task M3: v1's alternative rewards (hopeReward: removeFear, favor, slayer) are gone; a v2 source's alternative is an
            // optional after-roll rule with rollReward {instead: true} (task I8), committed by its automation batch.
            if (request.has("reward"))
                throw new IllegalArgumentException("This roll reward is no longer available. Use the roll card's buttons again.");
            // Task F4: v2 roll reward bonuses the client found applicable join this one claim; amounts come from the host's copy
            // (task M3: v1 criticalMelee is no longer read).
            int[] bonus = rollRewardBonuses(sheet, request.path("bonuses"));
            int gained = gainTrack(sheet, "hope", 1 + bonus[0]);
            int cleared = 0;
            if (critical) {
                ObjectNode stress = requireTrack(sheet, "stress");
                cleared = Math.min(1 + bonus[1], Math.max(0, stress.path("on").asInt()));
                stress.put("on", stress.path("on").asInt() - cleared);
            }
            if (gained <= 0 && cleared == 0)
                throw new IllegalArgumentException("Already at maximum Hope with no available reward");
            roll.put("rewardClaimed", true);
            sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
            if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SHEET_BYTES)
                throw new IllegalArgumentException("The character sheet is too large.");
            store.saveSheetsAndRoll(campaign.getId(), Map.of(actor.getId(), sheet), roll);
            sendFeatureState(actor, sheet);
            broadcastRollUpdate(roll);
            actionResponse(ctx, playerId, actor);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid roll reward request."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not save the roll reward. Reload before retrying."));
        }
    }

    /**
     * Task F4: the Hope and Stress of the v2 roll reward bonus rules a claim names ({@code [{source, rule}]}, the roller's own v2
     * sources by instance key). The client decides which apply (their trigger and condition read the roll), as for posted-roll
     * changes; the host reads each rule through the P4 accessor and takes its literal amounts. A named rule that is not a roll
     * reward bonus of a v2 source of the sheet, or a repeated name, rejects the claim.
     */
    int[] rollRewardBonuses(ObjectNode sheet, JsonNode bonuses) {
        int[] total = new int[2];
        if (bonuses.isMissingNode() || bonuses.isNull()) return total;
        if (!bonuses.isArray() || bonuses.size() > 64) throw new IllegalArgumentException("Invalid roll reward bonuses.");
        Set<String> seen = new java.util.HashSet<>();
        for (JsonNode named : bonuses) {
            String key = named.path("source").asText("");
            String id = named.path("rule").asText("");
            if (key.isEmpty() || id.isEmpty() || !seen.add(key + "\u0000" + id)) throw new IllegalArgumentException("Invalid roll reward bonuses.");
            SourceAutomation.V2 source = key.startsWith("effect:") ? null : batchSourceRules(sheet, key, "");
            JsonNode rule = null;
            if (source != null) for (SourceAutomation.Rule candidate : source.rules())
                if (id.equals(candidate.node().path("id").asText())) rule = candidate.node();
            if (rule == null || !SourceAutomation.isRollRewardRule(rule))
                throw new IllegalArgumentException("A roll reward bonus is no longer available. Reload before claiming.");
            for (JsonNode step : rule.path("steps")) {
                total[0] += step.path("hope").asInt(0);
                total[1] += step.path("stress").asInt(0);
            }
        }
        return total;
    }

    private void applyFeatureCost(ObjectNode sheet, JsonNode costs) {
        if (!costs.isObject()) return;
        var fields = costs.fields();
        while (fields.hasNext()) {
            var cost = fields.next();
            int amount = featureAmount(cost.getValue(), sheet);
            if (amount < 0) throw new IllegalArgumentException("Invalid feature cost.");
            String resource = cost.getKey();
            if (isTrack(resource)) {
                ObjectNode track = requireTrack(sheet, resource);
                int on = track.path("on").asInt();
                if ("hope".equals(resource) ? on < amount : on + amount > track.path("slots").asInt())
                    throw new IllegalArgumentException(TextTemplates.notEnoughTrack(resource));
                track.put("on", "hope".equals(resource) ? on - amount : on + amount);
            } else {
                ObjectNode resources = sheet.withObject("/resources");
                if (resources.path(resource).asInt(-1) < amount)
                    throw new IllegalArgumentException("Not enough " + resource);
                resources.put(resource, resources.path(resource).asInt() - amount);
            }
        }
    }

    private void useFeatureLimit(ObjectNode sheet, String key, JsonNode uses) {
        if (!uses.isObject()) return;
        int max = uses.path("max").asInt(0);
        if (max <= 0) return;
        ObjectNode counters = sheet.withObject("/usage");
        ObjectNode counter = counters.with(key);
        int used = counter.path("used").asInt(0);
        if (used >= max) throw new IllegalArgumentException(TextTemplates.noUsesLeft(uses.path("per").asText("session")));
        counter.put("used", used + 1);
        counter.put("per", uses.path("per").asText("session"));
    }

    private void applyFeatureSteps(ObjectNode sheet, JsonNode steps, String label, Campaign.Actor sourceActor,
                                   String sourceKey, List<String> report) {
        for (JsonNode step : steps) {
            String operation = step.path("op").asText("");
            String resource = step.path("resource").asText("");
            if ("inventory".equals(operation)) {
                try { addForagedItem(sheet, sourceActor.getId(), step.path("itemId").asText(), report); }
                catch (IOException e) { throw new FeatureIoException(e); }
                continue;
            }
            if (("gain".equals(operation) || "mark".equals(operation) || "clear".equals(operation)) && isTrack(resource)) {
                ObjectNode track = requireTrack(sheet, resource);
                int before = track.path("on").asInt();
                int amount = Math.max(step.path("minimumAmount").asInt(), featureAmount(step.path("amount"), sheet));
                if ("all".equals(step.path("amount").asText())) amount = before;
                if ("clear".equals(operation)) track.put("on", Math.max("hp".equals(resource) ? DeathMoves.hpHealingFloor(sheet) : 0,
                        before - Math.max(0, amount)));
                else track.put("on", Math.min(track.path("slots").asInt(), before + Math.max(0, amount)));
                int changed = Math.abs(before - track.path("on").asInt());
                if ("clear".equals(operation) && "armor".equals(resource)) armorOverflowHope(sheet, amount, changed, "", report);
                if ("clear".equals(operation) && "hp".equals(resource)) {
                    report.add(hpRecoveryReport(changed, step.path("amount"), amount));
                }
                else if (changed > 0) report.add(("clear".equals(operation) ? "Cleared " : "gain".equals(operation) ? "Gained " : "Marked ")
                        + changed + " " + ("hp".equals(resource) ? "HP" : "stress".equals(resource) ? "Stress" : resource) + ".");
                else if ("gain".equals(operation) && amount > 0)
                    report.add("Gained no " + resource + " (already at maximum).");
            } else if (List.of("gain", "clear", "mark").contains(operation) && !resource.isBlank()) {
                JsonNode definition = findResourceDefinition(sheet, resource);
                if (definition == null) throw new IllegalArgumentException("Resource unavailable: " + resource);
                ObjectNode resources = sheet.withObject("/resources");
                int before = resources.path(resource).asInt(0);
                int max = definition.has("max") ? featureAmount(definition.get("max"), sheet) : Integer.MAX_VALUE;
                int amount = "all".equals(step.path("amount").asText()) ? before
                        : Math.max(step.path("minimumAmount").asInt(), featureAmount(step.path("amount"), sheet));
                if (amount < 0) throw new IllegalArgumentException("Invalid resource amount.");
                int after = "gain".equals(operation) ? (int) Math.min(max, (long) before + amount) : Math.max(0, before - amount);
                resources.put(resource, after);
                report.add(("gain".equals(operation) ? "Gained " : "Spent ") + Math.abs(after - before) + " " + definition.path("label").asText(resource) + ".");
            } else if ("effect".equals(operation) && step.path("effect").isObject()) {
                ObjectNode effect = (ObjectNode) step.path("effect").deepCopy();
                String name = effect.path("name").asText();
                if (name.isBlank()) continue;
                removeEffects(sheet, name, effect.path("unique").asBoolean() ? null : sourceActor.getId(),
                        effect.path("unique").asBoolean() ? null : sourceKey);
                if (effect.path("die").isObject()) {
                    ObjectNode caster;
                    try { caster = storedSheet(sourceActor.getId()); }
                    catch (IOException e) { throw new FeatureIoException(e); }
                    String dice = effect.path("die").path("dice").asText();
                    int level = caster.path("level").asInt(1);
                    int best = 0;
                    var levels = effect.path("die").path("diceByLevel").fields();
                    while (levels.hasNext()) {
                        var entry = levels.next();
                        int threshold = Integer.parseInt(entry.getKey());
                        if (threshold <= level && threshold > best) { best = threshold; dice = entry.getValue().asText(); }
                    }
                    var upgrades = effect.path("die").path("diceByFeature").fields();
                    while (upgrades.hasNext()) {
                        var upgrade = upgrades.next();
                        for (JsonNode feature : caster.path("features"))
                            if (upgrade.getKey().equals(feature.path("name").asText())) dice = upgrade.getValue().asText();
                    }
                    resolveEffectDie(effect, dice);
                }
                effect.put("id", "f" + java.util.UUID.randomUUID());
                effect.put("source", label);
                effect.put("sourceActorId", sourceActor.getId());
                effect.put("sourceKey", sourceKey);
                sheet.withArray("effects").add(effect);
                report.add("Gained " + name + "." + (effect.path("text").asText().isBlank() ? "" : " " + effect.path("text").asText()));
            }

        }
    }

    private void resolveEffectDie(JsonNode node, String dice) {
        if (node instanceof ObjectNode object) {
            List<String> replacements = new ArrayList<>();
            object.fields().forEachRemaining(entry -> {
                if (entry.getValue().isTextual() && "@die".equals(entry.getValue().asText())) replacements.add(entry.getKey());
                else resolveEffectDie(entry.getValue(), dice);
            });
            replacements.forEach(key -> object.put(key, dice));
        } else if (node.isArray()) node.forEach(child -> resolveEffectDie(child, dice));
    }

    private static boolean isTrack(String resource) {
        return List.of("hope", "stress", "hp", "armor").contains(resource);
    }

    private static JsonNode findResourceDefinition(JsonNode node, String id) {
        if (node.isObject()) {
            for (JsonNode resource : node.path("resources"))
                if (id.equals(resource.path("id").asText())) return resource;
        }
        if (node.isContainerNode()) {
            for (JsonNode child : node) {
                JsonNode found = findResourceDefinition(child, id);
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * The Overflowing Hope of a damage reward's Armor clear (pooled with the damage's other Hope gains): task Z4: the Hope gains of a
     * v2 armor's armor.cleared rules (read on {@code before}); their other literal track changes apply to {@code next}. Task M3: a
     * v1 armor's {@code overflowHope} is no longer read.
     */
    private int overflowGain(JsonNode before, ObjectNode next, int requested, int cleared) {
        if (!SourceAutomation.of(before.path("activeArmor").path("automation")).isV2()) return 0;
        int gain = 0;
        for (JsonNode step : ArmorFeatureRules.armorClearedSteps(before, requested, cleared, campaign.getFear(),
                CharacterSheetRules.disabledActors(campaign))) {
            if ("hope".equals(step.path("resource").path("track").asText()) && "gain".equals(step.path("operation").asText()))
                gain += step.path("amount").asInt();
            else ArmorFeatureRules.applyLiteralTrackChange(next, step, "");
        }
        return gain;
    }

    /**
     * Overflowing (task Z4): a v2 armor's armor.cleared rules (the converted overflowHope) apply their literal track changes on an
     * Armor clear. Task M3: a v1 armor's {@code overflowHope} is no longer read.
     */
    private void armorOverflowHope(ObjectNode sheet, int requested, int cleared, String prefix, List<String> report) {
        if (!SourceAutomation.of(sheet.path("activeArmor").path("automation")).isV2()) return;
        String label = ArmorFeatureRules.reportLabel(sheet);
        for (JsonNode step : ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, campaign.getFear(),
                CharacterSheetRules.disabledActors(campaign)))
            report.add(prefix + ArmorFeatureRules.applyLiteralTrackChange(sheet, step, label));
    }

    private static ObjectNode requireTrack(ObjectNode sheet, String resource) {
        String field = "armor".equals(resource) ? "armorTrack" : resource;
        JsonNode value = sheet.path(field);
        if (!(value instanceof ObjectNode track)) throw new IllegalArgumentException("Resource unavailable: " + resource);
        return track;
    }

    static String hpRecoveryReport(int changed, JsonNode amountSpec, int amount) {
        String expression = amountSpec.asText().strip();
        boolean fixed = amountSpec.isNumber() || expression.matches("[+-]?\\d+");
        return "Cleared " + changed + " HP" + (fixed ? "" : " (" + expression + " = " + amount + ")") + ".";
    }

    private int featureAmount(JsonNode amount, ObjectNode sheet) {
        if (amount.isIntegralNumber() && amount.canConvertToInt()) return amount.asInt();
        if (amount.isTextual()) {
            String text = amount.asText().strip();
            if ("all".equals(text)) return 0;
            if (text.matches("\\d*d\\d+(?:[+-]\\d+)?"))
                return DiceRoller.roll(text, config.maxDice(), diceRandom).total();
            if ("@level".equals(text)) return Math.max(1, sheet.path("level").asInt(1));
            if ("@fear".equals(text)) return campaign.getFear();
            if ("@proficiency".equals(text)) return Math.max(0, sheet.path("proficiency").path("on").asInt());
            if ("@total_proficiency".equals(text)) return CharacterSheetRules.proficiencyTotal(sheet, campaign);
            if (text.startsWith("@total_")) {
                String name = text.substring("@total_".length());
                name = name.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + name.substring(1);
                return CharacterSheetRules.traitTotal(sheet, name, campaign);
            }
            if ("@spellcast".equals(text)) {
                return CharacterSheetRules.spellcastTotal(sheet, campaign);
            }
            if ("@tier".equals(text)) {
                int level = Math.max(1, sheet.path("level").asInt(1));
                return level == 1 ? 1 : level <= 4 ? 2 : level <= 7 ? 3 : 4;
            }
            try { return Integer.parseInt(text); }
            catch (NumberFormatException ignored) { }
        }
        throw new IllegalArgumentException("This feature uses a value the host cannot apply.");
    }

    private int mitigationAmount(JsonNode amount, ObjectNode sheet, int hp) {
        return amount.isMissingNode() ? 0 : "@hp".equals(amount.asText()) ? hp : featureAmount(amount, sheet);
    }

    private int gainTrack(ObjectNode sheet, String resource, int amount) {
        ObjectNode track = requireTrack(sheet, resource);
        int before = track.path("on").asInt();
        track.put("on", Math.min(track.path("slots").asInt(), before + amount));
        return track.path("on").asInt() - before;
    }

    private boolean removeEffects(ObjectNode sheet, String name, String sourceActorId, String sourceKey) {
        JsonNode effects = sheet.path("effects");
        if (!effects.isArray()) return false;
        ArrayNode kept = MAPPER.createArrayNode();
        boolean removed = false;
        for (JsonNode effect : effects) {
            boolean match = !effect.path("dmManaged").asBoolean()
                    && (name == null || name.equals(effect.path("name").asText()))
                    && (sourceActorId == null || sourceActorId.equals(effect.path("sourceActorId").asText()))
                    && (sourceKey == null || sourceKey.equals(effect.path("sourceKey").asText()));
            if (match) removed = true;
            else kept.add(effect);
        }
        if (removed) sheet.set("effects", kept);
        return removed;
    }

    private ObjectNode normalizationOriginal(Map<String, ObjectNode> originals, String actorId) throws IOException {
        ObjectNode sheet = originals.get(actorId);
        if (sheet == null) {
            sheet = storedSheet(actorId);
            originals.put(actorId, sheet);
        }
        return sheet;
    }

    /** Removes every Life Ward the caster gave; returns the removed ward effects (task TX3c: their texts word the report). */
    private List<JsonNode> removeLifeWards(Map<String, ObjectNode> changes, String casterId,
                                           Map<String, ObjectNode> originals) throws IOException {
        List<JsonNode> anyRemoved = new ArrayList<>();
        for (Campaign.Actor actor : campaign.getActors()) {
            if (actor.isDisabled()) continue;
            ObjectNode sheet = changes.get(actor.getId());
            boolean loaded = sheet != null;
            if (!loaded) sheet = normalizationOriginal(originals, actor.getId()).deepCopy();
            if (!(sheet.path("effects") instanceof ArrayNode effects)) continue;
            boolean removed = false;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                // Task RD4: a v1 ward or a v2 effect that declares deathMove lifeWard.
                if (DeathMoves.isLifeWard(effect) && casterId.equals(effect.path("sourceActorId").asText())) {
                    effects.remove(i);
                    removed = true;
                    anyRemoved.add(effect);
                }
            }
            if (removed || loaded) changes.put(actor.getId(), sheet);
        }
        return anyRemoved;
    }

    /**
     * Task TX3c: a Life Ward line ({@code consumed}, {@code consumedNone}, {@code restEnded}), worded by the ward effect's declaration,
     * or, for a ward given before its texts were data, by the declaration in its source card's catalog copy (found by the effect's
     * {@code source}, as the death moves find their catalog copies). Null, logged, when neither words it.
     */
    private String lifeWardText(JsonNode effect, String field, Map<String, ?> vars) {
        JsonNode declaration = DeathMoves.lifeWardDeclaration(effect.path("automation"));
        if (declaration == null || !declaration.path("texts").path(field).isTextual()) {
            try {
                HostCatalog.Snapshot catalogs = host.compendiumDirectory() == null ? null : catalogs();
                declaration = catalogs == null || !effect.path("source").isTextual() ? null
                        : DeathMoves.lifeWardTexts(catalogs.automation(effect.path("source").asText()));
            } catch (IOException | RuntimeException e) {
                // A catalog that cannot be read never fails the save; the line is left out (no wording from code).
                LOG.warning("Death moves: the Life Ward " + effect.path("id").asText() + " could not be worded from its catalog: " + e.getMessage());
                declaration = null;
            }
        }
        if (declaration == null || !declaration.path("texts").path(field).isTextual()) {
            LOG.warning("Death moves: the Life Ward " + effect.path("id").asText() + " has no texts." + field + ".");
            return null;
        }
        return DeathMoves.deathMoveText(declaration, field, vars);
    }

    /**
     * Task TX3c: the line that reports a Spectral Form ending, worded by the character's Spectral Form declaration; null (logged)
     * when it cannot be read: no such source any more, or a catalog that cannot be read, which never fails the save.
     */
    String spectralEndedLine(ObjectNode previous, String name) {
        return spectralEndedLine(() -> deathSources(previous), name);
    }

    /** The death-move sources of a sheet, read from the catalogs (which may fail to read). */
    interface DeathSourceReader { List<DeathMoves.Source> read() throws IOException; }

    /** {@link #spectralEndedLine(ObjectNode, String)} with the sources read by {@code sources}: never throws. */
    static String spectralEndedLine(DeathSourceReader sources, String name) {
        try {
            DeathMoves.Source form = sources.read().stream().filter(s -> "spectral".equals(s.kind())).findFirst().orElse(null);
            if (form != null) return form.text("ended", Map.of("actor", name));
            LOG.warning("Death moves: " + name + "'s Spectral Form ended without a Spectral Form source to word it.");
        } catch (IOException | RuntimeException e) {
            LOG.warning("Death moves: " + name + "'s Spectral Form ended, but its texts could not be read: " + e.getMessage());
        }
        return null;
    }

    private static boolean hasSpectral(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.has("spectralHp")) return true;
        return false;
    }

    private List<String> normalizeDeathChanges(Map<String, ObjectNode> changes) throws IOException {
        if (sheetOperation.get() == null) {
            sheetOperation.set(new SheetOperation());
            try {
                return normalizeDeathChanges(changes);
            } finally {
                sheetOperation.remove();
            }
        }
        Map<String, ObjectNode> originals = new java.util.LinkedHashMap<>();
        sheetOperation.get().normalizations++;
        List<String> reports = new ArrayList<>();
        for (String id : List.copyOf(changes.keySet())) {
            ObjectNode sheet = changes.get(id);
            ObjectNode previous = normalizationOriginal(originals, id);
            if (sheet.path("longRestRevision").asLong() > previous.path("longRestRevision").asLong()) {
                List<JsonNode> removed = removeLifeWards(changes, id, originals);
                // Task TX3c: worded by the ward's declaration.
                String line = removed.isEmpty() ? null : lifeWardText(removed.getFirst(), "restEnded", Map.of("actor", campaign.actor(id).getName()));
                if (line != null) reports.add(line);
            }
        }
        for (var entry : changes.entrySet()) {
            ObjectNode sheet = entry.getValue();
            ObjectNode previous = normalizationOriginal(originals, entry.getKey());
            String name = campaign.actor(entry.getKey()).getName();
            boolean spectral = hasSpectral(previous);
            int slots = sheet.path("hp").path("slots").asInt();
            int on = sheet.path("hp").path("on").asInt();
            if (spectral && slots > 0 && on >= slots) {
                sheet.put("spectralBlocked", true);
                if (sheet.path("effects") instanceof ArrayNode effects) {
                    for (int i = effects.size() - 1; i >= 0; i--) if (effects.get(i).has("spectralHp")) effects.remove(i);
                }
            }
            if (slots > 0 && on >= slots && sheet.path("effects") instanceof ArrayNode effects) {
                for (int i = 0; i < effects.size(); i++) {
                    JsonNode effect = effects.get(i);
                    if (!DeathMoves.isLifeWard(effect)) continue;
                    Campaign.Actor caster = campaign.actor(effect.path("sourceActorId").asText());
                    effects.remove(i);
                    int cleared = DeathMoves.clearHp(sheet, 1);
                    // Task TX3c: worded by the ward's declaration.
                    String line = lifeWardText(effect, cleared > 0 ? "consumed" : "consumedNone", Map.of("actor", name,
                            "caster", caster != null ? caster.getName() : effect.path("source").isTextual() ? effect.path("source").asText()
                                    : TextCatalog.sharedText("death.lifeWard.unknownCaster"), "amount", cleared));
                    if (line != null) reports.add(line);
                    break;
                }
            }
            DeathMoves.sync(sheet);
            if (spectral && !hasSpectral(sheet)) {
                // Task TX3c: worded by the character's Spectral Form declaration (none: a form whose source is gone ends silently).
                String ended = spectralEndedLine(previous, name);
                if (ended != null) reports.add(ended);
            }
        }
        Map<String, ObjectNode> party = new java.util.LinkedHashMap<>();
        for (Campaign.Actor actor : campaign.getActors()) {
            if (actor.isDisabled() || !hasPlayerSheet(actor)) continue;
            party.put(actor.getId(), changes.containsKey(actor.getId()) ? changes.get(actor.getId())
                    : normalizationOriginal(originals, actor.getId()).deepCopy());
        }
        Map<String, ObjectNode> before = new java.util.LinkedHashMap<>();
        party.forEach((id, sheet) -> before.put(id, sheet.deepCopy()));
        Map<String, ObjectNode> previousParty = new java.util.LinkedHashMap<>();
        for (String id : party.keySet()) previousParty.put(id, normalizationOriginal(originals, id));
        // Task Z1: a holder's spends of another character's pool (its mirror fell) reach that pool, and every mirror is refreshed
        // before the lifecycle reads them (an effect that lasts while its applier's tokens remain).
        LinkedGrants.settleSourcePools(party, previousParty, sourcePoolLocator());
        LinkedGrants.mirrorSourcePools(party, sourcePoolLocator());
        // Task G3a: the v2 effect lifecycle's hp.marked event and while conditions of each party sheet (problems are logged).
        List<String> effectReports = new ArrayList<>();
        for (var entry : party.entrySet())
            HostEffectLifecycle.afterChange(entry.getValue(), previousParty.get(entry.getKey()), entry.getKey(), campaign, effectReports);
        // Task G3h: consequence lines of ended effects (Wild Surge's "exceeded 6") are posted with the change, as v1 posted them.
        reports.addAll(effectReports);
        if (effectReportLines.size() > 1000) effectReportLines.clear();
        effectReportLines.addAll(effectReports);
        // Task K2: v2 linked grants (Effect.linked), after the lifecycle settled which grants are still held.
        LinkedGrants.synchronize(party, previousParty);
        // Task Z1: mirrors of the copies and items the grants just gave, and of pools the lifecycle changed.
        LinkedGrants.mirrorSourcePools(party, sourcePoolLocator());
        // Task K9: v2 effects that last while their applier holds a cast's effect (Effect.requiresSourceEffect). Task M5: nothing
        // writes v1's requiresSourceEffect instances any more, so v1's pass is gone.
        Set<String> disabledAppliers = new java.util.HashSet<>();
        for (Campaign.Actor actor : campaign.getActors()) if (actor.isDisabled()) disabledAppliers.add(actor.getId());
        LinkedGrants.reconcileSourceEffects(party, disabledAppliers);
        party.values().forEach(DruidEffects::normalize);
        // Task TX3c: party grants (the Elemental Aura: Earth bonus) are the held effects' partyGrant data.
        PartyGrants.synchronize(party);
        Map<String, ObjectNode> warriors = new java.util.LinkedHashMap<>(party);
        for (Campaign.Actor actor : campaign.getActors())
            if (!actor.isDisabled() && !warriors.containsKey(actor.getId()) && store.loadSheet(campaign.getId(), actor.getId()) != null)
                warriors.put(actor.getId(), changes.containsKey(actor.getId()) ? changes.get(actor.getId())
                        : normalizationOriginal(originals, actor.getId()).deepCopy());
        warriors.forEach((id, sheet) -> before.putIfAbsent(id, sheet.deepCopy()));
        Map<String, ObjectNode> previousCopycatParty = new java.util.LinkedHashMap<>();
        Map<String, ObjectNode> copycatParty = new java.util.LinkedHashMap<>(warriors);
        for (Campaign.Actor actor : campaign.getActors()) {
            if (actor.isDisabled() && store.loadSheet(campaign.getId(), actor.getId()) != null)
                copycatParty.put(actor.getId(), normalizationOriginal(originals, actor.getId()).deepCopy());
        }
        for (String id : copycatParty.keySet()) previousCopycatParty.put(id, normalizationOriginal(originals, id));
        CopycatCards.synchronize(copycatParty, previousCopycatParty);
        Map<String, ObjectNode> disabledSources = new java.util.LinkedHashMap<>(copycatParty);
        disabledSources.keySet().removeAll(warriors.keySet());
        InvisibilityEffects.synchronize(warriors, sourcePoolLocator());
        // Task Z1: the pass above zeroes a vaulted Invisibility card's pool (ending its effects); the holders' mirrors follow at once.
        LinkedGrants.mirrorSourcePools(party, sourcePoolLocator());
        for (var entry : warriors.entrySet()) restoreDisabledSourceEffects(entry.getValue(), before.get(entry.getKey()));
        warriors.forEach((id, sheet) -> {
            if (!sheet.equals(before.get(id))) changes.put(id, sheet);
        });
        party.forEach((id, sheet) -> {
            if (!sheet.equals(before.get(id))) changes.put(id, sheet);
        });
        return reports;
    }

    /**
     * Task Z1: where an applying character's pool is kept for the source that applied an effect, read from that character's sheet as
     * it is now (each sheet folded once per call).
     */
    private LinkedGrants.SourcePools sourcePoolLocator() {
        Map<ObjectNode, dmmt.online.automation.PassiveStatFold> folds = new java.util.IdentityHashMap<>();
        Set<String> disabled = CharacterSheetRules.disabledActors(campaign);
        return (sheet, sourceKey, pool) -> folds.computeIfAbsent(sheet,
                key -> CharacterSheetRules.lifecycleFold(key, campaign.getFear(), disabled)).sourcePool(sourceKey, pool);
    }

    private void restoreDisabledSourceEffects(ObjectNode sheet, ObjectNode before) {
        if (before == null) return;
        for (JsonNode old : before.path("effects")) {
            if (old.path("partyDowntimeGrant").asBoolean()) continue;
            Campaign.Actor source = campaign.actor(old.path("sourceActorId").asText());
            if (source == null || !source.isDisabled()) continue;
            ArrayNode effects = sheet.withArray("effects");
            boolean present = false;
            for (JsonNode effect : effects)
                if (effect.path("id").equals(old.path("id")) && effect.path("sourceActorId").equals(old.path("sourceActorId"))) present = true;
            if (!present) effects.add(old.deepCopy());
        }
        // Task Z1: a disabled character's linked item stays where it is.
        for (JsonNode old : before.path("inventory")) {
            Campaign.Actor source = campaign.actor(old.path(LinkedGrants.ITEM).path("sourceActorId").asText());
            if (source == null || !source.isDisabled()) continue;
            ArrayNode inventory = sheet.withArray("inventory");
            boolean present = false;
            for (JsonNode item : inventory) if (item.path(LinkedGrants.ITEM).equals(old.path(LinkedGrants.ITEM))) present = true;
            if (!present) inventory.add(old.deepCopy());
        }
        before.path("resources").fields().forEachRemaining(entry -> {
            // Task Z1: so does the mirror of a disabled character's pool.
            if (dmmt.online.automation.PassiveStatFold.isSourcePoolKey(entry.getKey())) {
                String[] parts = entry.getKey().split(":", 3);
                Campaign.Actor source = parts.length > 2 ? campaign.actor(parts[1]) : null;
                if (source != null && source.isDisabled()) sheet.withObject("/resources").set(entry.getKey(), entry.getValue().deepCopy());
                return;
            }
            if (!entry.getKey().startsWith("talisman-tokens:")) return;
            String[] parts = entry.getKey().split(":", 3);
            Campaign.Actor source = parts.length > 1 ? campaign.actor(parts[1]) : null;
            if (source != null && source.isDisabled()) sheet.withObject("/resources").set(entry.getKey(), entry.getValue().deepCopy());
        });
    }

    private void commitFeatureSheets(Map<String, ObjectNode> changedSheets) throws IOException {
        commitFeatureSheets(changedSheets, null);
    }

    private void commitFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode roll) throws IOException {
        commitFeatureSheets(changedSheets, roll, false);
    }

    private void commitFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage) throws IOException {
        Map<String, ObjectNode> changes = new java.util.LinkedHashMap<>(changedSheets);
        List<String> reports = normalizeDeathChanges(changes);
        ObjectNode report = reports.isEmpty() ? null : deathStateMessage("dm", "DM", "Party", reports);
        persistFeatureSheets(changes, message, newMessage, report);
        for (var entry : changes.entrySet())
            if (!changedSheets.containsKey(entry.getKey())) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        if (report != null) deliver(report, null, false);
    }

    private ObjectNode deathStateMessage(String fromId, String fromName, String actorName, List<String> reports) {
        // Task G3h: a message of effect consequence lines only (no death move) is titled for them.
        boolean effectsOnly = !reports.isEmpty() && effectReportLines.containsAll(reports);
        // Task TX3c: the death-state report's title is shared text (one title for every Life Ward and Spectral Form line).
        String title = effectsOnly ? TextCatalog.sharedText("report.effectEndedTitle")
                : TextCatalog.sharedText("death.reportTitle", Map.of("label", TextCatalog.sharedText("death.stateLabel")));
        ObjectNode message = chatMessage(fromId, fromName, null, ChatReportMarkers.actionReport(title, actorName, reports));
        if (!effectsOnly) message.put(ChatReportMarkers.DEATH_MOVE_REPORT, true);
        return message;
    }

    /** Task G3h: the effect consequence lines normalizeDeathChanges added to its reports (bounded by clearing when large). */
    private final java.util.Set<String> effectReportLines = new java.util.HashSet<>();

    private void persistFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage) throws IOException {
        persistFeatureSheets(changedSheets, message, newMessage, null);
    }

    private void persistFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage,
                                      ObjectNode report) throws IOException {
        persistFeatureSheets(changedSheets, message, newMessage, report, null, null);
    }

    private void persistFeatureSheets(Map<String, ObjectNode> changedSheets, ObjectNode message, boolean newMessage,
                                      ObjectNode report, Campaign.Actor renamedActor, String name) throws IOException {
        List<String> stockChanges = new ArrayList<>();
        for (var entry : changedSheets.entrySet())
            if (entry.getValue().path("inventoryRevision").asLong() != storedSheet(entry.getKey()).path("inventoryRevision").asLong())
                stockChanges.add(entry.getKey());
        for (ObjectNode sheet : changedSheets.values()) {
            reconcileCapacity(sheet);
            DeathMoves.sync(sheet);
            sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
            if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SHEET_BYTES)
                throw new IllegalArgumentException("The character sheet is too large.");
        }
        List<ObjectNode> newMessages = new ArrayList<>();
        if (newMessage && message != null) newMessages.add(message);
        if (report != null) newMessages.add(report);
        if (renamedActor == null)
            store.saveSheetsAndResults(campaign.getId(), changedSheets, newMessage ? null : message, newMessages);
        else
            store.saveSheetsAndRename(campaign, renamedActor, name, changedSheets, newMessage ? null : message, newMessages);
        stockChanges.forEach(this::stockChanged);
    }

    private void sendFeatureState(Campaign.Actor actor, ObjectNode sheet) {
        sheetChanged(actor.getId(), sheet);
        List<Client> recipients = partialSheetClients(actor);
        if (recipients.isEmpty()) return;
        ObjectNode message = MAPPER.createObjectNode().put("type", "sheetFeature").put("actorId", actor.getId())
                .put("featureRevision", sheet.path("featureRevision").asLong(0));
        for (String field : List.of("hp", "stress", "hope", "scars", "armorTrack", "effects", "usage", "resources", "automationState",
                "permanentHp", "spectralBlocked", "deathNarrative", "longRestRevision", "vitalityBenefits", "vitalityEffectRemoved", "resurrectionVaulted",
                "inventoryRevision", "compendiumRevision", "inventory", "loadout", "vault")) {
            if (sheet.has(field)) message.set(field, sheet.get(field));
        }
        message.set("pendingDeathRoll", sheet.has("pendingDeathRoll") ? sheet.get("pendingDeathRoll") : MAPPER.nullNode());
        String json = message.toString();
        for (Client client : recipients) sendTo(client.ctx, json);
    }

    private List<Client> partialSheetClients(Campaign.Actor actor) {
        return clients.values().stream().filter(client -> !client.fullSheets && actor.getOwnerId() != null
                && actor.getOwnerId().equals(client.playerId)
                && (client.dmActorId == null || client.dmActorId.equals(actor.getId()))).toList();
    }

    private static Map<String, Object> textVars(Campaign.Actor actor, JsonNode source, String label) {
        Map<String, Object> vars = new java.util.HashMap<>();
        vars.put("actor", actor.getName());
        vars.put("source", source.path("name").asText(""));
        vars.put("label", label);
        return vars;
    }

    /** Replaces the generated report lines with the optional texts.report lines; "{effects}" keeps the generated ones. */
    private static void applyConfiguredReport(JsonNode definition, List<String> reportLines, String label, String reportSource, Campaign.Actor actor) {
        Map<String, Object> vars = new java.util.HashMap<>();
        vars.put("actor", actor.getName());
        vars.put("source", reportSource);
        vars.put("label", label);
        List<String> applied = configuredLines(definition, reportLines, vars);
        if (applied == reportLines) return;
        reportLines.clear();
        reportLines.addAll(applied);
    }

    /** Lines from definition.texts.report applied to the generated ones; the same list when nothing is configured. */
    static List<String> configuredLines(JsonNode definition, List<String> generated, Map<String, Object> vars) {
        JsonNode configured = definition == null ? null : definition.path("texts").path("report");
        if (configured == null || !configured.isArray() || configured.isEmpty()) return generated;
        List<String> templates = new ArrayList<>();
        configured.forEach(line -> templates.add(line.asText("")));
        return TextTemplates.applyReport(templates, new ArrayList<>(generated), vars, false);
    }

    /** definition.texts.reportTitle formatted (task TX2b: required, never defaulted). */
    static String configuredTitle(JsonNode definition, Map<String, Object> vars) {
        String template = definition == null ? "" : definition.path("texts").path("reportTitle").asText("");
        String title = template.isBlank() ? "" : TextTemplates.format(template, vars).strip();
        if (title.isEmpty()) throw new IllegalArgumentException("This benefit has no report title.");
        return title;
    }

    private ObjectNode actionReportMessage(Campaign.Actor actor, JsonNode source, String title, List<String> lines, ObjectNode roll) {
        String text = ChatReportMarkers.actionReport(title, actor.getName(), lines);
        String toId = roll == null ? null : roll.path("toId").asText(null);
        ObjectNode message = chatMessage(actor.getOwnerId(), campaign.player(actor.getOwnerId()).getName(), toId, clip(text));
        message.set("rollSource", featureSourceDescription(source));
        return message;
    }

    private ObjectNode featureSourceDescription(JsonNode source) {
        ObjectNode description = MAPPER.createObjectNode();
        for (String field : new String[]{"name", "text", "source"}) {
            String value = source.path(field).asText("source".equals(field) ? "Feature" : "");
            int limit = "text".equals(field) ? 16_000 : 240;
            description.put(field, value.substring(0, Math.min(value.length(), limit)));
        }
        return description;
    }

    /**
     * Task I5: the roll card of a host-posted chat roll of an automation batch, as v1's host posted a special card's feature roll
     * ({@code featureRollMessage}, tagged {@code damage} for a damage roll, the consequence under the source's name).
     */
    private ObjectNode hostRollMessage(Campaign.Actor actor, ObjectNode sheet, AutomationBatch.HostRoll roll, ObjectNode fallbackSource, int fear) {
        ObjectNode row = AutomationBatch.findRow(sheet, roll.source().split("/", 2)[0]);
        JsonNode source = row != null ? row : fallbackSource;
        DiceRoller.Result result = DiceRoller.roll(roll.count() + "d" + roll.sides() + (roll.bonus() > 0 ? "+" + roll.bonus() : ""),
                config.maxDice(), diceRandom);
        ObjectNode message = featureRollMessage(actor, source, roll.label(), result);
        List<String> tags = new ArrayList<>();
        if (roll.damage() != null) tags.add("magic".equals(roll.damage()) ? "damage,magicdamage" : "damage");
        if (!tags.isEmpty()) message.put("source", String.join(",", tags));
        if (roll.consequence() != null)
            message.putObject("featureRoll").put("name", source.path("name").asText()).put("result", result.total())
                    .put("consequence", TextTemplates.format(roll.consequence(), Map.of("result", result.total(), "fear", fear)));
        return message;
    }

    private ObjectNode featureRollMessage(Campaign.Actor actor, JsonNode source, String label, DiceRoller.Result result) {
        String sourceName = source.path("name").asText();
        ObjectNode out = MAPPER.createObjectNode().put("id", nextChatId()).put("type", "roll")
                .put("ts", System.currentTimeMillis()).put("fromId", actor.getOwnerId())
                .put("from", chatName(actor.getOwnerId(), campaign.player(actor.getOwnerId()).getName())).put("expression", result.expression())
                .put("total", result.total()).put("label", label).put("kind", "dice").put("actorId", actor.getId());
        putChatArtwork(out, actor.getOwnerId());
        ArrayNode rolls = out.putArray("rolls");
        result.rolls().forEach(rolls::add);
        out.set("rollSource", featureSourceDescription(source));
        ArrayNode breakdown = out.putArray("breakdown");
        ObjectNode detail = breakdown.addObject().put("label", sourceName).put("expression", result.expression()).put("total", result.total());
        detail.set("rollSource", featureSourceDescription(source));
        detail.set("rolls", rolls.deepCopy());
        return out;
    }

    private long nextChatId() {
        synchronized (this) { return ++chatId; }
    }

    void broadcastRollUpdate(ObjectNode roll) {
        ObjectNode update = MAPPER.createObjectNode().put("type", "rollUpdate").put("id", roll.path("id").asLong())
                .put("ts", roll.path("ts").asLong());
        if (roll.has("outcome")) update.set("outcome", roll.get("outcome"));
        update.set("featureUses", roll.withArray("featureUses"));
        if (roll.has("rewardClaimed")) update.set("rewardClaimed", roll.get("rewardClaimed"));
        if (roll.has("deathResult")) update.set("deathResult", roll.get("deathResult"));
        if (roll.has("deathMove") && roll.has("featureRoll")) update.set("featureRoll", roll.get("featureRoll"));
        update.set("total", roll.path("total"));
        update.set("expression", roll.path("expression"));
        update.set("rolls", roll.path("rolls"));
        if (roll.has("breakdown")) update.set("breakdown", roll.get("breakdown"));
        if (roll.has("helpAlly")) update.set("helpAlly", roll.get("helpAlly"));
        String toId = roll.path("toId").asText("");
        String fromId = roll.path("fromId").asText("");
        if (toId.isEmpty()) {
            broadcast(update.toString());
        } else {
            String json = update.toString();
            for (Client client : clients.values())
                if (client.playerId.equals(toId) || client.playerId.equals(fromId)) sendTo(client.ctx, json);
        }
        if (toId.isEmpty() || "dm".equals(toId) || "dm".equals(fromId)) toDm(update);
    }

    private static boolean containsText(ArrayNode list, String value) {
        for (JsonNode entry : list) if (value.equals(entry.asText())) return true;
        return false;
    }

    private static String rollKey(long id, long ts) {
        return id + ":" + ts;
    }

    /** DM button: ends the current scene, refreshing per-scene uses and removing scene-duration effects. */
    public synchronized String endScene() {
        return resetPeriod(false);
    }

    /** DM button: starts a new play session, ends the scene and clears or refills session resource pools. */
    public synchronized String newSession() {
        return resetPeriod(true);
    }

    /** Apply a separate instance to each selected, saved character in one transaction. */
    public synchronized void applyDmEffect(List<String> actorIds, JsonNode definition, boolean replace) throws IOException {
        if (!isRunning()) throw new IllegalStateException("Start an online session first.");
        if (actorIds == null || actorIds.isEmpty()) throw new IllegalArgumentException("Select at least one character.");
        DmCustomEffects.create(definition);
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        for (String id : actorIds) {
            if (changed.containsKey(id)) throw new IllegalArgumentException("A character was selected more than once.");
            Campaign.Actor actor = campaign.actor(id);
            if (actor == null || actor.isDisabled() || !hasPlayerSheet(actor))
                throw new IllegalArgumentException("A selected character is unavailable or has no saved sheet.");
            ObjectNode sheet = storedSheet(id);
            ObjectNode effect = DmCustomEffects.create(definition);
            ArrayNode effects = sheet.withArray("effects");
            if (replace) {
                for (int i = effects.size() - 1; i >= 0; i--)
                    if (effects.get(i).path("dmManaged").asBoolean()
                            && effect.path("name").asText().equals(effects.get(i).path("name").asText()))
                        effects.remove(i);
            }
            effects.add(effect);
            changed.put(id, sheet);
        }
        commitFeatureSheets(changed);
        for (var entry : changed.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
    }

    public synchronized ArrayNode dmEffects(String actorId) throws IOException {
        if (!isRunning()) throw new IllegalStateException("Start an online session first.");
        Campaign.Actor actor = campaign.actor(actorId);
        if (actor == null || !hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
        ArrayNode result = MAPPER.createArrayNode();
        for (JsonNode effect : storedSheet(actorId).path("effects"))
            if (effect.path("dmManaged").asBoolean()) result.add(effect.deepCopy());
        return result;
    }

    /**
     * The remaining uses of the character's DM effect, or null when it has no use limit or is gone: the use state of a v2 DM
     * effect (task K6, {@link DmCustomEffects#usesRemaining}).
     */
    public synchronized Integer dmEffectUsesRemaining(String actorId, String effectId) throws IOException {
        if (!isRunning()) throw new IllegalStateException("Start an online session first.");
        Campaign.Actor actor = campaign.actor(actorId);
        if (actor == null || !hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
        ObjectNode sheet = storedSheet(actorId);
        for (JsonNode effect : sheet.path("effects"))
            if (effect.path("dmManaged").asBoolean() && effectId.equals(effect.path("id").asText()))
                return DmCustomEffects.usesRemaining(sheet, effect);
        return null;
    }

    public synchronized void removeDmEffect(String actorId, String effectId) throws IOException {
        if (!isRunning()) throw new IllegalStateException("Start an online session first.");
        Campaign.Actor actor = campaign.actor(actorId);
        if (actor == null || !hasPlayerSheet(actor)) throw new IllegalArgumentException("Character has no saved sheet.");
        ObjectNode sheet = storedSheet(actorId);
        ArrayNode effects = sheet.withArray("effects");
        boolean found = false;
        for (int i = effects.size() - 1; i >= 0; i--) {
            JsonNode effect = effects.get(i);
            if (effect.path("dmManaged").asBoolean() && effectId.equals(effect.path("id").asText())) {
                effects.remove(i);
                found = true;
            }
        }
        if (!found) throw new IllegalArgumentException("This effect has already ended.");
        commitFeatureSheets(Map.of(actorId, sheet));
        sendFeatureState(actor, sheet);
    }

    private String resetPeriod(boolean session) {
        Campaign c = campaign;
        if (c == null) return "No online session is running.";
        Set<String> periods = session ? Set.of("scene", "session") : Set.of("scene");
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        try {
            for (Campaign.Actor actor : c.getActors()) {
                if (store.loadSheet(c.getId(), actor.getId()) == null) continue;
                ObjectNode sheet = storedSheet(actor.getId());
                if (actor.isDisabled()) {
                    if (sheet.get("effects") instanceof ArrayNode effects) {
                        List<String> ended = new ArrayList<>();
                        for (int i = effects.size() - 1; i >= 0; i--) {
                            JsonNode effect = effects.get(i);
                            if (effect.path("dmManaged").asBoolean() && periods.contains(effect.path("until").asText())) {
                                ended.add(effect.path("name").asText("Effect"));
                                effects.remove(i);
                            }
                        }
                        if (!ended.isEmpty()) {
                            changed.put(actor.getId(), sheet);
                            lines.add(TextTemplates.otherActorLine(actor.getName(), TextCatalog.sharedText("period.ended",
                                    Map.of("effects", String.join(TextCatalog.sharedJoin("period.endedJoin"), new LinkedHashSet<>(ended))))));
                        }
                    }
                    continue;
                }
                int uses = 0;
                if (sheet.get("usage") instanceof ObjectNode usage) {
                    List<String> stale = new ArrayList<>();
                    usage.fields().forEachRemaining(entry -> {
                        if (periods.contains(entry.getValue().path("per").asText())) stale.add(entry.getKey());
                    });
                    stale.forEach(usage::remove);
                    uses = stale.size();
                }
                // v2 sources keep their use counters in their saved automation state; each refreshes by the period it records.
                uses += dmmt.online.automation.SavedAutomationState.resetCounters(sheet, periods);
                List<String> ended = new ArrayList<>();
                if (sheet.get("effects") instanceof ArrayNode effects) {
                    ArrayNode kept = MAPPER.createArrayNode();
                    for (JsonNode effect : effects) {
                        if (periods.contains(effect.path("until").asText())) ended.add(effect.path("name").asText("Effect"));
                        else kept.add(effect);
                    }
                    if (!ended.isEmpty()) sheet.set("effects", kept);
                }
                List<String> cleared = new ArrayList<>();
                // Task RD3: v2 sources run their `session.started` / `scene.ended` rules (a new session also ends the scene) before
                // their resources reset, since a rule reads the value the reset clears (Slayer Dice into Hope); then the v2
                // resources reset by their period (a new session: scene and session, a scene end: scene).
                List<String> v2Parts = new ArrayList<>();
                {
                    var disabledActors = CharacterSheetRules.disabledActors(c);
                    // The resets are evaluated first: when one cannot be evaluated the event rules (a Hope gain from the pool the reset
                    // clears) are skipped, so the next reset does not gain it again.
                    var resets = CharacterSheetRules.lifecycleFold(sheet, c.getFear(), disabledActors).periodResets(periods);
                    v2Parts.addAll(resets.problems());
                    if (resets.problems().isEmpty()) {
                        for (String event : session ? List.of("scene.ended", "session.started") : List.of("scene.ended")) {
                            var run = CharacterSheetRules.lifecycleFold(sheet, c.getFear(), disabledActors).runHostEvent(sheet, event);
                            v2Parts.addAll(run.lines());
                            v2Parts.addAll(run.problems());
                        }
                    } else v2Parts.add(TextCatalog.sharedText(session ? "period.eventsSkipped.session" : "period.eventsSkipped.scene"));
                    ObjectNode pools = resets.pools().isEmpty() ? null : sheet.withObject("/resources");
                    for (var entry : resets.pools().entrySet()) {
                        double value = entry.getValue();
                        double before = pools.path(entry.getKey()).asDouble(0);
                        if (value == Math.rint(value) && Math.abs(value) < Integer.MAX_VALUE) pools.put(entry.getKey(), (int) value);
                        else pools.put(entry.getKey(), value);
                        if (before != value) v2Parts.add(TextCatalog.sharedText("period.reset", Map.of("label", entry.getKey(),
                                "amount", dmmt.online.automation.HostValues.numberText(value))));
                    }
                    for (var entry : resets.resources().entrySet()) {
                        var info = resets.sources().get(entry.getKey());
                        if (!(sheet.get("automationState") instanceof ObjectNode state) || !(state.get("sources") instanceof ObjectNode sources)) continue;
                        ObjectNode record = sources.get(entry.getKey()) instanceof ObjectNode existing ? existing : sources.putObject(entry.getKey());
                        if (record.path("legacy").asBoolean(false)) continue;
                        if (!record.has("source")) record.putObject("source").put("kind", info.get(0)).put("name", info.get(1));
                        ObjectNode values = record.withObject("/resources");
                        for (var value : entry.getValue().entrySet()) {
                            double next = value.getValue();
                            if (next == Math.rint(next) && Math.abs(next) < Integer.MAX_VALUE) values.put(value.getKey(), (int) next);
                            else values.put(value.getKey(), next);
                            v2Parts.add(TextCatalog.sharedText("period.reset", Map.of("label", value.getKey(),
                                    "amount", dmmt.online.automation.HostValues.numberText(next))));
                        }
                    }
                }
                // Task M3: v1 resources (ResourceDef session, sessionHope, sessionReset) are no longer reset here; v2 resources
                // reset by their period above.
                if (uses == 0 && ended.isEmpty() && cleared.isEmpty() && v2Parts.isEmpty()) continue;
                changed.put(actor.getId(), sheet);
                List<String> parts = new ArrayList<>();
                // Task TX2c: texts.json period.*; the first line of the message is its protocol marker (never shown).
                String partsJoin = TextCatalog.sharedJoin("period.partsJoin");
                if (uses > 0) parts.add(TextCatalog.sharedPlural("period.usesRefreshed", uses, Map.of("count", uses)));
                if (!v2Parts.isEmpty()) parts.add(String.join(partsJoin, v2Parts));
                if (!ended.isEmpty()) parts.add(TextCatalog.sharedText("period.ended",
                        Map.of("effects", String.join(TextCatalog.sharedJoin("period.endedJoin"), new LinkedHashSet<>(ended)))));
                if (!cleared.isEmpty()) parts.add(TextCatalog.sharedText("period.tokensCleared", Map.of("effects", String.join(TextCatalog.sharedJoin("period.endedJoin"), cleared))));
                lines.add(TextTemplates.otherActorLine(actor.getName(), String.join(partsJoin, parts)));
            }
            if (lines.isEmpty()) lines.add(TextCatalog.sharedText(session ? "period.none.session" : "period.none.scene"));
            String text = (session ? "NEW SESSION\n" + TextCatalog.sharedText("period.subtitle.session") : "SCENE ENDED\n" + TextCatalog.sharedText("period.subtitle.scene"))
                    + lines.stream().map(line -> "\n• " + line).reduce("", String::concat);
            ObjectNode message = chatMessage("dm", "DM", null, clip(text));
            message.put("system", session ? "newSession" : "sceneEnd");
            commitFeatureSheets(changed, message, true);
            for (var entry : changed.entrySet()) sendFeatureState(c.actor(entry.getKey()), entry.getValue());
            deliver(message, null, false);
            return null;
        } catch (IOException | RuntimeException e) {
            return "Could not reset " + (session ? "the session" : "the scene") + ": " + e.getMessage();
        }
    }

    private synchronized void handleDamageTaken(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject())
                throw new IllegalArgumentException("Invalid damage notification.");
            Campaign.Actor actor = ownedActor(playerId, request.path("actorId").asText());
            int severity = request.path("severity").asInt(0);
            if (severity > 4 || severity < 0)
                throw new IllegalArgumentException("Only Severe or Massive damage ends this effect.");
            if (severity < 3) {
                actionResponse(ctx, playerId, actor);
                return;
            }
            Map<String, ObjectNode> changed = removeSourceSevereEffects(actor, severity);
            if (!changed.isEmpty()) {
                for (ObjectNode sheet : changed.values())
                    sheet.put("featureRevision", sheet.path("featureRevision").asLong(0) + 1);
                store.saveSheets(campaign.getId(), changed);
                for (var entry : changed.entrySet()) {
                    Campaign.Actor changedActor = campaign.actor(entry.getKey());
                    if (changedActor != null) sendFeatureState(changedActor, entry.getValue());
                }
            }
            actionResponse(ctx, playerId, actor);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid damage notification."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not save effects after damage."));
        }
    }

    private Map<String, ObjectNode> removeSourceSevereEffects(Campaign.Actor source, int severity) throws IOException {
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        for (Campaign.Actor target : campaign.getActors()) {
            if (target.isDisabled()) continue;
            ObjectNode sheet = storedSheet(target.getId());
            if (!sheet.path("effects").isArray()) continue;
            // Task K2: v2 effects this actor applied whose end is on the applying actor's Severe damage (endOnSourceSevere); task M3:
            // v1 instances' endOnSourceSevere/endOnDamage fields are no longer read.
            if (HostEffectLifecycle.afterSourceDamage(sheet, target.getId(), source.getId(), severity, campaign))
                changed.put(target.getId(), sheet);
        }
        return changed;
    }

    private ObjectNode storedSheet(String actorId) throws IOException {
        String stored = store.loadSheet(campaign.getId(), actorId);
        if (stored == null)
            return MAPPER.createObjectNode();
        return hydrateSheet(actorId, stored);
    }

    private ObjectNode hydrateSheet(String actorId, String stored) throws IOException {
        SheetOperation operation = sheetOperation.get();
        HydratedSheet cached = operation == null ? null : operation.sheets.get(actorId);
        if (cached != null && cached.stored().equals(stored)) {
            operation.hydrationCacheHits++;
            return cached.sheet().deepCopy();
        }
        JsonNode sheet = MAPPER.readTree(stored);
        if (!(sheet instanceof ObjectNode object))
            throw new IOException("Invalid stored sheet");
        // Task TX4 (legacy reads of sheets stored before it): feature rows get their origins, a named Vulnerable effect its marker.
        FeatureOrigins.fillLegacy(object);
        OnlineTokenConditions.markLegacyVulnerable(object);
        reportRemovedFeatures(actorId, refreshCatalogSheet(object, null));
        SpecialCardActions.migrateVitality(object);
        if (operation != null) {
            operation.hydrations++;
            operation.sheets.put(actorId, new HydratedSheet(stored, object));
            return object.deepCopy();
        }
        return object;
    }

    private Campaign.Actor ownedActor(String playerId, String actorId) {
        Campaign.Actor actor = campaign == null ? null : campaign.actor(actorId);
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            throw new IllegalArgumentException("Choose a character you own.");
        }
        return actor;
    }

    private synchronized void handleShareCard(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null)
            return;
        try {
            if (ctx.bodyAsBytes().length > config.maxMessageBytes()) {
                json(ctx, 413, errorBody("Shared card is too large"));
                return;
            }
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid shared card request.");
            String actorId;
            String actorName;
            String category;
            ObjectNode sheet = null;
            ObjectNode item;
            if (request.has("compendium")) {
                if (request.has("offerQuantity"))
                    throw new IllegalArgumentException("Compendium links cannot offer inventory for transfer.");
                JsonNode reference = request.path("compendium");
                String name = reference.path("category").asText();
                item = ChatCards.compendiumItem(compendiumDocument(name), reference.path("entryId").asText());
                actorId = "";
                actorName = "Compendium - " + item.path("source").asText();
                category = "feature";
            } else {
                Campaign.Actor actor = ownedActor(playerId, request.path("actorId").asText());
                actorId = actor.getId();
                actorName = actor.getName();
                category = request.path("category").asText();
                sheet = storedSheet(actorId);
                item = ChatCards.resolve(sheet, category, request.path("item"));
                if (ChatCards.GOLD.equals(category) && !request.has("offerQuantity"))
                    throw new IllegalArgumentException("Gold can only be offered for transfer.");
            }
            int offerQuantity = 0;
            if (request.has("offerQuantity")) {
                JsonNode quantity = request.get("offerQuantity");
                if (!quantity.isIntegralNumber() || !quantity.canConvertToInt()
                        || quantity.asInt() <= 0 || quantity.asInt() > ChatCards.available(sheet, category, item))
                    throw new IllegalArgumentException("Offer a whole quantity from your available unequipped inventory.");
                offerQuantity = quantity.asInt();
            }
            String to = chatRecipient(request);
            ObjectNode card = publishSharedCard(playerId, campaign.player(playerId).getName(), actorId, actorName,
                    category, item, offerQuantity, to, request.has("compendium"));
            json(ctx, 200, card);
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the compendium, source sheet or shared card."));
        }
    }

    private ObjectNode publishSharedCard(String playerId, String playerName, String actorId, String actorName,
                                         String category, ObjectNode item, int offerQuantity, String to,
                                         boolean compendium) throws IOException {
        return publishSharedCard(playerId, playerName, actorId, actorName, category, item, offerQuantity, to, compendium, false);
    }

    private ObjectNode publishSharedCard(String playerId, String playerName, String actorId, String actorName,
                                         String category, ObjectNode item, int offerQuantity, String to,
                                         boolean compendium, boolean fromDm) throws IOException {
        ObjectNode card = MAPPER.createObjectNode().put("cardId", java.util.UUID.randomUUID().toString())
                .put("actorId", actorId).put("actorName", actorName).put("category", category);
        card.set("item", item);
        if (fromDm)
            card.put("fromDm", true);
        if (compendium) {
            card.set("badges", item.remove("badges"));
            card.set("sections", item.remove("sections"));
        }
        if (offerQuantity > 0)
            card.put("offerQuantity", offerQuantity);
        card.put("available", offerQuantity);
        String description = item.path("text").asText(item.path("note").asText(
                item.path("feature").path("text").asText("")));
        String offer = offerQuantity <= 0 ? "" : ChatCards.GOLD.equals(category)
                ? actorName + " offers " + offerQuantity + " gold"
                : actorName + " offers " + offerQuantity + " x ";
        ObjectNode message = chatMessage(playerId, playerName, to,
                (ChatCards.GOLD.equals(category) && offerQuantity > 0 ? offer
                        : offer + item.path("name").asText() + (description.isBlank() ? "" : "\n" + description)));
        message.set("sharedCard", card);
        store.appendHistoryChecked(campaign.getId(), message);
        sharedCards.put(card.path("cardId").asText(), message);
        deliver(message, to, false);
        return card;
    }

    private JsonNode sharedCardMessage(String cardId) {
        JsonNode message = sharedCards.get(cardId);
        if (message == null) {
            message = store.historyCard(campaign.getId(), cardId);
            if (message != null) sharedCards.put(cardId, message);
        }
        return message;
    }

    private JsonNode visibleCard(String playerId, String cardId) {
        JsonNode message = sharedCardMessage(cardId);
        if (message != null) {
            String to = message.path("toId").asText("");
            if (to.isEmpty() || playerId.equals(to) || playerId.equals(message.path("fromId").asText()))
                return message.path("sharedCard");
        }
        throw new IllegalArgumentException("Shared card is unavailable.");
    }

    private synchronized void handleCardStock(Context ctx) {
        // Task DC2: the DM chat page reads the stock of every card the DM can see (public, or whispered to or from the DM).
        String playerId = isDmChat(ctx) ? "dm" : requirePlayer(ctx);
        if (playerId == null)
            return;
        try {
            JsonNode card = visibleCard(playerId, ctx.pathParam("id"));
            int count = card.path("fromDm").asBoolean(false) ? dmRemaining(card)
                    : campaign.actor(card.path("actorId").asText()) == null || campaign.actor(card.path("actorId").asText()).isDisabled() ? 0
                    : ChatCards.remaining(storedSheet(card.path("actorId").asText()), card);
            json(ctx, 200, MAPPER.createObjectNode().put("available", count));
        } catch (IllegalArgumentException e) {
            json(ctx, 404, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read inventory availability."));
        }
    }

    private synchronized void handleGrabCard(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null)
            return;
        try {
            JsonNode request = MAPPER.readTree(ctx.body());
            if (request == null || !request.isObject()) throw new IllegalArgumentException("Invalid grab request.");
            if (request.has("all") && !request.get("all").isBoolean())
                throw new IllegalArgumentException("Invalid grab quantity.");
            JsonNode requested = request.get("quantity");
            if (requested != null && (!requested.isIntegralNumber() || !requested.canConvertToInt() || requested.asInt() <= 0))
                throw new IllegalArgumentException("Grab a whole quantity of at least 1.");
            JsonNode card = visibleCard(playerId, ctx.pathParam("id"));
            if (card.path("fromDm").asBoolean(false)) {
                grabDmOffer(playerId, card, request, requested);
                json(ctx, 200, MAPPER.createObjectNode().put("transferred", true));
                return;
            }
            String sourceId = card.path("actorId").asText();
            Campaign.Actor sourceActor = campaign.actor(sourceId);
            Campaign.Actor targetActor = ownedActor(playerId, request.path("actorId").asText());
            if (sourceActor == null || sourceActor.isDisabled() || sourceId.equals(targetActor.getId())) {
                throw new IllegalArgumentException("Choose a different receiving character.");
            }
            ObjectNode source = storedSheet(sourceId);
            ObjectNode target = storedSheet(targetActor.getId());
            if (target.isEmpty())
                throw new IllegalArgumentException("Create and save the receiving character first.");
            // Task Z1: a linked grant's item carries its effect only within the party the host reconciles (LinkedGrants).
            if (card.path("item").has(LinkedGrants.ITEM) && (targetActor.isDisabled() || !hasPlayerSheet(targetActor)))
                throw new IllegalArgumentException("A linked item can only be given to an active player character.");
            int remaining = ChatCards.remaining(source, card);
            if (remaining <= 0)
                throw new IllegalArgumentException("This is not an available transfer offer. Ask the owner to offer the item.");
            int quantity = grabQuantity(request, requested, remaining);
            ObjectNode beforeSource = source.deepCopy(), beforeTarget = target.deepCopy();
            ChatCards.transfer(source, target, card.path("category").asText(), card.path("item"), quantity);
            refreshCatalogSheet(source, beforeSource);
            refreshCatalogSheet(target, beforeTarget);
            String cardId = card.path("cardId").asText();
            ObjectNode claims = source.withObject("/transferClaims");
            claims.put(cardId, claims.path(cardId).asInt(0) + quantity);
            source.put("inventoryRevision", source.path("inventoryRevision").asLong(0) + 1);
            target.put("inventoryRevision", target.path("inventoryRevision").asLong(0) + 1);
            Map<String, ObjectNode> transferred = new java.util.LinkedHashMap<>();
            transferred.put(sourceId, source);
            transferred.put(targetActor.getId(), target);
            commitFeatureSheets(transferred);
            sendFeatureState(sourceActor, source);
            sendFeatureState(targetActor, target);
            inventoryChanged(sourceActor, source);
            inventoryChanged(targetActor, target);
            json(ctx, 200, MAPPER.createObjectNode().put("transferred", true).put("quantity", quantity));
        } catch (IllegalArgumentException e) {
            json(ctx, 409, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not complete the inventory transfer. Refresh both inventories before retrying."));
        }
    }

    private static int grabQuantity(JsonNode request, JsonNode requested, int remaining) {
        if (request.path("all").asBoolean(false))
            return remaining;
        int quantity = requested == null ? 1 : requested.asInt();
        if (quantity > remaining)
            throw new IllegalArgumentException("Only " + remaining + " remaining to grab.");
        return quantity;
    }

    private void grabDmOffer(String playerId, JsonNode card, JsonNode request, JsonNode requested) throws IOException {
        if (!ChatCards.GOLD.equals(card.path("category").asText()))
            throw new IllegalArgumentException("This is not an available transfer offer.");
        Campaign.Actor targetActor = ownedActor(playerId, request.path("actorId").asText());
        ObjectNode target = storedSheet(targetActor.getId());
        if (target.isEmpty())
            throw new IllegalArgumentException("Create and save the receiving character first.");
        int remaining = dmRemaining(card);
        if (remaining <= 0)
            throw new IllegalArgumentException("There is no more to grab.");
        int quantity = grabQuantity(request, requested, remaining);
        ChatCards.creditGold(target, quantity);
        target.put("inventoryRevision", target.path("inventoryRevision").asLong(0) + 1);
        String cardId = card.path("cardId").asText();
        if (!(sharedCardMessage(cardId) instanceof ObjectNode current))
            throw new IllegalArgumentException("Shared card is unavailable.");
        ObjectNode updated = current.deepCopy();
        ObjectNode shared = (ObjectNode)updated.get("sharedCard");
        shared.put("claimed", shared.path("claimed").asInt(0) + quantity);
        shared.put("available", remaining - quantity);
        store.saveSheetsAndRoll(campaign.getId(), Map.of(targetActor.getId(), target), updated);
        sharedCards.put(cardId, updated);
        inventoryChanged(targetActor, target);
        stockChanged("");
    }

    /** DM offers have no source sheet; their budget is tracked on the persisted card itself. */
    private int dmRemaining(JsonNode card) {
        JsonNode current = sharedCardMessage(card.path("cardId").asText());
        JsonNode shared = current == null ? card : current.path("sharedCard");
        return Math.max(0, shared.path("offerQuantity").asInt(0) - shared.path("claimed").asInt(0));
    }

    /** Posts a DM transfer offer of coins that players can grab into their own characters. */
    public synchronized String dmOfferGold(int amount, String toPlayerId) {
        if (campaign == null)
            return "No online session is running.";
        if (amount <= 0)
            return "Offer a whole amount of gold of at least 1.";
        try {
            ObjectNode card = publishSharedCard("dm", "DM", "", "Gamemaster", ChatCards.GOLD, ChatCards.goldItem(), amount,
                    toPlayerId == null ? "" : toPlayerId, false, true);
            return card == null ? "Could not post the gold offer." : null;
        } catch (IOException e) {
            return "Could not post the gold offer: " + e.getMessage();
        }
    }

    private void inventoryChanged(Campaign.Actor actor, ObjectNode sheet) {
        List<Client> recipients = partialSheetClients(actor);
        if (!recipients.isEmpty()) {
            ObjectNode message = MAPPER.createObjectNode().put("type", "sheetInventory").put("actorId", actor.getId());
            ObjectNode inventory = message.putObject("inventory");
            for (String field : List.of("inventoryRevision", "inventory", "activeWeapons", "carriedWeapons", "activeArmor", "carriedArmor",
                    "compendiumRevision", "loadout", "vault", "gold")) {
                if (sheet.has(field)) inventory.set(field, sheet.get(field));
            }
            String json = message.toString();
            for (Client client : recipients) sendTo(client.ctx, json);
        }
        stockChanged(actor.getId());
    }

    private void stockChanged(String actorId) {
        sheetChanged(actorId);
        String stock = MAPPER.createObjectNode().put("type", "cardStock").put("actorId", actorId).toString();
        broadcast(stock);
        sendToDmChat(stock);
        host.cardStockChanged(actorId);
    }

    /** Units of a shared transfer offer that can still be grabbed; 0 when the source is gone. */
    public synchronized int cardRemaining(JsonNode sharedCard) {
        String actorId = sharedCard.path("actorId").asText();
        try {
            if (campaign != null && sharedCard.path("fromDm").asBoolean(false))
                return dmRemaining(sharedCard);
            return campaign == null || campaign.actor(actorId) == null || campaign.actor(actorId).isDisabled() ? 0
                    : ChatCards.remaining(storedSheet(actorId), sharedCard);
        } catch (IOException e) {
            return 0;
        }
    }

    private synchronized void handleArtworkSettings(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) return;
        Campaign.Actor actor = campaign == null ? null : campaign.actor(ctx.pathParam("id"));
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            json(ctx, 403, errorBody("Not your actor"));
            return;
        }
        Campaign.ActorArtwork art = actor.getTokenArtwork();
        boolean dm = ctx.header("Authorization") != null && ctx.header("Authorization").startsWith("Bearer ");
        Campaign.Player player = campaign.player(playerId);
        ObjectNode result = MAPPER.createObjectNode();
        result.put("color", art == null ? dm ? campaign.getDmColor() : player.getColor() : art.getColor());
        result.put("sizeTiles", art == null ? 1 : art.getSizeTiles());
        result.put("zoom", art == null ? 1 : art.getZoom());
        result.put("centerX", art == null ? .5 : art.getCenterX());
        result.put("centerY", art == null ? .5 : art.getCenterY());
        String source = art == null ? actor.getArtwork() : art.getSource();
        if (source != null) result.put("source", assets.artworkUrl(campaign.getId(), source));
        ctx.header("Cache-Control", "no-store");
        json(ctx, 200, result);
    }

    private synchronized void handleArtwork(Context ctx) {
        String playerId = requirePlayer(ctx);
        if (playerId == null) {
            return;
        }
        Campaign c = campaign;
        Campaign.Actor actor = c == null ? null : c.actor(ctx.pathParam("id"));
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            json(ctx, 403, errorBody("Not your actor"));
            return;
        }
        String previous = actor.getArtwork();
        Campaign.ActorArtwork previousSettings = actor.getTokenArtwork();
        try {
            String hash;
            Campaign.ActorArtwork settings = null;
            if (ctx.contentType() != null && ctx.contentType().startsWith("application/json")) {
                JsonNode request = MAPPER.readTree(ctx.body());
                if (request == null || !request.isObject()) throw new IOException("Invalid token artwork request.");
                settings = MAPPER.treeToValue(request, Campaign.ActorArtwork.class);
                ActorTokenArtwork.validate(settings);
                String source = previousSettings == null ? previous : previousSettings.getSource();
                if (request.has("image")) {
                    String image = request.path("image").asText();
                    if (!image.startsWith("data:image/") || !image.contains(";base64,"))
                        throw new IOException("Choose or paste an image.");
                    byte[] bytes;
                    try { bytes = Base64.getDecoder().decode(image.substring(image.indexOf(";base64,") + 8)); }
                    catch (IllegalArgumentException ex) { throw new IOException("Invalid image encoding.", ex); }
                    source = store.storeArtwork(c.getId(), bytes);
                }
                if (source == null) throw new IOException("Choose or paste an image.");
                settings.setSource(source);
                hash = store.storeArtwork(c.getId(), ActorTokenArtwork.render(store.artworkPath(c.getId(), source), settings));
            } else {
                hash = store.storeArtwork(c.getId(), ctx.bodyAsBytes());
            }
            actor.setArtwork(hash);
            actor.setTokenArtwork(settings);
            store.save(c);
            host.campaignChanged(c);
            json(ctx, 200, MAPPER.createObjectNode().put("artwork", assets.artworkUrl(c.getId(), hash)));
        } catch (IOException e) {
            actor.setArtwork(previous);
            actor.setTokenArtwork(previousSettings);
            json(ctx, 400, errorBody(e.getMessage() == null ? "Invalid image" : e.getMessage()));
        }
    }

    private void handleAsset(Context ctx) throws IOException {
        sendAsset(ctx, assets.resolve(ctx.pathParam("name")));
    }

    private void handleTile(Context ctx) throws IOException {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,6})_(\\d{1,6})(\\.\\w+)?")
                .matcher(ctx.pathParam("tile"));
        String key = ctx.pathParam("key");
        String level = ctx.pathParam("level");
        if (!m.matches() || !CampaignStore.safeId(key) || !level.matches("\\d{1,2}")) {
            ctx.status(404);
            return;
        }
        sendAsset(ctx, assets.resolveTile(key, Integer.parseInt(level), Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2))));
    }

    private void sendAsset(Context ctx, AssetRegistry.Asset asset) throws IOException {
        if (asset == null) {
            ctx.status(404);
            return;
        }
        ctx.header("Cache-Control", "public, max-age=31536000, immutable");
        ctx.header("Accept-Ranges", "bytes");
        ctx.contentType(asset.contentType());
        long size = java.nio.file.Files.size(asset.file());
        long[] range = parseRange(ctx.header("Range"), size);
        if (range == null) {
            ctx.result(java.nio.file.Files.newInputStream(asset.file()));
            return;
        }
        if (range[0] < 0) {
            ctx.status(416).header("Content-Range", "bytes */" + size);
            return;
        }
        long length = Math.min(range[1] - range[0] + 1, 8L * 1024 * 1024);
        range[1] = range[0] + length - 1;
        InputStream in = java.nio.file.Files.newInputStream(asset.file());
        in.skipNBytes(range[0]);
        ctx.status(206).header("Content-Range", "bytes " + range[0] + "-" + range[1] + "/" + size);
        ctx.header("Content-Length", String.valueOf(length));
        ctx.result(in.readNBytes((int) length));
        in.close();
    }

    /** Parses a single {@code bytes=a-b} range: null = no range, {-1,-1} = unsatisfiable, else {start, end}. */
    static long[] parseRange(String header, long size) {
        if (header == null || !header.startsWith("bytes=") || header.contains(",")) {
            return null;
        }
        String spec = header.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        try {
            String a = spec.substring(0, dash);
            String b = spec.substring(dash + 1);
            long start;
            long end;
            if (a.isEmpty()) {
                long suffix = Long.parseLong(b);
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(a);
                end = b.isEmpty() ? size - 1 : Math.min(Long.parseLong(b), size - 1);
            }
            if (start < 0 || start >= size || end < start) {
                return new long[]{-1, -1};
            }
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void serveIndex(Context ctx) throws IOException {
        try (InputStream in = OnlineSessionServer.class.getResourceAsStream("/web/index.html")) {
            if (in == null) {
                ctx.status(503).contentType("text/html; charset=utf-8").result(
                        "<h1>Online Play client not built</h1><p>Run <code>npm run build</code> in <code>web/</code>.</p>");
                return;
            }
            ctx.header("Cache-Control", "no-cache");
            ctx.contentType("text/html; charset=utf-8").result(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    // ---- WebSocket ----

    private synchronized void onConnect(io.javalin.websocket.WsConnectContext ctx) {
        if (ctx.queryParam("dm-chat") != null) {
            onDmChatConnect(ctx);
            return;
        }
        String token = ctx.cookie(OnlineProtocol.COOKIE);
        DmSheetGrant grant = dmSheetGrant(ctx.session.getRemoteAddress() instanceof java.net.InetSocketAddress address
                ? address.getAddress().getHostAddress() : "", ctx.queryParam("dm-sheet"));
        String playerId = grant == null ? playerOf(token) : grant.ownerId();
        Campaign c = campaign;
        Campaign.Player player = c == null ? null : c.player(playerId);
        if (player == null) {
            ctx.closeSession(1008, "Login required");
            return;
        }
        LoginClaim claim = loginClaim(playerId);
        if (grant == null && claim != null && !claim.token().equals(token)) {
            ctx.closeSession(1008, "Player account already connected");
            return;
        }
        ctx.session.setIdleTimeout(java.time.Duration.ofMinutes(10));
        Set<String> connected = new LinkedHashSet<>();
        clients.values().stream().filter(cl -> cl.dmActorId == null).forEach(cl -> connected.add(cl.playerId));
        if (grant == null && !connected.contains(playerId) && connected.size() >= config.maxPlayers()) {
            ctx.closeSession(1008, "Session is full");
            return;
        }
        Client client = new Client(ctx, playerId, player.getName());
        client.dmActorId = grant == null ? null : grant.actorId();
        client.dmToken = grant == null ? null : ctx.queryParam("dm-sheet");
        client.fullSheets = "1".equals(ctx.queryParam("sheet-sync"));
        if (grant == null) loginClaims.put(playerId, new LoginClaim(token, Long.MAX_VALUE));
        synchronized (this) {
            clients.put(ctx.sessionId(), client);
            ObjectNode hello = MAPPER.createObjectNode();
            hello.put("type", "hello").put("protocol", OnlineProtocol.VERSION);
            hello.put("playerId", playerId).put("playerName", player.getName());
            hello.put("accountColor", client.dmActorId == null ? player.getColor() : c.getDmColor());
            hello.put("measurementColors", true);
            hello.put("serverTime", System.currentTimeMillis());
            hello.put("sessionName", config.sessionName());
            hello.put("campaignName", c.getName());
            hello.put("paused", paused);
            hello.put("sessionId", sessionId);
            hello.put("campaignId", c.getId()).put("drawingTools", host.supportsDrawing()).put("measurementTools", true);
            hello.put("tokenRotation", host.supportsTokenRotation());
            hello.put("tokenConditions", host.supportsTokenConditions());
            hello.put("portalControls", host.supportsPortalControls());
            hello.put("mapPings", host.supportsMapPings());
            hello.put("playerWhispers", true);
            hello.put("chatCards", true);
            hello.put("compendiumChat", true);
            hello.put("transferOffers", true);
            hello.put("goldTransfers", true);
            hello.put("grabQuantity", true);
            hello.put("notes", true);
            hello.put("keptDice", true);
            hello.put("zeroKeptDice", true);
            hello.put("glancingBlowDamage", true);
            hello.put("brawlerRolls", true);
            hello.put("druidAutomation", true);
            hello.put("rollMultipliers", true);
            hello.put("rollRewards", true);
            hello.put("chatActionReports", client.dmActorId == null);
            hello.put("partyFeatures", true);
            hello.put("warriorAutomation", true);
            hello.put("guardianRolls", true);
            hello.put("dualityDieBonus", true);
            hello.put("seraphAutomation", true);
            hello.put("sorcererAutomation", true);
            hello.put("warlockAutomation", true);
            hello.put("witchAutomation", true);
            hello.put("domainCardAutomation", true);
            hello.put("domainCardAutomationV2", true);
            hello.put("domainCardAutomationV3", true);
            hello.put("boneValorAutomation", true);
            hello.put("bloodAutomation", true);
            hello.put("specialCardActions", true);
            hello.put("splendorAutomation", true);
            hello.put("weaponAutomation", true);
            hello.put("deathMoves", true);
            hello.put("deathMoveOptions", true);
            hello.put("helpAlly", true);
            hello.put("sheetSync", true);
            hello.put("sheetActionResponses", true);
            hello.put("sheetPatches", true);
            hello.put("sheetActionRebase", true);
            hello.put("handouts", true);
            sendTo(ctx, hello.toString());
            sendLatestTo(ctx, LINKED_ACTORS_KEY, linkedActorsMessage(client.playerId));
            sendHandouts(handouts(), client);
            if (audioJson != null) {
                sendTo(ctx, audioJson);
            }
            if (channelOf(client) != null) {
                sendTo(ctx, snapshotJson(client));
            }
            sendTo(ctx, measurementsJson(channelOf(client)));
        }
        host.rosterChanged();
        publishRoster();
    }

    private void onMessage(WsContext ctx, String text) throws IOException {
        DmChatClient dmChat = dmChatClients.get(ctx.sessionId());
        if (dmChat != null) {
            onDmChatMessage(dmChat, text);
            return;
        }
        Client client = clients.get(ctx.sessionId());
        if (client == null) {
            return;
        }
        if (text.length() > config.maxMessageBytes()) {
            sendTo(ctx, error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        if (client.dmActorId == null && List.of("roll", "chat").contains(msg.path("type").asText())
                && msg.hasNonNull("actorId")) {
            Campaign.Actor actor = campaign == null ? null : campaign.actor(msg.path("actorId").asText());
            if (actor != null && actor.isDisabled()) {
                sendTo(ctx, error("This actor is disabled."));
                return;
            }
        }
        if (client.dmActorId != null) {
            if (!dmSheetGrants.containsKey(client.dmToken)
                    || campaign.actor(client.dmActorId) == null
                    || !client.playerId.equals(campaign.actor(client.dmActorId).getOwnerId())) {
                ctx.closeSession(1008, "The DM sheet session has expired.");
                return;
            }
            String type = msg.path("type").asText();
            boolean infrastructure = List.of("clockSync", "pong", "resync").contains(type);
            boolean sheetAction = List.of("roll", "chat").contains(type) && client.dmActorId.equals(msg.path("actorId").asText());
            if (!infrastructure && !sheetAction) {
                sendTo(ctx, error("This DM sheet can only control its own character."));
                return;
            }
        }
        switch (msg.path("type").asText("")) {
            case "clockSync" -> {
                ObjectNode out = MAPPER.createObjectNode();
                out.put("type", "clockSync");
                out.set("id", msg.path("id"));
                out.set("clientSent", msg.path("clientSent"));
                out.put("serverTime", System.currentTimeMillis());
                sendTo(ctx, out.toString());
            }
            case "pong" -> onPong(client, msg.path("id").asLong(0));
            case "command" -> onCommand(client, msg);
            case "measurement" -> onMeasurement(client, msg);
            case "chat" -> onChat(client, msg);
            case "chatActions" -> onChatActions(client, msg);
            case "chatIdentity" -> sendTo(ctx, error("Chat names are chosen automatically from your first enabled actor."));
            case "roll" -> onRoll(client, msg);
            case "fogExplored" -> onFogExplored(client, msg);
            case "resync" -> onResync(client, msg.path("lastSeq").asLong(0));
            default -> sendTo(ctx, error("Unknown message"));
        }
    }

    private synchronized void onChatActions(Client client, JsonNode msg) throws IOException {
        if (clients.get(client.ctx.sessionId()) != client) return;
        try {
            if (!msg.path("id").isIntegralNumber() || !msg.path("id").canConvertToLong()
                    || !msg.path("ts").isIntegralNumber() || !msg.path("ts").canConvertToLong())
                throw new IllegalArgumentException("Invalid chat message reference.");
            ArrayNode actions = ChatActionReports.validate(msg.path("actions"));
            long id = msg.path("id").asLong(), ts = msg.path("ts").asLong();
            JsonNode entry = store.historyEntry(campaign.getId(), id, ts);
            // Delayed reports for deleted messages are harmless; they must never resurrect the card.
            if (entry == null) return;
            String to = entry.path("toId").asText("");
            String from = entry.path("fromId").asText("");
            if (!to.isEmpty() && !to.equals(client.playerId) && !from.equals(client.playerId))
                throw new IllegalArgumentException("This chat message is not visible to you.");
            if (!to.isEmpty() && !"dm".equals(to) && !"dm".equals(from)) return;
            chatActions.update(client.ctx.sessionId(), client.playerId, client.playerName,
                    new ChatActionReports.Ref(id, ts), actions).forEach(this::toDm);
        } catch (IllegalArgumentException e) {
            sendTo(client.ctx, error(e.getMessage()));
        }
    }

    private void onCommand(Client client, JsonNode msg) {
        String cmdId = msg.path("cmdId").asText("");
        if ("mapPing".equals(msg.path("kind").asText())) {
            double x = msg.path("x").asDouble(Double.NaN);
            double y = msg.path("y").asDouble(Double.NaN);
            if (paused || !host.supportsMapPings() || !msg.path("x").isNumber() || !msg.path("y").isNumber()
                    || !Double.isFinite(x) || !Double.isFinite(y)
                    || !msg.path("mapId").isTextual() || msg.path("mapId").asText().isBlank()
                    || !msg.path("levelId").isTextual() || msg.path("levelId").asText().isBlank()) {
                sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported map ping", null));
                return;
            }
            host.mapPing(client.playerId, msg.path("mapId").asText(), msg.path("levelId").asText(), x, y)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Map ping failed" : result.reason(), null));
                        } else {
                            sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("setTokenCondition".equals(msg.path("kind").asText())) {
            String tokenId = msg.path("tokenId").asText("");
            String type = msg.path("condition").path("type").asText("");
            String name = msg.path("condition").path("name").asText("");
            String conditionId = msg.path("condition").path("id").asText("");
            String iconId = msg.path("condition").path("iconId").asText(null);
            boolean enabled = msg.path("enabled").asBoolean(false);
            if (paused || !host.supportsTokenConditions() || tokenId.isBlank()
                    || msg.path("condition").isMissingNode() || msg.path("condition").isNull()
                    || !msg.path("mapId").isTextual() || msg.path("mapId").asText().isBlank()
                    || !msg.path("levelId").isTextual() || msg.path("levelId").asText().isBlank()
                    || !msg.path("enabled").isBoolean()) {
                sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported token condition", null));
                return;
            }
            host.setTokenCondition(client.playerId, tokenId, msg.path("mapId").asText(),
                    msg.path("levelId").asText(), type, name, conditionId, iconId, enabled)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            sendTo(client.ctx, reject(cmdId,
                                    error != null || result == null ? "Condition update failed" : result.reason(), null));
                        } else {
                            sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack")
                                    .put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("togglePortal".equals(msg.path("kind").asText())) {
            if (paused || !host.supportsPortalControls()
                    || !msg.path("id").isTextual() || msg.path("id").asText().isBlank()
                    || !msg.path("mapId").isTextual() || msg.path("mapId").asText().isBlank()
                    || !msg.path("levelId").isTextual() || msg.path("levelId").asText().isBlank()) {
                sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported portal interaction", null));
                return;
            }
            host.togglePortal(client.playerId, msg.path("id").asText(), msg.path("mapId").asText(), msg.path("levelId").asText())
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Portal interaction failed" : result.reason(), null));
                        } else {
                            sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("rotateToken".equals(msg.path("kind").asText())) {
            String tokenId = msg.path("tokenId").asText("");
            double rotation = msg.path("rotationDeg").asDouble(Double.NaN);
            if (paused || !host.supportsTokenRotation() || tokenId.isEmpty() || !msg.path("rotationDeg").isNumber()
                    || !Double.isFinite(rotation) || msg.path("mapId").asText("").isEmpty()
                    || msg.path("levelId").asText("").isEmpty()) {
                sendTo(client.ctx, reject(cmdId, paused ? "paused" : "Invalid or unsupported token rotation", null));
                return;
            }
            host.rotateToken(client.playerId, tokenId, msg.path("mapId").asText(), msg.path("levelId").asText(), rotation)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                        if (error != null || result == null || !result.ok()) {
                            sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Rotation failed" : result.reason(), null));
                        } else {
                            sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                        }
                    });
            return;
        }
        if ("drawing".equals(msg.path("kind").asText())) {
            if (paused) {
                sendTo(client.ctx, reject(cmdId, "paused", null));
                return;
            }
            host.editDrawing(client.playerId, msg).orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
                if (error != null || result == null || !result.ok()) {
                    sendTo(client.ctx, reject(cmdId, error != null || result == null ? "Drawing failed" : result.reason(), null));
                } else {
                    sendTo(client.ctx, MAPPER.createObjectNode().put("type", "ack").put("cmdId", cmdId).put("seq", seq(client)).toString());
                }
            });
            return;
        }
        if (!"moveToken".equals(msg.path("kind").asText())) {
            sendTo(client.ctx, reject(cmdId, "unknown command", null));
            return;
        }
        String tokenId = msg.path("tokenId").asText("");
        double x = msg.path("x").asDouble(Double.NaN);
        double y = msg.path("y").asDouble(Double.NaN);
        String moveMapKey = lockedChannelKey(client);
        if (paused) {
            sendTo(client.ctx, reject(cmdId, "paused", tokenId, moveMapKey));
            return;
        }
        if (tokenId.isEmpty() || !Double.isFinite(x) || !Double.isFinite(y)) {
            sendTo(client.ctx, reject(cmdId, "invalid", tokenId, moveMapKey));
            return;
        }
        if (moveMapKey == null || msg.has("mapKey") && (!msg.path("mapKey").isTextual()
                || !java.util.Objects.equals(moveMapKey, msg.path("mapKey").asText()))) {
            sendTo(client.ctx, reject(cmdId, "Map changed", null));
            return;
        }
        host.moveToken(client.playerId, tokenId, x, y, moveMapKey).orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> {
            if (error != null || result == null) {
                sendTo(client.ctx, reject(cmdId, "failed", tokenId, moveMapKey));
            } else if (result.ok()) {
                ObjectNode ack = MAPPER.createObjectNode();
                ack.put("type", "ack").put("cmdId", cmdId).put("seq", seq(client));
                sendTo(client.ctx, ack.toString());
                relayTokenMove(client, tokenId, x, y, moveMapKey);
            } else {
                sendTo(client.ctx, reject(cmdId, result.reason(), tokenId, result.x(), result.y(), moveMapKey));
            }
        });
    }

    private synchronized String lockedChannelKey(Client client) {
        return channelKey(client);
    }

    /**
     * Forwards an accepted move to the other browser connections on the same map at once instead of waiting for the
     * next published delta. Only tokens in the published player state are relayed, so hidden tokens never leak; the
     * authoritative position still arrives with the next delta.
     */
    private synchronized void relayTokenMove(Client sender, String tokenId, double x, double y, String moveMapKey) {
        MapChannel channel = moveMapKey == null ? null : channels.get(moveMapKey);
        if (channel == null) {
            return;
        }
        boolean published = false;
        for (JsonNode token : channel.current.path("tokens")) {
            if (tokenId.equals(token.path("id").asText())) {
                published = true;
                break;
            }
        }
        if (!published) {
            return;
        }
        String json = MAPPER.createObjectNode().put("type", "tokenMoved").put("mapKey", channel.key)
                .put("id", tokenId).put("x", x).put("y", y).toString();
        for (Client other : clients.values()) {
            if (other != sender && channel.key.equals(channelKey(other))) {
                sendLatestTo(other.ctx, moveMapKey.length() + ":" + moveMapKey + tokenId, json);
            }
        }
    }

    private String reject(String cmdId, String reason, String tokenId) {
        return reject(cmdId, reason, tokenId, Double.NaN, Double.NaN, null);
    }

    private String reject(String cmdId, String reason, String tokenId, String mapKey) {
        return reject(cmdId, reason, tokenId, Double.NaN, Double.NaN, mapKey);
    }

    private String reject(String cmdId, String reason, String tokenId, double hostX, double hostY, String mapKey) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("type", "reject").put("cmdId", cmdId).put("reason", reason);
        if (tokenId != null && Double.isFinite(hostX) && Double.isFinite(hostY)) {
            ObjectNode state = MAPPER.createObjectNode();
            state.put("id", tokenId).put("x", hostX).put("y", hostY);
            out.set("token", state);
        } else if (tokenId != null) {
            ObjectNode state = null;
            synchronized (this) {
                MapChannel channel = mapKey == null ? null : channels.get(mapKey);
                if (channel != null) {
                    for (JsonNode token : channel.current.path("tokens")) {
                        if (tokenId.equals(token.path("id").asText())) {
                            state = MAPPER.createObjectNode();
                            state.put("id", tokenId).put("x", token.path("x").asDouble()).put("y", token.path("y").asDouble());
                        }
                    }
                }
            }
            if (state != null) {
                out.set("token", state);
            }
        }
        return out.toString();
    }

    private Campaign.Actor chatActor(String playerId) {
        Campaign c = campaign;
        if (c == null || playerId == null || c.player(playerId) == null) return null;
        return c.getActors().stream()
                .filter(actor -> playerId.equals(actor.getOwnerId()) && !actor.isDisabled()
                        && actor.getName() != null && !actor.getName().isBlank())
                .findFirst().orElse(null);
    }

    private String chatIdentity(String playerId) {
        Campaign.Actor actor = chatActor(playerId);
        return actor == null ? "" : actor.getName();
    }

    private void putChatArtwork(ObjectNode message, String playerId) {
        Campaign.Actor actor = chatActor(playerId);
        if (actor == null || actor.getArtwork() == null) return;
        String url = assets.artworkUrl(campaign.getId(), actor.getArtwork());
        if (url != null) message.put("fromArtwork", url);
    }

    private void registerChatArtwork(JsonNode message) {
        String url = message.path("fromArtwork").asText("");
        if (url.startsWith("/a/") && url.endsWith(".img"))
            assets.artworkUrl(campaign.getId(), url.substring(3, url.length() - 4));
    }

    private String chatName(String playerId, String accountName) {
        String identity = chatIdentity(playerId);
        return identity.isEmpty() ? accountName : identity;
    }

    private void onChat(Client client, JsonNode msg) {
        String text = clip(msg.path("text").asText(""));
        if (text.isBlank()) {
            return;
        }
        try {
            String to = chatRecipient(msg);
            boolean emote = msg.has("emoteText");
            if (emote) {
                if (!msg.path("emoteText").isTextual())
                    throw new IllegalArgumentException("Invalid emote text.");
                String action = clip(msg.path("emoteText").asText());
                if (action.isBlank()) throw new IllegalArgumentException("Use /em followed by an action.");
                Campaign.Actor actor = chatActor(client.playerId);
                if (actor == null) throw new IllegalArgumentException("An active character is required to use /em.");
                text = clip(actor.getName() + " " + action);
            }
            ObjectNode out = chatMessage(client.playerId, client.playerName, to, text);
            if (emote) out.put("emote", true);
            ObjectNode rollSource = rollSource(msg);
            if (rollSource != null) out.set("rollSource", rollSource);
            if (msg.path("incomingDamage").asBoolean()) {
                Campaign.Actor actor = ownedActor(client.playerId, msg.path("actorId").asText());
                out.put("actorId", actor.getId());
                out.put("incomingDamage", true);
            }
            if (msg.has("restDice")) {
                Campaign.Actor actor = ownedActor(client.playerId, msg.path("actorId").asText());
                if (to != null || !ChatReportMarkers.isShortRestReport(text) || !msg.path("restDice").isArray() || msg.path("restDice").size() > 100)
                    throw new IllegalArgumentException("Invalid short-rest dice report.");
                ArrayNode dice = out.putArray("restDice");
                String[] lines = text.split("\n");
                for (JsonNode raw : msg.path("restDice")) {
                    String expression = raw.path("expression").asText();
                    int line = raw.path("line").asInt(-1);
                    if (!expression.replaceAll("\\s", "").matches("(?i)\\d*d\\d+(?:[+-]\\d+)*") || !raw.path("value").isInt()
                            || raw.path("value").asInt() < 0 || line < 0)
                        throw new IllegalArgumentException("Invalid downtime die.");
                    // Task TX4: a die is kept when its structured line fills to the report line it names (the line's end, after the
                    // report's bullet); a die without one, or whose line is not shown (clipped), cannot be rerolled.
                    ObjectNode dieText = restDieText(raw.path("text"));
                    if (dieText == null || line + 2 >= lines.length || !lines[line + 2].endsWith(restDieLine(dieText))) continue;
                    ObjectNode die = dice.addObject().put("line", line).put("expression", expression).put("value", raw.path("value").asInt());
                    die.set("text", dieText);
                    if (raw.has("resource")) {
                        String resource = raw.path("resource").asText();
                        if (!List.of("hp", "stress", "armor").contains(resource) || !raw.path("recovery").isInt()
                                || raw.path("recovery").asInt() < 0 || raw.path("recovery").asInt() > 12
                                || !raw.path("cleared").isInt() || raw.path("cleared").asInt() < 0 || raw.path("cleared").asInt() > 12)
                            throw new IllegalArgumentException("Invalid downtime recovery.");
                        die.put("resource", resource).put("recovery", raw.path("recovery").asInt()).put("cleared", raw.path("cleared").asInt());
                    }
                }
                out.put("actorId", actor.getId());
                sessionRolls.add(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
            }
            deliver(out, to);
        } catch (IllegalArgumentException e) {
            sendTo(client.ctx, error(e.getMessage()));
        }
    }

    private String chatRecipient(JsonNode msg) {
        String to = msg.path("toId").asText("");
        if (to.isEmpty()) {
            return msg.path("whisper").asBoolean(false) ? "dm" : null;
        }
        Campaign c = campaign;
        if (!"dm".equals(to) && (c == null || c.player(to) == null)) {
            throw new IllegalArgumentException("Whisper recipient not found. Choose another recipient.");
        }
        if (!"dm".equals(to) && clients.values().stream().noneMatch(client -> to.equals(client.playerId))) {
            throw new IllegalArgumentException("Whisper recipient is offline. Choose another recipient.");
        }
        return to;
    }

    private void putRecipient(ObjectNode out, String to) {
        if (to == null || to.isEmpty()) return;
        out.put("toId", to);
        Campaign c = campaign;
        Campaign.Player player = c == null ? null : c.player(to);
        if ("dm".equals(to)) out.put("to", "Gamemaster");
        else if (player != null) out.put("to", chatName(to, player.getName()));
    }

    private synchronized void onRoll(Client client, JsonNode msg) {
        String invisibilityRef = invisibilityRollRef(client, msg);
        if (invisibilityRef != null && invisibilityRolls.containsKey(invisibilityRef)) {
            sendTo(client.ctx, invisibilityRolls.get(invisibilityRef).toString());
            return;
        }
        DiceRoller.Result result;
        ObjectNode rollSource;
        List<DiceRoller.Detail> breakdown = null;
        List<ArrayNode> breakdownNotes = new ArrayList<>();
        int doublingEntry = -1;
        int comboEntry = -1;
        String to;
        ObjectNode helpPool = null;
        try {
            to = chatRecipient(msg);
            // Task K1: a roll with v2 help names its helper dice, which the host pools with the roll's own advantage die.
            if (msg.has("advantagePool")) helpPool = HelpAllyRules.pool(msg);
            rollSource = rollSource(msg);
            Campaign.Actor roller = campaign == null ? null : campaign.actor(msg.path("actorId").asText());
            if (roller != null && client.playerId.equals(roller.getOwnerId())) {
                ObjectNode rollerSheet = null;
                for (String tag : msg.path("source").asText("").split(",")) {
                    if (tag.startsWith("card:Copycat/")) {
                        try {
                            if (rollerSheet == null) rollerSheet = storedSheet(roller.getId());
                            featureSource(rollerSheet, tag);
                        }
                        catch (IOException e) { throw new IllegalArgumentException("Could not verify the copied card.", e); }
                    }
                    if (tag.startsWith("option:effect:")) {
                        try {
                            if (rollerSheet == null) rollerSheet = storedSheet(roller.getId());
                        } catch (IOException e) { throw new IllegalArgumentException("Could not verify the selected effect.", e); }
                        for (JsonNode effect : rollerSheet.path("effects")) {
                            String prefix = "option:effect:" + effect.path("id").asText() + ":";
                            Campaign.Actor source = campaign.actor(effect.path("sourceActorId").asText());
                            // A v2 DM effect's options commit after the send (task K6); task M3: a v1 one fails visibly.
                            if (tag.startsWith(prefix) && effect.path("dmManaged").asBoolean() && !DmCustomEffects.isV2(effect))
                                throw new IllegalArgumentException(SourceAutomation.legacyProblem(effect.path("name").asText("")));
                            if (tag.startsWith(prefix) && source != null && source.isDisabled())
                                throw new IllegalArgumentException("The selected effect's source actor is disabled.");
                        }
                    }
                }
            }
            if (msg.has("consequence") && (!msg.path("consequence").isTextual() || msg.path("consequence").asText().isBlank()
                    || msg.path("consequence").asText().length() > 1000))
                throw new IllegalArgumentException("Invalid roll consequence.");
            ResolvedDice resolved = resolveDice(msg);
            result = resolved.result();
            breakdown = resolved.breakdown();
            breakdownNotes = resolved.notes();
            doublingEntry = resolved.doublingEntry();
            comboEntry = resolved.comboEntry();
        } catch (IllegalArgumentException e) {
            sendTo(client.ctx, error(e.getMessage()));
            return;
        }
        ObjectNode out = MAPPER.createObjectNode();
        synchronized (this) {
            out.put("id", ++chatId);
        }
        out.put("type", "roll").put("ts", System.currentTimeMillis());
        out.put("fromId", client.playerId).put("from", chatName(client.playerId, client.playerName));
        putChatArtwork(out, client.playerId);
        putRecipient(out, to);
        out.put("expression", result.expression());
        ArrayNode rolls = out.putArray("rolls");
        result.rolls().forEach(rolls::add);
        out.put("total", result.total());
        if (rollSource != null) out.set("rollSource", rollSource);
        if (breakdown != null) {
            ArrayNode details = MAPPER.valueToTree(breakdown);
            for (int i = 0; i < breakdownNotes.size(); i++) {
                if (!breakdownNotes.get(i).isEmpty()) {
                    ((ObjectNode)details.get(i)).set("notes", breakdownNotes.get(i));
                }
            }
            tagOptionDetails(details, msg.path("contributions"));
            if (doublingEntry >= 0 && details.get(doublingEntry) instanceof ObjectNode doubling)
                doubling.put(PostedRollEdits.DOUBLING_ENTRY, true);
            if (comboEntry >= 0 && details.get(comboEntry) instanceof ObjectNode combo)
                combo.put(PostedRollEdits.COMBO_ENTRY, true);
            // Task TX3b: this roll's entries are marked, so an unmarked entry is never read as Combo Dice by its label.
            out.put(PostedRollEdits.MARKED_ENTRIES, true);
            out.set("breakdown", details);
        }
        if (helpPool != null) {
            out.set("helpAlly", helpPool);
            HelpAllyRules.refreshPool(out);
        }
        // A v2 chat roll's consequence (task G2c): the line v1's host-rolled feature roll showed under the source's name, with
        // {result} replaced by the total only the host knows.
        if (msg.has("consequence"))
            out.putObject("featureRoll").put("name", rollSource != null ? rollSource.path("name").asText("") : msg.path("label").asText(""))
                    .put("result", result.total())
                    .put("consequence", TextTemplates.format(msg.path("consequence").asText(), Map.of("result", result.total())));
        completeRoll(client, msg, out, to, result);
    }

    /**
     * {@code doublingEntry}: the index of the breakdown entry a doubling feature's doubled part became (-1: none). Task TX2a: the
     * posted roll marks it {@code doubling: true}, which later dice edits read instead of the entry's label. {@code comboEntry}: the
     * index of the Combo Dice entry (-1: none); task TX3b: the posted roll marks it {@code comboDice: true}, which dice edits and
     * removals read instead of its label.
     */
    private record ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes, int doublingEntry,
                                int comboEntry) {
        ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes, int comboEntry) {
            this(result, breakdown, notes, -1, comboEntry);
        }
    }

    /**
     * Task G2e: a roll option's contribution may name its {@code option:} roll tag ({@code option}); the breakdown entry of that
     * contribution (the first untagged entry with its label) keeps it, so after-roll rules can tell which option rolled which die
     * ({@code event.roll.dice[].option}). An invalid tag is ignored, as the field is informational.
     */
    static void tagOptionDetails(ArrayNode details, JsonNode contributions) {
        if (!contributions.isArray()) return;
        for (JsonNode part : contributions) {
            String tag = part.path("option").asText("");
            if (!tag.startsWith("option:") || tag.length() > 600 || tag.contains(",")) continue;
            for (JsonNode detail : details)
                if (detail instanceof ObjectNode node && !node.has("option")
                        && node.path("label").asText().equals(part.path("label").asText("").strip())) {
                    node.put("option", tag);
                    // Task H1: the sides of dice a feature maximized in this tagged entry (each a constant of its expression),
                    // which a repostRoll may remove as dice (RepostedRolls). Kept only when every value is a valid die.
                    JsonNode maximized = part.path("maximized");
                    if (maximized.isArray() && !maximized.isEmpty() && maximized.size() <= 100
                            && java.util.stream.StreamSupport.stream(maximized.spliterator(), false)
                                .allMatch(sides -> sides.isInt() && sides.asInt() >= 2 && sides.asInt() <= 1000))
                        node.set("maximized", maximized.deepCopy());
                    break;
                }
        }
    }

    /**
     * Task TX3b: the doubling marker of a client roll contribution ({@code doublingOption: {label, options}}): the browser sets it on every
     * contribution of a damage roll an option with the explicit doubling flag ({@code outgoingDamage multiplier: 2}) doubled, with
     * the doubling entry's label (the rule's {@code texts.doubled}) and the applied labels of the doubling options. Null when the
     * contribution has none; an invalid one is refused. (Before TX3b the host recognized three doubling features by their labels.)
     */
    private static JsonNode doublingMarker(JsonNode part) {
        JsonNode marker = part.path("doublingOption");
        if (marker.isMissingNode() || marker.isNull()) return null;
        String label = marker.path("label").asText("").strip();
        if (!marker.isObject() || !marker.path("label").isTextual() || label.isEmpty() || label.length() > 120
                || !marker.path("options").isArray() || marker.path("options").size() > 64
                || !java.util.stream.StreamSupport.stream(marker.path("options").spliterator(), false).allMatch(JsonNode::isTextual))
            throw new IllegalArgumentException("Invalid roll contribution");
        return marker;
    }

    /**
     * Task TX3b: the breakdown index of the contribution a damage rule's extra dice go to: the first contribution carrying the
     * marker {@code field} (a combo option's {@code combo} label, a matching-dice option's {@code matchingDice: true}), whatever its
     * value (the option may add a modifier too). Before TX3b the host found it by its label (Combo Strike, Sacred Resonance).
     */
    private static int anchorIndex(JsonNode msg, List<DiceRoller.Detail> breakdown, String field) {
        JsonNode parts = msg.path("contributions");
        for (int i = 0; i < parts.size() && i < breakdown.size(); i++) {
            JsonNode marker = parts.get(i).path(field);
            if (marker.isMissingNode() || marker.isNull() || marker.isBoolean() && !marker.asBoolean()) continue;
            return i;
        }
        throw new IllegalArgumentException("combo".equals(field) ? "Invalid Combo Die." : "Invalid roll contribution");
    }

    private ResolvedDice resolveDice(JsonNode msg) {
        JsonNode marker = null;
        if (msg.path("expression").asText().matches("^\\(.*\\)\\*2$") && msg.path("contributions").isArray())
            for (JsonNode part : msg.path("contributions")) {
                JsonNode found = doublingMarker(part);
                if (found != null && marker == null) marker = found;
            }
        if (marker != null) {
            String label = marker.path("label").asText().strip();
            java.util.Set<String> options = new java.util.HashSet<>();
            for (JsonNode part : msg.path("contributions"))
                if (part.path("doublingOption").path("options") instanceof ArrayNode list) list.forEach(option -> options.add(option.asText()));
            java.util.function.Predicate<JsonNode> isDoublingLabel = node -> options.contains(node.path("label").asText());
            JsonNode doublingSource = null;
            for (JsonNode part : msg.path("contributions"))
                if (isDoublingLabel.test(part) && part.hasNonNull("rollSource"))
                    doublingSource = rollSource(part);
            ObjectNode base = msg.deepCopy();
            base.put("expression", msg.path("expression").asText().replaceFirst("^\\((.*)\\)\\*2$", "$1"));
            ArrayNode contributions = (ArrayNode) base.path("contributions");
            for (int i = contributions.size() - 1; i >= 0; i--) {
                JsonNode part = contributions.get(i);
                String expression = part.path("expression").asText();
                if (!expression.matches("^\\(.*\\)\\*2$"))
                    throw new IllegalArgumentException(label + " must double every damage contribution.");
                String single = expression.replaceFirst("^\\((.*)\\)\\*2$", "$1");
                if ("0".equals(single) && isDoublingLabel.test(part)) {
                    contributions.remove(i);
                    continue;
                }
                ((ObjectNode) part).put("expression", single);
                ((ObjectNode) part).remove("doublingOption");
                if (part.path("notes") instanceof ArrayNode notes)
                    for (int j = notes.size() - 1; j >= 0; j--)
                        if (isDoublingLabel.test(notes.get(j))) notes.remove(j);
            }
            ResolvedDice resolved = resolveDice(base);
            List<DiceRoller.Detail> details = resolved.breakdown() == null
                    ? new ArrayList<>(List.of(new DiceRoller.Detail("Damage", resolved.result().expression(),
                    resolved.result().rolls(), resolved.result().total()))) : new ArrayList<>(resolved.breakdown());
            details.add(new DiceRoller.Detail(label, String.valueOf(resolved.result().total()), List.of(), resolved.result().total(), doublingSource));
            List<ArrayNode> notes = new ArrayList<>(resolved.notes());
            while (notes.size() < details.size()) notes.add(MAPPER.createArrayNode());
            notes.getLast().addObject().put("label", label).put("impact", TextCatalog.sharedText("damage.note.doubledTotal"));
            return new ResolvedDice(new DiceRoller.Result("(" + resolved.result().expression() + ")*2", resolved.result().rolls(),
                    Math.multiplyExact(resolved.result().total(), 2)), details, notes, details.size() - 1, resolved.comboEntry());
        }
        DiceRoller.Result result = DiceRoller.roll(msg.path("expression").asText(""), config.maxDice(), diceRandom);
        List<DiceRoller.Detail> breakdown = null;
        DiceRoller.Detail comboMarker = null;
        List<ArrayNode> breakdownNotes = new ArrayList<>();
            if (msg.has("damageRules")) {
                if (!msg.path("damageRules").isObject() || !List.of(msg.path("source").asText("").split(",")).contains("damage")
                        || "duality".equals(msg.path("kind").asText()))
                    throw new IllegalArgumentException("Brawler dice rules apply only to damage rolls.");
                if (msg.path("damageRules").path("maximumOnes").asBoolean()) result = DiceRoller.maximumOnes(result, config.maxDice());
                if (msg.path("damageRules").has("rerollBelow")) {
                    JsonNode threshold = msg.path("damageRules").path("rerollBelow");
                    if (!threshold.isInt()) throw new IllegalArgumentException("Invalid reroll threshold.");
                    result = DiceRoller.rerollBelow(result, threshold.asInt(), config.maxDice(), diceRandom);
                }
                JsonNode weaponRules = msg.path("damageRules").path("weaponRules");
                if (!weaponRules.isMissingNode() && (!weaponRules.isObject()
                        || weaponRules.has("onesAs") && !weaponRules.path("onesAs").isInt()
                        || weaponRules.has("onesBonus") && (!weaponRules.path("onesBonus").isInt()
                            || weaponRules.path("onesBonus").asInt() < 2 || weaponRules.path("onesBonus").asInt() > 100)
                        || weaponRules.has("explode") && !List.of("once", "repeat").contains(weaponRules.path("explode").asText())
                        || weaponRules.path("label").asText().length() > 60))
                    throw new IllegalArgumentException("Invalid weapon damage rules.");
                rollSource(weaponRules);
                if (weaponRules.has("onesAs")) result = DiceRoller.onesAs(result, weaponRules.path("onesAs").asInt(), config.maxDice());
            }
            if (msg.has("contributions")) {
                JsonNode sources = msg.path("contributions");
                if (!sources.isArray() || sources.isEmpty() || sources.size() > 64) {
                    throw new IllegalArgumentException("Roll contributions must contain 1 to 64 sources");
                }
                List<DiceRoller.Contribution> contributions = new ArrayList<>();
                for (JsonNode source : sources) {
                    String name = source.path("label").asText("").strip();
                    String expression = source.path("expression").asText("");
                    if (name.isEmpty() || name.length() > 120 || expression.length() > 100) {
                        throw new IllegalArgumentException("Invalid roll contribution");
                    }
                    contributions.add(new DiceRoller.Contribution(name, expression));
                    rollSource(source);
                    ArrayNode notes = MAPPER.createArrayNode();
                    if (source.has("notes")) {
                        if (!source.path("notes").isArray() || source.path("notes").size() > 64) {
                            throw new IllegalArgumentException("Invalid roll source notes");
                        }
                        for (JsonNode note : source.path("notes")) {
                            String noteLabel = note.path("label").asText("").strip();
                            String impact = note.path("impact").asText("").strip();
                            if (noteLabel.isEmpty() || noteLabel.length() > 120 || impact.isEmpty() || impact.length() > 120) {
                                throw new IllegalArgumentException("Invalid roll source note");
                            }
                            notes.addObject().put("label", noteLabel).put("impact", impact);
                        }
                    }
                    breakdownNotes.add(notes);
                }
                breakdown = DiceRoller.breakdown(result, contributions, config.maxDice());
                for (int i = 0; i < breakdown.size(); i++) {
                    DiceRoller.Detail detail = breakdown.get(i);
                    breakdown.set(i, new DiceRoller.Detail(detail.label(), detail.expression(), detail.rolls(),
                            detail.total(), rollSource(sources.get(i))));
                }
                // Task TX3c: the notes are labelled by the sources the browser names (the damage rules step's label, the reroll
                // option's name); a request without a label gets no note.
                String maximumOnesLabel = noteLabel(msg.path("damageRules").path("maximumOnesLabel"));
                if (msg.path("damageRules").path("maximumOnes").asBoolean() && !breakdownNotes.isEmpty() && maximumOnesLabel != null)
                    breakdownNotes.getFirst().addObject().put("label", maximumOnesLabel).put("impact", TextCatalog.sharedText("damage.note.maximumOnes"));
                String rerollBelowLabel = noteLabel(msg.path("damageRules").path("rerollBelowLabel"));
                if (msg.path("damageRules").has("rerollBelow") && !breakdownNotes.isEmpty() && rerollBelowLabel != null)
                    breakdownNotes.getFirst().addObject().put("label", rerollBelowLabel).put("impact", TextCatalog.sharedText("damage.note.rerollBelow",
                            Map.of("amount", msg.path("damageRules").path("rerollBelow").asInt())));
                JsonNode onesRule = msg.path("damageRules").path("weaponRules");
                if (onesRule.has("onesAs") && !breakdownNotes.isEmpty())
                    breakdownNotes.getFirst().addObject().put("label", onesRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : onesRule.path("label").asText())
                            .put("impact", TextCatalog.sharedText("damage.note.onesAs", Map.of("amount", onesRule.path("onesAs").asInt())));
            }
            String matchingExpression = result.expression();
            JsonNode onesBonusRule = msg.path("damageRules").path("weaponRules");
            int onesBonusDice = onesBonusRule.has("onesBonus") ? DiceRoller.countOnes(result, config.maxDice()) : 0;
            JsonNode explodeRule = msg.path("damageRules").path("weaponRules");
            if (explodeRule.has("explode")) {
                boolean repeat = "repeat".equals(explodeRule.path("explode").asText());
                List<int[]> extraDice = DiceRoller.explode(result, repeat, config.maxDice(), diceRandom);
                if (!extraDice.isEmpty()) {
                    int extra = extraDice.stream().mapToInt(die -> die[1]).sum();
                    // Task TX3c: the weapon rule's label the browser sends; an old request without one gets the generic name, not an entry's.
                    String label = explodeRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : explodeRule.path("label").asText();
                    if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                    StringBuilder expression = new StringBuilder();
                    for (int i = 0; i < extraDice.size(); ) {
                        int sides = extraDice.get(i)[0], run = 0;
                        while (i < extraDice.size() && extraDice.get(i)[0] == sides) { run++; i++; }
                        expression.append(expression.isEmpty() ? "" : "+").append(run).append("d").append(sides);
                    }
                    List<Integer> faces = extraDice.stream().map(die -> die[1]).toList();
                    breakdown.add(new DiceRoller.Detail(TextCatalog.sharedText("roll.breakdown.extraDice", Map.of("label", label)), expression.toString(), faces, extra,
                            explodeRule.hasNonNull("rollSource") ? rollSource(explodeRule) : breakdown.getFirst().rollSource()));
                    while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                    breakdownNotes.get(breakdown.size() - 1).addObject().put("label", label)
                            .put("impact", TextCatalog.sharedText(repeat ? "damage.note.explodeRepeat" : "damage.note.explodeOnce"));
                    List<Integer> all = new ArrayList<>(result.rolls());
                    all.addAll(faces);
                    result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
                }
            }
            if (onesBonusDice > 0) {
                int sides = onesBonusRule.path("onesBonus").asInt();
                if (result.rolls().size() + onesBonusDice > config.maxDice())
                    throw new IllegalArgumentException(TextCatalog.sharedText("damage.error.extraDiceLimit"));
                List<Integer> faces = new ArrayList<>();
                for (int i = 0; i < onesBonusDice; i++) faces.add(diceRandom.nextInt(sides) + 1);
                int extra = faces.stream().mapToInt(Integer::intValue).sum();
                String label = onesBonusRule.path("label").asText("").isBlank() ? TextCatalog.sharedText("damage.note.weaponFeature") : onesBonusRule.path("label").asText();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                breakdown.add(new DiceRoller.Detail(TextCatalog.sharedText("roll.breakdown.extraDice", Map.of("label", label)), onesBonusDice + "d" + sides, faces, extra,
                        onesBonusRule.hasNonNull("rollSource") ? rollSource(onesBonusRule) : breakdown.getFirst().rollSource()));
                while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                breakdownNotes.get(breakdown.size() - 1).addObject().put("label", label)
                        .put("impact", TextCatalog.sharedText("damage.note.onesBonus", Map.of("sides", sides)));
                List<Integer> all = new ArrayList<>(result.rolls());
                all.addAll(faces);
                result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
            }
            // Task TX3b: the matching-dice option's own contribution, found before the Combo Dice move entries.
            DiceRoller.Detail matchingAnchor = msg.path("damageRules").path("matchingDice").asBoolean() && breakdown != null
                    ? breakdown.get(anchorIndex(msg, breakdown, "matchingDice")) : null;
            if (msg.path("damageRules").has("comboDie")) {
                JsonNode die = msg.path("damageRules").path("comboDie");
                if (!die.isInt()) throw new IllegalArgumentException("Invalid Combo Die.");
                List<Integer> combo = DiceRoller.combo(die.asInt(), config.maxDice() - result.rolls().size(), diceRandom);
                int extra = combo.stream().mapToInt(Integer::intValue).sum();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                // Task TX3b: the combo option's own contribution (its `combo` label, the rule's texts.combo) is where the Combo Dice go.
                int comboIndex = anchorIndex(msg, breakdown, "combo");
                String comboLabel = msg.path("contributions").path(comboIndex).path("combo").asText("").strip();
                if (comboLabel.isEmpty() || comboLabel.length() > 120) throw new IllegalArgumentException("Invalid Combo Die.");
                DiceRoller.Detail comboDetail = new DiceRoller.Detail(comboLabel,
                        combo.size() + "d" + die.asInt(), combo, extra, breakdown.get(comboIndex).rollSource());
                comboMarker = comboDetail;
                ArrayNode comboNotes = MAPPER.createArrayNode();
                // A plain zero contribution becomes the Combo Dice entry; one with its own value stays beside it.
                DiceRoller.Detail anchor = breakdown.get(comboIndex);
                if (anchor.total() == 0 && anchor.rolls().isEmpty() && "0".equals(anchor.expression().strip())) {
                    breakdown.remove(comboIndex);
                    if (comboIndex < breakdownNotes.size()) comboNotes = breakdownNotes.remove(comboIndex);
                }
                while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                breakdown.add(comboDetail);
                breakdownNotes.add(comboNotes);
                List<Integer> all = new ArrayList<>(result.rolls());
                all.addAll(combo);
                result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
            }
            if (msg.path("damageRules").path("matchingDice").asBoolean()) {
                List<Integer> bonuses = DiceRoller.matchingDiceBonuses(
                        new DiceRoller.Result(matchingExpression, result.rolls(), result.total()), config.maxDice());
                int extra = bonuses.stream().mapToInt(Integer::intValue).sum();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(
                        new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                // Task TX3b: the matching-dice option's own contribution (`matchingDice: true`) shows the bonus, under its label.
                if (matchingAnchor == null) throw new IllegalArgumentException("Invalid roll contribution");
                int resonanceIndex = -1;
                for (int i = 0; i < breakdown.size(); i++) if (breakdown.get(i) == matchingAnchor) resonanceIndex = i;
                if (resonanceIndex < 0) throw new IllegalArgumentException("Invalid roll contribution");
                DiceRoller.Detail detail = breakdown.get(resonanceIndex);
                // A plain zero contribution shows the bonus; one with its own value adds it.
                boolean plain = detail.total() == 0 && detail.rolls().isEmpty() && "0".equals(detail.expression().strip());
                breakdown.set(resonanceIndex, plain ? new DiceRoller.Detail(detail.label(), String.valueOf(extra), List.of(), extra, detail.rollSource())
                        : new DiceRoller.Detail(detail.label(), detail.expression() + "+" + extra, detail.rolls(),
                                Math.addExact(detail.total(), extra), detail.rollSource()));
                while (breakdownNotes.size() <= resonanceIndex) breakdownNotes.add(MAPPER.createArrayNode());
                breakdownNotes.get(resonanceIndex).addObject().put("label", TextCatalog.sharedText("damage.note.matchedLabel"))
                        .put("impact", TextCatalog.sharedText("damage.note.matched", Map.of("amount", extra)));
                result = new DiceRoller.Result(result.expression(), result.rolls(), result.total() + extra);
            }
        if (breakdown != null) {
            while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
            for (int i = breakdown.size() - 1; i > 0; i--) {
                DiceRoller.Detail previous = breakdown.get(i - 1), current = breakdown.get(i);
                if (!previous.label().equals(current.label())
                        || !java.util.Objects.equals(previous.rollSource(), current.rollSource())) continue;
                List<Integer> faces = new ArrayList<>(previous.rolls());
                faces.addAll(current.rolls());
                String expression = previous.expression() + (current.expression().startsWith("-") ? "" : "+")
                        + current.expression().replaceFirst("^\\+", "");
                breakdown.set(i - 1, new DiceRoller.Detail(previous.label(), expression, faces,
                        Math.addExact(previous.total(), current.total()), previous.rollSource()));
                breakdown.remove(i);
                breakdownNotes.get(i - 1).addAll(breakdownNotes.get(i));
                breakdownNotes.remove(i);
            }
        }
        int comboEntry = -1;
        if (breakdown != null && comboMarker != null)
            for (int i = 0; i < breakdown.size(); i++) if (breakdown.get(i) == comboMarker) comboEntry = i;
        return new ResolvedDice(result, breakdown, breakdownNotes, comboEntry);
    }

    /** Task TX3c: a breakdown note label a damage request names (as a roll source note's label: 1 to 120 characters), or null. */
    private static String noteLabel(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return null;
        String label = value.isTextual() ? value.asText().strip() : "";
        if (label.isEmpty() || label.length() > 120) throw new IllegalArgumentException("Invalid roll source note");
        return label;
    }

    private void completeRoll(Client client, JsonNode msg, ObjectNode out, String to, DiceRoller.Result result) {
        String invisibilityRef = invisibilityRollRef(client, msg);
        String label = msg.path("label").asText("").strip();
        if (!label.isEmpty()) {
            out.put("label", label.length() > 80 ? label.substring(0, 80) : label);
        }
        // Opaque hints that let the roller's own client attach buttons (Damage, rerolls) to the chat card.
        for (String hint : new String[]{"ref", "actorId", "source", "weapon"}) {
            String value = msg.path(hint).asText("").strip();
            if (!value.isEmpty()) {
                int maxLength = "source".equals(hint) ? 4096 : 80;
                out.put(hint, value.length() > maxLength ? value.substring(0, maxLength) : value);
            }
        }
        if ("duality".equals(msg.path("kind").asText("")) && result.expression().matches("^(?:2d12|1d(?:12|20)\\+1d(?:12|20))(?:[+-](?:\\d*d\\d+|\\d+))*$")) {
            out.put("kind", "duality");
            if (!List.of(out.path("source").asText("").split(",")).contains("reaction"))
                out.put("rewardClaimed", false);
            if (msg.path("difficulty").isInt()) {
                out.put("difficulty", msg.path("difficulty").asInt());
            }
        }
        try {
            // The roller's sheet-derived roll identity, which other characters' after-roll triggers read (automation v2, G2b).
            Campaign.Actor roller = campaign == null ? null : campaign.actor(out.path("actorId").asText(""));
            String stored = roller == null || !client.playerId.equals(roller.getOwnerId()) ? null
                    : store.loadSheet(campaign.getId(), roller.getId());
            if (stored != null) out.set("rollIdentity", RollIdentity.derive(hydrateSheet(roller.getId(), stored), out, CharacterSheetRules.disabledActors(campaign), campaign.getFear()));
        } catch (IOException | IllegalArgumentException e) {
            // An unreadable catalog file fails hydration with IllegalArgumentException (task R2); the roll is not posted.
            sendTo(client.ctx, error("Could not read the character sheet for this roll: " + e.getMessage()));
            return;
        }
        sessionRolls.add(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
        try {
            boolean persisted = applyAutomaticFeatureTriggers(client, out);
            if (persisted && invisibilityRef != null) invisibilityRolls.put(invisibilityRef, out.deepCopy());
            deliver(out, to, !persisted);
        } catch (IOException | IllegalArgumentException e) {
            sessionRolls.remove(rollKey(out.path("id").asLong(), out.path("ts").asLong()));
            sendTo(client.ctx, error("Could not apply the automatic feature: " + e.getMessage()));
        }
    }

    /**
     * The host's part of a posted roll (task M3: v2 only): the v2 effect lifecycle's events of the roll (task G3a), a reloading
     * weapon's check, and the spend of a v2 Invisibility token is left to the roll's batch. The v1 parts (DM effect uses, chat
     * benefits and host-paid action rolls of card actions, automatic rest uses, automatic feature triggers, {@code expendOn},
     * Spellcast success steps and v1 effect ends) are gone; a roll that names a source still in v1 form fails visibly
     * ({@link #requireCurrentTags}).
     */
    private synchronized boolean applyAutomaticFeatureTriggers(Client client, ObjectNode roll) throws IOException {
        Campaign.Actor actor = campaign.actor(roll.path("actorId").asText());
        if (actor == null || !client.playerId.equals(actor.getOwnerId())) return false;
        ObjectNode sheet = storedSheet(actor.getId());
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        requireCurrentTags(sheet, tags);
        boolean changed = false;
        if ("duality".equals(roll.path("kind").asText())) changed = applyReloading(sheet, roll);
        // Task G3a: the v2 effect lifecycle's attack.made, action.used and damage.dealt events of this roll (on a damage or plain
        // roll, damage.dealt ends an effect once the damage roll was sent). The roll is not in chat yet; nothing waits on a host
        // round trip.
        HostEffectLifecycle.Outcome lifecycle = HostEffectLifecycle.afterRoll(sheet, actor.getId(), roll, campaign);
        changed |= lifecycle.changed();
        if (!lifecycle.lines().isEmpty()) {
            roll.putObject("featureRoll").put("name", "Card automation").put("result", roll.path("total").asInt())
                    .put("consequence", String.join(" ", lifecycle.lines()));
            changed = true;
        }
        if (!changed) return false;
        Map<String, ObjectNode> changedSheets = new java.util.LinkedHashMap<>();
        changedSheets.put(actor.getId(), sheet);
        commitFeatureSheets(changedSheets, roll, true);
        sendFeatureState(actor, sheet);
        return true;
    }

    /**
     * Task M3: refuses a roll whose tags name a source of the roller that is still in v1 form (a feature, card or spell key, a
     * card action's {@code featureAction:} tag, or a v1 effect's {@code option:effect:} tag), with that source's problem. The host
     * no longer runs any of their v1 roll automation, so the roll is not posted as if it had none.
     */
    private void requireCurrentTags(ObjectNode sheet, List<String> tags) {
        for (String tag : tags) {
            String key = tag.startsWith("featureAction:") && tag.lastIndexOf(':') > "featureAction:".length()
                    ? tag.substring("featureAction:".length(), tag.lastIndexOf(':')) : tag;
            if (key.startsWith("option:effect:")) {
                String id = key.substring("option:effect:".length()).split(":", 2)[0];
                for (JsonNode effect : sheet.path("effects"))
                    if (id.equals(effect.path("id").asText()) && !effect.has("key") && !SourceAutomation.of(effect.path("automation")).isV2())
                        throw new IllegalArgumentException(SourceAutomation.legacyProblem(effect.path("name").asText("")));
                continue;
            }
            if (!key.startsWith("feat:") && !key.startsWith("card:")) continue;
            JsonNode source;
            try {
                source = featureSource(sheet, key);
            } catch (IllegalArgumentException missing) {
                continue; // a card or feature the roller does not hold (a catalog spell named by its book)
            }
            String name = source.path("name").asText("");
            sourceAutomation(key, name, source.path("automation")).requireCurrent(name);
        }
    }

    /**
     * v1 expendOn's check: a die of the option's own breakdown entry (by its contribution label) shows the face. The v2 conversion
     * (task G2e) is compared with this check on shared cases (expend-parity.json).
     */
    static boolean optionDieShows(JsonNode roll, String label, int face) {
        for (JsonNode detail : roll.path("breakdown"))
            if (label.equals(detail.path("label").asText()))
                for (JsonNode value : detail.path("rolls")) if (value.asInt() == face) return true;
        return false;
    }

    /** Mirrors the browser's roll-option contribution label: source and option names without adjacent duplicates. */
    static String optionContributionLabel(String source, String option) {
        String label;
        if (option.isBlank() || option.equals(source)) label = source;
        else if (option.startsWith(source + " (") || option.startsWith(source + ":") || option.startsWith(source + " - ")) label = option;
        else label = source + " - " + option;
        return label.length() > 120 ? label.substring(0, 120) : label;
    }

    /**
     * HP/Stress capacity from v1 {@code hpSlots}/{@code stressSlots} effect modifiers and, since task K6, the v2 slot grants of
     * the sheet's sources ({@code grant} of {@code hp}/{@code stress}, as the browser folds them), read through the stat fold.
     */
    private void reconcileCapacity(ObjectNode sheet) {
        dmmt.online.automation.PassiveStatFold fold = weaponFold(sheet);
        DmCustomEffects.reconcileCapacity(sheet, kind -> (int) fold.total(List.of(kind)));
    }

    /** The sheet's passive fold (v2 passive operations of its runnable sources), for host reads of converted weapon fields. */
    private dmmt.online.automation.PassiveStatFold weaponFold(JsonNode sheet) {
        return CharacterSheetRules.lifecycleFold(sheet, campaign.getFear(), CharacterSheetRules.disabledActors(campaign));
    }

    /**
     * The Unloaded effect a failed Reloading check puts on the sheet (task M2): a v2 effect instance whose action rule "Reload"
     * marks a Stress and ends it. {@code unloadedWeapon} is host-written instance data (never authored) that both attack
     * blockers read by weapon name, as they read {@code manualChanges} or {@code sourceKey}.
     */
    static ObjectNode unloadedEffect(String weaponName) {
        // Task TX3c: the effect's name, text and Reload label are shared texts (every reloading weapon words them alike).
        Map<String, String> weapon = Map.of("weapon", weaponName);
        String effectName = TextCatalog.sharedText("effect.unloaded.name", weapon);
        ObjectNode effect = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        effect.put("id", "reload-" + java.util.UUID.randomUUID()).put("key", effectName).put("name", effectName)
                .put("kind", "debuff").put("stacking", "replaceKey")
                .put("text", TextCatalog.sharedText("effect.unloaded.text", weapon));
        ObjectNode rule = effect.putObject("automation").putArray("rules").addObject();
        rule.put("id", "action-reload").put("label", TextCatalog.sharedText("effect.unloaded.reload"));
        rule.putObject("trigger").put("type", "action");
        ArrayNode steps = rule.putArray("steps");
        ObjectNode spend = steps.addObject().put("type", "spend");
        spend.putObject("resource").put("track", "stress");
        spend.put("amount", 1);
        steps.addObject().put("type", "removeEffect").put("self", true);
        effect.put("until", "manual").put("unloadedWeapon", weaponName).put("source", weaponName);
        // Task TX3a: the Reload button and its report title, as they were shown.
        dmmt.online.automation.RuleTexts.fillEffect(effect);
        return effect;
    }

    private boolean applyReloading(ObjectNode sheet, ObjectNode roll) {
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        String weaponName = roll.path("weapon").asText("");
        if (!tags.contains("attack") || tags.contains("reroll") || weaponName.isBlank()) return false;
        JsonNode weapon = null;
        for (JsonNode candidate : sheet.path("activeWeapons"))
            if (weaponName.equals(candidate.path("name").asText())) weapon = candidate;
        if (weapon == null) return false;
        // Task R2: reloading through the P4 accessor (v1 reloading, or the weapon's v2 passive reloading step).
        HostWeaponRules.Reloading reloading = HostWeaponRules.reloading(
                sourceAutomation("weapon:" + weaponName, weaponName, weapon.path("automation")), weapon, weaponFold(sheet));
        if (reloading == null) return false;
        for (JsonNode effect : sheet.path("effects"))
            if (weaponName.equals(effect.path("unloadedWeapon").asText()))
                throw new IllegalArgumentException(TextCatalog.sharedText("blocked.unloaded", Map.of("weapon", weaponName)));
        DiceRoller.Result check = DiceRoller.roll(reloading.dice(), config.maxDice(), diceRandom);
        int fail = reloading.fail();
        String die = reloading.dice().replaceFirst("^1d", "d");
        // Task TX3c: the check's lines are shared texts.
        Map<String, Object> vars = Map.of("dice", die, "result", check.total(), "weapon", weaponName);
        String consequence;
        if (check.total() == fail) {
            sheet.withArray("effects").add(unloadedEffect(weaponName));
            sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
            consequence = TextCatalog.sharedText("roll.reloading.unloaded", vars);
        } else consequence = TextCatalog.sharedText("roll.reloading.loaded", vars);
        JsonNode existing = roll.path("featureRoll");
        if (existing.isObject())
            ((ObjectNode) existing).put("consequence", existing.path("consequence").asText() + " " + consequence);
        else roll.putObject("featureRoll").put("name", TextCatalog.sharedText("roll.reloading.name")).put("result", check.total()).put("consequence", consequence);
        return true;
    }

    private String invisibilityRollRef(Client client, JsonNode request) {
        if (!request.path("source").asText().contains("option:effect:")) return null;
        String ref = request.path("ref").asText();
        if (ref.isBlank() || ref.length() > 80) return null;
        return sessionId + ":" + client.playerId + ":" + request.path("actorId").asText() + ":" + ref;
    }

    private JsonNode catalogDomainCard(String name) throws IOException {
        if (host.compendiumDirectory() == null) return null;
        return catalogs().card(name);
    }

    private ObjectNode rollSource(JsonNode msg) {
        // The host's own roll breakdown writes an absent source as null, which a repeat of that roll sends back.
        if (!msg.hasNonNull("rollSource")) return null;
        JsonNode source = msg.path("rollSource");
        if (!source.isObject()) throw new IllegalArgumentException("Invalid roll source description");
        ObjectNode out = MAPPER.createObjectNode();
        for (String field : new String[]{"name", "text", "source"}) {
            JsonNode value = source.path(field);
            int limit = "text".equals(field) ? 16_000 : 240;
            if (!value.isTextual() || value.asText().length() > limit
                    || ("name".equals(field) && value.asText().isBlank())) {
                throw new IllegalArgumentException("Invalid roll source " + field + " (maximum " + limit + " characters)");
            }
            out.put(field, value.asText());
        }
        return out;
    }

    private ObjectNode chatMessage(String fromId, String from, String toId, String text) {
        ObjectNode out = MAPPER.createObjectNode();
        synchronized (this) {
            out.put("id", ++chatId);
        }
        out.put("type", "chat").put("ts", System.currentTimeMillis());
        out.put("fromId", fromId).put("from", chatName(fromId, from));
        putChatArtwork(out, fromId);
        putRecipient(out, toId);
        out.put("text", text);
        return out;
    }

    /** Sends a chat/roll message to everyone, or only to the sender and the addressee for whispers. */
    private void deliver(ObjectNode message, String toId) {
        deliver(message, toId, true);
    }

    private synchronized void deliver(ObjectNode message, String toId, boolean persist) {
        Campaign c = campaign;
        if (c != null && persist) {
            store.appendHistory(c.getId(), message);
        }
        String json = playerView(message).toString();
        String fromId = message.path("fromId").asText();
        if (toId == null || toId.isEmpty()) {
            broadcast(json);
        } else {
            for (Client client : clients.values()) {
                if (client.playerId.equals(toId) || client.playerId.equals(fromId)) {
                    sendTo(client.ctx, json);
                }
            }
        }
        if (toId == null || toId.isEmpty() || "dm".equals(toId) || "dm".equals(fromId)) {
            toDm(message);
        }
    }

    // ---- DM chat page (task DC2, docs/dm-chat/protocol.md) ----

    /**
     * Everything the DM's chat receives: the native panel through {@link Host#dmMessage} and the DM chat pages, which get the
     * same events unmasked ({@code secretReal} kept). A {@code chatUpdate} of a player-to-player whisper is not sent to the pages.
     */
    private void toDm(JsonNode message) {
        host.dmMessage(message);
        if (dmChatClients.isEmpty()) return;
        if ("chatUpdate".equals(message.path("type").asText()) && !dmMaySee(message.path("message"))) return;
        sendToDmChat(message.toString());
    }

    private static boolean dmMaySee(JsonNode entry) {
        String to = entry.path("toId").asText("");
        return to.isEmpty() || "dm".equals(to) || "dm".equals(entry.path("fromId").asText());
    }

    private void sendToDmChat(String json) {
        for (DmChatClient chat : dmChatClients.values()) sendTo(chat.ctx(), json);
    }

    private void onDmChatConnect(io.javalin.websocket.WsConnectContext ctx) {
        String address = ctx.session.getRemoteAddress() instanceof java.net.InetSocketAddress remote
                ? remote.getAddress().getHostAddress() : "";
        String token = ctx.queryParam("dm-chat");
        Campaign c = campaign;
        if (c == null || !dmChatAuthorized(address, token)) {
            ctx.closeSession(1008, "DM chat access denied");
            return;
        }
        ctx.session.setIdleTimeout(java.time.Duration.ofMinutes(10));
        dmChatClients.put(ctx.sessionId(), new DmChatClient(ctx, token));
        ObjectNode hello = MAPPER.createObjectNode().put("type", "dmChatHello").put("protocol", OnlineProtocol.VERSION);
        hello.put("serverTime", System.currentTimeMillis()).put("sessionId", sessionId).put("sessionName", config.sessionName());
        hello.put("campaignId", c.getId()).put("campaignName", c.getName()).put("dmColor", c.getDmColor());
        hello.put("historyLimit", DM_CHAT_HISTORY);
        sendTo(ctx, hello.toString());
        ObjectNode roster = MAPPER.createObjectNode().put("type", "roster").put("dmColor", c.getDmColor());
        roster.set("players", MAPPER.valueToTree(roster()));
        sendTo(ctx, roster.toString());
        sendTo(ctx, dmChatHistoryJson());
    }

    /** The DM's history (as {@link #dmHistory}: {@code dmActions}, {@code secretReal}) with each portrait registered under /a/. */
    private String dmChatHistoryJson() {
        ObjectNode out = MAPPER.createObjectNode().put("type", "dmHistory");
        ArrayNode messages = out.putArray("messages");
        for (JsonNode entry : dmHistory(DM_CHAT_HISTORY)) {
            registerChatArtwork(entry);
            messages.add(entry);
        }
        return out.toString();
    }

    private void onDmChatMessage(DmChatClient chat, String text) throws IOException {
        String current = dmChatToken;
        if (current == null || !java.security.MessageDigest.isEqual(current.getBytes(StandardCharsets.UTF_8),
                chat.token().getBytes(StandardCharsets.UTF_8))) {
            dmChatClients.remove(chat.ctx().sessionId());
            closeAfterFlush(chat.ctx(), 1008, "The DM chat session has expired.");
            return;
        }
        if (text.length() > config.maxMessageBytes()) {
            sendTo(chat.ctx(), error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        String type = msg.path("type").asText("");
        switch (type) {
            case "clockSync" -> {
                ObjectNode out = MAPPER.createObjectNode();
                out.put("type", "clockSync");
                out.set("id", msg.path("id"));
                out.set("clientSent", msg.path("clientSent"));
                out.put("serverTime", System.currentTimeMillis());
                sendTo(chat.ctx(), out.toString());
            }
            case "pong" -> { }
            case "dmChat", "dmEmote", "dmRoll", "dmReaction", "dmGold", "dmDelete" -> {
                String failure;
                try {
                    failure = dmChatCommand(type, msg);
                } catch (IllegalArgumentException e) {
                    failure = e.getMessage();
                }
                ObjectNode result = MAPPER.createObjectNode().put("type", "dmResult");
                JsonNode reqId = msg.get("reqId");
                if (reqId != null && (reqId.isTextual() && reqId.asText().length() <= 64 || reqId.isIntegralNumber()))
                    result.set("reqId", reqId);
                result.put("command", type).put("ok", failure == null);
                if (failure != null) result.put("error", failure);
                sendTo(chat.ctx(), result.toString());
            }
            default -> sendTo(chat.ctx(), error("The DM chat page cannot send this message."));
        }
    }

    private static final List<String> REACTION_TRAITS = List.of("Strength", "Agility", "Finesse", "Instinct", "Presence", "Knowledge");

    /** Runs a DM chat page command through the same DM methods as the native chat; returns an error message or {@code null}. */
    private String dmChatCommand(String type, JsonNode msg) {
        if (campaign == null) return "No online session is running.";
        return switch (type) {
            case "dmChat" -> {
                String text = dmChatText(msg, "text");
                if (text.isBlank()) yield "Enter a message first.";
                dmChat(text, dmChatRecipient(msg));
                yield null;
            }
            case "dmEmote" -> dmEmote(dmChatText(msg, "text"), dmChatRecipient(msg));
            case "dmRoll" -> {
                String expression = dmChatText(msg, "expression").strip();
                if (expression.isEmpty()) yield "Enter dice such as 2d6+3 first.";
                if (msg.has("secret") && !msg.get("secret").isBoolean()) yield "Invalid secret roll flag.";
                yield dmRoll(expression, dmChatRecipient(msg), msg.path("secret").asBoolean(false));
            }
            case "dmReaction" -> {
                String trait = dmChatText(msg, "trait").strip();
                String canonical = REACTION_TRAITS.stream().filter(t -> t.equalsIgnoreCase(trait)).findFirst().orElse(null);
                if (canonical == null) yield "Use /reaction followed by Strength, Agility, Finesse, Instinct, Presence or Knowledge.";
                dmReactionPrompt(canonical);
                yield null;
            }
            case "dmGold" -> {
                JsonNode amount = msg.get("amount");
                if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToInt() || amount.asInt() <= 0
                        || amount.asInt() > 999_999_999)
                    yield "Enter a whole amount of gold, such as /gold 500.";
                yield dmOfferGold(amount.asInt(), dmChatRecipient(msg));
            }
            case "dmDelete" -> {
                if (!msg.path("id").isIntegralNumber() || !msg.path("id").canConvertToLong()
                        || !msg.path("ts").isIntegralNumber() || !msg.path("ts").canConvertToLong())
                    yield "Invalid chat message reference.";
                yield dmDeleteMessage(msg.path("id").asLong(), msg.path("ts").asLong());
            }
            default -> "Unknown DM chat command.";
        };
    }

    private static String dmChatText(JsonNode msg, String field) {
        JsonNode value = msg.get(field);
        if (value == null || value.isNull()) return "";
        if (!value.isTextual()) throw new IllegalArgumentException("Invalid " + field + ".");
        return value.asText();
    }

    /** {@code null} for Everyone; otherwise a campaign player with an open player connection (DM sheet windows do not count). */
    private String dmChatRecipient(JsonNode msg) {
        JsonNode raw = msg.get("toId");
        if (raw == null || raw.isNull() || raw.isTextual() && raw.asText().isEmpty()) return null;
        Campaign c = campaign;
        String to = raw.isTextual() ? raw.asText() : "";
        if (to.isEmpty() || "dm".equals(to) || c == null || c.player(to) == null)
            throw new IllegalArgumentException("Whisper recipient not found. Choose another recipient.");
        if (clients.values().stream().noneMatch(client -> client.dmActorId == null && to.equals(client.playerId)))
            throw new IllegalArgumentException("Whisper recipient is offline. Choose another recipient.");
        return to;
    }

    /**
     * Task DC2: an emote in the DM's own name ({@code /em} on the DM chat page), public or whispered, styled like a player's
     * emote ({@code emote:true}; the text starts with "Gamemaster", the name the chat shows for the DM).
     *
     * @return an error message, or {@code null} when the emote was posted
     */
    public String dmEmote(String action, String toPlayerId) {
        if (campaign == null) return "No online session is running.";
        String clipped = action == null ? "" : clip(action);
        if (clipped.isBlank()) return "Use /em followed by an action.";
        String to = toPlayerId == null || toPlayerId.isEmpty() ? null : toPlayerId;
        ObjectNode message = chatMessage("dm", "DM", to, clip("Gamemaster " + clipped));
        message.put("emote", true);
        deliver(message, to);
        return null;
    }

    private static String clip(String text) {
        String trimmed = text.strip();
        return trimmed.length() > MAX_CHAT_CHARS ? trimmed.substring(0, MAX_CHAT_CHARS) : trimmed;
    }

    private void onFogExplored(Client client, JsonNode msg) {
        Campaign c = campaign;
        String mapId = msg.path("mapId").asText("");
        String levelId = msg.path("levelId").asText("");
        if (c == null || !CampaignStore.safeId(mapId) || !CampaignStore.safeId(levelId)) {
            return;
        }
        BitSet cells = decodeBits(msg.path("cells").asText(""));
        if (cells == null || cells.isEmpty()) {
            return;
        }
        try {
            store.mergeFog(c.getId(), client.playerId, mapId, levelId, cells);
        } catch (IOException ignored) {
            // memory is best effort; the client keeps its own copy for the session
        }
    }

    private synchronized void onResync(Client client, long lastSeq) {
        MapChannel channel = channelOf(client);
        if (channel == null) {
            return;
        }
        long seq = channel.seq;
        if (lastSeq == seq) {
            return;
        }
        long first = lastSeq + 1;
        boolean contiguous = lastSeq > 0 && lastSeq < seq && !channel.logSeqs.isEmpty()
                && channel.logSeqs.peekFirst()[0] <= first;
        if (!contiguous) {
            sendTo(client.ctx, snapshotJson(client));
            return;
        }
        Iterator<long[]> s = channel.logSeqs.iterator();
        Iterator<String> j = channel.logJson.iterator();
        while (s.hasNext()) {
            long n = s.next()[0];
            String json = j.next();
            if (n >= first) {
                sendTo(client.ctx, json);
            }
        }
    }

    // ---- helpers ----

    private String error(String message) {
        return MAPPER.createObjectNode().put("type", "error").put("message", message).toString();
    }

    private void broadcast(String json) {
        for (Client client : clients.values()) {
            sendTo(client.ctx, json);
        }
    }

    private void sendTo(WsContext ctx, String json) {
        OnlineOutbox outbox = outbox(ctx);
        if (outbox == null) {
            try {
                ctx.send(json);
            } catch (Exception ignored) {
            }
            return;
        }
        outbox.send(json);
    }

    private void sendLatestTo(WsContext ctx, String key, String json) {
        OnlineOutbox outbox = outbox(ctx);
        if (outbox == null) {
            sendTo(ctx, json);
            return;
        }
        outbox.sendLatest(key, json);
    }

    /** Closes after everything already queued for this connection has been written. */
    private void closeAfterFlush(WsContext ctx, int code, String reason) {
        OnlineOutbox outbox = outbox(ctx);
        if (outbox == null) {
            ctx.closeSession(code, reason);
            return;
        }
        outbox.close(code, reason);
    }

    /** Null while the server is not running; sends then fall back to direct writes. */
    private OnlineOutbox outbox(WsContext ctx) {
        java.util.concurrent.ExecutorService executor = sendExecutor;
        if (executor == null || !ctx.session.isOpen()) return null;
        String id = ctx.sessionId();
        return outboxes.computeIfAbsent(id, key -> new OnlineOutbox(new OnlineOutbox.Sink() {
            @Override
            public void send(String message) {
                ctx.send(message);
            }

            @Override
            public void close(int code, String reason) {
                try {
                    ctx.closeSession(code, reason);
                } catch (RuntimeException ignored) {
                    // already closed
                }
            }
        }, executor, OUTBOX_MAX_MESSAGES, OUTBOX_MAX_BYTES, () -> resyncSnapshot(id)));
    }

    private String resyncSnapshot(String sessionId) {
        synchronized (this) {
            Client client = clients.get(sessionId);
            return client == null || channelOf(client) == null ? null : snapshotJson(client);
        }
    }

    static String encodeBits(BitSet bits) {
        byte[] raw = bits.toByteArray();
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            out.write(buffer, 0, deflater.deflate(buffer));
        }
        deflater.end();
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    static BitSet decodeBits(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return new BitSet();
        }
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(Base64.getDecoder().decode(encoded));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                out.write(buffer, 0, n);
                if (out.size() > MAX_FOG_BYTES) {
                    return null;
                }
            }
            return BitSet.valueOf(out.toByteArray());
        } catch (IllegalArgumentException | DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
    }
}
