package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.model.AdversaryMarkerColors;
import dmmt.model.DaggerheartAdversary;
import dmmt.model.DmProject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The DM chat page's Apply damage (docs/DM_CHAT.md): the adversaries on the DM's open map the DM can pick from, the HP the
 * page marks on them, and the DM-only log of what was applied to each player damage roll, which Undo reverts. The page
 * works out the HP from the statblock's thresholds (the DM may change them) and the DM sets the Stress; the host marks both,
 * turns Stress past the free Stress into 1 HP, and defeats an adversary whose last HP is marked.
 */
final class AdversaryDamage {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * What the page marks on the adversary token {@code tokenId}: {@code hp} more HP (the thresholds' value, or the DM's own
     * number) and {@code stress} more Stress; {@code baseHp} is what the thresholds gave, for the card's "(3 +1)".
     */
    record HpChange(String tokenId, int hp, int stress, int baseHp) {
        HpChange(String tokenId, int hp) { this(tokenId, hp, 0, hp); }
    }

    /**
     * What marking did to one adversary: HP, Stress and defeat before and after; {@code stressHp} when Stress past its free
     * Stress marked 1 HP instead (SRD: "When a character must mark 1 or more Stress but can't, they mark 1 HP instead").
     */
    record HpResult(String tokenId, String name, String markerColor, int beforeHp, int beforeStress, boolean beforeDead,
                    int afterHp, int afterStress, boolean afterDead, boolean stressHp) { }

    /**
     * One applied target on a damage roll's card: the HP and Stress it marked ({@code hp} includes the HP from Stress),
     * {@code adjust} (the DM's HP less the thresholds' HP) and {@code label}, the page's result text ("Major · 2 HP").
     */
    record Applied(String entry, String tokenId, String name, String markerColor, int hp, int adjust, int stress,
                   boolean stressHp, boolean defeated, String label, int beforeHp, int beforeStress, boolean beforeDead) { }

    /** A chat message by its id and timestamp. */
    record Ref(long id, long ts) { }

    // Guarded by the shared lock.
    private final Map<Ref, List<Applied>> log = new LinkedHashMap<>();

    /** Records what Apply damage did on a message's card; returns the card's whole list. */
    List<Applied> record(Ref ref, List<HpResult> results, List<HpChange> changes, Map<String, String> labels) {
        List<Applied> applied = log.computeIfAbsent(ref, r -> new ArrayList<>());
        for (HpResult result : results) {
            HpChange change = changes.stream().filter(c -> c.tokenId().equals(result.tokenId())).findFirst().orElse(null);
            applied.add(new Applied(UUID.randomUUID().toString(), result.tokenId(), result.name(), result.markerColor(),
                    result.afterHp() - result.beforeHp(), change == null ? 0 : change.hp() - change.baseHp(),
                    result.afterStress() - result.beforeStress(), result.stressHp(), result.afterDead() && !result.beforeDead(),
                    Objects.requireNonNullElse(labels.get(result.tokenId()), ""), result.beforeHp(), result.beforeStress(),
                    result.beforeDead()));
        }
        return List.copyOf(applied);
    }

    Applied find(Ref ref, String entry) {
        return log.getOrDefault(ref, List.of()).stream().filter(a -> a.entry().equals(entry)).findFirst().orElse(null);
    }

    /** Drops one applied target (after Undo); returns the card's remaining list. */
    List<Applied> remove(Ref ref, String entry) {
        List<Applied> applied = log.get(ref);
        if (applied == null) return List.of();
        applied.removeIf(a -> a.entry().equals(entry));
        if (applied.isEmpty()) log.remove(ref);
        return applied == null ? List.of() : List.copyOf(applied);
    }

    void delete(Ref ref) { log.remove(ref); }

    void clear() { log.clear(); }

    /** The card's applied targets as the page reads them ({@code dmDamage}); null without any. */
    JsonNode summary(Ref ref) {
        List<Applied> applied = log.get(ref);
        return applied == null || applied.isEmpty() ? null : toJson(applied);
    }

    static ArrayNode toJson(List<Applied> applied) {
        ArrayNode array = MAPPER.createArrayNode();
        for (Applied a : applied) {
            ObjectNode node = array.addObject();
            node.put("entry", a.entry());
            node.put("tokenId", a.tokenId());
            node.put("name", a.name());
            putColor(node, a.markerColor());
            node.put("hp", a.hp());
            node.put("adjust", a.adjust());
            node.put("stress", a.stress());
            node.put("stressHp", a.stressHp());
            node.put("defeated", a.defeated());
            node.put("label", a.label());
        }
        return array;
    }

    private static void putColor(ObjectNode node, String key) {
        var color = AdversaryMarkerColors.of(key);
        if (color == null) return;
        node.putObject("color").put("key", color.key()).put("name", color.name()).put("hex", color.hex());
    }

