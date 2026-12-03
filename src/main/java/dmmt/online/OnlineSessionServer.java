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
        sessionId = java.util.UUID.randomUUID().toString();
        dmSheetGrants.clear();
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
                                    && dmSheetGrant(request.getRemoteAddr(), request.getParameter("dm-sheet")) == null) {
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
        javalin.get("/api/compendium", this::handleCompendiumIndex);
        javalin.get("/api/compendium/{category}", this::handleCompendiumCategory);
        javalin.get("/api/dm/compendium/actors", this::handleDmCompendiumActors);
        javalin.get("/api/dm/catalog/{category}", ctx -> handleCatalogCopy(ctx, false));
        javalin.put("/api/dm/catalog/{category}", ctx -> handleCatalogCopy(ctx, true));
        javalin.post("/api/dm/catalog/{category}/convert", this::handleCatalogCopyConversion);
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

    /** "Customize copy" support: reads a copyable catalog and appends new copies; existing entries are edited as files. */
    private synchronized void handleCatalogCopy(Context ctx, boolean append) {
        if (!requireDmCompendium(ctx)) return;
        ctx.header("Cache-Control", "no-store");
        String category = ctx.pathParam("category");
        try {
            CatalogFiles.Document document;
            if (append) {
                if (ctx.bodyAsBytes().length > CatalogFiles.MAX_BYTES) {
                    json(ctx, 413, errorBody("The customized copy is too large."));
                    return;
                }
                JsonNode request;
                try {
                    request = MAPPER.readTree(ctx.body());
                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    throw new CatalogFiles.Rejected(400, "Invalid copy request JSON.");
                }
                if (request == null || !(request.get("entry") instanceof ObjectNode entry)
                        || !request.path("revision").isTextual())
                    throw new CatalogFiles.Rejected(400, "Specify the new entry and the catalog file revision.");
                if (!request.path("existingId").asText("").isEmpty())
                    throw new CatalogFiles.Rejected(400, "Existing catalog entries cannot be edited in the app. Edit "
                            + category + ".json directly, then reload the compendium.");
                document = CatalogFiles.appendCopy(host.compendiumDirectory(), category,
                        request.path("revision").asText(), entry);
                broadcast(MAPPER.createObjectNode().put("type", "catalogChanged").toString());
            } else document = CatalogFiles.readCopyable(host.compendiumDirectory(), category);
            ObjectNode response = MAPPER.createObjectNode().put("revision", document.revision());
            response.set("file", document.file());
            json(ctx, 200, response);
        } catch (CatalogFiles.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read or atomically update " + category
                    + ".json. Check that the Daggerheart data folder is writable."));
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
            CatalogFiles.CopyConversion result = CatalogFiles.convertCopies(host.compendiumDirectory(), category,
                    request.path("revision").asText(), request.path("conversions"));
            broadcast(MAPPER.createObjectNode().put("type", "catalogChanged").toString());
            ObjectNode response = MAPPER.createObjectNode().put("revision", result.document().revision());
            result.converted().forEach(response.putArray("converted")::add);
            result.refused().forEach(response.putArray("refused")::add);
            json(ctx, 200, response);
        } catch (CatalogFiles.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read or atomically update " + category
                    + ".json. Check that the Daggerheart data folder is writable."));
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
                // Task Z1: a linked grant's item (and v1's talisman) is named after the card that created it, never a copy of it.
                if (!(entry instanceof ObjectNode object) || object.path("custom").asBoolean() || object.has("generated")
                        || object.has("catalog") || object.has(LinkedGrants.ITEM) || object.has("witchTalisman")) continue;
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

    private void refreshCatalogSheet(ObjectNode sheet, JsonNode previous) throws IOException {
        // Task Q2: saved v1 DM effects that convert become their v2 instances in every hydrated copy and in every saved sheet
        // (a compact save patches the raw stored sheet), so the host, the browser (which loads the hydrated sheet) and the DM
        // effect protection always see the same instance. Deterministic and cached; the stored file converges on its next save.
        DmCustomEffects.migrateStored(sheet);
        java.nio.file.Path directory = host.compendiumDirectory();
        if (directory == null || !java.nio.file.Files.isDirectory(directory)) {
            SheetReferences.resolve(sheet, List.of());
            return;
        }
        HostCatalog.Snapshot snapshot = catalogs();
        snapshot.refresh(sheet, previous);
        preferCatalogCopies(sheet, snapshot);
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
        java.nio.file.Path dir = host.compendiumDirectory();
        java.nio.file.Path file = dir == null || !COMPENDIUM_NAME.matcher(category).matches()
                ? null : dir.resolve(category + ".json");
        if (file == null || !java.nio.file.Files.isRegularFile(file))
            throw new IllegalArgumentException("Unknown compendium category.");
        return catalogs().document(category);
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
        if (this.campaign != null && !this.campaign.getId().equals(campaign.getId())) dmSheetGrants.clear();
        this.campaign = campaign;
        sharedCards.clear();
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
        ObjectNode message = chatMessage("dm", "DM", null, trait + " Reaction Roll");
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
        host.dmMessage(deleted);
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
        Client removed = clients.remove(sessionId);
        if (removed != null) {
            if (removed.dmActorId != null) return;
            chatActions.disconnect(sessionId).forEach(host::dmMessage);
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
                        || path.startsWith("/api/compendium") || path.startsWith("/a/") || path.startsWith("/t/"))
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

    private void handleCompendiumCategory(Context ctx) {
        if (!isDmCompendium(ctx) && requirePlayer(ctx) == null) {
            return;
        }
        String name = ctx.pathParam("category");
        java.nio.file.Path dir = host.compendiumDirectory();
        java.nio.file.Path file = dir == null || !COMPENDIUM_NAME.matcher(name).matches() ? null : dir.resolve(name + ".json");
        if (file == null || !java.nio.file.Files.isRegularFile(file)) {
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
            WitchEffects.validateSave(saved, previous);
            InvisibilityEffects.validateSave(saved, previous);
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
     * Task Z5: the spent limited uses of a sheet as v1 Invigoration listed them (`splendorLimitedFeature`: the v1 usage entries and the
     * v2 counters of a rest, scene or session period, with the source's name, the uses spent and their maximum), without the text. A
     * use of a DM-managed effect is left out, so no player learns that effect's name.
     */
    private ArrayNode linkedSpentUses(JsonNode sheet) {
        ArrayNode out = MAPPER.createArrayNode();
        if (!(sheet instanceof ObjectNode node)) return out;
        List<String> keys = new ArrayList<>();
        sheet.path("usage").fieldNames().forEachRemaining(keys::add);
        keys.addAll(SplendorActions.v2CounterKeys(sheet));
        for (String key : keys) {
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
            throw new IllegalArgumentException("Permanent HP can only be marked by Won't Stay Dead in chat.");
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
                if (!retained) throw new IllegalArgumentException("Volatile Toxins HP stays locked until your next rest.");
            }
        }
        if (saved.path("resources").has("death-mask")) {
            int tokens = DeathMoves.integer(saved.path("resources"), "death-mask", 0);
            if (tokens > 4) throw new IllegalArgumentException("Mask tokens must be between zero and four.");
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
     * through the P4 accessor: a v1 copy's {@code automation.deathMove}, or (task RD4) a v2 copy's death-move declaration, which
     * wins over a stored v1 copy as any catalog copy does ({@link DeathMoves#source}; an invalid v2 copy is refused).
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
            boolean undying = deathSources(sheet).stream().anyMatch(s -> "undying".equals(s.kind()));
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
                        "ACTION USED\nDeath move - " + result.title() + "\n" + actor.getName()
                                + "\n• " + actor.getName() + ": " + result.consequence());
            } else {
                ObjectNode source = MAPPER.createObjectNode().put("name", result.title())
                        .put("source", "Death move").put("text", result.consequence());
                message = featureRollMessage(actor, source, actor.getName() + " - " + result.title(), result.dice());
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
     * {@code source}, after ending the card it borrowed before (effects, pools, uses and a v2 card's saved state). Shared by v1's
     * host action and the v2 {@code borrowCard} operation, so both leave the same sheet.
     */
    private void installBorrowedCard(ObjectNode sheet, ObjectNode copycat, Campaign.Actor source, JsonNode catalog) {
        CopycatCards.clear(sheet, copycat);
        ObjectNode embedded = CopycatCards.prepare(catalog, sheet);
        ObjectNode borrowed = copycat.putObject("borrowedCard").put("sourceActorId", source.getId()).put("sourceActorName", source.getName());
        borrowed.set("card", embedded);
        List<JsonNode> copiedSources = new ArrayList<>();
        copiedSources.add(embedded);
        embedded.path("spells").forEach(copiedSources::add);
        // Task R2: v1 resources through the P4 accessor. A v2 copied card's pools need no seeding: the fold reads an absent
        // `Copycat/<card>/<pool>` value as the declaring resource's initial value (PassiveStatFold.poolValue).
        for (JsonNode copiedSource : copiedSources)
            for (JsonNode resource : storedV1(copiedSource.path("automation")).path("resources")) {
                String id = resource.path("id").asText();
                int initial = Math.max(0, featureAmount(resource.path("initial"), sheet));
                sheet.withObject("/resources").put(id, initial);
            }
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

    private void copycatAction(JsonNode request, Campaign.Actor borrower, ObjectNode sheet, String key,
                               JsonNode automation, JsonNode definition) throws IOException {
        if (!"card:Copycat".equals(key) || request.has("roll"))
            throw new IllegalArgumentException("Choose a card using Copycat on your character sheet.");
        JsonNode cardNode = CopycatCards.activeCard(sheet, "Copycat");
        if (!(cardNode instanceof ObjectNode copycat))
            throw new IllegalArgumentException("Copycat must be in your active loadout.");
        Campaign.Actor source = campaign.actor(request.path("copyActorId").asText());
        String name = request.path("copyCardName").asText();
        if (source == null || source.isDisabled() || source.getId().equals(borrower.getId()) || "Copycat".equals(name))
            throw new IllegalArgumentException("Choose a domain card from another actor's active loadout.");
        if (CopycatCards.activeCard(storedSheet(source.getId()), name) == null)
            throw new IllegalArgumentException("The source has vaulted or removed that card. Choose again.");
        JsonNode catalog = catalogDomainCard(name);
        if (catalog == null) throw new IllegalArgumentException("The copied card is no longer in the domain catalog.");
        int hope = CopycatCards.cost(catalog.path("level").asInt());
        applyFeatureCost(sheet, MAPPER.createObjectNode().put("hope", hope));
        // `automation` is the v1 view of the source (handleFeature refuses a v2 source through the P4 accessor).
        JsonNode uses = definition.has("uses") ? definition.path("uses") : automation.path("uses");
        if (!uses.isObject() || uses.path("max").asInt() != 1 || !"longRest".equals(uses.path("per").asText()))
            throw new IllegalArgumentException("Copycat requires its once-per-long-rest catalog limit.");
        useFeatureLimit(sheet, key, uses);
        installBorrowedCard(sheet, copycat, source, catalog);
        String copycatLabel = "Copycat - " + name;
        Map<String, Object> copycatVars = textVars(borrower, copycat, copycatLabel);
        copycatVars.put("amount", hope);
        copycatVars.put("target", source.getName());
        copycatVars.put("item", name);
        List<String> copycatLines = configuredLines(definition, new ArrayList<>(List.of("Spent " + hope
                + " Hope and the once-per-long-rest use. Copied from " + source.getName()
                + "; ends on any rest or when that actor vaults the original card.")), copycatVars);
        ObjectNode report = chatMessage(borrower.getOwnerId(), campaign.player(borrower.getOwnerId()).getName(), null,
                "ACTION USED\n" + configuredTitle(definition, copycatLabel, copycatVars) + "\n" + borrower.getName()
                        + copycatLines.stream().map(line -> "\n• " + line).reduce("", String::concat));
        commitFeatureSheets(Map.of(borrower.getId(), sheet), report, true);
        sendFeatureState(borrower, sheet);
        deliver(report, null, false);
    }

    private void resolveSpecialCardAction(JsonNode request, Campaign.Actor actor, ObjectNode sheet,
                                          JsonNode source, String key, JsonNode automation, JsonNode definition) throws IOException {
        String kind = definition.path("specialAction").asText();
        String expected = switch (kind) {
            case "vitality" -> "Vitality";
            case "massDisguise" -> "Mass Disguise";
            case "nightTerror" -> "Night Terror";
            default -> throw new IllegalArgumentException("Unknown special card action.");
        };
        if (!key.equals("card:" + expected) || request.has("roll")
                || java.util.stream.StreamSupport.stream(sheet.path("loadout").spliterator(), false)
                .noneMatch(card -> expected.equals(card.path("name").asText())))
            throw new IllegalArgumentException("This special card must be in your active loadout.");
        useFeatureLimit(sheet, key, automation.path("uses"));
        SpecialCardActions.Result result = SpecialCardActions.apply(sheet, actor, campaign, kind, request, config.maxDice(), diceRandom);
        DeathMoves.sync(sheet);
        sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
        if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SHEET_BYTES)
            throw new IllegalArgumentException("The character sheet is too large.");
        ObjectNode report = result.roll() == null
                ? actionReportMessage(actor, source, configuredTitle(definition, expected, textVars(actor, source, expected)),
                        configuredLines(definition, result.lines(), textVars(actor, source, expected)), null)
                : featureRollMessage(actor, source, expected + " damage", result.roll());
        if (result.roll() != null) {
            report.put("source", "damage");
            report.putObject("featureRoll").put("name", expected).put("result", result.roll().total())
                    .put("consequence", String.join(" ", result.lines()));
        }
        store.saveSpecialCardAction(campaign.getId(), actor.getId(), sheet, report, result.fear(), result.countdowns());
        campaign.setFear(result.fear());
        campaign.setCountdowns(result.countdowns());
        patchAllMaps(next -> {
            next.put("fear", result.fear());
            next.set("countdowns", MAPPER.valueToTree(result.countdowns()));
        });
        host.campaignChanged(campaign);
        sendFeatureState(actor, sheet);
        deliver(report, null, false);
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
                var counters = sheet.path("usage").fields();
                while (counters.hasNext()) {
                    var counter = counters.next();
                    ObjectNode feature = splendorLimitedFeature(sheet, counter.getKey());
                    if (feature != null) {
                        feature.put("actorId", actor.getId()).put("actorName", actor.getName());
                        features.add(feature);
                    }
                }
                // Task K7 (the R2 carried item): a v2 source keeps its uses in its saved automation state, listed by its counters.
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

    private ObjectNode splendorLimitedFeature(ObjectNode sheet, String key) {
        if (key.startsWith(SplendorActions.V2_COUNTER)) return SplendorActions.v2LimitedFeature(sheet, key);
        JsonNode counter = sheet.path("usage").path(key);
        if (counter.path("used").asInt() < 1
                || !List.of("rest", "shortRest", "longRest", "scene", "session").contains(counter.path("per").asText())) return null;
        try {
            String sourceKey = key.contains(":mitigation:") ? key.substring(0, key.indexOf(":mitigation:")) : key;
            JsonNode source = featureSource(sheet, sourceKey);
            // Task R2: v1 uses through the P4 accessor. A v2 source keeps its counters in its saved automation state, not in
            // `usage`, so a usage key never names one (Splendor's v2 counters belong to task K's splendorAction port).
            JsonNode automation = sourceKey.startsWith("effect:") ? storedV1(source.path("automation"))
                    : v1Automation(sourceKey, source.path("name").asText(), source.path("automation"));
            JsonNode uses = automation.path("uses");
            if (key.contains(":mitigation:")) {
                uses = MAPPER.nullNode();
                String id = key.substring(key.indexOf(":mitigation:") + 12);
                for (String field : List.of("mitigation", "conditionalMitigation"))
                    for (JsonNode option : automation.path(field))
                        if (id.equals(option.path("id").asText())) uses = option.path("uses");
            } else if (!uses.isObject()) {
                for (String field : List.of("actions", "rollTriggers", "conditionalRollTriggers"))
                    for (JsonNode action : automation.path(field))
                        if (action.path("uses").isObject()) uses = action.path("uses");
            }
            uses = effectiveFeatureUses(sheet, sourceKey, uses);
            if (uses.path("max").asInt() < 1) return null;
            return MAPPER.createObjectNode().put("key", key).put("name", source.path("name").asText())
                    .put("text", source.path("text").asText()).put("used", counter.path("used").asInt())
                    .put("max", uses.path("max").asInt()).put("per", counter.path("per").asText());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Campaign.Actor splendorAlly(String id, Campaign.Actor caster, boolean self) throws IOException {
        Campaign.Actor target = campaign.actor(id);
        if (target == null || target.isDisabled() || !hasPlayerSheet(target) || !self && target.getId().equals(caster.getId()))
            throw new IllegalArgumentException("Choose an eligible " + (self ? "character." : "ally other than yourself."));
        return target;
    }

    private void resolveSplendorAction(JsonNode request, Campaign.Actor actor, ObjectNode sheet, JsonNode source,
                                       String key, JsonNode automation, JsonNode definition, ObjectNode roll) throws IOException {
        String kind = definition.path("splendorAction").asText();
        String name = switch (kind) {
            case "healingHands" -> "Healing Hands";
            case "secondWind" -> "Second Wind";
            case "zone" -> "Zone of Protection";
            case "sunlight" -> "Stunning Sunlight";
            case "salvation" -> "Salvation Beam";
            case "invigoration" -> "Invigoration";
            case "resurrection" -> "Resurrection";
            default -> throw new IllegalArgumentException("Unknown Splendor action.");
        };
        if (!(key.equals("card:" + name) || key.equals("card:Copycat/" + name)) || !activeCardKey(sheet, key)
                || roll == null && !kind.equals("secondWind"))
            throw new IllegalArgumentException("Use this active card's qualifying roll.");
        if (roll != null && !kind.equals("secondWind") && !kind.equals("invigoration")) {
            List<String> tags = List.of(roll.path("source").asText().split(","));
            if (!tags.contains("spellcast") || tags.contains("reaction") || !tags.contains(key))
                throw new IllegalArgumentException("Use this card's Spellcast action roll.");
        }
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), sheet);
        List<String> lines = new ArrayList<>();
        JsonNode uses = definition.path("uses").isObject() ? definition.path("uses")
                : definition.path("usesSource").asBoolean(true) ? automation.path("uses") : MAPPER.nullNode();
        useFeatureLimit(sheet, key, effectiveFeatureUses(sheet, key, uses));
        switch (kind) {
            case "healingHands", "secondWind" -> {
                String resource = kind.equals("healingHands") ? definition.path("steps").path(0).path("resource").asText()
                        : request.path("choiceId").asText();
                if (!List.of("hp", "stress").contains(resource)) throw new IllegalArgumentException("Choose HP or Stress.");
                String targetId = request.path("targetActorId").asText(actor.getId());
                boolean hands = kind.equals("healingHands");
                Campaign.Actor target = splendorAlly(targetId, actor, !hands);
                ObjectNode targetSheet = target.getId().equals(actor.getId()) ? sheet : storedSheet(target.getId());
                changed.put(target.getId(), targetSheet);
                if (!hands && !target.getId().equals(actor.getId()) && (roll == null || !SplendorActions.hopeful(roll)))
                    throw new IllegalArgumentException("Only a successful attack with Hope or a critical can benefit an ally.");
                int amount;
                if (hands) {
                    for (JsonNode effect : targetSheet.path("effects"))
                        if (effect.path("healingHands").asBoolean())
                            throw new IllegalArgumentException("Healing Hands cannot heal this target again until their long rest.");
                    applyFeatureCost(sheet, MAPPER.createObjectNode().put("stress", 1));
                    amount = SplendorActions.critical(roll) || roll.path("total").asInt() >= 13 ? 2 : 1;
                    targetSheet.withArray("effects").addObject().put("id", "hands-" + java.util.UUID.randomUUID())
                            .put("name", "Healing Hands recovery").put("kind", "debuff").put("until", "longRest")
                            .put("healingHands", true).put("sourceActorId", actor.getId()).put("sourceKey", key)
                            .put("text", "Cannot receive Healing Hands again until this character's long rest.");
                } else amount = resource.equals("hp") ? 1 : 3;
                int healed = SplendorActions.heal(targetSheet, resource, amount);
                lines.add(target.getName() + ": cleared " + healed + " " + (resource.equals("hp") ? "HP" : "Stress") + ".");
            }
            case "salvation" -> {
                Map<String, ObjectNode> eligible = new java.util.LinkedHashMap<>();
                for (Campaign.Actor ally : campaign.getActors())
                    if (!ally.isDisabled() && !ally.getId().equals(actor.getId()) && hasPlayerSheet(ally))
                        eligible.put(ally.getId(), storedSheet(ally.getId()));
                Map<String, Integer> allocations = SplendorActions.allocations(request.path("allocations"), actor.getId(),
                        eligible, ArcanaSageRules.available(sheet, "stress"));
                int total = allocations.values().stream().mapToInt(Integer::intValue).sum();
                applyFeatureCost(sheet, MAPPER.createObjectNode().put("stress", total));
                for (var entry : allocations.entrySet()) {
                    if (entry.getValue() == 0) continue;
                    ObjectNode target = eligible.get(entry.getKey());
                    SplendorActions.heal(target, "hp", entry.getValue());
                    changed.put(entry.getKey(), target);
                    lines.add(campaign.actor(entry.getKey()).getName() + ": cleared " + entry.getValue() + " HP.");
                }
                lines.add("Marked " + total + " Stress.");
            }
            case "invigoration" -> {
                Campaign.Actor target = splendorAlly(request.path("restoreActorId").asText(), actor, true);
                ObjectNode targetSheet = target.getId().equals(actor.getId()) ? sheet : storedSheet(target.getId());
                String restoreKey = request.path("restoreKey").asText();
                ObjectNode feature = splendorLimitedFeature(targetSheet, restoreKey);
                if (feature == null) throw new IllegalArgumentException("Choose a feature with a spent limited use.");
                SplendorActions.restore(targetSheet, restoreKey);
                changed.put(target.getId(), targetSheet);
                lines.add(target.getName() + ": restored one use of " + feature.path("name").asText() + ".");
            }
            case "sunlight" -> {
                JsonNode amount = request.path("amount");
                if (!amount.isInt() || amount.asInt() < 1) throw new IllegalArgumentException("Choose a positive amount of Hope.");
                applyFeatureCost(sheet, MAPPER.createObjectNode().put("hope", amount.asInt()));
                lines.add("Spent " + amount.asInt() + " Hope: that many targets make a Reaction Roll (14).");
                DiceRoller.Result success = DiceRoller.roll("3d20+3", config.maxDice(), diceRandom);
                DiceRoller.Result failure = DiceRoller.roll("4d20+5", config.maxDice(), diceRandom);
                lines.add("Successful reaction: 3d20+3 " + success.rolls() + " + 3 = " + success.total() + " magic damage.");
                lines.add("Failed reaction: 4d20+5 " + failure.rolls() + " + 5 = " + failure.total() + " magic damage; temporarily Stunned.");
            }
            case "resurrection" -> {
                if (sheet.path("resurrectionVaulted").asBoolean()) throw new IllegalArgumentException("Resurrection is permanently vaulted.");
                int die = DiceRoller.roll("1d6", config.maxDice(), diceRandom).total();
                lines.add("Resurrection d6: " + die + ".");
                if (die <= 5) {
                    SplendorActions.vaultResurrection(sheet, key);
                    lines.add("Resurrection is permanently vaulted.");
                } else lines.add("Resurrection remains available.");
            }
            case "zone" -> {
                String activation = "zone-" + java.util.UUID.randomUUID();
                sheet.withObject("/resources").put("protection", 1);
                removeEffects(sheet, "Zone of Protection source", null, null);
                sheet.withArray("effects").addObject().put("id", activation).put("name", "Zone of Protection source")
                        .put("kind", "buff").put("until", "longRest").put("sourceKey", key)
                        .put("protectionZoneSource", true);
                lines.add("Zone of Protection activated with Protection 1. Allies in the zone can join below.");
            }
        }
        if (roll != null) {
            roll.withArray("featureUses").add(actor.getId() + ":" + key + ":" + definition.path("id").asText());
            if (definition.has("exclusiveRollGroup"))
                roll.withArray("featureUses").add(actor.getId() + ":" + key + ":group:" + definition.path("exclusiveRollGroup").asText());
        }
        applyConfiguredReport(definition, lines, name, source.path("name").asText(""), actor);
        ObjectNode report = actionReportMessage(actor, source, configuredTitle(definition, name, textVars(actor, source, name)), lines, roll);
                report.put("actorId", actor.getId());
                if (kind.equals("zone")) {
            JsonNode marker = sheet.path("effects").path(sheet.path("effects").size() - 1);
            ObjectNode action = MAPPER.createObjectNode().put("allowSourceOwner", true);
            ArrayNode benefits = MAPPER.createArrayNode();
            ObjectNode join = benefits.addObject().put("id", "join").put("label", "Join Zone of Protection");
            join.putArray("steps").addObject().put("op", "effect")
                    .set("effect", SplendorActions.zoneEffect(sheet, actor.getId(), marker.path("id").asText(), 1));
            attachActionBenefits(report, actor, sheet, action, benefits);
        }
        List<String> deathReports = normalizeDeathChanges(changed);
        if (!deathReports.isEmpty()) report.put("text", report.path("text").asText() + "\n" + String.join("\n", deathReports));
        persistFeatureSheets(changed, roll == null ? report : roll, roll == null, roll == null ? null : report);
        for (var entry : changed.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        if (roll != null) broadcastRollUpdate(roll);
        sessionRolls.add(rollKey(report.path("id").asLong(), report.path("ts").asLong()));
        deliver(report, null, false);
    }

    /** Most request IDs of applied automation batches the server remembers (per campaign and character), oldest dropped first. */
    static final int APPLIED_BATCH_MEMORY = 1000;
    private final Set<String> appliedAutomationBatches = java.util.Collections.newSetFromMap(new java.util.LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) { return size() > APPLIED_BATCH_MEMORY; }
    });

    /** An "ACTION USED" chat message of an automation batch, in the sheet's report format. */
    private ObjectNode actionMessage(String playerId, String sender, String actorId, String title, String actorName,
                                     List<String> lines, ObjectNode rollSource) {
        String text = clip("ACTION USED\n" + title + "\n" + actorName
                + lines.stream().map(line -> "\n• " + line).reduce("", String::concat));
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
                        help.die(), help.spellcastOnly(), help.hopeSpent(), false));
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
            String label = request.path("label").asText(sourceName);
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
                        for (int[] gain : batch.inviterGains())
                            lines.replaceAll(line -> inviter != null && line.contains(inviter.getName())
                                    ? line.replace("gained " + gain[0] + " Hope", "gained " + gain[1] + " Hope") : line);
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

            ObjectNode sourceSheet = storedSheet(sourceActor.getId());
            JsonNode source = featureSource(sourceSheet, key);
            // Every read of the action's v1 fields below (roll triggers included) goes through the v1 view of the source; a
            // v2 source's posted-roll changes go through the automation batch (POST /api/automation/batch) instead.
            SourceAutomation resolved = key.startsWith("effect:") ? SourceAutomation.of(source.path("automation"))
                    : SourceAutomation.resolve(catalogAutomation(key, source.path("name").asText(), null), source.path("automation"));
            if (resolved.isV2())
                throw new IllegalArgumentException(source.path("name").asText("This feature")
                        + " uses automation v2. Use its controls on the character sheet or the roll's chat card.");
            JsonNode automation = resolved.isV1() ? resolved.v1() : com.fasterxml.jackson.databind.node.MissingNode.getInstance();
            if (request.has("restDie")) {
                if (!automation.path("restReroll").asBoolean() || !"reroll".equals(actionId))
                    throw new IllegalArgumentException("This feature cannot reroll downtime dice.");
                rerollRestDie(request, sourceActor, source, sourceSheet, key, automation);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            boolean hasRoll = request.path("roll").isObject();
            // The host-run Banish difficulty roll below is one of these v1 reads (task N2): the accessor check above
            // (G2a) refuses a v2 source, whose Banish rolls in the browser and stores state.banishDifficulty.
            JsonNode definition = featureDefinition(automation, actionId, hasRoll);
            if (definition == null) throw new IllegalArgumentException("This feature action is no longer available.");
            JsonNode followUpAction = null;
            if (definition.has("followUpAction")) {
                for (JsonNode action : automation.path("actions"))
                    if (definition.path("followUpAction").asText().equals(action.path("id").asText())
                            && action.path("chatOnly").asBoolean() && action.path("actionRoll").isObject()) {
                        followUpAction = action;
                        break;
                    }
                if (followUpAction == null)
                    throw new IllegalArgumentException("This feature's follow-up roll is not configured correctly. Update its catalog entry.");
            }
            if (definition.has("specialAction")) {
                resolveSpecialCardAction(request, sourceActor, sourceSheet, source, key, automation, definition);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            if (definition.path("copycat").asBoolean()) {
                copycatAction(request, sourceActor, sourceSheet, key, automation, definition);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            boolean conditionalTrigger = false;
            if (hasRoll) for (JsonNode trigger : automation.path("conditionalRollTriggers"))
                if (actionId.equals(trigger.path("id").asText())) conditionalTrigger = true;
            if (conditionalTrigger || key.startsWith("card:")) {
                boolean active = key.startsWith("card:") && java.util.stream.StreamSupport.stream(sourceSheet.path("loadout").spliterator(), false)
                        .anyMatch(card -> key.equals("card:" + card.path("name").asText())
                                || key.startsWith("card:" + card.path("name").asText() + "/"));
                if (!active) throw new IllegalArgumentException("This card must be in your active loadout.");
                JsonNode condition = definition.path("loadoutDomain");
                if (condition.isObject()) {
                    String domain = condition.path("domain").asText();
                    int minimum = condition.path("min").asInt();
                    long count = java.util.stream.StreamSupport.stream(sourceSheet.path("loadout").spliterator(), false)
                            .filter(card -> domain.equalsIgnoreCase(card.path("domain").asText())).count();
                    if (domain.isBlank() || minimum < 1 || count < minimum)
                        throw new IllegalArgumentException("This action requires more matching domain cards in the active loadout.");
                }
            }
            if (definition.path("automatic").asBoolean())
                throw new IllegalArgumentException("This feature resolves automatically when its roll is made.");
            if (definition.path("vaultSource").asBoolean() && (!hasRoll || !key.startsWith("card:") || key.contains("/") && !key.startsWith("card:Copycat/")))
                throw new IllegalArgumentException("Vaulting requires this card's successful reaction roll.");
            if (definition.path("choices").isArray()) {
                JsonNode choice = null;
                for (JsonNode candidate : definition.path("choices"))
                    if (candidate.path("id").asText().equals(request.path("choiceId").asText())) choice = candidate;
                if (choice == null) throw new IllegalArgumentException("Choose one of this feature's roll benefits.");
                ObjectNode chosen = definition.deepCopy();
                chosen.put("label", definition.path("label").asText() + ": " + choice.path("label").asText());
                if (choice.has("addDice")) chosen.set("addDice", choice.path("addDice"));
                if (choice.path("steps").isArray()) chosen.set("steps", choice.path("steps").deepCopy());
                definition = chosen;
            }
            if (definition.has("deathMove"))
                throw new IllegalArgumentException("Use the Death move dialog to resolve this feature and its costs.");
            if (definition.has("requiresEffect")) {
                boolean active = false;
                for (JsonNode effect : sourceSheet.path("effects"))
                    if (definition.path("requiresEffect").asText().equals(effect.path("name").asText())) active = true;
                if (!active) throw new IllegalArgumentException("The required effect is no longer active.");
            }
            if (definition.has("excludesEffect") && DruidEffects.hasEffect(sourceSheet, definition.path("excludesEffect").asText()))
                throw new IllegalArgumentException("This effect is already active.");
            String requiredResource = definition.path("requiresResource").asText("");
            if (!requiredResource.isBlank() && sourceSheet.path("resources").path(requiredResource).asInt() <= 0)
                throw new IllegalArgumentException("This feature requires " + requiredResource + " above 0.");
            String emptyResource = definition.path("resourceEmpty").asText("");
            if (!emptyResource.isBlank() && sourceSheet.path("resources").path(emptyResource).asInt() > 0)
                throw new IllegalArgumentException("This feature is available only while " + emptyResource + " is empty.");

            ObjectNode originalRoll = hasRoll ? findSessionRoll(request.path("roll")) : null;
            if (hasRoll) validateTrigger(sourceActor, key, definition, originalRoll);
            if (definition.has("splendorAction")) {
                resolveSplendorAction(request, sourceActor, sourceSheet, source, key, automation, definition, originalRoll);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }
            if (hasRoll) ArcanaSageRules.validateDomain(sourceSheet, definition, originalRoll);
            definition = ArcanaSageRules.selectAmount(definition, request, sourceSheet);
            if (definition.has("spentTokenDamage")) {
                JsonNode tokens = originalRoll == null ? MAPPER.nullNode() : originalRoll.path("spentTokens");
                if (!key.equals(tokens.path("key").asText()) || tokens.path("amount").asInt() < 1)
                    throw new IllegalArgumentException("This cast has no spent Chaos tokens.");
                ((ObjectNode) definition).putObject("damage").put("dice", tokens.path("amount").asInt() + "d"
                        + definition.path("spentTokenDamage").path("sides").asInt()).put("fixed", true).put("type", "magic");
            }
            else if (!hasRoll && !definition.has("target") && !definition.has("check") && !definition.has("chatBenefits")
                    && !definition.has("distributeHope")
                    && !definition.has("patronDice") && !definition.path("spendFavor").asBoolean()
                    && !definition.path("menacingReach").asBoolean() && !definition.path("hostOwned").asBoolean()
                    && !List.of("talisman", "lifeblood").contains(definition.path("witchAction").asText()))
                throw new IllegalArgumentException("This feature action must be made from its character sheet.");

            if (definition.path("halfProficiencyDamage").asBoolean()) {
                if (clients.values().stream().noneMatch(client -> playerId.equals(client.playerId)))
                    throw new IllegalArgumentException("Reconnect before rolling Glancing Blow damage. No Stress was paid.");
                resolveGlancingBlow(sourceActor, sourceSheet, source, key, automation, definition, originalRoll, request.path("damage"));
                actionResponse(ctx, playerId, sourceActor);
                return;
            }

            String targetMode = definition.path("target").asText("");
            boolean lifeWard = "lifeWard".equals(automation.path("deathMove").path("kind").asText());
            List<Campaign.Actor> targets;
            if (lifeWard) {
                if (!key.startsWith("card:Copycat/") && (!sourceSheet.path("loadout").isArray() || java.util.stream.StreamSupport.stream(sourceSheet.path("loadout").spliterator(), false)
                        .noneMatch(card -> source.path("name").asText().equals(card.path("name").asText()))))
                    throw new IllegalArgumentException("Life Ward must be in the active loadout.");
                Campaign.Actor target = c.actor(request.path("targetActorId").asText());
                if (target == null || target.isDisabled() || target.getOwnerId() == null || c.player(target.getOwnerId()) == null
                        || target.getId().equals(sourceActor.getId()))
                    throw new IllegalArgumentException("Choose an ally within Close range for Life Ward.");
                targets = List.of(target);
            } else {
                targets = resolveFeatureTargets(c, sourceActor, request.path("targetActorId").asText(""), targetMode);
            }
            if (definition.path("excludeSourceActor").asBoolean() && !targetMode.isEmpty()
                    && targets.stream().anyMatch(target -> target.getId().equals(sourceActor.getId())))
                throw new IllegalArgumentException("Choose another character.");
            if (definition.path("vaultSource").asBoolean()) {
                ArrayNode loadout = sourceSheet.withArray("loadout");
                int index = -1;
                for (int i = 0; i < loadout.size(); i++)
                    if ((key.startsWith("card:Copycat/") ? "card:Copycat" : key).equals("card:" + loadout.get(i).path("name").asText())) index = i;
                if (index < 0) throw new IllegalArgumentException("This card is no longer in your active loadout.");
                sourceSheet.withArray("vault").add(loadout.remove(index));
                sourceSheet.put("compendiumRevision", sourceSheet.path("compendiumRevision").asLong() + 1);
            }
            Map<String, ObjectNode> changedSheets = new java.util.LinkedHashMap<>();
            changedSheets.put(sourceActor.getId(), sourceSheet);
            if (lifeWard) removeLifeWards(changedSheets, sourceActor.getId(), new java.util.LinkedHashMap<>());
            for (Campaign.Actor target : targets) {
                changedSheets.computeIfAbsent(target.getId(), id -> {
                    try { return storedSheet(id); }
                    catch (IOException e) { throw new FeatureIoException(e); }
                });
            }

            String actionLabel = definition.path("label").asText("Feature");
            String reportSource = source.path("name").asText(sourceActor.getName());
            DiceRoller.Result damageRoll = null;
            DiceRoller.Result banishRoll = null;
            DiceRoller.Result utilityRoll = null;
            if ((key.equals("card:Invigoration") || key.equals("card:Copycat/Invigoration")) && definition.has("resourceRoll")) {
                utilityRoll = DiceRoller.roll(definition.path("selectedAmount").asInt() + "d6", config.maxDice(), diceRandom);
                ((ObjectNode) definition).remove("damage");
            }
            if (definition.path("sendRoll").isObject()) {
                String expression = definition.path("sendRoll").path("dice").asText()
                        .replace("@total_proficiency", String.valueOf(featureAmount(MAPPER.getNodeFactory().textNode("@total_proficiency"), sourceSheet)));
                utilityRoll = DiceRoller.roll(expression, config.maxDice(), diceRandom);
            }
            if (definition.path("damage").isObject()) {
                JsonNode damage = definition.path("damage");
                String expression = damage.path("dice").asText("");
                if (!damage.path("fixed").asBoolean()) {
                    if (!definition.path("hostOwned").asBoolean())
                        throw new IllegalArgumentException("Use the feature damage dialog for this reaction.");
                    boolean spellcast = "spellcast".equals(damage.path("count").asText());
                    int count = Math.max(0, spellcast ? CharacterSheetRules.spellcastTotal(sourceSheet, c)
                            : CharacterSheetRules.proficiencyTotal(sourceSheet, c));
                    var matcher = java.util.regex.Pattern.compile("(\\d*)d(\\d+)").matcher(expression);
                    expression = matcher.replaceAll(match -> {
                        int dice = spellcast && !match.group(1).isEmpty()
                                ? Math.multiplyExact(count, Integer.parseInt(match.group(1))) : count;
                        return dice == 0 ? "0" : dice + "d" + match.group(2);
                    });
                }
                damageRoll = DiceRoller.roll(expression, config.maxDice(), diceRandom);
            }
            if (definition.has("layerRoll")) {
                String resource = definition.path("layerRoll").asText();
                int layers = sourceSheet.path("resources").path(resource).asInt();
                if (layers < 1) throw new IllegalArgumentException("Confusing Aura has no remaining layers.");
                utilityRoll = DiceRoller.roll(layers + "d6", config.maxDice(), diceRandom);
                boolean avoided = utilityRoll.rolls().stream().anyMatch(face -> face >= 5);
                sourceSheet.withObject("/resources").put(resource, avoided ? layers - 1 : 0);
            }
            List<String> reportLines = new ArrayList<>();
            if (definition.has("selectedAmount"))
                reportLines.add("Selected " + definition.path("selectedAmount").asInt() + " "
                        + (definition.has("selectAmount") ? definition.path("selectAmount").path("resource").asText() : definition.path("resourceRoll").path("resource").asText()) + ".");
            if (definition.has("layerRoll")) {
                int remaining = sourceSheet.path("resources").path(definition.path("layerRoll").asText()).asInt();
                boolean avoided = utilityRoll.rolls().stream().anyMatch(face -> face >= 5);
                reportLines.add(avoided ? "Attack fails; one layer is destroyed. " + remaining + " layers remain."
                        : "All dice were 4 or lower: take the damage and Confusing Aura ends.");
            }
            int fearGrant = definition.path("giveFear").asInt();
            int fearRemoval = definition.path("removeFear").asInt();
            if (fearRemoval < 0 || fearRemoval > 1 || fearRemoval > c.getFear())
                throw new IllegalArgumentException("There is no GM Fear to remove.");
            if (fearRemoval > 0) reportLines.add("Removed " + fearRemoval + " GM Fear.");
            if (fearGrant < 0 || fearGrant > 1) throw new IllegalArgumentException("Invalid GM Fear grant.");
            if (fearGrant > 0) reportLines.add("Gave the GM " + fearGrant + " Fear.");
            if (definition.path("report").isObject()) {
                JsonNode report = definition.path("report");
                int amount = report.has("resource")
                        ? Math.max(0, sourceSheet.path("resources").path(report.path("resource").asText()).asInt()) * report.path("per").asInt(1)
                        : report.has("dice")
                        ? DiceRoller.roll(report.path("dice").asText(), config.maxDice(), diceRandom).total()
                        : report.has("amount") ? featureAmount(report.path("amount"), sourceSheet) : 0;
                reportLines.add(report.path("text").asText().replace("{amount}", String.valueOf(Math.max(0, amount)))
                        .replace("{result}", utilityRoll == null ? "" : String.valueOf(utilityRoll.total())));
            }
            if (InvisibilityEffects.isCast(key, definition)) {
                if (!hasRoll || targets.size() != 1)
                    throw new IllegalArgumentException("Invisibility requires a successful cast and one recipient.");
                int tokens = CharacterSheetRules.spellcastTotal(sourceSheet, c);
                InvisibilityEffects.prepareCast(sourceSheet, key, tokens);
                reportLines.add("Prepared " + Math.max(0, tokens) + " Invisibility tokens on the caster's card.");
            }
            if (definition.path("banishDifficulty").asBoolean()) {
                int count = CharacterSheetRules.spellcastTotal(sourceSheet, c);
                if (count < 1) throw new IllegalArgumentException("Banish requires a positive Spellcast trait to roll d20s.");
                banishRoll = DiceRoller.roll(count + "d20", config.maxDice(), diceRandom);
                int highest = banishRoll.rolls().stream().mapToInt(Integer::intValue).max().orElseThrow();
                ((ObjectNode) source).put("banishDifficulty", highest);
                sourceSheet.put("compendiumRevision", sourceSheet.path("compendiumRevision").asLong(0) + 1);
                reportLines.add("Banish difficulty: " + highest + ".");
            }
            if (definition.path("tokenGain").isObject()) {
                JsonNode gain = definition.path("tokenGain");
                JsonNode amount = request.path("amount");
                int max = gain.path("max").asInt();
                if (!amount.isInt() || amount.asInt() < 1 || amount.asInt() > max)
                    throw new IllegalArgumentException("Choose a whole number of Feed tokens from 1 to " + max + ".");
                ObjectNode resources = sourceSheet.withObject("/resources");
                String resource = gain.path("resource").asText();
                int before = resources.path(resource).asInt();
                int after = Math.min(max, before + amount.asInt());
                resources.put(resource, after);
                reportLines.add("Gained " + (after - before) + " Feed tokens (" + after + "/" + max + ").");
            }
            if (definition.has("distributeHope")) {
                int total = definition.path("distributeHope").asInt();
                JsonNode input = request.path("allocations");
                if (total < 1 || !input.isArray())
                    throw new IllegalArgumentException("Choose how to distribute " + total + " Hope.");
                Map<String, Integer> given = new java.util.LinkedHashMap<>();
                int sum = 0;
                for (JsonNode entry : input) {
                    String id = entry.path("actorId").asText();
                    Campaign.Actor recipient = c.actor(id);
                    if (recipient == null || recipient.isDisabled() || recipient.getId().equals(sourceActor.getId())
                            || recipient.getOwnerId() == null || c.player(recipient.getOwnerId()) == null
                            || !entry.path("amount").isInt() || entry.path("amount").asInt() < 1 || given.containsKey(id))
                        throw new IllegalArgumentException("Choose other player characters and whole numbers of Hope.");
                    sum = Math.addExact(sum, entry.path("amount").asInt());
                    given.put(id, entry.path("amount").asInt());
                }
                if (sum < 1 || sum > total) throw new IllegalArgumentException("Distribute 1 to " + total + " Hope.");
                for (var share : given.entrySet()) {
                    ObjectNode recipientSheet = changedSheets.computeIfAbsent(share.getKey(), id -> {
                        try { return storedSheet(id); }
                        catch (IOException e) { throw new FeatureIoException(e); }
                    });
                    ObjectNode track = requireTrack(recipientSheet, "hope");
                    if (share.getValue() > track.path("slots").asInt() - track.path("on").asInt())
                        throw new IllegalArgumentException(c.actor(share.getKey()).getName() + " cannot receive that much Hope.");
                    gainTrack(recipientSheet, "hope", share.getValue());
                    reportLines.add("Gave " + share.getValue() + " Hope to " + c.actor(share.getKey()).getName() + ".");
                }
            }
            if (definition.path("transferHope").asBoolean()) {
                JsonNode amount = request.path("amount");
                if (!amount.isInt() || amount.asInt() < 1 || targets.size() != 1 || targets.getFirst().equals(sourceActor))
                    throw new IllegalArgumentException("Choose an ally and a positive whole number of Hope.");
                ObjectNode targetSheet = changedSheets.get(targets.getFirst().getId());
                ObjectNode hopeTrack = requireTrack(targetSheet, "hope");
                if (amount.asInt() > hopeTrack.path("slots").asInt() - hopeTrack.path("on").asInt())
                    throw new IllegalArgumentException("The ally cannot receive that much Hope.");
                applyFeatureCost(sourceSheet, MAPPER.createObjectNode().put("hope", amount.asInt()));
                gainTrack(targetSheet, "hope", amount.asInt());
                reportLines.add("Gave " + amount.asInt() + " Hope to " + targets.getFirst().getName() + ".");
            }
            applyFeatureCost(sourceSheet, definition.path("cost"));
            if (definition.path("spendHopeAmount").asBoolean()) {
                JsonNode amount = request.path("amount");
                if (!amount.isInt() || amount.asInt() < 1)
                    throw new IllegalArgumentException("Choose a positive whole number of Hope.");
                applyFeatureCost(sourceSheet, MAPPER.createObjectNode().put("hope", amount.asInt()));
                reportLines.add("Spent " + amount.asInt() + " Hope.");
            }
            JsonNode uses = definition.path("uses").isObject() ? definition.path("uses")
                    : definition.path("usesSource").asBoolean(true) ? automation.path("uses") : MAPPER.nullNode();
            useFeatureLimit(sourceSheet, key, effectiveFeatureUses(sourceSheet, key, uses));
            resolveWarlockAction(sourceSheet, definition, request, reportLines);
            if ("lifeblood".equals(definition.path("witchAction").asText())) {
                removeEffects(sourceSheet, "Lifeblood Talisman source", null, null);
                sourceSheet.withArray("effects").addObject().put("id", "blood-" + java.util.UUID.randomUUID())
                        .put("witchGrant", "lifeblood").put("name", "Lifeblood Talisman source")
                        .put("kind", "buff").put("until", "manual").put("sourceKey", key);
                reportLines.add("Created a Lifeblood Talisman. Give it from Loot to transfer its protection.");
            }
            if ("talisman".equals(definition.path("witchAction").asText())) {
                JsonNode amount = request.path("amount");
                if (!amount.isInt() || amount.asInt() < 1)
                    throw new IllegalArgumentException("Choose a positive whole number of Hope for the Enchanted Talisman.");
                applyFeatureCost(sourceSheet, MAPPER.createObjectNode().put("hope", amount.asInt()));
                sourceSheet.withObject("/resources").put("enchanted-talisman", amount.asInt());
                removeEffects(sourceSheet, "Enchanted Talisman source", null, null);
                sourceSheet.withArray("effects").addObject().put("id", "witch-" + java.util.UUID.randomUUID())
                        .put("witchGrant", "talisman").put("name", "Enchanted Talisman source")
                        .put("kind", "buff").put("until", "rest").put("sourceKey", key)
                        .put("tokenResource", "enchanted-talisman");
                reportLines.add("Spent " + amount.asInt() + " Hope to create an Enchanted Talisman with "
                        + amount.asInt() + " tokens.");
            }

            if (hasRoll && definition.has("damageDice")) {
                editDamageDice(originalRoll, definition, request, reportLines);
            }
            if (hasRoll && definition.has("rerollResourceDice")) {
                WarriorAutomation.rerollOnes(originalRoll, definition.path("rerollResourceDice").asText(),
                        config.maxDice(), diceRandom, reportLines);
            }

            if (definition.path("check").isObject()) {
                JsonNode check = definition.path("check");
                DiceRoller.Result result = DiceRoller.roll(check.path("dice").asText(""), config.maxDice(), diceRandom);
                int die = result.rolls().isEmpty() ? 0 : result.rolls().getFirst();
                if (check.has("gain") || check.has("success")) {
                    if (die == check.path("success").asInt()) {
                        ArrayNode steps = MAPPER.createArrayNode();
                        if (check.has("gain"))
                            steps.addObject().put("op", "gain").put("resource", check.path("gain").asText()).put("amount", 1);
                        else if (definition.path("steps").isArray()) steps.addAll((ArrayNode) definition.path("steps").deepCopy());
                        applyFeatureSteps(sourceSheet, steps, actionLabel, sourceActor, key, reportLines);
                    } else reportLines.add(check.has("gain") ? "No resource gained."
                            : "No effect (needed " + check.path("success").asInt() + ").");
                    if (originalRoll != null) {
                        originalRoll.withArray("featureUses").add(sourceActor.getId() + ":" + key + ":" + actionId);
                        sourceSheet.put("featureRevision", sourceSheet.path("featureRevision").asLong() + 1);
                        store.saveSheetsAndRoll(c.getId(), changedSheets, originalRoll);
                        broadcastRollUpdate(originalRoll);
                    } else commitFeatureSheets(changedSheets);
                    sendFeatureState(sourceActor, sourceSheet);
                    publishFeatureCheck(sourceActor, source, actionLabel, result, String.join(" ", reportLines));
                    actionResponse(ctx, playerId, sourceActor);
                    return;
                }
                boolean marked = die != check.path("unless").asInt(Integer.MIN_VALUE);
                String mark = check.path("mark").asText("stress");
                if (!isTrack(mark)) throw new IllegalArgumentException("Invalid feature check consequence.");
                if (marked) markTrack(sourceSheet, mark, 1);
                String resourceLabel = switch (mark) {
                    case "hp" -> "HP";
                    case "hope" -> "Hope";
                    case "armor" -> "Armor";
                    default -> "Stress";
                };
                String consequence = marked ? "Marked 1 " + resourceLabel + "." : "No " + resourceLabel + " marked.";
                changedSheets.put(sourceActor.getId(), sourceSheet);
                commitFeatureSheets(changedSheets);
                for (var entry : changedSheets.entrySet()) sendFeatureState(c.actor(entry.getKey()), entry.getValue());
                publishFeatureCheck(sourceActor, source, actionLabel, result, consequence);
                actionResponse(ctx, playerId, sourceActor);
                return;
            }

            for (JsonNode step : definition.path("steps")) {
                JsonNode effect = step.path("effect");
                if (!"effect".equals(step.path("op").asText())
                        || !(effect.path("endOnSourceSevere").asBoolean() || effect.path("exclusiveSource").asBoolean())) continue;
                for (Campaign.Actor actor : c.getActors()) {
                    if (actor.isDisabled()) continue;
                    ObjectNode existing = changedSheets.get(actor.getId());
                    boolean wasLoaded = existing != null;
                    if (existing == null) {
                        try { existing = storedSheet(actor.getId()); }
                        catch (IOException e) { throw new FeatureIoException(e); }
                    }
                    if (removeSevereEffectsFromSource(existing, sourceActor.getId(), key))
                        changedSheets.put(actor.getId(), existing);
                    else if (wasLoaded) changedSheets.put(actor.getId(), existing);
                }
            }

            if (hasRoll && definition.path("swapDuality").asBoolean())
                PostedRollEdits.swapDuality(originalRoll, reportLines);
            if (hasRoll && definition.has("rerollDualityDie"))
                PostedRollEdits.rerollDualityDie(originalRoll, definition.path("rerollDualityDie").asText(), actionLabel,
                        config.maxDice(), diceRandom, reportLines);
            if (hasRoll && (key.equals("card:Reassurance") || key.equals("card:Copycat/Reassurance")) && definition.path("hostRollAction").asBoolean()) {
                PostedRollEdits.rerollDualityDie(originalRoll, "hope", actionLabel, config.maxDice(), diceRandom, reportLines);
                PostedRollEdits.rerollDualityDie(originalRoll, "fear", actionLabel, config.maxDice(), diceRandom, reportLines);
            }
            if (hasRoll && definition.has("advanceEffect")) {
                String name = definition.path("advanceEffect").asText();
                ObjectNode effect = null;
                for (JsonNode candidate : sourceSheet.path("effects"))
                    if (name.equals(candidate.path("name").asText()) && candidate instanceof ObjectNode object) effect = object;
                if (effect == null || !effect.path("counter").isObject())
                    throw new IllegalArgumentException("The tracked effect is no longer active.");
                ObjectNode counter = effect.withObject("/counter");
                int max = counter.path("max").asInt();
                int best = 0;
                var levels = counter.path("maxByLevel").fields();
                while (levels.hasNext()) {
                    var entry = levels.next();
                    int threshold = Integer.parseInt(entry.getKey());
                    if (threshold <= sourceSheet.path("level").asInt(1) && threshold > best) {
                        best = threshold;
                        max = entry.getValue().asInt();
                    }
                }
                int value = counter.path("value").asInt() + 1;
                if (value > max) {
                    removeEffects(sourceSheet, name, null, null);
                    reportLines.add("Ended " + name + " (die exceeded d" + max + ").");
                } else {
                    counter.put("value", value);
                    reportLines.add(name + " die increased to " + value + " (d" + max + ").");
                }
            }
            if (hasRoll && definition.has("outcome")) {
                String outcome = definition.path("outcome").asText("");
                if (!"hope".equals(outcome) && !"fear".equals(outcome))
                    throw new IllegalArgumentException("Invalid outcome conversion.");
                originalRoll.put("outcome", outcome);
            }
            if (hasRoll && definition.has("dualityDieBonus")) {
                JsonNode bonus = definition.path("dualityDieBonus");
                String die = bonus.path("die").asText();
                int value = bonus.path("value").asInt();
                if (!"duality".equals(originalRoll.path("kind").asText())
                        || !List.of("hope", "fear").contains(die) || value <= 0 || value > 100)
                    throw new IllegalArgumentException("Invalid Duality die bonus.");
                String effectName = definition.path("endEffect").asText("");
                String bonusUse = sourceActor.getId() + ":effectBonus:" + effectName;
                if (!effectName.isEmpty() && containsText(originalRoll.withArray("featureUses"), bonusUse))
                    throw new IllegalArgumentException("This effect was already used on that roll.");
                PostedRollEdits.dualityDieBonus(originalRoll, die, value, actionLabel, reportLines);
                if (!effectName.isEmpty()) originalRoll.withArray("featureUses").add(bonusUse);
            }
            if (hasRoll && definition.has("addDice"))
                PostedRollEdits.addDice(originalRoll, definition.path("addDice").asText(), actionLabel, config.maxDice(), diceRandom, reportLines);

            for (Campaign.Actor target : targets) {
                ObjectNode targetSheet = changedSheets.get(target.getId());
                if (definition.has("endEffect")) {
                    String effectName = definition.path("endEffect").asText();
                    if (definition.path("deathrunResult").asBoolean()) {
                        ArrayNode effects = targetSheet.withArray("effects");
                        for (int i = effects.size() - 1; i >= 0; i--)
                            if (effectName.equals(effects.get(i).path("name").asText())
                                    && originalRoll.path("deathrun").path("effectId").equals(effects.get(i).path("id"))) effects.remove(i);
                    } else removeEffects(targetSheet, effectName, null, null);
                }
                if (definition.path("steps").isArray()) {
                    List<String> targetLines = new ArrayList<>();
                    applyFeatureSteps(targetSheet, definition.path("steps"), actionLabel, sourceActor, key, targetLines);
                    for (String line : targetLines)
                        reportLines.add(("actor".equals(targetMode) || "party".equals(targetMode) || !target.equals(sourceActor)
                                ? target.getName() + ": " : "") + line);
                }
            }

            if (source.path("dmManaged").asBoolean() && !source.has("dmConsumeOnRoll"))
                DmCustomEffects.consume(sourceSheet, Set.of(key.substring("effect:".length())));

            if (hasRoll) {
                ArrayNode featureUses = originalRoll.withArray("featureUses");
                String use = sourceActor.getId() + ":" + key + ":" + actionId;
                if (!definition.path("repeatable").asBoolean() && !containsText(featureUses, use)) featureUses.add(use);
                if (definition.has("exclusiveRollGroup"))
                    featureUses.add(sourceActor.getId() + ":" + key + ":group:" + definition.path("exclusiveRollGroup").asText());
            }

            applyConfiguredReport(definition, reportLines, actionLabel, reportSource, sourceActor);
            ArrayNode benefits = actionBenefits(sourceSheet, key, definition);
            ObjectNode benefitReport = null;
            if (utilityRoll != null) {
                benefitReport = featureRollMessage(sourceActor, source, actionLabel, utilityRoll);
                benefitReport.put("source", "featureAction:" + key + ":" + actionId);
                benefitReport.putObject("featureRoll").put("name", reportSource).put("result", utilityRoll.total())
                        .put("consequence", definition.path("sendRoll").path("base").asText().equals("evasion")
                                ? "+" + utilityRoll.total() + " Evasion against this attack." : String.join(" ", reportLines));
            }
            if (damageRoll != null) {
                benefitReport = featureRollMessage(sourceActor, source, actionLabel, damageRoll);
                String damageType = definition.path("damage").path("type").asText("physical");
                benefitReport.put("source", ("magic".equals(damageType) ? "damage,magicdamage" : "damage")
                        + ",featureAction:" + key + ":" + actionId);
                benefitReport.putObject("featureRoll").put("name", reportSource).put("result", damageRoll.total())
                        .put("consequence", damageType + " damage. " + definition.path("description").asText(""));
            }
            if (!benefits.isEmpty()) {
                if (reportLines.isEmpty()) reportLines.add("Used " + actionLabel + ".");
                benefitReport = actionReportMessage(sourceActor, source, configuredReportTitle(sourceSheet, source, definition, actionLabel, sourceActor), reportLines, null);
                benefitReport.put("actorId", sourceActor.getId());
                attachActionBenefits(benefitReport, sourceActor, sourceSheet, definition, benefits);
            }
            if (definition.has("chatDamage") || fearGrant > 0) {
                if (benefitReport == null)
                    benefitReport = actionReportMessage(sourceActor, source, configuredReportTitle(sourceSheet, source, definition, actionLabel, sourceActor), reportLines, originalRoll);
                benefitReport.put("actorId", sourceActor.getId());
                if (definition.has("chatDamage")) {
                    ObjectNode button = benefitReport.putObject("actionDamage").put("label", "Damage");
                    button.set("damage", definition.path("chatDamage"));
                }
            }
            if (benefitReport == null && banishRoll == null && (!definition.has("reroll") || definition.path("hostRollAction").asBoolean())) {
                if (reportLines.isEmpty()) reportLines.add("Used " + actionLabel + ".");
                benefitReport = actionReportMessage(sourceActor, source, configuredReportTitle(sourceSheet, source, definition, actionLabel, sourceActor), reportLines, originalRoll);
            }
            if (benefitReport != null && followUpAction != null) {
                benefitReport.put("actorId", sourceActor.getId());
                benefitReport.putObject("actionFollowUp").put("name", source.path("name").asText())
                        .put("id", followUpAction.path("id").asText()).put("label", followUpAction.path("label").asText());
            }
            if (fearGrant > 0 || fearRemoval > 0) {
                if (benefitReport == null)
                    benefitReport = actionReportMessage(sourceActor, source, configuredReportTitle(sourceSheet, source, definition, actionLabel, sourceActor), reportLines, originalRoll);
                List<String> deathReports = normalizeDeathChanges(changedSheets);
                for (ObjectNode sheet : changedSheets.values()) {
                    sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
                    if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SHEET_BYTES)
                        throw new IllegalArgumentException("The character sheet is too large.");
                }
                int fear = Math.addExact(c.getFear(), fearGrant) - fearRemoval;
                List<ObjectNode> reports = new ArrayList<>();
                reports.add(benefitReport);
                if (!deathReports.isEmpty()) reports.add(deathStateMessage("dm", "DM", "Party", deathReports));
                store.saveFearReward(c.getId(), changedSheets, originalRoll, reports, fear);
                c.setFear(fear);
                patchAllMaps(next -> next.put("fear", fear));
                host.campaignChanged(c);
                for (int i = 1; i < reports.size(); i++) deliver(reports.get(i), null, false);
            } else if (benefitReport != null && originalRoll != null) {
                List<String> deathReports = normalizeDeathChanges(changedSheets);
                if (!deathReports.isEmpty()) benefitReport.put("text", benefitReport.path("text").asText() + "\n" + String.join("\n", deathReports));
                persistFeatureSheets(changedSheets, originalRoll, false, benefitReport);
            } else commitFeatureSheets(changedSheets, benefitReport == null ? originalRoll : benefitReport, benefitReport != null);
            if (hasRoll) broadcastRollUpdate(originalRoll);
            for (var entry : changedSheets.entrySet()) {
                Campaign.Actor actor = c.actor(entry.getKey());
                if (actor != null) sendFeatureState(actor, entry.getValue());
            }
            if (benefitReport != null) {
                sessionRolls.add(rollKey(benefitReport.path("id").asLong(), benefitReport.path("ts").asLong()));
                deliver(benefitReport, null, false);
            } else if (banishRoll != null) {
                publishFeatureCheck(sourceActor, source, actionLabel, banishRoll, String.join(" ", reportLines));
            } else if (utilityRoll != null) {
                publishFeatureCheck(sourceActor, source, actionLabel, utilityRoll, String.join(" ", reportLines));
            } else if (damageRoll != null) {
                String damageType = definition.path("damage").path("type").asText("physical");
                ObjectNode damage = featureRollMessage(sourceActor, source, actionLabel, damageRoll);
                damage.put("source", "magic".equals(damageType) ? "damage,magicdamage" : "damage");
                damage.putObject("featureRoll").put("name", reportSource).put("result", damageRoll.total())
                        .put("consequence", damageType + " damage. " + definition.path("description").asText(""));
                deliver(damage, null);
            } else if (!definition.has("reroll")) {
                if (reportLines.isEmpty()) reportLines.add("Used " + actionLabel + ".");
                if (hasRoll && definition.has("outcome"))
                    reportLines.add(0, "Changed the original roll to " + ("hope".equals(definition.path("outcome").asText()) ? "Hope" : "Fear") + ".");
                publishActionReport(sourceActor, source, configuredReportTitle(sourceSheet, source, definition, actionLabel, sourceActor), reportLines, originalRoll);
            }
            actionResponse(ctx, playerId, sourceActor);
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

    private static boolean containsNumber(JsonNode values, int number) {
        for (JsonNode value : values) if (value.isInt() && value.asInt() == number) return true;
        return false;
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
            } else {
                JsonNode source = featureSource(before, key);
                v2Name = source.path("name").asText();
                SourceAutomation resolved = sourceAutomation(key, v2Name, source.path("automation"));
                auto = v1(resolved);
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
            else for (String field : List.of("mitigation", "conditionalMitigation"))
                for (JsonNode candidate : auto.path(field))
                    if (id.equals(candidate.path("id").asText())) option = candidate;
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
            if (option.path("protectionZone").asBoolean()) special = true;
            if (option.path("hiddenRoll").asBoolean()) {
                int count = CharacterSheetRules.proficiencyTotal(before, campaign);
                if (count < 1) throw new IllegalArgumentException("Unyielding Armor needs positive current Proficiency.");
                DiceRoller.Result dice = DiceRoller.roll(count + "d6", config.maxDice(), diceRandom);
                int saved = dice.rolls().contains(6) ? 1 : 0;
                int clientSaved = armorUsed - armorMarked;
                int difference = clientSaved - saved;
                next.withObject("/armorTrack").put("on", next.path("armorTrack").path("on").asInt() + difference);
                armorMarked += difference;
                report = report.replaceAll("Unyielding Armor \\[[^\\]]*\\]", "Unyielding Armor " + dice.rolls())
                        .replaceAll("Used \\d+ Armor Slots?(?: \\(\\d+ marked\\))?",
                                "Used " + armorUsed + " Armor Slot" + (armorUsed == 1 ? "" : "s")
                                        + (armorMarked == armorUsed ? "" : " (" + armorMarked + " marked)"));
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
                continue;
            }
            for (JsonNode reward : storedV1(card.path("automation")).path("conditionalDamageRewards")) {
                if (hp < Math.max(1, reward.path("minHp").asInt())
                        || reward.path("noArmorMarked").asBoolean() && armorMarked > 0) continue;
                JsonNode gate = reward.path("loadoutDomain");
                int count = 0;
                for (JsonNode active : before.path("loadout"))
                    if (gate.path("domain").asText().equalsIgnoreCase(active.path("domain").asText())) count++;
                if (!gate.isMissingNode() && count < gate.path("min").asInt()) continue;
                gainHope += reward.path("gainHope").asInt();
                int clear = reward.path("clearArmor").asInt();
                if (clear > 0) {
                    int cleared = Math.min(armorBeforeRewards, clear);
                    armorBeforeRewards -= cleared;
                    gainHope += overflowGain(before, next, clear, cleared);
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
        for (JsonNode selected : result.path("applied")) {
            if (!selected.path("key").asText().startsWith("effect:")) continue;
            for (JsonNode effect : before.path("effects")) {
                if (!selected.path("key").asText().equals("effect:" + effect.path("id").asText())
                        || !effect.path("protectionZone").asBoolean()) continue;
                advanceProtectionZone(effect, changed);
                report += "\nZone of Protection: reduced damage by "
                        + effect.path("mitigation").path(0).path("reduce").asInt() + "; increased the shared Protection value.";
            }
        }
        if (result.path("final").asInt() >= 3) {
            changed.putAll(removeSourceSevereEffects(actor, result.path("final").asInt()));
            JsonNode ending = changed.get(actor.getId());
            if (ending != null && ending != next) {
                java.util.Set<String> retained = new java.util.HashSet<>();
                for (JsonNode effect : ending.path("effects")) retained.add(effect.path("id").asText());
                if (next.path("effects") instanceof ArrayNode effects)
                    for (int i = effects.size() - 1; i >= 0; i--)
                        if (effects.path(i).path("endOnSourceSevere").asBoolean()
                                && !retained.contains(effects.path(i).path("id").asText())) effects.remove(i);
            }
            // Task K2: the damaged sheet itself is saved from `next`, so its own v2 source ends run on it too.
            HostEffectLifecycle.afterSourceDamage(next, actor.getId(), actor.getId(), result.path("final").asInt(), campaign);
        }
        changed.put(actor.getId(), next);
        if (fearGrant > 0) report += "\n" + fearSource + ": gave the GM " + fearGrant + " Fear.";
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
        String key = request.path("key").asText();
        JsonNode rule = MAPPER.createObjectNode();
        int hopeCost = 1;
        boolean spentArmorUse = false;
        if (!key.isBlank()) {
            JsonNode source = featureSource(sheet, key);
            JsonNode auto = helpAllyAutomation(sheet, key, source);
            JsonNode action = featureDefinition(auto, request.path("actionId").asText(), false);
            if (action == null || !action.path("helpAlly").isObject()
                    || key.startsWith("card:") && !activeCardKey(sheet, key))
                throw new IllegalArgumentException("This Help feature is no longer available. Reopen Help an Ally.");
            rule = action.path("helpAlly");
            hopeCost = action.path("cost").path("hope").asInt();
            applyFeatureCost(sheet, action.path("cost"));
            if (!action.has("usesSource") || action.path("usesSource").asBoolean()) {
                useFeatureLimit(sheet, key, effectiveFeatureUses(sheet, key, auto.path("uses")));
                spentArmorUse = key.startsWith("armor:") && auto.path("helpAllyEvasion").asInt() > 0;
            }
            if (action.has("uses")) useFeatureLimit(sheet, key + ":action:" + action.path("id").asText(), action.path("uses"));
        } else applyFeatureCost(sheet, MAPPER.createObjectNode().put("hope", 1));
        int die = rule.has("die") ? HelpAllyRules.die(rule.path("die")) : 6;
        ObjectNode message = giveHelp(actor, sheet, ally, target, key.isBlank() ? null : key.substring(key.indexOf(':') + 1), die,
                rule.path("spellcastOnly").asBoolean(), hopeCost, spentArmorUse);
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
     * ally's roll with it is sent first through the ordinary roll path; the helper's v1 and v2 declarations are both read.
     * {@code feature} names the help's source (null for the standard help); {@code hopeCost} is the Hope it cost and
     * {@code spentArmorUse} whether it was the v1 armor's own help action that marked the armor's use.
     */
    private ObjectNode giveHelp(Campaign.Actor actor, ObjectNode sheet, Campaign.Actor ally, ObjectNode target, String feature, int ownDie,
                                boolean spellcastOnly, int hopeCost, boolean spentArmorUse) throws IOException {
        int die = helpAllyDie(sheet, ownDie);
        ObjectNode effect = HelpAllyRules.v2Effect("help-" + java.util.UUID.randomUUID(), actor.getId(), actor.getName(), die,
                spellcastOnly, helpExperiences(sheet));
        target.withArray("effects").add(effect);
        List<String> report = new ArrayList<>();
        report.add(actor.getName() + " helps " + ally.getName() + " with a d" + die
                + " advantage die" + (spellcastOnly ? " on a Spellcast action" : "")
                + (hopeCost > 0 ? " (spent " + hopeCost + " Hope)." : " (no Hope spent)."));
        int grantedEvasion = helperEvasion(sheet, target, hopeCost, spentArmorUse);
        if (grantedEvasion > 0) report.add("Helper: both characters gain +" + grantedEvasion + " Evasion until the end of the scene.");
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
     * The helper's Experiences the ally may add (v1 {@code helpAllyExperience} on a loadout card, task K1's v2 {@code helpExperiences}
     * marker), once per such card, as v1 added them.
     */
    private List<HelpAllyRules.Experience> helpExperiences(ObjectNode sheet) {
        List<HelpAllyRules.Experience> experiences = new ArrayList<>();
        for (JsonNode card : sheet.path("loadout")) {
            String name = card.path("name").asText();
            String cardKey = "card:" + name;
            SourceAutomation automation = sourceAutomation(cardKey, name, card.path("automation"));
            boolean offers = automation.isV1() ? automation.v1().path("helpAllyExperience").asBoolean()
                    : automation.isV2() && automation.validate("domain-cards", name).valid()
                    && !automation.validate("domain-cards", name).automation().steps("passive", "helpExperiences").isEmpty();
            if (offers) experiences.addAll(HelpAllyRules.experiences(sheet.path("experiences")));
        }
        return experiences;
    }

    /**
     * The Evasion the helper's active armor gives both characters for this help (0 for none), spending the armor's use: v1
     * {@code helpAllyEvasion} once per scene through the armor's usage (or the use its own help action already marked), task K1's v2
     * {@code helpEvasion} marker through its counter while that has a use left. Only a help that cost Hope gives it. The Helper effects
     * are added to both sheets.
     */
    private int helperEvasion(ObjectNode sheet, ObjectNode target, int hopeCost, boolean spentArmorUse) {
        JsonNode armor = sheet.path("activeArmor");
        if (!armor.isObject()) return 0;
        String armorName = armor.path("name").asText();
        String armorKey = "armor:" + armorName;
        SourceAutomation automation = sourceAutomation(armorKey, armorName, armor.path("automation"));
        int evasion = 0;
        if (automation.isV2()) evasion = hopeCost > 0 ? spendHelpEvasion(sheet, armor, automation, armorName) : 0;
        else {
            int amount = v1(automation).path("helpAllyEvasion").asInt();
            if (hopeCost > 0 && amount > 0 && (spentArmorUse || sheet.path("usage").path(armorKey).path("used").asInt() == 0)) {
                if (!spentArmorUse) useFeatureLimit(sheet, armorKey, MAPPER.createObjectNode().put("max", 1).put("per", "scene"));
                evasion = amount;
            }
        }
        if (evasion <= 0) return 0;
        for (ObjectNode recipient : List.of(sheet, target)) {
            ObjectNode bonus = recipient.withArray("effects").addObject().put("id", "helper-" + java.util.UUID.randomUUID())
                    .put("name", "Helper").put("source", armorName).put("kind", "buff")
                    .put("until", "scene").put("text", "+" + evasion + " Evasion until the end of the scene.");
            bonus.putArray("modifiers").addObject().put("stat", "evasion").put("value", evasion);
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
     * The help's advantage die: its own {@code sides}, raised by the helper's v1 {@code helpAllyDie} overrides of its sources and (task
     * K1) the {@code helpDie} declarations of its active v2 sources whose rule condition holds.
     */
    private int helpAllyDie(ObjectNode sheet, int ownDie) throws IOException {
        int sides = ownDie;
        Map<String, JsonNode> sources = new java.util.LinkedHashMap<>();
        for (String field : List.of("features", "heritage", "loadout", "activeWeapons", "inventory")) {
            String prefix = switch (field) {
                case "loadout" -> "card:";
                case "activeWeapons" -> "weapon:";
                case "inventory" -> "item:";
                default -> "feat:";
            };
            for (JsonNode source : sheet.path(field)) {
                if (source.path("permanentlyVaulted").asBoolean()
                        || field.equals("inventory") && source.path("qty").asInt() <= 0) continue;
                sources.put(prefix + source.path("name").asText(), source);
                JsonNode borrowed = source.path("borrowedCard");
                if (field.equals("loadout") && source.path("name").asText().equals("Copycat") && borrowed.isObject()) {
                    Campaign.Actor original = campaign.actor(borrowed.path("sourceActorId").asText());
                    String name = borrowed.path("card").path("name").asText();
                    if (original != null && !original.isDisabled() && hasPlayerSheet(original)
                            && CopycatCards.activeCard(storedSheet(original.getId()), name) != null) {
                        String key = "card:Copycat/" + name;
                        sources.put(key, featureSource(sheet, key));
                    }
                }
            }
        }
        JsonNode armor = sheet.path("activeArmor");
        if (armor.isObject()) sources.put("armor:" + armor.path("name").asText(), armor);
        for (JsonNode effect : sheet.path("effects")) {
            Campaign.Actor owner = campaign.actor(effect.path("sourceActorId").asText());
            if (owner != null && owner.isDisabled()) continue;
            for (JsonNode feature : effect.path("features"))
                sources.put("feat:" + feature.path("name").asText(), feature);
            if (effect.path("weapon").isObject()) {
                sources.keySet().removeIf(key -> key.startsWith("weapon:"));
                JsonNode weapon = effect.path("weapon");
                sources.put("weapon:" + weapon.path("name").asText(), weapon);
            }
        }
        for (var entry : sources.entrySet()) {
            JsonNode source = entry.getValue();
            JsonNode override = helpAllyAutomation(sheet, entry.getKey(), source).path("helpAllyDie");
            if (override.isObject() && sheet.path("hp").path("on").asInt() >= override.path("markedHp").asInt())
                sides = Math.max(sides, HelpAllyRules.die(override.path("die")));
        }
        // Task K1: the v2 declarations, evaluated like the browser's (their rule condition reads the helper's tracks).
        for (dmmt.online.automation.PassiveStatFold.PassiveOperation operation : CharacterSheetRules.lifecycleFold(sheet, campaign.getFear(),
                CharacterSheetRules.disabledActors(campaign)).activePassiveOperations("helpDie"))
            if (HelpAllyRules.DICE.contains(operation.operation().path("die").asInt()))
                sides = Math.max(sides, operation.operation().path("die").asInt());
        return sides;
    }

    private JsonNode helpAllyAutomation(ObjectNode sheet, String key, JsonNode source) {
        if (key.startsWith("feat:")) {
            // Granted Companion rules belong to the beastform, not the same-named Ranger feature.
            for (JsonNode effect : sheet.path("effects")) for (JsonNode feature : effect.path("features"))
                if (feature == source) return storedV1(feature.path("automation"));
        }
        return v1Automation(key, source.path("name").asText(), source.path("automation"));
    }

    private synchronized void resolveCardOptionRoll(Campaign.Actor actor, JsonNode request) throws IOException {
        if (!(request instanceof ObjectNode input)) throw new IllegalArgumentException("Invalid card roll.");
        String ref = input.path("ref").asText();
        if (ref.isBlank() || ref.length() > 80) throw new IllegalArgumentException("The card roll needs a request identifier.");
        String reference = sessionId + ":card:" + actor.getId() + ":" + ref;
        if (invisibilityRolls.containsKey(reference)) return;
        ObjectNode sheet = storedSheet(actor.getId());
        List<String> tags = List.of(input.path("source").asText().split(","));
        boolean damage = tags.contains("damage");
        if (!damage && (!"duality".equals(input.path("kind").asText()) || !input.path("expression").asText()
                .matches("^(?:2d12|1d(?:12|20)\\+1d(?:12|20))(?:[+-](?:\\d*d\\d+|\\d+))*$")))
            throw new IllegalArgumentException("This option requires a real Duality action roll.");
        String weaponName = input.path("weapon").asText();
        JsonNode weapon = null;
        for (JsonNode candidate : sheet.path("activeWeapons"))
            if (weaponName.equals(candidate.path("name").asText())) weapon = candidate;
        for (JsonNode effect : sheet.path("effects"))
            if (weaponName.equals(effect.path("weapon").path("name").asText())) weapon = effect.path("weapon");
        if (weapon != null) weapon = profiledWeapon(sheet, weapon, tags);
        ObjectNode run = null;
        List<String> lines = new ArrayList<>();
        List<JsonNode> definitions = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        java.util.Set<String> selected = new java.util.HashSet<>();
        java.util.Set<String> dmEffectUses = new java.util.HashSet<>();
        java.util.Set<String> dmExclusiveEffects = new java.util.HashSet<>();
        for (JsonNode selection : input.path("hostOptions")) {
            String key = selection.path("key").asText();
            String id = selection.path("id").asText();
            if (!selected.add(key + ":" + id)) throw new IllegalArgumentException("Duplicate card roll option.");
            JsonNode source = featureSource(sheet, key);
            // Task R2: v1 roll options through the P4 accessor; a v2 source's options commit through its automation batch.
            JsonNode automation = key.startsWith("effect:") ? storedV1(source.path("automation"))
                    : v1Automation(key, source.path("name").asText(), source.path("automation"));
            JsonNode definition = null;
            for (JsonNode option : automation.path("rollOptions"))
                if (id.equals(option.path("id").asText())) definition = option;
            if (definition == null) throw new IllegalArgumentException("This card roll option is no longer available.");
            boolean dmManaged = key.startsWith("effect:") && source.path("dmManaged").asBoolean();
            if (source.has("helpAlly") && definition.has("exclusive") && !dmExclusiveEffects.add("tactician-experience"))
                throw new IllegalArgumentException("Choose only one helper Experience.");
            if (dmManaged && definition.has("exclusive") && !dmExclusiveEffects.add(key))
                throw new IllegalArgumentException("Choose only one option from this effect.");
            if (dmManaged && !source.has("dmConsumeOnRoll")) dmEffectUses.add(key.substring("effect:".length()));
            if (key.startsWith("card:") && !activeCardKey(sheet, key))
                throw new IllegalArgumentException("This card must be in the active loadout.");
            boolean actionRoll = "duality".equals(definition.path("roll").asText()) && "duality".equals(input.path("kind").asText())
                    && (tags.contains("action") || tags.contains("reaction"));
            if (!actionRoll && !tags.contains(definition.path("roll").asText())
                    || definition.has("weapon") && (weapon == null || tags.contains("spelldamage")))
                throw new IllegalArgumentException("This option requires a matching equipped weapon roll.");
            if (definition.path("deathrun").asBoolean()) {
                for (JsonNode effect : sheet.path("effects"))
                    if (key.equals("effect:" + effect.path("id").asText()) && effect.path("deathrun").asBoolean())
                        run = (ObjectNode) effect;
                if (run == null || !input.path("deathrun").path("effectId").asText().equals(run.path("id").asText())
                        || !input.path("deathrun").path("count").isInt()
                        || input.path("deathrun").path("count").asInt() != run.path("counter").path("value").asInt())
                    throw new IllegalArgumentException("Deathrun changed. Reopen its damage window.");
                int proficiency = run.has("deathrunRoll") ? run.path("deathrunRemaining").size() - 1
                        : CharacterSheetRules.deathrunProficiency(sheet, campaign) + 1 - run.path("counter").path("value").asInt();
                if (proficiency <= 0) throw new IllegalArgumentException("Deathrun is exhausted. End Run before rolling damage.");
                if (!run.has("deathrunRoll")) BoneValorRules.validateWeaponDice(input, weapon, proficiency, sheet,
                        HostWeaponRules.v2DamagePools(weapon, weaponFold(sheet)));
            }
            if (definition.has("endEffect") && !DruidEffects.hasEffect(sheet, definition.path("endEffect").asText()))
                throw new IllegalArgumentException("This prepared effect is no longer active.");
            if (definition.has("dice")) {
                String die = definition.path("dice").asText();
                String expected = (dmManaged ? definition.path("value").asInt() : 0) + (die.startsWith("-") ? "" : "+") + die;
                boolean contributed = false;
                for (JsonNode part : input.path("contributions"))
                    if ((dmManaged ? part.path("label").asText().equals(source.path("name").asText())
                            : part.path("label").asText().contains(definition.path("label").asText()))
                            && (expected.equals(part.path("expression").asText())
                            || dmManaged && ("(" + expected + ")*2").equals(part.path("expression").asText())))
                        contributed = true;
                if (!contributed) throw new IllegalArgumentException("The selected prepared damage dice must be rolled.");
            }
            if (dmManaged && !definition.has("dice")) {
                String expected = String.valueOf(definition.path("value").asInt());
                boolean contributed = false;
                for (JsonNode part : input.path("contributions"))
                    if (part.path("label").asText().equals(source.path("name").asText())
                            && (expected.equals(part.path("expression").asText())
                            || ("(" + expected + ")*2").equals(part.path("expression").asText()))) contributed = true;
                if (!contributed) throw new IllegalArgumentException("The selected effect bonus must be included.");
            }
            if (source.has("helpAlly") && definition.has("value")) {
                String expected = String.valueOf(definition.path("value").asInt());
                String label = optionContributionLabel(source.path("name").asText(), definition.path("label").asText());
                boolean contributed = false;
                for (JsonNode part : input.path("contributions"))
                    if (label.equals(part.path("label").asText()) && expected.equals(part.path("expression").asText()))
                        contributed = true;
                if (!contributed) throw new IllegalArgumentException("Include the selected helper Experience bonus.");
            }
            if (definition.has("resourceMultiplier")) {
                JsonNode multiplier = definition.path("resourceMultiplier");
                int bonus = Math.multiplyExact(sheet.path("resources").path(multiplier.path("resource").asText()).asInt(),
                        multiplier.path("value").asInt());
                boolean contributed = false;
                for (JsonNode part : input.path("contributions"))
                    if (part.path("label").asText().contains(definition.path("label").asText())
                            && String.valueOf(bonus).equals(part.path("expression").asText())) contributed = true;
                if (bonus <= 0 || !contributed)
                    throw new IllegalArgumentException("The token bonus changed. Reopen this action roll.");
            }
            applyFeatureCost(sheet, definition.path("cost"));
            useFeatureLimit(sheet, key, automation.path("uses"));
            definitions.add(definition);
            keys.add(key);
        }
        JsonNode actionSource = null;
        JsonNode actionDefinition = null;
        String actionKey = null;
        if (input.path("hostAction").isObject()) {
            String key = input.path("hostAction").path("key").asText();
            actionSource = featureSource(sheet, key);
            // v1 hostRollAction, read through the P4 accessor (G2c): a v2 source pays its requested roll's costs through its own
            // automation batch after the send, so it never asks the host to.
            SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation(key, actionSource.path("name").asText(), null),
                    actionSource.path("automation"));
            if (!resolved.isV1()) throw new IllegalArgumentException("This card requires its action roll.");
            JsonNode automation = resolved.v1();
            JsonNode definition = featureDefinition(automation, input.path("hostAction").path("id").asText(), false);
            if (definition == null || !definition.path("hostRollAction").asBoolean() || !activeCardKey(sheet, key)
                    || !"duality".equals(input.path("kind").asText()) || tags.contains("reaction")
                    || !tags.contains("featureAction:" + key + ":" + definition.path("id").asText())
                    || !tags.contains("spellcast".equals(definition.path("actionRoll").path("trait").asText())
                        ? "spellcast" : "trait:" + definition.path("actionRoll").path("trait").asText()))
                throw new IllegalArgumentException("This card requires its action roll.");
            definition = ArcanaSageRules.selectAmount(definition, input.path("hostAction"), sheet);
            applyFeatureCost(sheet, definition.path("cost"));
            useFeatureLimit(sheet, key, automation.path("uses"));
            actionDefinition = definition;
            actionKey = key;
        }
        if (definitions.isEmpty() && actionSource == null) throw new IllegalArgumentException("No transactional card option was selected.");
        ResolvedDice resolved = run != null && run.path("deathrunRoll").isObject() ? null : resolveDice(input);
        JsonNode source = actionSource == null ? MAPPER.createObjectNode().put("name", weaponName) : actionSource;
        ObjectNode roll;
        if (resolved == null) {
            if (!weaponName.equals(run.path("deathrunRoll").path("weapon").asText()))
                throw new IllegalArgumentException("Continue Deathrun with the weapon used for its first damage roll.");
            roll = BoneValorRules.continueDeathrun(run, input.path("deathrunRemove"));
            roll.put("id", nextChatId()).put("ts", System.currentTimeMillis());
            roll.put("label", input.path("label").asText("Deathrun damage"));
            roll.putObject("featureRoll").put("name", "Deathrun").put("result", roll.path("total").asInt())
                    .put("consequence", "Removed one chosen weapon die; reused the remaining first-roll damage.");
        } else {
            roll = featureRollMessage(actor, source, input.path("label").asText("Roll"), resolved.result());
            putDiceBreakdown(roll, resolved);
        }
        ObjectNode deathrunSheet = run != null && !run.has("deathrunRoll") ? sheet.deepCopy() : null;
        int deathrunProficiency = deathrunSheet == null ? 0
                : CharacterSheetRules.deathrunProficiency(sheet, campaign) + 1 - run.path("counter").path("value").asInt();
        roll.put("ref", ref).put("source", input.path("source").asText());
        if (actionDefinition != null && actionDefinition.has("castTokens"))
            roll.putObject("spentTokens").put("key", actionKey).put("amount", actionDefinition.path("selectedAmount").asInt());
        if (!weaponName.isBlank()) roll.put("weapon", weaponName);
        if ("duality".equals(input.path("kind").asText())) {
            roll.put("kind", "duality").put("rewardClaimed", false);
            if (input.path("difficulty").isInt()) roll.set("difficulty", input.path("difficulty"));
        }
        HelpAllyRules.applyRoll(sheet, input, roll, config.maxDice(), diceRandom);
        applyDomainSuccess(sheet, actor, roll);
        for (int i = 0; i < definitions.size(); i++) {
            JsonNode definition = definitions.get(i);
            if (definition.path("steps").isArray())
                applyFeatureSteps(sheet, definition.path("steps"), definition.path("label").asText(), actor, keys.get(i), lines);
            if (definition.has("effect")) {
                if (DruidEffects.hasEffect(sheet, definition.path("effect").path("name").asText()))
                    throw new IllegalArgumentException("This run is already active. End it before starting another.");
                ArrayNode steps = MAPPER.createArrayNode();
                steps.addObject().put("op", "effect").set("effect", definition.path("effect"));
                applyFeatureSteps(sheet, steps, definition.path("label").asText(), actor, keys.get(i), lines);
            }
            if (definition.has("endEffect")) removeEffects(sheet, definition.path("endEffect").asText(), null, null);
            if (definition.path("extraHopeDie").isObject())
                applyExtraHopeDie(sheet, roll, definition.path("label").asText(), definition.path("extraHopeDie"), lines);
        }
        if (damage && sheet.path("effects") instanceof ArrayNode effects) {
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.path(i);
                boolean preserved = definitions.stream().anyMatch(d -> d.path("preserveEffect").asText().equals(effect.path("name").asText()));
                if (effect.path("endOnDealtDamage").asBoolean() && !preserved) effects.remove(i);
            }
        }
        if (run != null) {
            int count = run.path("counter").path("value").asInt();
            if (!run.has("deathrunRoll")) {
                ObjectNode first = BoneValorRules.deathrunSnapshot(roll, input, weapon, deathrunProficiency, deathrunSheet,
                        HostWeaponRules.v2DamagePools(weapon, weaponFold(deathrunSheet)));
                run.set("deathrunRoll", first);
                ArrayNode remaining = run.putArray("deathrunRemaining");
                for (int index : BoneValorRules.keptWeaponDice(first.path("breakdown").path(0))) remaining.add(index);
            }
            roll.putObject("deathrun").put("effectId", run.path("id").asText()).put("count", count);
            run.withObject("/counter").put("value", count + 1);
            run.put("text", "Damage rolls used: " + (count + 1) + ". Next weapon damage has "
                    + Math.max(0, run.path("deathrunRemaining").size() - 1) + " dice. End Deathrun when no targets remain.");
        }
        lines.addAll(ArcanaSageRules.finishForms(sheet, roll));
        // Task G3a: the v2 effect lifecycle's events of this roll (damage.dealt keeps an effect whose own option preserves it).
        lines.addAll(HostEffectLifecycle.afterRoll(sheet, actor.getId(), roll, campaign).lines());
        dmEffectUses.addAll(DmCustomEffects.matchingRolls(sheet, tags, "duality".equals(input.path("kind").asText())));
        DmCustomEffects.consume(sheet, dmEffectUses);
        if (!lines.isEmpty()) roll.putObject("featureRoll").put("name", "Card automation")
                .put("result", roll.path("total").asInt()).put("consequence", String.join(" ", lines));
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), sheet);
        commitFeatureSheets(changed, roll, true);
        sessionRolls.add(rollKey(roll.path("id").asLong(), roll.path("ts").asLong()));
        invisibilityRolls.put(reference, roll.deepCopy());
        sendFeatureState(actor, sheet);
        deliver(roll, null, false);
    }

    /** Rolls one extra Hope die for a Duality roll and keeps the higher of it and the normal Hope die. */
    private void applyExtraHopeDie(ObjectNode sheet, ObjectNode roll, String label, JsonNode rule, List<String> lines) {
        // Shared with the v2 after-roll dualityDice extraDie (task G2e), so both paths change a roll identically.
        PostedRollEdits.extraDualityDie(roll, "hope", label, config.maxDice(), diceRandom, lines);
        String dismiss = rule.path("dismiss").asText();
        if (!dismiss.isBlank() && sheet.path("resources").path(rule.path("resource").asText()).asInt() <= 0) {
            sheet.withObject("/resources").put(dismiss, 0);
            lines.add("No extra Hope dice remain; the Divine Manifestation disappears.");
        }
    }

    private boolean activeCardKey(ObjectNode sheet, String key) {
        if (key.equals("card:Resurrection") && sheet.path("resurrectionVaulted").asBoolean()) return false;
        for (JsonNode card : sheet.path("loadout"))
            if (!card.path("permanentlyVaulted").asBoolean()
                    && (key.equals("card:" + card.path("name").asText()) || key.startsWith("card:" + card.path("name").asText() + "/"))) return true;
        return false;
    }

    private boolean applyDomainSuccess(ObjectNode sheet, Campaign.Actor actor, ObjectNode roll) throws IOException {
        List<String> tags = List.of(roll.path("source").asText().split(","));
        if (!"duality".equals(roll.path("kind").asText()) || !tags.contains("spellcast") || tags.contains("reaction")) return false;
        boolean changed = false;
        for (String key : tags) {
            if (!key.startsWith("card:") || !activeCardKey(sheet, key)) continue;
            JsonNode source = featureSource(sheet, key);
            // v1 spellcastSuccessSteps, read through the P4 accessor (G2c). A v2 source's success steps are an automatic after-roll
            // rule, which the roller's sheet runs and commits through its automation batch.
            SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation(key, source.path("name").asText(), null),
                    source.path("automation"));
            if (!resolved.isV1()) continue;
            JsonNode automation = resolved.v1();
            if (!automation.path("spellcastSuccessSteps").isArray()) continue;
            JsonNode difficulty = automation.path("spellcastDifficulty");
            if (!difficulty.isInt()) throw new IllegalArgumentException("Automatic spell activation needs a known difficulty.");
            roll.set("difficulty", difficulty);
            if (roll.path("rolls").path(0).asInt() != roll.path("rolls").path(1).asInt()
                    && roll.path("total").asInt() < difficulty.asInt()) continue;
            applyFeatureSteps(sheet, automation.path("spellcastSuccessSteps"), source.path("name").asText(), actor, key, new ArrayList<>());
            changed = true;
        }
        return changed;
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
        report.add(request.path("report").asText("Completed rest."));
        // Task Z2: the operations the rest's v2 rules staged on other characters, applied to their saved sheets in this transaction.
        if (request.path("result").has("allies")) applyRestAllies(actor, before, next, request.path("result").path("allies"), changed, report);
        for (JsonNode card : before.path("loadout")) {
            String key = "card:" + card.path("name").asText();
            JsonNode automation = v1Automation(key, card.path("name").asText(), card.path("automation"));
            for (JsonNode modifier : automation.path("rest").path("modifiers")) {
                int repair = modifier.path("repairAllies").asInt();
                if (repair <= 0) continue;
                for (JsonNode pick : request.path("picks")) {
                    if (!modifier.path("move").asText().equals(pick.path("move").asText()) || pick.path("ally").asBoolean()) continue;
                    for (Campaign.Actor ally : campaign.getActors()) {
                        if (ally.getId().equals(actor.getId()) || ally.isDisabled() || !hasPlayerSheet(ally)) continue;
                        ObjectNode sheet = changed.computeIfAbsent(ally.getId(), id -> {
                            try { return storedSheet(id); } catch (IOException e) { throw new FeatureIoException(e); }
                        });
                        int marked = sheet.path("armorTrack").path("on").asInt();
                        int cleared = Math.min(marked, repair);
                        sheet.withObject("/armorTrack").put("on", marked - cleared);
                        report.add("Armorer: " + ally.getName() + " cleared " + cleared + " Armor Slot.");
                        armorOverflowHope(sheet, repair, cleared, ally.getName() + ": ", report);
                    }
                }
            }
            for (JsonNode benefit : automation.path("rest").path("passives")) {
                String id = key + "|" + benefit.path("id").asText();
                if (!benefit.path("chooseAlly").asBoolean() || !request.path("options").path("passives").path(id).asBoolean()) continue;
                if (!"short".equals(kind)) throw new IllegalArgumentException("Recovery is a short-rest option.");
                Campaign.Actor ally = campaign.actor(request.path("options").path("allies").path(id).asText());
                if (ally == null || ally.isDisabled() || actor.getId().equals(ally.getId()) || !hasPlayerSheet(ally))
                    throw new IllegalArgumentException("Choose an active ally for Recovery.");
                applyFeatureCost(next, benefit.path("cost"));
                ObjectNode sheet = changed.computeIfAbsent(ally.getId(), targetId -> {
                    try { return storedSheet(targetId); } catch (IOException e) { throw new FeatureIoException(e); }
                });
                applyFeatureSteps(sheet, benefit.path("steps"), "Recovery", actor, key, report);
                report.add("Recovery: " + ally.getName() + " may choose exactly one long-rest move at their short rest.");
            }
        }
        ObjectNode message = chatMessage(actor.getOwnerId(), actor.getName(), null, String.join("\n", report));
        message.put("actorId", actor.getId());
        for (JsonNode card : before.path("loadout")) {
            String key = "card:" + card.path("name").asText();
            // Task RD1: a v1 action's downtime.table.forage or a v2 downtime action's restConfig forage.
            for (String move : hostDowntimeMoves(key, card, "domain-cards", "forage", request.path("picks")).keySet()) {
                long picks = java.util.stream.StreamSupport.stream(request.path("picks").spliterator(), false)
                        .filter(pick -> !pick.path("ally").asBoolean() && move.equals(pick.path("move").asText())).count();
                if (picks > 1) throw new IllegalArgumentException("Forage only once per rest.");
                if (picks == 0) continue;
                ensureForageCapacity(next, actor.getId());
                DiceRoller.Result forage = DiceRoller.roll("1d6", config.maxDice(), diceRandom);
                int face = forage.total();
                report.add("Forager: 1d6 = " + face + ".");
                if (face < 6) addForagedItem(next, actor.getId(), FORAGED_ITEMS.get(face - 1), report);
                else {
                    ArrayNode choices = MAPPER.createArrayNode();
                    for (String id : FORAGED_ITEMS) {
                        JsonNode item = foragedItem(id);
                        ObjectNode choice = choices.addObject().put("id", id).put("label", "Forager: " + item.path("name").asText())
                                .put("sourceOnly", true).put("exclusiveClaim", true);
                        choice.putArray("steps").addObject().put("op", "inventory").put("itemId", id);
                    }
                    attachActionBenefits(message, actor, next, MAPPER.createObjectNode().put("allowSourceOwner", true), choices);
                    report.add("Choose one foraged consumable using this message's buttons.");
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
     * {@code target}; an operation on the resting character itself is refused (the rest's own changes are in its sheet). v1's
     * Overflowing armor ({@code overflowHope}) of a character whose Armor Slots a rule cleared beyond the marked ones gives its Hope,
     * as v1's host gave it for Armorer.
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
            String label = run.path("label").asText(ruleId).strip();
            runs.addObject().put("source", key).put("rule", ruleId).put("operations", ops.size())
                    .put("label", label.isEmpty() ? ruleId : label.substring(0, Math.min(240, label.length())));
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
        for (JsonNode op : operations) {
            JsonNode ref = op.path("resource").path("resource");
            if (!"change".equals(op.path("type").asText()) || !"armor".equals(ref.path("track").asText()) || !"clear".equals(op.path("operation").asText()))
                continue;
            ObjectNode sheet = sheets.get(ref.path("actor").asText());
            // v1 Overflowing armor (overflowHope) of an ally, as v1's host gave it for Armorer; a v2 armor was handled by the batch.
            if (SourceAutomation.of(sheet.path("activeArmor").path("automation")).isV2()) continue;
            Campaign.Actor target = campaign.actor(ref.path("actor").asText());
            armorOverflowHope(sheet, op.path("requested").asInt(), op.path("amount").asInt(), (target == null ? "" : target.getName()) + ": ", report);
        }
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
     * ({@code act:<key>|<action or rule ID>}): {@code craft} (the consumable a recipe crafts) or {@code forage} (a forage roll). A v1
     * source names them in an action's {@code downtime} ({@code craft}, {@code table.forage}); a v2 source in the top-level
     * {@code restConfig} of a downtime action rule. Only a source one of the rest's {@code picks} names is read; an invalid v2 source
     * named that way refuses the rest (it is not silently skipped).
     */
    private Map<String, JsonNode> hostDowntimeMoves(String key, JsonNode row, String defaultCategory, String field, JsonNode picks) {
        Map<String, JsonNode> moves = new java.util.LinkedHashMap<>();
        boolean named = false;
        for (JsonNode pick : picks) named |= pick.path("move").asText().startsWith("act:" + key + "|");
        if (!named) return moves;
        String name = row.path("name").asText();
        SourceAutomation source = sourceAutomation(key, name, row.path("automation"));
        if (source.isV1()) {
            for (JsonNode action : source.v1().path("actions")) {
                JsonNode value = "craft".equals(field) ? action.path("downtime").path("craft") : action.path("downtime").path("table").path("forage");
                if ("craft".equals(field) ? value.isTextual() : value.asBoolean()) moves.put("act:" + key + "|" + action.path("id").asText(), value);
            }
            return moves;
        }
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
        if (!FORAGED_ITEMS.contains(id)) throw new IllegalArgumentException("Choose a Forager consumable.");
        java.nio.file.Path directory = host.compendiumDirectory();
        if (directory == null) throw new IllegalArgumentException("The consumable compendium is unavailable.");
        for (JsonNode entry : MAPPER.readTree(directory.resolve("consumables.json").toFile()).path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new IllegalArgumentException("The foraged consumable is missing from the compendium.");
    }

    private void ensureForageCapacity(ObjectNode sheet, String actorId) throws IOException {
        int carried = 0;
        for (Campaign.Actor actor : campaign.getActors()) {
            if (!hasPlayerSheet(actor)) continue;
            JsonNode inventory = (actorId.equals(actor.getId()) ? sheet : storedSheet(actor.getId())).path("inventory");
            for (JsonNode item : inventory)
                if (item.path("foraged").asBoolean() || item.path("name").asText().startsWith("Foraged "))
                    carried = Math.addExact(carried, Math.max(0, item.path("qty").asInt()));
        }
        if (carried >= 5) throw new IllegalArgumentException("The party can carry at most five foraged consumables. Use or remove one before foraging.");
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
            // Task RD1: a v1 action's downtime.craft or a v2 downtime action's restConfig craft.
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
                    report.add(name + ": crafted " + entry.path("name").asText() + ".");
                    addCatalogConsumable(next, entry, false, report);
                }
            }
        }
    }

    private JsonNode consumableEntry(String id) throws IOException {
        JsonNode consumables = catalogs().document("consumables");
        if (consumables != null) for (JsonNode entry : consumables.path("entries"))
            if (id.equals(entry.path("id").asText())) return entry;
        throw new IllegalArgumentException("The crafted consumable is missing from the compendium.");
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
        report.add("Added " + entry.path("name").asText() + " to inventory.");
    }

    private void resolveGlancingBlow(Campaign.Actor actor, ObjectNode sheet, JsonNode source, String key,
                                     JsonNode automation, JsonNode definition, ObjectNode attack, JsonNode requestedDamage) throws IOException {
        if (attack == null || !"duality".equals(attack.path("kind").asText())
                || !actor.getId().equals(attack.path("actorId").asText()))
            throw new IllegalArgumentException("Glancing Blow requires your own failed weapon attack.");
        String weaponName = attack.path("weapon").asText();
        JsonNode weapon = null;
        JsonNode replacement = null;
        for (JsonNode effect : sheet.path("effects"))
            if (effect.path("weapon").isObject()) { replacement = effect.path("weapon"); break; }
        if (replacement != null) {
            if (weaponName.equals(replacement.path("name").asText())) weapon = replacement;
        } else for (JsonNode candidate : sheet.path("activeWeapons"))
            if (weaponName.equals(candidate.path("name").asText())) { weapon = candidate; break; }
        if (weapon == null) throw new IllegalArgumentException("The attack's weapon is no longer equipped.");
        int proficiency = Math.max(1, (CharacterSheetRules.proficiencyTotal(sheet, campaign) + 1) / 2);
        String expression = weapon.path("damage").asText().replaceAll("\\s", "");
        if (!expression.matches("(?i)(?:\\d*d\\d+\\+)*\\d*d\\d+(?:[+-]\\d+)?"))
            throw new IllegalArgumentException("The attack's weapon has no valid damage dice.");
        // Task R2: the weapon's and the effects' damage pools through the P4 accessor (v1 damage fields of the stored copies, as
        // before, plus the v2 damageRules pools of the sheet's runnable sources, as the browser's damage dialog adds them).
        JsonNode weaponPool = storedV1(weapon.path("automation")).path("damage");
        int extra = weaponPool.path("extraDice").asInt();
        int drop = weaponPool.path("dropLowest").asInt();
        boolean maximumOnes = weaponPool.path("maximumOnes").asBoolean();
        for (JsonNode effect : sheet.path("effects")) {
            JsonNode pool = storedV1(effect).path("damage");
            if (pool.path("proficiencyOnly").asBoolean() && weapon.path("fixedDice").asBoolean()) continue;
            extra += pool.path("extraDice").asInt();
            drop += pool.path("dropLowest").asInt();
            maximumOnes |= pool.path("maximumOnes").asBoolean();
        }
        for (HostWeaponRules.Pool pool : HostWeaponRules.v2DamagePools(weapon, weaponFold(sheet))) {
            if (pool.proficiencyOnly() && weapon.path("fixedDice").asBoolean()) continue;
            extra += pool.extraDice();
            drop += pool.dropLowest();
            maximumOnes |= pool.maximumOnes();
        }
        var matcher = java.util.regex.Pattern.compile("(?i)(\\d*)d(\\d+)").matcher(expression);
        StringBuilder formula = new StringBuilder();
        while (matcher.find()) {
            int count = (weapon.path("fixedDice").asBoolean()
                    ? matcher.group(1).isEmpty() ? 1 : Integer.parseInt(matcher.group(1)) : proficiency) + extra;
            if (count < 1 || drop < 0 || drop >= count)
                throw new IllegalArgumentException("The attack's weapon damage pool is invalid.");
            matcher.appendReplacement(formula, count + "d" + matcher.group(2) + (drop > 0 ? "kh" + (count - drop) : ""));
        }
        matcher.appendTail(formula);
        ResolvedDice resolved = null;
        DiceRoller.Result result;
        if (!requestedDamage.isMissingNode()) {
            validateGlancingDamage(sheet, weapon, proficiency, extra, drop, requestedDamage);
            ObjectNode damageRequest = requestedDamage.deepCopy();
            damageRequest.put("source", "damage");
            if (maximumOnes) damageRequest.withObject("/damageRules").put("maximumOnes", true);
            resolved = resolveDice(damageRequest);
            result = resolved.result();
        } else {
            result = DiceRoller.roll(formula.toString(), config.maxDice(), diceRandom);
            if (maximumOnes) result = DiceRoller.maximumOnes(result, config.maxDice());
        }
        applyFeatureCost(sheet, definition.path("cost"));
        useFeatureLimit(sheet, key, effectiveFeatureUses(sheet, key, automation.path("uses")));
        ObjectNode damage = featureRollMessage(actor, source, "Glancing Blow - " + weaponName + " damage", result);
        if (resolved != null) putDiceBreakdown(damage, resolved);
        boolean magic = "magic".equals(weapon.path("damageType").asText())
                || List.of(requestedDamage.path("source").asText().split(",")).contains("magicdamage");
        damage.put("source", magic ? "damage,magicdamage" : "damage").put("weapon", weaponName);
        damage.putObject("linkedAttack").set("id", attack.path("id"));
        damage.withObject("/linkedAttack").set("ts", attack.path("ts"));
        damage.putObject("featureRoll").put("name", source.path("name").asText()).put("result", result.total())
                .put("consequence", "Marked 1 Stress. " + (magic ? "Magic" : "Physical")
                        + " weapon damage using half Proficiency rounded up (" + proficiency + ").");
        String recipient = attack.path("toId").asText(null);
        putRecipient(damage, recipient);
        attack.withArray("featureUses").add(actor.getId() + ":" + key + ":" + definition.path("id").asText());
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(actor.getId(), sheet);
        normalizeDeathChanges(changed);
        persistFeatureSheets(changed, attack, false, damage);
        sessionRolls.add(rollKey(damage.path("id").asLong(), damage.path("ts").asLong()));
        sendFeatureState(actor, sheet);
        broadcastRollUpdate(attack);
        deliver(damage, recipient, false);
    }

    private void validateGlancingDamage(ObjectNode sheet, JsonNode weapon, int proficiency, int extra, int drop,
                                        JsonNode damage) {
        JsonNode context = damage.path("weaponDamage");
        if (!damage.isObject() || !context.path("proficiency").isInt()
                || context.path("proficiency").asInt() != proficiency)
            throw new IllegalArgumentException("Proficiency changed. Reopen Glancing Blow's damage window.");
        int bonus = 0;
        boolean maximize = false;
        boolean doubleDamage = false;
        if (!context.path("options").isArray() || context.path("options").size() > 64)
            throw new IllegalArgumentException("Invalid damage options.");
        Set<String> selected = new java.util.HashSet<>();
        for (JsonNode option : context.path("options")) {
            String optionKey = option.path("key").asText().replaceFirst(":roll:[^:]+$", "");
            String id = option.path("id").asText();
            if (!selected.add(optionKey + ":" + id)) throw new IllegalArgumentException("Duplicate damage option.");
            // Prepared bonuses cannot change the weapon's proficiency, multiplier or maximization.
            if (id.startsWith("prepared:")) continue;
            JsonNode source;
            if (optionKey.startsWith("effect:")) {
                source = null;
                for (JsonNode effect : sheet.path("effects"))
                    if (optionKey.equals("effect:" + effect.path("id").asText())) source = effect;
                if (source == null) throw new IllegalArgumentException("The selected effect is no longer active.");
            } else source = featureSource(sheet, optionKey);
            JsonNode auto = optionKey.startsWith("effect:") ? storedV1(source) : v1Automation(optionKey,
                    source.path("name").asText(), source.path("automation"));
            JsonNode chosen = null;
            for (String field : List.of("rollOptions", "conditionalRollOptions"))
                for (JsonNode candidate : auto.path(field))
                    if (id.equals(candidate.path("id").asText()) && "damage".equals(candidate.path("roll").asText())) chosen = candidate;
            if (chosen == null) throw new IllegalArgumentException("The selected damage option is no longer available.");
            bonus += chosen.path("proficiency").asInt();
            maximize |= chosen.path("maximizeDie").asBoolean();
            doubleDamage |= chosen.path("multiplier").asInt() == 2;
        }
        // Task R2 (carried D2-c1): the selected v2 options ({source instance key, rule ID}), read through the P4 accessor: the
        // outgoingDamage step of each before-roll damage rule adds its Proficiency, maximizeDie and multiplier as a v1 option
        // does. A critical-only Proficiency is counted with the manually marked critical below, not here.
        JsonNode v2Options = context.path("v2Options");
        if (!v2Options.isMissingNode() && (!v2Options.isArray() || v2Options.size() > 64))
            throw new IllegalArgumentException("Invalid damage options.");
        for (JsonNode named : v2Options) {
            String sourceKey = named.path("source").asText(""), ruleId = named.path("rule").asText("");
            if (sourceKey.isEmpty() || ruleId.isEmpty() || !selected.add("v2\u0000" + sourceKey + "\u0000" + ruleId))
                throw new IllegalArgumentException("Duplicate damage option.");
            SourceAutomation.V2 rules = batchSourceRules(sheet, sourceKey, "");
            JsonNode step = null;
            boolean automatic = false;
            if (rules != null) for (SourceAutomation.Rule rule : rules.rules("roll")) {
                JsonNode trigger = rule.node().path("trigger");
                if (!ruleId.equals(rule.id()) || !"before".equals(trigger.path("phase").asText())
                        || !"damage".equals(trigger.path("on").asText())) continue;
                automatic = "automatic".equals(trigger.path("activation").asText());
                for (JsonNode candidate : rule.steps()) if ("outgoingDamage".equals(candidate.path("type").asText())) step = candidate;
            }
            if (step == null) throw new IllegalArgumentException("The selected damage option is no longer available.");
            boolean criticalMarked = damage.path("contributions").findValuesAsText("label").stream()
                    .anyMatch(label -> label.equals("Critical hit (maximum dice)"));
            // An automatic critical-only rule of a feature is counted by criticalProficiency below.
            if (!step.path("critical").asBoolean() || criticalMarked && !automatic) bonus += step.path("proficiency").asInt();
            maximize |= step.path("maximizeDie").asBoolean();
            doubleDamage |= step.path("multiplier").asInt() == 2;
        }
        // The normal dialog permits manually marking a critical, including critical-melee proficiency.
        int criticalBonus = 0;
        if (damage.path("contributions").findValuesAsText("label").stream().anyMatch(label -> label.equals("Critical hit (maximum dice)")))
            for (String field : List.of("features", "heritage"))
                for (JsonNode feature : sheet.path(field))
                    criticalBonus += criticalProficiency(SourceAutomation.of(feature.path("automation")),
                            field.equals("heritage") ? "ancestries" : "classes", feature.path("name").asText());
        if (!context.path("proficiencyBonus").isInt()
                || context.path("proficiencyBonus").asInt() != bonus + criticalBonus
                || context.path("multiplier").asInt() != (doubleDamage ? 2 : 1)
                || context.has("maximizeDie") && (!maximize || !context.path("maximizeDie").isInt()
                    || context.path("maximizeDie").asInt() < 0))
            throw new IllegalArgumentException("The weapon damage options changed. Reopen the damage window.");
        String expression = weapon.path("damage").asText().replaceAll("\\s", "");
        var matcher = java.util.regex.Pattern.compile("(?i)(\\d*)d(\\d+)").matcher(expression);
        StringBuilder base = new StringBuilder();
        while (matcher.find()) {
            int count = (weapon.path("fixedDice").asBoolean()
                    ? matcher.group(1).isEmpty() ? 1 : Integer.parseInt(matcher.group(1)) : proficiency + bonus + criticalBonus) + extra;
            if (count < 1 || drop < 0 || drop >= count) throw new IllegalArgumentException("Invalid weapon damage pool.");
            matcher.appendReplacement(base, count + "d" + matcher.group(2) + (drop > 0 ? "kh" + (count - drop) : ""));
        }
        matcher.appendTail(base);
        String expected = base.toString();
        var simple = java.util.regex.Pattern.compile("(?i)^(\\d+d\\d+(?:kh\\d+)?)([+-]\\d+)?$").matcher(expected);
        if (simple.matches()) expected = simple.group(1);
        int index = context.path("maximizeDie").asInt(-1);
        if (index >= 0) expected = maximizeWeaponDamageDie(expected, index);
        if (doubleDamage) expected = "(" + expected + ")*2";
        JsonNode first = damage.path("contributions").path(0);
        String expectedLabel = weapon.path("name").asText() + " damage (Proficiency " + (proficiency + bonus + criticalBonus) + ")";
        if (!expected.equals(first.path("expression").asText())
                || !expectedLabel.substring(0, Math.min(120, expectedLabel.length())).equals(first.path("label").asText()))
            throw new IllegalArgumentException("Weapon damage must use half current Proficiency rounded up.");
    }

    /**
     * The critical-hit Proficiency a source adds to a manually marked critical (read through the P4 accessor): v1
     * {@code criticalMelee.proficiency}, or v2 (task F4) the critical-only {@code outgoingDamage} Proficiency of its automatic
     * before-roll damage rules. Like the v1 read, the weapon's range is not checked here.
     */
    static int criticalProficiency(SourceAutomation automation, String category, String name) {
        if (automation.isV1()) return automation.v1().path("criticalMelee").path("proficiency").asInt();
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

    private String maximizeWeaponDamageDie(String expression, int index) {
        var matcher = java.util.regex.Pattern.compile("(?i)(\\d*)d(\\d+)(?:kh(\\d+))?").matcher(expression);
        StringBuilder result = new StringBuilder();
        int offset = 0;
        while (matcher.find()) {
            int count = matcher.group(1).isEmpty() ? 1 : Integer.parseInt(matcher.group(1));
            int sides = Integer.parseInt(matcher.group(2));
            int kept = matcher.group(3) == null ? count : Integer.parseInt(matcher.group(3));
            if (index >= offset && index < offset + count) {
                int remaining = count - 1;
                matcher.appendReplacement(result, (remaining > 0 ? remaining + "d" + sides
                        + (kept < count ? "kh" + (kept - 1) : "") + "+" : "") + sides);
            }
            offset += count;
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static final class FeatureIoException extends RuntimeException {
        FeatureIoException(IOException cause) { super(cause); }
    }

    private void resolveWarlockAction(ObjectNode sheet, JsonNode action, JsonNode request, List<String> report) {
        if (action.path("menacingReach").asBoolean()) {
            JsonNode primary = null;
            for (JsonNode weapon : sheet.path("activeWeapons"))
                if ("Primary".equals(weapon.path("slot").asText())) primary = weapon;
            if (primary == null) throw new IllegalArgumentException("Equip a primary weapon first.");
            List<String> ranges = List.of("Melee", "Very Close", "Close", "Far", "Very Far");
            int index = -1;
            for (int i = 0; i < ranges.size(); i++)
                if (ranges.get(i).equalsIgnoreCase(primary.path("range").asText())) index = i;
            if (index < 0) throw new IllegalArgumentException("The primary weapon has no supported range.");
            for (JsonNode effect : sheet.path("effects"))
                if ("Menacing Reach".equals(effect.path("name").asText()))
                    throw new IllegalArgumentException("Menacing Reach is already active.");
            String range = ranges.get(Math.min(index + 1, ranges.size() - 1));
            String text = primary.path("name").asText() + " reach: " + range
                    + " (normally " + primary.path("range").asText() + "). Ends after a successful attack with this weapon.";
            sheet.withArray("effects").addObject().put("id", "f" + java.util.UUID.randomUUID())
                    .put("name", "Menacing Reach").put("kind", "buff").put("until", "manual")
                    .put("source", "Menacing Reach").put("text", text);
            report.add("Spent 1 Favor. " + text);
            return;
        }
        String mode = action.path("patronDice").asText();
        if (mode.isEmpty() && !action.path("spendFavor").asBoolean()) return;
        JsonNode input = request.path("amount");
        boolean vengeance = "vengeance".equals(mode);
        int max = vengeance ? sheet.path("hp").path("slots").asInt() : sheet.path("resources").path("favor").asInt();
        if (!input.isInt() || input.asInt() < 1 || input.asInt() > max)
            throw new IllegalArgumentException("Enter a whole number from 1 to " + max + (vengeance ? " HP marked." : " Favor."));
        int amount = input.asInt();
        if (!vengeance) applyFeatureCost(sheet, MAPPER.createObjectNode().put("favor", amount));
        if (action.path("spendFavor").asBoolean()) {
            report.add("Spent " + amount + " Favor after a successful action roll with Hope; the target marks " + amount + " Stress.");
            return;
        }
        int sides = sheet.path("level").asInt(1) >= 5 ? 8 : 6;
        DiceRoller.Result dice = DiceRoller.roll(amount + "d" + sides, config.maxDice(), diceRandom);
        report.add("Spent " + (vengeance ? 1 : amount) + " Favor. Rolled " + dice.expression() + ": " + dice.rolls() + ".");
        int hits = (int) dice.rolls().stream().filter(n -> n >= 4).count();
        switch (mode) {
            case "heal" -> {
                ObjectNode hp = requireTrack(sheet, "hp");
                int before = hp.path("on").asInt();
                hp.put("on", Math.max(DeathMoves.hpHealingFloor(sheet), before - hits));
                report.add(hits + " results of 4+: cleared " + (before - hp.path("on").asInt()) + " HP.");
            }
            case "vengeance" -> report.add("For " + amount + " HP marked from the attack, the attacker marks " + hits + " HP (one per 4+).");
            case "ire" -> report.add("Highest result: " + dice.rolls().stream().mapToInt(Integer::intValue).max().orElseThrow()
                    + ". Target that many creatures within Close range; each target marks 1 HP.");
            default -> throw new IllegalArgumentException("Unsupported Patron Dice action.");
        }
    }

    private void editDamageDice(ObjectNode roll, JsonNode definition, JsonNode request, List<String> reportLines) {
        editDamageDice(roll, definition, request, reportLines, config.maxDice(), diceRandom);
    }

    /** v1's damageDice roll trigger edit of the posted roll; static so the I4b host parity test runs this v1 path itself. */
    static void editDamageDice(ObjectNode roll, JsonNode definition, JsonNode request, List<String> reportLines, int maxDice,
                               java.util.Random diceRandom) {
        if (!roll.path("rolls").equals(request.path("expectedDice")))
            throw new IllegalArgumentException("The damage dice changed. Reopen this action from the updated roll.");
        JsonNode selection = request.path("dice");
        if (definition.path("rerollAnyDie").asBoolean() && selection.size() != 1)
            throw new IllegalArgumentException("Select exactly one die for the luck charm.");
        boolean reroll = "reroll".equals(definition.path("damageDice").asText());
        if (!selection.isArray() || selection.isEmpty() || selection.size() > maxDice || !reroll && selection.size() != 1)
            throw new IllegalArgumentException(reroll ? "Select at least one damage die." : "Select exactly one damage die.");
        java.util.Set<Integer> selected = new java.util.HashSet<>();
        for (JsonNode index : selection) {
            if (!index.isInt() || index.asInt() < 0 || index.asInt() >= roll.path("rolls").size() || !selected.add(index.asInt()))
                throw new IllegalArgumentException("Select distinct dice from this damage roll.");
            int threshold = definition.path("damageDiceBelow").asInt();
            if (threshold > 0 && (roll.path("rolls").path(index.asInt()).asInt() <= 0
                    || roll.path("rolls").path(index.asInt()).asInt() >= threshold))
                throw new IllegalArgumentException("Only eligible damage dice below " + threshold + " can be rerolled.");
        }

        boolean anyDie = definition.path("rerollAnyDie").asBoolean();
        List<Integer> order = new ArrayList<>();
        for (JsonNode index : selection) order.add(index.asInt());
        int delta = PostedRollEdits.editDice(roll, order, reroll ? "reroll" : "double", List.of(), definition.path("label").asText(),
                anyDie, anyDie ? "die" : "damage die", maxDice, diceRandom, reportLines,
                detail -> anyDie || !detail.path("label").asText().startsWith("Combo Strike"));
        delta = PostedRollEdits.doubleIntoDoublingEntry(roll, delta);
        int previousTotal = roll.path("total").asInt();
        int updatedTotal = Math.addExact(previousTotal, delta);
        roll.put("total", updatedTotal);
        if (definition.path("rerollAnyDie").asBoolean() && "duality".equals(roll.path("kind").asText())) {
            HelpAllyRules.refreshPool(roll);
            updatedTotal = roll.path("total").asInt();
            int hope = roll.path("rolls").path(0).asInt(), fear = roll.path("rolls").path(1).asInt();
            if (hope == fear) roll.remove("outcome");
            else roll.put("outcome", hope > fear ? "hope" : "fear");
        }
        reportLines.add((definition.path("rerollAnyDie").asBoolean() ? "Roll" : "Damage") + " total: " + previousTotal + " -> " + updatedTotal + ".");
    }

    private boolean hasPlayerSheet(Campaign.Actor actor) throws IOException {
        return actor.getOwnerId() != null && campaign.player(actor.getOwnerId()) != null
                && store.loadSheet(campaign.getId(), actor.getId()) != null;
    }

    private JsonNode effectiveFeatureUses(ObjectNode sheet, String key, JsonNode uses) {
        if (!uses.isObject()) return uses;
        ObjectNode result = uses.deepCopy();
        int max = result.path("max").asInt();
        for (JsonNode feature : sheet.path("features")) {
            JsonNode automation = v1Automation("feat:" + feature.path("name").asText(),
                    feature.path("name").asText(), feature.path("automation"));
            SourceAutomation view = SourceAutomation.of(automation);
            if (view.isV2()) {
                // Task G3h: a feature's v2 counterMax of this source's uses (its `source` counter), from the copy read here.
                SourceAutomation.Validation checked = view.validate("classes", feature.path("name").asText());
                if (checked.valid()) max = Math.max(max, checked.automation().counterMaximum(key, "source"));
            } else max = Math.max(max, automation.path("usesOverrides").path(key).asInt());
        }
        // Task G3h: any other active v2 source's counterMax (its stored copy, as the stat fold reads it) raises them too.
        if (campaign != null)
            max = Math.max(max, CharacterSheetRules.lifecycleFold(sheet, campaign.getFear(), CharacterSheetRules.disabledActors(campaign))
                    .counterOverride(key, "source"));
        result.put("max", max);
        return result;
    }

    /**
     * The benefits a report of the action {@code action} of the source {@code key} offers: the action's v1 chatBenefits and every
     * character feature's v1 actionBenefits of that key, read through the P4 accessor; a v2 feature offers its claim rules invited by
     * that key ({@code trigger.invitedBy}, task G3b2) as v2 options.
     */
    private ArrayNode actionBenefits(ObjectNode sheet, String key, JsonNode action) {
        ArrayNode benefits = MAPPER.createArrayNode();
        if (action.path("chatBenefits").isArray()) benefits.addAll((ArrayNode) action.path("chatBenefits"));
        benefits.addAll(invitedClaims(sheet, key, null));
        return benefits;
    }

    /**
     * The benefits the character's features add to the reports of the source tagged {@code key} (v1 actionBenefits; task G3b2: the
     * claim rules of a v2 feature whose trigger is invited by that tag), as chat options. {@code except} skips that source instance.
     */
    private ArrayNode invitedClaims(ObjectNode sheet, String key, String except) {
        ArrayNode benefits = MAPPER.createArrayNode();
        for (JsonNode feature : sheet.path("features")) {
            String name = feature.path("name").asText();
            SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation("feat:" + name, name, null), feature.path("automation"));
            if (resolved.isV1()) {
                JsonNode extra = resolved.v1().path("actionBenefits").path(key);
                if (extra.isArray()) benefits.addAll((ArrayNode) extra);
            } else if (resolved.isV2()) {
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
        boolean self = false;
        for (JsonNode benefit : benefits) {
            self |= benefit.path("sourceOnly").asBoolean();
            for (JsonNode step : benefit.path("steps")) {
                if (!(step.path("effect") instanceof ObjectNode effect) || !effect.has("requiresSourceEffect")) continue;
                JsonNode marker = null;
                for (JsonNode candidate : sheet.path("effects"))
                    if (effect.path("requiresSourceEffect").asText().equals(candidate.path("name").asText())) marker = candidate;
                if (marker == null) throw new IllegalArgumentException("The source effect is no longer active.");
                effect.put("activationId", marker.path("id").asText());
            }
        }
        ObjectNode claims = message.putObject("actionBenefits").put("sessionId", sessionId);
        if (action.has("chatBenefitLimit")) claims.put("maxClaims", action.path("chatBenefitLimit").asInt());
        if (action.path("excludeSourceActor").asBoolean()) claims.put("excludeSourceActor", true);
        if (self || action.path("allowSourceOwner").asBoolean()) claims.put("allowSourceOwner", true);
        if (java.util.stream.StreamSupport.stream(benefits.spliterator(), false).anyMatch(b -> b.path("transferStress").asBoolean()))
            claims.put("stressCapacity", Math.max(0, sheet.path("stress").path("slots").asInt() - sheet.path("stress").path("on").asInt()));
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
        ObjectNode casterSheetForEffects = storedSheet(caster.getId());
        benefit = benefit.deepCopy();
        for (JsonNode step : benefit.path("steps")) {
            JsonNode effect = step.path("effect");
            if (!effect.has("requiresSourceEffect")) continue;
            boolean active = false;
            for (JsonNode marker : casterSheetForEffects.path("effects"))
                if (effect.path("requiresSourceEffect").equals(marker.path("name"))
                        && effect.path("activationId").equals(marker.path("id"))) active = true;
            if (!active) throw new IllegalArgumentException("That circle has ended. Use the invitation from the current cast.");
            if (effect.path("protectionZone").asBoolean()) {
                int protection = casterSheetForEffects.path("resources").path("protection").asInt();
                if (protection < 1 || protection > 6) throw new IllegalArgumentException("That protection zone has ended.");
                ((ObjectNode) effect.path("mitigation").path(0)).put("reduce", protection);
            }
        }
        if (benefit.has("cost") && DeathMoves.recoverableHp(sheet) <= 0
                && java.util.stream.StreamSupport.stream(benefit.path("steps").spliterator(), false)
                .anyMatch(step -> "clear".equals(step.path("op").asText()) && "hp".equals(step.path("resource").asText())))
            throw new IllegalArgumentException("There is no recoverable HP to clear. No Stress was marked.");
        applyFeatureCost(sheet, benefit.path("cost"));
        if (benefit.path("transferStress").asBoolean()) {
            if (caster == null || caster.getId().equals(actor.getId()))
                throw new IllegalArgumentException("Choose another willing creature to transfer Stress.");
            ObjectNode casterSheet = storedSheet(caster.getId());
            ObjectNode from = requireTrack(sheet, "stress");
            ObjectNode to = requireTrack(casterSheet, "stress");
            int max = Math.min(from.path("on").asInt(), Math.max(0, to.path("slots").asInt() - to.path("on").asInt()));
            JsonNode input = request.path("amount");
            if (!input.isInt() || input.asInt() < 1 || input.asInt() > max)
                throw new IllegalArgumentException("Transfer a whole number from 1 to " + max + " Stress.");
            int amount = input.asInt();
            from.put("on", from.path("on").asInt() - amount);
            to.put("on", to.path("on").asInt() + amount);
            int hope = gainTrack(casterSheet, "hope", amount);
            lines.add("Transferred " + amount + " Stress from " + actor.getName() + " to " + caster.getName()
                    + "; " + caster.getName() + " gained " + hope + " Hope.");
            changed.put(caster.getId(), casterSheet);
        } else {
            applyFeatureSteps(sheet, benefit.path("steps"), benefit.path("label").asText(),
                    caster == null ? actor : caster, "", lines);
        }
        if (sheet.equals(before)) throw new IllegalArgumentException("No benefit available: already at maximum Hope or nothing to clear.");
        if (benefit.path("report").has("text")) lines.add(benefit.path("report").path("text").asText());
        claims.withArray("claimedBy").add(actor.getOwnerId());
        ObjectNode source = MAPPER.createObjectNode().put("name", benefit.path("label").asText());
        String benefitLabel = benefit.path("label").asText();
        applyConfiguredReport(benefit, lines, benefitLabel, benefitLabel, actor);
        ObjectNode report = actionReportMessage(actor, source, configuredTitle(benefit, benefitLabel, textVars(actor, source, benefitLabel)), lines, null);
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
        if (message == null || !message.path("text").asText().startsWith("SHORT REST\n") || message.has("toId"))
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
    private static List<String> applyRestDieReroll(ObjectNode message, ObjectNode die, int rolled, Campaign.Actor recipient,
                                                   ObjectNode recipientSheet, String featureName, String rollerName) {
        int previous = die.path("value").asInt();
        int kept = Math.max(previous, rolled);
        int improvement = kept - previous;
        String[] lines = message.path("text").asText().split("\n", -1);
        int line = die.path("line").asInt() + 2;
        if (line >= lines.length) throw new IllegalArgumentException("That downtime die is not visible on the report.");
        int applied = improvement;
        if (die.has("resource")) {
            ObjectNode track = requireTrack(recipientSheet, die.path("resource").asText());
            int recoverable = "hp".equals(die.path("resource").asText())
                    ? DeathMoves.recoverableHp(recipientSheet) : Math.max(0, track.path("on").asInt());
            applied = Math.min(improvement, Math.min(die.path("recovery").asInt(0), recoverable));
            track.put("on", track.path("on").asInt() - applied);
            die.put("recovery", Math.max(0, die.path("recovery").asInt() - applied));
            int beforeClear = die.path("cleared").asInt();
            lines[line] = lines[line].replaceFirst("(clears|cleared) " + beforeClear + "\\b", "$1 " + (beforeClear + applied));
            die.put("cleared", beforeClear + applied);
        } else if (improvement > 0) {
            var clears = java.util.regex.Pattern.compile("clears (\\d+)").matcher(lines[line]);
            if (clears.find()) lines[line] = clears.replaceFirst("clears " + (Integer.parseInt(clears.group(1)) + improvement));
        }
        lines[line] = lines[line].replaceFirst(java.util.regex.Pattern.quote(die.path("expression").asText() + " = " + previous) + "(?![\\d/])",
                java.util.regex.Matcher.quoteReplacement(die.path("expression").asText() + " = " + previous + "/" + rolled + ", kept " + kept));
        lines[line] += " (" + featureName + ": " + rollerName + ")";
        die.put("value", kept).put("used", true);
        message.put("text", String.join("\n", lines));
        List<String> report = new ArrayList<>();
        report.add("Rerolled " + recipient.getName() + "'s downtime die (" + die.path("expression").asText()
                + "): " + previous + " → " + rolled + "; kept " + kept + ".");
        if (die.has("resource")) {
            String resource = switch (die.path("resource").asText()) {
                case "hp" -> "HP";
                case "armor" -> "Armor";
                default -> "Stress";
            };
            report.add(applied > 0 ? recipient.getName() + " cleared " + applied + " additional " + resource + "."
                    : "No additional " + resource + " cleared.");
        } else if (improvement == 0) {
            report.add("No improvement; kept the original result.");
        }
        return report;
    }

    private void rerollRestDie(JsonNode request, Campaign.Actor sourceActor, JsonNode source,
                               ObjectNode sourceSheet, String key, JsonNode automation) throws IOException {
        String featureName = source.path("name").asText("Feature");
        JsonNode ref = request.path("roll");
        ObjectNode message = restReport(ref.path("id").asLong(-1), ref.path("ts").asLong(-1));
        JsonNode index = request.path("restDie");
        if (!index.isInt()) throw new IllegalArgumentException("Choose a downtime die on that report.");
        ObjectNode die = restDie(message, index.asInt());
        Campaign.Actor recipient = restRecipient(message);
        useFeatureLimit(sourceSheet, key, automation.path("uses"));
        int previous = die.path("value").asInt();
        int rolled = DiceRoller.roll(die.path("expression").asText(), config.maxDice(), diceRandom).total();
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        changed.put(sourceActor.getId(), sourceSheet);
        ObjectNode recipientSheet = !die.has("resource") ? null : recipient.equals(sourceActor) ? sourceSheet : storedSheet(recipient.getId());
        if (recipientSheet != null) changed.put(recipient.getId(), recipientSheet);
        List<String> report = applyRestDieReroll(message, die, rolled, recipient, recipientSheet, featureName, sourceActor.getName());
        commitFeatureSheets(changed, message);
        changed.forEach((id, sheet) -> sendFeatureState(campaign.actor(id), sheet));
        broadcastChatUpdate(message);
        report = configuredLines(automation, report, textVars(sourceActor, source, "Reroll downtime die"));
        publishActionReport(sourceActor, source, configuredTitle(automation, actionReportTitle(sourceSheet, source, "Reroll downtime die"),
                textVars(sourceActor, source, "Reroll downtime die")), report, null);
    }

    private void broadcastChatUpdate(ObjectNode message) {
        ObjectNode update = MAPPER.createObjectNode().put("type", "chatUpdate");
        update.set("message", message);
        broadcast(update.toString());
        host.dmMessage(update);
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
            if (effect.has("helpAlly")) {
                Campaign.Actor helper = campaign.actor(effect.path("sourceActorId").asText());
                if (helper == null || helper.isDisabled()) throw new IllegalArgumentException("The helper is no longer active.");
                ObjectNode source = ((ObjectNode) effect).deepCopy();
                source.putObject("automation").set("rollOptions", effect.path("rollOptions").deepCopy());
                return source;
            }
            // A v1 DM effect's options and actions (task K6: a v2 one runs its own rules through automation batches).
            if (effect.path("dmManaged").asBoolean() && !DmCustomEffects.isV2(effect)) {
                ObjectNode source = MAPPER.createObjectNode().put("name", effect.path("name").asText()).put("dmManaged", true);
                if (effect.has("dmConsumeOnRoll")) source.set("dmConsumeOnRoll", effect.get("dmConsumeOnRoll"));
                ObjectNode automation = source.putObject("automation");
                if (effect.path("rollOptions").isArray()) automation.set("rollOptions", effect.path("rollOptions").deepCopy());
                if (effect.path("actions").isArray()) automation.set("actions", effect.path("actions").deepCopy());
                return source;
            }
            Campaign.Actor effectSource = campaign.actor(effect.path("sourceActorId").asText());
            if (effectSource != null && effectSource.isDisabled())
                throw new IllegalArgumentException("The effect's source actor is disabled.");
            if (effect.path("sourceKey").asText().startsWith("card:")) {
                String cardKey = effect.path("sourceKey").asText();
                JsonNode cardSource = featureSource(sheet, cardKey);
                JsonNode auto = v1Automation(cardKey, cardSource.path("name").asText(), cardSource.path("automation"));
                for (JsonNode definition : auto.findValues("effect")) {
                    if (!definition.path("name").asText().equals(effect.path("name").asText())) continue;
                    ObjectNode source = MAPPER.createObjectNode().put("name", effect.path("name").asText());
                    ObjectNode automation = source.putObject("automation");
                    for (String field : List.of("actions", "rollOptions", "rollTriggers"))
                        if (definition.path(field).isArray()) automation.set(field, definition.path(field));
                    return source;
                }
            }
            if (effect.path("partyDowntimeGrant").asBoolean() && !effect.hasNonNull("sourceActorId")) {
                boolean activeSource = false;
                try {
                    for (Campaign.Actor actor : campaign.getActors()) {
                        if (actor.isDisabled() || store.loadSheet(campaign.getId(), actor.getId()) == null) continue;
                        for (JsonNode feature : storedSheet(actor.getId()).path("features"))
                            if (storedV1(feature.path("automation")).path("partyDowntime").asBoolean()
                                    && effect.path("name").asText().equals(feature.path("name").asText()))
                                activeSource = true;
                    }
                } catch (IOException e) { throw new FeatureIoException(e); }
                if (!activeSource) throw new IllegalArgumentException("The effect's source actor is disabled or unavailable.");
            }
            for (String field : List.of("features", "heritage")) {
                for (JsonNode feature : sheet.path(field)) {
                    JsonNode auto = v1Automation("feat:" + feature.path("name").asText(),
                            feature.path("name").asText(), feature.path("automation"));
                    JsonNode pool = auto.path("dicePool");
                    if (pool.isObject() && pool.path("id").asText().equals(effect.path("dicePool").asText())) {
                        int value = effect.path("counter").path("value").asInt();
                        if (value < 1 || value > pool.path("sides").asInt())
                            throw new IllegalArgumentException("Invalid stored pool die.");
                        ObjectNode source = ((ObjectNode) feature).deepCopy();
                        ObjectNode trigger = source.putObject("automation").putArray("rollTriggers").addObject();
                        trigger.put("id", "spend").put("label", "Prayer die: +" + value)
                                .put("on", "any").put("audience", "any").put("addDice", String.valueOf(value))
                                .put("endEffect", effect.path("name").asText()).put("usesSource", false);
                        return source;
                    }
                    for (JsonNode action : auto.path("actions"))
                        for (JsonNode step : action.path("steps")) {
                            JsonNode def = step.path("effect");
                            if (effect.path("name").asText().equals(def.path("name").asText()) && def.path("rollTriggers").isArray()) {
                                ObjectNode source = ((ObjectNode) feature).deepCopy();
                                source.putObject("automation").set("rollTriggers", def.path("rollTriggers"));
                                return source;
                            }
                        }
                }
            }
            try {
                JsonNode consumables = catalogs().document("consumables");
                if (consumables != null) for (JsonNode item : consumables.path("entries")) {
                    String sourceKey = effect.path("sourceKey").asText();
                    if (!sourceKey.isBlank() && !sourceKey.equals("item:" + item.path("name").asText())) continue;
                    for (JsonNode action : storedV1(item.path("automation")).path("actions"))
                        for (JsonNode step : action.path("steps")) {
                            JsonNode definition = step.path("effect");
                            if (effect.path("name").asText().equals(definition.path("name").asText())
                                    && definition.path("rollTriggers").isArray()) {
                                ObjectNode source = MAPPER.createObjectNode().put("name", item.path("name").asText());
                                source.putObject("automation").set("rollTriggers", definition.path("rollTriggers"));
                                return source;
                            }
                        }
                }
            } catch (IOException e) { throw new FeatureIoException(e); }
            throw new IllegalArgumentException("The effect's feature is no longer available.");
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

    private JsonNode featureDefinition(JsonNode automation, String actionId, boolean trigger) {
        for (String field : trigger ? List.of("rollTriggers", "conditionalRollTriggers") : List.of("actions", "conditionalActions")) {
            for (JsonNode item : automation.path(field))
                if (actionId.equals(item.path("id").asText())) return item;
        }
        return null;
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

    /**
     * A host read of fields only v1 sources have, through the P4 accessor (task R2): the v1 automation, or a missing node
     * for a v2 source (whose behaviour runs through its rules and the automation batch) or a source without automation.
     */
    private JsonNode v1Automation(String key, String name, JsonNode stored) {
        return v1(sourceAutomation(key, name, stored));
    }

    /** {@link #v1Automation} for a copy read directly (an effect instance, a borrowed card, a stored row). */
    static JsonNode v1(SourceAutomation automation) {
        return automation.isV1() ? automation.v1() : com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }

    /** {@link #v1(SourceAutomation)} of a stored copy. */
    static JsonNode storedV1(JsonNode stored) {
        return v1(SourceAutomation.of(stored));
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
            if ("slayer".equals(request.path("reward").asText())) {
                JsonNode slayerSource = null;
                JsonNode reward = null;
                for (JsonNode feature : sheet.path("features")) {
                    JsonNode auto = v1Automation("feat:" + feature.path("name").asText(),
                            feature.path("name").asText(), feature.path("automation"));
                    JsonNode candidate = auto.path("hopeReward");
                    if ("slayer-dice".equals(candidate.path("resource").asText())
                            && List.of(roll.path("source").asText("").split(",")).contains(candidate.path("roll").asText())) {
                        slayerSource = feature;
                        reward = candidate;
                    }
                }
                if (slayerSource == null || critical)
                    throw new IllegalArgumentException("This roll has no Slayer Die reward.");
                String resource = reward.path("resource").asText();
                JsonNode definition = findResourceDefinition(sheet, resource);
                if (definition == null || sheet.path("resources").path(resource).asInt() >= featureAmount(definition.path("max"), sheet))
                    throw new IllegalArgumentException("The Slayer Dice pool is full or unavailable.");
                List<String> lines = new ArrayList<>();
                ArrayNode steps = MAPPER.createArrayNode();
                steps.addObject().put("op", "gain").put("resource", resource).set("amount", reward.path("amount"));
                applyFeatureSteps(sheet, steps, "Slayer", actor, "feat:Slayer", lines);
                lines.add("Instead of gaining Hope from this roll.");
                roll.put("rewardClaimed", true);
                applyConfiguredReport(reward, lines, "Slayer", slayerSource.path("name").asText(""), actor);
                ObjectNode report = actionReportMessage(actor, slayerSource, configuredTitle(reward, "Slayer", textVars(actor, slayerSource, "Slayer")), lines, roll);
                sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
                store.saveSheetsAndResults(campaign.getId(), Map.of(actor.getId(), sheet), roll, List.of(report));
                sendFeatureState(actor, sheet);
                broadcastRollUpdate(roll);
                deliver(report, report.path("toId").asText(null), false);
                actionResponse(ctx, playerId, actor);
                return;
            }
            if ("favor".equals(request.path("reward").asText())) {
                JsonNode favorSource = null;
                JsonNode favorReward = null;
                for (JsonNode feature : sheet.path("features")) {
                    JsonNode auto = v1Automation("feat:" + feature.path("name").asText(),
                            feature.path("name").asText(), feature.path("automation"));
                    JsonNode reward = auto.path("hopeReward");
                    if (reward.path("favor").asInt() > 0
                            && List.of(roll.path("source").asText("").split(",")).contains(reward.path("roll").asText())) {
                        favorSource = feature;
                        favorReward = reward;
                    }
                }
                if (favorSource == null || critical)
                    throw new IllegalArgumentException("Favor requires a successful action roll with Hope.");
                if (roll.has("difficulty") && roll.path("total").asDouble() < roll.path("difficulty").asDouble())
                    throw new IllegalArgumentException("Favor requires a successful action roll with Hope.");
                List<String> lines = new ArrayList<>();
                ArrayNode steps = MAPPER.createArrayNode();
                steps.addObject().put("op", "gain").put("resource", "favor").set("amount", favorReward.path("favor"));
                applyFeatureSteps(sheet, steps, "Favor", actor, "feat:Favor", lines);
                lines.add("Instead of gaining Hope from the successful action roll.");
                roll.put("rewardClaimed", true);
                applyConfiguredReport(favorReward, lines, "Favor", favorSource.path("name").asText(""), actor);
                ObjectNode report = actionReportMessage(actor, favorSource, configuredTitle(favorReward, "Favor", textVars(actor, favorSource, "Favor")), lines, roll);
                sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
                store.saveSheetsAndResults(campaign.getId(), Map.of(actor.getId(), sheet), roll, List.of(report));
                sendFeatureState(actor, sheet);
                broadcastRollUpdate(roll);
                deliver(report, report.path("toId").asText(null), false);
                actionResponse(ctx, playerId, actor);
                return;
            }
            if (request.has("reward")) {
                if (!"removeFear".equals(request.path("reward").asText()))
                    throw new IllegalArgumentException("Unknown roll reward.");
                JsonNode alternative = null;
                JsonNode alternativeSource = null;
                for (JsonNode feature : sheet.path("features")) {
                    JsonNode auto = v1Automation("feat:" + feature.path("name").asText(),
                            feature.path("name").asText(), feature.path("automation"));
                    JsonNode reward = auto.path("hopeReward");
                    if (reward.path("removeFear").asInt() > 0 && List.of(roll.path("source").asText("").split(",")).contains(reward.path("roll").asText())) {
                        alternative = reward;
                        alternativeSource = feature;
                    }
                }
                if (alternative == null || critical)
                    throw new IllegalArgumentException("This roll has no Fear-removal reward.");
                if (roll.has("difficulty") && roll.path("total").asDouble() < roll.path("difficulty").asDouble())
                    throw new IllegalArgumentException("Ethereal Visage requires a successful Presence roll.");
                int amount = alternative.path("removeFear").asInt();
                if (amount < 1 || campaign.getFear() < amount)
                    throw new IllegalArgumentException("There is not enough GM Fear to remove.");
                int remaining = campaign.getFear() - amount;
                roll.put("rewardClaimed", true);
                sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
                String alternativeName = alternativeSource.path("name").asText();
                List<String> alternativeLines = new ArrayList<>(List.of("Removed " + amount + " GM Fear instead of gaining Hope (GM Fear: " + remaining + ")."));
                Map<String, Object> alternativeVars = textVars(actor, alternativeSource, alternativeName);
                alternativeVars.put("amount", amount);
                ObjectNode report = actionReportMessage(actor, alternativeSource, configuredTitle(alternative, alternativeName, alternativeVars),
                        configuredLines(alternative, alternativeLines, alternativeVars), roll);
                store.saveFearReward(campaign.getId(), Map.of(actor.getId(), sheet), roll, List.of(report), remaining);
                campaign.setFear(remaining);
                patchAllMaps(next -> next.put("fear", remaining));
                host.campaignChanged(campaign);
                sendFeatureState(actor, sheet);
                broadcastRollUpdate(roll);
                deliver(report, report.path("toId").asText(null), false);
                actionResponse(ctx, playerId, actor);
                return;
            }
            JsonNode meleeReward = critical ? criticalMeleeReward(sheet, roll) : MAPPER.createObjectNode();
            // Task F4: v2 roll reward bonuses the client found applicable join this one claim; amounts come from the host's copy.
            int[] bonus = rollRewardBonuses(sheet, request.path("bonuses"));
            int gained = gainTrack(sheet, "hope", 1 + meleeReward.path("hope").asInt() + bonus[0]);
            int cleared = 0;
            if (critical) {
                ObjectNode stress = requireTrack(sheet, "stress");
                cleared = Math.min(1 + meleeReward.path("stress").asInt() + bonus[1], Math.max(0, stress.path("on").asInt()));
                stress.put("on", stress.path("on").asInt() - cleared);
            }
            if (gained <= 0 && cleared == 0)
                throw new IllegalArgumentException("Already at maximum Hope with no Stress to clear.");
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

    /** v1 {@code criticalMelee} of the first feature that has it, read through the P4 accessor; v2 sources use {@code rollRewardBonuses}. */
    private JsonNode criticalMeleeReward(ObjectNode sheet, ObjectNode roll) {
        if (!List.of(roll.path("source").asText("").split(",")).contains("attack")) return MAPPER.createObjectNode();
        if (!matchingWeaponRange(sheet, roll, "Melee")) return MAPPER.createObjectNode();
        for (JsonNode feature : sheet.path("features")) {
            String name = feature.path("name").asText();
            SourceAutomation auto = SourceAutomation.resolve(catalogAutomation("feat:" + name, name, null), feature.path("automation"));
            if (auto.isV1() && auto.v1().path("criticalMelee").isObject()) return auto.v1().path("criticalMelee");
        }
        return MAPPER.createObjectNode();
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

    private boolean matchingWeaponRange(ObjectNode sheet, ObjectNode roll, String range) {
        String profile = null;
        for (String tag : roll.path("source").asText("").split(","))
            if (tag.startsWith("weaponProfile:")) profile = tag.substring("weaponProfile:".length());
        List<JsonNode> weapons = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects"))
            if (effect.path("weapon").isObject()) { weapons.add(effect.path("weapon")); break; }
        if (weapons.isEmpty()) sheet.path("activeWeapons").forEach(weapons::add);
        for (JsonNode weapon : weapons) {
            if (!weapon.path("name").asText().equals(roll.path("weapon").asText())) continue;
            String weaponRange = weapon.path("range").asText();
            if (profile != null) {
                // Task R2: alternateProfiles through the P4 accessor (v2 weaponProfile steps).
                SourceAutomation automation = sourceAutomation("weapon:" + weapon.path("name").asText(), weapon.path("name").asText(),
                        weapon.path("automation"));
                for (HostWeaponRules.Profile alternate : HostWeaponRules.profiles(automation, weapon, weaponFold(sheet)))
                    if (profile.equals(alternate.label()) && alternate.range() != null) weaponRange = alternate.range();
            }
            if (range.equalsIgnoreCase(weaponRange)) return true;
        }
        JsonNode companion = sheet.path("companion");
        if (!companion.isObject() || companion.path("unavailable").asBoolean()
                || companion.path("stress").path("slots").asInt() <= companion.path("stress").path("on").asInt()) return false;
        boolean granted = false;
        for (JsonNode feature : sheet.path("features")) {
            // Task J2: the catalog's or the stored copy's companion declaration, v1 `companion` or a v2 `companion` step.
            String name = feature.path("name").asText();
            SourceAutomation source = sourceAutomation("feat:" + name, name, feature.path("automation"));
            JsonNode declared = source.isV1() ? source.v1().path("companion") : source.isV2() && source.validate("classes", name).valid()
                    ? dmmt.online.automation.CompanionDeclarations.of(source.v2("classes", name).raw()) : null;
            if (declared != null && declared.isObject()) granted = true;
        }
        return granted && List.of(roll.path("source").asText("").split(",")).contains("companion")
                && (companion.path("name").asText() + ": " + companion.path("attack").asText()).equals(roll.path("weapon").asText())
                && range.equalsIgnoreCase(companion.path("range").asText());
    }

    private void validateTrigger(Campaign.Actor sourceActor, String key, JsonNode trigger, ObjectNode roll) throws IOException {
        String recipient = roll.path("toId").asText("");
        if (roll.path("secret").asBoolean() || !recipient.isEmpty()
                && !sourceActor.getOwnerId().equals(recipient) && !sourceActor.getOwnerId().equals(roll.path("fromId").asText()))
            throw new IllegalArgumentException("This roll is not visible to you.");
        String rolledActorId = roll.path("actorId").asText("");
        Campaign.Actor rolledActor = campaign.actor(rolledActorId);
        if (rolledActor != null && rolledActor.isDisabled())
            throw new IllegalArgumentException("This roll's actor is disabled.");
        if (rolledActor == null && !"any".equals(trigger.path("on").asText()))
            throw new IllegalArgumentException("This roll is not linked to a character.");
        String audience = trigger.path("audience").asText("self");
        if (trigger.path("otherPlayerOnly").asBoolean() && sourceActor.getOwnerId().equals(roll.path("fromId").asText()))
            throw new IllegalArgumentException("Reassurance applies only to another player's action roll.");
        if ("self".equals(audience) && !sourceActor.getId().equals(rolledActorId))
            throw new IllegalArgumentException("This feature only applies to your own character's roll.");
        if ("ally".equals(audience) && sourceActor.getId().equals(rolledActorId))
            throw new IllegalArgumentException("This feature only applies to another character's roll.");
        if (key.startsWith("weapon:") && !trigger.path("primaryWeapon").asBoolean() && !trigger.path("anyWeapon").asBoolean()
                && !key.substring("weapon:".length()).equals(roll.path("weapon").asText()))
            throw new IllegalArgumentException("This weapon feature applies only to rolls with " + key.substring("weapon:".length()) + ".");
        String source = roll.path("source").asText("");
        List<String> tags = List.of(source.split(","));
        if (trigger.has("damageSource") && (!tags.contains("damage")
                || !trigger.path("damageSource").asText().equals(roll.path("rollSource").path("name").asText())))
            throw new IllegalArgumentException("This feature requires its own damage result.");
        if (trigger.has("containsDie") && !containsNumber(roll.path("rolls"), trigger.path("containsDie").asInt()))
            throw new IllegalArgumentException("This roll has no qualifying die.");
        if (trigger.path("deathrunResult").asBoolean() && !roll.path("deathrun").isObject())
            throw new IllegalArgumentException("This is not a Deathrun damage result.");
        if (trigger.path("weaponDamage").asBoolean() && (!tags.contains("damage") || tags.contains("spelldamage") || roll.path("weapon").asText().isBlank()))
            throw new IllegalArgumentException("This feature requires weapon damage.");
        if (trigger.path("criticalOnly").asBoolean()
                && (!"duality".equals(roll.path("kind").asText())
                    || roll.path("rolls").path(0).asInt() < 1
                    || roll.path("rolls").path(0).asInt() != roll.path("rolls").path(1).asInt()))
            throw new IllegalArgumentException("This feature requires a critical Duality roll.");
        if (trigger.path("failedOnly").asBoolean()
                && (roll.path("rolls").path(0).asInt() > 0
                    && roll.path("rolls").path(0).asInt() == roll.path("rolls").path(1).asInt()
                    || (trigger.has("difficulty") || roll.has("difficulty")) && roll.path("total").asDouble()
                        >= (trigger.has("difficulty") ? trigger.path("difficulty") : roll.path("difficulty")).asDouble()))
            throw new IllegalArgumentException("This feature requires a failed roll.");
        if (trigger.has("rerollResourceDice") && (!(tags.contains("attack") || tags.contains("damage"))
                || !WarriorAutomation.hasOnes(roll, trigger.path("rerollResourceDice").asText())))
            throw new IllegalArgumentException("This attack or damage roll has no Slayer Dice showing 1.");
        boolean magic = tags.contains("magicdamage") || tags.contains("spelldamage");
        if (!magic && rolledActor != null) {
            ObjectNode rolledSheet = storedSheet(rolledActorId);
            for (JsonNode weapon : rolledSheet.path("activeWeapons"))
                if (weapon.path("name").asText().equals(roll.path("weapon").asText())
                        && "magic".equals(weapon.path("damageType").asText())) magic = true;
        }
        if (trigger.path("magicOnly").asBoolean() && !magic)
            throw new IllegalArgumentException("This feature requires magic damage.");
        if (trigger.path("magicAction").asBoolean() && !(tags.contains("spellcast") || tags.contains("attack") && magic))
            throw new IllegalArgumentException("This feature requires a Spellcast roll or a magic-damage attack.");
        if (trigger.has("damageDice") && !trigger.path("rerollAnyDie").asBoolean()
                && ("duality".equals(roll.path("kind").asText()) || !tags.contains("damage")))
            throw new IllegalArgumentException("Select dice from a damage roll.");
        String on = trigger.path("on").asText("");
        for (JsonNode excluded : trigger.path("excludeRolls")) {
            if (List.of(source.split(",")).contains(excluded.asText()))
                throw new IllegalArgumentException("This feature does not apply to that roll.");
        }
        boolean duality = "duality".equals(roll.path("kind").asText());
        if ("duality".equals(on) && !duality)
            throw new IllegalArgumentException("This feature requires a Duality roll.");
        if ("trait".equals(on) && tags.stream().noneMatch(tag -> tag.startsWith("trait:")))
            throw new IllegalArgumentException("This feature requires a trait roll.");
        if (!"any".equals(on) && !"duality".equals(on) && !"trait".equals(on) && !List.of(source.split(",")).contains(on))
            throw new IllegalArgumentException("This feature does not apply to that roll.");
        if ("companion".equals(on)) {
            ObjectNode sheet = storedSheet(sourceActor.getId());
            JsonNode companion = sheet.path("companion");
            if (!companion.isObject() || companion.path("unavailable").asBoolean()
                    || companion.path("stress").path("on").asInt() >= companion.path("stress").path("slots").asInt())
                throw new IllegalArgumentException("Your companion is unavailable until the next long rest.");
        }
        if (trigger.path("weaponAttack").asBoolean()
                && (!List.of(source.split(",")).contains("attack") || roll.path("weapon").asText("").isBlank()))
            throw new IllegalArgumentException("This feature requires a weapon attack.");
        if (trigger.path("primaryWeapon").asBoolean()) {
            boolean matching = false;
            for (JsonNode weapon : storedSheet(sourceActor.getId()).path("activeWeapons"))
                if ("Primary".equals(weapon.path("slot").asText())
                        && weapon.path("name").asText().equals(roll.path("weapon").asText())) matching = true;
            if (!matching) throw new IllegalArgumentException("This feature requires a primary weapon attack.");
        }
        if (trigger.has("weapon") && !trigger.path("weapon").asText().equals(roll.path("weapon").asText()))
            throw new IllegalArgumentException("This feature requires a " + trigger.path("weapon").asText() + " attack.");
        if (trigger.has("weaponRange")) {
            if (!matchingWeaponRange(storedSheet(sourceActor.getId()), roll, trigger.path("weaponRange").asText()))
                throw new IllegalArgumentException("This feature requires a " + trigger.path("weaponRange").asText() + " weapon attack.");
        }
        if (trigger.path("weaponRanges").isArray()) {
            boolean matching = false;
            ObjectNode sheet = storedSheet(sourceActor.getId());
            for (JsonNode range : trigger.path("weaponRanges"))
                if (matchingWeaponRange(sheet, roll, range.asText())) matching = true;
            if (!matching) throw new IllegalArgumentException("This feature requires a matching weapon range.");
        }
        ArrayNode uses = roll.withArray("featureUses");
        String usageKey = sourceActor.getId() + ":" + key + ":" + trigger.path("id").asText();
        if (!trigger.path("repeatable").asBoolean() && containsText(uses, usageKey))
            throw new IllegalArgumentException("This feature was already used on that roll.");
        if (trigger.has("exclusiveRollGroup") && containsText(uses,
                sourceActor.getId() + ":" + key + ":group:" + trigger.path("exclusiveRollGroup").asText()))
            throw new IllegalArgumentException("Another choice from this feature was already used on that roll.");
        if (!duality) {
            if (!(List.of("damage", "any").contains(on) || trigger.has("containsDie") && tags.contains(on)) || !"always".equals(trigger.path("when").asText("always"))
                    || trigger.has("outcome") || trigger.has("reroll") || trigger.has("dualityDieBonus") || trigger.path("swapDuality").asBoolean())
                throw new IllegalArgumentException("This feature requires a Duality roll.");
            return;
        }
        int hope = roll.path("rolls").path(0).asInt(Integer.MIN_VALUE);
        int fear = roll.path("rolls").path(1).asInt(Integer.MIN_VALUE);
        if (hope < 1 || fear < 1) throw new IllegalArgumentException("The original roll has no valid Hope and Fear dice.");
        if (trigger.path("swapDuality").asBoolean() && hope == fear)
            throw new IllegalArgumentException("Swapping matching Hope and Fear dice has no effect.");
        if (trigger.path("successIfKnown").asBoolean() && roll.path("difficulty").isNumber()
                && hope != fear && roll.path("total").asDouble() < roll.path("difficulty").asDouble())
            throw new IllegalArgumentException("This feature requires a successful roll.");
        String actualOutcome = roll.path("outcome").asText("");
        if (!"hope".equals(actualOutcome) && !"fear".equals(actualOutcome))
            actualOutcome = hope == fear ? "crit" : (fear > hope ? "fear" : "hope");
        String when = trigger.path("when").asText("always");
        if (trigger.path("spendFavor").asBoolean() && roll.has("difficulty")
                && roll.path("total").asDouble() < roll.path("difficulty").asDouble())
            throw new IllegalArgumentException("Diminish My Foes requires a successful action roll with Hope.");
        if ("success".equals(when)) {
            JsonNode difficulty = trigger.has("difficulty") ? trigger.path("difficulty") : roll.path("difficulty");
            if (!difficulty.isNumber() || hope != fear && roll.path("total").asDouble() < difficulty.asDouble())
                throw new IllegalArgumentException("This feature requires a successful roll.");
        }
        if ("hope".equals(when) && !"hope".equals(actualOutcome)
                || "hopeOrCritical".equals(when) && !"hope".equals(actualOutcome) && !"crit".equals(actualOutcome)
                || "fear".equals(when) && !"fear".equals(actualOutcome)
                || ("hope".equals(actualOutcome) || "fear".equals(actualOutcome)) && "crit".equals(actualOutcome))
            throw new IllegalArgumentException("The original roll no longer meets this feature's condition.");
        if (trigger.has("outcome") && ("crit".equals(actualOutcome)
                || trigger.path("outcome").asText().equals(actualOutcome)))
            throw new IllegalArgumentException("The original roll cannot be changed to that outcome.");
    }

    private List<Campaign.Actor> resolveFeatureTargets(Campaign c, Campaign.Actor source, String targetActorId, String mode) {
        if ("allActors".equals(mode)) {
            List<Campaign.Actor> targets = new ArrayList<>();
            for (Campaign.Actor actor : c.getActors()) {
                try { if (!actor.isDisabled() && hasPlayerSheet(actor)) targets.add(actor); }
                catch (IOException e) { throw new FeatureIoException(e); }
            }
            return targets;
        }
        if ("party".equals(mode)) {
            Set<String> online = new LinkedHashSet<>();
            clients.values().forEach(client -> online.add(client.playerId));
            return c.getActors().stream().filter(a -> !a.isDisabled() && a.getOwnerId() != null && online.contains(a.getOwnerId())).toList();
        }
        if ("anyActor".equals(mode)) {
            Campaign.Actor target = c.actor(targetActorId);
            if (target == null || target.isDisabled()) throw new IllegalArgumentException("Choose an active actor as the target.");
            return List.of(target);
        }
        if ("actor".equals(mode)) {
            Campaign.Actor target = c.actor(targetActorId);
            if (target == null || target.isDisabled() || target.getOwnerId() == null || campaign.player(target.getOwnerId()) == null
                    || clients.values().stream().noneMatch(client -> target.getOwnerId().equals(client.playerId)))
                throw new IllegalArgumentException("Choose a connected player's character as the target.");
            return List.of(target);
        }
        if (!targetActorId.isEmpty()) throw new IllegalArgumentException("This action does not accept a target.");
        return List.of(source);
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
                    throw new IllegalArgumentException("Not enough " + resource.toUpperCase(java.util.Locale.ROOT) + ".");
                track.put("on", "hope".equals(resource) ? on - amount : on + amount);
            } else {
                ObjectNode resources = sheet.withObject("/resources");
                if (resources.path(resource).asInt(-1) < amount)
                    throw new IllegalArgumentException("Not enough " + resource + ".");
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
        if (used >= max) throw new IllegalArgumentException("This feature has no uses remaining.");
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
     * The Overflowing Hope of a damage reward's Armor clear (pooled with the damage's other Hope gains, as v1's host did): v1
     * {@code overflowHope} when the clear asked for more than it cleared; task Z4: the Hope gains of a v2 armor's armor.cleared
     * rules (read on {@code before}); their other literal track changes apply to {@code next}.
     */
    private int overflowGain(JsonNode before, ObjectNode next, int requested, int cleared) {
        JsonNode automation = before.path("activeArmor").path("automation");
        if (!SourceAutomation.of(automation).isV2())
            return requested > cleared ? Math.max(0, storedV1(automation).path("overflowHope").asInt()) : 0;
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
     * Overflowing: an Armor clear that requests more slots than are marked gains Hope instead. Task Z4: a v2 armor's
     * armor.cleared rules (the converted overflowHope) apply their literal track changes on the same clears.
     */
    private void armorOverflowHope(ObjectNode sheet, int requested, int cleared, String prefix, List<String> report) {
        if (SourceAutomation.of(sheet.path("activeArmor").path("automation")).isV2()) {
            String label = ArmorFeatureRules.reportLabel(sheet);
            for (JsonNode step : ArmorFeatureRules.armorClearedSteps(sheet, requested, cleared, campaign.getFear(),
                    CharacterSheetRules.disabledActors(campaign)))
                report.add(prefix + ArmorFeatureRules.applyLiteralTrackChange(sheet, step, label));
            return;
        }
        int gain = storedV1(sheet.path("activeArmor").path("automation")).path("overflowHope").asInt();
        if (gain <= 0 || requested <= cleared) return;
        ObjectNode hope = requireTrack(sheet, "hope");
        int before = hope.path("on").asInt();
        hope.put("on", Math.min(hope.path("slots").asInt(), before + gain));
        String feature = sheet.path("activeArmor").path("feature").path("name").asText(sheet.path("activeArmor").path("name").asText());
        report.add(prefix + feature + ": gained " + (hope.path("on").asInt() - before) + " Hope.");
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

    private void markTrack(ObjectNode sheet, String resource, int amount) {
        ObjectNode track = requireTrack(sheet, resource);
        track.put("on", Math.min(track.path("slots").asInt(), track.path("on").asInt() + amount));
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

    private boolean removeSevereEffectsFromSource(ObjectNode sheet, String sourceActorId, String sourceKey) {
        JsonNode effects = sheet.path("effects");
        if (!effects.isArray()) return false;
        ArrayNode kept = MAPPER.createArrayNode();
        boolean removed = false;
        for (JsonNode effect : effects) {
            boolean match = (effect.path("endOnSourceSevere").asBoolean() || effect.path("exclusiveSource").asBoolean())
                    && sourceActorId.equals(effect.path("sourceActorId").asText())
                    && sourceKey.equals(effect.path("sourceKey").asText());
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

    private boolean removeLifeWards(Map<String, ObjectNode> changes, String casterId,
                                    Map<String, ObjectNode> originals) throws IOException {
        boolean anyRemoved = false;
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
                    anyRemoved = true;
                }
            }
            if (removed || loaded) changes.put(actor.getId(), sheet);
        }
        return anyRemoved;
    }

    private static boolean hasSpectral(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects")) if (effect.has("spectralHp")) return true;
        return false;
    }

    private void advanceProtectionZone(JsonNode protection, Map<String, ObjectNode> changed) throws IOException {
        String sourceId = protection.path("sourceActorId").asText();
        Campaign.Actor caster = campaign.actor(sourceId);
        if (caster == null || caster.isDisabled()) throw new IllegalArgumentException("The protection zone's caster is unavailable.");
        ObjectNode source = changed.containsKey(sourceId) ? changed.get(sourceId) : storedSheet(sourceId);
        int value = source.path("resources").path("protection").asInt();
        boolean active = false;
        for (JsonNode marker : source.path("effects"))
            if (marker.path("protectionZoneSource").asBoolean()
                    && marker.path("id").equals(protection.path("activationId"))) active = true;
        if (!active || value < 1 || value > 6 || value != protection.path("mitigation").path(0).path("reduce").asInt())
            throw new IllegalArgumentException("Protection changed. Reopen incoming damage.");
        source.withObject("/resources").put("protection", value == 6 ? 0 : value + 1);
        if (value == 6 && source.path("effects") instanceof ArrayNode effects)
            for (int i = effects.size() - 1; i >= 0; i--)
                if (effects.path(i).path("id").equals(protection.path("activationId"))) effects.remove(i);
        changed.put(sourceId, source);
    }

    private void reconcileProtectionZones(Map<String, ObjectNode> changes, Map<String, ObjectNode> originals) throws IOException {
        boolean relevant = false;
        for (var entry : changes.entrySet()) {
            ObjectNode previous = normalizationOriginal(originals, entry.getKey());
            for (JsonNode state : List.of(entry.getValue(), previous))
                for (JsonNode effect : state.path("effects"))
                    relevant |= effect.path("protectionZone").asBoolean() || effect.path("protectionZoneSource").asBoolean();
        }
        if (!relevant) return;
        for (Campaign.Actor actor : campaign.getActors()) {
            if (actor.isDisabled() || !hasPlayerSheet(actor)) continue;
            ObjectNode sheet = changes.containsKey(actor.getId()) ? changes.get(actor.getId())
                    : normalizationOriginal(originals, actor.getId()).deepCopy();
            if (!(sheet.path("effects") instanceof ArrayNode effects)) continue;
            boolean updated = false;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.path(i);
                if (!effect.path("protectionZone").asBoolean()) continue;
                String caster = effect.path("sourceActorId").asText();
                ObjectNode source = campaign.actor(caster) == null ? MAPPER.createObjectNode()
                        : changes.containsKey(caster) ? changes.get(caster) : normalizationOriginal(originals, caster);
                boolean active = false;
                for (JsonNode marker : source.path("effects"))
                    if (marker.path("protectionZoneSource").asBoolean()
                            && marker.path("id").equals(effect.path("activationId"))) active = true;
                int value = source.path("resources").path("protection").asInt();
                if (!active || value < 1 || value > 6) {
                    effects.remove(i);
                    updated = true;
                } else if (effect.path("mitigation").path(0).path("reduce").asInt() != value) {
                    ((ObjectNode) effect.path("mitigation").path(0)).put("reduce", value);
                    updated = true;
                }
            }
            if (updated) changes.put(actor.getId(), sheet);
        }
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
                if (sheet.path("effects") instanceof ArrayNode effects)
                    for (int i = effects.size() - 1; i >= 0; i--)
                        if (effects.path(i).path("healingHands").asBoolean() || effects.path(i).path("protectionZoneSource").asBoolean())
                            effects.remove(i);
                if (removeLifeWards(changes, id, originals))
                    reports.add(campaign.actor(id).getName() + ": long rest ended all Life Wards cast by this character.");
            }
        }
        reconcileProtectionZones(changes, originals);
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
                    reports.add(name + ": Life Ward from " + (caster == null ? effect.path("source").asText("an ally") : caster.getName())
                            + " consumed; cleared " + cleared + " HP" + (cleared > 0 ? " instead of a death move." : "; all HP remain permanently marked."));
                    break;
                }
            }
            DeathMoves.sync(sheet);
            if (spectral && !hasSpectral(sheet))
                reports.add(name + ": Spectral Form ended. If inside a solid object, the GM must reposition the token to the nearest open space.");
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
        WitchEffects.synchronize(party, previousParty);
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
        // Task K9: v2 effects that last while their applier holds a cast's effect (Effect.requiresSourceEffect), as v1's pass below.
        Set<String> disabledAppliers = new java.util.HashSet<>();
        for (Campaign.Actor actor : campaign.getActors()) if (actor.isDisabled()) disabledAppliers.add(actor.getId());
        LinkedGrants.reconcileSourceEffects(party, disabledAppliers);
        for (ObjectNode sheet : party.values()) {
            if (!(sheet.path("effects") instanceof ArrayNode effects)) continue;
            for (int i = effects.size() - 1; i >= 0; i--) {
                JsonNode effect = effects.get(i);
                // Task K9: a v2 instance (it has a key) is LinkedGrants.reconcileSourceEffects' (above).
                if (!effect.has("requiresSourceEffect") || effect.path("key").isTextual()) continue;
                Campaign.Actor source = campaign.actor(effect.path("sourceActorId").asText());
                if (source != null && source.isDisabled()) continue;
                ObjectNode caster = party.get(effect.path("sourceActorId").asText());
                boolean active = false;
                if (caster != null) for (JsonNode marker : caster.path("effects"))
                    if (effect.path("requiresSourceEffect").equals(marker.path("name"))
                            && effect.path("activationId").equals(marker.path("id"))) active = true;
                if (!active) effects.remove(i);
            }
        }
        DruidEffects.synchronizeEarth(party);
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
        WarriorAutomation.synchronizeDowntime(warriors, disabledSources);
        InvisibilityEffects.synchronize(warriors);
        // Task Z1: v1's pass zeroes a vaulted Invisibility card's pool; the holders' mirrors follow at once.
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
        for (JsonNode old : before.path("inventory")) {
            Campaign.Actor source = campaign.actor(old.path("witchTalisman").path("sourceActorId").asText());
            if (source == null || !source.isDisabled()) continue;
            ArrayNode inventory = sheet.withArray("inventory");
            boolean present = false;
            for (JsonNode item : inventory) if (item.path("witchTalisman").equals(old.path("witchTalisman"))) present = true;
            if (!present) inventory.add(old.deepCopy());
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
        String title = !reports.isEmpty() && effectReportLines.containsAll(reports) ? "Effect ended" : "Death move - Life Ward / Spectral Form";
        return chatMessage(fromId, fromName, null, "ACTION USED\n" + title + "\n" + actorName
                + reports.stream().map(line -> "\n• " + line).reduce("", String::concat));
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

    /** Title from the action's optional texts.reportTitle, otherwise the generated title. */
    private static String configuredReportTitle(JsonNode sheet, JsonNode source, JsonNode definition, String label, Campaign.Actor actor) {
        String template = definition.path("texts").path("reportTitle").asText("");
        String title = template.isBlank() ? "" : TextTemplates.format(template, textVars(actor, source, label)).strip();
        return title.isEmpty() ? actionReportTitle(sheet, source, label) : title;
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
        return TextTemplates.applyReport(templates, new ArrayList<>(generated), vars, null);
    }

    /** definition.texts.reportTitle formatted, or the fallback when absent or blank. */
    static String configuredTitle(JsonNode definition, String fallback, Map<String, Object> vars) {
        String template = definition == null ? "" : definition.path("texts").path("reportTitle").asText("");
        String title = template.isBlank() ? "" : TextTemplates.format(template, vars).strip();
        return title.isEmpty() ? fallback : title;
    }

    private static String actionReportTitle(JsonNode sheet, JsonNode source, String action) {
        String provenance = source.path("source").asText("");
        String origin;
        if ("Hope feature".equals(provenance)) {
            origin = sheet.path("className").asText(provenance);
        } else {
            var multiclass = java.util.regex.Pattern.compile(
                    "^Multiclass (.+?) - (?:class feature|(.+) (?:foundation|specialization|mastery))$").matcher(provenance);
            origin = multiclass.matches() ? (multiclass.group(2) == null ? multiclass.group(1) : multiclass.group(2))
                    : provenance.replaceFirst("^(?:Ancestry|Community|Transformation|Class feature|Creation|Subclass (?:foundation|specialization|mastery)) - ", "");
            if (provenance.startsWith("Ancestry - ")) origin = origin.replaceFirst(" \\((?:first|second)\\)$", "");
        }
        List<String> parts = new ArrayList<>();
        for (String part : List.of(origin, source.path("name").asText("Feature"), action)) {
            String name = part.strip();
            if (name.isEmpty() || (!parts.isEmpty() && parts.getLast().equals(name))) continue;
            if (!parts.isEmpty() && List.of(" (", ":", " - ").stream().anyMatch(suffix -> name.startsWith(parts.getLast() + suffix)))
                parts.set(parts.size() - 1, name);
            else parts.add(name);
        }
        return String.join(" - ", parts);
    }

    private void publishActionReport(Campaign.Actor actor, JsonNode source, String title, List<String> lines, ObjectNode roll) {
        ObjectNode message = actionReportMessage(actor, source, title, lines, roll);
        deliver(message, message.path("toId").asText(null));
    }

    private ObjectNode actionReportMessage(Campaign.Actor actor, JsonNode source, String title, List<String> lines, ObjectNode roll) {
        String text = "ACTION USED\n" + title + "\n" + actor.getName()
                + lines.stream().map(line -> "\n• " + line).reduce("", String::concat);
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

    private void publishFeatureCheck(Campaign.Actor actor, JsonNode source, String label, DiceRoller.Result result,
                                     String consequence) {
        ObjectNode out = featureRollMessage(actor, source, label, result);
        out.putObject("featureRoll").put("name", source.path("name").asText()).put("result", result.total()).put("consequence", consequence);
        deliver(out, null);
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
                    .put("consequence", roll.consequence().replace("{result}", String.valueOf(result.total()))
                            .replace("{fear}", String.valueOf(fear)));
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

    private void broadcastRollUpdate(ObjectNode roll) {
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
        if (toId.isEmpty() || "dm".equals(toId) || "dm".equals(fromId)) host.dmMessage(update);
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
     * The remaining uses of the character's DM effect, or null when it has no use limit or is gone: v1 {@code dmUsesRemaining},
     * or the use state of a v2 DM effect (task K6, {@link DmCustomEffects#usesRemaining}).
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
        Set<String> resourceIds = session ? sessionResourceIds() : Set.of();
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
                            lines.add(actor.getName() + ": ended " + String.join(", ", new LinkedHashSet<>(ended)));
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
                    } else v2Parts.add("the " + (session ? "session and scene" : "scene") + " event rules were skipped");
                    ObjectNode pools = resets.pools().isEmpty() ? null : sheet.withObject("/resources");
                    for (var entry : resets.pools().entrySet()) {
                        double value = entry.getValue();
                        double before = pools.path(entry.getKey()).asDouble(0);
                        if (value == Math.rint(value) && Math.abs(value) < Integer.MAX_VALUE) pools.put(entry.getKey(), (int) value);
                        else pools.put(entry.getKey(), value);
                        if (before != value) v2Parts.add("reset " + entry.getKey() + " to " + dmmt.online.automation.HostValues.numberText(value));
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
                            v2Parts.add("reset " + value.getKey() + " to " + dmmt.online.automation.HostValues.numberText(next));
                        }
                    }
                }
                if (session && !sheet.has("resources")) sheet.putObject("resources");
                if (sheet.get("resources") instanceof ObjectNode resources) {
                    // A v1 source the sheet itself holds (a stored copy) is reset too, whatever the catalog says now.
                    Set<String> sheetResourceIds = new LinkedHashSet<>(resourceIds);
                    if (session) collectSessionResources(sheet, sheetResourceIds);
                    for (String id : sheetResourceIds) {
                        if (resources.path(id).asInt(0) != 0) {
                            JsonNode definition = findResourceDefinition(sheet, id);
                            if (definition != null && definition.path("sessionHope").asBoolean()) {
                                int dice = Math.max(0, resources.path(id).asInt());
                                int gained = gainTrack(sheet, "hope", dice);
                                cleared.add(dice + " Slayer Dice (gained " + gained + " Hope)");
                            } else {
                                cleared.add(id.substring(0, 1).toUpperCase(java.util.Locale.ROOT) + id.substring(1));
                            }
                            resources.put(id, 0);
                        }
                        JsonNode definition = findResourceDefinition(sheet, id);
                        if (definition != null && definition.has("sessionReset")) {
                            int amount = Math.max(0, featureAmount(definition.path("sessionReset"), sheet));
                            resources.put(id, amount);
                            cleared.add("prepared " + amount + " " + definition.path("label").asText(id));
                        }
                    }
                }
                if (uses == 0 && ended.isEmpty() && cleared.isEmpty() && v2Parts.isEmpty()) continue;
                changed.put(actor.getId(), sheet);
                List<String> parts = new ArrayList<>();
                if (uses > 0) parts.add(uses + (uses == 1 ? " use" : " uses") + " refreshed");
                if (!v2Parts.isEmpty()) parts.add(String.join("; ", v2Parts));
                if (!ended.isEmpty()) parts.add("ended " + String.join(", ", new LinkedHashSet<>(ended)));
                if (!cleared.isEmpty()) parts.add("cleared " + String.join(", ", cleared) + " tokens");
                lines.add(actor.getName() + ": " + String.join("; ", parts));
            }
            if (lines.isEmpty()) lines.add(session ? "No session or scene limits to reset." : "No scene limits to reset.");
            String text = (session ? "NEW SESSION\nSession and scene limits reset." : "SCENE ENDED\nScene limits reset.")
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

    private Set<String> sessionResourceIds() {
        Set<String> ids = new LinkedHashSet<>();
        java.nio.file.Path directory = host.compendiumDirectory();
        if (directory == null || !java.nio.file.Files.isDirectory(directory)) return ids;
        try (var files = java.nio.file.Files.list(directory)) {
            for (var file : files.filter(p -> p.getFileName().toString().endsWith(".json")).toList())
                collectSessionResources(MAPPER.readTree(file.toFile()), ids);
        } catch (IOException e) {
            throw new IllegalStateException("Could not load session-only compendium resources.", e);
        }
        return ids;
    }

    private static void collectSessionResources(JsonNode node, Set<String> ids) {
        if (node.isObject()) {
            for (JsonNode resource : node.path("resources"))
                if (resource.path("session").asBoolean() && !resource.path("id").asText().isBlank())
                    ids.add(resource.path("id").asText());
            node.elements().forEachRemaining(child -> collectSessionResources(child, ids));
        } else if (node.isArray()) node.forEach(child -> collectSessionResources(child, ids));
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

    /**
     * v1: whether a Severe (or worse) hit of {@code sourceId} removes {@code effect} from {@code targetId}'s sheet: an
     * {@code endOnSourceSevere} effect that actor applied (or the actor's own unsourced one), and the actor's own effects that end
     * on Severe damage or less ({@code endOnDamage <= 3}).
     */
    static boolean v1EndsOnSourceSevere(JsonNode effect, String targetId, String sourceId) {
        boolean ownLocalEffect = targetId.equals(sourceId) && !effect.hasNonNull("sourceActorId");
        boolean sourcedEffect = sourceId.equals(effect.path("sourceActorId").asText(""));
        return effect.path("endOnSourceSevere").asBoolean() && (ownLocalEffect || sourcedEffect)
                || targetId.equals(sourceId) && effect.has("endOnDamage") && effect.path("endOnDamage").asInt() <= 3;
    }

    private Map<String, ObjectNode> removeSourceSevereEffects(Campaign.Actor source, int severity) throws IOException {
        Map<String, ObjectNode> changed = new java.util.LinkedHashMap<>();
        for (Campaign.Actor target : campaign.getActors()) {
            if (target.isDisabled()) continue;
            ObjectNode sheet = storedSheet(target.getId());
            JsonNode effects = sheet.path("effects");
            if (!effects.isArray()) continue;
            ArrayNode kept = MAPPER.createArrayNode();
            boolean removed = false;
            for (JsonNode effect : effects) {
                if (v1EndsOnSourceSevere(effect, target.getId(), source.getId())) {
                    removed = true;
                } else {
                    kept.add(effect);
                }
            }
            if (removed) sheet.set("effects", kept);
            // Task K2: v2 effects this actor applied whose end is on the applying actor's Severe damage (endOnSourceSevere).
            if (HostEffectLifecycle.afterSourceDamage(sheet, target.getId(), source.getId(), severity, campaign)) removed = true;
            if (removed) changed.put(target.getId(), sheet);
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
        refreshCatalogSheet(object);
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
                java.nio.file.Path dir = host.compendiumDirectory();
                if (dir == null || !COMPENDIUM_NAME.matcher(name).matches())
                    throw new IllegalArgumentException("Unknown compendium category.");
                java.nio.file.Path file = dir.resolve(name + ".json");
                if (!java.nio.file.Files.isRegularFile(file))
                    throw new IllegalArgumentException("Unknown compendium category.");
                item = ChatCards.compendiumItem(MAPPER.readTree(file.toFile()), reference.path("entryId").asText());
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
        String playerId = requirePlayer(ctx);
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
        broadcast(MAPPER.createObjectNode().put("type", "cardStock").put("actorId", actorId).toString());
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
                    new ChatActionReports.Ref(id, ts), actions).forEach(host::dmMessage);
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
                if (to != null || !text.startsWith("SHORT REST\n") || !msg.path("restDice").isArray() || msg.path("restDice").size() > 100)
                    throw new IllegalArgumentException("Invalid short-rest dice report.");
                ArrayNode dice = out.putArray("restDice");
                String[] lines = text.split("\n");
                for (JsonNode raw : msg.path("restDice")) {
                    String expression = raw.path("expression").asText();
                    int line = raw.path("line").asInt(-1);
                    if (!expression.replaceAll("\\s", "").matches("(?i)\\d*d\\d+(?:[+-]\\d+)*") || !raw.path("value").isInt()
                            || raw.path("value").asInt() < 0 || line < 0)
                        throw new IllegalArgumentException("Invalid downtime die.");
                    if (line + 2 >= lines.length || !lines[line + 2].contains(expression + " = " + raw.path("value").asInt())) continue;
                    ObjectNode die = dice.addObject().put("line", line).put("expression", expression).put("value", raw.path("value").asInt());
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
                            // A v1 DM effect's options are host-rolled; a v2 one's commit after the send (task K6).
                            if (tag.startsWith(prefix) && effect.path("dmManaged").asBoolean() && !DmCustomEffects.isV2(effect))
                                throw new IllegalArgumentException("DM effect options require a transactional roll.");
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
                    .put("consequence", msg.path("consequence").asText().replace("{result}", String.valueOf(result.total())));
        completeRoll(client, msg, out, to, result);
    }

    private record ResolvedDice(DiceRoller.Result result, List<DiceRoller.Detail> breakdown, List<ArrayNode> notes) {}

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

    private void putDiceBreakdown(ObjectNode out, ResolvedDice resolved) {
        if (resolved.breakdown() == null) return;
        ArrayNode details = MAPPER.valueToTree(resolved.breakdown());
        for (int i = 0; i < resolved.notes().size(); i++)
            if (!resolved.notes().get(i).isEmpty()) ((ObjectNode) details.get(i)).set("notes", resolved.notes().get(i));
        out.set("breakdown", details);
    }

    private static boolean isDoublingLabel(String label) {
        return "Smite".equals(label) || label.startsWith("Smite:")
                || "Invoke Torment".equals(label) || label.startsWith("Invoke Torment:")
                || "First Strike".equals(label) || label.contains("First Strike (double damage)");
    }

    private ResolvedDice resolveDice(JsonNode msg) {
        boolean doubled = msg.path("expression").asText().matches("^\\(.*\\)\\*2$")
                && msg.path("contributions").isArray()
                && java.util.stream.StreamSupport.stream(msg.path("contributions").spliterator(), false)
                .anyMatch(part -> java.util.stream.StreamSupport.stream(part.path("notes").spliterator(), false)
                        .anyMatch(note -> isDoublingLabel(note.path("label").asText())));
        if (doubled) {
            String label = java.util.stream.StreamSupport.stream(msg.path("contributions").spliterator(), false)
                    .flatMap(part -> java.util.stream.StreamSupport.stream(part.path("notes").spliterator(), false))
                    .map(note -> note.path("label").asText()).filter(OnlineSessionServer::isDoublingLabel)
                    .findFirst().orElseThrow();
            label = label.startsWith("Invoke Torment") ? "Invoke Torment"
                    : label.contains("First Strike") ? "First Strike" : "Smite";
            JsonNode doublingSource = null;
            for (JsonNode part : msg.path("contributions"))
                if (isDoublingLabel(part.path("label").asText()) && part.hasNonNull("rollSource"))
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
                if ("0".equals(single) && isDoublingLabel(part.path("label").asText())) {
                    contributions.remove(i);
                    continue;
                }
                ((ObjectNode) part).put("expression", single);
                if (part.path("notes") instanceof ArrayNode notes)
                    for (int j = notes.size() - 1; j >= 0; j--)
                        if (isDoublingLabel(notes.get(j).path("label").asText())) notes.remove(j);
            }
            ResolvedDice resolved = resolveDice(base);
            List<DiceRoller.Detail> details = resolved.breakdown() == null
                    ? new ArrayList<>(List.of(new DiceRoller.Detail("Damage", resolved.result().expression(),
                    resolved.result().rolls(), resolved.result().total()))) : new ArrayList<>(resolved.breakdown());
            details.add(new DiceRoller.Detail(label, String.valueOf(resolved.result().total()), List.of(), resolved.result().total(), doublingSource));
            List<ArrayNode> notes = new ArrayList<>(resolved.notes());
            while (notes.size() < details.size()) notes.add(MAPPER.createArrayNode());
            notes.getLast().addObject().put("label", label).put("impact", "Doubled the entire damage total, including all bonuses.");
            return new ResolvedDice(new DiceRoller.Result("(" + resolved.result().expression() + ")*2", resolved.result().rolls(),
                    Math.multiplyExact(resolved.result().total(), 2)), details, notes);
        }
        DiceRoller.Result result = DiceRoller.roll(msg.path("expression").asText(""), config.maxDice(), diceRandom);
        List<DiceRoller.Detail> breakdown = null;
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
                if (msg.path("damageRules").path("maximumOnes").asBoolean() && !breakdownNotes.isEmpty())
                    breakdownNotes.getFirst().addObject().put("label", "Exacting").put("impact", "Damage dice showing 1 count as maximum; Combo Dice remain unmodified.");
                if (msg.path("damageRules").has("rerollBelow") && !breakdownNotes.isEmpty())
                    breakdownNotes.getFirst().addObject().put("label", "Deadly Raptor")
                            .put("impact", "Rerolled damage dice below Proficiency (" + msg.path("damageRules").path("rerollBelow").asInt() + ") once.");
                JsonNode onesRule = msg.path("damageRules").path("weaponRules");
                if (onesRule.has("onesAs") && !breakdownNotes.isEmpty())
                    breakdownNotes.getFirst().addObject().put("label", onesRule.path("label").asText("Weapon feature").isBlank() ? "Weapon feature" : onesRule.path("label").asText())
                            .put("impact", "Damage dice showing 1 deal " + onesRule.path("onesAs").asInt() + " instead.");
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
                    String label = explodeRule.path("label").asText("").isBlank() ? (repeat ? "Recursive" : "Brutal") : explodeRule.path("label").asText();
                    if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                    StringBuilder expression = new StringBuilder();
                    for (int i = 0; i < extraDice.size(); ) {
                        int sides = extraDice.get(i)[0], run = 0;
                        while (i < extraDice.size() && extraDice.get(i)[0] == sides) { run++; i++; }
                        expression.append(expression.isEmpty() ? "" : "+").append(run).append("d").append(sides);
                    }
                    List<Integer> faces = extraDice.stream().map(die -> die[1]).toList();
                    breakdown.add(new DiceRoller.Detail(label + ": extra dice", expression.toString(), faces, extra,
                            explodeRule.hasNonNull("rollSource") ? rollSource(explodeRule) : breakdown.getFirst().rollSource()));
                    while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                    breakdownNotes.get(breakdown.size() - 1).addObject().put("label", label)
                            .put("impact", repeat ? "Each maximum damage die rolled another die, repeatedly." : "Each maximum damage die rolled one additional die.");
                    List<Integer> all = new ArrayList<>(result.rolls());
                    all.addAll(faces);
                    result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
                }
            }
            if (onesBonusDice > 0) {
                int sides = onesBonusRule.path("onesBonus").asInt();
                if (result.rolls().size() + onesBonusDice > config.maxDice())
                    throw new IllegalArgumentException("Extra damage dice exceed the host's dice limit.");
                List<Integer> faces = new ArrayList<>();
                for (int i = 0; i < onesBonusDice; i++) faces.add(diceRandom.nextInt(sides) + 1);
                int extra = faces.stream().mapToInt(Integer::intValue).sum();
                String label = onesBonusRule.path("label").asText("").isBlank() ? "Weapon feature" : onesBonusRule.path("label").asText();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                breakdown.add(new DiceRoller.Detail(label + ": extra dice", onesBonusDice + "d" + sides, faces, extra,
                        onesBonusRule.hasNonNull("rollSource") ? rollSource(onesBonusRule) : breakdown.getFirst().rollSource()));
                while (breakdownNotes.size() < breakdown.size()) breakdownNotes.add(MAPPER.createArrayNode());
                breakdownNotes.get(breakdown.size() - 1).addObject().put("label", label)
                        .put("impact", "Each damage die showing 1 added a d" + sides + ".");
                List<Integer> all = new ArrayList<>(result.rolls());
                all.addAll(faces);
                result = new DiceRoller.Result(result.expression() + "+" + extra, all, result.total() + extra);
            }
            if (msg.path("damageRules").has("comboDie")) {
                JsonNode die = msg.path("damageRules").path("comboDie");
                if (!die.isInt()) throw new IllegalArgumentException("Invalid Combo Die.");
                List<Integer> combo = DiceRoller.combo(die.asInt(), config.maxDice() - result.rolls().size(), diceRandom);
                int extra = combo.stream().mapToInt(Integer::intValue).sum();
                if (breakdown == null) breakdown = new ArrayList<>(List.of(new DiceRoller.Detail("Damage", result.expression(), result.rolls(), result.total())));
                int comboIndex = -1;
                for (int i = 0; i < breakdown.size(); i++) {
                    DiceRoller.Detail detail = breakdown.get(i);
                    if (detail.total() == 0 && detail.rolls().isEmpty()
                            && (detail.label().contains("Combo Strike"))) {
                        comboIndex = i;
                        break;
                    }
                }
                DiceRoller.Detail comboDetail = new DiceRoller.Detail("Combo Strike rolls",
                        combo.size() + "d" + die.asInt(), combo, extra,
                        comboIndex < 0 ? null : breakdown.get(comboIndex).rollSource());
                ArrayNode comboNotes = MAPPER.createArrayNode();
                if (comboIndex >= 0) {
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
                int resonanceIndex = -1;
                for (int i = 0; i < breakdown.size(); i++) {
                    DiceRoller.Detail detail = breakdown.get(i);
                    if (detail.rolls().isEmpty() && detail.total() == 0
                            && ("Sacred Resonance".equals(detail.label()) || detail.label().endsWith(" - Sacred Resonance"))) {
                        resonanceIndex = i;
                        break;
                    }
                }
                if (resonanceIndex >= 0) {
                    DiceRoller.Detail detail = breakdown.get(resonanceIndex);
                    breakdown.set(resonanceIndex, new DiceRoller.Detail(detail.label(), String.valueOf(extra), List.of(), extra, detail.rollSource()));
                } else {
                    resonanceIndex = breakdown.size();
                    breakdown.add(new DiceRoller.Detail("Sacred Resonance", String.valueOf(extra), List.of(), extra));
                }
                while (breakdownNotes.size() <= resonanceIndex) breakdownNotes.add(MAPPER.createArrayNode());
                breakdownNotes.get(resonanceIndex).addObject().put("label", "Matched")
                        .put("impact", "Matching damage dice add " + extra + " additional damage.");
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
        return new ResolvedDice(result, breakdown, breakdownNotes);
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

    private synchronized boolean applyAutomaticFeatureTriggers(Client client, ObjectNode roll) throws IOException {
        Campaign.Actor actor = campaign.actor(roll.path("actorId").asText());
        boolean linkedTokens = roll.path("source").asText().contains("option:effect:");
        if (actor == null || !client.playerId.equals(actor.getOwnerId())) {
            if (linkedTokens) throw new IllegalArgumentException("Only the recipient's owner can spend Invisibility tokens.");
            return false;
        }
        ObjectNode sheet = storedSheet(actor.getId());
        boolean changed = false;
        Map<String, ObjectNode> changedSheets = new java.util.LinkedHashMap<>();
        changedSheets.put(actor.getId(), sheet);
        List<String> tags = List.of(roll.path("source").asText("").split(","));
        boolean duality = "duality".equals(roll.path("kind").asText());
        Set<String> rollExpirations = DmCustomEffects.matchingRolls(sheet, tags, duality);
        if (!rollExpirations.isEmpty()) {
            DmCustomEffects.consume(sheet, rollExpirations);
            changed = true;
        }
        if (!duality) {
            // Task G3a: the v2 effect lifecycle's events of a damage or plain roll (damage.dealt ends an effect as v1's
            // commitRollOptions did once the dialog sent the damage roll). The roll is already in chat: nothing waits on this.
            HostEffectLifecycle.Outcome lifecycle = HostEffectLifecycle.afterRoll(sheet, actor.getId(), roll, campaign);
            changed |= lifecycle.changed();
            if (!lifecycle.lines().isEmpty()) roll.putObject("featureRoll").put("name", "Card automation")
                    .put("result", roll.path("total").asInt()).put("consequence", String.join(" ", lifecycle.lines()));
            if (!changed) return false;
            commitFeatureSheets(changedSheets, roll, true);
            sendFeatureState(actor, sheet);
            return true;
        }
        if (linkedTokens) {
            Map<String, ObjectNode> party = new java.util.LinkedHashMap<>();
            Map<String, ObjectNode> before = new java.util.LinkedHashMap<>();
            for (Campaign.Actor candidate : campaign.getActors()) {
                if (candidate.isDisabled()) continue;
                if (!candidate.getId().equals(actor.getId()) && store.loadSheet(campaign.getId(), candidate.getId()) == null) continue;
                ObjectNode other = candidate.getId().equals(actor.getId()) ? sheet : storedSheet(candidate.getId());
                party.put(candidate.getId(), other);
                before.put(candidate.getId(), other.deepCopy());
            }
            changed = InvisibilityEffects.spendSelected(party, actor.getId(), roll) || changed;
            party.forEach((id, other) -> {
                if (!other.equals(before.get(id))) changedSheets.put(id, other);
            });
        }
        for (String tag : tags) {
            if (!tag.startsWith("featureAction:card:")) continue;
            String key = tag.substring("featureAction:".length(), tag.lastIndexOf(':'));
            JsonNode source = featureSource(sheet, key);
            // v1 chatBenefits/hostRollAction of a roll's card action, read through the P4 accessor (G2c); a v2 source pays its
            // requested roll through its own automation batch.
            SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation(key, source.path("name").asText(), null),
                    source.path("automation"));
            if (!resolved.isV1()) continue;
            JsonNode automation = resolved.v1();
            for (JsonNode action : automation.path("actions")) {
                if (!action.path("actionRoll").isObject() || !action.path("chatBenefits").isArray()
                        || !tag.equals("featureAction:" + key + ":" + action.path("id").asText())) continue;
                boolean active = key.startsWith("card:Copycat/");
                for (JsonNode card : sheet.path("loadout"))
                    if (key.equals("card:" + card.path("name").asText())) active = true;
                if (!active) throw new IllegalArgumentException("This spell must be in your active loadout.");
                if (action.path("hostRollAction").asBoolean()) {
                    if (!tags.contains("spellcast") || tags.contains("reaction"))
                        throw new IllegalArgumentException("This action requires a Spellcast action roll.");
                    applyFeatureCost(sheet, action.path("cost"));
                    useFeatureLimit(sheet, key, automation.path("uses"));
                }
                attachActionBenefits(roll, actor, sheet, action, actionBenefits(sheet, key, action));
                changed = true;
            }
        }
        if (tags.contains("spellcast")) {
            for (String tag : tags) {
                if (!tag.startsWith("card:Copycat/")) continue;
                JsonNode copiedSource = featureSource(sheet, tag);
                JsonNode automation = storedV1(copiedSource.path("automation"));
                if (!automation.path("automaticRestUse").asBoolean()) continue;
                JsonNode difficulty = automation.path("spellcastDifficulty");
                if (!difficulty.isInt() || !automation.path("uses").isObject())
                    throw new IllegalArgumentException("Invalid copied spell difficulty or rest limit.");
                roll.put("difficulty", difficulty.asInt());
                int hope = roll.path("rolls").path(0).asInt();
                int fear = roll.path("rolls").path(1).asInt();
                if (!automation.path("automaticRestUseOnAttempt").asBoolean()
                        && hope != fear && roll.path("total").asDouble() < difficulty.asDouble()) continue;
                useFeatureLimit(sheet, tag, automation.path("uses"));
                roll.withArray("featureUses").add(actor.getId() + ":" + tag + ":automaticRestUse");
                changed = true;
            }
            for (String tag : tags) {
                if (!tag.startsWith("card:")) continue;
                String bookName = tag.substring("card:".length());
                boolean present = false;
                for (String location : List.of("loadout", "vault"))
                    for (JsonNode card : sheet.path(location))
                        if (bookName.equals(card.path("name").asText())) present = true;
                if (present) continue;
                JsonNode catalogCard = catalogDomainCard(bookName);
                if (catalogCard == null) continue;
                if (storedV1(catalogCard.path("automation")).path("automaticRestUse").asBoolean())
                    throw new IllegalArgumentException("This spell must be in your active loadout.");
                for (JsonNode spell : catalogCard.path("spells"))
                    if (tags.contains("card:" + spell.path("name").asText())
                            && storedV1(spell.path("automation")).path("automaticRestUse").asBoolean())
                        throw new IllegalArgumentException("This spell must be in your active loadout.");
            }
            for (String location : List.of("loadout", "vault")) for (JsonNode card : sheet.path(location)) {
                String bookName = card.path("name").asText();
                if (!tags.contains("card:" + bookName)) continue;
                JsonNode catalogCard = catalogDomainCard(bookName);
                JsonNode spells = catalogCard == null ? card.path("spells") : catalogCard.path("spells");
                List<JsonNode> trackedSources = new ArrayList<>();
                trackedSources.add(catalogCard == null ? card : catalogCard);
                spells.forEach(trackedSources::add);
                for (JsonNode spell : trackedSources) {
                    String spellName = spell.path("name").asText();
                    if (!tags.contains("card:" + spellName)) continue;
                    // v1 automaticRestUse (task L2), with its uses and spellcastDifficulty, through the P4 accessor.
                    JsonNode automation = storedV1(spell.path("automation"));
                    if (!automation.path("automaticRestUse").asBoolean()) continue;
                    if (!"loadout".equals(location))
                        throw new IllegalArgumentException("This spell must be in your active loadout.");
                    JsonNode difficulty = automation.path("spellcastDifficulty");
                    if (!difficulty.isInt() || !automation.path("uses").isObject())
                        throw new IllegalArgumentException("Invalid spell difficulty or rest limit.");
                    roll.put("difficulty", difficulty.asInt());
                    int hope = roll.path("rolls").path(0).asInt();
                    int fear = roll.path("rolls").path(1).asInt();
                    if (!automation.path("automaticRestUseOnAttempt").asBoolean()
                            && hope != fear && roll.path("total").asDouble() < difficulty.asDouble()) continue;
                    String key = "card:" + bookName + (spellName.equals(bookName) ? "" : "/" + spellName);
                    useFeatureLimit(sheet, key, automation.path("uses"));
                    roll.withArray("featureUses").add(actor.getId() + ":" + key + ":automaticRestUse");
                    changed = true;
                }
            }
        }
        for (String key : roll.path("source").asText("").split(",")) {
            if (!key.startsWith("feat:")) continue;
            JsonNode source;
            boolean available = false;
            for (String field : List.of("features", "heritage"))
                for (JsonNode feature : sheet.path(field))
                    if (key.equals("feat:" + feature.path("name").asText())) available = true;
            for (JsonNode effect : sheet.path("effects"))
                for (JsonNode feature : effect.path("features"))
                    if (key.equals("feat:" + feature.path("name").asText())) available = true;
            if (!available) continue;
            source = featureSource(sheet, key);
            // v1 automatic triggers (their claims and repeatable/exclusiveRollGroup checks in validateTrigger) are read through
            // the v1 view; a v2 source's automatic after-roll rules are run and claimed through the automation batch (G2b).
            SourceAutomation resolved = SourceAutomation.resolve(catalogAutomation(key, source.path("name").asText(), null), source.path("automation"));
            if (!resolved.isV1()) continue;
            JsonNode automation = resolved.v1();
            for (JsonNode trigger : automation.path("rollTriggers")) {
                if (!trigger.path("automatic").asBoolean() || !key.equals(trigger.path("on").asText())
                        || !"success".equals(trigger.path("when").asText())
                        || !"self".equals(trigger.path("audience").asText("self"))
                        || trigger.has("cost") || trigger.has("uses") || !trigger.path("steps").isArray()) continue;
                boolean effectOnly = !trigger.path("steps").isEmpty();
                for (JsonNode step : trigger.path("steps"))
                    if (!"effect".equals(step.path("op").asText()) || !step.path("effect").isObject()) effectOnly = false;
                if (!effectOnly) continue;
                JsonNode difficulty = trigger.has("difficulty") ? trigger.path("difficulty") : roll.path("difficulty");
                if (!difficulty.isNumber()) throw new IllegalArgumentException("Automatic feature success requires a numeric difficulty.");
                int hope = roll.path("rolls").path(0).asInt();
                int fear = roll.path("rolls").path(1).asInt();
                if (hope != fear && roll.path("total").asDouble() < difficulty.asDouble()) continue;
                validateTrigger(actor, key, trigger, roll);
                applyFeatureSteps(sheet, trigger.path("steps"), source.path("name").asText(), actor, key, new ArrayList<>());
                roll.withArray("featureUses").add(actor.getId() + ":" + key + ":" + trigger.path("id").asText());
                changed = true;
            }
        }
        changed |= applyExpendingOptions(sheet, roll, tags);
        changed |= applyReloading(sheet, roll);
        changed |= applyDomainSuccess(sheet, actor, roll);
        List<String> formReports = new ArrayList<>(ArcanaSageRules.finishForms(sheet, roll));
        // Task G3a: the v2 effect lifecycle's attack.made, action.used and damage.dealt events of this roll.
        HostEffectLifecycle.Outcome lifecycle = HostEffectLifecycle.afterRoll(sheet, actor.getId(), roll, campaign);
        formReports.addAll(lifecycle.lines());
        changed |= lifecycle.changed();
        if (!formReports.isEmpty()) {
            roll.putObject("featureRoll").put("name", "Card automation").put("result", roll.path("total").asInt())
                    .put("consequence", String.join(" ", formReports));
            changed = true;
        }
        if (!changed) return false;
        commitFeatureSheets(changedSheets, roll, true);
        for (var entry : changedSheets.entrySet()) sendFeatureState(campaign.actor(entry.getKey()), entry.getValue());
        return true;
    }

    /**
     * The weapon as used by a roll: its {@code weaponProfile:} alternate statistics and an attack-linked
     * {@code damageDie:} size, accepted only when the weapon's catalog automation declares them.
     */
    private JsonNode profiledWeapon(ObjectNode sheet, JsonNode weapon, List<String> tags) {
        String name = weapon.path("name").asText();
        // Task R2: alternateProfiles and the roll options' damageDie through the P4 accessor (v2 weaponProfile and outgoingDamage).
        SourceAutomation automation = sourceAutomation("weapon:" + name, name, weapon.path("automation"));
        ObjectNode result = null;
        for (String tag : tags) {
            if (tag.startsWith("weaponProfile:")) {
                for (HostWeaponRules.Profile profile : HostWeaponRules.profiles(automation, weapon, weaponFold(sheet)))
                    if (tag.substring("weaponProfile:".length()).equals(profile.label())) {
                        if (result == null) result = weapon.deepCopy();
                        if (profile.damage() != null) result.put("damage", profile.damage());
                        if (profile.range() != null) result.put("range", profile.range());
                    }
            } else if (tag.matches("damageDie:\\d+")) {
                String sides = tag.substring("damageDie:".length());
                boolean declared = false;
                for (String die : HostWeaponRules.declaredDamageDice(automation, name))
                    if (sides.equals(die)) declared = true;
                if (!declared) continue;
                if (result == null) result = weapon.deepCopy();
                result.put("damage", result.path("damage").asText().replaceFirst("(?i)(\\d*)d\\d+", "$1d" + sides));
            }
        }
        return result == null ? weapon : result;
    }

    /** Reloading weapons: roll the check die after every new attack; on a failure the weapon becomes Unloaded. */
    /**
     * Item roll options with {@code expendOn}: when the option's own die shows that face, the option's
     * {@code requiresResource} pool is emptied and the roll card reports it (Superior Alconite Crystal).
     */
    private boolean applyExpendingOptions(ObjectNode sheet, ObjectNode roll, List<String> tags) {
        boolean changed = false;
        for (JsonNode item : sheet.path("inventory")) {
            if (item.path("custom").asBoolean()) continue;
            String name = item.path("name").asText();
            String prefix = "option:item:" + name + ":";
            if (name.isBlank() || tags.stream().noneMatch(tag -> tag.startsWith(prefix))) continue;
            // Task R2: v1 expendOn through the P4 accessor; a v2 item expends through its after-roll rule (task G2e).
            JsonNode automation = v1Automation("item:" + name, name, item.path("automation"));
            for (JsonNode option : automation.path("rollOptions")) {
                int face = option.path("expendOn").asInt(0);
                String resource = option.path("requiresResource").asText("");
                String id = option.path("id").asText();
                if (face < 1 || resource.isBlank() || id.isBlank()
                        || !tags.contains(prefix + id) && !tags.contains(prefix + "roll:" + id + ":" + id)) continue;
                String label = optionContributionLabel(name, option.path("label").asText(""));
                if (!optionDieShows(roll, label, face)) continue;
                sheet.withObject("/resources").put(resource, 0);
                sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
                String consequence = name + " rolled " + face + ": its energy is expended until it is recharged as a downtime move.";
                JsonNode existing = roll.path("featureRoll");
                if (existing.isObject())
                    ((ObjectNode) existing).put("consequence", existing.path("consequence").asText() + " " + consequence);
                else roll.putObject("featureRoll").put("name", name).put("result", face).put("consequence", consequence);
                changed = true;
            }
        }
        return changed;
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
                throw new IllegalArgumentException(weaponName + " is unloaded. Mark a Stress to reload it before attacking.");
        DiceRoller.Result check = DiceRoller.roll(reloading.dice(), config.maxDice(), diceRandom);
        int fail = reloading.fail();
        String die = reloading.dice().replaceFirst("^1d", "d");
        String effectName = weaponName + ": Unloaded";
        String consequence;
        if (check.total() == fail) {
            ObjectNode effect = sheet.withArray("effects").addObject();
            effect.put("id", "reload-" + java.util.UUID.randomUUID()).put("name", effectName).put("kind", "debuff")
                    .put("until", "manual").put("unloadedWeapon", weaponName).put("sourceKey", "weapon:" + weaponName)
                    .put("source", weaponName)
                    .put("text", "You must mark a Stress to reload " + weaponName + " before you can fire it again.");
            ObjectNode action = effect.putArray("actions").addObject();
            action.put("id", "reload").put("label", "Reload").put("endEffect", effectName);
            action.putObject("cost").put("stress", 1);
            sheet.put("featureRevision", sheet.path("featureRevision").asLong() + 1);
            consequence = "Reloading " + die + ": " + check.total() + ". " + weaponName + " is unloaded: mark a Stress to reload it before firing again.";
        } else consequence = "Reloading " + die + ": " + check.total() + ". " + weaponName + " stays loaded.";
        JsonNode existing = roll.path("featureRoll");
        if (existing.isObject())
            ((ObjectNode) existing).put("consequence", existing.path("consequence").asText() + " " + consequence);
        else roll.putObject("featureRoll").put("name", "Reloading").put("result", check.total()).put("consequence", consequence);
        return true;
    }

    private String invisibilityRollRef(Client client, JsonNode request) {
        if (!request.path("source").asText().contains("option:effect:")) return null;
        String ref = request.path("ref").asText();
        if (ref.isBlank() || ref.length() > 80) return null;
        return sessionId + ":" + client.playerId + ":" + request.path("actorId").asText() + ":" + ref;
    }

    private JsonNode catalogDomainCard(String name) throws IOException {
        java.nio.file.Path directory = host.compendiumDirectory();
        if (directory == null) return null;
        java.nio.file.Path file = directory.resolve("domain-cards.json");
        if (!java.nio.file.Files.isRegularFile(file)) return null;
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
            host.dmMessage(message);
        }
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
