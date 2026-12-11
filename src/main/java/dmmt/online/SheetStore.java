package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.Js;
import dmmt.online.automation.SavedAutomationState;
import dmmt.online.automation.SourceAutomation;
import dmmt.online.text.TextCatalog;
import io.javalin.http.Context;
import io.javalin.http.Handler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * Reading character sheets: the stored sheet hydrated with the current catalog rules (once per request, cached in the
 * request's sheet operation), owned-actor lookups, and the catalog automation of a sheet's sources.
 *
 * <p>Locking: the sheet operation is per request thread (a {@link ThreadLocal}); {@link #lastSheetDiagnostics} is volatile and
 * {@link #reportedRemovals} a concurrent set. Reads take no lock; callers that change sheets hold the shared lock.
 */
final class SheetStore extends SessionService {
    // Per request thread: the HTTP or WebSocket handler that set it.
    final ThreadLocal<SheetOperation> sheetOperation = new ThreadLocal<>();

    // Volatile: written at the end of each sheet operation, read by tests and diagnostics.
    private volatile SheetDiagnostics lastSheetDiagnostics = new SheetDiagnostics(0, 0, 0, 0);

    /**
     * Removals already told about, by actor and feature (a sheet is hydrated many times before its next save drops the row).
     * Concurrent set.
     */
    private final Set<String> reportedRemovals = ConcurrentHashMap.newKeySet();
    static final int MAX_SHEET_BYTES = 1024 * 1024;

    SheetStore(ServerContext session) {
        super(session);
    }

    /** {@code keptSheetHits}: hydrations a sheet kept from an earlier operation saved ({@link #keptSheets}). */
    record SheetDiagnostics(int hydrations, int hydrationCacheHits, int normalizations, int keptSheetHits) { }

    SheetDiagnostics sheetDiagnostics() {
        return lastSheetDiagnostics;
    }

    static final class SheetOperation {
        HostCatalog.Snapshot catalogs;
        final Map<String, HydratedSheet> sheets = new HashMap<>();
        int hydrations;
        int hydrationCacheHits;
        int normalizations;
        int keptSheetHits;
    }

    private record HydratedSheet(String stored, ObjectNode sheet) { }

    /** A hydrated sheet kept across requests, with the catalog snapshot it was hydrated from. */
    private record KeptSheet(String stored, HostCatalog.Snapshot catalogs, ObjectNode sheet) { }

    /**
     * Hydrated sheets by actor, kept across sheet operations: a sheet whose stored text and catalog files did not change since
     * is not hydrated again. Every sheet read and save hydrates the whole party (death and party effect checks), under the
     * shared lock. Entries are never handed out, only deep copies; a concurrent map, since a sheet operation may run outside
     * the lock.
     */
    private final Map<String, KeptSheet> keptSheets = new ConcurrentHashMap<>();

    void withSheetOperation(Context ctx, Handler handler) throws Exception {
        sheetOperation.set(new SheetOperation());
        try {
            handler.handle(ctx);
        } finally {
            SheetOperation operation = sheetOperation.get();
            if (operation != null) lastSheetDiagnostics = new SheetDiagnostics(operation.hydrations,
                    operation.hydrationCacheHits, operation.normalizations, operation.keptSheetHits);
            sheetOperation.remove();
        }
    }

    interface SheetWork {
        void run() throws IOException;
    }

    /** Runs {@code work} as one sheet operation outside a request (its diagnostics are not recorded). */
    void withSheetOperation(SheetWork work) throws IOException {
        sheetOperation.set(new SheetOperation());
        try {
            work.run();
        } finally {
            sheetOperation.remove();
        }
    }

    /** Reads the catalogs into the host's cache (its own lock, not the session's): what the first read after a start pays. */
    void readCatalogs() throws IOException {
        hostCatalog.snapshot(host.compendiumDirectory());
    }

    HostCatalog.Snapshot catalogs() throws IOException {
        SheetOperation operation = sheetOperation.get();
        if (operation == null) return hostCatalog.snapshot(host.compendiumDirectory());
        if (operation.catalogs == null) operation.catalogs = hostCatalog.snapshot(host.compendiumDirectory());
        return operation.catalogs;
    }

    void refreshCatalogSheet(ObjectNode sheet) throws IOException {
        refreshCatalogSheet(sheet, null);
    }

    /**
     * The catalog copy is the source of truth for every source the catalog indexes, so the sheet-scope reads (stat totals,
     * save checks) and the action-scope reads ({@link #sourceAutomation}) of one source never see different automation.
     * {@code CatalogSheets} already refreshes linked rows; a row it does not refresh (no catalog link, a renamed or hand-added
     * row) whose stored copy differs from the catalog copy takes the catalog copy. Custom inventory rows keep their own
     * automation, and a linked row keeps an override CatalogSheets kept (explicit token-light overrides): its totals then read
     * that override while actions read the catalog copy. {@code snapshot} is the hydration's one catalog snapshot (outside a
     * sheet operation each catalogs() call reads every file).
     */
    static void preferCatalogCopies(ObjectNode sheet, HostCatalog.Snapshot snapshot) {
        preferCatalogCopies(sheet, (key, name) -> {
            try {
                return snapshot.automation(key, name, null);
            } catch (IOException e) {
                throw new IllegalArgumentException(catalogError(e));
            }
        });
    }

    /** {@link #preferCatalogCopies(ObjectNode)} with the catalog lookup ({@code (usage key, name) -> copy or null}) supplied. */
    static void preferCatalogCopies(ObjectNode sheet, BiFunction<String, String, JsonNode> catalogCopy) {
        for (String[] row : new String[][] {{"features", "feat"}, {"heritage", "feat"}, {"loadout", "card"}, {"vault", "card"},
                {"activeWeapons", "weapon"}, {"carriedWeapons", "weapon"}, {"activeArmor", "armor"}, {"carriedArmor", "armor"},
                {"inventory", "item"}}) {
            JsonNode values = sheet.path(row[0]);
            for (JsonNode entry : values.isArray() ? values : values.isObject() ? List.of(values) : List.<JsonNode>of()) {
                // Rows CatalogSheets links to a catalog entry follow its rules (an override is kept whole on a version switch).
                // A linked grant's item is named after the card that created it, never a copy of it.
                if (!(entry instanceof ObjectNode object) || object.path("custom").asBoolean() || object.has("generated")
                        || object.has("catalog") || object.has(LinkedGrants.ITEM)) continue;
                String name = object.path("name").asText("");
                JsonNode catalog = catalogCopy.apply(row[1] + ":" + name, name);
                if (catalog == null || !catalog.isObject()) continue;
                JsonNode stored = object.get("automation");
                if (stored == null || !Js.deepEqual(stored, catalog))
                    object.set("automation", catalog.deepCopy());
            }
        }
    }

    /** Refreshes the sheet's catalog rows; returns the learned features it lost because the GM removed them from their entry. */
    List<RemovedFeatures.Removed> refreshCatalogSheet(ObjectNode sheet, JsonNode previous) throws IOException {
        Path directory = host.compendiumDirectory();
        if (directory == null || !Files.isDirectory(directory)) {
            return SheetReferences.resolve(sheet, List.of());
        }
        HostCatalog.Snapshot snapshot = catalogs();
        List<RemovedFeatures.Removed> removed = snapshot.refresh(sheet, previous);
        preferCatalogCopies(sheet, snapshot);
        // An effect applied before its definition declared its party grant takes it from the catalog copy.
        PartyGrants.migrateStored(sheet, snapshot::automation);
        for (String location : List.of("loadout", "vault"))
            for (JsonNode node : sheet.path(location)) {
                if (!(node instanceof ObjectNode card) || !CopycatCards.borrows(card)
                        || !card.path("borrowedCard").isObject()) continue;
                ObjectNode borrowed = (ObjectNode) card.path("borrowedCard");
                JsonNode definition = catalogDomainCard(borrowed.path("card").path("name").asText());
                if (definition == null) { CopycatCards.clear(sheet, card); continue; }
                ObjectNode canonical = CopycatCards.prepare(definition, sheet);
                // The copied card's Banish difficulty is card data (a v2 card also keeps it in its saved state):
                // it is kept whatever the automation version, never dropped.
                if (borrowed.path("card").has("banishDifficulty"))
                    canonical.set("banishDifficulty", borrowed.path("card").get("banishDifficulty"));
                borrowed.set("card", canonical);
            }
        assignMissingInstanceIds(sheet);
        return removed;
    }

    /**
     * A character lost learned features the GM removed from their catalog entries: logged once, and the player who owns the
     * character (and the GM) get a whisper in chat saying so, once per host run.
     */
    private void reportRemovedFeatures(String actorId, List<RemovedFeatures.Removed> removed) {
        Campaign c = campaign();
        Campaign.Actor actor = c == null ? null : c.actor(actorId);
        for (RemovedFeatures.Removed feature : removed) {
            if (!reportedRemovals.add(actorId + "/" + feature.key())) continue;
            LOG.info("Character " + actorId + " lost the feature \"" + feature.feature() + "\" of " + feature.category() + "/"
                    + feature.entryId() + ": the catalog entry no longer has it.");
            if (actor == null || actor.getOwnerId() == null || c.player(actor.getOwnerId()) == null) continue;
            String text = TextCatalog.sharedText("notice.featureRemoved", Map.of("character", actor.getName(),
                    "feature", feature.feature(), "entry", feature.entryName()));
            chat().deliver(chat().chatMessage("dm", "DM", actor.getOwnerId(), ChatService.clip(text)), actor.getOwnerId());
        }
    }

    /**
     * A character saved before its rows had instance IDs now holds v2 catalog copies (including a Copycat card's
     * borrowed card, swapped in above); host folds skip a v2 source without one. Assign them exactly as the browser will
     * (deterministic), so host stat reads work at once.
     */
    static void assignMissingInstanceIds(ObjectNode sheet) {
        if (SavedAutomationState.hasUnassignedV2Row(sheet))
            SavedAutomationState.assignInstanceIds(sheet);
    }

    static final class FeatureIoException extends RuntimeException {
        FeatureIoException(IOException cause) { super(cause); }
    }

    boolean hasPlayerSheet(Campaign.Actor actor) throws IOException {
        return actor.getOwnerId() != null && campaign().player(actor.getOwnerId()) != null
                && store.loadSheet(campaign().getId(), actor.getId()) != null;
    }

    JsonNode featureSource(ObjectNode sheet, String key) {
        if (key.startsWith("card:Copycat/")) {
            JsonNode copycat = CopycatCards.activeBorrower(sheet);
            if (copycat == null || !copycat.path("borrowedCard").isObject())
                throw new IllegalArgumentException("Copycat has no active copied card. Copy it again after resting.");
            JsonNode borrowed = copycat.path("borrowedCard");
            String name = borrowed.path("card").path("name").asText();
            Campaign.Actor original = campaign().actor(borrowed.path("sourceActorId").asText());
            try {
                if (original == null || original.isDisabled() || CopycatCards.activeCard(storedSheet(original.getId()), name) == null)
                    throw new IllegalArgumentException("The copied card's source has vaulted or removed it.");
            } catch (IOException e) { throw new FeatureIoException(e); }
            JsonNode card = borrowed.path("card");
            try {
                JsonNode definition = catalogDomainCard(name);
                if (definition == null) throw new IllegalArgumentException("The copied card is no longer in the domain catalog.");
                ObjectNode canonical = CopycatCards.prepare(definition, sheet);
                // Card data, kept on every copy (a v2 card reads state.banishDifficulty).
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
            Campaign.Actor effectSource = campaign().actor(effect.path("sourceActorId").asText());
            if (effectSource != null && effectSource.isDisabled())
                throw new IllegalArgumentException("The effect's source actor is disabled.");
            // The effect instance itself: a v2 instance carries its rules in `automation`.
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
     * the name. A catalog that cannot be read fails the request with a visible error instead of
     * silently using the stored copy, which could be a stale copy of a source the unreadable catalog holds as v2.
     */
    JsonNode catalogAutomation(String key, String name, JsonNode fallback) {
        if (key.startsWith("card:Copycat/")) return fallback;
        Path directory = host.compendiumDirectory();
        if (directory == null || name.isBlank()) return fallback;
        try {
            return catalogs().automation(key, name, fallback);
        } catch (IOException e) {
            throw new IllegalArgumentException(catalogError(e));
        }
    }

    /** The request error of a Daggerheart catalog file that cannot be read. */
    private static String catalogError(IOException error) {
        return "A Daggerheart catalog file on the host cannot be read, so catalog rules are unavailable. " + error.getMessage();
    }

    /** The SourceAutomation view for an action-scope read of a source identified by its usage key and name. */
    SourceAutomation sourceAutomation(String key, String name, JsonNode stored) {
        return SourceAutomation.resolve(catalogAutomation(key, name, null), stored);
    }

    ObjectNode storedSheet(String actorId) throws IOException {
        String stored = store.loadSheet(campaign().getId(), actorId);
        if (stored == null)
            return MAPPER.createObjectNode();
        return hydrateSheet(actorId, stored);
    }

    ObjectNode hydrateSheet(String actorId, String stored) throws IOException {
        SheetOperation operation = sheetOperation.get();
        HydratedSheet cached = operation == null ? null : operation.sheets.get(actorId);
        if (cached != null && cached.stored().equals(stored)) {
            operation.hydrationCacheHits++;
            return cached.sheet().deepCopy();
        }
        Path directory = host.compendiumDirectory();
        boolean keep = operation != null && directory != null && Files.isDirectory(directory);
        HostCatalog.Snapshot catalogs = keep ? catalogs() : null;
        KeptSheet kept = keep ? keptSheets.get(actorId) : null;
        if (kept != null && kept.stored().equals(stored) && catalogs.sameDocuments(kept.catalogs())) {
            operation.keptSheetHits++;
            operation.sheets.put(actorId, new HydratedSheet(stored, kept.sheet()));
            return kept.sheet().deepCopy();
        }
        JsonNode sheet = MAPPER.readTree(stored);
        if (!(sheet instanceof ObjectNode object))
            throw new IOException("Invalid stored sheet");
        // Feature rows get their origins, a named Vulnerable effect its marker.
        FeatureOrigins.fillLegacy(object);
        OnlineTokenConditions.markLegacyVulnerable(object);
        reportRemovedFeatures(actorId, refreshCatalogSheet(object, null));
        SpecialCardActions.migrateVitality(object);
        if (operation != null) {
            operation.hydrations++;
            operation.sheets.put(actorId, new HydratedSheet(stored, object));
            if (keep) keptSheets.put(actorId, new KeptSheet(stored, catalogs, object));
            return object.deepCopy();
        }
        return object;
    }

    Campaign.Actor ownedActor(String playerId, String actorId) {
        Campaign.Actor actor = campaign() == null ? null : campaign().actor(actorId);
        if (actor == null || !playerId.equals(actor.getOwnerId())) {
            throw new IllegalArgumentException("Choose a character you own.");
        }
        return actor;
    }

    JsonNode catalogDomainCard(String name) throws IOException {
        if (host.compendiumDirectory() == null) return null;
        return catalogs().card(name);
    }
}
