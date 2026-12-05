package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.automation.SourceAutomation;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static dmmt.online.AutomationBatch.*;
import static dmmt.online.BatchChecks.*;
import static dmmt.online.BatchRollOps.*;
import static dmmt.online.BatchResourceOps.*;

/**
 * Checks the sources an automation batch declares (its {@code sources} snapshot) against the acting sheet, or against
 * the claimed benefit of a claim batch.
 */
final class BatchSources {
    private BatchSources() { }

    private static final Set<String> SOURCE_KINDS = Set.of("feature", "heritage", "card", "spell", "borrowed",
            "weapon", "armor", "item", "training", "effect", "effectFeature");

    private static final Set<String> CLAIM_OPERATIONS = Set.of("spend", "change", "applyEffect", "removeEffect", "report", "roll");

    /**
     * The source declaration of a claim batch: exactly the workflow source, the inviting character's source as the
     * report stored it (kind and name). The claimant holds no state of it, so its expected record is null and nothing of it is
     * written.
     */
    static Map<String, SourceMeta> claimSources(JsonNode sources, Claim claim, String workflowSource, String ruleId, String actorId) {
        if (!sources.isObject() || sources.size() != 1 || !sources.has(workflowSource))
            reject(400, "A claim declares only the source of the claimed benefit.", actorId);
        ObjectNode declaration = object(sources.path(workflowSource), "source declaration");
        closed(declaration, Set.of("expected", "kind", "name"), Set.of("expected", "kind", "name"));
        String kind = oneOf(declaration.path("kind"), "source kind", SOURCE_KINDS, actorId);
        String name = text(declaration.path("name"), "source name", 1, 1024);
        if (!declaration.path("expected").isNull()) reject(400, "A claim does not change the state of the claimed benefit's source.", actorId);
        if (!kind.equals(claim.kind()) || !name.equals(claim.name()))
            reject(400, "The declared source does not match the claimed benefit's source.", actorId);
        boolean found = false;
        for (SourceAutomation.Rule rule : claim.rules().rules())
            if (rule.id().equals(ruleId) && "claim".equals(rule.triggerType())) found = true;
        if (!found) reject(403, "That benefit is not a claim of its source.", actorId);
        Map<String, SourceMeta> metadata = new LinkedHashMap<>();
        metadata.put(workflowSource, new SourceMeta(kind, name));
        return metadata;
    }

    /**
     * A claim batch runs one claim rule for the claimant: it changes only the claimant's own core tracks and effects
     * (the operations a claim rule's steps produce), names no roll in chat and has no other runs.
     */
    static void checkClaimOperations(JsonNode request, JsonNode operations, String actorId, String sourceActorId) {
        if (request.has("roll") || request.has("runs")) reject(400, "A claim runs only the claimed benefit.", actorId);
        for (JsonNode op : operations) {
            String type = op.path("type").asText("");
            if (!CLAIM_OPERATIONS.contains(type)) reject(400, "A claim cannot run \"" + type + "\".", actorId);
            if (type.equals("spend") || type.equals("change")) {
                JsonNode ref = op.path("resource").path("resource");
                boolean own = ref.has("track") && actorId.equals(ref.path("actor").asText());
                // A claim's change may also mark or gain a track of the character that posted the report.
                String operation = op.path("operation").asText("");
                boolean inviter = type.equals("change") && ref.has("track") && !actorId.equals(sourceActorId)
                        && sourceActorId.equals(ref.path("actor").asText()) && CLAIM_SOURCE_TRACKS.contains(ref.path("track").asText())
                        && (operation.equals("mark") || operation.equals("gain"));
                if (!own && !inviter)
                    reject(403, "A claim changes only the claimant's own tracks, and marks hp, stress or armor and gains hope of the inviting character.", actorId);
            }
            if ((type.equals("applyEffect") || type.equals("removeEffect")) && !actorId.equals(op.path("holder").asText()))
                reject(403, "A claim changes only the claimant's own effects.", actorId);
        }
    }

