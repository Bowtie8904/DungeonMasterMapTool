package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.protocol.ServerMessage;
import dmmt.online.text.TextCatalog;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.servlet.FilterHolder;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import dmmt.log.Log;
import dmmt.log.Timings;

/**
 * The Online Play host: HTTP login, asset and sheet endpoints plus the WebSocket game channel.
 * It never touches JavaFX; the application feeds it states with {@link #publish} and answers moves through
 * {@link Host}.
 *
 * <p>The server assembles the services of a {@link ServerContext}, starts and stops the listener, and is the public face
 * the desktop uses; each service registers its own routes. <b>Locking:</b> the server instance is the shared lock of every
 * service ({@link ServerContext#lock}), so desktop calls that synchronize on the server exclude the request handlers.
 * {@link #lifecycle} serializes {@link #start()} and {@link #stop()} and is taken before the server's monitor.
 */
public final class OnlineSessionServer {
    private static final Log LOG = Log.of(OnlineSessionServer.class);
    private static final String SESSION_ENDED = SessionService.messageJson(new ServerMessage.Kicked("Session ended"));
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

        default CompletableFuture<MoveResult> toggleLight(String playerId, String id, String mapId, String levelId) {
            return CompletableFuture.completedFuture(MoveResult.rejected("Light controls are unavailable on this host"));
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

        /**
         * The DM chat page's Apply damage targets: the adversaries on the DM's open map, nearest to the token of
         * {@code actorId} first ({@link AdversaryDamage#targets}).
         */
        default CompletableFuture<JsonNode> dmDamageTargets(String actorId) {
            return CompletableFuture.failedFuture(new IllegalStateException("Applying damage is unavailable on this host."));
        }

        /**
         * Marks HP and Stress on adversaries of the DM's open map (Apply damage, {@link AdversaryDamage#mark}); an adversary
         * whose last HP is marked is defeated.
         */
        default CompletableFuture<List<AdversaryDamage.HpResult>> dmMarkAdversaryHp(List<AdversaryDamage.HpChange> changes) {
            return CompletableFuture.failedFuture(new IllegalStateException("Applying damage is unavailable on this host."));
        }

        /** Puts an adversary's marked HP, Stress and defeat back (Undo of Apply damage). */
        default CompletableFuture<Void> dmRestoreAdversaryHp(String tokenId, int markedHp, int markedStress, boolean dead) {
            return CompletableFuture.failedFuture(new IllegalStateException("Applying damage is unavailable on this host."));
        }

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

        /** The open Tag Team Rolls changed ({@code teams}: a copy in their wire shape); may run on a server thread. */
        default void tagTeamsChanged(JsonNode teams) { }

        /** The open Group Action Rolls changed ({@code groups}: a copy with their hidden Difficulty); may run on a server thread. */
        default void groupActionsChanged(JsonNode groups) { }

        /** The open Reaction Roll changed ({@code reactions}: a copy with its hidden Difficulty); may run on a server thread. */
        default void reactionRollsChanged(JsonNode reactions) { }

        /**
         * The physical dice for the DM view and the player screen, in order on a host thread (never the application thread):
         * every {@code diceThrow} (a die {@code hidden} when any player does not see its number), the {@code diceFrames} the
         * streaming page sends while {@link #setDmDiceWanted} is on, and {@code diceTable} {@code enabled:false} when the
         * table is turned off.
         */
        default void diceTray(JsonNode message) { }

        /**
         * True while the DM app simulates the dice itself from {@link #diceTray} and reports the faces of the throws it
         * settles ({@link #dmDiceResult}), so DM rolls are thrown even when no player browser simulates them. Any thread.
         */
        default boolean dmDiceReady() { return false; }
    }

