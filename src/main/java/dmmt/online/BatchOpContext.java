package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.AutomationBatch.AncestryChange;
import dmmt.online.AutomationBatch.Borrowing;
import dmmt.online.AutomationBatch.Claim;
import dmmt.online.AutomationBatch.GainedItem;
import dmmt.online.AutomationBatch.Help;
import dmmt.online.AutomationBatch.HostRoll;
import dmmt.online.AutomationBatch.InviterGain;
import dmmt.online.AutomationBatch.LineCorrection;
import dmmt.online.AutomationBatch.NewCountdown;
import dmmt.online.AutomationBatch.PostedRoll;
import dmmt.online.AutomationBatch.RestReroll;
import dmmt.online.AutomationBatch.Run;
import dmmt.online.AutomationBatch.SourceMeta;
import dmmt.online.automation.SourceAutomation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * What a {@link BatchOpHandler} reads and writes while one automation batch is replayed: the batch's request and sheets, the
 * operation being applied with its run, and the batch-wide results the handlers collect for {@link AutomationBatch.Result}.
 */
final class BatchOpContext {
    final JsonNode request;
    final String actorId;
    /** Deep copies of the acting and target sheets, which the handlers change in place. */
    final Map<String, ObjectNode> sheets;
    final PostedRoll posted;
    final Set<String> disabledActors;
    final Function<String, SourceAutomation.V2> rulesOfSource;
    final Claim claim;
    /** The workflow source's key and name. */
    final String sourceKey;
    final String sourceName;
    final Map<String, SourceMeta> sourceMetadata;
    final JsonNode operations;

    /** The GM's Fear after the operations applied so far. */
    int fear;

    /** The operation being applied: its index, its run, the index of the run's first operation. */
    int index;
    Run run;
    int runStart;
    /** Step usage of the run's (source, rule), shared by every run of that rule. */
    Map<JsonNode, Integer> stepUses;
    /** The posted-roll report lines of the operation's run. */
    List<String> runPosted;

    final Set<String> changed = new LinkedHashSet<>();
    /**
     * Effects this batch applied; a replaceSourceEverywhere sweep removes only effects held before the batch, so one batch can
     * apply the caster's effect to several characters (swept once before applying to every target).
     */
    final Set<String> appliedEffects = new HashSet<>();
    final Set<String> stockChanged = new LinkedHashSet<>();
    /** {sheet, row} of inventory rows a consumeItem emptied; they leave the sheet once the whole batch applied. */
    final List<Object[]> emptied = new ArrayList<>();
    final List<String> reports = new ArrayList<>();
    /** Changes of the inviting character's tracks a claim's live sheet applied differently than staged. */
    final List<InviterGain> inviterGains = new ArrayList<>();
    final List<LineCorrection> lineCorrections = new ArrayList<>();
    /** Rolls the batch posts again without some of their dice (repostRoll). */
    final List<ObjectNode> reposted = new ArrayList<>();
    final Map<String, Double> sourceResources = new LinkedHashMap<>();
    final List<NewCountdown> countdowns = new ArrayList<>();
    final List<HostRoll> hostRolls = new ArrayList<>();
    final List<Borrowing> borrowings = new ArrayList<>();
    final List<Help> helps = new ArrayList<>();
    final List<AncestryChange> ancestries = new ArrayList<>();
    final List<GainedItem> gainedItems = new ArrayList<>();
    final List<RestReroll> restRerolls = new ArrayList<>();

    BatchOpContext(JsonNode request, String actorId, Map<String, ObjectNode> sheets, int fear, PostedRoll posted,
                   Set<String> disabledActors, Function<String, SourceAutomation.V2> rulesOfSource, Claim claim,
                   String sourceKey, String sourceName, Map<String, SourceMeta> sourceMetadata, JsonNode operations) {
        this.request = request;
        this.actorId = actorId;
        this.sheets = sheets;
        this.fear = fear;
        this.posted = posted;
        this.disabledActors = disabledActors;
        this.rulesOfSource = rulesOfSource;
        this.claim = claim;
        this.sourceKey = sourceKey;
        this.sourceName = sourceName;
        this.sourceMetadata = sourceMetadata;
        this.operations = operations;
    }

    /** The validated v2 automation of the current run's source, or null when the host does not resolve it. */
    SourceAutomation.V2 runRules() {
        return posted != null ? posted.rulesOf(run.source(), sourceKey)
                : rulesOfSource == null ? null : rulesOfSource.apply(run.source());
    }
}
