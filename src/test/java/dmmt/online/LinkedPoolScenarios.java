package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.testkit.Json;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dmmt.online.BatchRequests.applyEffect;
import static dmmt.online.BatchRequests.op;
import static dmmt.online.BatchRequests.report;
import static dmmt.online.BatchRequests.request;
import static dmmt.online.BatchRequests.row;
import static dmmt.online.BatchRequests.spendPool;
import static dmmt.online.BatchRequests.spendTrack;
import static dmmt.online.BatchRequests.use;

/**
 * Test helper: the batches the v2 runtime builds for items and effects linked to another character's pool, from the test entries
 * Test Token Talisman (an itemHolder grant whose item carries the creator's tokens), Test Life Talisman (an itemHolder grant paid
 * with a Hit Point), Test Sprite Swarm (a party grant whose holders spend the caster's sprites) and Test Vanishing (an effect on
 * another character that spends the caster's tokens, which empty off the loadout). Every caster is pc-1 with the card as
 * {@code card-1}; the other character is pc-2.
 */
final class LinkedPoolScenarios {
    static final JsonNode TALISMAN = TestCatalogs.entry("domain-cards", "test-token-talisman-card");
    static final JsonNode LIFE = TestCatalogs.entry("domain-cards", "test-life-talisman-card");
    static final JsonNode SPRITES = TestCatalogs.entry("domain-cards", "test-sprite-swarm-card");
    static final JsonNode VANISHING = TestCatalogs.entry("domain-cards", "test-vanishing-card");
    /** The pools the cards declare. */
    static final String TALISMAN_POOL = "test-talisman-tokens", SPRITE_POOL = "test-sprites", VANISHING_POOL = "test-vanishing";
    /** The casters' Spellcast trait value, which Test Vanishing puts on the card as tokens. */
    static final int SPELLCAST = 1;

    private LinkedPoolScenarios() {
    }

    /** A batch of {@code actor} and the sheets it starts from. */
    record Scenario(String actor, Map<String, ObjectNode> start, ObjectNode request) {
        Map<String, ObjectNode> sheets() {
            Map<String, ObjectNode> out = new LinkedHashMap<>();
            start.forEach((id, sheet) -> out.put(id, sheet.deepCopy()));
            return out;
        }
    }

    /** A character whose Spellcast trait (Instinct) is {@link #SPELLCAST}, with 4 Hope and nothing marked. */
    static ObjectNode character(String name) {
        ObjectNode sheet = BatchRequests.character(name, 3, 0, 0, 4);
        sheet.putObject("proficiency").put("slots", 6).put("total", 6).put("on", 1);
        sheet.putObject("usage");
        sheet.putObject("resources");
        sheet.putArray("inventory");
        sheet.set("traits", Json.array("""
                [{'name':'Agility','mod':2,'marked':false},{'name':'Strength','mod':-1,'marked':false},{'name':'Finesse','mod':1,'marked':true},
                 {'name':'Instinct','mod':%d,'marked':true,'spellcast':true},{'name':'Presence','mod':0,'marked':false},
                 {'name':'Knowledge','mod':0,'marked':false}]""".formatted(SPELLCAST)));
        return sheet;
    }

    /** A caster holding {@code card} in the loadout as {@code card-1}. */
    static ObjectNode caster(JsonNode card) {
        ObjectNode sheet = character("Caster");
        sheet.withArray("loadout").add(row(card, "card-1"));
        return sheet;
    }

    /** The effect the card's rule {@code rule} applies (searched in nested steps). */
    static JsonNode effect(JsonNode card, String rule) {
        for (JsonNode candidate : card.path("automation").path("rules"))
            if (rule.equals(candidate.path("id").asText())) {
                JsonNode found = effectIn(candidate.path("steps"));
                if (found != null) return found;
            }
        throw new AssertionError(card.path("name").asText() + " " + rule);
    }

    private static JsonNode effectIn(JsonNode steps) {
        for (JsonNode step : steps) {
            if ("applyEffect".equals(step.path("type").asText())) return step.path("effect");
            JsonNode found = effectIn(step.path("steps"));
            if (found != null) return found;
        }
        return null;
    }

    /** The item an itemHolder grant of {@code card} creates: its name, image and note, one of it, as gear. */
    static JsonNode linkedItem(JsonNode card) {
        JsonNode item = effect(card, "action-use").path("linked").path("item");
        return Json.obj().put("name", item.path("name").asText()).put("qty", 1).put("type", "gear").put("image", item.path("image").asText())
                .put("note", item.path("note").asText());
    }

