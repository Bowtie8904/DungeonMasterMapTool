package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

import static java.util.Map.entry;

/**
 * Checks one automation batch operation and applies it to the batch's sheet copies or results; it rejects the batch by
 * throwing {@link AutomationBatch.Rejection}.
 */
@FunctionalInterface
interface BatchOpHandler {
    void apply(JsonNode op, String type, BatchOpContext c);

    /** The handler of every operation type this host replays, by type. */
    Map<String, BatchOpHandler> HANDLERS = Map.ofEntries(
            entry("spend", BatchResourceOps::changeTrack),
            entry("change", BatchResourceOps::changeTrack),
            entry("changeFear", BatchResourceOps::changeFear),
            entry("use", BatchResourceOps::use),
            entry("consumeItem", BatchResourceOps::consumeItem),
            entry("setState", BatchResourceOps::setState),
            entry("applyEffect", BatchEffectOps::applyOrRemoveEffect),
            entry("removeEffect", BatchEffectOps::applyOrRemoveEffect),
            entry("createEntity", BatchEntityOps::entity),
            entry("updateEntity", BatchEntityOps::entity),
            entry("removeEntity", BatchEntityOps::entity),
            entry("setMode", BatchEntityOps::entity),
            entry("clearMode", BatchEntityOps::entity),
            entry("grant", BatchSheetOps::grant),
            entry("moveCard", BatchSheetOps::moveCard),
            entry("replaceAncestry", BatchSheetOps::replaceAncestry),
            entry("gainItem", BatchSheetOps::gainItem),
            entry("refreshUses", BatchSheetOps::refreshUses),
            entry("restoreUse", BatchSheetOps::restoreUse),
            entry("rerollRestDie", BatchCallerOps::rerollRestDie),
            entry("startCountdown", BatchCallerOps::startCountdown),
            entry("borrowCard", BatchCallerOps::borrowCard),
            entry("hostRoll", BatchCallerOps::hostRoll),
            entry("helpAlly", BatchCallerOps::helpAlly),
            entry("report", BatchRollOps::report),
            entry("rollModifier", BatchPostedRollOps::changePostedRoll),
            entry("rollOutcome", BatchPostedRollOps::changePostedRoll),
            entry("dualityDice", BatchPostedRollOps::changePostedRoll),
            entry("rollReward", BatchPostedRollOps::changePostedRoll),
            entry("editDice", BatchRollOps::editDice),
            entry("repostRoll", BatchPostedRollOps::repost),
            entry("roll", BatchRollOps::roll),
            entry("chatRoll", BatchRollOps::roll),
            entry("damageRoll", BatchRollOps::roll),
            entry("table", BatchRollOps::roll),
            entry("requestRoll", BatchRollOps::roll));
}
