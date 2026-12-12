package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.fx.Icons;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;
import org.kordamp.ikonli.materialdesign2.MaterialDesignG;
import org.kordamp.ikonli.materialdesign2.MaterialDesignM;
import org.kordamp.ikonli.materialdesign2.MaterialDesignN;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The rules of an effect preset as plain sentences: the six rule kinds the Effects editor offers, each a row of inline controls
 * that reads like the rulebook ("Add +1d4 to all attack rolls"), and the wording of a stored rule ({@link #sentence}) and of a
 * whole preset ({@link #summary}). A row writes the effect definition's parts that {@code DmCustomEffects} builds effects from.
 */
final class EffectRules {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The kinds of rule, in the order the editor offers them. */
    enum Kind {
        STAT("stat", "Change a stat", "Evasion +1, Strength −1", MaterialDesignA.ARROW_UP_BOLD),
        ROLL("roll", "Change rolls", "Always +1d4 on attack rolls", MaterialDesignD.DICE_MULTIPLE),
        OPTION("option", "Bonus they can choose", "Optional, may cost Hope", MaterialDesignC.CHECK),
        MITIGATION("mitigation", "Change damage taken", "Resistance, vulnerability, reduce", MaterialDesignS.SHIELD_HALF_FULL),
        ACTION("action", "Button on their sheet", "\"Catch breath\": clear 1 Stress", MaterialDesignG.GESTURE_TAP_BUTTON),
        NOTE("narrative", "Just a note", "A rule you judge at the table", MaterialDesignN.NOTE_TEXT_OUTLINE);

        final String type;
        final String title;
        final String example;
        final Ikon icon;

        Kind(String type, String title, String example, Ikon icon) {
            this.type = type;
            this.title = title;
            this.example = example;
            this.icon = icon;
        }

        static Kind of(String type) {
            for (Kind kind : values()) if (kind.type.equals(type)) return kind;
            return null;
        }
    }

    static final Map<String, String> STATS = map(
            "Evasion|evasion", "Agility|trait.Agility", "Strength|trait.Strength", "Finesse|trait.Finesse",
            "Instinct|trait.Instinct", "Presence|trait.Presence", "Knowledge|trait.Knowledge", "All traits|traits",
            "Proficiency|proficiency", "Armor score|armorScore", "HP slots|hpSlots", "Stress slots|stressSlots",
            "Major threshold|majorThreshold", "Severe threshold|severeThreshold", "Both thresholds|thresholds");
    static final Map<String, String> ROLLS = map(
            "attack rolls|attack", "action rolls|action", "reaction rolls|reaction", "spellcast rolls|spellcast",
            "damage rolls|damage", "magic damage rolls|magicdamage", "spell damage rolls|spelldamage",
            "Agility rolls|trait:Agility", "Strength rolls|trait:Strength", "Finesse rolls|trait:Finesse",
            "Instinct rolls|trait:Instinct", "Presence rolls|trait:Presence", "Knowledge rolls|trait:Knowledge");
    static final Map<String, String> DURATIONS = map(
            "Until I remove it|manual", "End of scene|scene", "Any rest|rest", "Short rest|shortRest",
            "Long rest|longRest", "End of session|session");
    static final Map<String, String> USES_ON = map(
            "they use its bonus or button|selected", "they make an attack roll|attack", "they make an action roll|action",
            "they make a reaction roll|reaction", "they make a spellcast roll|spellcast", "they roll damage|damage",
            "they roll magic damage|magicdamage", "they roll spell damage|spelldamage",
            "they make an Agility roll|trait:Agility", "they make a Strength roll|trait:Strength",
            "they make a Finesse roll|trait:Finesse", "they make an Instinct roll|trait:Instinct",
            "they make a Presence roll|trait:Presence", "they make a Knowledge roll|trait:Knowledge");
    private static final Map<String, String> DAMAGE = map("Physical|physical", "Magic|magic", "Any|any");
    private static final Map<String, String> MITIGATION = map(
            "halved (resistance)|halve", "doubled (vulnerability)|double", "ignored completely|negate",
            "reduced by|reduce", "lowered in severity by|severity");
    private static final Map<String, String> ADVANTAGE = map("nothing|", "advantage|advantage", "disadvantage|disadvantage");
    private static final Map<String, String> DUALITY_DIE = map("d12|12", "d20|20");
    private static final Map<String, String> ADVANTAGE_DIE = map(
            "d4|4", "d6|6", "d8|8", "d10|10", "d12|12", "d20|20", "d100|100");
    /** Costs as {hope, stress}. */
    private static final Map<String, int[]> COSTS = new LinkedHashMap<>();
    static {
        COSTS.put("free", new int[]{0, 0});
        for (int n = 1; n <= 3; n++) COSTS.put(n + " Hope", new int[]{n, 0});
        for (int n = 1; n <= 3; n++) COSTS.put(n + " Stress", new int[]{0, n});
    }
    private static final List<String> RESOURCES = List.of("Stress", "HP", "Armor", "Hope");

    private EffectRules() {
    }

    // ---------------------------------------------------------------- wording of stored rules

    /** The duration's label ("End of scene"), or the stored value when it is unknown. */
    static String durationLabel(String until) {
        return key(DURATIONS, until, until);
    }

    /** The rule as the preview and lists read it; "?" parts for values the editor does not know. */
    static String sentence(JsonNode part) {
        String target = part.path("target").asText();
        return switch (part.path("type").asText()) {
            case "stat" -> "Change " + key(STATS, target, target) + " by " + signed(part.path("value").asInt());
            case "roll" -> "Add " + amount(part) + " to all " + key(ROLLS, target, target);
            case "option" -> {
                String advantage = part.path("advantage").asText("");
                String bonus = amount(part);
                boolean noBonus = part.path("value").asInt(0) == 0 && part.path("dice").asText("").isEmpty();
                List<String> dice = diceChanges(part);
                String text = (noBonus && advantage.isEmpty() ? "May roll " + String.join(", ", dice)
                        : (noBonus ? "May take " + advantage : "May add " + bonus + (advantage.isEmpty() ? "" : " with " + advantage))
                                + (dice.isEmpty() ? "" : ", rolling " + String.join(", ", dice)))
                        + " on " + key(ROLLS, target, target);
                String cost = costLabel(part.path("hopeCost").asInt(), part.path("stressCost").asInt());
                yield text + (cost.equals("free") ? "" : " for " + cost);
            }
            case "mitigation" -> {
                String mode = part.path("mode").asText();
                String type = key(DAMAGE, target, target);
                String amount = mode.equals("reduce") || mode.equals("severity") ? " " + part.path("value").asInt() : "";
                yield (type.equals("Any") ? "Damage" : type + " damage") + " they take is "
                        + key(MITIGATION, mode, mode).replace(" (resistance)", "").replace(" (vulnerability)", "") + amount;
            }
            case "action" -> {
                String cost = costLabel(part.path("hopeCost").asInt(), part.path("stressCost").asInt());
                yield "Button “" + part.path("label").asText() + "”: " + operation(part) + " "
                        + part.path("value").asInt() + " " + resourceLabel(target) + (cost.equals("free") ? "" : " for " + cost);
            }
            case "narrative" -> part.path("text").asText();
            default -> "?";
        };
    }

    /**
     * The badge the sheet shows for a rule ({@code dmEffectModifierTags} in web/src/daggerheart/dm-effects.ts), or null:
     * {@code evasion +1}, {@code hpSlots +1}, {@code next attack roll +1d4}.
     */
    static String badge(JsonNode part) {
        String target = part.path("target").asText();
        return switch (part.path("type").asText()) {
            case "stat" -> target.replace("trait.", "") + " " + signed(part.path("value").asInt());
            case "roll" -> "next " + target.replaceFirst("^(source|trait):", "") + " roll " + amount(part);
            default -> null;
        };
    }

    /**
     * One line about a preset for the list: the DM's description when it has one (it says what the effect does), else its
     * rules, uses and duration.
     */
    static String summary(JsonNode definition) {
        String description = definition.path("text").asText("").strip();
        if (!description.isEmpty()) return description;
        List<String> pieces = new ArrayList<>();
        for (JsonNode part : definition.path("parts")) pieces.add(sentence(part));
        String rules = String.join(", ", pieces);
        int uses = definition.path("uses").asInt(0);
        String until = durationLabel(definition.path("until").asText("manual"));
        return (rules.isEmpty() ? "No rules" : rules) + (uses > 0 ? " · " + uses + (uses == 1 ? " use" : " uses") : "")
                + " · " + until.substring(0, 1).toLowerCase() + until.substring(1);
    }

    /** An option's changed dice as the preview reads them: {@code a d20 Fear die}, {@code a d8 advantage die}. */
    static List<String> diceChanges(JsonNode part) {
        List<String> dice = new ArrayList<>();
        int hope = part.path("hopeDie").asInt(12);
        int fear = part.path("fearDie").asInt(12);
        int advantage = part.path("advantageDie").asInt(6);
        int disadvantage = part.path("disadvantageDie").asInt(6);
        if (hope != 12) dice.add("a d" + hope + " Hope die");
        if (fear != 12) dice.add("a d" + fear + " Fear die");
        if (advantage != 6) dice.add("a d" + advantage + " advantage die");
        if (disadvantage != 6) dice.add("a d" + disadvantage + " disadvantage die");
        return dice;
    }

    private static String operation(JsonNode part) {
        String op = part.path("operation").asText();
        boolean hope = "hope".equals(part.path("target").asText());
        return switch (op) {
            case "gain" -> "gives";
            case "mark" -> "marks";
            default -> hope ? "removes" : "clears";
        };
    }

    private static String resourceLabel(String track) {
        return switch (track) {
            case "hp" -> "HP";
            case "stress" -> "Stress";
            case "armor" -> "Armor";
            case "hope" -> "Hope";
            default -> track;
        };
    }

    static String signed(int value) {
        return value > 0 ? "+" + value : String.valueOf(value);
    }

    /** A modifier and die as the amount field shows it: {@code +1}, {@code +1d4}, {@code -1d6}, {@code +1+1d4}. */
    static String amount(JsonNode part) {
        int value = part.path("value").asInt(0);
        String dice = part.path("dice").asText("");
        if (dice.isEmpty()) return signed(value);
        String die = dice.startsWith("-") ? dice : "+" + dice;
        return value == 0 ? die : signed(value) + die;
    }

    private static final Pattern FLAT = Pattern.compile("[+-]?\\d{1,3}");
    private static final Pattern DIE = Pattern.compile("([+-]?)(\\d{0,2})d(\\d{1,3})");
    private static final Pattern BOTH = Pattern.compile("([+-]?\\d{1,3})([+-])(\\d{0,2})d(\\d{1,3})");

    /** Writes an amount field ({@code +1}, {@code -1d6}, {@code 2+1d4}, blank when {@code blankAllowed}) as value and dice. */
    static void readAmount(String text, ObjectNode part, boolean blankAllowed) {
        String amount = text == null ? "" : text.replace(" ", "").toLowerCase();
        Matcher m;
        if (amount.isEmpty() && blankAllowed) {
            part.put("value", 0).put("dice", "");
        } else if (FLAT.matcher(amount).matches()) {
            part.put("value", Integer.parseInt(amount.replace("+", ""))).put("dice", "");
        } else if ((m = DIE.matcher(amount)).matches()) {
            part.put("value", 0).put("dice", ("-".equals(m.group(1)) ? "-" : "") + (m.group(2).isEmpty() ? "1" : m.group(2)) + "d" + m.group(3));
        } else if ((m = BOTH.matcher(amount)).matches()) {
            part.put("value", Integer.parseInt(m.group(1).replace("+", "")))
                    .put("dice", ("-".equals(m.group(2)) ? "-" : "") + (m.group(3).isEmpty() ? "1" : m.group(3)) + "d" + m.group(4));
        } else {
            throw new IllegalArgumentException("Write an amount such as +1, -2, +1d4 or -1d6 (not \"" + text + "\").");
        }
    }

    private static String costLabel(int hope, int stress) {
        if (hope > 0) return hope + " Hope";
        if (stress > 0) return stress + " Stress";
        return "free";
    }

    // ---------------------------------------------------------------- editor rows

    /** One rule of the editor: a sentence of inline controls with a remove button. */
    abstract static class Row {
        final Kind kind;
        final FlowPane sentence = new FlowPane(8, 6);
        final BorderPane node = new BorderPane();
        Runnable changed = () -> { };

        Row(Kind kind, Runnable remove) {
            this.kind = kind;
            sentence.setAlignment(Pos.CENTER_LEFT);
            sentence.setRowValignment(javafx.geometry.VPos.CENTER);
            StackPane icon = new StackPane(Icons.icon(kind.icon));
            icon.getStyleClass().add("effects-rule-icon");
            sentence.getChildren().add(icon);
            Button removeButton = Icons.button(MaterialDesignC.CLOSE, "Remove this rule", remove);
            removeButton.getStyleClass().add("danger");
            BorderPane.setAlignment(removeButton, Pos.TOP_RIGHT);
            node.setCenter(sentence);
            node.setRight(removeButton);
            // Wrap at the row's width, not FlowPane's default 400 px.
            sentence.prefWrapLengthProperty().bind(node.widthProperty().subtract(60));
            node.getStyleClass().add("effects-rule");
        }

        /** The definition part; a field the effect cannot use throws with a reason. */
        abstract ObjectNode part();

        void add(Node... nodes) {
            sentence.getChildren().addAll(nodes);
        }

        <T> T watch(T control) {
            if (control instanceof TextField field) field.textProperty().addListener((o, a, b) -> changed.run());
            else if (control instanceof ComboBox<?> combo) combo.valueProperty().addListener((o, a, b) -> changed.run());
            else if (control instanceof CheckBox check) check.selectedProperty().addListener((o, a, b) -> changed.run());
            else if (control instanceof Stepper stepper) stepper.onChange = () -> changed.run();
            return control;
        }
    }

    /** A new row of the kind, or one showing a stored part (unknown values fall back to the first choice). */
    static Row row(Kind kind, JsonNode part, Runnable remove) {
        JsonNode p = part == null ? MAPPER.createObjectNode() : part;
        return switch (kind) {
            case STAT -> new StatRow(p, remove);
            case ROLL -> new RollRow(p, remove);
            case OPTION -> new OptionRow(p, remove);
            case MITIGATION -> new MitigationRow(p, remove);
            case ACTION -> new ActionRow(p, remove);
            case NOTE -> new NoteRow(p, remove);
        };
    }

    private static final class StatRow extends Row {
        private final ComboBox<String> stat;
        private final Stepper value;

        StatRow(JsonNode part, Runnable remove) {
            super(Kind.STAT, remove);
            stat = watch(combo(STATS, part.path("target").asText("evasion")));
            value = watch(new Stepper(-20, 20, part.path("value").asInt(1) == 0 ? 1 : part.path("value").asInt(1), true, true));
            add(label("Change"), stat, label("by"), value);
        }

        @Override
        ObjectNode part() {
            return MAPPER.createObjectNode().put("type", "stat").put("target", STATS.get(stat.getValue())).put("value", value.value());
        }
    }

    private static final class RollRow extends Row {
        private final TextField amount;
        private final ComboBox<String> roll;

        RollRow(JsonNode part, Runnable remove) {
            super(Kind.ROLL, remove);
            amount = watch(amountField(part.isEmpty() ? "+1d4" : amount(part)));
            roll = watch(combo(ROLLS, part.path("target").asText("attack")));
            add(label("Add"), amount, label("to all"), roll);
        }

        @Override
        ObjectNode part() {
            ObjectNode part = MAPPER.createObjectNode().put("type", "roll").put("target", ROLLS.get(roll.getValue()));
            readAmount(amount.getText(), part, false);
            return part;
        }
    }

    private static final class OptionRow extends Row {
        private final TextField amount;
        private final ComboBox<String> roll;
        private final ComboBox<String> cost;
        private final CheckBox ticked;
        private final ComboBox<String> advantage;
        private final ComboBox<String> hopeDie;
        private final ComboBox<String> fearDie;
        private final ComboBox<String> advantageDie;
        private final ComboBox<String> disadvantageDie;

        OptionRow(JsonNode part, Runnable remove) {
            super(Kind.OPTION, remove);
            amount = watch(amountField(part.isEmpty() ? "+1d6"
                    : part.path("value").asInt(0) == 0 && part.path("dice").asText("").isEmpty() ? "" : amount(part)));
            roll = watch(combo(ROLLS, part.path("target").asText("action")));
            cost = watch(new ComboBox<>());
            cost.getItems().setAll(COSTS.keySet());
            cost.setValue(costLabel(part.path("hopeCost").asInt(), part.path("stressCost").asInt()));
            ticked = watch(new CheckBox("Ticked by default"));
            ticked.setSelected(part.path("defaultOn").asBoolean());
            advantage = watch(combo(ADVANTAGE, part.path("advantage").asText("")));
            hopeDie = watch(combo(DUALITY_DIE, part.path("hopeDie").asText("12")));
            fearDie = watch(combo(DUALITY_DIE, part.path("fearDie").asText("12")));
            advantageDie = watch(combo(ADVANTAGE_DIE, part.path("advantageDie").asText("6")));
            disadvantageDie = watch(combo(ADVANTAGE_DIE, part.path("disadvantageDie").asText("6")));
            add(label("Player may add"), amount, label("to"), roll, label("for"), cost);
            FlowPane more = new FlowPane(14, 6, ticked, labelled("Also gives", advantage), labelled("Hope die", hopeDie),
                    labelled("Fear die", fearDie), labelled("Advantage die", advantageDie),
                    labelled("Disadvantage die", disadvantageDie));
            more.setAlignment(Pos.CENTER_LEFT);
            more.prefWrapLengthProperty().bind(sentence.widthProperty().subtract(20));
            boolean open = ticked.isSelected() || !advantage.getValue().equals("nothing") || !diceChanges(part).isEmpty();
            Hyperlink moreLink = new Hyperlink("More options");
            moreLink.setGraphic(Icons.icon(MaterialDesignC.CHEVRON_DOWN, 14, "muted-icon"));
            moreLink.setContentDisplay(javafx.scene.control.ContentDisplay.RIGHT);
            moreLink.getStyleClass().add("effects-link");
            Region breakLine = new Region();
            breakLine.prefWidthProperty().bind(sentence.widthProperty().subtract(20));
            moreLink.setOnAction(e -> sentence.getChildren().set(sentence.getChildren().indexOf(moreLink), more));
            add(breakLine, open ? more : moreLink);
        }

        @Override
        ObjectNode part() {
            int[] price = COSTS.get(cost.getValue());
            ObjectNode part = MAPPER.createObjectNode().put("type", "option").put("target", ROLLS.get(roll.getValue()));
            readAmount(amount.getText(), part, true);
            part.put("advantage", ADVANTAGE.get(advantage.getValue())).put("defaultOn", ticked.isSelected())
                    .put("hopeCost", price[0]).put("stressCost", price[1]);
            // Only changed dice are stored; the normal sizes (d12, d6) leave the field out.
            putDie(part, "hopeDie", DUALITY_DIE.get(hopeDie.getValue()), 12);
            putDie(part, "fearDie", DUALITY_DIE.get(fearDie.getValue()), 12);
            putDie(part, "advantageDie", ADVANTAGE_DIE.get(advantageDie.getValue()), 6);
            putDie(part, "disadvantageDie", ADVANTAGE_DIE.get(disadvantageDie.getValue()), 6);
            if (!diceChanges(part).isEmpty() && Set.of("damage", "magicdamage", "spelldamage").contains(part.path("target").asText()))
                throw new IllegalArgumentException("Hope, Fear and advantage dice only change action, attack, reaction, "
                        + "spellcast and trait rolls, not damage rolls.");
            return part;
        }

        private static void putDie(ObjectNode part, String field, String size, int normal) {
            int value = Integer.parseInt(size);
            if (value != normal) part.put(field, value);
        }

        private static HBox labelled(String text, Node control) {
            HBox box = new HBox(6, label(text), control);
            box.setAlignment(Pos.CENTER_LEFT);
            return box;
        }
    }

    private static final class MitigationRow extends Row {
        private final ComboBox<String> type;
        private final ComboBox<String> mode;
        private final Stepper value;

        MitigationRow(JsonNode part, Runnable remove) {
            super(Kind.MITIGATION, remove);
            type = watch(combo(DAMAGE, part.path("target").asText("physical")));
            mode = watch(combo(MITIGATION, part.path("mode").asText("halve")));
            value = watch(new Stepper(1, 20, Math.max(1, part.path("value").asInt(1)), false, false));
            add(type, label("damage they take is"), mode, value);
            Runnable shown = () -> {
                String m = MITIGATION.get(mode.getValue());
                boolean amount = m.equals("reduce") || m.equals("severity");
                value.setVisible(amount);
                value.setManaged(amount);
            };
            mode.valueProperty().addListener((o, a, b) -> shown.run());
            shown.run();
        }

        @Override
        ObjectNode part() {
            String m = MITIGATION.get(mode.getValue());
            ObjectNode part = MAPPER.createObjectNode().put("type", "mitigation").put("target", DAMAGE.get(type.getValue())).put("mode", m);
            if (m.equals("reduce") || m.equals("severity")) part.put("value", value.value());
            return part;
        }
    }

    private static final class ActionRow extends Row {
        private final TextField label;
        private final ComboBox<String> operation;
        private final Stepper amount;
        private final ComboBox<String> resource;
        private final ComboBox<String> cost;

        ActionRow(JsonNode part, Runnable remove) {
            super(Kind.ACTION, remove);
            label = watch(new TextField(part.path("label").asText("Catch breath")));
            label.setPrefColumnCount(10);
            label.setPromptText("Button label");
            resource = watch(new ComboBox<>());
            resource.getItems().setAll(RESOURCES);
            resource.setValue(resourceLabel(part.path("target").asText("stress")));
            if (!RESOURCES.contains(resource.getValue())) resource.setValue("Stress");
            operation = watch(new ComboBox<>());
            Runnable operations = () -> {
                String before = operation.getValue();
                operation.getItems().setAll(resource.getValue().equals("Hope") ? List.of("gives", "removes") : List.of("clears", "marks"));
                operation.setValue(operation.getItems().contains(before) ? before : operation.getItems().get(0));
            };
            operations.run();
            String op = part.path("operation").asText("clear");
            operation.setValue(resource.getValue().equals("Hope") ? (op.equals("gain") ? "gives" : "removes")
                    : (op.equals("mark") ? "marks" : "clears"));
            resource.valueProperty().addListener((o, a, b) -> operations.run());
            amount = watch(new Stepper(1, 20, Math.max(1, part.path("value").asInt(1)), false, false));
            cost = watch(new ComboBox<>());
            cost.getItems().setAll(COSTS.keySet());
            cost.setValue(costLabel(part.path("hopeCost").asInt(), part.path("stressCost").asInt()));
            add(label("Button"), label, label("that"), operation, amount, resource, label("for"), cost);
        }

        @Override
        ObjectNode part() {
            if (label.getText().isBlank()) throw new IllegalArgumentException("Give the sheet button a label.");
            int[] price = COSTS.get(cost.getValue());
            String op = switch (operation.getValue()) {
                case "gives" -> "gain";
                case "marks" -> "mark";
                default -> "clear";
            };
            return MAPPER.createObjectNode().put("type", "action").put("operation", op)
                    .put("target", resource.getValue().toLowerCase()).put("label", label.getText().strip())
                    .put("value", amount.value()).put("hopeCost", price[0]).put("stressCost", price[1]);
        }
    }

    private static final class NoteRow extends Row {
        private final TextField text;

        NoteRow(JsonNode part, Runnable remove) {
            super(Kind.NOTE, remove);
            text = watch(new TextField(part.path("text").asText("")));
            text.setPromptText("For example: Can see in magical darkness.");
            text.setPrefColumnCount(34);
            add(text);
        }

        @Override
        ObjectNode part() {
            if (text.getText().isBlank()) throw new IllegalArgumentException("Write the note or remove it.");
            return MAPPER.createObjectNode().put("type", "narrative").put("text", text.getText().strip());
        }
    }

    // ---------------------------------------------------------------- small controls

    /** A '- [value] +' pill for whole numbers; {@code skipZero} jumps over 0, {@code signed} shows a plus sign. */
    static final class Stepper extends HBox {
        private final Label label = new Label();
        private final int min;
        private final int max;
        private final boolean signedText;
        private final boolean skipZero;
        private int value;
        Runnable onChange = () -> { };

        Stepper(int min, int max, int value, boolean signedText, boolean skipZero) {
            this.min = min;
            this.max = max;
            this.signedText = signedText;
            this.skipZero = skipZero;
            Button minus = Icons.button(MaterialDesignM.MINUS, "Less", () -> step(-1));
            Button plus = Icons.button(MaterialDesignP.PLUS, "More", () -> step(1));
            getChildren().addAll(minus, label, plus);
            getStyleClass().add("effects-stepper");
            setAlignment(Pos.CENTER);
            set(value);
        }

        private void step(int delta) {
            int next = value + delta;
            if (skipZero && next == 0) next += delta;
            if (next < min || next > max) return;
            set(next);
            onChange.run();
        }

        void set(int value) {
            this.value = Math.max(min, Math.min(max, value));
            label.setText(signedText ? signed(this.value) : String.valueOf(this.value));
        }

        int value() {
            return value;
        }
    }

    static Label label(String text) {
        return new Label(text);
    }

    private static TextField amountField(String text) {
        TextField field = new TextField(text);
        field.setPrefColumnCount(5);
        field.setPromptText("+1d4");
        Icons.tooltip(field, "A number, a die or both, for example +1, -2, +1d4, -1d6 or +1+1d4");
        return field;
    }

    /** A combo of a map's labels, showing the label of {@code value} (the first when unknown). */
    static ComboBox<String> combo(Map<String, String> choices, String value) {
        ComboBox<String> combo = new ComboBox<>();
        combo.getItems().setAll(choices.keySet());
        combo.setValue(key(choices, value, combo.getItems().get(0)));
        return combo;
    }

    static String key(Map<String, String> map, String value, String fallback) {
        for (var entry : map.entrySet()) if (entry.getValue().equals(value)) return entry.getKey();
        return fallback;
    }

    private static Map<String, String> map(String... entries) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String entry : entries) {
            String[] pair = entry.split("\\|", 2);
            result.put(pair[0], pair[1]);
        }
        return result;
    }
}
