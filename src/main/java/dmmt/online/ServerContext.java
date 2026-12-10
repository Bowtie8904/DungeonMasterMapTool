package dmmt.online;

import dmmt.online.text.TextCatalog;

import java.util.List;

/**
 * What every part of one {@link OnlineSessionServer} shares: the configuration, the campaign store, the hosted campaign and
 * texts, and the services that make up the server. The server constructs one context, and the context constructs the
 * services; a service only keeps the context during construction and reaches the other services through it afterwards.
 *
 * <p><b>Locking.</b> {@link #lock} is the server instance itself. Every service guards its mutable state with it, so an
 * operation that spans several services runs under the one monitor, and code that
 * synchronizes on the server ({@link OnlineSessionController}) excludes the services. Each service's javadoc names
 * the state it guards with this lock and any state that is thread-safe on its own.
 */
final class ServerContext {
    /** The shared monitor (the server instance); see the class comment. */
    final Object lock;
    final OnlineSessionServer server;
    final OnlineSessionServer.Config config;
    final CampaignStore store;
    final CampaignNotes notes;
    final AssetRegistry assets;
    final OnlineSessionServer.Host host;
    // Thread-safe (its own monitor).
    final HostCatalog hostCatalog = new HostCatalog();
    // Volatile: replaced under the lock (setCampaign), read anywhere.
    private volatile Campaign campaign;
    /**
     * The hosting session's texts, read once when hosting starts (TextCatalog.current while it hosts, GET /api/texts).
     * Volatile: set when hosting starts.
     */
    private volatile TextCatalog texts;

    final ClientChannels channels;
    final PlayerSessions players;
    final MapPublisher maps;
    final ChatService chat;
    final DiceService dice;
    final DiceThrowService diceThrows;
    final SheetStore sheets;
    final SheetCommits commits;
    final LinkedActorCopies linked;
    final SheetService sheetApi;
    final DeathMoveService deaths;
    final CardSharingService cards;
    final PartyInventoryService party;
    final DicePresetService presets;
    final ItemLinkService itemLinks;
    final PotionService potions;
    final CountdownService countdowns;
    final FeatureSteps steps;
    final RestService rest;
    final FeatureClaims claims;
    final SceneService scenes;
    final FeatureService features;
    final TagTeamService tagTeams;
    final GroupActionService groupActions;
    final ReactionRollService reactionRolls;
    final AutomationBatchEndpoint batches;
    final CatalogEndpoints catalog;
    final HandoutAssetEndpoints files;
    final GameSocket socket;

    ServerContext(OnlineSessionServer server, OnlineSessionServer.Config config, Campaign campaign, CampaignStore store,
                   AssetRegistry assets, OnlineSessionServer.Host host) {
        this.lock = server;
        this.server = server;
        this.config = config;
        this.campaign = campaign;
        this.store = store;
        this.notes = new CampaignNotes(store.root());
        this.assets = assets;
        this.host = host;
        this.channels = new ClientChannels(this);
        this.players = new PlayerSessions(this);
        this.maps = new MapPublisher(this);
        this.chat = new ChatService(this);
        this.dice = new DiceService(this);
        this.diceThrows = new DiceThrowService(this);
        this.sheets = new SheetStore(this);
        this.commits = new SheetCommits(this);
        this.linked = new LinkedActorCopies(this);
        this.sheetApi = new SheetService(this);
        this.deaths = new DeathMoveService(this);
        this.cards = new CardSharingService(this);
        this.party = new PartyInventoryService(this);
        this.presets = new DicePresetService(this);
        this.itemLinks = new ItemLinkService(this);
        this.potions = new PotionService(this);
        this.countdowns = new CountdownService(this);
        this.steps = new FeatureSteps(this);
        this.rest = new RestService(this);
        this.claims = new FeatureClaims(this);
        this.scenes = new SceneService(this);
        this.features = new FeatureService(this);
        this.tagTeams = new TagTeamService(this);
        this.groupActions = new GroupActionService(this);
        this.reactionRolls = new ReactionRollService(this);
        this.batches = new AutomationBatchEndpoint(this);
        this.catalog = new CatalogEndpoints(this);
        this.files = new HandoutAssetEndpoints(this);
        this.socket = new GameSocket(this);
    }

    /** Every service, in construction order (each registers its own routes). */
    List<SessionService> services() {
        return List.of(channels, players, maps, chat, dice, diceThrows, sheets, commits, linked, sheetApi, deaths, cards, party, presets, itemLinks, potions, countdowns, steps, rest, claims,
                scenes, features, tagTeams, groupActions, reactionRolls, batches, catalog, files, socket);
    }

    Campaign campaign() {
        return campaign;
    }

    void campaign(Campaign campaign) {
        this.campaign = campaign;
    }

    TextCatalog texts() {
        return texts;
    }

    void texts(TextCatalog texts) {
        this.texts = texts;
    }
}
