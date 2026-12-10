package dmmt.online;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.online.text.TextCatalog;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dice roll presets: custom chat commands ({@code /forage}) that throw a set of dice, optionally printing words on their sides
 * and reporting the result as a sentence (docs/ONLINE_PLAY.md, "Dice presets"). This class is the model: reading and checking
 * a preset, and turning a typed command with its arguments into dice ({@link #resolve}) and a card ({@link Resolved#card}).
 * The web client mirrors the checks in {@code web/src/dice-presets/model.ts}; both use the {@code dicePresets.*} texts.
 *
 * <p>A preset has numbered arguments ({@code {1}}, {@code {2}}, ...) with defaults; die rows, each a group of identical dice
 * whose count is a number or an argument and whose sides are numbers or texts (which may use the arguments); and an optional
 * report text that may use the arguments and the rows by name ({@code {find}}).
 */
final class DicePresets {
    static final int MAX_PRESETS = 200, MAX_ARGUMENTS = 9, MAX_ROWS = 12, MAX_DICE = 20;
    static final int MAX_COMMAND = 24, MAX_NAME = 40, MAX_ARGUMENT_NAME = 24, MAX_VALUE = 48, MAX_FACE = 48, MAX_ROW_NAME = 24;
    static final int MAX_REPORT = 300, MAX_PRINTED = 64;
    /** The die sizes a preset may roll: the tray's dice. */
    static final List<Integer> SIDES = List.of(2, 4, 6, 8, 10, 12, 20);
    /** The chat's own commands (player and DM chat), which a preset may not take. */
    static final Set<String> BUILT_IN = Set.of("r", "roll", "sr", "secret", "em", "gold", "group", "reaction");
    /** The DM's owner id. */
    static final String DM = "dm";
    private static final Pattern COMMAND = Pattern.compile("[a-z0-9_-]{1,24}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]*)}");
    private static final Pattern ARGUMENT = Pattern.compile("[1-9]");
    private static final Pattern WHOLE = Pattern.compile("\\d{1,2}");

    private DicePresets() {
    }

    record Argument(String name, String fallback) {
    }

    /**
     * A die row: {@code count} dice (or as many as argument {@code countArgument}, 1-based, says) of {@code sides} sides;
     * {@code faces} (one per side, may use arguments, a blank side prints its number) or null for plain numbers.
     * {@code items} marks the sides that are an item (a weapon, armor, item or consumable named by the side's text, which
     * uses no arguments); null when no side is one.
     */
    record Row(String name, int count, int countArgument, int sides, List<String> faces, List<Boolean> items) {
        boolean item(int side) {
            return items != null && side >= 0 && side < items.size() && items.get(side);
        }
    }

    record Preset(String command, String name, String owner, List<Argument> arguments, List<Row> rows, String report) {
        ObjectNode toJson() {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            out.put("command", command).put("name", name).put("owner", owner);
            ArrayNode args = out.putArray("arguments");
            for (Argument argument : arguments) args.addObject().put("name", argument.name()).put("default", argument.fallback());
            ArrayNode dice = out.putArray("dice");
            for (Row row : rows) {
                ObjectNode die = dice.addObject().put("name", row.name());
                if (row.countArgument() > 0) die.put("count", "{" + row.countArgument() + "}");
                else die.put("count", row.count());
                die.put("sides", row.sides());
                if (row.faces() != null) {
                    ArrayNode faces = die.putArray("faces");
                    for (int side = 0; side < row.faces().size(); side++) {
                        if (row.item(side)) faces.addObject().put("item", row.faces().get(side));
                        else faces.add(row.faces().get(side));
                    }
                }
            }
            if (report != null) out.put("report", report);
            return out;
        }

        /** This preset with another owner. */
        Preset ownedBy(String id) {
            return new Preset(command, name, id, arguments, rows, report);
        }
    }

    /**
     * The preset a new campaign's file starts with: {@code /coin}, a d2 printing its two arguments (Heads and Tails by default) and
     * reporting the side that came up. Its texts are {@code dicePresets.coin.*}; the file keeps them as they were written.
     */
    static Preset coin() {
        String row = TextCatalog.sharedText("dicePresets.coin.row");
        String report = TextCatalog.sharedText("dicePresets.coin.report", Map.of("row", "{" + row.toLowerCase(Locale.ROOT) + "}"));
        return new Preset("coin", TextCatalog.sharedText("dicePresets.coin.name"), DM,
                List.of(new Argument(TextCatalog.sharedText("dicePresets.coin.heads"), "Heads"),
                        new Argument(TextCatalog.sharedText("dicePresets.coin.tails"), "Tails")),
                List.of(new Row(row, 1, 0, 2, List.of("{1}", "{2}"), null)), report);
    }

    static Preset coins() {
        String row = TextCatalog.sharedText("dicePresets.coin.row");
        String report = TextCatalog.sharedText("dicePresets.coin.report", Map.of("row", "{" + row.toLowerCase(Locale.ROOT) + "}"));
        return new Preset("coins", TextCatalog.sharedText("dicePresets.coin.name"), DM,
                          List.of(new Argument(TextCatalog.sharedText("dicePresets.coins.quantity"), "2"),
                                  new Argument(TextCatalog.sharedText("dicePresets.coin.heads"), "Heads"),
                                  new Argument(TextCatalog.sharedText("dicePresets.coin.tails"), "Tails")),
                          List.of(new Row(row, 0, 1, 2, List.of("{2}", "{3}"), null)), report);
    }

    private static IllegalArgumentException problem(String key) {
        return new IllegalArgumentException(TextCatalog.sharedText(key));
    }

    private static IllegalArgumentException problem(String key, Map<String, ?> vars) {
        return new IllegalArgumentException(TextCatalog.sharedText(key, vars));
    }

    private static String text(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    /** A command as typed or stored, lower case, or null when it is not one. */
    static String command(String text) {
        String command = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        return COMMAND.matcher(command).matches() ? command : null;
    }

    /**
     * Reads and checks one preset ({@code owner} replaces the stored one unless null). Placeholders, die sizes, counts and
     * lengths are checked; the command's clash with other presets is not (see {@link #checkCommand}).
     *
     * @throws IllegalArgumentException with the {@code dicePresets.error.*} text of the first problem
     */
    static Preset parse(JsonNode json, String owner) {
        if (json == null || !json.isObject()) throw problem("dicePresets.error.name");
        String command = command(text(json.get("command")));
        if (command == null) throw problem("dicePresets.error.command");
        if (BUILT_IN.contains(command)) throw problem("dicePresets.error.commandBuiltIn", Map.of("command", command));
        String name = text(json.get("name"));
        name = name == null ? "" : name.strip();
        if (name.isEmpty() || name.length() > MAX_NAME) throw problem("dicePresets.error.name");
        String storedOwner = text(json.get("owner"));
        String ownerId = owner != null ? owner : storedOwner == null || storedOwner.isBlank() ? DM : storedOwner;
        List<Argument> arguments = arguments(json.get("arguments"));
        List<Row> rows = rows(json.get("dice"), arguments.size());
        String report = text(json.get("report"));
        report = report == null || report.isBlank() ? null : report.strip();
        if (report != null && report.length() > MAX_REPORT) throw problem("dicePresets.error.reportLength");
        if (report != null) checkReport(report, arguments.size(), rows);
        int dice = 0;
        for (Row row : rows) {
            int count = row.countArgument() > 0 ? defaultCount(arguments.get(row.countArgument() - 1), row.countArgument()) : row.count();
            dice += count;
        }
        if (dice > MAX_DICE) throw problem("dicePresets.error.tooManyDice");
        return new Preset(command, name, ownerId, arguments, rows, report);
    }

    private static List<Argument> arguments(JsonNode json) {
        List<Argument> out = new ArrayList<>();
        if (json == null || json.isNull()) return out;
        if (!json.isArray()) throw problem("dicePresets.error.argumentName");
        if (json.size() > MAX_ARGUMENTS) throw problem("dicePresets.error.tooManyArguments");
        for (JsonNode argument : json) {
            String name = text(argument.get("name"));
            name = name == null ? "" : name.strip();
            if (name.isEmpty() || name.length() > MAX_ARGUMENT_NAME) throw problem("dicePresets.error.argumentName");
            JsonNode fallbackNode = argument.get("default");
            String fallback = fallbackNode == null || fallbackNode.isNull() ? ""
                    : fallbackNode.isNumber() ? fallbackNode.asText() : text(fallbackNode);
            if (fallback == null || fallback.strip().length() > MAX_VALUE) throw problem("dicePresets.error.argumentDefault");
            out.add(new Argument(name, fallback.strip()));
        }
        return out;
    }

    private static List<Row> rows(JsonNode json, int argumentCount) {
        if (json == null || !json.isArray() || json.isEmpty()) throw problem("dicePresets.error.noDice");
        if (json.size() > MAX_ROWS) throw problem("dicePresets.error.tooManyDice");
        List<Row> rows = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (JsonNode die : json) {
            String name = text(die.get("name"));
            name = name == null ? "" : name.strip();
            if (name.isEmpty() || name.length() > MAX_ROW_NAME || name.contains("{") || name.contains("}")
                    || !names.add(name.toLowerCase(Locale.ROOT)))
                throw problem("dicePresets.error.rowName");
            int sides = die.path("sides").isIntegralNumber() ? die.path("sides").asInt() : -1;
            if (!SIDES.contains(sides)) throw problem("dicePresets.error.sides");
            JsonNode countNode = die.get("count");
            int count = 0, countArgument = 0;
            if (countNode == null || countNode.isNull()) count = 1;
            else if (countNode.isIntegralNumber()) count = countNode.asInt();
            else if (countNode.isTextual()) {
                Matcher matcher = PLACEHOLDER.matcher(countNode.asText().strip());
                if (!matcher.matches()) throw problem("dicePresets.error.count");
                countArgument = argumentIndex(matcher.group(1), argumentCount, countNode.asText().strip());
            } else throw problem("dicePresets.error.count");
            if (countArgument == 0 && (count < 1 || count > MAX_DICE)) throw problem("dicePresets.error.count");
            Faces faces = faces(die.get("faces"), sides, argumentCount);
            rows.add(new Row(name, countArgument == 0 ? count : 0, countArgument, sides, faces == null ? null : faces.texts(),
                    faces == null ? null : faces.items()));
        }
        return rows;
    }

    /** The 1-based argument a placeholder names, checked against the preset's arguments. */
    private static int argumentIndex(String inside, int argumentCount, String placeholder) {
        String key = inside.strip();
        if (!ARGUMENT.matcher(key).matches() || Integer.parseInt(key) > argumentCount)
            throw problem("dicePresets.error.unknownArgument", Map.of("placeholder", placeholder));
        return Integer.parseInt(key);
    }

    private record Faces(List<String> texts, List<Boolean> items) {
    }

    /**
     * A row's side texts and item marks ({@code "text"} or {@code {"item": "name"}} per side), or null for numbers (no faces,
     * or every side blank).
     */
    private static Faces faces(JsonNode json, int sides, int argumentCount) {
        if (json == null || json.isNull()) return null;
        if (!json.isArray() || json.size() != sides) throw problem("dicePresets.error.faceLength");
        List<String> faces = new ArrayList<>();
        List<Boolean> items = new ArrayList<>();
        boolean any = false, anyItem = false;
        for (JsonNode face : json) {
            boolean item = face.isObject();
            String value = face.isNull() ? "" : item ? text(face.get("item")) : text(face);
            if (value == null || value.strip().length() > MAX_FACE) throw problem("dicePresets.error.faceLength");
            value = value.strip();
            if (item && value.isEmpty()) throw problem("dicePresets.error.itemName");
            if (!item) {
                Matcher matcher = PLACEHOLDER.matcher(value);
                while (matcher.find()) argumentIndex(matcher.group(1), argumentCount, matcher.group());
            }
            any |= !value.isEmpty();
            anyItem |= item;
            faces.add(value);
            items.add(item);
        }
        return any ? new Faces(List.copyOf(faces), anyItem ? List.copyOf(items) : null) : null;
    }

    /** The item names a preset's sides name (each once, in order). */
    static List<String> itemNames(Preset preset) {
        List<String> names = new ArrayList<>();
        for (Row row : preset.rows())
            for (int side = 0; row.faces() != null && side < row.faces().size(); side++)
                if (row.item(side) && !names.contains(row.faces().get(side))) names.add(row.faces().get(side));
        return names;
    }

    /** This preset with its item sides renamed by {@code canonical} (a name as typed to the catalog's spelling). */
    static Preset withItemNames(Preset preset, java.util.function.UnaryOperator<String> canonical) {
        List<Row> rows = new ArrayList<>();
        for (Row row : preset.rows()) {
            if (row.items() == null) {
                rows.add(row);
                continue;
            }
            List<String> faces = new ArrayList<>(row.faces());
            for (int side = 0; side < faces.size(); side++) if (row.item(side)) faces.set(side, canonical.apply(faces.get(side)));
            rows.add(new Row(row.name(), row.count(), row.countArgument(), row.sides(), List.copyOf(faces), row.items()));
        }
        return new Preset(preset.command(), preset.name(), preset.owner(), preset.arguments(), List.copyOf(rows), preset.report());
    }

    private static void checkReport(String report, int argumentCount, List<Row> rows) {
        Matcher matcher = PLACEHOLDER.matcher(report);
        while (matcher.find()) {
            String key = matcher.group(1).strip();
            boolean argument = ARGUMENT.matcher(key).matches() && Integer.parseInt(key) <= argumentCount;
            if (!argument && row(rows, key) == null)
                throw problem("dicePresets.error.unknownReference", Map.of("placeholder", matcher.group()));
        }
    }

    private static Row row(List<Row> rows, String name) {
        for (Row row : rows) if (row.name().equalsIgnoreCase(name)) return row;
        return null;
    }

    private static int defaultCount(Argument argument, int index) {
        Integer count = count(argument.fallback());
        if (count == null) throw problem("dicePresets.error.countDefault", Map.of("argument", "{" + index + "}"));
        return count;
    }

    /** A die count from 1 to {@link #MAX_DICE} written as digits, or null. */
    private static Integer count(String value) {
        if (value == null || !WHOLE.matcher(value.strip()).matches()) return null;
        int count = Integer.parseInt(value.strip());
        return count >= 1 && count <= MAX_DICE ? count : null;
    }

    /**
     * Checks a preset's command against the others (a different command than {@code previous}, the command it replaces):
     * it must not be another preset's.
     *
     * @param ownerName names an owner for the error text
     */
    static void checkCommand(Preset preset, String previous, List<Preset> presets, java.util.function.Function<String, String> ownerName) {
        for (Preset other : presets) {
            if (other.command().equals(previous)) continue;
            if (other.command().equals(preset.command()))
                throw problem("dicePresets.error.commandTaken", Map.of("command", other.command(),
                        "owner", ownerName.apply(other.owner()), "name", other.name()));
        }
    }

    /**
     * A typed preset command with its arguments: the dice to throw (in order: each row's dice), each die's side texts (null:
     * numbers) and how the card and report are made once the faces are known.
     */
    record Resolved(Preset preset, List<String> args, List<Integer> counts) {
        /** The dice expression: each row as {@code <count>d<sides>}, joined with {@code +}. */
        String expression() {
            List<String> terms = new ArrayList<>();
            for (int i = 0; i < preset.rows().size(); i++) terms.add(counts.get(i) + "d" + preset.rows().get(i).sides());
            return String.join("+", terms);
        }

        /** Every die's side texts in throw order (null for a die printing numbers); a blank side prints its number. */
        List<List<String>> dieFaces() {
            List<List<String>> out = new ArrayList<>();
            for (int i = 0; i < preset.rows().size(); i++) {
                List<String> faces = rowFaces(preset.rows().get(i));
                for (int n = 0; n < counts.get(i); n++) out.add(faces);
            }
            return out;
        }

        /** A row's side texts with the arguments filled in, or null for numbers. */
        List<String> rowFaces(Row row) {
            if (row.faces() == null) return null;
            List<String> out = new ArrayList<>();
            for (int side = 0; side < row.faces().size(); side++) {
                String face = row.item(side) ? row.faces().get(side) : fill(row.faces().get(side), Map.of());
                // Arguments can make a side long; the die prints at most MAX_PRINTED characters (DiceFeed reads up to 64).
                if (face.length() > MAX_PRINTED) face = face.substring(0, MAX_PRINTED - 1) + "…";
                out.add(face.isBlank() ? String.valueOf(side + 1) : face);
            }
            return out;
        }

        /** Replaces {@code {n}} by argument n, and other placeholders by {@code named} (case-insensitive); others stay. */
        private String fill(String template, Map<String, String> named) {
            Matcher matcher = PLACEHOLDER.matcher(template);
            StringBuilder out = new StringBuilder();
            while (matcher.find()) {
                String key = matcher.group(1).strip();
                String value = ARGUMENT.matcher(key).matches() && Integer.parseInt(key) <= args.size()
                        ? args.get(Integer.parseInt(key) - 1) : named.get(key.toLowerCase(Locale.ROOT));
                matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? matcher.group() : value));
            }
            matcher.appendTail(out);
            return out.toString();
        }

        /**
         * The roll card's {@code preset} field for the faces the dice showed ({@code rolls}, in throw order): command, name,
         * the arguments used, each row's values with their side texts (labelled rows) or total (numbers), the items the dice
         * came up with ({@code items}: one {@code {name}} per die that showed an item side, which a player claims once;
         * a row's {@code items} gives each die's index into it, -1 for none) and, only when the preset has one, the report
         * text with the arguments and rows filled in: {@code report} as plain text and {@code reportParts} (texts and
         * {@code {item: index}} links).
         */
        ObjectNode card(List<Integer> rolls) {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            out.put("command", preset.command()).put("name", preset.name());
            args.forEach(out.putArray("args")::add);
            ArrayNode rows = out.putArray("rows");
            ArrayNode items = JsonNodeFactory.instance.arrayNode();
            Map<String, List<Object>> named = new java.util.HashMap<>();
            int index = 0;
            for (int i = 0; i < preset.rows().size(); i++) {
                Row row = preset.rows().get(i);
                List<String> faces = rowFaces(row);
                ObjectNode entry = rows.addObject().put("name", row.name()).put("sides", row.sides());
                ArrayNode values = entry.putArray("values");
                List<Object> labels = new ArrayList<>();
                ArrayNode itemIndexes = row.items() == null ? null : JsonNodeFactory.instance.arrayNode();
                int total = 0;
                for (int n = 0; n < counts.get(i); n++) {
                    int value = index < rolls.size() ? rolls.get(index) : 0;
                    index++;
                    values.add(value);
                    total += value;
                    if (faces == null) continue;
                    String label = value >= 1 && value <= faces.size() ? faces.get(value - 1) : String.valueOf(value);
                    if (row.item(value - 1)) {
                        itemIndexes.add(items.size());
                        labels.add(Map.of("item", items.size()));
                        items.addObject().put("name", label);
                    } else {
                        if (itemIndexes != null) itemIndexes.add(-1);
                        labels.add(label);
                    }
                }
                if (faces != null) {
                    ArrayNode texts = entry.putArray("labels");
                    for (Object label : labels) texts.add(label instanceof String text ? text : items.get(itemOf(label)).path("name").asText());
                    if (itemIndexes != null) entry.set("items", itemIndexes);
                    named.put(row.name().toLowerCase(Locale.ROOT), joinParts(labels));
                } else {
                    entry.put("total", total);
                    named.put(row.name().toLowerCase(Locale.ROOT), List.of(String.valueOf(total)));
                }
            }
            if (!items.isEmpty()) out.set("items", items);
            if (preset.report() != null) {
                List<Object> parts = fillParts(preset.report(), named);
                StringBuilder plain = new StringBuilder();
                ArrayNode partsJson = out.putArray("reportParts");
                for (Object part : parts) {
                    if (part instanceof String text) {
                        plain.append(text);
                        partsJson.add(text);
                    } else {
                        plain.append(items.get(itemOf(part)).path("name").asText());
                        partsJson.addObject().put("item", itemOf(part));
                    }
                }
                out.put("report", plain.toString());
            }
            return out;
        }

        private static int itemOf(Object part) {
            return (Integer) ((Map<?, ?>) part).get("item");
        }

        /** The report with {@code {n}} as argument n and row names as their parts; texts next to each other are merged. */
        private List<Object> fillParts(String template, Map<String, List<Object>> named) {
            List<Object> parts = new ArrayList<>();
            Matcher matcher = PLACEHOLDER.matcher(template);
            int last = 0;
            while (matcher.find()) {
                addText(parts, template.substring(last, matcher.start()));
                String key = matcher.group(1).strip();
                if (ARGUMENT.matcher(key).matches() && Integer.parseInt(key) <= args.size()) addText(parts, args.get(Integer.parseInt(key) - 1));
                else if (named.containsKey(key.toLowerCase(Locale.ROOT)))
                    for (Object part : named.get(key.toLowerCase(Locale.ROOT))) {
                        if (part instanceof String text) addText(parts, text);
                        else parts.add(part);
                    }
                else addText(parts, matcher.group());
                last = matcher.end();
            }
            addText(parts, template.substring(last));
            return parts;
        }
    }

    private static void addText(List<Object> parts, String text) {
        if (text.isEmpty()) return;
        if (!parts.isEmpty() && parts.getLast() instanceof String previous) parts.set(parts.size() - 1, previous + text);
        else parts.add(text);
    }

    /** Labels and item links joined as "A", "A and B", "A, B and C" (texts {@code dicePresets.report.labelsJoin}, {@code .lastJoin}). */
    static List<Object> joinParts(List<Object> labels) {
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            if (i > 0) addText(out, TextCatalog.sharedJoin(i == labels.size() - 1 ? "dicePresets.report.lastJoin" : "dicePresets.report.labelsJoin"));
            if (labels.get(i) instanceof String text) addText(out, text);
            else out.add(labels.get(i));
        }
        return out;
    }


    /**
     * Resolves a typed preset with its arguments (missing ones take their defaults): checks the arguments' number and
     * length, the counts they give and the dice total.
     *
     * @throws IllegalArgumentException with the {@code dicePresets.roll.*} text of the first problem
     */
    static Resolved resolve(Preset preset, List<String> typed) {
        if (typed.size() > preset.arguments().size())
            throw problem("dicePresets.roll.tooManyArguments", Map.of("command", preset.command(), "count", preset.arguments().size()));
        List<String> args = new ArrayList<>();
        for (int i = 0; i < preset.arguments().size(); i++) {
            String value = i < typed.size() ? typed.get(i).strip() : preset.arguments().get(i).fallback();
            if (value.length() > MAX_VALUE) throw problem("dicePresets.roll.argumentLength");
            args.add(value);
        }
        List<Integer> counts = new ArrayList<>();
        int dice = 0;
        for (Row row : preset.rows()) {
            int count = row.count();
            if (row.countArgument() > 0) {
                Integer typedCount = count(args.get(row.countArgument() - 1));
                if (typedCount == null)
                    throw problem("dicePresets.roll.count", Map.of("argument", preset.arguments().get(row.countArgument() - 1).name()));
                count = typedCount;
            }
            counts.add(count);
            dice += count;
        }
        if (dice > MAX_DICE) throw problem("dicePresets.roll.tooManyDice", Map.of("command", preset.command()));
        return new Resolved(preset, List.copyOf(args), List.copyOf(counts));
    }

    /** The typed arguments of a roll message ({@code args}: up to {@link #MAX_ARGUMENTS} strings), checked. */
    static List<String> typedArguments(JsonNode args) {
        List<String> out = new ArrayList<>();
        if (args == null || args.isNull()) return out;
        if (!args.isArray() || args.size() > MAX_ARGUMENTS) throw problem("dicePresets.roll.argumentLength");
        for (JsonNode arg : args) {
            String value = text(arg);
            if (value == null || value.length() > MAX_VALUE || value.codePoints().anyMatch(Character::isISOControl))
                throw problem("dicePresets.roll.argumentLength");
            out.add(value);
        }
        return out;
    }
}
