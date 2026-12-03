package dmmt.online.automation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Character queries of the acting actor, mirroring {@code CharacterQueries} in dispatch.ts/evaluate.ts. Domain counts
 * are case-insensitive. {@link #fromSheet} answers them from a saved sheet the way {@code contextFor} in dispatch.ts
 * does (with {@code hasEffect} from the sheet's effects, as the runtime answers it from the actor snapshot).
 */
public interface SheetQueries {
    boolean hasFeature(String name);

    /** A feature of the sheet's own {@code features} list only: no heritage, companion training or effect-granted feature. */
    boolean hasSheetFeature(String name);

    /** {@code includeProtected == false} ignores DM-managed effects. */
    boolean hasEffect(String key, boolean includeProtected);

    boolean hasCard(String id);

    boolean inLoadout(String id);

    /** {@code kind} is {@code weapons}, {@code armor} or {@code items}; {@code id} is a catalog ID or null for any. */
    boolean equipped(String kind, String id);

    /**
     * Sides of the first damage die of the active weapon in the slot ({@code primary} or {@code secondary}), or 0 when
     * the slot is empty or its damage has no die. Effect replacement weapons count as the active weapons.
     */
    double weaponDie(String slot);

    double loadoutCount(String domain);

    double cardCount(String domain);

    /**
     * Task G3h ({@code hasPool} in dispatch.ts): whether an active source defines the character pool {@code id}, a v1 resource
     * definition or a v2 shared pool ({@link PassiveStatFold#poolKeys}).
     */
    boolean hasPool(String id);

    /** Task I7 ({@code hasEffectTag} in dispatch.ts): whether the sheet holds an effect carrying the tag ({@link #effectTags}). */
    boolean hasEffectTag(String tag);

    /**
     * Task K9 ({@code effectStateOf} in dispatch.ts): the number state {@code state} of the first effect of {@code key} (a v1 effect
     * by its name) the sheet holds: its saved value ({@code automationState.sources["effect:<id>"].state}), else the literal number
     * {@code initial} of the effect's own unconditional passive {@code state} declaration; for a v1 effect, {@code counter.value} as
     * its {@code counter}. Null otherwise.
     */
    Double effectState(String key, String state);

    /** Task K9: {@link #effectState} of a sheet. */
    static Double effectStateOf(JsonNode sheet, String key, String state) {
        JsonNode found = null;
        for (JsonNode effect : sheet.path("effects")) {
            if (!effect.isObject()) continue;
            String own = effect.path("key").isTextual() && !effect.path("key").asText().isEmpty() ? effect.path("key").asText() : null;
            if (own != null ? own.equals(key) : key.equals(effect.path("name").asText(null))) { found = effect; break; }
        }
        if (found == null) return null;
        if (!found.path("key").isTextual() || found.path("key").asText().isEmpty()) {
            JsonNode value = found.path("counter").path("value");
            return "counter".equals(state) && found.path("counter").isObject() && value.isNumber() ? value.doubleValue() : null;
        }
        JsonNode saved = sheet.path("automationState").path("sources").path("effect:" + found.path("id").asText()).path("state").path(state);
        if (saved.isNumber()) return saved.doubleValue();
        for (JsonNode rule : found.path("automation").path("rules")) {
            if (!"passive".equals(rule.path("trigger").path("type").asText(null)) || rule.has("condition")) continue;
            for (JsonNode step : rule.path("steps"))
                if ("state".equals(step.path("type").asText(null)) && state.equals(step.path("id").asText(null))
                        && "number".equals(step.path("valueType").asText(null)))
                    return step.path("initial").isNumber() ? step.path("initial").doubleValue() : null;
        }
        return null;
    }

    /** Task I7: the name of the active weapon in the slot (as {@link #weaponDie} finds it), or null when the slot is empty. */
    String weaponName(String slot);

    /** Task I7: the saved range text of the active weapon in the slot, or null when the slot is empty. */
    String weaponRange(String slot);

    /** Task J2 ({@code companionAvailable} in dispatch.ts): {@link CompanionDeclarations#available}. */
    boolean companionAvailable();

    /** Task J2 ({@code companionTraining} in dispatch.ts): {@link CompanionDeclarations#training}. */
    double companionTraining(String id);

    /**
     * Task L3 ({@code effectParam} in dispatch.ts): the saved binding {@code name} of the first held effect with the key (its
     * {@code key}, or its name without one, as {@link #hasEffect}): a finite number as a {@code Double}, a {@code Boolean} or a
     * {@code String}; null when no such effect is held or it has no scalar value of that name.
     */
    Object effectParam(String key, String name);

    /**
     * Task I7 ({@code effectTags} in evaluate.ts): a v2 instance's stored {@code tags} (none without them); a v1 effect (no
     * {@code key}) of group {@code channel}
     * carries {@code channel} and {@code channel:<element>}, the element read from its name as v1's druid.ts reads it
     * ({@code name.replace('Channeling: ', '')}, first occurrence); any other effect carries none.
     */
    static List<String> effectTags(JsonNode effect) {
        List<String> tags = new ArrayList<>();
        JsonNode own = effect.get("tags");
        if (own != null && own.isArray()) {
            for (JsonNode tag : own) if (tag.isTextual()) tags.add(tag.textValue());
            return tags;
        }
        JsonNode name = effect.get("name");
        JsonNode key = effect.get("key");
        boolean v1 = key == null || !key.isTextual() || key.textValue().isEmpty();
        if (v1 && "channel".equals(effect.path("group").asText(null)) && name != null && name.isTextual()) {
            String text = name.textValue();
            int at = text.indexOf("Channeling: ");
            tags.add("channel");
            tags.add("channel:" + (at < 0 ? text : text.substring(0, at) + text.substring(at + "Channeling: ".length())));
        }
        return tags;
    }

    Pattern DIE = Pattern.compile("\\d*d(\\d+)", Pattern.CASE_INSENSITIVE);

    /**
     * Queries over a saved (browser-normalized) sheet. {@code disabledActors} are the IDs of disabled actors, whose
     * effect-granted features are unavailable ({@code actorAutomationAvailable} in copycat.ts); it must match the set
     * the browser uses (see {@link HostEnv#forSheet}). Malformed rows that the
     * browser code would crash on fail with a {@code value} error.
     */
    static SheetQueries fromSheet(JsonNode sheet, Set<String> disabledActors) {
        Set<String> disabled = Set.copyOf(java.util.Objects.requireNonNull(disabledActors,
                "disabledActors is required: pass the session's disabled actor IDs (empty only when none are disabled)"));
        return new SheetQueries() {
            @Override
            public boolean hasFeature(String name) {
                for (JsonNode feature : activeFeatures(sheet, disabled))
                    if (feature.path("name").isTextual() && feature.path("name").textValue().equals(name)) return true;
                return false;
            }

            @Override
            public boolean hasSheetFeature(String name) {
                for (JsonNode feature : sheet.path("features"))
                    if (feature.path("name").isTextual() && feature.path("name").textValue().equals(name)) return true;
                return false;
            }

            @Override
            public boolean hasEffect(String key, boolean includeProtected) {
                for (JsonNode effect : sheet.path("effects")) {
                    // A DM-managed effect and (task I5) a permanent one are protected, as dispatch.ts marks them.
                    if (!includeProtected && (effect.path("dmManaged").asBoolean(false)
                            || "permanent".equals(effect.path("until").asText()))) continue;
                    JsonNode own = effect.get("key");
                    JsonNode effectKey = own != null && own.isTextual() && !own.textValue().isEmpty() ? own : effect.get("name");
                    if (effectKey != null && effectKey.isTextual() && effectKey.textValue().equals(key)) return true;
                }
                return false;
            }

            @Override
            public boolean hasCard(String id) {
                return catalogMatch(sheet.path("loadout"), id) || catalogMatch(sheet.path("vault"), id);
            }

            @Override
            public boolean inLoadout(String id) {
                return catalogMatch(sheet.path("loadout"), id);
            }

            @Override
            public boolean equipped(String kind, String id) {
                return switch (kind) {
                    case "weapons" -> {
                        for (JsonNode weapon : sheet.path("activeWeapons"))
                            if (id == null || id.equals(catalogId(weapon))) yield true;
                        yield false;
                    }
                    case "armor" -> {
                        JsonNode armor = sheet.get("activeArmor");
                        yield Js.truthy(armor) && (id == null || id.equals(catalogId(armor)));
                    }
                    case "items" -> {
                        for (JsonNode item : sheet.path("inventory"))
                            if (item.path("qty").isNumber() && item.path("qty").doubleValue() > 0
                                    && (id == null || id.equals(catalogId(item)))) yield true;
                        yield false;
                    }
                    default -> throw new IllegalArgumentException("Unknown equipment kind " + kind);
                };
            }

            @Override
            public double weaponDie(String slot) {
                JsonNode weapon = slotWeapon(slot);
                if (weapon == null) return 0;
                JsonNode damage = weapon.get("damage");
                String text = damage == null || damage.isNull() ? "" : text(damage, "activeWeapons[].damage");
                Matcher match = DIE.matcher(text);
                return match.find() ? Double.parseDouble(match.group(1)) : 0;
            }

            /** The first active weapon of the slot, as {@code activeWeapons(c).find(...)} in dispatch.ts. */
            private JsonNode slotWeapon(String slot) {
                for (JsonNode weapon : activeWeapons(sheet))
                    if (text(weapon.get("slot"), "activeWeapons[].slot").toLowerCase(Locale.ROOT).equals(slot)) return weapon;
                return null;
            }

            @Override
            public String weaponName(String slot) {
                JsonNode weapon = slotWeapon(slot);
                return weapon == null ? null : text(weapon.get("name"), "activeWeapons[].name");
            }

            @Override
            public String weaponRange(String slot) {
                JsonNode weapon = slotWeapon(slot);
                return weapon == null ? null : text(weapon.get("range"), "activeWeapons[].range");
            }

            @Override
            public boolean hasEffectTag(String tag) {
                for (JsonNode effect : sheet.path("effects")) if (effectTags(effect).contains(tag)) return true;
                return false;
            }

            @Override
            public Double effectState(String key, String state) {
                return effectStateOf(sheet, key, state);
            }

            @Override
            public boolean companionAvailable() {
                return CompanionDeclarations.available(sheet);
            }

            @Override
            public double companionTraining(String id) {
                return CompanionDeclarations.training(sheet, id);
            }

            @Override
            public Object effectParam(String key, String name) {
                for (JsonNode effect : sheet.path("effects")) {
                    JsonNode own = effect.get("key");
                    JsonNode effectKey = own != null && own.isTextual() && !own.textValue().isEmpty() ? own : effect.get("name");
                    if (effectKey == null || !effectKey.isTextual() || !effectKey.textValue().equals(key)) continue;
                    JsonNode params = effect.get("params");
                    JsonNode value = params != null && params.isObject() ? params.get(name) : null;
                    if (value == null) return null;
                    if (value.isNumber() && Double.isFinite(value.doubleValue())) return value.doubleValue();
                    if (value.isBoolean()) return value.booleanValue();
                    return value.isTextual() ? value.textValue() : null;
                }
                return null;
            }

            @Override
            public double loadoutCount(String domain) {
                return domainCount(sheet.path("loadout"), domain);
            }

            @Override
            public double cardCount(String domain) {
                return domainCount(sheet.path("loadout"), domain) + domainCount(sheet.path("vault"), domain);
            }

            private Set<String> pools;

            @Override
            public boolean hasPool(String id) {
                if (pools == null) pools = new PassiveStatFold(sheet, 0, disabled, null).poolKeys();
                return pools.contains(id);
            }
        };
    }

    /** {@code activeFeatures(c)} plus heritage, as {@code hasFeature} in engine.ts reads them. */
    private static List<JsonNode> activeFeatures(JsonNode sheet, Set<String> disabled) {
        List<JsonNode> features = new ArrayList<>();
        sheet.path("features").forEach(features::add);
        // Task J2: the companion rules of the first feature declaring them, v1 or v2 (CompanionDeclarations).
        JsonNode rules = CompanionDeclarations.rules(sheet);
        if (rules != null) {
            JsonNode companion = sheet.get("companion");
            for (JsonNode option : rules.path("options")) {
                if (!Js.truthy(companion)) continue;
                for (JsonNode training : companion.path("training")) {
                    if (strictEquals(training.get("id"), option.get("id"))) {
                        features.add(option);
                        break;
                    }
                }
            }
        }
        for (JsonNode effect : sheet.path("effects")) {
            JsonNode source = effect.get("sourceActorId");
            if (Js.truthy(source) && source.isTextual() && disabled.contains(source.textValue())) continue;
            effect.path("features").forEach(features::add);
        }
        sheet.path("heritage").forEach(features::add);
        return features;
    }

    /** JavaScript {@code ===} between two JSON fields; null stands for {@code undefined}. */
    private static boolean strictEquals(JsonNode a, JsonNode b) {
        if (a == null || b == null) return a == b;
        if (a.isNumber() && b.isNumber()) return a.doubleValue() == b.doubleValue();
        if (a.isContainerNode() || b.isContainerNode() || a.getNodeType() != b.getNodeType()) return false;
        return a.equals(b);
    }

    /** {@code activeWeapons(c)}: the first effect replacement weapon, otherwise the active weapons. */
    private static List<JsonNode> activeWeapons(JsonNode sheet) {
        for (JsonNode effect : sheet.path("effects"))
            if (Js.truthy(effect.get("weapon"))) return List.of(effect.get("weapon"));
        List<JsonNode> weapons = new ArrayList<>();
        sheet.path("activeWeapons").forEach(weapons::add);
        return weapons;
    }

    private static String catalogId(JsonNode row) {
        JsonNode id = row.path("catalog").get("id");
        return id != null && id.isTextual() ? id.textValue() : null;
    }

    private static boolean catalogMatch(JsonNode rows, String id) {
        for (JsonNode row : rows) if (id.equals(catalogId(row))) return true;
        return false;
    }

    private static double domainCount(JsonNode cards, String domain) {
        String wanted = domain.toLowerCase(Locale.ROOT);
        int count = 0;
        for (JsonNode card : cards)
            if (text(card.get("domain"), "domain card domain").toLowerCase(Locale.ROOT).equals(wanted)) count++;
        return count;
    }

    /** A required sheet string; anything else fails visibly. */
    static String text(JsonNode node, String where) {
        if (node == null || !node.isTextual()) throw new EvaluationException("value", "Sheet field " + where + " must be a string");
        return node.textValue();
    }

    /** The {@code character} root of a saved sheet ({@code character} in dispatch.ts {@code contextFor}). */
    static HostValues.Fields characterOf(JsonNode sheet) {
        List<Object> ancestries = new ArrayList<>();
        for (String part : text(sheet.get("ancestry"), "ancestry").split(Pattern.quote(" / "), -1))
            if (!part.isEmpty()) ancestries.add(part);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("class", text(sheet.get("className"), "className"));
        out.put("subclass", text(sheet.get("subclass"), "subclass"));
        out.put("ancestries", List.copyOf(ancestries));
        out.put("community", text(sheet.get("community"), "community"));
        // Task I6: the ancestry text (a mixed "A / B") and the one ancestry feature the character keeps, absent while it keeps all.
        out.put("ancestry", text(sheet.get("ancestry"), "ancestry"));
        JsonNode feature = sheet.get("ancestryFeature");
        out.put("ancestryFeature", feature == null || feature.isNull() ? HostValues.Opt.ABSENT : HostValues.Opt.of(text(feature, "ancestryFeature")));
        return HostValues.record(out);
    }
}
