package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.EffectLifecycle;
import dmmt.online.automation.PassiveStatFold;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Task I7 on the host, from the shared fixture {@code i7-parity.json} (written by i7-tags-weapons.test.ts from the converter and
 * v1's real druid.ts): the Elemental Dominion benefit as a host watch rule on a channel tag, the aura benefit replacing the aura
 * request, the v1 benefits a v2 channel effect links ({@link DruidEffects#linkLegacyChannelBenefits}), and their ends, each
 * against the effects v1's {@code channelElement}/{@code activateAura} and its dependency sync left.
 */
class I7HostTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Function<ObjectNode, PassiveStatFold> FOLDS = sheet -> CharacterSheetRules.lifecycleFold(sheet, 0, Set.of());
    private static final JsonNode FIXTURE;

    static {
        try (InputStream in = I7HostTest.class.getResourceAsStream("/daggerheart/automation-v2/i7-parity.json")) {
            FIXTURE = MAPPER.readTree(in);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode sheet(JsonNode features, JsonNode... effects) {
        try {
            ObjectNode sheet = (ObjectNode) MAPPER.readTree(("{'name':'Ash','level':5,'proficiency':{'on':2},'traits':[],'hp':{'on':0,'slots':6},"
                    + "'stress':{'on':1,'slots':6},'armorTrack':{'on':0,'slots':3},'hope':{'on':2,'slots':6},'heritage':[],'loadout':[],"
                    + "'vault':[],'activeWeapons':[],'carriedWeapons':[],'carriedArmor':[],'inventory':[],'resources':{},"
                    + "'className':'Druid','subclass':'Warden of the Elements','ancestry':'Human','community':'Wildborne'}").replace('\'', '"'));
            sheet.set("features", features.deepCopy());
            ArrayNode list = sheet.putArray("effects");
            for (JsonNode effect : effects) list.add(effect.deepCopy());
            return sheet;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ArrayNode feature(String name, JsonNode automation) {
        ArrayNode features = MAPPER.createArrayNode();
        features.addObject().put("source", "Subclass").put("name", name).put("text", "").put("instanceId", "i7-" + name.hashCode())
                .set("automation", automation.deepCopy());
        return features;
    }

    private static List<String> names(JsonNode sheet) {
        List<String> out = new ArrayList<>();
        for (JsonNode effect : sheet.path("effects")) out.add(effect.path("name").asText());
        return out;
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(item -> out.add(item.asText()));
        return out;
    }

    private static Campaign campaign() {
        return Campaign.builder().id("campaign").build();
    }

    @Test
    void aV2ChannelEffectLinksTheBenefitsOfV1FeaturesAsChannelElementDoes() {
        JsonNode dominion = FIXTURE.path("dominion");
        ArrayNode features = MAPPER.createArrayNode();
        for (JsonNode feature : dominion.path("v1Features")) {
            ObjectNode row = features.addObject();
            row.setAll((ObjectNode) feature.deepCopy());
            row.put("source", "Subclass");
        }
        ObjectNode previous = sheet(features);
        ObjectNode current = sheet(features, dominion.path("v2Channel"));
        DruidEffects.linkLegacyChannelBenefits(current, previous, Set::of);
        assertEquals(texts(dominion.path("v1LinkedNames")), names(current));
        ObjectNode linked = (ObjectNode) current.path("effects").get(1).deepCopy();
        linked.remove("id");
        assertEquals(dominion.path("v1LinkedBenefit"), linked, "the linked effect is v1's addEffect result");
        // The channel effect was already held: nothing is linked again.
        ObjectNode again = current.deepCopy();
        DruidEffects.linkLegacyChannelBenefits(again, current, Set::of);
        assertEquals(current, again);
        // Through the host's normalized change too, and the benefit ends with its channel (requiresEffect, v1's normalize).
        ObjectNode saved = sheet(features, dominion.path("v2Channel"));
        HostEffectLifecycle.afterChange(saved, previous, "a1", campaign());
        assertEquals(texts(dominion.path("v1LinkedNames")), names(saved));
        saved.withArray("effects").remove(0);
        DruidEffects.normalize(saved);
        assertEquals(List.of(), names(saved));
    }

    @Test
    void theV2DominionBenefitEntersOnAV1ChannelAndEndsWithIt() {
        JsonNode dominion = FIXTURE.path("dominion");
        ArrayNode features = feature("Elemental Dominion: Fire", dominion.path("v2Fire"));
        ObjectNode previous = sheet(features);
        ObjectNode current = sheet(features, dominion.path("v1Channel"));
        assertEquals(List.of(), HostEffectLifecycle.afterChange(current, previous, "a1", campaign()));
        assertEquals(texts(dominion.path("v1Names")), names(current));
        JsonNode benefit = current.path("effects").get(1);
        assertEquals("watch-", benefit.path("id").asText().substring(0, 6));
        // No edge while the channel stays: a later change does not apply it again.
        ObjectNode later = current.deepCopy();
        later.withObject("/hope").put("on", 3);
        HostEffectLifecycle.afterChange(later, current, "a1", campaign());
        assertEquals(texts(dominion.path("v1Names")), names(later));
        // The channel ends: the benefit's while ends it, as v1's requiresEffect does.
        ObjectNode ended = later.deepCopy();
        ended.withArray("effects").remove(0);
        HostEffectLifecycle.afterChange(ended, later, "a1", campaign());
        assertEquals(texts(dominion.path("v1NamesAfterChannelEnds")), names(ended));
    }

    @Test
    void theAuraBenefitReplacesTheAuraRequestAndEndsOnAnotherChannel() {
        JsonNode dominion = FIXTURE.path("dominion");
        JsonNode aura = FIXTURE.path("aura");
        ArrayNode features = feature("Elemental Aura: Fire", aura.path("v2Fire"));
        ObjectNode previous = sheet(features, dominion.path("v1Channel"));
        ObjectNode current = sheet(features, dominion.path("v1Channel"), aura.path("request"));
        assertEquals(List.of(), HostEffectLifecycle.afterChange(current, previous, "a1", campaign()));
        assertEquals(texts(aura.path("v1Names")), names(current));
        assertEquals(aura.path("v1Group").asText(), current.path("effects").get(1).path("group").asText());
        // Channeling Earth replaces the Fire channel (its group); the Fire aura ends with it, as in v1.
        ObjectNode switched = current.deepCopy();
        switched.withArray("effects").remove(0);
        switched.withArray("effects").add(aura.path("earthChannel").deepCopy());
        HostEffectLifecycle.afterChange(switched, current, "a1", campaign());
        assertEquals(texts(aura.path("v1NamesAfterSwitchToEarth")), names(switched));
    }

    @Test
    void anAuraRequestWithoutTheChanneledElementsFeatureStaysUntilTheChannelEnds() {
        JsonNode dominion = FIXTURE.path("dominion");
        JsonNode aura = FIXTURE.path("aura");
        ArrayNode features = feature("Elemental Aura: Fire", aura.path("v2Fire"));
        ObjectNode previous = sheet(features, aura.path("earthChannel"));
        ObjectNode current = sheet(features, aura.path("earthChannel"), aura.path("request"));
        HostEffectLifecycle.afterChange(current, previous, "a1", campaign());
        assertEquals(List.of("Channeling: Earth", "Elemental Aura"), names(current));
        ObjectNode ended = current.deepCopy();
        ended.withArray("effects").remove(0);
        HostEffectLifecycle.afterChange(ended, current, "a1", campaign());
        assertEquals(List.of(), names(ended));
    }

    /** The G1 batch of the v2 channel action stores the effect with its tags (as the fixture's instance) and refuses a malformed tag. */
    @Test
    void theBatchStoresTheChannelEffectsTagsAndRefusesMalformedOnes() throws Exception {
        JsonNode stored = FIXTURE.path("dominion").path("v2Channel");
        ObjectNode definition = stored.deepCopy();
        for (String field : List.of("id", "until", "source", "sourceActorId", "sourceKey", "params")) definition.remove(field);
        definition.put("duration", stored.path("until").asText());
        for (boolean malformed : new boolean[]{false, true}) {
            String key = stored.path("sourceKey").asText();
            String name = stored.path("source").asText();
            ObjectNode request = MAPPER.createObjectNode().put("version", 1).put("actorId", "hero").put("rule", "action-channel").put("label", "Channel Water");
            request.putObject("source").put("key", key).put("name", name);
            request.putObject("sources").putObject(key).putNull("expected").put("kind", "feature").put("name", name);
            ObjectNode apply = request.putArray("operations").addObject().put("type", "applyEffect").put("holder", "hero")
                    .put("id", stored.path("id").asText()).put("source", key);
            ObjectNode effect = definition.deepCopy();
            if (malformed) effect.putArray("tags").add("channel").add("channel");
            apply.set("effect", effect);
            apply.putObject("params");
            ObjectNode hero = sheet(feature(name, MAPPER.createObjectNode()));
            ((ObjectNode) hero.path("features").get(0)).put("instanceId", key);
            java.util.Map<String, ObjectNode> sheets = new java.util.LinkedHashMap<>(java.util.Map.of("hero", hero));
            if (malformed) {
                var rejection = org.junit.jupiter.api.Assertions.assertThrows(AutomationBatch.Rejection.class,
                        () -> AutomationBatch.apply(request, "hero", sheets, 0));
                assertEquals(400, rejection.status());
                continue;
            }
            AutomationBatch.apply(request, "hero", sheets, 0);
            ObjectNode saved = (ObjectNode) hero.path("effects").get(0).deepCopy();
            saved.put("sourceActorId", "a1");
            assertEquals(stored, saved);
        }
    }

    /** A documented difference: a Dominion feature gained while channeling applies its benefit (v1 waited for the next channel). */
    @Test
    void aDominionFeatureGainedWhileChannelingAppliesItsBenefit() {
        JsonNode dominion = FIXTURE.path("dominion");
        ObjectNode current = sheet(feature("Elemental Dominion: Fire", dominion.path("v2Fire")), dominion.path("v1Channel"));
        EffectLifecycle.Result result = EffectLifecycle.watch(current, sheet(MAPPER.createArrayNode(), dominion.path("v1Channel")), "a1", FOLDS);
        assertEquals(List.of(), result.problems());
        assertEquals(texts(dominion.path("v1Names")), names(current));
    }
}