    private final ServerContext session;
    private final Config config;
    private final Host host;
    // Written under this and the lifecycle lock (start, stop); isRunning() and port() read it without a lock.
    private Javalin app;
    /** Serializes {@link #start()} and {@link #stop()}; taken before the server's own monitor. */
    private final Object lifecycle = new Object();
    // Written under this and the lifecycle lock (start, stop).
    private ScheduledExecutorService pinger;
    /** The catalog read and party pass started with hosting (see {@link #awaitStartupWork()}). */
    private volatile java.util.concurrent.Future<?> startupWork;

    /** Waits for the work hosting started in the background, so a test sees a settled session (or one that failed to start). */
    void awaitStartupWork() throws Exception {
        java.util.concurrent.Future<?> work = startupWork;
        if (work != null) work.get(30, TimeUnit.SECONDS);
    }

    SheetStore.SheetDiagnostics sheetDiagnostics() {
        return session.sheets.sheetDiagnostics();
    }

    HostCatalog.Diagnostics catalogDiagnostics() {
        return session.catalog.catalogDiagnostics();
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

    /** The DM's dice presets page ({@code /?dm-presets=1#<DM chat token>}) for the presets flyout; local-only like the chat. */
    public String dmPresetsUrl() {
        return session.players.dmPresetsUrl();
    }

    /** The DM's Apply damage page ({@code /?dm-damage=1&roll=<request>#<DM chat token>}); local-only like the chat. */
    public String dmApplyDamageUrl(String roll) {
        return session.players.dmApplyDamageUrl(roll);
    }

    /** The DM's party inventory page ({@code /?dm-party=1#<DM chat token>}); local-only, never in invite links or snapshots. */
    public String dmPartyInventoryUrl() {
        return session.players.dmPartyInventoryUrl();
    }

    /** Whether a connection from {@code address} presenting {@code token} is the hosting DM's chat page. */
    boolean dmChatAuthorized(String address, String token) {
        return session.players.dmChatAuthorized(address, token);
    }

    public OnlineSessionServer(Config config, Campaign campaign, CampaignStore store, AssetRegistry assets, Host host) {
        this.session = new ServerContext(this, config, campaign, store, assets, host);
        store.sheetChanges(new SheetChangeLog(session::campaign));
        this.config = config;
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
                            if (!session.players.maySocketConnect((HttpServletRequest) req)) {
                                ((HttpServletResponse) res).sendError(401, "Login required");
                                return;
                            }
                            chain.doFilter(req, res);
                        }
                    }), "/ws", EnumSet.of(DispatcherType.REQUEST)));
        });
        javalin.before(ctx -> {
            ctx.attribute(REQUEST_START, System.nanoTime());
            if (ctx.path().startsWith("/api/")) ActingPerson.set(session.players.requesterName(ctx));
        });
        javalin.after(ctx -> {
            try {
                logRequest(ctx);
            } finally {
                ActingPerson.clear();
            }
        });
        for (SessionService service : session.services()) service.registerRoutes(javalin);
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
        // The first catalog read of a session (every catalog file, assembled and validated) and the first party pass take
        // seconds while cold; done now, the first sheet opened does not wait for them.
        startupWork = pinger.submit(() -> {
            try {
                session.sheets.readCatalogs();
            } catch (IOException | RuntimeException e) {
                // The first request that needs the catalogs reads them and reports the problem.
                LOG.debug("Could not read the catalogs when hosting started", e);
            }
            session.sheetApi.settlePartyAtStart();
        });
        pinger.scheduleWithFixedDelay(session.players::pingClients, 1, PlayerSessions.PING_INTERVAL_SECONDS,
                TimeUnit.SECONDS);
        // Physical throws without a usable dice result are rolled by the host after their timeout.
        pinger.scheduleWithFixedDelay(session.diceThrows::expire, 1, 1, TimeUnit.SECONDS);
        // Hand edits of the dice presets file reach everyone while hosting (DicePresetService.checkFile).
        pinger.scheduleWithFixedDelay(session.presets::checkFile, 2, 2, TimeUnit.SECONDS);
        session.diceThrows.trayRelay = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "online-dice-tray");
            thread.setDaemon(true);
            return thread;
        });
        Campaign campaign = session.campaign();
        LOG.info("Online session '{}' hosting on port {} (campaign {}, max {} players, session {})", config.sessionName(),
                javalin.port(), campaign == null ? "none" : "'" + campaign.getName() + "'", config.maxPlayers(),
                session.channels.sessionId);
    }

    private static final String REQUEST_START = "dmmt.requestStart";

    /**
     * The request log of the API: game actions at INFO, other changes (sheet saves, notes, preferences; anything but GET)
     * at DEBUG, refused requests at INFO and server failures at WARN. Static files and successful reads are not logged. The path never carries a secret (tokens travel in cookies,
     * headers or the query string, none of which is logged).
     */
    private void logRequest(Context ctx) {
        String path = ctx.path();
        // The client log writes its own lines and drops a flood with 429s that must not reach the log either.
        if (!path.startsWith("/api/") || path.equals("/api/client-log")) return;
        Long begun = ctx.attribute(REQUEST_START);
        if (begun != null) Timings.record("http " + ctx.method() + " " + routeOf(ctx), begun);
        int status = ctx.statusCode();
        boolean read = "GET".equals(ctx.method().name());
        if (read && status < 400) return;
        Long started = ctx.attribute(REQUEST_START);
        long millis = started == null ? -1 : (System.nanoTime() - started) / 1_000_000;
        String name = session.players.requesterName(ctx);
        String who = name == null ? ctx.ip() : name;
        if (status >= 500) LOG.warn("{} {} by {} -> {} ({} ms)", ctx.method(), Log.clean(path), who, status, millis);
        else if (status >= 400) LOG.info("{} {} by {} -> {} ({} ms)", ctx.method(), Log.clean(path), who, status, millis);
        else if (isGameAction(path)) LOG.info("{} {} by {} -> {} ({} ms)", ctx.method(), Log.clean(path), who, status, millis);
        else LOG.debug("{} {} by {} -> {} ({} ms)", ctx.method(), Log.clean(path), who, status, millis);
    }

    /** The route a request matched ({@code /api/sheet/{id}}), so timings group by endpoint; else its path. */
    private static String routeOf(Context ctx) {
        try {
            return ctx.endpointHandlerPath();
        } catch (RuntimeException e) {
            return Log.clean(ctx.path(), 40);
        }
    }

    /** API changes that are moments of play (logged at INFO); automation batches and logins log their own lines. */
    static boolean isGameAction(String path) {
        return path.startsWith("/api/tag-team") || path.startsWith("/api/group-action") || path.startsWith("/api/death-")
                || path.equals("/api/feature") || path.equals("/api/damage-taken") || path.equals("/api/roll-reward")
                || path.startsWith("/api/chat-cards") || path.startsWith("/api/dm/") || path.endsWith("/demiplane")
                || path.endsWith("/artwork");
    }

    /** Sends an application-level ping; the browser answers with {@code pong} so the DM sees each player's latency. */
    void pingClients() {
        session.players.pingClients();
    }

    /**
     * Stops the listener. The server's monitor is released while the send and ping threads finish and while Jetty stops:
     * Jetty's worker threads run {@link PlayerSessions#onDisconnect} (under the shared lock) as the sockets close, and the
     * thread pool's stop joins those workers, so holding the monitor across {@code app.stop()} would make every stop with open
     * sockets wait out the pool's stop timeout. Store writes happen inside the request handlers, which Jetty's stop joins.
     * {@link #lifecycle} keeps {@link #start()} and {@code stop()} from interleaving.
     */
    public void stop() {
        synchronized (lifecycle) {
            Javalin stopping;
            ExecutorService sender;
            ScheduledExecutorService pings;
            synchronized (this) {
                if (app == null) {
                    return;
                }
                stopping = app;
                LOG.info("Online session stopping ({} player connections, {} DM chat connections)",
                        session.channels.clients.size(), session.channels.dmChatClients.size());
                pings = pinger;
                pinger = null;
                if (pings != null) pings.shutdownNow();
                ExecutorService relay = session.diceThrows.trayRelay;
                session.diceThrows.trayRelay = null;
                if (relay != null) relay.shutdown();
                session.channels.broadcast(SESSION_ENDED);
                for (OnlineClient client : new ArrayList<>(session.channels.clients.values())) {
                    try {
                        session.channels.closeAfterFlush(client.ctx, 1001, "Session ended");
                    } catch (RuntimeException e) {
                        // Already closed.
                        LOG.debug("Could not close a player connection", e);
                    }
                }
                session.channels.clients.clear();
                session.players.dmChatToken = null;
                for (ClientChannels.DmChatClient chat : new ArrayList<>(session.channels.dmChatClients.values())) {
                    try {
                        session.channels.sendTo(chat.ctx(), SESSION_ENDED);
                        session.channels.closeAfterFlush(chat.ctx(), 1001, "Session ended");
                    } catch (RuntimeException e) {
                        // Already closed.
                        LOG.debug("Could not close a DM chat connection", e);
                    }
                }
                session.channels.dmChatClients.clear();
                if (session.texts() != null) TextCatalog.releaseHosting(session.texts());
                sender = session.channels.sendExecutor;
                session.channels.sendExecutor = null;
                if (sender != null) sender.shutdown();
            }
            try {
                // Lets the session-ended notice and close frames reach the browsers before the listener stops, and a ping
                // that was already running (it waits for the monitor) finish before stop() returns.
                if (sender != null) sender.awaitTermination(1, TimeUnit.SECONDS);
                if (pings != null) pings.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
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
                session.maps.refreshView();
                host.measurementsChanged();
            }
            LOG.info("Online session stopped");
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

    public synchronized void setCampaign(Campaign campaign) {
        Campaign previous = session.campaign();
        boolean switched = previous != null && !previous.getId().equals(campaign.getId());
        if (switched) {
            session.players.dmSheetGrants.clear();
            LOG.info("Online session switched to campaign '{}' ({})", campaign.getName(), campaign.getId());
        }
        session.campaign(campaign);
        session.cards.sharedCards.clear();
        if (switched)
            for (ClientChannels.DmChatClient chat : session.channels.dmChatClients.values())
                session.channels.sendTo(chat.ctx(), session.chat.dmChatHistoryJson());
        session.players.publishRoster();
        host.rosterChanged();
    }

    /** The shared context of this server's services; tests reach service state through it. */
    ServerContext session() {
        return session;
    }

    public Campaign campaign() {
        return session.campaign();
    }

    /** The handout library of the hosted campaign; players see it filtered by their grants. */
    public CampaignHandouts handouts() {
        return session.files.handouts();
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

    /** The DM's table switch for physical (3D tray) dice: saved with the campaign and sent to every player. */
    public void setPhysicalDice(boolean enabled) throws IOException {
        session.diceThrows.setEnabled(enabled);
    }

    /**
     * Whether the DM app shows the physical dice (DM view, player screen): while it does and the table has physical dice, one
     * ready page streams its tray ({@code diceFrames}) to {@link Host#diceTray}.
     */
    public void setDmDiceWanted(boolean wanted) {
        session.diceThrows.setDmDiceWanted(wanted);
    }

    /**
     * The faces the DM app's own tray read when a throw stopped ({@link Host#dmDiceReady}), like a browser's
     * {@code diceResult}: it settles a DM roll; a player's throw keeps waiting for the player's own report. Any thread.
     */
    public void dmDiceResult(String throwId, List<Integer> values) {
        session.diceThrows.onDmResult(throwId, values);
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
        return session.maps.publishedMapKeyOf(playerId);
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

    /** Sends a public, clickable reaction-roll prompt without a Difficulty and records the rolls made for it. */
    public void dmReactionPrompt(String trait) {
        session.chat.dmReactionPrompt(trait);
    }

    /**
     * Sends a reaction-roll prompt and records the rolls made for it ({@code difficulty} the hidden Difficulty or null; a running
     * reaction roll ends); returns an error message or {@code null}.
     */
    public String dmReactionStart(String trait, Integer difficulty) {
        return dmAction("Reaction Roll started (trait " + trait + ", difficulty " + difficulty + ")", session.reactionRolls.start(trait, difficulty));
    }

    /** Ends a Reaction Roll: its prompt records no more rolls; returns an error message or {@code null}. */
    public String dmReactionEnd(String id) {
        return dmAction("Reaction Roll " + id + " ended", session.reactionRolls.end(id));
    }

    /** Sets a reaction roll's result ({@code success} null: judged by the Difficulty again); returns an error message or {@code null}. */
    public String dmReactionMark(String id, String actorId, Boolean success) {
        return dmAction("Reaction Roll " + id + ": " + session.players.actorName(actorId) + " marked " + markText(success), session.reactionRolls.mark(id, actorId, success));
    }

    /**
     * Starts a Group Action Roll and posts its prompt ({@code trait} the suggested support trait or null, {@code difficulty} the
     * hidden Difficulty or null); returns an error message or {@code null}.
     */
    public String dmGroupActionStart(String trait, Integer difficulty) {
        return dmAction("Group Action started (trait " + trait + ", difficulty " + difficulty + ")", session.groupActions.start(trait, difficulty));
    }

    /** Ends a Group Action Roll without a lead roll; returns an error message or {@code null}. */
    public String dmGroupActionEnd(String groupId) {
        return dmAction("Group Action " + groupId + " ended", session.groupActions.end(groupId));
    }

    /** Sets a supporter's result ({@code success} null: judged by the Difficulty again); returns an error message or {@code null}. */
    public String dmGroupActionMark(String groupId, String actorId, Boolean success) {
        return dmAction("Group Action " + groupId + ": " + session.players.actorName(actorId) + " marked " + markText(success), session.groupActions.mark(groupId, actorId, success));
    }

    /** Links an adversary feature in the public chat as a plain-text card; returns an error message or {@code null}. */
    public String dmShareAdversaryFeature(String adversary, String name, String classification, String text) {
        return dmAction("Shared adversary feature " + adversary + " / " + name, session.cards.dmShareAdversaryFeature(adversary, name, classification, text));
    }

    /** Host-only moderation; deliberately not exposed through any player HTTP or socket command. */
    public String dmDeleteMessage(long id, long timestamp) {
        return dmAction("Deleted chat message " + id, session.chat.dmDeleteMessage(id, timestamp));
    }

    /** Host-only moderation: clears the whole chat history for everyone. */
    public String dmClearHistory() {
        return dmAction("Cleared the chat history", session.chat.dmClearHistory());
    }

    /**
     * DM dice roll, public or whispered. A secret roll is shown to players with the dice but no numbers: the
     * message carries {@code secret:true}, zeroed dice and total, and an expression without modifiers. The real
     * values live in {@code secretReal}, which is persisted for the DM but never sent to a player.
     *
     * @return an error message, or {@code null} when the roll was made
     */
    public String dmRoll(String expression, String toPlayerId, boolean secret) {
        return dmRoll(expression, toPlayerId, secret, null);
    }

    /**
     * A DM roll; {@code damage} (may be null) makes it an adversary damage card with a "Take damage" button for players. A
     * secret one stays a masked card; only the button's {@code takeDamage} values (total and type) are added to it.
     */
    public String dmRoll(String expression, String toPlayerId, boolean secret, AdversaryDamageRoll damage) {
        String error = session.dice.dmRoll(expression, toPlayerId, secret, damage);
        if (error == null) LOG.debug("DM rolled {}{}{}", expression, secret ? " (secret)" : "",
                toPlayerId == null ? "" : " to " + session.players.playerName(toPlayerId));
        else LOG.info("DM roll {} refused: {}", expression, error);
        return error;
    }

    /**
     * The DM rolls a dice preset with its default arguments (the presets flyout's Roll button), public or secret.
     *
     * @return an error message, or {@code null} when the roll was made
     */
    public String dmRollPreset(String command, boolean secret) {
        DicePresets.Resolved preset;
        try {
            preset = session.presets.resolveRoll(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("preset", command));
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        return session.dice.dmRoll(preset.expression(), null, secret, null, preset);
    }

    /** Rename from the desktop actor tree under the same lock as sheet saves. */
    public void renameActor(String actorId, String name) throws IOException {
        session.sheetApi.renameActor(actorId, name);
        LOG.info("DM renamed {} to '{}'", session.players.actorName(actorId), name);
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
        return dmAction("Scene ended", session.scenes.endScene());
    }

    /** DM button: starts a new play session, ends the scene and clears or refills session resource pools. */
    public String newSession() {
        return dmAction("New play session started", session.scenes.newSession());
    }

    /**
     * DM button: rolls the GM's Fear for a rest (short: 1d4, long: 1d4 plus the connected players without an active testing
     * character), adds it and announces it in chat.
     */
    /** The GM steps a countdown by one (its potion project is handed out when it reaches 0). */
    public void stepCountdown(String id, int delta) throws IOException {
        session.countdowns.step(id, delta);
    }

    /** The GM deletes a countdown (its potion project ends). */
    public void deleteCountdown(String id) throws IOException {
        session.countdowns.delete(id);
    }

    public String restFear(boolean longRest) {
        return dmAction(longRest ? "Long rest Fear rolled" : "Short rest Fear rolled", session.scenes.restFear(longRest));
    }

    /** Apply a separate instance to each selected, saved character in one transaction. */
    public void applyDmEffect(List<String> actorIds, JsonNode definition, boolean replace) throws IOException {
        session.scenes.applyDmEffect(actorIds, definition, replace);
        LOG.info("DM effect '{}' applied to {}{}", definition.path("name").asText("?"),
                actorIds.stream().map(session.players::actorName).toList(), replace ? " (replacing)" : "");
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
        LOG.info("DM effect {} removed from {}", effectId, session.players.actorName(actorId));
    }

    /**
     * Replaces the DM effects of each character with the given instances in one transaction (other effects stay): the
     * Effects window removes an effect from several characters, and undoes an apply or removal, with it.
     */
    public void setDmEffects(Map<String, ArrayNode> effectsByActor) throws IOException {
        session.scenes.setDmEffects(effectsByActor);
        LOG.info("DM effects set for {}", effectsByActor.keySet().stream().map(session.players::actorName).toList());
    }

    /** Posts a DM transfer offer of coins that players can grab into their own characters. */
    public String dmOfferGold(int amount, String toPlayerId) {
        return dmAction("Offered " + amount + " gold" + (toPlayerId == null ? " to everyone" : " to " + session.players.playerName(toPlayerId)), session.cards.dmOfferGold(amount, toPlayerId));
    }

    /** Units of a shared transfer offer that can still be grabbed; 0 when the source is gone. */
    public int cardRemaining(JsonNode sharedCard) {
        return session.cards.cardRemaining(sharedCard);
    }

    /**
     * An emote in the DM's own name ({@code /em} on the DM chat page), public or whispered, styled like a player's
     * emote ({@code emote:true}; the text starts with "Gamemaster", the name the chat shows for the DM).
     *
     * @return an error message, or {@code null} when the emote was posted
     */
    /** Logs a DM action that answers with an error message or {@code null}, and passes that answer on. */
    private static String dmAction(String action, String error) {
        if (error == null) LOG.info("DM: {}", action);
        else LOG.info("DM: {} refused: {}", action, error);
        return error;
    }

    private static String markText(Boolean success) {
        return success == null ? "by Difficulty" : success ? "success" : "failure";
    }

    public String dmEmote(String action, String toPlayerId) {
        return session.chat.dmEmote(action, toPlayerId);
    }
}
