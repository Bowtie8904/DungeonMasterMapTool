package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.AccessibleRole;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.ToIntFunction;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders chat and roll messages of the online session as cards that mirror the player browser's chat:
 * header, whisper label, shared cards, rest and damage reports, and dice rolls with their breakdown and source.
 * The DM never takes items or applies damage, so no sheet action buttons are created.
 */
public final class ChatCards {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final Pattern KEEP = Pattern.compile("(\\d*)d\\d+(?:k([hl])(\\d+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern TERM = Pattern.compile("([+-]?)(?:(\\d*)d(\\d+)(?:k[hl](\\d+))?|(\\d+))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REST_HEAD = Pattern.compile("^(?:\uD83C\uDFD5\uFE0F )?(SHORT|LONG) REST$");
    private static final Pattern DAMAGE_STATS = Pattern.compile(
            "^(\\d+) (\\w+) damage(?: \u2192 (\\d+))? \u00B7 (.+) \u00B7 (\\d+) HP marked$");

    public record Note(String label, String impact) {
    }

    public record Detail(String label, String expression, List<Integer> rolls, int total, List<Note> notes, JsonNode rollSource) {
        public Detail(String label, String expression, List<Integer> rolls, int total, List<Note> notes) {
            this(label, expression, rolls, total, notes, null);
        }
    }

    public record RestReport(boolean longRest, String subtitle, List<String> lines) {
    }

    public record DamageReport(String name, int input, int damage, String type, String severity, int hp,
                               List<String> lines) {
    }

    public record ActionReport(String title, String character, List<String> lines) {
    }

    record DisclosureState(boolean breakdownOpen, boolean actionsOpen) {
    }

    private ChatCards() {
    }

    public static ActionReport parseActionReport(String text) {
        String[] lines = text.split("\n", -1);
        if (lines.length < 3 || !"ACTION USED".equals(lines[0])) {
            return null;
        }
        List<String> items = new ArrayList<>();
        for (int i = 3; i < lines.length; i++) {
            items.add(lines[i].replaceFirst("^\u2022 ?", ""));
        }
        return new ActionReport(lines[1], lines[2], items);
    }

    // ---- pure helpers, mirroring web/src/chat.ts ----

    /** Which dice count towards the total; "kh" terms drop their lowest dice. */
    public static boolean[] keptRolls(String expression, List<Integer> rolls) {
        boolean[] kept = new boolean[rolls.size()];
        java.util.Arrays.fill(kept, true);
        int index = 0;
        Matcher matcher = KEEP.matcher(expression);
        while (matcher.find()) {
            int count = matcher.group(1).isEmpty() ? 1 : Integer.parseInt(matcher.group(1));
            if (matcher.group(2) != null) {
                boolean low = matcher.group(2).equalsIgnoreCase("l");
                List<Integer> indices = new ArrayList<>();
                for (int n = index; n < Math.min(index + count, rolls.size()); n++) {
                    indices.add(n);
                }
                indices.sort((a, b) -> {
                    int byValue = Integer.compare(Math.abs(rolls.get(b)), Math.abs(rolls.get(a)));
                    if (low) byValue = -byValue;
                    return byValue != 0 ? byValue : Integer.compare(a, b);
                });
                int keep = Integer.parseInt(matcher.group(3));
                for (int n = keep; n < indices.size(); n++) {
                    kept[indices.get(n)] = false;
                }
            }
            index += count;
        }
        return kept;
    }

    /** The named breakdown sent by the host, or one derived from the expression for plain rolls. */
    public static List<Detail> rollDetails(String expression, List<Integer> rolls, boolean duality, JsonNode breakdown) {
        List<Detail> details = new ArrayList<>();
        if (breakdown != null && breakdown.isArray() && !breakdown.isEmpty()) {
            for (JsonNode d : breakdown) {
                List<Integer> values = new ArrayList<>();
                d.path("rolls").forEach(v -> values.add(v.asInt()));
                List<Note> notes = new ArrayList<>();
                d.path("notes").forEach(n -> notes.add(new Note(n.path("label").asText(), n.path("impact").asText())));
                details.add(new Detail(d.path("label").asText(), d.path("expression").asText(), values,
                        d.path("total").asInt(), notes, d.path("rollSource").isObject() ? d.path("rollSource") : null));
            }
            return details;
        }
        int index = 0;
        boolean doubled = expression.startsWith("(") && expression.endsWith(")*2");
        if (doubled) expression = expression.substring(1, expression.length() - 3);
        Matcher matcher = TERM.matcher(expression);
        while (matcher.find()) {
            String term = matcher.group(0);
            if (matcher.group(3) != null) {
                int count = matcher.group(2).isEmpty() ? 1 : Integer.parseInt(matcher.group(2));
                List<Integer> values = new ArrayList<>(rolls.subList(Math.min(index, rolls.size()),
                        Math.min(index + count, rolls.size())));
                if (duality && index == 0 && count == 2 && matcher.group(3).equals("12")) {
                    details.add(new Detail("Hope die", "1d12", values.subList(0, Math.min(1, values.size())),
                            values.isEmpty() ? 0 : values.get(0), List.of()));
                    details.add(new Detail("Fear die", "1d12",
                            values.size() > 1 ? values.subList(1, 2) : List.of(), values.size() > 1 ? values.get(1) : 0,
                            List.of()));
                } else {
                    boolean advantage = duality && index == 2 && count == 1 && matcher.group(3).equals("6");
                    String label = advantage ? ("-".equals(matcher.group(1)) ? "Disadvantage" : "Advantage")
                            : count + "d" + matcher.group(3) + (count == 1 ? " die" : " dice");
                    boolean[] kept = keptRolls(term, values);
                    int total = 0;
                    for (int i = 0; i < values.size(); i++) {
                        if (kept[i]) {
                            total += values.get(i);
                        }
                    }
                    details.add(new Detail(label, term, values, total, List.of()));
                }
                index += count;
            } else {
                details.add(new Detail("Modifier", term, List.of(), Integer.parseInt(term.replace("+", "")), List.of()));
            }
        }
        return doubled ? details.stream().map(d -> new Detail(d.label(), "(" + d.expression() + ")*2",
                d.rolls(), d.total() * 2, d.notes())).toList() : details;
    }

    public static String signed(int n) {
        return n >= 0 ? "+" + n : String.valueOf(n);
    }

    public static RestReport parseRestReport(String text) {
        String[] lines = text.split("\n", -1);
        if (lines.length < 2) {
            return null;
        }
        Matcher head = REST_HEAD.matcher(lines[0]);
        if (!head.matches()) {
            return null;
        }
        List<String> items = new ArrayList<>();
        for (int i = 2; i < lines.length; i++) {
            items.add(lines[i].replaceFirst("^\u2022 ?", ""));
        }
        return new RestReport("LONG".equals(head.group(1)), lines[1], items);
    }

    public static DamageReport parseDamageReport(String text) {
        String[] lines = text.split("\n", -1);
        if (lines.length < 3 || !"DAMAGE TAKEN".equals(lines[0])) {
            return null;
        }
        Matcher stats = DAMAGE_STATS.matcher(lines[2]);
        if (!stats.matches()) {
            return null;
        }
        int input = Integer.parseInt(stats.group(1));
        List<String> items = new ArrayList<>();
        for (int i = 3; i < lines.length; i++) {
            items.add(lines[i].replaceFirst("^\u2022 ?", ""));
        }
        return new DamageReport(lines[1], input, stats.group(3) == null ? input : Integer.parseInt(stats.group(3)),
                stats.group(2), stats.group(4), Integer.parseInt(stats.group(5)), items);
    }

    // ---- rendering ----

    public static Node render(JsonNode m) {
        return render(m, null);
    }

    /**
     * @param stock looks up the units a transfer offer still has; called off the JavaFX thread. May be null.
     */
    public static Node render(JsonNode m, ToIntFunction<JsonNode> stock) {
        return render(m, stock, null);
    }

    /** Adds a moderation button only when the DM view supplies a delete action. */
    public static Node render(JsonNode m, ToIntFunction<JsonNode> stock, Runnable delete) {
        return render(m, stock, delete, null);
    }

    public static Node render(JsonNode m, ToIntFunction<JsonNode> stock, Runnable delete, Function<String, String> artwork) {
        VBox card = renderBody(m, stock, delete, artwork);
        VBox actions = new VBox(3);
        actions.getStyleClass().add("chat-player-actions");
        card.getProperties().put("dmActions", actions);
        card.getChildren().add(actions);
        updateActionSummary(card, m.path("dmActions"));
        return card;
    }

    static void updateActionSummary(Node card, JsonNode players) {
        VBox footer = (VBox) card.getProperties().get("dmActions");
        if (footer == null) return;
        boolean expanded = footer.getChildren().size() == 3 && footer.getChildren().get(2).isVisible();
        footer.getChildren().clear();
        VBox groups = new VBox(5);
        List<String> preview = new ArrayList<>();
        int count = 0;
        for (JsonNode player : players) {
            FlowPane labels = new FlowPane(5, 3);
            labels.setMinWidth(0);
            for (JsonNode action : player.path("actions")) {
                String text = action.path("label").asText();
                boolean disabled = action.path("disabled").asBoolean();
                Label label = wrapped(text, "chat-player-action-label");
                label.setMinWidth(0);
                label.maxWidthProperty().bind(labels.widthProperty());
                if (disabled) label.getStyleClass().add("unavailable");
                String detail = action.path("detail").asText();
                label.setAccessibleText(text + (disabled ? " (unavailable)" : "") + (detail.isBlank() ? "" : ". " + detail));
                Tooltip.install(label, new Tooltip(player.path("name").asText() + ": " + text
                        + (disabled ? " (unavailable)" : "") + (detail.isBlank() ? "" : "\n" + detail)));
                labels.getChildren().add(label);
                preview.add(player.path("name").asText() + ": " + text + (disabled ? " (unavailable)" : ""));
                count++;
            }
            if (!labels.getChildren().isEmpty()) {
                Label name = wrapped(player.path("name").asText(), "chat-player-action-owner");
                name.setMinWidth(0);
                groups.getChildren().add(new VBox(2, name, labels));
            }
        }
        footer.setVisible(count > 0);
        footer.setManaged(count > 0);
        if (count == 0) return;
        String title = "Player actions (" + count + ")";
        Label summary = new Label();
        summary.getStyleClass().add("chat-player-actions-toggle");
        summary.setFocusTraversable(true);
        summary.setAccessibleRole(AccessibleRole.BUTTON);
        Label line = new Label(String.join("  \u00B7  ", preview));
        line.getStyleClass().add("chat-player-actions-preview");
        line.setMinWidth(0);
        line.setMaxWidth(Double.MAX_VALUE);
        Runnable sync = () -> {
            boolean open = groups.isVisible();
            groups.setManaged(open);
            line.setVisible(!open);
            line.setManaged(!open);
            summary.setText((open ? "\u25BE " : "\u25B8 ") + title);
            summary.setAccessibleText((open ? "Collapse " : "Expand ") + title);
        };
        groups.setVisible(expanded);
        groups.visibleProperty().addListener((o, a, b) -> sync.run());
        summary.setOnMouseClicked(e -> groups.setVisible(!groups.isVisible()));
        summary.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) {
                groups.setVisible(!groups.isVisible());
                e.consume();
            }
        });
        sync.run();
        footer.getChildren().addAll(summary, line, groups);
    }

    private static VBox renderBody(JsonNode m, ToIntFunction<JsonNode> stock, Runnable delete, Function<String, String> artwork) {
        boolean roll = "roll".equals(m.path("type").asText());
        String text = m.path("text").asText("");
        boolean whisper = !m.path("toId").asText("").isEmpty();
        boolean emote = !roll && m.path("emote").asBoolean(false);
        boolean helpAlly = !roll && !whisper && m.path("helpAlly").isObject();
        boolean plain = !roll && !whisper && !m.has("sharedCard") && !emote && !helpAlly;
        String system = plain && "dm".equals(m.path("fromId").asText()) ? m.path("system").asText("") : "";
        if (!"sceneEnd".equals(system) && !"newSession".equals(system)) system = "";
        RestReport rest = plain && system.isEmpty() ? parseRestReport(text) : null;
        DamageReport damage = plain && system.isEmpty() && rest == null ? parseDamageReport(text) : null;
        ActionReport action = plain && system.isEmpty() && rest == null && damage == null ? parseActionReport(text) : null;

        String reactionTrait = plain && system.isEmpty() && rest == null && damage == null && action == null
                ? m.path("reactionPrompt").path("trait").asText("") : "";

        VBox card = new VBox();
        card.getStyleClass().add("chat-entry");
        if (!reactionTrait.isEmpty()) card.getStyleClass().add("chat-reaction");
        if (roll) {
            card.getStyleClass().add("chat-roll");
            if (isCriticalRoll(m)) card.getStyleClass().add("chat-critical-roll");
        }
        if (!system.isEmpty()) card.getStyleClass().add("chat-system");
        if (rest != null) card.getStyleClass().add("chat-rest");
        if (damage != null) card.getStyleClass().add("chat-damage");
        if (action != null) card.getStyleClass().add("chat-action");
        if (helpAlly) card.getStyleClass().add("chat-help-ally");
        if (whisper) card.getStyleClass().add("chat-whisper");
        if (emote) card.getStyleClass().add("chat-emote");
        card.getChildren().add(header(m, delete, artwork));
        if (whisper) {
            Label label = new Label("Whisper to " + ("dm".equals(m.path("toId").asText()) ? "Gamemaster"
                    : m.path("to").asText(m.path("toId").asText())));
            label.getStyleClass().add("chat-whisper-label");
            VBox box = new VBox(label);
            box.setPadding(new Insets(8, 12, 0, 12));
            card.getChildren().add(box);
        }
        if (!system.isEmpty()) {
            card.getChildren().add(systemBody(system, text));
            return card;
        }
        if (helpAlly) {
            card.getChildren().add(helpAllyBody(m.path("helpAlly")));
            return card;
        }
        if (rest != null) {
            card.getChildren().add(restBody(rest));
            return card;
        }
        if (damage != null) {
            card.getChildren().add(damageBody(damage));
            return card;
        }
        if (action != null) {
            card.getChildren().add(actionBody(action, m.path("rollSource")));
            return card;
        }
        if (!reactionTrait.isEmpty()) {
            card.getChildren().add(reactionBody(reactionTrait));
            return card;
        }
        if (roll) {
            card.getChildren().add(rollBody(m));
        } else if (m.has("sharedCard")) {
            Node shared = sharedCard(m.path("sharedCard"), stock);
            attachSourcePreview(shared, m.path("rollSource"), m.path("sharedCard").path("item").path("name").asText());
            card.getChildren().add(shared);
            Object actor = shared.getProperties().get(STOCK_ACTOR);
            if (actor != null) {
                card.getProperties().put(STOCK_ACTOR, actor);
                card.getProperties().put(STOCK_REFRESH, shared.getProperties().get(STOCK_REFRESH));
            }
        } else {
            Label body = wrapped(text, "chat-text");
            attachSourcePreview(body, m.path("rollSource"), text);
            card.getChildren().add(body);
        }
        return card;
    }

    private static void attachSourcePreview(Node anchor, JsonNode source, String label) {
        if (source.isObject()) {
            VBox preview = new VBox(4, wrapped(source.path("source").asText(), "chat-shared-source"),
                    wrapped(source.path("name").asText(), "chat-source-name"),
                    markdown(source.path("text").asText(), "chat-source-text"));
            preview.getStyleClass().add("chat-source-preview");
            Tooltip tooltip = Icons.tooltip("");
            tooltip.setMaxWidth(Region.USE_PREF_SIZE);
            tooltip.getStyleClass().add("chat-source-tooltip");
            tooltip.getScene().getStylesheets().add(Icons.STYLESHEET);
            anchor.setFocusTraversable(true);
            anchor.setAccessibleText(label + ". Source: " + source.path("name").asText());
            Icons.sourcePreview(anchor, preview, tooltip);
        }
    }

    /** Scene-end and new-session announcements: a banner, the summary line and per-character reset details. */
    private static Node systemBody(String system, String text) {
        String[] lines = text.split("\n");
        Label banner = new Label("newSession".equals(system) ? "NEW SESSION" : "SCENE ENDED");
        banner.getStyleClass().add("chat-system-banner");
        String subtitle = lines.length > 1 ? lines[1] : "";
        List<String> items = new ArrayList<>();
        for (int i = 2; i < lines.length; i++) items.add(lines[i].replaceFirst("^• ", ""));
        return new VBox(banner, wrapped(subtitle, "chat-rest-subtitle"), bullets(items));
    }

    private static Node actionBody(ActionReport report, JsonNode source) {
        Label banner = new Label(report.title().startsWith("Death move - ") ? "DEATH MOVE" : "ACTION USED");
        banner.getStyleClass().add("chat-action-banner");
        Label title = wrapped(report.title(), "chat-action-title");
        attachSourcePreview(title, source, report.title());
        return new VBox(banner, title, bullets(report.lines()));
    }

    private static Node helpAllyBody(JsonNode help) {
        Label banner = new Label("HELP AN ALLY");
        banner.getStyleClass().add("chat-help-ally-banner");
        Label die = new Label("d" + help.path("die").asInt(6) + " ADVANTAGE");
        die.getStyleClass().add("chat-help-ally-die");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox heading = new HBox(8, banner, spacer, die);
        heading.setAlignment(Pos.CENTER_LEFT);
        heading.setPadding(new Insets(8, 12, 0, 12));

        Label helper = wrapped(help.path("helper").asText("?"), "chat-help-ally-name");
        Label arrow = new Label("\u2192");
        arrow.getStyleClass().add("chat-help-ally-arrow");
        Label ally = wrapped(help.path("ally").asText("?"), "chat-help-ally-name");
        HBox pair = new HBox(14, helper, arrow, ally);
        pair.setAlignment(Pos.CENTER);
        pair.setPadding(new Insets(14, 12, 8, 12));

        FlowPane details = new FlowPane(6, 5);
        details.setAlignment(Pos.CENTER);
        String feature = help.path("feature").asText("Standard help");
        details.getChildren().add(helpBadge(feature));
        int hope = help.path("hopeSpent").asInt();
        details.getChildren().add(helpBadge(hope > 0 ? hope + " Hope spent" : "No Hope spent"));
        if (help.path("spellcastOnly").asBoolean())
            details.getChildren().add(helpBadge("Spellcast only"));
        details.setPadding(new Insets(0, 12, 10, 12));

        VBox body = new VBox(4, heading, pair, details);
        if (help.path("evasion").asInt() > 0) {
            Label bonus = wrapped("Helper armor: +" + help.path("evasion").asInt() + " Evasion to both characters",
                    "chat-help-ally-bonus");
            body.getChildren().add(bonus);
        }
        return body;
    }

    private static Label helpBadge(String text) {
        Label badge = new Label(text);
        badge.getStyleClass().add("chat-help-ally-detail");
        return badge;
    }

    private static Node reactionBody(String trait) {
        Label title = new Label(trait + " Reaction Roll");
        title.getStyleClass().add("chat-reaction-banner");
        title.setPadding(new Insets(8, 12, 10, 12));
        return title;
    }

    private static Node header(JsonNode m, Runnable delete, Function<String, String> artwork) {
        String from = "dm".equals(m.path("fromId").asText()) ? "Gamemaster" : m.path("from").asText("?");
        Label avatar = new Label(from.isEmpty() ? "?" : from.substring(0, 1).toUpperCase(Locale.ROOT));
        avatar.getStyleClass().add("chat-avatar");
        avatar.setMinSize(25, 25);
        avatar.setMaxSize(25, 25);
        avatar.setAlignment(Pos.CENTER);
        Node avatarNode = avatar;
        if (!"dm".equals(m.path("fromId").asText()) && artwork != null && m.hasNonNull("fromArtwork")) {
            String url = artwork.apply(m.path("fromArtwork").asText());
            if (url != null) {
                Image image = new Image(url, 25, 25, false, true, true);
                ImageView portrait = new ImageView(image);
                Rectangle clip = new Rectangle(25, 25);
                clip.setArcWidth(8);
                clip.setArcHeight(8);
                portrait.setClip(clip);
                portrait.visibleProperty().bind(image.errorProperty().not());
                avatarNode = new StackPane(avatar, portrait);
            }
        }
        Label sender = new Label(from);
        sender.getStyleClass().add("chat-sender");
        HBox.setHgrow(sender, Priority.ALWAYS);
        sender.setMaxWidth(Double.MAX_VALUE);
        Label time = new Label(TIME.format(Instant.ofEpochMilli(m.path("ts").asLong()).atZone(ZoneId.systemDefault())));
        time.getStyleClass().add("chat-time");
        HBox header = new HBox(8, avatarNode, sender, time);
        if (delete != null) {
            Button remove = Icons.button(org.kordamp.ikonli.materialdesign2.MaterialDesignD.DELETE_OUTLINE,
                    "Delete message for everyone", delete);
            remove.getStyleClass().add("chat-delete");
            remove.setAccessibleText("Delete message for everyone");
            remove.setFocusTraversable(true);
            header.getChildren().add(remove);
        }
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("chat-header");
        return header;
    }

    private static Label wrapped(String text, String styleClass) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.getStyleClass().add(styleClass);
        return label;
    }

    private static final Pattern MARKDOWN_INLINE = Pattern.compile(
            "\\*\\*\\*(.+?)\\*\\*\\*|\\*\\*(.+?)\\*\\*(?!\\*)|\\*(.+?)\\*|(?<![\\w])_(.+?)_(?![\\w])");

    static List<MarkdownRun> markdownRuns(String line) {
        List<MarkdownRun> runs = new ArrayList<>();
        Matcher matcher = MARKDOWN_INLINE.matcher(line);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last)
                runs.add(new MarkdownRun(line.substring(last, matcher.start()), false, false));
            boolean bold = matcher.group(1) != null || matcher.group(2) != null;
            boolean italic = matcher.group(1) != null || matcher.group(3) != null || matcher.group(4) != null;
            String content = matcher.group(1) != null ? matcher.group(1) : matcher.group(2) != null ? matcher.group(2)
                    : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
            for (MarkdownRun nested : markdownRuns(content))
                runs.add(new MarkdownRun(nested.text(), bold || nested.bold(), italic || nested.italic()));
            last = matcher.end();
        }
        if (last < line.length())
            runs.add(new MarkdownRun(line.substring(last), false, false));
        return runs;
    }

    record MarkdownRun(String text, boolean bold, boolean italic) {
    }

    static VBox markdown(String value, String styleClass) {
        VBox block = new VBox(3);
        block.getStyleClass().add(styleClass);
        for (String line : value.split("\\R", -1)) {
            if (line.isBlank()) {
                Region gap = new Region();
                gap.setMinHeight(4);
                block.getChildren().add(gap);
                continue;
            }
            TextFlow flow = new TextFlow();
            flow.setMinHeight(Region.USE_PREF_SIZE);
            String content = line.replaceFirst("^\\s*[-*] ", "\u2022 ");
            for (MarkdownRun run : markdownRuns(content)) {
                Text text = new Text(run.text());
                text.getStyleClass().add("chat-markdown-text");
                if (run.bold()) text.getStyleClass().add("chat-markdown-bold");
                if (run.italic()) text.getStyleClass().add("chat-markdown-italic");
                flow.getChildren().add(text);
            }
            block.getChildren().add(flow);
        }
        return block;
    }

    private static Node featureBlock(String name, String text) {
        VBox block = new VBox(4, wrapped(name, "chat-feature-name"), markdown(text, "chat-shared-description"));
        block.getStyleClass().add("chat-feature");
        return block;
    }

    private static Node restBody(RestReport report) {
        Label banner = new Label(report.longRest() ? "LONG REST" : "SHORT REST");
        banner.getStyleClass().add("chat-rest-banner");
        VBox box = new VBox(banner, wrapped(report.subtitle(), "chat-rest-subtitle"), bullets(report.lines()));
        return box;
    }

    private static Node bullets(List<String> lines) {
        VBox list = new VBox(3);
        list.getStyleClass().add("chat-bullets");
        for (String line : lines) {
            list.getChildren().add(wrapped("\u2022 " + line, "chat-bullet"));
        }
        return list;
    }

    private static Node damageBody(DamageReport r) {
        Label title = new Label("DAMAGE TAKEN");
        title.getStyleClass().add("chat-damage-banner");
        Label tag = new Label(r.type());
        tag.getStyleClass().addAll("chat-damage-tag", "chat-damage-" + r.type().toLowerCase(Locale.ROOT));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox banner = new HBox(8, title, spacer, tag);
        banner.setAlignment(Pos.CENTER_LEFT);
        banner.setPadding(new Insets(8, 12, 0, 12));

        Label hp = new Label(r.hp() > 0 ? "\u2212" + r.hp() : "0");
        hp.getStyleClass().add("chat-damage-hp-value");
        Label hpCaption = new Label("HP MARKED");
        hpCaption.getStyleClass().add("chat-damage-hp-caption");
        VBox hpBox = new VBox(hp, hpCaption);
        hpBox.setAlignment(Pos.CENTER);
        hpBox.getStyleClass().add(r.hp() > 0 ? "chat-damage-hp" : "chat-damage-hp-none");

        Label name = new Label(r.name());
        name.getStyleClass().add("chat-damage-name");
        String amountText = r.damage() != r.input() ? r.input() + " \u2192 " + r.damage() + " damage" : r.input() + " damage";
        Label amount = new Label(amountText);
        amount.getStyleClass().add("chat-damage-amount");
        Label severity = new Label(r.severity().toUpperCase(Locale.ROOT));
        severity.getStyleClass().add("Negated".equals(r.severity()) ? "chat-damage-severity-negated" : "chat-damage-severity");
        VBox facts = new VBox(2, name, amount, severity);
        facts.setAlignment(Pos.CENTER_LEFT);
        HBox hero = new HBox(12, hpBox, facts);
        hero.setAlignment(Pos.CENTER_LEFT);
        hero.setPadding(new Insets(8, 12, 10, 12));
        VBox box = new VBox(banner, hero);
        if (!r.lines().isEmpty()) {
            Node lines = bullets(r.lines());
            lines.getStyleClass().add("chat-damage-lines");
            box.getChildren().add(lines);
        }
        return box;
    }

    /** Node property holding the id of the actor whose offer a card shows. */
    public static final String STOCK_ACTOR = "stockActor";
    /** Node property holding a {@link Runnable} that re-reads the remaining units of the offer. */
    public static final String STOCK_REFRESH = "stockRefresh";
    private static final ExecutorService STOCK_READER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "chat-card-stock");
        thread.setDaemon(true);
        return thread;
    });

    private static Node sharedCard(JsonNode card, ToIntFunction<JsonNode> stock) {
        String category = card.path("category").asText();
        JsonNode item = card.path("item");
        List<String> badges = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        switch (category) {
            case "feature" -> {
                badges.add(item.path("source").asText());
                body.append(item.path("text").asText());
            }
            case "domain" -> {
                badges.add(item.path("domain").asText());
                badges.add("Level " + item.path("level").asText());
                badges.add(item.path("type").asText());
                badges.add("Recall " + item.path("recall").asText());
                body.append(item.path("text").asText());
            }
            case "weapon" -> {
                for (String f : new String[]{"slot", "damageType", "trait", "range", "damage"}) {
                    badges.add(item.path(f).asText());
                }
                badges.add(item.path("hands").asText() + "H");
                badges.add("Tier " + item.path("tier").asText());
                appendFeature(body, item.path("feature"));
            }
            case "armor" -> {
                badges.add("Armor score " + item.path("score").asText());
                badges.add("Tier " + item.path("tier").asText());
                if (item.has("major") && item.has("severe")) {
                    badges.add(item.path("major").asText() + " / " + item.path("severe").asText());
                }
                appendFeature(body, item.path("feature"));
            }
            case "gold" -> badges.add("coins");
            default -> {
                badges.add(item.path("type").asText());
                body.append(item.path("note").asText());
            }
        }
        if (card.path("badges").isArray()) {
            badges.clear();
            card.path("badges").forEach(badge -> badges.add(badge.asText()));
        }
        boolean offer = !"feature".equals(category) && !"domain".equals(category)
                && card.path("offerQuantity").asInt(0) > 0;
        String actor = card.path("actorName").asText();
        VBox root = new VBox(4);
        root.getStyleClass().addAll("chat-shared-card", "chat-shared-" + category);
        if (offer) root.getStyleClass().add("chat-transfer-offer");
        Label source = new Label(offer ? "Transfer offer from " + actor : actor);
        source.getStyleClass().add("chat-shared-source");
        Label name = wrapped(item.path("name").asText(), "chat-shared-name");
        Node icon = ItemIconView.create(item.path("image").asText());
        if (icon != null) {
            name.setGraphic(icon);
            name.setGraphicTextGap(8);
        }
        FlowPane badgePane = new FlowPane(4, 4);
        for (String badge : badges) {
            if (!badge.isBlank()) {
                Label label = new Label(badge);
                label.getStyleClass().add("chat-badge");
                badgePane.getChildren().add(label);
            }
        }
        root.getChildren().addAll(source, name, badgePane);
        if (card.path("sections").isArray()) {
            for (JsonNode section : card.path("sections")) {
                String title = section.path("name").asText();
                root.getChildren().add(title.isBlank() ? markdown(section.path("text").asText(), "chat-shared-description")
                        : featureBlock(title, section.path("text").asText()));
            }
        } else if (("weapon".equals(category) || "armor".equals(category)) && item.path("feature").isObject()) {
            root.getChildren().add(featureBlock(item.path("feature").path("name").asText(),
                    item.path("feature").path("text").asText()));
        } else if (!body.isEmpty()) {
            root.getChildren().add(markdown(body.toString(), "chat-shared-description"));
        }
        if (offer) {
            int offered = card.path("offerQuantity").asInt();
            Label amount = new Label(stock == null ? String.valueOf(card.path("available").asInt()) : "\u2026");
            amount.getStyleClass().add("chat-shared-qty-number");
            amount.setMinWidth(Region.USE_PREF_SIZE);
            Label remaining = new Label(stock == null ? "remaining" : "checking stock");
            remaining.getStyleClass().add("chat-shared-remaining");
            Label offeredLabel = new Label("of " + offered + " offered");
            offeredLabel.getStyleClass().add("chat-shared-offered");
            HBox stockRow = new HBox(8, amount, new VBox(remaining, offeredLabel));
            stockRow.setAlignment(Pos.CENTER_LEFT);
            stockRow.getStyleClass().add("chat-shared-stock");
            if (stock == null && card.path("available").asInt() <= 0) {
                amount.getStyleClass().add("empty");
            }
            root.getChildren().add(stockRow);
            if (stock != null) {
                int[] request = {0};
                Runnable refresh = () -> {
                    int current = ++request[0];
                    STOCK_READER.execute(() -> {
                        int count = stock.applyAsInt(card);
                        Platform.runLater(() -> {
                            if (request[0] == current) {
                                amount.setText(String.valueOf(count));
                                remaining.setText("remaining");
                                amount.getStyleClass().remove("empty");
                                if (count <= 0) {
                                    amount.getStyleClass().add("empty");
                                }
                            }
                        });
                    });
                };
                root.getProperties().put(STOCK_ACTOR, card.path("actorId").asText());
                root.getProperties().put(STOCK_REFRESH, refresh);
                refresh.run();
            }
        }
        VBox.setMargin(root, new Insets(10));
        return root;
    }

    private static void appendFeature(StringBuilder body, JsonNode feature) {
        if (feature.isObject()) {
            body.append(feature.path("name").asText()).append('\n').append(feature.path("text").asText());
        }
    }

    private static Node rollBody(JsonNode m) {
        boolean secretToPlayers = m.has("secretReal");
        boolean hidden = m.path("secret").asBoolean(false) && !secretToPlayers;
        JsonNode real = secretToPlayers ? m.path("secretReal") : m;
        String expression = real.path("expression").asText();
        List<Integer> values = new ArrayList<>();
        real.path("rolls").forEach(v -> values.add(v.asInt()));
        int total = real.path("total").asInt();
        boolean duality = !hidden && ("duality".equals(m.path("kind").asText())
                || "risk".equals(m.path("deathMove").asText())) && values.size() >= 2;
        List<Detail> details = rollDetails(expression, values, duality, hidden ? null : m.path("breakdown"));
        boolean[] kept = hidden ? allTrue(values.size()) : keptRolls(expression, values);

        FlowPane dice = new FlowPane(5, 5);
        dice.setMinWidth(0);
        int index = 0;
        for (Detail detail : details) {
            List<String> dieSides = new ArrayList<>();
            Matcher terms = TERM.matcher(detail.expression());
            while (terms.find() && dieSides.size() < detail.rolls().size()) {
                if (terms.group(3) == null) continue;
                int count;
                try {
                    count = terms.group(2).isEmpty() ? 1 : Integer.parseInt(terms.group(2));
                } catch (NumberFormatException ex) {
                    break;
                }
                for (int i = 0; i < count && dieSides.size() < detail.rolls().size(); i++)
                    dieSides.add(terms.group(3));
            }
            int detailIndex = 0;
            for (int value : detail.rolls()) {
                String sidesText = detailIndex < dieSides.size() ? dieSides.get(detailIndex) : "?";
                detailIndex++;
                int n = index++;
                if (duality && n > 1) {
                    continue;
                }
                String name = duality ? (n == 0 ? "HOPE" : "FEAR") : "d" + sidesText;
                boolean discarded = n < kept.length && !kept[n];
                Label nameLabel = new Label(name);
                nameLabel.getStyleClass().add("chat-die-name");
                Label valueLabel = new Label(hidden ? "?" : String.valueOf(value));
                valueLabel.getStyleClass().add("chat-die-value");
                VBox tile = new VBox(nameLabel, valueLabel);
                tile.setAlignment(Pos.CENTER);
                tile.setMinSize(38, 44);
                tile.setPrefSize(38, 44);
                tile.getStyleClass().add("chat-die");
                if (discarded) tile.getStyleClass().add("chat-die-discarded");
                if (duality) tile.getStyleClass().add(n == 0 ? "chat-die-hope" : "chat-die-fear");
                if (hidden) tile.getStyleClass().add("chat-die-secret");
                dice.getChildren().add(tile);
            }
        }
        int kept_sum = 0;
        if (duality) {
            kept_sum = values.get(0) + values.get(1);
        } else {
            for (int i = 0; i < values.size(); i++) {
                if (kept[i]) kept_sum += values.get(i);
            }
        }
        boolean doubled = !hidden && expression.startsWith("(") && expression.endsWith(")*2");
        int modifier = total / (doubled ? 2 : 1) - kept_sum;
        HBox equation = new HBox(8);
        equation.setAlignment(Pos.CENTER_LEFT);
        dice.setMinWidth(0);
        HBox.setHgrow(dice, Priority.ALWAYS);
        equation.getChildren().add(dice);
        if (!hidden) {
            Label mod = new Label(signed(modifier));
            mod.getStyleClass().add(modifier < 0 ? "chat-roll-modifier-negative" : "chat-roll-modifier");
            mod.setMinWidth(Region.USE_PREF_SIZE);
            equation.getChildren().add(mod);
            if (doubled) {
                Label multiplier = new Label("x2 (all)");
                multiplier.getStyleClass().add("chat-roll-modifier");
                multiplier.setMinWidth(Region.USE_PREF_SIZE);
                equation.getChildren().add(multiplier);
            }
        }
        Label equals = new Label("=");
        equals.getStyleClass().add("chat-roll-equals");
        equals.setMinWidth(Region.USE_PREF_SIZE);
        Label totalCaption = new Label("TOTAL");
        totalCaption.getStyleClass().add("chat-total-caption");
        Label totalValue = new Label(hidden ? "?" : String.valueOf(total));
        totalValue.getStyleClass().add("chat-total-value");
        totalValue.setMinWidth(Region.USE_PREF_SIZE);
        VBox totalBox = new VBox(totalCaption, totalValue);
        totalBox.setAlignment(Pos.CENTER);
        totalBox.setMinWidth(Region.USE_PREF_SIZE);
        totalBox.getStyleClass().add("chat-total");
        equation.getChildren().addAll(equals, totalBox);

        String title = m.has("label") ? m.path("label").asText()
                : hidden || secretToPlayers ? "Secret roll" : duality ? "Duality roll" : "Dice roll";
        if (List.of(m.path("source").asText("").split(",")).contains("reaction")) title += " - Reaction roll";
        Label titleLabel = wrapped(title, "chat-roll-title");
        attachSourcePreview(titleLabel, m.path("rollSource"), title);
        VBox body = new VBox(6, titleLabel, equation);
        body.setPadding(new Insets(8, 12, 6, 12));
        if (secretToPlayers) {
            Label note = new Label("Secret \u2013 players see ? instead of the numbers");
            note.getStyleClass().add("chat-secret-note");
            body.getChildren().add(note);
        }
        if (hidden) {
            return body;
        }
        if (duality) {
            String outcome = dualityOutcome(m, values);
            FlowPane badges = new FlowPane(5, 5);
            badges.getChildren().add(badge(switch (outcome) {
                case "crit" -> "Critical success";
                case "hope" -> "With Hope";
                default -> "With Fear";
            }, "chat-outcome-" + outcome));
            if (m.path("difficulty").isInt()) {
                int difficulty = m.path("difficulty").asInt();
                boolean success = "crit".equals(outcome) || total >= difficulty;
                badges.getChildren().add(badge((success ? "Success" : "Failure") + " / Difficulty " + difficulty,
                        success ? "chat-outcome-success" : "chat-outcome-failure"));
            }
            body.getChildren().add(badges);
        }
        if (m.path("featureRoll").isObject()) {
            body.getChildren().add(wrapped(m.path("featureRoll").path("consequence").asText(), "chat-feature-result"));
        }
        body.getChildren().add(breakdown(expression, details, total, m.path("rollSource")));
        return body;
    }

    static String dualityOutcome(JsonNode message, List<Integer> values) {
        if ("risk".equals(message.path("deathMove").asText())) {
            String outcome = message.path("deathResult").path("outcome").asText();
            if (List.of("hope", "fear", "crit").contains(outcome)) return outcome;
        }
        int hope = values.get(0);
        int fear = values.get(1);
        return hope == fear ? "crit" : switch (message.path("outcome").asText()) {
            case "hope" -> "hope";
            case "fear" -> "fear";
            default -> hope > fear ? "hope" : "fear";
        };
    }

    static boolean isCriticalRoll(JsonNode message) {
        boolean hasSecretReal = message.path("secretReal").isObject();
        if (message.path("secret").asBoolean(false) && !hasSecretReal) return false;
        JsonNode real = hasSecretReal ? message.path("secretReal") : message;
        List<Integer> values = new ArrayList<>();
        real.path("rolls").forEach(value -> values.add(value.asInt()));
        boolean duality = "duality".equals(message.path("kind").asText())
                || "risk".equals(message.path("deathMove").asText());
        return duality && values.size() >= 2 && "crit".equals(dualityOutcome(message, values));
    }

    private static boolean[] allTrue(int size) {
        boolean[] result = new boolean[size];
        java.util.Arrays.fill(result, true);
        return result;
    }

    private static Label badge(String text, String styleClass) {
        Label label = new Label(text);
        label.getStyleClass().addAll("chat-outcome", styleClass);
        return label;
    }

    private static Node breakdown(String expression, List<Detail> details, int total, JsonNode fallbackSource) {
        VBox content = new VBox();
        Label formula = wrapped(expression, "chat-roll-formula");
        content.getChildren().add(formula);
        for (Detail d : details) {
            VBox source = new VBox(2, wrapped(d.label(), "chat-detail-label"));
            if (!d.rolls().isEmpty()) {
                source.getChildren().add(wrapped(d.expression().replaceFirst("^\\+", "") + ": " + d.rolls(),
                        "chat-detail-small"));
            }
            for (Note note : d.notes())
                if (d.label().equals(note.label()) || d.label().startsWith(note.label() + ":"))
                    source.getChildren().add(wrapped(note.impact(), "chat-detail-small"));
            HBox.setHgrow(source, Priority.ALWAYS);
            Label value = new Label(signed(d.total()));
            value.getStyleClass().add(d.total() < 0 ? "chat-detail-negative" : "chat-detail-value");
            HBox row = detailRow(source, value, "chat-detail");
            JsonNode description = d.rollSource() != null ? d.rollSource()
                    : fallbackSource.isObject() && (d.label().equals(fallbackSource.path("name").asText())
                    || d.label().startsWith(fallbackSource.path("name").asText() + " damage")) ? fallbackSource : null;
            if (description != null) {
                attachSourcePreview(row, description, d.label());
            }
            content.getChildren().add(row);
            for (Note note : d.notes()) {
                if (d.label().equals(note.label()) || d.label().startsWith(note.label() + ":")) continue;
                Label noteLabel = wrapped(note.label(), "chat-detail-note");
                Label impact = wrapped(note.impact(), "chat-detail-note");
                noteLabel.setMinWidth(0);
                noteLabel.setMaxWidth(Double.MAX_VALUE);
                impact.setMinWidth(0);
                impact.setMaxWidth(Double.MAX_VALUE);
                VBox noteBox = new VBox(2, noteLabel, impact);
                noteBox.setMinWidth(0);
                noteBox.getStyleClass().add("chat-detail-note-row");
                content.getChildren().add(noteBox);
            }
        }
        Label result = new Label("Result");
        HBox.setHgrow(result, Priority.ALWAYS);
        result.setMaxWidth(Double.MAX_VALUE);
        content.getChildren().add(detailRow(result, new Label(String.valueOf(total)), "chat-detail-total"));
        return disclosure("Roll breakdown", content, "chat-roll-breakdown");
    }

    private static HBox detailRow(Node left, Label right, String styleClass) {
        HBox row = new HBox(12, left, right);
        right.setMinWidth(Region.USE_PREF_SIZE);
        if (left instanceof Region region) {
            region.setMinWidth(0);
            HBox.setHgrow(region, Priority.ALWAYS);
        }
        row.setAlignment(Pos.BASELINE_LEFT);
        row.getStyleClass().addAll("chat-detail-row", styleClass);
        return row;
    }

    /** A collapsible block like the browser's {@code <details>} element. */
    static Node disclosure(String title, Node content, String styleClass) {
        Label summary = new Label("\u25B8 " + title);
        summary.getStyleClass().add("chat-summary");
        summary.setWrapText(true);
        summary.setMaxWidth(Double.MAX_VALUE);
        content.setVisible(false);
        content.setManaged(false);
        content.visibleProperty().addListener((o, previous, open) -> {
            content.setManaged(open);
            summary.setText((open ? "\u25BE " : "\u25B8 ") + title);
        });
        summary.setOnMouseClicked(e -> content.setVisible(!content.isVisible()));
        VBox box = new VBox(summary, content);
        box.setMaxHeight(Region.USE_PREF_SIZE);
        content.visibleProperty().addListener((o, previous, open) ->
                box.pseudoClassStateChanged(PseudoClass.getPseudoClass("expanded"), open));
        box.getStyleClass().addAll("chat-disclosure", styleClass);
        return box;
    }

    static void copyDisclosureState(Node previous, Node replacement) {
        applyDisclosureState(replacement, disclosureState(previous));
    }

    static DisclosureState disclosureState(Node card) {
        return new DisclosureState(disclosureOpen(card, ".chat-roll-breakdown"),
                card.getProperties().get("dmActions") instanceof VBox footer
                        && footer.getChildren().size() == 3 && footer.getChildren().get(2).isVisible());
    }

    static void applyDisclosureState(Node card, DisclosureState state) {
        setDisclosureOpen(card, ".chat-roll-breakdown", state.breakdownOpen());
        if (card.getProperties().get("dmActions") instanceof VBox footer
                && footer.getChildren().size() == 3) {
            footer.getChildren().get(2).setVisible(state.actionsOpen());
        }
    }

    private static boolean disclosureOpen(Node card, String selector) {
        Node node = card.lookup(selector);
        return node instanceof VBox box && box.getChildren().size() > 1 && box.getChildren().get(1).isVisible();
    }

    private static void setDisclosureOpen(Node card, String selector, boolean open) {
        Node node = card.lookup(selector);
        if (node instanceof VBox box && box.getChildren().size() > 1) {
            box.getChildren().get(1).setVisible(open);
        }
    }
}
