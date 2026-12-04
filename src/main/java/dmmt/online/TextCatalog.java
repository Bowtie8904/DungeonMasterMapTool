package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;

/**
 * Task TX2a: the shared player-visible texts file {@code texts.json} at the root of the catalog folder ({@code dmmap-daggerheart}).
 * Mirrors {@code web/src/daggerheart/text-catalog.ts}; the browser reads the same file from {@code GET /api/texts}. Format
 * (docs/DAGGERHEART_DATA.md, "Shared texts"):
 * <pre>{"format": "dmmap-daggerheart-texts", "version": 1, "texts": {"&lt;key&gt;": "&lt;template&gt;", ...}}</pre>
 * Keys are flat dotted names. A template key holds one template with {@code {placeholder}}s ({@code {{}} and {@code }}} are literal
 * braces, as in {@link TextTemplates#format}); a plural key {@code k} is stored as {@code k.one} (for exactly 1) and
 * {@code k.many}; a join key holds a separator used verbatim (may be empty, no placeholders). Every key the code knows
 * ({@link #KEYS}) must be present, no other key may be, and each template may use only its key's placeholders. A malformed file
 * or a missing or malformed key is an error: the host refuses to start hosting, it never falls back to wording in code. Task
 * TX2c: a catalog folder without the file gets a copy of the shipped one when hosting starts ({@link #ensureFile}), and every
 * host phrase is read from {@link #current()}.
 */
public final class TextCatalog {
    public static final String FILE = "texts.json";
    public static final String FORMAT = "dmmap-daggerheart-texts";
    public static final int VERSION = 1;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("[a-z][A-Za-z0-9]*(?:\\.[a-z0-9][A-Za-z0-9]*)*");

    /** How a key's text is stored and used. */
    public enum Kind { TEMPLATE, PLURAL, JOIN }

    /** A key the code reads: its kind and the placeholders its template may use. */
    public record Spec(Kind kind, List<String> placeholders) {
        public Spec {
            placeholders = List.copyOf(placeholders);
        }
    }

