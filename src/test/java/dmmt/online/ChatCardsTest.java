package dmmt.online;

import java.util.Map;
import dmmt.online.text.TextCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatCardsTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ObjectNode sheet(String json) throws Exception {
        return (ObjectNode) MAPPER.readTree(json);
    }

    @Test
    void artworkSurvivesSharingAndTransfersWithoutInvalidatingLegacyOffers() throws Exception {
        String image = "/item-icons/lorc/potion-ball.svg";
        ObjectNode document = sheet("""
                {"category":"items","entries":[{"id":"potion","name":"Potion"}]}
                """);
        ((ObjectNode) document.path("entries").get(0)).put("image", image);
        assertEquals(image, ChatCards.compendiumItem(document, "potion").path("image").asText());
        ObjectNode source = sheet("""
                {"inventory":[{"name":"Potion","type":"consumable","qty":3,
                 "catalog":{"category":"consumables","id":"potion","values":{"name":"Potion"}}}]}
                """);
        ObjectNode legacy = ChatCards.identity(source.path("inventory").get(0));
        ObjectNode current = (ObjectNode) source.path("inventory").get(0);
        current.put("image", image);
        current.withObject("/catalog/values").put("image", image);
        assertEquals(3, ChatCards.available(source, "item", legacy));
        assertEquals(image, ChatCards.resolve(source, "item", legacy).path("image").asText());
        ObjectNode target = sheet("{\"inventory\":[]}");
        ChatCards.transfer(source, target, "item", ChatCards.resolve(source, "item", legacy), 2);
        assertEquals(image, target.path("inventory").get(0).path("image").asText());
        assertEquals(1, source.path("inventory").get(0).path("qty").asInt());
        assertEquals(1, ChatCards.available(source, "item", legacy));
        ObjectNode tampered = legacy.deepCopy().put("type", "gear");
        assertThrows(IllegalArgumentException.class, () -> ChatCards.resolve(source, "item", tampered));
    }

    @Test
    void customArtworkSurvivesMixedLegacyStockAndPreservesRecipientOverrides() throws Exception {
        String image = "/item-icons/delapouite/backpack.svg";
        ObjectNode source = sheet("""
                {"inventory":[{"name":"Supplies","type":"gear","qty":1,"custom":true},
                  {"name":"Supplies","type":"gear","qty":1,"custom":true,
                   "image":"/item-icons/delapouite/backpack.svg"}]}
                """);
        ObjectNode legacy = ChatCards.identity(source.path("inventory").get(0));
        ObjectNode current = ChatCards.identity(source.path("inventory").get(1));
        assertFalse(ChatCards.resolve(source, "item", legacy).has("image"));
        assertEquals(image, ChatCards.resolve(source, "item", current).path("image").asText());
        assertEquals(2, ChatCards.available(source, "item", current));
        ObjectNode target = sheet("""
                {"inventory":[{"name":"Supplies","type":"gear","qty":1,"custom":true}]}
                """);
        ChatCards.transfer(source, target, "item", ChatCards.resolve(source, "item", current), 2);
        assertEquals(3, target.path("inventory").get(0).path("qty").asInt());
        assertEquals(image, target.path("inventory").get(0).path("image").asText());

        ObjectNode otherSource = sheet("""
                {"inventory":[{"name":"Supplies","type":"gear","qty":1,"custom":true,
                   "image":"/item-icons/delapouite/backpack.svg"}]}
                """);
        ObjectNode override = sheet("""
                {"inventory":[{"name":"Supplies","type":"gear","qty":1,"custom":true,
                   "image":"/item-icons/delapouite/chest.svg"}]}
                """);
        ChatCards.transfer(otherSource, override, "item", current, 1);
        assertEquals(2, override.path("inventory").get(0).path("qty").asInt());
        assertEquals("/item-icons/delapouite/chest.svg", override.path("inventory").get(0).path("image").asText());
    }

    @Test
    void companionAttackCanBeSharedFromSavedStateButNotTransferredOrSpoofed() throws Exception {
        ObjectNode source = sheet("""
                {"features":[{"automation":{"rules":[{"id":"companion","trigger":{"type":"passive"},"steps":[{"type":"companion",
                 "texts":{"weaponFeature":"Companion","command":"Command.",
                  "weaponText":"Commands use your Spellcast trait. Attacks inherit your applicable benefits, including Ranger's Focus."}}]}]}}],
                "traits":[{"name":"Instinct","spellcast":true}],
                "companion":{"name":"Ash","attack":"Bite","damageType":"magic","range":"Close","damage":"d8"},
                "activeWeapons":[],"carriedWeapons":[]}
                """);
        ObjectNode attack = sheet("""
                {"generated":"companion","name":"","slot":"Primary","hands":1,
                "damageType":"magic","trait":"Instinct","range":"Close","damage":"d8","tier":1,
                "feature":{"name":"Companion","text":"Commands use your Spellcast trait. Attacks inherit your applicable benefits, including Ranger's Focus."}}
                """);
        attack.put("name", TextCatalog.sharedText("companion.weaponName", Map.of("companion", "Ash", "attack", "Bite")));
        assertEquals(attack, ChatCards.resolve(source, "weapon", attack));
        assertEquals(0, ChatCards.available(source, "weapon", attack));
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, sheet("{}"), "weapon", attack));
        ObjectNode forged = attack.deepCopy().put("damage", "d20");
        assertThrows(IllegalArgumentException.class, () -> ChatCards.resolve(source, "weapon", forged));
        ((ObjectNode) source.path("companion")).put("unavailable", true);
        assertEquals(attack, ChatCards.resolve(source, "weapon", attack), "Descriptions remain shareable while unavailable");
        source.putArray("features");
        assertThrows(IllegalArgumentException.class, () -> ChatCards.resolve(source, "weapon", attack));
    }

    @Test
    void compendiumDescriptionsPreserveStatsAndFeaturesWithoutChangingSource() throws Exception {
        ObjectNode document = sheet("""
                {"label":"Classes","entries":[{"id":"bard","name":"Bard","domains":["Grace","Codex"],
                "features":[{"name":"Rally","text":"Gain **Hope**."}],"startingHp":5},
                {"id":"armor","name":"Leather","tier":1,"armor":{"score":3,"major":5,"severe":11},
                "feature":{"name":"Flexible","text":"Move freely."}},
                {"id":"weapon","name":"Blade","weapon":{"slot":"primary","trait":"Agility","range":"Melee",
                "burden":"Two-handed","damage":{"dice":"d8","bonus":-1,"type":"physical"}}}]}
                """);
        ObjectNode original = document.deepCopy();
        ObjectNode bard = ChatCards.compendiumItem(document, "bard");
        assertEquals("Classes", bard.path("source").asText());
        assertTrue(bard.path("badges").toString().contains("Grace" + TextCatalog.sharedJoin("share.domainsJoin") + "Codex"));
        assertFalse(bard.path("text").asText().contains("Domains:"));
        assertTrue(bard.path("text").asText().contains("**Rally**\nGain **Hope**."));
        assertEquals("Rally", bard.path("sections").get(0).path("name").asText());
        assertEquals("Gain **Hope**.", bard.path("sections").get(0).path("text").asText());
        ObjectNode armor = ChatCards.compendiumItem(document, "armor");
        assertEquals(List.of(TextCatalog.sharedText("share.badge.armorScore", Map.of("amount", "3")), counted("tier", 1),
                TextCatalog.sharedText("share.badge.thresholds", Map.of("major", "5", "severe", "11"))), texts(armor.path("badges")));
        assertEquals("**Flexible**\nMove freely.", armor.path("text").asText());
        ObjectNode weapon = ChatCards.compendiumItem(document, "weapon");
        assertEquals(List.of(TextCatalog.sharedText("share.badge.primary"), TextCatalog.sharedText("share.badge.physical"), "Agility", "Melee",
                "d8-1", TextCatalog.sharedText("share.badge.twoHanded"), counted("tier", 1)), texts(weapon.path("badges")));
        assertEquals("", weapon.path("text").asText());
        assertEquals(original, document);
        assertThrows(IllegalArgumentException.class, () -> ChatCards.compendiumItem(document, ""));
        assertThrows(IllegalArgumentException.class, () -> ChatCards.compendiumItem(document, "missing"));
    }

    /** A counted badge ("Tier 1") of the texts in use. */
    private static String counted(String field, int value) {
        return TextCatalog.sharedText("share.badge.counted", Map.of("label", TextCatalog.sharedText("share.field." + field), "value", value));
    }

    private static List<String> texts(com.fasterxml.jackson.databind.JsonNode values) {
        List<String> out = new java.util.ArrayList<>();
        values.forEach(value -> out.add(value.asText()));
        return out;
    }

    @Test
    void everyCompendiumCategoryPreservesNamedFeatureBlocksAndDescriptions() throws Exception {
        for (String category : List.of("weapons", "armor", "domain-cards", "items", "consumables",
                "classes", "ancestries", "communities", "transformations")) {
            ObjectNode document = sheet("""
                    {"label":"Category","entries":[{"id":"entry","name":"Entry","text":"**Description**",
                    "feature":{"name":"Equipment","text":"*First*"},
                    "features":[{"name":"Feature one","text":"- **Second**"},{"name":"Feature two","text":"Third"}]}]}
                    """);
            document.put("category", category);
            ObjectNode item = ChatCards.compendiumItem(document, "entry");
            assertEquals(4, item.path("sections").size(), category);
            assertEquals("**Description**", item.path("sections").get(0).path("text").asText(), category);
            assertEquals("Equipment", item.path("sections").get(1).path("name").asText(), category);
            assertEquals("Feature two", item.path("sections").get(3).path("name").asText(), category);
        }
        ObjectNode grimoire = sheet("""
                {"label":"Domain Cards","entries":[{"id":"book","name":"Book","text":"Combined spell text",
                "spells":[{"name":"Spell one","text":"**Cast**"},{"name":"Spell two","text":"*Again*"}]}]}
                """);
        ObjectNode book = ChatCards.compendiumItem(grimoire, "book");
        assertEquals(2, book.path("sections").size());
        assertEquals("Spell one", book.path("sections").get(0).path("name").asText());
        assertTrue(book.path("text").asText().contains("Combined spell text"));
    }

    @Test
    void compendiumDomainAndItemBadgesMatchInventoryAndRetainRarity() throws Exception {
        ObjectNode cards = sheet("""
                {"category":"domain-cards","label":"Domain Cards","entries":[
                {"id":"card","name":"Spell","domain":"Codex","level":2,"cardType":"Spell","recall":1,"text":"Cast it."}]}
                """);
        ObjectNode card = ChatCards.compendiumItem(cards, "card");
        assertEquals(List.of("Codex", counted("level", 2), "Spell", counted("recall", 1)), texts(card.path("badges")));
        assertEquals("Cast it.", card.path("text").asText());
        ObjectNode items = sheet("""
                {"category":"consumables","label":"Consumables","entries":[
                {"id":"potion","name":"Potion","rarity":"Rare","text":"Drink it."}]}
                """);
        ObjectNode potion = ChatCards.compendiumItem(items, "potion");
        assertEquals(List.of(TextCatalog.sharedText("share.badge.consumable"), "Rare"), texts(potion.path("badges")));
        assertEquals("Drink it.", potion.path("text").asText());
    }

    @Test
    void transfersOneConsumableAtATimeWithoutChangingDescriptionOrAutomation() throws Exception {
        ObjectNode source = sheet("""
                {"inventory":[{"name":"Potion","type":"consumable","note":"Clear **HP**","qty":2,
                "automation":{"actions":[{"id":"drink"}]}}]}
                """);
        ObjectNode target = sheet("{\"inventory\":[]}");
        var item = source.path("inventory").get(0).deepCopy();
        ChatCards.transfer(source, target, "item", item);
        assertEquals(1, source.path("inventory").get(0).path("qty").asInt());
        assertEquals(1, target.path("inventory").get(0).path("qty").asInt());
        assertEquals(item.path("automation"), target.path("inventory").get(0).path("automation"));
        ChatCards.transfer(source, target, "item", item);
        assertEquals(0, ChatCards.available(source, "item", item));
        assertEquals(2, target.path("inventory").get(0).path("qty").asInt());
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, target, "item", item));
        assertEquals(2, item.path("qty").asInt(), "Posted snapshot is immutable");
    }

    @Test
    void capsConsumablesBeforeRemovingAnythingAndDoesNotMergeDifferentItems() throws Exception {
        ObjectNode source = sheet("{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":2}]}");
        ObjectNode full = sheet("{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":5}]}");
        var item = source.path("inventory").get(0);
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, full, "item", item));
        assertEquals(2, ChatCards.available(source, "item", item));
        ObjectNode target = sheet("{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"note\":\"Different\",\"qty\":4}]}");
        ChatCards.transfer(source, target, "item", item);
        assertEquals(2, target.path("inventory").size());
        assertEquals(4, target.path("inventory").get(0).path("qty").asInt());
    }

    @Test
    void onlyUnequippedStockCanTransferAndItArrivesUnequipped() throws Exception {
        ObjectNode source = sheet("""
                {"activeWeapons":[{"name":"Dagger","damage":"d8"}],"carriedWeapons":[{"name":"Dagger","damage":"d8"}],
                 "activeArmor":{"name":"Leather","score":3},"carriedArmor":[]}
                """);
        ObjectNode target = sheet("{}");
        var weapon = source.path("activeWeapons").get(0).deepCopy();
        var armor = source.get("activeArmor").deepCopy();
        assertEquals(1, ChatCards.available(source, "weapon", weapon));
        ChatCards.transfer(source, target, "weapon", weapon);
        assertEquals(1, source.path("activeWeapons").size());
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, target, "weapon", weapon));
        assertEquals(1, source.path("activeWeapons").size());
        assertEquals(1, target.path("carriedWeapons").size());
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, target, "armor", armor));
        assertEquals(armor, source.get("activeArmor"));
        assertFalse(target.has("activeArmor"));
    }

    @Test
    void bulkTransfersAreAllOrNothingAndOffersKeepTheirOwnBudget() throws Exception {
        ObjectNode source = sheet("{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":4}]}");
        ObjectNode target = sheet("{\"inventory\":[{\"name\":\"Potion\",\"type\":\"consumable\",\"qty\":3}]}");
        var item = source.path("inventory").get(0).deepCopy();
        ObjectNode before = source.deepCopy();
        ObjectNode targetBefore = target.deepCopy();
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, target, "item", item, 3));
        assertEquals(before, source);
        assertEquals(targetBefore, target);
        ChatCards.transfer(source, target, "item", item, 2);
        assertEquals(2, ChatCards.available(source, "item", item));
        assertEquals(5, target.path("inventory").get(0).path("qty").asInt());
        ObjectNode card = sheet("{\"cardId\":\"offer\",\"category\":\"item\",\"offerQuantity\":2}");
        card.set("item", item);
        assertEquals(2, ChatCards.remaining(source, card));
        source.putObject("transferClaims").put("offer", 2);
        assertEquals(0, ChatCards.remaining(source, card));
        card.remove("offerQuantity");
        assertEquals(0, ChatCards.remaining(before, card), "Legacy links never grant transfer permission");
    }

    @Test
    void descriptionsMustMatchTheSavedSheetAndNonInventoryCardsCannotTransfer() throws Exception {
        ObjectNode source = sheet("""
                {"features":[{"name":"Feature","source":"Class","text":"Description"}],
                 "loadout":[{"name":"Spell","text":"Spell text","spellcast":"Instinct"}]}
                """);
        var feature = source.path("features").get(0);
        assertEquals(feature, ChatCards.resolve(source, "feature", feature));
        assertEquals(source.path("loadout").get(0), ChatCards.resolve(source, "domain", source.path("loadout").get(0)));
        assertThrows(IllegalArgumentException.class, () -> ChatCards.resolve(source, "feature", sheet("{\"name\":\"Feature\",\"text\":\"Forged\"}")));
        assertThrows(IllegalArgumentException.class, () -> ChatCards.transfer(source, sheet("{}"), "feature", feature));
    }

    @Test
    void existingOffersStillMatchRowsMigratedWithInstanceIds() throws Exception {
        ObjectNode offered = sheet("""
                {"inventory":[{"name":"Potion","type":"consumable","qty":3}],
                 "carriedWeapons":[{"name":"Blade","damage":"d8","trait":"Agility"}],
                 "carriedArmor":[{"name":"Leather","score":3}]}
                """);
        ObjectNode item = ChatCards.identity(offered.path("inventory").get(0));
        ObjectNode weapon = ChatCards.identity(offered.path("carriedWeapons").get(0));
        ObjectNode armor = ChatCards.identity(offered.path("carriedArmor").get(0));
        ObjectNode source = sheet("""
                {"inventory":[{"name":"Potion","type":"consumable","qty":3,"instanceId":"item-4"}],
                 "carriedWeapons":[{"name":"Blade","damage":"d8","trait":"Agility","instanceId":"weapon-2"}],
                 "carriedArmor":[{"name":"Leather","score":3,"instanceId":"armor-3"}]}
                """);
        ObjectNode card = sheet("{\"cardId\":\"offer\",\"category\":\"item\",\"offerQuantity\":2}");
        card.set("item", item);
        assertEquals(3, ChatCards.available(source, "item", item));
        assertEquals(2, ChatCards.remaining(source, card));
        assertEquals(1, ChatCards.available(source, "weapon", weapon));
        assertEquals(1, ChatCards.available(source, "armor", armor));
        assertEquals(item, ChatCards.resolve(source, "item", item), "Shared cards never carry a per-sheet instance ID");
        assertEquals(weapon, ChatCards.resolve(source, "weapon", weapon));
        assertEquals(armor, ChatCards.resolve(source, "armor", armor));

        ObjectNode target = sheet("{}");
        ChatCards.transfer(source, target, "item", item, 2);
        ChatCards.transfer(source, target, "weapon", weapon);
        ChatCards.transfer(source, target, "armor", armor);
        assertEquals(1, source.path("inventory").get(0).path("qty").asInt());
        assertEquals("item-4", source.path("inventory").get(0).path("instanceId").asText());
        assertTrue(source.path("carriedWeapons").isEmpty());
        assertTrue(source.path("carriedArmor").isEmpty());
        assertEquals(2, target.path("inventory").get(0).path("qty").asInt());
        for (String field : List.of("inventory", "carriedWeapons", "carriedArmor"))
            assertFalse(target.path(field).get(0).has("instanceId"), field + " copies get a fresh ID on the receiving sheet");
    }

    @Test
    void identicalItemsWithDifferentInstanceIdsStackAcrossSheets() throws Exception {
        ObjectNode source = sheet("""
                {"inventory":[{"name":"Rope","type":"gear","qty":2,"instanceId":"item-1"},
                  {"name":"Rope","type":"gear","qty":1,"instanceId":"item-5"}]}
                """);
        ObjectNode target = sheet("""
                {"inventory":[{"name":"Rope","type":"gear","qty":1,"instanceId":"item-7"}]}
                """);
        ObjectNode row = (ObjectNode) source.path("inventory").get(0).deepCopy();
        assertEquals(3, ChatCards.available(source, "item", row), "Rows differing only by instance ID are one stock");
        ObjectNode foreign = row.deepCopy().put("instanceId", "item-99");
        assertEquals(3, ChatCards.available(source, "item", foreign));
        ChatCards.transfer(source, target, "item", row, 3);
        assertTrue(source.path("inventory").isEmpty());
        assertEquals(1, target.path("inventory").size());
        assertEquals(4, target.path("inventory").get(0).path("qty").asInt());
        assertEquals("item-7", target.path("inventory").get(0).path("instanceId").asText(), "The receiving row keeps its own ID");
        ObjectNode back = sheet("{\"inventory\":[{\"name\":\"Rope\",\"type\":\"gear\",\"qty\":1,\"instanceId\":\"item-2\"}]}");
        ChatCards.transfer(target, back, "item", target.path("inventory").get(0), 2);
        assertEquals(3, back.path("inventory").get(0).path("qty").asInt());
        assertEquals("item-2", back.path("inventory").get(0).path("instanceId").asText());
        assertEquals(2, target.path("inventory").get(0).path("qty").asInt());
    }
}