    private static Map<String, ObjectNode> party(ObjectNode... sheets) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        for (int i = 0; i < sheets.length; i++) out.put("pc-" + (i + 1), sheets[i]);
        return out;
    }

    private static ObjectNode setPool(ObjectNode request, String actor, String pool, int value, int before) {
        ObjectNode change = op(request, "change").put("operation", "set").put("requested", value).put("amount", value).put("before", before)
                .put("after", value);
        change.putObject("resource").putObject("resource").put("actor", actor).put("pool", pool);
        return change;
    }

    /** The caster imbues Test Token Talisman with 3 of its 4 Hope. */
    static Scenario imbue() {
        String name = TALISMAN.path("name").asText();
        ObjectNode request = request("pc-1", "card-1", name, "card", "action-use");
        use(request, "card-1", "source", 1, 1, "rest");
        spendTrack(request, "pc-1", "hope", 3, 4);
        setPool(request, "pc-1", TALISMAN_POOL, 3, 0);
        applyEffect(request, "pc-1", "talisman-0", "card-1", effect(TALISMAN, "action-use"));
        report(request, "card-1", "Test: imbued a talisman with 3 tokens.");
        return new Scenario("pc-1", party(caster(TALISMAN)), request);
    }

    /** The caster casts Test Life Talisman, marking its {@code cast}th Hit Point; a recast replaces the earlier grant. */
    static Scenario lifeTalisman(int cast) {
        String name = LIFE.path("name").asText();
        ObjectNode request = request("pc-1", "card-1", name, "card", "action-use");
        spendTrack(request, "pc-1", "hp", 1, cast - 1);
        JsonNode effect = effect(LIFE, "action-use");
        if (cast > 1)
            op(request, "removeEffect").put("holder", "pc-1").put("id", "life-" + (cast - 1)).put("key", effect.path("key").asText()).put("reason", "replaced");
        applyEffect(request, "pc-1", "life-" + cast, "card-1", effect);
        report(request, "card-1", "Test: created a life talisman.");
        return new Scenario("pc-1", party(caster(LIFE)), request);
    }

    /** An ally holding the party grant of Test Sprite Swarm spends one of the caster's 2 sprites on an attack. */
    static Scenario spendSprite() {
        ObjectNode caster = caster(SPRITES);
        caster.withObject("/resources").put(SPRITE_POOL, 2);
        ObjectNode ally = character("Ally");
        ObjectNode benefits = ((ObjectNode) effect(SPRITES, "trigger-summon").path("linked").path("effect").deepCopy());
        benefits.remove("duration");
        benefits.put("id", "linked-pc-1:sprites-grant").put("until", "manual").put("source", SPRITES.path("name").asText()).put("sourceActorId", "pc-1")
                .put("sourceKey", "card-1").put("linkedFrom", "pc-1:sprites-grant").putObject("params");
        ally.withArray("effects").add(benefits);
        ally.withObject("/resources").put("source:pc-1:" + SPRITE_POOL, 2);
        ObjectNode request = request("pc-2", "effect:linked-pc-1:sprites-grant", benefits.path("name").asText(), "effect", "option-sprite-attack");
        spendPool(request, "pc-2", "source:pc-1:" + SPRITE_POOL, 1, 2);
        return new Scenario("pc-2", party(caster, ally), request);
    }

    /** The caster casts Test Vanishing on an ally: a Stress, {@link #SPELLCAST} tokens on the card and the ally's effect. */
    static Scenario castVanishing() {
        ObjectNode request = request("pc-1", "card-1", VANISHING.path("name").asText(), "card", "trigger-cast");
        spendTrack(request, "pc-1", "stress", 1, 0);
        report(request, "card-1", "Test: " + SPELLCAST + " tokens on the card.");
        setPool(request, "pc-1", VANISHING_POOL, SPELLCAST, 0);
        applyEffect(request, "pc-2", "vanish-0", "card-1", effect(VANISHING, "trigger-cast"));
        return new Scenario("pc-1", party(caster(VANISHING), character("Ally")), request);
    }

    /** The ally holding the caster's Test Vanishing spends its last token on an action roll (its effect is {@code effect:invisible}). */
    static Scenario spendLastVanishingToken() {
        ObjectNode caster = caster(VANISHING);
        caster.withObject("/resources").put(VANISHING_POOL, 1);
        ObjectNode ally = character("Ally");
        ObjectNode held = ((ObjectNode) effect(VANISHING, "trigger-cast").deepCopy());
        held.remove("duration");
        held.put("id", "invisible").put("until", "manual").put("source", VANISHING.path("name").asText()).put("sourceActorId", "pc-1")
                .put("sourceKey", "card-1").putObject("params");
        ally.withArray("effects").add(held);
        ally.withObject("/resources").put("source:pc-1:" + VANISHING_POOL, 1);
        ObjectNode request = request("pc-2", "effect:invisible", held.path("name").asText(), "effect", "option-spend-token");
        spendPool(request, "pc-2", "source:pc-1:" + VANISHING_POOL, 1, 1);
        return new Scenario("pc-2", party(caster, ally), request);
    }

    /** The names of the effects on {@code sheet}, in order. */
    static List<String> effectNames(JsonNode sheet) {
        List<String> names = new java.util.ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) names.add(effect.path("name").asText());
        return names;
    }
}
