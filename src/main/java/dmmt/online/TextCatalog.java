package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.service.JsonMappers;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Pattern;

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
    private static final ObjectMapper MAPPER = JsonMappers.MAPPER;
    private static final Pattern KEY = Pattern.compile("[a-z][A-Za-z0-9]*(?:\\.[a-z0-9][A-Za-z0-9]*)*");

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
     * text-catalog.test.ts check both).
     *
     * <p>The explicit type witness is required: without it javac's generic inference over ~750 arguments takes minutes.
     */
    public static final Map<String, Spec> KEYS = Map.<String, Spec>ofEntries(
            Map.entry("actor.unnamed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.ancestryAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.ancestryLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.choose", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.chooseAncestry", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.chooseFeature", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.featureAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.featureLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.title.changeShape", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("ancestryChoice.title.skinDeep", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("app.notConnected.edit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("app.notConnected.link", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("chat.roll.breakdown", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.combinedModifiers", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.combinedModifiersDice", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.deathPartsJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("chat.roll.deathResult", new Spec(Kind.TEMPLATE, List.of("hope", "bonus", "budget"))),
            Map.entry("chat.roll.dice", new Spec(Kind.TEMPLATE, List.of("expression", "faces"))),
            Map.entry("chat.roll.doubledBadge", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.doubledTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.facesJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("chat.roll.recoveryResolved", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.result", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.secretNote", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.roll.total", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.changedDice", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.damage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.requested", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.roll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.summary", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.table", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("chat.rolls.typedDamage", new Spec(Kind.TEMPLATE, List.of("type"))),
            Map.entry("chat.whisperTo", new Spec(Kind.TEMPLATE, List.of("recipient"))),
            Map.entry("chat.whisperYou", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.armoredMarked", new Spec(Kind.TEMPLATE, List.of("option"))),
            Map.entry("companion.armoredMarkedFor", new Spec(Kind.TEMPLATE, List.of("option", "source"))),
            Map.entry("companion.armoredNeedsSlot", new Spec(Kind.TEMPLATE, List.of("option"))),
            Map.entry("companion.damageDialog.ariaLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.damageDialog.armored", new Spec(Kind.TEMPLATE, List.of("option"))),
            Map.entry("companion.damageDialog.invalidAmount", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.damageDialog.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.damageDialog.typeLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.notRescued", new Spec(Kind.TEMPLATE, List.of("option", "companion", "dice", "count"))),
            Map.entry("companion.page.available", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.card.attack", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.card.companion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.card.experiences", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.card.together", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.card.training", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.command", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.commandRoll", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.page.create", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.emptyField", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("companion.page.field.animal", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.field.attack", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.field.evasion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.field.experience", new Spec(Kind.TEMPLATE, List.of("number"))),
            Map.entry("companion.page.field.name", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.field.stress", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.noTraining", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.stressPips", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.takeDamage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.together", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.page.trainingCount", new Spec(Kind.TEMPLATE, List.of("count"))),
            Map.entry("companion.page.unavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.rescued", new Spec(Kind.TEMPLATE, List.of("option", "companion", "dice", "count"))),
            Map.entry("companion.restClear", new Spec(Kind.TEMPLATE, List.of("companion", "amount"))),
            Map.entry("companion.returns", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.stressMarked", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.stressMarkedUnavailable", new Spec(Kind.TEMPLATE, List.of("companion"))),
            Map.entry("companion.unavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.unavailableLongRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("companion.weaponName", new Spec(Kind.TEMPLATE, List.of("companion", "attack"))),
            Map.entry("copycat.ariaLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.cardHeader", new Spec(Kind.TEMPLATE, List.of("level", "domain", "type"))),
            Map.entry("copycat.chooseOther", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.copy", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("copycat.from", new Spec(Kind.TEMPLATE, List.of("actor"))),
            Map.entry("copycat.noMatch", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.notInLoadout", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.requires", new Spec(Kind.TEMPLATE, List.of("cost", "hope"))),
            Map.entry("copycat.searchAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.searchPlaceholder", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("copycat.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("cost.join", new Spec(Kind.JOIN, List.of())),
            Map.entry("cost.part", new Spec(Kind.TEMPLATE, List.of("amount", "resource"))),
            Map.entry("cost.withCost", new Spec(Kind.TEMPLATE, List.of("text", "cost"))),
            Map.entry("counter.text", new Spec(Kind.TEMPLATE, List.of("uses", "usesMax", "period"))),
            Map.entry("damage.armorMarked", new Spec(Kind.TEMPLATE, List.of("armor", "marked"))),
            Map.entry("damage.blocked.armorAvoidsAll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.chooseQuantity", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.finalSevere", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.insteadOfArmor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.lastArmor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.lastHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.markingHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.minMarkedHp", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("damage.blocked.noDamageMaintained", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.noHpMaintained", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.notAutomated", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.blocked.requiresArmor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damage.endCheckFailed", new Spec(Kind.TEMPLATE, List.of("effect", "problem"))),
            Map.entry("damage.error.extraDiceLimit", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("damageDialog.amountLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.armorCost", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("damageDialog.armorHint", new Spec(Kind.TEMPLATE, List.of("free", "slots"))),
            Map.entry("damageDialog.armorMarked", new Spec(Kind.PLURAL, List.of("count"))),
            Map.entry("damageDialog.armorSaved", new Spec(Kind.TEMPLATE, List.of("text", "saved"))),
            Map.entry("damageDialog.armorSlotsLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.choiceOption", new Spec(Kind.TEMPLATE, List.of("option"))),
            Map.entry("damageDialog.error.failed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.error.hostFear", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.error.hostZone", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.extraJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("damageDialog.insteadOf", new Spec(Kind.TEMPLATE, List.of("hp"))),
            Map.entry("damageDialog.limits", new Spec(Kind.TEMPLATE, List.of("limits"))),
            Map.entry("damageDialog.markArmorSlot", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.markArmorSlots", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.markHp", new Spec(Kind.TEMPLATE, List.of("hp"))),
            Map.entry("damageDialog.mitigationLegend", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.noFreeArmor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.owned", new Spec(Kind.TEMPLATE, List.of("qty"))),
            Map.entry("damageDialog.partsJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("damageDialog.passive.applied", new Spec(Kind.TEMPLATE, List.of("name", "option"))),
            Map.entry("damageDialog.passive.notApplied", new Spec(Kind.TEMPLATE, List.of("name", "option"))),
            Map.entry("damageDialog.passive.reason", new Spec(Kind.TEMPLATE, List.of("text", "reason"))),
            Map.entry("damageDialog.passive.rolled", new Spec(Kind.TEMPLATE, List.of("text", "faces"))),
            Map.entry("damageDialog.passive.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.pay", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("damageDialog.preview.damage", new Spec(Kind.TEMPLATE, List.of("damage", "severity"))),
            Map.entry("damageDialog.preview.empty", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.preview.reduced", new Spec(Kind.TEMPLATE, List.of("damage", "reduced", "severity"))),
            Map.entry("damageDialog.quantityCost", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("damageDialog.quantityPrompt", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.rolled", new Spec(Kind.TEMPLATE, List.of("faces"))),
            Map.entry("damageDialog.thresholds", new Spec(Kind.TEMPLATE, List.of("major", "severe", "massive"))),
            Map.entry("damageDialog.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.type.magic", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.type.physical", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.usesLeft", new Spec(Kind.TEMPLATE, List.of("left", "max"))),
            Map.entry("damageDialog.v1Recovery.ariaLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.v1Recovery.hope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.v1Recovery.prompt", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.v1Recovery.stress", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("damageDialog.withInfo", new Spec(Kind.TEMPLATE, List.of("text", "info"))),
            Map.entry("death.avoid.noScar", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("death.avoid.scar", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("death.blocked.allPermanent", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.blocked.crossed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.blocked.pending", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.contribution.hopeSpent", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("death.contribution.token", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("death.dialog.ariaLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.bonusHope", new Spec(Kind.TEMPLATE, List.of("text", "amount"))),
            Map.entry("death.dialog.confirm", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.hostNoMove", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.hostNoSupport", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.invalidHope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.loading", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.notAllowed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.publicNote", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.dialog.withReason", new Spec(Kind.TEMPLATE, List.of("text", "reason"))),
            Map.entry("death.dialogTitle", new Spec(Kind.TEMPLATE, List.of("actor"))),
            Map.entry("death.lifeWard.unknownCaster", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recovery.applied", new Spec(Kind.TEMPLATE, List.of("hp", "stress"))),
            Map.entry("death.recoveryDialog.allocated", new Spec(Kind.TEMPLATE, List.of("amount", "budget"))),
            Map.entry("death.recoveryDialog.apply", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.ariaLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.clearAll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.critical", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.inputAria", new Spec(Kind.TEMPLATE, List.of("track"))),
            Map.entry("death.recoveryDialog.invalid", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.noLonger", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.sliderAria", new Spec(Kind.TEMPLATE, List.of("track"))),
            Map.entry("death.recoveryDialog.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.track.hp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("death.recoveryDialog.track.stress", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("demiplane.dialog.actorChanged", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.ancestryAria", new Spec(Kind.TEMPLATE, List.of("feature"))),
            Map.entry("demiplane.dialog.chooseAncestry", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.chooseAncestryFirst", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.firstFeature", new Spec(Kind.TEMPLATE, List.of("feature"))),
            Map.entry("demiplane.dialog.import", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.imported", new Spec(Kind.TEMPLATE, List.of("name", "level"))),
            Map.entry("demiplane.dialog.importedTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.intro", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.issue", new Spec(Kind.TEMPLATE, List.of("issue"))),
            Map.entry("demiplane.dialog.issuesJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("demiplane.dialog.linkAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.linkLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.linkPlaceholder", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.readOnly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.reading", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.reviewTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.saving", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.dialog.secondFeature", new Spec(Kind.TEMPLATE, List.of("feature"))),
            Map.entry("demiplane.dialog.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("demiplane.issue.scars", new Spec(Kind.PLURAL, List.of("count"))),
            Map.entry("dialog.apply", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("dialog.cancel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("dialog.continue", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effect.ended", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("effect.unloaded.name", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("effect.unloaded.reload", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effect.unloaded.text", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("effectCounter.inactive", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effectCounter.value", new Spec(Kind.TEMPLATE, List.of("amount", "dice"))),
            Map.entry("effects.add.button", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.add.namePlaceholder", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.add.textPlaceholder", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.add.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.dismiss.dm", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.dismiss.generatedWeapon", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.dismiss.lockedHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.dismiss.manual", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.dismiss.vitality", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("effects.dismiss.weaponBuff", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("effects.dmUses", new Spec(Kind.TEMPLATE, List.of("remaining", "max"))),
            Map.entry("effects.empty", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.fromEditMode", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.kind.buff", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.kind.debuff", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.line", new Spec(Kind.TEMPLATE, List.of("kind", "until"))),
            Map.entry("effects.lineFrom", new Spec(Kind.TEMPLATE, List.of("kind", "until", "source"))),
            Map.entry("effects.remove", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.subtitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.dm", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.longRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.manual", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.permanent", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.rest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.scene", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.session", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("effects.until.shortRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("formDialog.advantages", new Spec(Kind.TEMPLATE, List.of("advantages"))),
            Map.entry("formDialog.advantagesJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("formDialog.ariaLabel", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("formDialog.baseCategory", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("formDialog.categoryAria", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("formDialog.chooseAdvantages", new Spec(Kind.PLURAL, List.of("count"))),
            Map.entry("formDialog.chooseCategories", new Spec(Kind.PLURAL, List.of("count", "stress"))),
            Map.entry("formDialog.chooseFeatures", new Spec(Kind.PLURAL, List.of("count"))),
            Map.entry("formDialog.evolution", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("formDialog.evolutionTrait", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("formDialog.feature", new Spec(Kind.TEMPLATE, List.of("name", "text"))),
            Map.entry("formDialog.meleeRange", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("formDialog.stats", new Spec(Kind.TEMPLATE, List.of("trait", "bonus", "evasion", "range", "damage"))),
            Map.entry("formDialog.tierOption", new Spec(Kind.TEMPLATE, List.of("tier", "name"))),
            Map.entry("formDialog.traitAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("formDialog.transform", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("help.dialog.allyAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.dialog.allyLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.dialog.chooseAlly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.dialog.featureAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.dialog.featureLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.dialog.go", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("help.dialog.title", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("mancer.advance.card.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.card.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.combo.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.combo.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.evasion.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.evasion.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.experiences.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.experiences.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.hp.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.hp.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.multiclass.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.multiclass.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.proficiency.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.proficiency.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.stress.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.stress.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.subclass.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.subclass.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.traits.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.advance.traits.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.companion.identityHint", new Spec(Kind.PLURAL, List.of("evasion", "stress"))),
            Map.entry("mancer.companion.identityProblem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.companion.identityTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.finish", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.heading", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.loading", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.firstFrom", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.mixedOff", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.mixedOn", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.problemSecond", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.secondFrom", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.ancestry.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.armor.group", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.armor.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.armor.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.armor.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.background.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.background.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.cards.hint", new Spec(Kind.TEMPLATE, List.of("domains"))),
            Map.entry("mancer.step.cards.title", new Spec(Kind.TEMPLATE, List.of("count"))),
            Map.entry("mancer.step.cards.unavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.class.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.class.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.class.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.community.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.community.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.community.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.connections.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.connections.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.element.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.element.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.element.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.experienceBonus.hint", new Spec(Kind.TEMPLATE, List.of("bonus"))),
            Map.entry("mancer.step.experienceBonus.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.experiences.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.experiences.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.identity.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.identity.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.primary.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.primary.hintCombatTraining", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.primary.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.primary.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.review.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.review.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.secondary.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.secondary.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.secondary.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.stances.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.stances.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.subclass.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.subclass.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.subclass.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.classItem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.healthPotion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.healthPotionText", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.potion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.staminaPotion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.staminaPotionText", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.supplies.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.traits.classFallback", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.traits.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.traits.hintSuggested", new Spec(Kind.TEMPLATE, List.of("className"))),
            Map.entry("mancer.step.traits.placed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.traits.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.traits.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.traits.toPlace", new Spec(Kind.TEMPLATE, List.of("values"))),
            Map.entry("mancer.step.traits.useSuggestion", new Spec(Kind.TEMPLATE, List.of("className"))),
            Map.entry("mancer.step.transformation.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.transformation.problem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.step.transformation.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.transformation.apply", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.transformation.heading", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.transformation.hint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.transformation.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("mancer.transformation.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("notice.couldNotUse", new Spec(Kind.TEMPLATE, List.of("label", "error"))),
            Map.entry("notice.featureRemoved", new Spec(Kind.TEMPLATE, List.of("character", "feature", "entry"))),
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
            Map.entry("rest.blocked.alreadyChosen", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageCarry", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageItem", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageMissing", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.forageOnce", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.oneLongMove", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.blocked.shortRestsInRow", new Spec(Kind.TEMPLATE, List.of("amount"))),
            Map.entry("rest.completed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.crafted", new Spec(Kind.TEMPLATE, List.of("source", "item"))),
            Map.entry("rest.error.compendiumUnavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.error.craftedMissing", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.error.tooManyMoves", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.error.uncast", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("rest.forage.choose", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.forage.option", new Spec(Kind.TEMPLATE, List.of("source", "item"))),
            Map.entry("rest.forage.roll", new Spec(Kind.TEMPLATE, List.of("source", "dice", "result"))),
            Map.entry("rest.inventoryAdded", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("rest.lineJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("rest.move.prepare", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.prepareGroup", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.project", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.repair", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.repairAll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.stress", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.stressAll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.tend", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.move.tendAll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.cleared", new Spec(Kind.TEMPLATE, List.of("actor", "amount", "resource"))),
            Map.entry("rest.reroll.clearedNone", new Spec(Kind.TEMPLATE, List.of("resource"))),
            Map.entry("rest.reroll.noImprovement", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.report", new Spec(Kind.TEMPLATE, List.of("actor", "dice", "before", "rolled", "kept"))),
            Map.entry("rest.reroll.resource.armor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.resource.hp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.reroll.resource.stress", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rest.ruleLine", new Spec(Kind.TEMPLATE, List.of("title", "lines"))),
            Map.entry("rest.ruleTitle", new Spec(Kind.TEMPLATE, List.of("source", "label"))),
            Map.entry("rest.slot.additional", new Spec(Kind.TEMPLATE, List.of("move"))),
            Map.entry("rest.slot.extra", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("rest.slot.move", new Spec(Kind.TEMPLATE, List.of("number"))),
            Map.entry("rest.table.repeat", new Spec(Kind.PLURAL, List.of("source", "dice", "result", "count"))),
            Map.entry("rest.table.result", new Spec(Kind.TEMPLATE, List.of("source", "dice", "result", "text"))),
            Map.entry("restDialog.blockedMove", new Spec(Kind.TEMPLATE, List.of("move", "reason"))),
            Map.entry("restDialog.choose", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.error.changed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.error.failed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.error.hostCast", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.error.hostRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.error.notGranted", new Spec(Kind.TEMPLATE, List.of("source"))),
            Map.entry("restDialog.go.long", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.go.short", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.intro.long", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.intro.short", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.longInShort", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.question", new Spec(Kind.TEMPLATE, List.of("prompt", "count"))),
            Map.entry("restDialog.range", new Spec(Kind.TEMPLATE, List.of("min", "max"))),
            Map.entry("restDialog.target.ally", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.target.self", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.title.long", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("restDialog.title.short", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.blocked.comboDiceLimit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.adeptDoubled", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("roll.breakdown.advantage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.companionExperience", new Spec(Kind.TEMPLATE, List.of("name"))),
            Map.entry("roll.breakdown.criticalHit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.damage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.dice", new Spec(Kind.PLURAL, List.of("dice"))),
            Map.entry("roll.breakdown.disadvantage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.disadvantageIgnored", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.disadvantageNotRolled", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.breakdown.experience", new Spec(Kind.TEMPLATE, List.of("name"))),
            Map.entry("roll.breakdown.extraDice", new Spec(Kind.TEMPLATE, List.of("label"))),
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
            Map.entry("roll.error.addDiceLimit", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("roll.error.rerollLimit", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("rollButtons.allyReactionHint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.allyReactionUsed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.damage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.damageTitle", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("rollButtons.deathNotPending", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.openSheetSpell", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.reaction.button", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("rollButtons.reaction.label", new Spec(Kind.TEMPLATE, List.of("actor", "trait"))),
            Map.entry("rollButtons.reaction.notOpened", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.reaction.openSheet", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.reaction.title", new Spec(Kind.TEMPLATE, List.of("trait", "actor"))),
            Map.entry("rollButtons.reward.atMaximum", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.reward.claim", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.reward.critical", new Spec(Kind.TEMPLATE, List.of("hope", "stress"))),
            Map.entry("rollButtons.reward.hope", new Spec(Kind.TEMPLATE, List.of("hope"))),
            Map.entry("rollButtons.rewardsUnavailable", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("rollButtons.section.feature", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.section.other", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.section.result", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.spellDamage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollButtons.triggersUnavailable", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("rollDialog.advantage", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("rollDialog.advantageHelp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.advantageHelpOwn", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("rollDialog.applied", new Spec(Kind.TEMPLATE, List.of("names"))),
            Map.entry("rollDialog.appliedJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("rollDialog.blocked.halfProficiency", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("rollDialog.blocked.noMaximizable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.blocked.oneCombo", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.bonusProblem", new Spec(Kind.TEMPLATE, List.of("label", "problem"))),
            Map.entry("rollDialog.companionExperience", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("rollDialog.costsNotApplied", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("rollDialog.critical", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.damageType.magic", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.damageType.physical", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.damageTypeAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.damageTypeLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.disadvantage", new Spec(Kind.TEMPLATE, List.of("die"))),
            Map.entry("rollDialog.dualityHint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.experience", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("rollDialog.experienceCost", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.experienceCostAdept", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.experienceOption", new Spec(Kind.TEMPLATE, List.of("name", "modifier"))),
            Map.entry("rollDialog.go", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.heading", new Spec(Kind.TEMPLATE, List.of("label", "modifier"))),
            Map.entry("rollDialog.mode.normal", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.mode.reaction", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.noExperience", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.normal", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.notConnected", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.optionsLegend", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.ownAdvantage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.ownAdvantageAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.preview.diceJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("rollDialog.preview.extraDice", new Spec(Kind.TEMPLATE, List.of("modifier", "dice"))),
            Map.entry("rollDialog.preview.modifier", new Spec(Kind.TEMPLATE, List.of("modifier"))),
            Map.entry("rollDialog.rollType", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("rollDialog.rollWith", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("scarsDialog.ariaLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("scarsDialog.heal", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("scarsDialog.label", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("scarsDialog.range", new Spec(Kind.TEMPLATE, List.of("max"))),
            Map.entry("scarsDialog.save", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("scarsDialog.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("scarsDialog.title", new Spec(Kind.TEMPLATE, List.of())),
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
            Map.entry("sheet.badge.armorScore", new Spec(Kind.TEMPLATE, List.of("score"))),
            Map.entry("sheet.badge.hands", new Spec(Kind.TEMPLATE, List.of("hands"))),
            Map.entry("sheet.badge.tier", new Spec(Kind.TEMPLATE, List.of("tier"))),
            Map.entry("sheet.banner.skinDeep.choose", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.skinDeep.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.skinDeep.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.start.create", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.start.import", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.start.or", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.start.text", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.banner.start.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.beastform.drop", new Spec(Kind.TEMPLATE, List.of("form"))),
            Map.entry("sheet.bg.addExperience", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.connection", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.connections", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.connectionsSource", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.description", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.experiences", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.newExperience", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.notes", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.notesPlaceholder", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.otherDetails", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.question", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.questions", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.bg.questionsSource", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.blocked.deathMask", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.blocked.lockedHp", new Spec(Kind.TEMPLATE, List.of("effect"))),
            Map.entry("sheet.blocked.pendingRisk", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.blocked.pendingRiskTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.blocked.permanentHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.alwaysActive", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.alwaysActiveNote", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.copied", new Spec(Kind.TEMPLATE, List.of("actor"))),
            Map.entry("sheet.cards.copiedUnavailable", new Spec(Kind.TEMPLATE, List.of("actor"))),
            Map.entry("sheet.cards.emptySlot", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.levelTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.loadout", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.loadoutCount", new Spec(Kind.TEMPLATE, List.of("count", "max"))),
            Map.entry("sheet.cards.meta", new Spec(Kind.TEMPLATE, List.of("level", "domain", "type"))),
            Map.entry("sheet.cards.moveToVault", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.permanentlyUsed", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.permanentlyUsedTesting", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.permanentlyVaulted", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.recall", new Spec(Kind.TEMPLATE, List.of("recall"))),
            Map.entry("sheet.cards.recallAria", new Spec(Kind.TEMPLATE, List.of("recall"))),
            Map.entry("sheet.cards.recallTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.spellcast", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.spellcastRoll", new Spec(Kind.TEMPLATE, List.of("trait", "name"))),
            Map.entry("sheet.cards.testingCount", new Spec(Kind.TEMPLATE, List.of("count"))),
            Map.entry("sheet.cards.testingLoadout", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.vault", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.cards.vaultInfo", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.character.addTransformation", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.character.features", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.character.transformation", new Spec(Kind.TEMPLATE, List.of("transformation"))),
            Map.entry("sheet.character.transformationTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.dicePool.empty", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.effects.manualSource", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.activeArmor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.activeWeapons", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.attached", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.equip.attack", new Spec(Kind.TEMPLATE, List.of("modifier"))),
            Map.entry("sheet.equip.attackRoll", new Spec(Kind.TEMPLATE, List.of("weapon", "trait"))),
            Map.entry("sheet.equip.attackRollProfile", new Spec(Kind.TEMPLATE, List.of("weapon", "profile", "trait"))),
            Map.entry("sheet.equip.attackTrait", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.burdenIgnored", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.burdenTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.carried", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.column.actions", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.column.feature", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.column.name", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.damage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.detach", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.detachReport", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.equip.detachTitle", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.equip.emptySlot", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.equip", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.hands", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.noArmor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.nothingCarried", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.equip.profileMagic", new Spec(Kind.TEMPLATE, List.of("profile", "trait", "range", "damage"))),
            Map.entry("sheet.equip.profilePhysical", new Spec(Kind.TEMPLATE, List.of("profile", "trait", "range", "damage"))),
            Map.entry("sheet.equip.unequip", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.error.couldNotUse", new Spec(Kind.TEMPLATE, List.of("label", "problem"))),
            Map.entry("sheet.error.damageLinkedEffects", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.error.dice", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.error.helpAlly", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.error.load", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.error.rarity", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.error.resources", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.error.thisAction", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.feature.hopeCost", new Spec(Kind.TEMPLATE, List.of("cost"))),
            Map.entry("sheet.feature.use", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.castFallback", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.class", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.deathMove", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.deathMoveTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.domains", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.helpAlly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.helpAllyTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.heritage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.level", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.longRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.longRestTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.multiclass", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.multiclassDomain", new Spec(Kind.TEMPLATE, List.of("domain"))),
            Map.entry("sheet.header.player", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.proficiency", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.riskPending", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.scars", new Spec(Kind.TEMPLATE, List.of("count"))),
            Map.entry("sheet.header.shortRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.shortRestTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.testing", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.header.tier", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.levelUp.button", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.levelUp.editTesting", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.levelUp.max", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.levelUp.title", new Spec(Kind.TEMPLATE, List.of("level"))),
            Map.entry("sheet.levelUp.unfinished", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.attach", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.attachReport", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.loot.attachTargetEquipped", new Spec(Kind.TEMPLATE, List.of("gear"))),
            Map.entry("sheet.loot.attachTitle", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.loot.attachToArmor", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.loot.attachToArmorPrompt", new Spec(Kind.TEMPLATE, List.of("feature"))),
            Map.entry("sheet.loot.attachToWeapon", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.loot.attachToWeaponPrompt", new Spec(Kind.TEMPLATE, List.of("feature"))),
            Map.entry("sheet.loot.column.item", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.column.quantity", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.column.tools", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.column.usage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.custom.add", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.custom.description", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.custom.name", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.custom.quantity", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.custom.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.custom.type", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.gold", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.goldAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.goldHint", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.inventory", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.noArmorTarget", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.loot.noWeaponTarget", new Spec(Kind.TEMPLATE, List.of("item"))),
            Map.entry("sheet.loot.note", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.loot.traitAttacks", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("sheet.loot.use", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.mini.resourcesAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.card", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.chatRoll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.chatRollPaid", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.deathMove", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.deathOptions", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.helpAlly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.report", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.retry", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.roll", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.rollNotSent", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.notConnected.rollNotSentPaid", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.pips.disableSlots", new Spec(Kind.TEMPLATE, List.of("kind", "slot"))),
            Map.entry("sheet.pips.enableSlots", new Spec(Kind.TEMPLATE, List.of("kind", "slot"))),
            Map.entry("sheet.pips.locked", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.pips.lockedUntilRest", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.pips.permanentHp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.pips.scarred", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.quick.cards", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.quick.empty", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.quick.features", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.quick.items", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.quick.noDescription", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.quick.weapons", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.requestedRoll.damageGone", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.requestedRoll.failed", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("sheet.requestedRoll.rejected", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.requestedRoll.timeout", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.roll.damageFallback", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.roll.rageUp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.roll.weaponDamage", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("sheet.roll.weaponUnequipped", new Spec(Kind.TEMPLATE, List.of("weapon"))),
            Map.entry("sheet.tab.background", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.beastform", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.cards", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.character", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.companion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.effects", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.equipment", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.tab.loot", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.traits.baseAria", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("sheet.traits.markTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.traits.marked", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("sheet.traits.modified", new Spec(Kind.TEMPLATE, List.of("base"))),
            Map.entry("sheet.traits.roll", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("sheet.traits.spellcast", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.traits.title", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.traits.unmarked", new Spec(Kind.TEMPLATE, List.of("trait"))),
            Map.entry("sheet.traitsAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vital.armor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vital.evasion", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vital.hope", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vital.hp", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vital.stress", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.armorSlots", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.companionHope", new Spec(Kind.TEMPLATE, List.of("option", "companion"))),
            Map.entry("sheet.vitals.companionHopeScarred", new Spec(Kind.TEMPLATE, List.of("option", "companion"))),
            Map.entry("sheet.vitals.evasionBaseAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.major", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.majorSource", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("sheet.vitals.minor", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.severe", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.severeSource", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("sheet.vitals.takeDamage", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.thresholds", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.total", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.vitals.totalThresholds", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("sheet.wardDie.destroyed", new Spec(Kind.TEMPLATE, List.of("label", "value"))),
            Map.entry("sheet.wardDie.report", new Spec(Kind.TEMPLATE, List.of("label", "value"))),
            Map.entry("track.armor", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.companionStress", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.gold", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.hope", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.hp", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.permanentHp", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.scars", new Spec(Kind.PLURAL, List.of())),
            Map.entry("track.stress", new Spec(Kind.PLURAL, List.of())),
            Map.entry("v2sheet.allyNotHelped", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.ancestryCatalogFailed", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.checking", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.costsNotApplied", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.couldNotUse", new Spec(Kind.TEMPLATE, List.of("label", "problem"))),
            Map.entry("v2sheet.couldNotUseAfter", new Spec(Kind.TEMPLATE, List.of("label", "problem", "after"))),
            Map.entry("v2sheet.deathMovesNotHere", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.dieNotRerolled", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.error.noAmountInteraction", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.error.noBeastformWeapon", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.error.noChoiceInteraction", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.error.noSpellcastTrait", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.error.refundOperation", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.error.refundSource", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.helpNotHere", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.maximizeAria", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.maximizeLabel", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.maximizeOption", new Spec(Kind.TEMPLATE, List.of("number", "sides"))),
            Map.entry("v2sheet.notApplied", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("v2sheet.prefixPaid", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.prefixPaidPartial", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.problemsJoin", new Spec(Kind.JOIN, List.of())),
            Map.entry("v2sheet.rerollNotSent", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.rerollSheetUnavailable", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.resourceTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.retryButton", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.retryConfirm", new Spec(Kind.TEMPLATE, List.of("title"))),
            Map.entry("v2sheet.rollPosted", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.rollTriggersTitle", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.sourceChanged", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.stoppedAfterPost", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("v2sheet.unavailable.actions", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.unavailable.damageRules", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.unavailable.experienceRefund", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.unavailable.options", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.unavailable.preview", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.unavailable.rollTriggers", new Spec(Kind.TEMPLATE, List.of("problem"))),
            Map.entry("v2sheet.unknownError", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.useDeathDialog", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("v2sheet.useHelpDialog", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("widgets.amount.range", new Spec(Kind.TEMPLATE, List.of("min", "max"))),
            Map.entry("widgets.count.atLeast", new Spec(Kind.TEMPLATE, List.of("min"))),
            Map.entry("widgets.count.exactly", new Spec(Kind.TEMPLATE, List.of("min"))),
            Map.entry("widgets.count.range", new Spec(Kind.TEMPLATE, List.of("min", "max"))),
            Map.entry("widgets.limitedActionsAria", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("widgets.resourceReadOnly", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("widgets.select.count", new Spec(Kind.TEMPLATE, List.of("count"))),
            Map.entry("widgets.select.nothing", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("widgets.selectDice.count", new Spec(Kind.PLURAL, List.of("count"))),
            Map.entry("widgets.stateField.choose", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("widgets.stateField.once", new Spec(Kind.TEMPLATE, List.of("label", "value"))),
            Map.entry("widgets.stateField.whole", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("widgets.stateField.wholeOrBlank", new Spec(Kind.TEMPLATE, List.of("label"))),
            Map.entry("widgets.summon.go", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("widgets.summon.none", new Spec(Kind.TEMPLATE, List.of())),
            Map.entry("widgets.summon.status", new Spec(Kind.TEMPLATE, List.of("sum", "perAction", "held", "total"))));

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
        for (var entry : new TreeMap<>(keys).entrySet()) {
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
     * A catalog folder without {@code texts.json} (the working folder or a custom folder chosen in Settings) gets a copy of the
     * shipped file, which is logged; a file that exists is never replaced, even when it is invalid.
     * Returns true when it copied the file.
     */
    public static boolean ensureFile(Path folder) {
        Path file = folder.resolve(FILE);
        if (Files.exists(file)) return false;
        synchronized (CACHE) {
            if (Files.exists(file)) return false;
            try {
                Files.write(file, shippedBytes(), StandardOpenOption.CREATE_NEW);
            } catch (FileAlreadyExistsException e) {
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
