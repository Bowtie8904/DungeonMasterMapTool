package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.HostValues;
import dmmt.online.automation.Js;
import dmmt.online.automation.MitigationRules;
import dmmt.online.automation.PassiveStatFold;
import dmmt.online.automation.RuleTexts;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.automation.SourceAutomation;
import dmmt.service.JsonMappers;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.servlet.FilterHolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The Online Play host: HTTP login, asset and sheet endpoints plus the WebSocket game channel (protocol 3.41.4).
 * It never touches JavaFX; the application feeds it states with {@link #publish} and answers moves through
 * {@link Host}.
 */
public final class OnlineSessionServer {
    private static final Logger LOG = Logger.getLogger(OnlineSessionServer.class.getName());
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
        default CompletableFuture<MoveResult> mapPing(String playerId, String mapId, String levelId, double x, double y) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Map pings are unavailable on this host"));
        }

        default CompletableFuture<MoveResult> togglePortal(String playerId, String id, String mapId, String levelId) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Portal controls are unavailable on this host"));
        }

        default CompletableFuture<MoveResult> rotateToken(String playerId, String tokenId, String mapId,
                                                           String levelId, double rotationDeg) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Token rotation is unavailable on this host"));
        }

        default CompletableFuture<MoveResult> setTokenCondition(String playerId, String tokenId, String mapId,
                                                                 String levelId, String type, String name,
                                                                 String conditionId, String iconId, boolean enabled) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Token conditions are unavailable on this host"));
        }

        default void measurementsChanged() { }

        /** Folder with the Daggerheart compendium JSON files (docs/DAGGERHEART_DATA.md); null disables it. */
        default Path compendiumDirectory() { return null; }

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

    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;

    // ---- instance state; each mutable field names the lock or threading rule that guards it ----

    final SessionContext session;
    private final Config config;
    final CampaignStore store;
    final CampaignNotes notes;
    private final AssetRegistry assets;
    private final Host host;
    private final HostCatalog hostCatalog;
    private final Object handoutsLock = new Object();
    // Guarded by handoutsLock.
    CampaignHandouts handouts;
    // Written under this and the lifecycle lock (start, stop); isRunning() and port() read it without a lock.
    private Javalin app;
    /** Serializes {@link #start()} and {@link #stop()}; taken before the server's own monitor. */
    private final Object lifecycle = new Object();
    // Written under this and the lifecycle lock (start, stop).
    private ScheduledExecutorService pinger;

    SheetStore.SheetDiagnostics sheetDiagnostics() {
        return session.sheets.sheetDiagnostics();
    }

    HostCatalog.Diagnostics catalogDiagnostics() {
        return hostCatalog.diagnostics();
    }

    public String dmSheetUrl(String actorId) {
        return session.players.dmSheetUrl(actorId);
    }

    public void revokeDmSheet(String url) {
        session.players.revokeDmSheet(url);
    }

    /** A local-only capability for the DM's embedded chat page; never include this URL in invite links or snapshots. */
    public String dmChatUrl() {
        return session.players.dmChatUrl();
    }

    /** Whether a connection from {@code address} presenting {@code token} is the hosting DM's chat page. */
    boolean dmChatAuthorized(String address, String token) {
        return session.players.dmChatAuthorized(address, token);
    }

    public OnlineSessionServer(Config config, Campaign campaign, CampaignStore store, AssetRegistry assets, Host host) {
        this.session = new SessionContext(this, config, campaign, store, assets, host);
        this.config = config;
        this.store = store;
        this.notes = session.notes;
        this.hostCatalog = session.hostCatalog;
        this.assets = assets;
        this.host = host;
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
        // The shared texts file of the catalog folder must be valid before hosting starts; an invalid file is
        // reported here (TextCatalog.InvalidTexts names the file), never replaced by wording in code. A folder without one gets a
        // copy of the shipped file. Without a catalog folder (none configured or created) hosting
        // runs without catalogs and with the shipped texts. The texts are read once here: the host's phrases and GET /api/texts use
        // this snapshot for the whole session, so the host and every page agree; edits count from the next hosting start.
        TextCatalog snapshot = TextCatalog.forHosting(host.compendiumDirectory());
        session.texts(snapshot);
        TextCatalog.useHosting(snapshot);
        session.channels.sessionId = UUID.randomUUID().toString();
        session.players.dmSheetGrants.clear();
        session.channels.dmChatClients.clear();
        session.players.dmChatToken = session.players.newDmChatToken();
        session.dice.sessionRolls.clear();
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
                    new FilterHolder(new Filter() {
                        @Override
                        public void doFilter(ServletRequest req, ServletResponse res,
                                             FilterChain chain) throws IOException, ServletException {
                            HttpServletRequest request = (HttpServletRequest) req;
                            if (session.players.playerOf(PlayerSessions.cookieValue(request.getHeader("Cookie"))) == null
                                    && session.players.dmSheetGrant(request.getRemoteAddr(), request.getParameter("dm-sheet")) == null
                                    && !session.players.dmChatAuthorized(request.getRemoteAddr(), request.getParameter("dm-chat"))) {
                                ((HttpServletResponse) res).sendError(401, "Login required");
                                return;
                            }
                            chain.doFilter(req, res);
                        }
                    }), "/ws", EnumSet.of(DispatcherType.REQUEST)));
        });
        javalin.get("/api/session", session.players::handleSession);
        javalin.post("/api/login", session.players::handleLogin);
        javalin.post("/api/logout", session.players::handleLogout);
        javalin.get("/api/preferences", ctx -> session.players.handlePreferences(ctx, false));
        javalin.put("/api/preferences", ctx -> session.players.handlePreferences(ctx, true));
        javalin.get("/api/sheet/{id}", ctx -> session.sheets.withSheetOperation(ctx, session.sheetApi::handleSheet));
        javalin.get("/api/copycat/{id}", ctx -> session.sheets.withSheetOperation(ctx, session.batches::handleCopycatCandidates));
        javalin.get("/api/splendor/{id}", ctx -> session.sheets.withSheetOperation(ctx, session.batches::handleSplendorCandidates));
        javalin.put("/api/sheet/{id}", ctx -> session.sheets.withSheetOperation(ctx, session.sheetApi::handleSheetSave));
        javalin.post("/api/sheet/{id}/demiplane", session.sheetApi::handleDemiplaneImport);
        javalin.post("/api/feature", ctx -> session.sheets.withSheetOperation(ctx, session.features::handleFeature));
        javalin.post("/api/death-move", ctx -> session.sheets.withSheetOperation(ctx, session.deaths::handleDeathMove));
        javalin.get("/api/death-move/{id}", ctx -> session.sheets.withSheetOperation(ctx, session.deaths::handleDeathOptions));
        javalin.post("/api/death-recovery", ctx -> session.sheets.withSheetOperation(ctx, session.deaths::handleDeathRecovery));
        javalin.post("/api/roll-reward", ctx -> session.sheets.withSheetOperation(ctx, session.steps::handleRollReward));
        javalin.post("/api/automation/batch", ctx -> session.sheets.withSheetOperation(ctx, session.batches::handleAutomationBatch));
        javalin.post("/api/damage-taken", ctx -> session.sheets.withSheetOperation(ctx, session.features::handleDamageTaken));
        javalin.get("/api/notes", ctx -> handleNotes(ctx, "list"));
        javalin.get("/api/notes/content", ctx -> handleNotes(ctx, "read"));
        javalin.post("/api/notes", ctx -> handleNotes(ctx, "edit"));
        javalin.get("/api/handouts", this::handleHandoutList);
        javalin.get("/api/handouts/{id}", this::handleHandoutImage);
        javalin.post("/api/chat-cards", ctx -> session.sheets.withSheetOperation(ctx, session.cards::handleShareCard));
        javalin.get("/api/chat-cards/{id}", ctx -> session.sheets.withSheetOperation(ctx, session.cards::handleCardStock));
        javalin.post("/api/chat-cards/{id}/grab", ctx -> session.sheets.withSheetOperation(ctx, session.cards::handleGrabCard));
        javalin.get("/api/texts", this::handleTexts);
        javalin.get("/api/compendium", this::handleCompendiumIndex);
        javalin.get("/api/compendium/{category}", this::handleCompendiumCategory);
        javalin.get("/api/dm/compendium/actors", this::handleDmCompendiumActors);
        javalin.get("/api/dm/catalog/{category}", this::handleCatalogCopy);
        javalin.post("/api/dm/catalog/{category}/entries", ctx -> handleCatalogEntry(ctx, "create"));
        javalin.get("/api/dm/catalog/{category}/entries/{id}", ctx -> handleCatalogEntry(ctx, "read"));
        javalin.put("/api/dm/catalog/{category}/entries/{id}", ctx -> handleCatalogEntry(ctx, "overwrite"));
        javalin.post("/api/dm/compendium/add", ctx -> session.sheets.withSheetOperation(ctx, request -> handleDmCompendiumAction(request, false)));
        javalin.post("/api/dm/compendium/link", ctx -> session.sheets.withSheetOperation(ctx, request -> handleDmCompendiumAction(request, true)));
        javalin.put("/api/actors/{id}/artwork", this::handleArtwork);
        javalin.get("/api/actors/{id}/artwork", this::handleArtworkSettings);
        javalin.get("/a/{name}", this::handleAsset);
        javalin.get("/t/{key}/{level}/{tile}", this::handleTile);
        javalin.get("/sheet/{id}", this::serveIndex);
        javalin.get("/", this::serveIndex);
        javalin.ws("/ws", ws -> {
            ws.onConnect(this::onConnect);
            ws.onMessage(ctx -> {
                session.sheets.sheetOperation.set(new SheetStore.SheetOperation());
                try {
                    onMessage(ctx, ctx.message());
                } catch (Exception e) {
                    LOG.log(Level.WARNING, "WebSocket message failed: " + e, e);
                    session.channels.sendTo(ctx, session.channels.error("Request failed"));
                } finally {
                    session.sheets.sheetOperation.remove();
                }
            });
            ws.onClose(ctx -> session.players.onDisconnect(ctx.sessionId()));
        });
        javalin.start(config.port());
        app = javalin;
        AtomicInteger senderIds = new AtomicInteger();
        session.channels.sendExecutor = Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "online-send-" + senderIds.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        pinger = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "online-ping");
            thread.setDaemon(true);
            return thread;
        });
        pinger.scheduleWithFixedDelay(session.players::pingClients, 1, PlayerSessions.PING_INTERVAL_SECONDS,
                TimeUnit.SECONDS);
    }

    /** Sends an application-level ping; the browser answers with {@code pong} so the DM sees each player's latency. */
    void pingClients() {
        session.players.pingClients();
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
            ExecutorService sender;
            synchronized (this) {
                if (app == null) {
                    return;
                }
                stopping = app;
                if (pinger != null) {
                    pinger.shutdownNow();
                    pinger = null;
                }
                session.channels.broadcast("{\"type\":\"kicked\",\"reason\":\"Session ended\"}");
                for (OnlineClient client : new ArrayList<>(session.channels.clients.values())) {
                    try {
                        session.channels.closeAfterFlush(client.ctx, 1001, "Session ended");
                    } catch (RuntimeException e) {
                        // Already closed.
                        LOG.log(Level.FINE, "Could not close a player connection", e);
                    }
                }
                session.channels.clients.clear();
                session.players.dmChatToken = null;
                for (ClientChannels.DmChatClient chat : new ArrayList<>(session.channels.dmChatClients.values())) {
                    try {
                        session.channels.sendTo(chat.ctx(), "{\"type\":\"kicked\",\"reason\":\"Session ended\"}");
                        session.channels.closeAfterFlush(chat.ctx(), 1001, "Session ended");
                    } catch (RuntimeException e) {
                        // Already closed.
                        LOG.log(Level.FINE, "Could not close a DM chat connection", e);
                    }
                }
                session.channels.dmChatClients.clear();
                if (session.texts() != null) TextCatalog.releaseHosting(session.texts());
                sender = session.channels.sendExecutor;
                session.channels.sendExecutor = null;
                if (sender != null) sender.shutdown();
            }
            if (sender != null) {
                try {
                    // Lets the session-ended notice and close frames reach the browsers before the listener stops.
                    sender.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            synchronized (this) {
                session.channels.outboxes.clear();
                session.players.dmSheetGrants.clear();
                session.players.sessions.clear();
                session.players.loginClaims.clear();
                session.dice.sessionRolls.clear();
            }
            stopping.stop();
            synchronized (this) {
                app = null;
                session.channels.clients.clear();
                session.channels.dmChatClients.clear();
                session.players.dmChatToken = null;
                session.channels.outboxes.clear();
                session.players.dmSheetGrants.clear();
                session.players.sessions.clear();
                session.players.loginClaims.clear();
                session.dice.sessionRolls.clear();
                session.maps.channels.clear();
                session.maps.playerMapKeys.clear();
                session.maps.defaultMapKey = null;
                session.maps.dmMapKey = null;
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
        return session.players.dmCompendiumUrl();
    }

    private synchronized void handleDmCompendiumActors(Context ctx) {
        if (!session.players.requireDmCompendium(ctx)) return;
        ArrayNode actors = MAPPER.createArrayNode();
        for (Campaign.Actor actor : campaign().getActors()) {
            Campaign.Player owner = campaign().player(actor.getOwnerId());
            if (owner != null)
                actors.addObject().put("id", actor.getId()).put("name", actor.getName() + " (" + owner.getName() + ")");
        }
        json(ctx, 200, actors);
    }

    /** "Customize copy" support: reads a copyable catalog (the combined envelope and its revision). Copies are saved as new entries. */
    private synchronized void handleCatalogCopy(Context ctx) {
        if (!session.players.requireDmCompendium(ctx)) return;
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
     * The hosting DM's entry saves (any category). {@code read}: {@code GET .../entries/{id}} returns
     * {@code {id, file, revision, entry}}, the revision being the sha256 of the entry file. {@code overwrite}:
     * {@code PUT .../entries/{id}} with {@code {revision, entry}} replaces the entry in its file (same id; 409 when the file
     * changed since that revision; 400 with {@code diagnostics} when the validator rejects it) after backing the old file up.
     * {@code create}: {@code POST .../entries} with {@code {name, entry}} saves a separate entry under a required, unique name
     * with an id derived from it. Writes answer {@code {id, file, revision, backup?}}, drop the cached category and broadcast
     * {@code catalogChanged}, so every compendium reloads and open sheets request current rules (linked rows follow).
     */
    private synchronized void handleCatalogEntry(Context ctx, String action) {
        if (!session.players.requireDmCompendium(ctx)) return;
        ctx.header("Cache-Control", "no-store");
        String category = ctx.pathParam("category");
        Path directory = host.compendiumDirectory();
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
            } catch (JsonProcessingException e) {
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
            session.channels.broadcast(MAPPER.createObjectNode().put("type", "catalogChanged").toString());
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

    JsonNode compendiumDocument(String category) throws IOException {
        if (host.compendiumDirectory() == null || !COMPENDIUM_NAME.matcher(category).matches())
            throw new IllegalArgumentException("Unknown compendium category.");
        JsonNode document = session.sheets.catalogs().document(category);
        if (document == null) throw new IllegalArgumentException("Unknown compendium category.");
        return document;
    }

    private synchronized void handleDmCompendiumAction(Context ctx, boolean link) {
        if (!session.players.requireDmCompendium(ctx)) return;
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
                session.cards.publishSharedCard("dm", "DM", "", "Compendium - " + document.path("label").asText(),
                        "feature", item, 0, "", true);
                json(ctx, 200, MAPPER.createObjectNode().put("linked", true));
            } else {
                Campaign.Actor actor = campaign().actor(request.path("actorId").asText());
                if (actor == null || campaign().player(actor.getOwnerId()) == null)
                    throw new IllegalArgumentException("Choose a player-owned campaign character.");
                ObjectNode sheet = session.sheets.storedSheet(actor.getId());
                ObjectNode before = sheet.deepCopy();
                String target = CompendiumEntries.add(sheet, category, entry);
                session.sheets.refreshCatalogSheet(sheet, before);
                sheet.put("inventoryRevision", sheet.path("inventoryRevision").asLong() + 1);
                if ("domain-cards".equals(category))
                    sheet.put("compendiumRevision", sheet.path("compendiumRevision").asLong() + 1);
                if (sheet.toString().getBytes(StandardCharsets.UTF_8).length > SheetStore.MAX_SHEET_BYTES)
                    throw new IllegalArgumentException("The receiving character sheet is too large.");
                store.saveSheet(campaign().getId(), actor.getId(), sheet.toString());
                session.commits.inventoryChanged(actor, sheet);
                json(ctx, 200, MAPPER.createObjectNode().put("target", target));
            }
        } catch (JsonProcessingException e) {
            json(ctx, 400, errorBody("Invalid compendium request or data."));
        } catch (IllegalArgumentException e) {
            json(ctx, 400, errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the compendium or save the character sheet/chat link."));
        }
    }

    // ---- state publication ----

    public synchronized void setCampaign(Campaign campaign) {
        Campaign previous = session.campaign();
        boolean switched = previous != null && !previous.getId().equals(campaign.getId());
        if (switched) session.players.dmSheetGrants.clear();
        session.campaign(campaign);
        session.cards.sharedCards.clear();
        if (switched) for (ClientChannels.DmChatClient chat : session.channels.dmChatClients.values()) session.channels.sendTo(chat.ctx(), session.chat.dmChatHistoryJson());
        session.players.publishRoster();
        host.rosterChanged();
    }

    /** The shared context of this server's services (tests reach service state through it). */
    SessionContext session() {
        return session;
    }

    public Campaign campaign() {
        return session.campaign();
    }

    // ---- handouts ----

    /** The handout library of the hosted campaign; players see it filtered by their grants. */
    public CampaignHandouts handouts() {
        Campaign c = campaign();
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
        for (OnlineClient client : session.channels.clients.values()) {
            sendHandouts(library, client);
        }
        if (showId != null) {
            try {
                CampaignHandouts.FileEntry entry = library.find(showId);
                if (entry != null) {
                    session.channels.broadcast(MAPPER.createObjectNode().put("type", "handoutShow").put("id", entry.id)
                            .put("name", entry.name).toString());
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Could not show handout " + showId, e);
            }
        }
    }

    private void sendHandouts(CampaignHandouts library, OnlineClient client) {
        try {
            session.channels.sendTo(client.ctx, handoutsJson(library.listFor(client.playerId)));
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not list the handouts of player " + client.playerId, e);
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
        String player = session.players.requirePlayer(ctx);
        if (player == null) return;
        ctx.header("Cache-Control", "no-store");
        try {
            ctx.contentType("application/json").result(handoutsJson(handouts().listFor(player)));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the handouts."));
        }
    }

    private void handleHandoutImage(Context ctx) {
        String player = session.players.requirePlayer(ctx);
        if (player == null) return;
        String id = ctx.pathParam("id");
        if (!CampaignStore.safeId(id)) {
            json(ctx, 404, errorBody("Unknown handout."));
            return;
        }
        try {
            CampaignHandouts library = handouts();
            CampaignHandouts.FileEntry entry = library.find(id);
            Path file = library.open(id, player, false);
            ctx.header("Cache-Control", "private, no-cache");
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.contentType(CampaignHandouts.contentType(entry.ext));
            ctx.result(Files.newInputStream(file));
        } catch (CampaignHandouts.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the handout."));
        }
    }

    public boolean isPaused() {
        return session.maps.isPaused();
    }

    /** Publishes the music and effects state to every browser; late joiners receive the latest one on connect. */
    public void publishAudio(ObjectNode audio) {
        session.maps.publishAudio(audio);
    }

    public void setPaused(boolean paused) {
        session.maps.setPaused(paused);
    }

    /** Sequence of the DM's open map (or the default map when the DM's map has no players). */
    public long seq() {
        return session.maps.seq();
    }

    /** Map keys currently published to at least one assigned player or the default map. */
    public Set<String> publishedMapKeys() {
        return session.maps.publishedMapKeys();
    }

    /** True when players can currently see the given map, so DM measurements on it are shared. */
    public boolean isPublished(String mapKey) {
        return session.maps.isPublished(mapKey);
    }

    /** Key of the map the given player currently sees, or null before anything is published. */
    public String mapKeyOf(String playerId) {
        return session.maps.mapKeyOf(playerId);
    }

    /**
     * Publishes the latest host state of a single map that all players share. A different map key sends fresh
     * snapshots; otherwise the changes against the previous state are serialised once and broadcast as one delta.
     */
    public void publish(ObjectNode state, String mapKey) {
        session.maps.publish(state, mapKey);
    }

    /**
     * Publishes every map players are on. {@code assignments} maps player ids to map keys; unassigned players, and
     * players whose map is not in {@code states}, see {@code defaultKey}. Players whose map changes receive a fresh
     * snapshot; players that stay receive deltas of their own map only.
     */
    public void publishMaps(Map<String, ObjectNode> states, Map<String, String> assignments, String defaultKey, String dmKey) {
        session.maps.publishMaps(states, assignments, defaultKey, dmKey);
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
        return session.players.roster();
    }

    /** Measurements on the DM's open map; empty while no players are on it. */
    public List<OnlineMeasurement> measurements() {
        return session.maps.measurements();
    }

    /** DM edits bypass player ownership, but still target only the DM's open map. */
    public void dmMeasurement(OnlineMeasurement value, boolean delete) {
        session.maps.dmMeasurement(value, delete);
    }

    /** DM-created measurement (new or updated); returns false when the map has no players or the limit is reached. */
    public boolean dmMeasurementUpsert(OnlineMeasurement value) {
        return session.maps.dmMeasurementUpsert(value);
    }

    /** Ends all connections and login sessions of a player (kick, password reset). */
    public void kick(String playerId, String reason) {
        session.players.kick(playerId, reason);
    }

    /** Recent chat the DM may see: public messages and whispers to or from the DM, with secret rolls unmasked. */
    public List<JsonNode> dmHistory(int limit) {
        return session.chat.dmHistory(limit);
    }

    /** DM chat message, public or whispered to one player. */
    public void dmChat(String text, String toPlayerId) {
        session.chat.dmChat(text, toPlayerId);
    }

    /** Sends a public, clickable reaction-roll prompt without publishing a target Difficulty. */
    public void dmReactionPrompt(String trait) {
        session.chat.dmReactionPrompt(trait);
    }

    /** Links an adversary feature in the public chat as a plain-text card; returns an error message or {@code null}. */
    public String dmShareAdversaryFeature(String adversary, String name, String classification, String text) {
        return session.cards.dmShareAdversaryFeature(adversary, name, classification, text);
    }

    /** Host-only moderation; deliberately not exposed through any player HTTP or socket command. */
    public String dmDeleteMessage(long id, long timestamp) {
        return session.chat.dmDeleteMessage(id, timestamp);
    }

    /**
     * DM dice roll, public or whispered. A secret roll is shown to players with the dice but no numbers: the
     * message carries {@code secret:true}, zeroed dice and total, and an expression without modifiers. The real
     * values live in {@code secretReal}, which is persisted for the DM but never sent to a player.
     *
     * @return an error message, or {@code null} when the roll was made
     */
    public String dmRoll(String expression, String toPlayerId, boolean secret) {
        return session.dice.dmRoll(expression, toPlayerId, secret);
    }

    // ---- HTTP ----

    void json(Context ctx, int status, JsonNode body) {
        ctx.status(status).contentType("application/json").result(body.toString());
    }

    private ObjectNode errorBody(String message) {
        return MAPPER.createObjectNode().put("error", message);
    }

    private static final Pattern COMPENDIUM_NAME = Pattern.compile("[a-z0-9-]{1,64}");

    private synchronized void handleNotes(Context ctx, String operation) {
        String player = session.players.requirePlayer(ctx);
        if (player == null) return;
        ctx.header("Cache-Control", "no-store");
        Campaign c = campaign();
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
        } catch (JsonProcessingException e) {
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
        if (!session.players.isDmCompendium(ctx) && session.players.requirePlayer(ctx) == null) {
            return;
        }
        ArrayNode categories = MAPPER.createArrayNode();
        HostCatalog.Snapshot catalogs;
        try {
            catalogs = session.sheets.catalogs();
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read catalog revisions."));
            return;
        }
        for (String name : catalogs.categories()) {
            if (!COMPENDIUM_NAME.matcher(name).matches()) continue;
            try {
                ObjectNode category = catalogs.summary(name);
                if (category != null) categories.add(category);
            } catch (IOException e) {
                // A malformed homebrew file is skipped, never served from a stale revision.
                LOG.log(Level.WARNING, "Skipping compendium category " + name + ": " + e.getMessage(), e);
            }
        }
        ObjectNode body = MAPPER.createObjectNode();
        body.set("categories", categories);
        // The DM window polls the index; a content revision picks up direct JSON file edits.
        if (session.players.isDmCompendium(ctx)) {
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
     * The shared texts file ({@code texts.json} of the catalog folder, validated by {@link TextCatalog}) for players, the
     * DM's compendium and DM-opened sheets, with the catalogs' revision headers. The session's snapshot the host itself
     * uses (read when hosting started), so pages and host agree for the whole session.
     */
    private void handleTexts(Context ctx) {
        if (!session.players.isDmCompendium(ctx) && !session.players.isDmChat(ctx) && session.players.requirePlayer(ctx) == null) {
            return;
        }
        try {
            byte[] bytes = (session.texts() != null ? session.texts() : TextCatalog.current()).bytes();
            if (catalogNotModified(ctx, CampaignStore.sha256(bytes))) return;
            ctx.status(200).contentType("application/json").result(bytes);
        } catch (TextCatalog.InvalidTexts e) {
            LOG.warning(e.getMessage());
            json(ctx, 500, errorBody(e.getMessage()));
        }
    }

    private void handleCompendiumCategory(Context ctx) {
        if (!session.players.isDmCompendium(ctx) && session.players.requirePlayer(ctx) == null) {
            return;
        }
        String name = ctx.pathParam("category");
        if (host.compendiumDirectory() == null || !COMPENDIUM_NAME.matcher(name).matches()) {
            json(ctx, 404, errorBody("Unknown compendium category"));
            return;
        }
        try {
            HostCatalog.Snapshot catalogs = session.sheets.catalogs();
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

    /** Rename from the desktop actor tree under the same lock as sheet saves. */
    public void renameActor(String actorId, String name) throws IOException {
        session.sheetApi.renameActor(actorId, name);
    }

    public void sheetChanged(String actorId) {
        session.commits.sheetChanged(actorId);
    }

    void broadcastChatUpdate(ObjectNode message) {
        session.chat.broadcastChatUpdate(message);
    }

    void broadcastRollUpdate(ObjectNode roll) {
        session.dice.broadcastRollUpdate(roll);
    }

    /** DM button: ends the current scene, refreshing per-scene uses and removing scene-duration effects. */
    public String endScene() {
        return session.scenes.endScene();
    }

    /** DM button: starts a new play session, ends the scene and clears or refills session resource pools. */
    public String newSession() {
        return session.scenes.newSession();
    }

    /** Apply a separate instance to each selected, saved character in one transaction. */
    public void applyDmEffect(List<String> actorIds, JsonNode definition, boolean replace) throws IOException {
        session.scenes.applyDmEffect(actorIds, definition, replace);
    }

    public ArrayNode dmEffects(String actorId) throws IOException {
        return session.scenes.dmEffects(actorId);
    }

    /**
     * The remaining uses of the character's DM effect, or null when it has no use limit or is gone: the use state of a v2 DM
     * effect ({@link DmCustomEffects#usesRemaining}).
     */
    public Integer dmEffectUsesRemaining(String actorId, String effectId) throws IOException {
        return session.scenes.dmEffectUsesRemaining(actorId, effectId);
    }

    public void removeDmEffect(String actorId, String effectId) throws IOException {
        session.scenes.removeDmEffect(actorId, effectId);
    }

    /** Posts a DM transfer offer of coins that players can grab into their own characters. */
    public String dmOfferGold(int amount, String toPlayerId) {
        return session.cards.dmOfferGold(amount, toPlayerId);
    }

    /** Units of a shared transfer offer that can still be grabbed; 0 when the source is gone. */
    public int cardRemaining(JsonNode sharedCard) {
        return session.cards.cardRemaining(sharedCard);
    }

    private synchronized void handleArtworkSettings(Context ctx) {
        String playerId = session.players.requirePlayer(ctx);
        if (playerId == null) return;
        Campaign.Actor actor = campaign() == null ? null : campaign().actor(ctx.pathParam("id"));
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            json(ctx, 403, errorBody("Not your actor"));
            return;
        }
        Campaign.ActorArtwork art = actor.getTokenArtwork();
        boolean dm = ctx.header("Authorization") != null && ctx.header("Authorization").startsWith("Bearer ");
        Campaign.Player player = campaign().player(playerId);
        ObjectNode result = MAPPER.createObjectNode();
        result.put("color", art == null ? dm ? campaign().getDmColor() : player.getColor() : art.getColor());
        result.put("sizeTiles", art == null ? 1 : art.getSizeTiles());
        result.put("zoom", art == null ? 1 : art.getZoom());
        result.put("centerX", art == null ? .5 : art.getCenterX());
        result.put("centerY", art == null ? .5 : art.getCenterY());
        String source = art == null ? actor.getArtwork() : art.getSource();
        if (source != null) result.put("source", assets.artworkUrl(campaign().getId(), source));
        ctx.header("Cache-Control", "no-store");
        json(ctx, 200, result);
    }

    private synchronized void handleArtwork(Context ctx) {
        String playerId = session.players.requirePlayer(ctx);
        if (playerId == null) {
            return;
        }
        Campaign c = campaign();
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
        Matcher m = Pattern.compile("(\\d{1,6})_(\\d{1,6})(\\.\\w+)?")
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
        long size = Files.size(asset.file());
        long[] range = parseRange(ctx.header("Range"), size);
        if (range == null) {
            ctx.result(Files.newInputStream(asset.file()));
            return;
        }
        if (range[0] < 0) {
            ctx.status(416).header("Content-Range", "bytes */" + size);
            return;
        }
        long length = Math.min(range[1] - range[0] + 1, 8L * 1024 * 1024);
        range[1] = range[0] + length - 1;
        InputStream in = Files.newInputStream(asset.file());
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

    private synchronized void onConnect(WsConnectContext ctx) {
        if (ctx.queryParam("dm-chat") != null) {
            session.chat.onDmChatConnect(ctx);
            return;
        }
        String token = ctx.cookie(OnlineProtocol.COOKIE);
        PlayerSessions.DmSheetGrant grant = session.players.dmSheetGrant(ctx.session.getRemoteAddress() instanceof InetSocketAddress address
                ? address.getAddress().getHostAddress() : "", ctx.queryParam("dm-sheet"));
        String playerId = grant == null ? session.players.playerOf(token) : grant.ownerId();
        Campaign c = campaign();
        Campaign.Player player = c == null ? null : c.player(playerId);
        if (player == null) {
            ctx.closeSession(1008, "Login required");
            return;
        }
        PlayerSessions.LoginClaim claim = session.players.loginClaim(playerId);
        if (grant == null && claim != null && !claim.token().equals(token)) {
            ctx.closeSession(1008, "Player account already connected");
            return;
        }
        ctx.session.setIdleTimeout(Duration.ofMinutes(10));
        Set<String> connected = new LinkedHashSet<>();
        session.channels.clients.values().stream().filter(cl -> cl.dmActorId == null).forEach(cl -> connected.add(cl.playerId));
        if (grant == null && !connected.contains(playerId) && connected.size() >= config.maxPlayers()) {
            ctx.closeSession(1008, "Session is full");
            return;
        }
        OnlineClient client = new OnlineClient(ctx, playerId, player.getName());
        client.dmActorId = grant == null ? null : grant.actorId();
        client.dmToken = grant == null ? null : ctx.queryParam("dm-sheet");
        client.fullSheets = "1".equals(ctx.queryParam("sheet-sync"));
        if (grant == null) session.players.loginClaims.put(playerId, new PlayerSessions.LoginClaim(token, Long.MAX_VALUE));
        synchronized (this) {
            session.channels.clients.put(ctx.sessionId(), client);
            ObjectNode hello = MAPPER.createObjectNode();
            hello.put("type", "hello").put("protocol", OnlineProtocol.VERSION);
            hello.put("playerId", playerId).put("playerName", player.getName());
            hello.put("accountColor", client.dmActorId == null ? player.getColor() : c.getDmColor());
            hello.put("serverTime", System.currentTimeMillis());
            hello.put("sessionName", config.sessionName());
            hello.put("campaignName", c.getName());
            hello.put("paused", session.maps.paused);
            hello.put("sessionId", session.channels.sessionId);
            hello.put("campaignId", c.getId());
            hello.put("chatActionReports", client.dmActorId == null);
            session.channels.sendTo(ctx, hello.toString());
            session.channels.sendLatestTo(ctx, LinkedActorCopies.LINKED_ACTORS_KEY, session.linked.linkedActorsMessage(client.playerId));
            sendHandouts(handouts(), client);
            if (session.maps.audioJson != null) {
                session.channels.sendTo(ctx, session.maps.audioJson);
            }
            if (session.maps.channelOf(client) != null) {
                session.channels.sendTo(ctx, session.maps.snapshotJson(client));
            }
            session.channels.sendTo(ctx, session.maps.measurementsJson(session.maps.channelOf(client)));
        }
        host.rosterChanged();
        session.players.publishRoster();
    }

    private void onMessage(WsContext ctx, String text) throws IOException {
        ClientChannels.DmChatClient dmChat = session.channels.dmChatClients.get(ctx.sessionId());
        if (dmChat != null) {
            session.chat.onDmChatMessage(dmChat, text);
            return;
        }
        OnlineClient client = session.channels.clients.get(ctx.sessionId());
        if (client == null) {
            return;
        }
        if (text.length() > config.maxMessageBytes()) {
            session.channels.sendTo(ctx, session.channels.error("Message too large"));
            return;
        }
        JsonNode msg = MAPPER.readTree(text);
        if (client.dmActorId == null && List.of("roll", "chat").contains(msg.path("type").asText())
                && msg.hasNonNull("actorId")) {
            Campaign.Actor actor = campaign() == null ? null : campaign().actor(msg.path("actorId").asText());
            if (actor != null && actor.isDisabled()) {
                session.channels.sendTo(ctx, session.channels.error("This actor is disabled."));
                return;
            }
        }
        if (client.dmActorId != null) {
            if (!session.players.dmSheetGrants.containsKey(client.dmToken)
                    || campaign().actor(client.dmActorId) == null
                    || !client.playerId.equals(campaign().actor(client.dmActorId).getOwnerId())) {
                ctx.closeSession(1008, "The DM sheet session has expired.");
                return;
            }
            String type = msg.path("type").asText();
            boolean infrastructure = List.of("clockSync", "pong", "resync").contains(type);
            boolean sheetAction = List.of("roll", "chat").contains(type) && client.dmActorId.equals(msg.path("actorId").asText());
            if (!infrastructure && !sheetAction) {
                session.channels.sendTo(ctx, session.channels.error("This DM sheet can only control its own character."));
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
                session.channels.sendTo(ctx, out.toString());
            }
            case "pong" -> session.players.onPong(client, msg.path("id").asLong(0));
            case "command" -> session.maps.onCommand(client, msg);
            case "measurement" -> session.maps.onMeasurement(client, msg);
            case "chat" -> session.chat.onChat(client, msg);
            case "chatActions" -> session.chat.onChatActions(client, msg);
            case "chatIdentity" -> session.channels.sendTo(ctx, session.channels.error("Chat names are chosen automatically from your first enabled actor."));
            case "roll" -> session.dice.onRoll(client, msg);
            case "fogExplored" -> session.maps.onFogExplored(client, msg);
            case "resync" -> session.maps.onResync(client, msg.path("lastSeq").asLong(0));
            default -> session.channels.sendTo(ctx, session.channels.error("Unknown message"));
        }
    }

    // ---- DM chat page (docs/dm-chat/protocol.md) ----

    /**
     * An emote in the DM's own name ({@code /em} on the DM chat page), public or whispered, styled like a player's
     * emote ({@code emote:true}; the text starts with "Gamemaster", the name the chat shows for the DM).
     *
     * @return an error message, or {@code null} when the emote was posted
     */
    public String dmEmote(String action, String toPlayerId) {
        return session.chat.dmEmote(action, toPlayerId);
    }

    // ---- helpers ----

}