    /**
     * The keys the code reads, with their kind and allowed placeholders. Must equal the shared fixture
     * {@code src/test/resources/daggerheart/texts-keys.json} and {@code TEXT_KEYS} in text-catalog.ts (TextCatalogTest and
     * text-catalog.test.ts check both). Task TX2c moves the shared phrasing here.
     */
    public static final Map<String, Spec> KEYS = Map.ofEntries(
            Map.entry("actor.unnamed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.atLeast.entities", new Spec(Kind.PLURAL, List.of("min", "count", "kind"))),
            Map.entry("blocked.atLeast.options", new Spec(Kind.PLURAL, List.of("min", "count"))),
            Map.entry("blocked.atLeast.targets", new Spec(Kind.PLURAL, List.of("min", "count"))),
            Map.entry("blocked.chooseAmount", new Spec(Kind.TEMPLATE, List.of("label", "min", "max"))),
            Map.entry("blocked.chooseOption", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("blocked.chooseTargets", new Spec(Kind.PLURAL, List.of("prompt", "count"))),
            Map.entry("blocked.entityLimit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.exclusiveGroup", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.invalidCost", new Spec(Kind.TEMPLATE, List.of("resource"))),
            Map.entry("blocked.loadoutFixed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.noDiceToRemove", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("blocked.noUses.longRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.noUses.rest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.noUses.scene", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.noUses.session", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.noneLeft", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.notEnough", new Spec(Kind.TEMPLATE, List.of("resource"))),
            Map.entry("blocked.notEnoughAvailable", new Spec(Kind.TEMPLATE, List.of("prompt"))),
            Map.entry("blocked.notEnoughDice", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.notEnoughFree", new Spec(Kind.TEMPLATE, List.of("resource"))),
            Map.entry("blocked.notEnoughGold", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.notEnoughGoldNeeded", new Spec(Kind.PLURAL, List.of("needed"))),
            Map.entry("blocked.notEnoughHope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.notEnoughItems", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("blocked.notEnoughUses", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("blocked.readOnly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.resourceUnavailable", new Spec(Kind.TEMPLATE, List.of("resource"))),
            Map.entry("blocked.restoreUse.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.severityGate", new Spec(Kind.TEMPLATE, List.of("severities"))),
            Map.entry("blocked.severityJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("blocked.summon.perAction", new Spec(Kind.PLURAL, List.of("amount"))),
            Map.entry("blocked.summon.poolSpace", new Spec(Kind.TEMPLATE, List.of("label", "amount", "name"))),
            Map.entry("blocked.summon.total", new Spec(Kind.PLURAL, List.of("amount", "room"))),
            Map.entry("blocked.unavailableCondition", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("blocked.unloaded", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("blocked.vaultEmpty", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("blocked.withPrefix", new Spec(Kind.TEMPLATE, List.of("prefix", "reason"))),
            Map.entry("chat.banner.actionUsed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.damageTaken", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.deathMove", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.helpAlly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.longRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.newSession", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.sceneEnded", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.banner.shortRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.damage.hpMarked", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.damage.word", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.gmName", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.reactionPrompt", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("companion.armoredMarked", new Spec(Kind.TEMPLATE, List.of("option"))),
            Map.entry("companion.armoredMarkedFor", new Spec(Kind.TEMPLATE, List.of("option", "source"))),
            Map.entry("companion.armoredNeedsSlot", new Spec(Kind.TEMPLATE, List.of("option"))),
            Map.entry("companion.notRescued", new Spec(Kind.TEMPLATE, List.of("option", "companion", "dice", "count"))),
            Map.entry("companion.rescued", new Spec(Kind.TEMPLATE, List.of("option", "companion", "dice", "count"))),
            Map.entry("companion.restClear", new Spec(Kind.TEMPLATE, List.of("companion", "amount"))),
            Map.entry("companion.returns", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.stressMarked", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.stressMarkedUnavailable", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.unavailableLongRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.weaponName", new Spec(Kind.TEMPLATE, List.of("companion", "attack"))),
            Map.entry("cost.join", new Spec(Kind.JOIN, List.of())),
            Map.entry("cost.part", new Spec(Kind.TEMPLATE, List.of("amount", "resource"))),
            Map.entry("cost.withCost", new Spec(Kind.TEMPLATE, List.of("text", "cost"))),
            Map.entry("counter.text", new Spec(Kind.TEMPLATE, List.of("uses", "usesMax", "period"))),
            Map.entry("damage.armorMarked", new Spec(Kind.TEMPLATE, List.of("armor", "marked"))),
            Map.entry("damage.endCheckFailed", new Spec(Kind.TEMPLATE, List.of("effect", "problem"))),
            Map.entry("damage.facesJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("damage.gaveFear", new Spec(Kind.TEMPLATE, List.of("source", "amount"))),
            Map.entry("damage.mitigationFaces", new Spec(Kind.TEMPLATE, List.of("label", "dice"))),
            Map.entry("damage.mitigationQuantity", new Spec(Kind.TEMPLATE, List.of("label", "qty"))),
            Map.entry("damage.negated", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.doubleRolled", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.doubledTotal", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.explodeOnce", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.explodeRepeat", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.matched", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("damage.note.matchedLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.maximizedDie", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.maximumOnes", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.note.onesAs", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("damage.note.onesBonus", new Spec(Kind.TEMPLATE, List.of("sides"))),
            Map.entry("damage.note.rerollBelow", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("damage.note.weaponFeature", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.paid", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("damage.severity.major", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.severity.massive", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.severity.minor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.severity.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.severity.severe", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.severityChange", new Spec(Kind.TEMPLATE, List.of("from", "to"))),
            Map.entry("damage.used", new Spec(Kind.TEMPLATE, List.of("text"))),
            Map.entry("death.avoid.noScar", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("death.avoid.scar", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("death.blocked.allPermanent", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.blocked.crossed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.blocked.pending", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.contribution.hopeSpent", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("death.contribution.token", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("death.dialogTitle", new Spec(Kind.TEMPLATE, List.of("actor"))),
            Map.entry("death.lifeWard.unknownCaster", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recovery.applied", new Spec(Kind.TEMPLATE, List.of("hp", "stress"))),
            Map.entry("death.refuse.allMarked", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.bonusMoves", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.bonusUnavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.choose", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.claimed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.failedRisk", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.notRisk", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.overBudget", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.overRecoverable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.pendingRisk", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.unavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.refuse.unconscious", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.reportTitle", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("death.risk.crit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.risk.fear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.risk.hope", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("death.rollLabel", new Spec(Kind.TEMPLATE, List.of("actor", "label"))),
            Map.entry("death.rollSource", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.stateLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.text.avoid", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.text.blaze", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.text.risk", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.title.avoid", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.title.blaze", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.title.risk", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.unconscious.name", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.unconscious.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effect.ended", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("effect.unloaded.name", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("effect.unloaded.reload", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effect.unloaded.text", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("effectCounter.inactive", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effectCounter.value", new Spec(Kind.TEMPLATE, List.of("amount", "dice"))),
            Map.entry("help.announce.actionHope", new Spec(Kind.TEMPLATE, List.of("actor", "ally", "die", "amount"))),
            Map.entry("help.announce.actionNoHope", new Spec(Kind.TEMPLATE, List.of("actor", "ally", "die"))),
            Map.entry("help.announce.spellcastHope", new Spec(Kind.TEMPLATE, List.of("actor", "ally", "die", "amount"))),
            Map.entry("help.announce.spellcastNoHope", new Spec(Kind.TEMPLATE, List.of("actor", "ally", "die"))),
            Map.entry("help.appliedLabel", new Spec(Kind.TEMPLATE, List.of("name", "source"))),
            Map.entry("help.blocked.chooseAlly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.blocked.gone", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.blocked.noHope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.card.die", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("help.card.hopeSpent", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("help.card.noHope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.card.spellcastOnly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.card.standard", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.choice", new Spec(Kind.TEMPLATE, List.of("name", "label", "cost"))),
            Map.entry("help.choiceFree", new Spec(Kind.TEMPLATE, List.of("name", "label"))),
            Map.entry("help.effect.description", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("help.effect.name", new Spec(Kind.TEMPLATE, List.of("actor"))),
            Map.entry("help.effect.text", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("help.evasion.name", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.evasion.text", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("help.experience.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.experience.option", new Spec(Kind.TEMPLATE, List.of("name", "amount"))),
            Map.entry("help.experience.prompt", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.guidance.action", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("help.guidance.spellcast", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("help.helperArmor", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("help.source", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.standardOption", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("notice.couldNotUse", new Spec(Kind.TEMPLATE, List.of("label", "error"))),
            Map.entry("notice.notAvailableNow", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("option.note.automatic", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("option.note.consumes", new Spec(Kind.TEMPLATE, List.of("item", "qty"))),
            Map.entry("option.note.join", new Spec(Kind.JOIN, List.of())),
            Map.entry("option.note.required", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("option.usesLeft", new Spec(Kind.TEMPLATE, List.of("uses", "usesMax"))),
            Map.entry("period.ended", new Spec(Kind.TEMPLATE, List.of("effects"))),
            Map.entry("period.endedJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("period.eventsSkipped.scene", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.eventsSkipped.session", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.longRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.none.scene", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.none.session", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.partsJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("period.reset", new Spec(Kind.TEMPLATE, List.of("label", "amount"))),
            Map.entry("period.rest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.scene", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.session", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.shortRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.subtitle.scene", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.subtitle.session", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("period.tokensCleared", new Spec(Kind.TEMPLATE, List.of("effects"))),
            Map.entry("period.usesRefreshed", new Spec(Kind.PLURAL, List.of("count"))),
            Map.entry("report.ancestry", new Spec(Kind.TEMPLATE, List.of("ancestry", "feature"))),
            Map.entry("report.card.swap", new Spec(Kind.TEMPLATE, List.of("card", "take"))),
            Map.entry("report.card.vault", new Spec(Kind.TEMPLATE, List.of("card"))),
            Map.entry("report.card.vaultPermanent", new Spec(Kind.TEMPLATE, List.of("card"))),
            Map.entry("report.chatRoll", new Spec(Kind.TEMPLATE, List.of("label", "result"))),
            Map.entry("report.clear", new Spec(Kind.TEMPLATE, List.of("amount", "resource"))),
            Map.entry("report.countdown", new Spec(Kind.TEMPLATE, List.of("name", "amount"))),
            Map.entry("report.damageRoll", new Spec(Kind.TEMPLATE, List.of("result"))),
            Map.entry("report.damageRollTyped", new Spec(Kind.TEMPLATE, List.of("damageType", "result"))),
            Map.entry("report.editDice", new Spec(Kind.TEMPLATE, List.of("result"))),
            Map.entry("report.effect.afflicted", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("report.effect.ended", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("report.effect.gained", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("report.effect.left", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("report.effectEndedTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("report.entity.added", new Spec(Kind.TEMPLATE, List.of("name"))),
            Map.entry("report.entity.addedStats", new Spec(Kind.TEMPLATE, List.of("name", "stats"))),
            Map.entry("report.entity.removed", new Spec(Kind.TEMPLATE, List.of("name"))),
            Map.entry("report.entity.stat", new Spec(Kind.TEMPLATE, List.of("stat", "amount"))),
            Map.entry("report.entity.statJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("report.entity.updated", new Spec(Kind.TEMPLATE, List.of("name"))),
            Map.entry("report.entity.updatedStats", new Spec(Kind.TEMPLATE, List.of("name", "stats"))),
            Map.entry("report.fear.clear", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("report.fear.gain", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("report.fear.set", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("report.gain", new Spec(Kind.TEMPLATE, List.of("amount", "resource"))),
            Map.entry("report.grantSlots.hp", new Spec(Kind.PLURAL, List.of("amount"))),
            Map.entry("report.grantSlots.stress", new Spec(Kind.PLURAL, List.of("amount"))),
            Map.entry("report.literal.clear", new Spec(Kind.TEMPLATE, List.of("label", "amount", "resource"))),
            Map.entry("report.literal.gain", new Spec(Kind.TEMPLATE, List.of("label", "amount", "resource"))),
            Map.entry("report.literal.mark", new Spec(Kind.TEMPLATE, List.of("label", "amount", "resource"))),
            Map.entry("report.literal.set", new Spec(Kind.TEMPLATE, List.of("label", "resource", "amount"))),
            Map.entry("report.mark", new Spec(Kind.TEMPLATE, List.of("amount", "resource"))),
            Map.entry("report.mode.entered", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("report.otherActor", new Spec(Kind.TEMPLATE, List.of("actor", "line"))),
            Map.entry("report.permanentHp.lose", new Spec(Kind.PLURAL, List.of("amount"))),
            Map.entry("report.poolUnchanged", new Spec(Kind.TEMPLATE, List.of("label", "amount"))),
            Map.entry("report.refreshUses", new Spec(Kind.PLURAL, List.of("count", "through"))),
            Map.entry("report.restoreUse", new Spec(Kind.TEMPLATE, List.of("actor", "name"))),
            Map.entry("report.roll", new Spec(Kind.TEMPLATE, List.of("label", "result"))),
            Map.entry("report.rollModifier", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("report.rollOutcome.fear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("report.rollOutcome.hope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("report.rollTotal", new Spec(Kind.TEMPLATE, List.of("before", "after"))),
            Map.entry("report.rolledDice", new Spec(Kind.TEMPLATE, List.of("dice", "result"))),
            Map.entry("report.scars.gain", new Spec(Kind.PLURAL, List.of("amount"))),
            Map.entry("report.scars.heal", new Spec(Kind.PLURAL, List.of("amount"))),
            Map.entry("report.set", new Spec(Kind.TEMPLATE, List.of("resource", "amount"))),
            Map.entry("report.sourceLine", new Spec(Kind.TEMPLATE, List.of("source", "line"))),
            Map.entry("report.spend", new Spec(Kind.TEMPLATE, List.of("amount", "resource"))),
            Map.entry("report.spent", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("report.summoned", new Spec(Kind.TEMPLATE, List.of("count", "name", "label"))),
            Map.entry("report.table", new Spec(Kind.TEMPLATE, List.of("result", "text"))),
            Map.entry("report.tableDice", new Spec(Kind.TEMPLATE, List.of("dice", "result", "text"))),
            Map.entry("report.used", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("report.usedLabel", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("rest.blocked.forageCarry", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageItem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageMissing", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageOnce", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.completed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.crafted", new Spec(Kind.TEMPLATE, List.of("source", "item"))),
            Map.entry("rest.forage.choose", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.forage.option", new Spec(Kind.TEMPLATE, List.of("source", "item"))),
            Map.entry("rest.forage.roll", new Spec(Kind.TEMPLATE, List.of("source", "dice", "result"))),
            Map.entry("rest.inventoryAdded", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("rest.lineJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("rest.reroll.cleared", new Spec(Kind.TEMPLATE, List.of("actor", "amount", "resource"))),
            Map.entry("rest.reroll.clearedNone", new Spec(Kind.TEMPLATE, List.of("resource"))),
            Map.entry("rest.reroll.noImprovement", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.report", new Spec(Kind.TEMPLATE, List.of("actor", "dice", "before", "rolled", "kept"))),
            Map.entry("rest.reroll.resource.armor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.resource.hp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.resource.stress", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.ruleLine", new Spec(Kind.TEMPLATE, List.of("title", "lines"))),
            Map.entry("rest.ruleTitle", new Spec(Kind.TEMPLATE, List.of("source", "label"))),
            Map.entry("rest.table.repeat", new Spec(Kind.PLURAL, List.of("source", "dice", "result", "count"))),
            Map.entry("rest.table.result", new Spec(Kind.TEMPLATE, List.of("source", "dice", "result", "text"))),
            Map.entry("roll.blocked.comboDiceLimit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.advantage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.damage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.dice", new Spec(Kind.PLURAL, List.of("dice"))),
            Map.entry("roll.breakdown.disadvantage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.fearDie", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.hopeDie", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.modifier", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.other", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.die.fear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.die.hope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.difficulty.failure", new Spec(Kind.TEMPLATE, List.of("difficulty"))),
            Map.entry("roll.difficulty.success", new Spec(Kind.TEMPLATE, List.of("difficulty"))),
            Map.entry("roll.edit.addedDice", new Spec(Kind.TEMPLATE, List.of("dice", "result"))),
            Map.entry("roll.edit.addedValue", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("roll.edit.die.doubled", new Spec(Kind.TEMPLATE, List.of("index", "before", "after"))),
            Map.entry("roll.edit.die.rerolled", new Spec(Kind.TEMPLATE, List.of("index", "before", "after"))),
            Map.entry("roll.edit.die.set", new Spec(Kind.TEMPLATE, List.of("index", "before", "after"))),
            Map.entry("roll.edit.dieBonus", new Spec(Kind.TEMPLATE, List.of("amount", "die", "before"))),
            Map.entry("roll.edit.extraDieKept", new Spec(Kind.TEMPLATE, List.of("label", "die", "extra", "before"))),
            Map.entry("roll.edit.extraDieReplaced", new Spec(Kind.TEMPLATE, List.of("label", "die", "extra", "before"))),
            Map.entry("roll.edit.outcome.fear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.edit.outcome.hope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.edit.rerolledDuality", new Spec(Kind.TEMPLATE, List.of("die", "before", "after", "result"))),
            Map.entry("roll.edit.swapped", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.note.dice.doubled", new Spec(Kind.TEMPLATE, List.of("before", "after"))),
            Map.entry("roll.note.dice.rerolled", new Spec(Kind.TEMPLATE, List.of("before", "after"))),
            Map.entry("roll.note.dice.set", new Spec(Kind.TEMPLATE, List.of("before", "after"))),
            Map.entry("roll.note.dieBonus", new Spec(Kind.TEMPLATE, List.of("amount", "die", "before"))),
            Map.entry("roll.note.extraDieReplaced", new Spec(Kind.TEMPLATE, List.of("die", "extra", "before"))),
            Map.entry("roll.note.rerolledDuality", new Spec(Kind.TEMPLATE, List.of("die", "before", "after"))),
            Map.entry("roll.outcome.crit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.outcome.fear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.outcome.hope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.reloading.loaded", new Spec(Kind.TEMPLATE, List.of("dice", "result", "weapon"))),
            Map.entry("roll.reloading.name", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.reloading.unloaded", new Spec(Kind.TEMPLATE, List.of("dice", "result", "weapon"))),
            Map.entry("roll.title.dice", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.title.duality", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.title.reaction", new Spec(Kind.TEMPLATE, List.of("title"))),
            Map.entry("roll.title.secret", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.blocked.hostBrawlerRolls", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.blocked.hostMatchingDice", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.blocked.oneCombo", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.armorScore", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("share.badge.consumable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.counted", new Spec(Kind.TEMPLATE, List.of("label", "value"))),
            Map.entry("share.badge.gear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.labelled", new Spec(Kind.TEMPLATE, List.of("label", "value"))),
            Map.entry("share.badge.magic", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.oneHanded", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.physical", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.primary", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.secondary", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.badge.thresholds", new Spec(Kind.TEMPLATE, List.of("major", "severe"))),
            Map.entry("share.badge.twoHanded", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.blocked.entryGone", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.blocked.goldLimit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.blocked.noMore", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.blocked.noRoom", new Spec(Kind.TEMPLATE, List.of("held", "cap", "qty"))),
            Map.entry("share.compendium", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.domainsJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("share.field.level", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.field.recall", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.field.spellcastTrait", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.field.startingEvasion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.field.startingHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("share.field.tier", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.blocked.deathMask", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.blocked.lockedHp", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("sheet.blocked.permanentHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("track.armor", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.companionStress", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.gold", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.hope", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.hp", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.permanentHp", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.scars", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.stress", new Spec(Kind.PLURAL, List.of())));

    /** A texts file that cannot be used, with every problem found. */
    public static final class InvalidTexts extends IllegalStateException {
        private final List<String> problems;

        InvalidTexts(String message, List<String> problems) {
            super(message);
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }
    }

    private final Map<String, String> texts;
    private final Map<String, Spec> keys;
    private final byte[] bytes;

    private TextCatalog(Map<String, String> texts, Map<String, Spec> keys, byte[] bytes) {
        this.texts = Map.copyOf(texts);
        this.keys = Map.copyOf(keys);
        this.bytes = bytes.clone();
    }

    /** The file as read (what {@code GET /api/texts} serves). */
    public byte[] bytes() {
        return bytes.clone();
    }

    /** A template key's text with its placeholders filled. */
    public String text(String key, Map<String, ?> vars) {
        return TextTemplates.format(stored(key, Kind.TEMPLATE, key), vars);
    }

    /** A plural key's text for {@code n} ({@code .one} for exactly 1, {@code .many} otherwise), with its placeholders filled. */
    public String plural(String key, long n, Map<String, ?> vars) {
        return TextTemplates.format(stored(key, Kind.PLURAL, key + (n == 1 ? ".one" : ".many")), vars);
    }

    /** A join key's separator. */
    public String join(String key) {
        return stored(key, Kind.JOIN, key);
    }

    private String stored(String key, Kind kind, String storedKey) {
        Spec spec = keys.get(key);
        if (spec == null || spec.kind() != kind) throw new IllegalArgumentException("Unknown " + kind.name().toLowerCase() + " text key \"" + key + "\"");
        return texts.get(storedKey);
    }

    /** The problems of a texts file against {@code keys}; empty when it is valid. Mirrors {@code textsFileProblems} in TS. */
    public static List<String> problems(JsonNode file, Map<String, Spec> keys) {
        List<String> problems = new ArrayList<>();
        if (!(file instanceof ObjectNode object)) return List.of("must be a JSON object");
        if (!FORMAT.equals(object.path("format").asText(null))) problems.add("format must be \"" + FORMAT + "\"");
        if (!object.path("version").isInt() || object.path("version").asInt() != VERSION) problems.add("version must be " + VERSION);
        JsonNode texts = object.get("texts");
        if (!(texts instanceof ObjectNode values)) {
            problems.add("texts must be an object of keys and texts");
            return problems;
        }
        Map<String, String> expected = new LinkedHashMap<>();
        for (var entry : new java.util.TreeMap<>(keys).entrySet()) {
            String key = entry.getKey();
            if (!KEY.matcher(key).matches()) problems.add("key \"" + key + "\" is not a dotted name");
            if (entry.getValue().kind() == Kind.PLURAL) {
                expected.put(key + ".one", key);
                expected.put(key + ".many", key);
            } else expected.put(key, key);
        }
        Set<String> present = new TreeSet<>();
        values.fieldNames().forEachRemaining(present::add);
        for (String stored : present)
            if (!expected.containsKey(stored)) problems.add("unknown text \"" + stored + "\"");
        for (var entry : expected.entrySet()) {
            String stored = entry.getKey();
            Spec spec = keys.get(entry.getValue());
            JsonNode value = values.get(stored);
            if (value == null) {
                problems.add("missing text \"" + stored + "\"");
                continue;
            }
            if (!value.isTextual()) {
                problems.add("text \"" + stored + "\" must be a string");
                continue;
            }
            if (spec.kind() != Kind.JOIN && value.asText().isBlank()) problems.add("text \"" + stored + "\" must not be empty");
            for (String placeholder : TextTemplates.placeholders(value.asText()))
                if (spec.kind() == Kind.JOIN || !spec.placeholders().contains(placeholder))
                    problems.add("text \"" + stored + "\" uses unknown placeholder {" + placeholder + "}");
        }
        return problems;
    }

    /** Parses and validates a texts file's bytes against {@link #KEYS}; {@code where} names the file in the error. */
    public static TextCatalog parse(byte[] bytes, String where) {
        return parse(bytes, where, KEYS);
    }

    /** {@link #parse(byte[], String)} against other keys (tests). */
    static TextCatalog parse(byte[] bytes, String where, Map<String, Spec> keys) {
        JsonNode file;
        try {
            file = MAPPER.readTree(bytes);
        } catch (IOException e) {
            throw new InvalidTexts("The shared texts file " + where + " is not valid JSON: " + e.getMessage(), List.of("not valid JSON"));
        }
        List<String> problems = problems(file, keys);
        if (!problems.isEmpty())
            throw new InvalidTexts("The shared texts file " + where + " is invalid: " + String.join("; ", problems), problems);
        Map<String, String> texts = new HashMap<>();
        file.path("texts").fields().forEachRemaining(field -> texts.put(field.getKey(), field.getValue().asText()));
        return new TextCatalog(texts, keys, bytes);
    }

    // ---- Task TX2c: the texts in use ----

    /** The classpath copy of the shipped texts file, packaged from {@code dmmap-daggerheart/texts.json} (pom.xml resources). */
    public static final String SHIPPED_RESOURCE = "/daggerheart/" + FILE;
    private static final Logger LOG = Logger.getLogger(TextCatalog.class.getName());
    private static volatile TextCatalog hosting;
    private static TextCatalog shipped;

    /**
     * Task TX2c: the hosting session's texts, read once when hosting starts ({@link #forHosting}) and served unchanged by
     * {@code GET /api/texts}, so every page and the host use the same texts for the whole session; an edit of the file or another
     * catalog folder counts from the next hosting start. Set by OnlineSessionServer.
     */
    public static void useHosting(TextCatalog snapshot) {
        hosting = snapshot;
    }

    /** Ends {@link #useHosting} for {@code snapshot} (hosting stopped); another server's snapshot stays in use. */
    public static void releaseHosting(TextCatalog snapshot) {
        if (hosting == snapshot) hosting = null;
    }

    /**
     * The texts of a hosting session for the catalog folder {@code folder}: its {@code texts.json} (copied from the shipped file
     * first when the folder has none, see {@link #ensureFile}), or the shipped texts without a catalog folder. Throws
     * {@link InvalidTexts} when the folder's file is invalid.
     */
    public static TextCatalog forHosting(Path folder) {
        if (folder == null || !Files.isDirectory(folder)) return shipped();
        ensureFile(folder);
        return load(folder);
    }

    /**
     * The texts every host phrase is read from: the hosting session's snapshot, or the shipped texts when not hosting. Never reads a
     * file per phrase and never falls back to wording in code.
     */
    public static TextCatalog current() {
        TextCatalog snapshot = hosting;
        return snapshot != null ? snapshot : shipped();
    }

    /** {@link #current()}'s template text. */
    public static String sharedText(String key, Map<String, ?> vars) {
        return current().text(key, vars);
    }

    /** {@link #current()}'s template text without placeholders. */
    public static String sharedText(String key) {
        return current().text(key, Map.of());
    }

    /** {@link #current()}'s plural text for {@code n}. */
    public static String sharedPlural(String key, long n, Map<String, ?> vars) {
        return current().plural(key, n, vars);
    }

    /** {@link #current()}'s join separator. */
    public static String sharedJoin(String key) {
        return current().join(key);
    }

    /** The shipped texts file's bytes (the classpath copy). */
    public static byte[] shippedBytes() {
        try (var in = TextCatalog.class.getResourceAsStream(SHIPPED_RESOURCE)) {
            if (in == null) throw new InvalidTexts("The shipped texts file " + SHIPPED_RESOURCE + " is missing from the application.", List.of("missing"));
            return in.readAllBytes();
        } catch (IOException e) {
            throw new InvalidTexts("The shipped texts file " + SHIPPED_RESOURCE + " cannot be read: " + e.getMessage(), List.of("unreadable"));
        }
    }

    /** The shipped texts, parsed once. */
    public static synchronized TextCatalog shipped() {
        if (shipped == null) shipped = parse(shippedBytes(), "(shipped) " + FILE);
        return shipped;
    }

    /**
     * User decision 2026-12-04 (task TX2c): a catalog folder without {@code texts.json} (the working folder or a custom folder
     * chosen in Settings) gets a copy of the shipped file, logged; a file that exists is never replaced, even when it is invalid.
     * Returns true when it copied the file.
     */
    public static boolean ensureFile(Path folder) {
        Path file = folder.resolve(FILE);
        if (Files.exists(file)) return false;
        synchronized (CACHE) {
            if (Files.exists(file)) return false;
            try {
                Files.write(file, shippedBytes(), java.nio.file.StandardOpenOption.CREATE_NEW);
            } catch (java.nio.file.FileAlreadyExistsException e) {
                return false;
            } catch (IOException e) {
                throw new InvalidTexts("The shared texts file " + file.toAbsolutePath().normalize() + " is missing and the shipped one cannot be copied there: "
                        + e.getMessage(), List.of("missing"));
            }
        }
        LOG.info("The catalog folder " + folder.toAbsolutePath().normalize() + " had no " + FILE + "; copied the shipped one there.");
        return true;
    }

    private record Cached(long size, long modified, TextCatalog catalog) { }

    private static final Map<Path, Cached> CACHE = new HashMap<>();

    /**
     * The texts of a catalog folder ({@code <folder>/texts.json}), read once and cached until the file changes. Throws
     * {@link InvalidTexts} naming the file when it is missing or invalid.
     */
    public static TextCatalog load(Path folder) {
        Path file = folder.resolve(FILE).toAbsolutePath().normalize();
        synchronized (CACHE) {
            try {
                if (!Files.isRegularFile(file))
                    throw new InvalidTexts("The shared texts file " + file + " is missing. Every catalog folder needs it; copy "
                            + FILE + " from the shipped dmmap-daggerheart folder.", List.of("missing"));
                BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
                Cached cached = CACHE.get(file);
                if (cached != null && cached.size() == attributes.size() && cached.modified() == attributes.lastModifiedTime().toMillis())
                    return cached.catalog();
                TextCatalog catalog = parse(Files.readAllBytes(file), file.toString());
                CACHE.put(file, new Cached(attributes.size(), attributes.lastModifiedTime().toMillis(), catalog));
                return catalog;
            } catch (IOException e) {
                throw new InvalidTexts("The shared texts file " + file + " cannot be read: " + e.getMessage(), List.of("unreadable"));
            }
        }
    }
}