    static Map<String, SourceMeta> validateSources(JsonNode sources, ObjectNode acting, String workflowSource, String actorId,
                                                   CatalogSpells catalogSpells) {
        if (!sources.isObject()) reject(400, "Automation batch sources must be an object.", actorId);
        JsonNode savedState = acting.path("automationState");
        if (savedState.isObject() && savedState.path("version").asInt(-1) != 1)
            reject(400, "The saved automation state uses an unsupported version. Update the character sheet before retrying.", actorId);
        if (savedState.isObject() && savedState.has("sources") && !savedState.path("sources").isObject())
            reject(400, "The saved automation source map is invalid.", actorId);
        JsonNode savedSources = savedState.path("sources");
        Iterator<Map.Entry<String, JsonNode>> fields = sources.fields();
        Map<String, SourceMeta> metadata = new LinkedHashMap<>();
        int count = 0;
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (++count > 1000) reject(413, "Automation batch touches more than 1000 sources.", actorId);
            String key = entry.getKey();
            if (key.isBlank() || key.length() > 300) reject(400, "Invalid source key.", actorId);
            ObjectNode declaration = object(entry.getValue(), "source declaration");
            closed(declaration, Set.of("expected", "kind", "name"), Set.of("expected", "kind", "name"));
            String kind = oneOf(declaration.path("kind"), "source kind", SOURCE_KINDS, actorId);
            String name = text(declaration.path("name"), "source name", 0, 1024);
            validateSourceOwnerForDeclaration(acting, key, kind, name, actorId, true, catalogSpells);
            metadata.put(key, new SourceMeta(kind, name));
            JsonNode expected = declaration.path("expected");
            JsonNode current = savedSources.path(key);
            if (expected.isNull() ? !current.isMissingNode() : !expected.equals(current))
                reject(409, "The automation source \"" + name + "\" changed while this workflow was running. Reopen the action and try again.", actorId);
            if (key.equals(workflowSource) && name.isBlank())
                reject(400, "The workflow source name cannot be blank.", actorId);
        }
        if (!metadata.containsKey(workflowSource))
            reject(400, "The workflow source is missing from the source snapshot.", actorId);
        return metadata;
    }

    /**
     * Checks that a source key names a row of the sheet, of the declared kind and name. `nestedNames` also compares the name of
     * a nested source (a spell, a borrowed card, an effect feature) with the sheet: declarations do; writes, which only know
     * the root row's name, rely on that declaration and check the owner and kind only.
     */
    static void validateSourceOwnerForDeclaration(ObjectNode sheet, String key, String kind, String name, String actorId,
                                                  boolean nestedNames, CatalogSpells catalogSpells) {
        String root = key.split("/", 2)[0];
        if (key.startsWith("effect:")) {
            String id = key.substring("effect:".length()).split("/", 2)[0];
            boolean present = false;
            for (JsonNode effect : sheet.path("effects"))
                if (id.equals(effect.path("id").asText())) {
                    present = true;
                    if (key.equals("effect:" + id) && !name.equals(effect.path("name").asText()))
                        reject(400, "The declared source name does not match the character sheet.", actorId);
                    // An effect-granted feature is named by the sheet, never by the client.
                    var feature = Pattern.compile(Pattern.quote("effect:" + id) + "/feature:([0-9]{1,3})").matcher(key);
                    if (nestedNames && feature.matches()) {
                        JsonNode row = effect.path("features").path(Integer.parseInt(feature.group(1)));
                        if (!row.isObject()) reject(400, "The automation effect feature is no longer on the character sheet.", actorId);
                        if (!name.equals(row.path("name").asText()))
                            reject(400, "The declared source name does not match the character sheet.", actorId);
                    }
                    break;
                }
            if (!present) reject(400, "The automation effect source is no longer on the character sheet.", actorId);
            if (!Set.of("effect", "effectFeature").contains(kind))
                reject(400, "The declared source kind does not match the character sheet.", actorId);
            return;
        }
        ObjectNode row = findRow(sheet, root);
        if (row == null)
            reject(400, "The automation source is not owned by the acting character.", actorId);
        if (key.equals(root)) {
            String expectedKind = rowKind(sheet, root);
            if (!kind.equals(expectedKind) || !name.equals(row.path("name").asText()))
                reject(400, "The declared source does not match the character sheet.", actorId);
        } else if (key.contains("/spell:") && !kind.equals("spell")
                || key.endsWith("/borrowed") && !kind.equals("borrowed")
                || key.contains("/training:") && !kind.equals("training")
                || key.contains("/feature:") && !kind.equals("effectFeature"))
            reject(400, "The declared source kind does not match the character sheet.", actorId);
        if (!key.equals(root) && !key.matches(Pattern.quote(root)
                + "(?:/spell:[^/]{1,240}|/borrowed|/training:[A-Za-z0-9_-]{1,128}|/feature:[0-9]{1,3})+"))
            reject(400, "Invalid nested automation source key.", actorId);
        if (nestedNames && !key.equals(root)) {
            // A nested source (a spell, a borrowed card) is named by the sheet row it reaches, never by the client.
            JsonNode owner = row;
            String nested = key.substring(root.length());
            var segments = Pattern.compile("/(spell:[^/]{1,240}|borrowed|training:[A-Za-z0-9_-]{1,128}|feature:[0-9]{1,3})")
                    .matcher(nested);
            while (owner != null && segments.find()) {
                String segment = segments.group(1);
                if (segment.equals("borrowed")) owner = owner.path("borrowedCard").path("card");
                else if (segment.startsWith("spell:")) {
                    // A stored card may lack its spells (a legacy unlinked card gets them from the catalog on load). Exactly as
                    // the host reads such a spell's rules (batchSourceRules), an unstored spell is accepted only directly under
                    // a domain card row, by the name in its key, when the catalog indexes that card's spell.
                    String spell = segment.substring("spell:".length());
                    JsonNode found = null;
                    for (JsonNode candidate : owner.path("spells")) if (spell.equals(candidate.path("name").asText())) found = candidate;
                    if (found == null) {
                        boolean direct = segments.start() == 0 && segments.end() == nested.length() && "card".equals(rowKind(sheet, root));
                        if (!direct || !catalogSpells.indexes(row.path("name").asText(), spell))
                            reject(400, "The automation spell source is no longer on the character sheet.", actorId);
                        if (!name.equals(spell)) reject(400, "The declared source name does not match the character sheet.", actorId);
                        return;
                    }
                    owner = found;
                } else owner = null; // Companion training and other nested forms are named by rules outside the row.
                if (owner != null && !owner.isObject())
                    reject(400, "The automation source is no longer on the character sheet.", actorId);
            }
            if (owner != null && !name.equals(owner.path("name").asText()))
                reject(400, "The declared source name does not match the character sheet.", actorId);
        }
    }

    static void validateSourceOwner(Map<String, ObjectNode> sheets, String key,
                                    Map<String, SourceMeta> metadata, String actorId) {
        if (!metadata.containsKey(key)) reject(400, "The operation references a source missing from the batch snapshot.", actorId);
        sheetForSource(sheets, key, actorId);
    }
}