    /**
     * What marking {@code hp} HP and {@code stress} Stress does to an adversary with {@code marked} of {@code max} HP and
     * {@code markedStress} of {@code maxStress} Stress: Stress past the free Stress marks exactly 1 HP instead, HP stop at
     * the maximum, and marking the last HP defeats it.
     */
    static HpResult mark(String tokenId, String name, String markerColor, int marked, int max, int markedStress, int maxStress,
                         boolean dead, int hp, int stress) {
        int before = Math.max(0, Math.min(max, marked));
        int beforeStress = Math.max(0, Math.min(maxStress, markedStress));
        int free = maxStress - beforeStress;
        boolean stressHp = stress > free;
        int hpTotal = Math.max(0, hp) + (stressHp ? 1 : 0);
        int after = Math.min(max, before + hpTotal);
        int afterStress = beforeStress + Math.min(Math.max(0, stress), free);
        return new HpResult(tokenId, name, markerColor, before, beforeStress, dead, after, afterStress,
                dead || hpTotal > 0 && after >= max, stressHp);
    }

    /** {@link #mark} without Stress. */
    static HpResult mark(String tokenId, String name, String markerColor, int marked, int max, boolean dead, int hp) {
        return mark(tokenId, name, markerColor, marked, max, 0, 0, dead, hp, 0);
    }

    /**
     * The adversaries on {@code project} for the Apply damage dialog, nearest to the rolling character's token first (in
     * tiles, the larger of the two axes between the tokens' edges) when that token is on the map, else in token order.
     * Each target carries what the page needs to work out the HP: thresholds, Max HP and the statblock's features.
     */
    static ObjectNode targets(DmProject project, String campaignId, String actorId) {
        ObjectNode result = MAPPER.createObjectNode();
        ArrayNode targets = result.putArray("targets");
        if (project == null) return result;
        DmProject.TokenInstance roller = actorId == null || actorId.isBlank() ? null : project.getTokens().stream()
                .filter(t -> actorId.equals(t.getActorId()) && (campaignId == null || campaignId.equals(t.getCampaignId())))
                .findFirst().orElse(null);
        double cell = Math.max(0.01, project.getMap().getGrid().getPixelsPerCell());
        record Target(DmProject.TokenInstance token, DmProject.TokenDefinition definition, Double distance, int order) { }
        List<Target> found = new ArrayList<>();
        int order = 0;
        for (DmProject.TokenInstance token : project.getTokens()) {
            DmProject.TokenDefinition definition = project.getTokenDefinitions().get(token.getDefinitionId());
            if (definition == null || definition.getAdversary() == null) continue;
            Double distance = roller == null ? null : distance(roller, token, cell);
            found.add(new Target(token, definition, distance, order++));
        }
        found.sort(Comparator.comparing((Target t) -> t.distance() == null ? Double.MAX_VALUE : t.distance())
                .thenComparingInt(Target::order));
        for (Target target : found) {
            DaggerheartAdversary adversary = target.definition().getAdversary();
            DaggerheartAdversary.CombatState state = target.token().getAdversaryState();
            ObjectNode node = targets.addObject();
            node.put("tokenId", target.token().getId());
            node.put("name", Objects.requireNonNullElse(target.definition().getName(),
                    Objects.requireNonNullElse(adversary.getName(), "Adversary")));
            putColor(node, target.token().getMarkerColor());
            node.put("markedHp", state == null ? 0 : state.getMarkedHp());
            node.put("maxHp", Math.max(0, adversary.getMaxHp()));
            node.put("markedStress", state == null ? 0 : state.getMarkedStress());
            node.put("maxStress", Math.max(0, adversary.getMaxStress()));
            node.put("dead", state != null && state.isDead());
            node.put("hidden", !target.token().isPlayerVisible());
            node.put("thresholds", Objects.requireNonNullElse(adversary.getDamageThresholds(), ""));
            ArrayNode features = node.putArray("features");
            for (DaggerheartAdversary.Feature feature : adversary.getFeatures() == null ? List.<DaggerheartAdversary.Feature>of() : adversary.getFeatures()) {
                if (feature == null) continue;
                features.addObject().put("name", Objects.requireNonNullElse(feature.getName(), ""))
                        .put("classification", Objects.requireNonNullElse(feature.getClassification(), ""))
                        .put("description", Objects.requireNonNullElse(feature.getDescription(), ""));
            }
            if (target.distance() != null) {
                node.put("distance", target.distance());
                node.put("range", OnlineMeasurement.daggerheartRange(target.distance()));
            }
        }
        if (roller != null) result.put("fromToken", true);
        return result;
    }

    /** Tiles between two tokens: the larger axis between their centres, less the parts their sizes cover (adjacent is 1). */
    static double distance(DmProject.TokenInstance a, DmProject.TokenInstance b, double cell) {
        double reach = (a.effectiveSizeTiles() - 1) / 2 + (b.effectiveSizeTiles() - 1) / 2;
        double tiles = Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getY() - b.getY())) / cell - reach;
        return Math.round(Math.max(1, tiles) * 10) / 10.0;
    }
}
