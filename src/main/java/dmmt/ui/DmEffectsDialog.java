package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.fx.Icons;
import dmmt.online.Campaign;
import dmmt.online.CampaignStore;
import dmmt.online.DmCustomEffects;
import dmmt.online.EffectPresets;
import dmmt.online.OnlineSessionServer;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Window;
import javafx.util.Duration;
import org.kordamp.ikonli.Ikon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignF;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;
import org.kordamp.ikonli.materialdesign2.MaterialDesignS;
import org.kordamp.ikonli.materialdesign2.MaterialDesignU;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The DM's Effects window (docs/ONLINE_PLAY.md, "Effects"): <b>Apply</b> gives a saved preset to characters in three steps
 * (choose an effect, choose who, Apply); <b>Active</b> lists the DM effects running now, by effect or by character, and removes
 * them. Presets are the campaign's {@link EffectPresets} file, edited on the same window's editor page
 * ({@link EffectPresetEditor}). Applying an effect a character already has refreshes it; every apply or removal can be undone.
 */
public final class DmEffectsDialog {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ONE_OFF = "\u0000one-off";

    private final Window owner;
    private final Campaign campaign;
    private final OnlineSessionServer server;
    private final CampaignStore store;
    private final Path presetsFile;
    /** Enabled player-owned characters (Apply); with disabled ones for Active. */
    private final List<Campaign.Actor> party = new ArrayList<>();
    private final List<Campaign.Actor> everyone = new ArrayList<>();
    /** The DM effects of each character with a saved sheet, and the uses left by effect id (when limited). */
    private final Map<String, ArrayNode> current = new LinkedHashMap<>();
    private final Map<String, Integer> usesLeft = new LinkedHashMap<>();
    private List<EffectPresets.Preset> presets = List.of();
    private String fileProblem;
    private ObjectNode oneOff;
    private String selected;
    private final Set<String> chosen = new LinkedHashSet<>();
    private String filter = "all";
    private boolean byCharacter;

    private final StackPane root = new StackPane();
    private final HBox header;
    private final BorderPane content = new BorderPane();
    private final BorderPane applyPage = new BorderPane();
    private final BorderPane activePage = new BorderPane();
    private final EffectPresetEditor editor;
    private final ToggleButton applyTab;
    private final ToggleButton activeTab;
    private final TextField search = new TextField();
    private final VBox presetList = new VBox(6);
    private final TilePane tiles = new TilePane(8, 8);
    private final Map<String, Tile> tileById = new LinkedHashMap<>();
    private final Label selectedCount = new Label();
    private final TextFlow summary = new TextFlow();
    private final Button apply = new Button("Apply");
    private final VBox activeList = new VBox(8);
    private final HBox toast = new HBox();
    private final PauseTransition toastTimer = new PauseTransition(Duration.seconds(6));

    private DmEffectsDialog(Window owner, Campaign campaign, OnlineSessionServer server, CampaignStore store) {
        this.owner = owner;
        this.campaign = campaign;
        this.server = server;
        this.store = store;
        this.presetsFile = EffectPresets.file(store, campaign.getId());
        for (Campaign.Actor actor : campaign.getActors()) {
            if (campaign.player(actor.getOwnerId()) == null) continue;
            everyone.add(actor);
            if (!actor.isDisabled()) party.add(actor);
        }
        HBox tabs = switchBar(List.of(choice("Apply", null), choice("Active", null)));
        applyTab = toggles(tabs).get(0);
        activeTab = toggles(tabs).get(1);
        applyTab.setOnAction(e -> showApply());
        activeTab.setOnAction(e -> showActive());
        // The tabs sit in the window's title row (see show), so the pages start right below it.
        Label title = new Label("Effects");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        header = new HBox(14, title, tabs, gap, Icons.icon(MaterialDesignS.SWORD_CROSS, 22, "dialog-icon"));
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("header-panel");
        content.getStyleClass().add("effects-window");
        editor = new EffectPresetEditor(new EditorActions());
        buildApplyPage();
        buildActivePage();
        toast.getStyleClass().add("effects-toast");
        toast.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        toast.setVisible(false);
        StackPane.setAlignment(toast, Pos.BOTTOM_CENTER);
        StackPane.setMargin(toast, new Insets(0, 0, 66, 0));
        toastTimer.setOnFinished(e -> toast.setVisible(false));
        root.getChildren().addAll(content, toast);
        root.setPrefSize(980, 620);
        readPresets();
        reload();
        showApply();
    }

    public static void show(Window owner, Campaign campaign, OnlineSessionServer server, CampaignStore store) {
        dialog(owner, new DmEffectsDialog(owner, campaign, server, store)).showAndWait();
    }

    /** The dialog showing the window's pages. */
    private static Dialog<Void> dialog(Window owner, DmEffectsDialog window) {
        Dialog<Void> dialog = new Dialog<>();
        Dialogs.style(dialog, owner, "Effects", "Give buffs and debuffs to player characters", MaterialDesignS.SWORD_CROSS, false);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        // The window's own pages carry the buttons; the hidden Close keeps Escape and the title bar's close working, and
        // the effects-dialog style collapses the empty button bar and the content padding.
        Node close = dialog.getDialogPane().lookupButton(ButtonType.CLOSE);
        close.setVisible(false);
        close.setManaged(false);
        dialog.getDialogPane().getStyleClass().add("effects-dialog");
        dialog.getDialogPane().setHeader(window.header);
        dialog.setResizable(true);
        dialog.getDialogPane().setContent(window.root);
        return dialog;
    }

    // ---------------------------------------------------------------- shared controls

    /** A switch-bar choice with an optional icon. */
    static ToggleButton choice(String text, Ikon icon) {
        ToggleButton toggle = new ToggleButton(text);
        if (icon != null) toggle.setGraphic(Icons.icon(icon, 14));
        toggle.setFocusTraversable(false);
        return toggle;
    }

    /** A switch bar of choices, one always selected (the first to begin with). */
    static HBox switchBar(List<ToggleButton> choices) {
        ToggleGroup group = new ToggleGroup();
        for (ToggleButton toggle : choices) toggle.setToggleGroup(group);
        group.selectedToggleProperty().addListener((o, before, now) -> {
            if (now == null && before != null) before.setSelected(true);
        });
        choices.get(0).setSelected(true);
        HBox bar = new HBox();
        bar.getChildren().addAll(choices);
        bar.getStyleClass().add("effects-switch");
        bar.setMaxWidth(Region.USE_PREF_SIZE);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    static List<ToggleButton> toggles(HBox bar) {
        return bar.getChildren().stream().map(ToggleButton.class::cast).toList();
    }

    private static HBox step(int number, String text, Node trailing) {
        Label circle = new Label(String.valueOf(number));
        circle.getStyleClass().add("effects-step-number");
        Label label = new Label(text);
        label.getStyleClass().add("effects-step");
        HBox row = new HBox(8, circle, label);
        row.setAlignment(Pos.CENTER_LEFT);
        if (trailing != null) {
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            row.getChildren().addAll(spacer, trailing);
        }
        return row;
    }

    private static StackPane kindIcon(String kind) {
        StackPane icon = new StackPane(Icons.icon("debuff".equals(kind) ? MaterialDesignA.ARROW_DOWN_BOLD : MaterialDesignA.ARROW_UP_BOLD, 16));
        icon.getStyleClass().addAll("effects-kind", "debuff".equals(kind) ? "debuff" : "buff");
        return icon;
    }

    private Canvas portrait(Campaign.Actor actor, double size) {
        Canvas canvas = new Canvas(size, size);
        String artwork = actor.getArtwork() == null || store == null ? null
                : store.artworkPath(campaign.getId(), actor.getArtwork()).toUri().toString();
        ActorAvatar.drawPortrait(canvas, actor, artwork);
        return canvas;
    }

    private static ScrollPane scroll(Node node) {
        ScrollPane scroll = new ScrollPane(node);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("effects-list");
        return scroll;
    }

    // ---------------------------------------------------------------- data

    private void readPresets() {
        EffectPresets.Loaded loaded = EffectPresets.read(presetsFile);
        presets = loaded.presets();
        fileProblem = loaded.problem();
        if (selected != null && !selected.equals(ONE_OFF) && preset(selected) == null) selected = null;
    }

    private EffectPresets.Preset preset(String id) {
        for (EffectPresets.Preset preset : presets) if (preset.id().equals(id)) return preset;
        return null;
    }

    /** The definition of the chosen effect, or null. */
    private ObjectNode selectedDefinition() {
        if (ONE_OFF.equals(selected)) return oneOff;
        EffectPresets.Preset preset = selected == null ? null : preset(selected);
        return preset == null || !preset.valid() ? null : preset.definition();
    }

    /** Reads every character's DM effects and their uses left from the host. */
    private void reload() {
        current.clear();
        usesLeft.clear();
        for (Campaign.Actor actor : everyone) {
            try {
                ArrayNode effects = server.dmEffects(actor.getId());
                current.put(actor.getId(), effects);
                for (JsonNode effect : effects) {
                    Integer uses = server.dmEffectUsesRemaining(actor.getId(), effect.path("id").asText());
                    if (uses != null) usesLeft.put(effect.path("id").asText(), uses);
                }
            } catch (IllegalArgumentException ignored) {
                // A character without a saved sheet has no effects.
            } catch (IllegalStateException | IOException e) {
                Dialogs.error(owner, "Could not read the effects", String.valueOf(e.getMessage()));
                return;
            }
        }
        int running = current.values().stream().mapToInt(ArrayNode::size).sum();
        activeTab.setText(running == 0 ? "Active" : "Active (" + running + ")");
    }

    private Map<String, ArrayNode> snapshot(Iterable<String> actorIds) throws IOException {
        Map<String, ArrayNode> before = new LinkedHashMap<>();
        for (String id : actorIds) before.put(id, server.dmEffects(id));
        return before;
    }

    // ---------------------------------------------------------------- Apply page

    private void buildApplyPage() {
        search.setPromptText("Search presets");
        search.textProperty().addListener((o, a, b) -> renderPresets());
        HBox filterBar = switchBar(List.of(choice("All", null), choice("Buffs", MaterialDesignA.ARROW_UP_BOLD),
                choice("Debuffs", MaterialDesignA.ARROW_DOWN_BOLD)));
        List<ToggleButton> filters = toggles(filterBar);
        String[] keys = {"all", "buff", "debuff"};
        for (int i = 0; i < 3; i++) {
            String key = keys[i];
            filters.get(i).setOnAction(e -> {
                filter = key;
                renderPresets();
            });
        }
        ScrollPane presetScroll = scroll(presetList);
        VBox.setVgrow(presetScroll, Priority.ALWAYS);
        Button newPreset = new Button("New preset");
        newPreset.setGraphic(Icons.icon(MaterialDesignP.PLUS, 15));
        newPreset.setMaxWidth(Double.MAX_VALUE);
        newPreset.setOnAction(e -> openEditor(EffectPresetEditor.Mode.NEW, null, null));
        HBox.setHgrow(newPreset, Priority.ALWAYS);
        Button oneOffButton = new Button("One-off");
        Icons.tooltip(oneOffButton, "Make an effect for this time only, without saving it as a preset");
        oneOffButton.setOnAction(e -> openEditor(EffectPresetEditor.Mode.ONE_OFF, null, oneOff));
        Button showFile = Icons.button(MaterialDesignF.FOLDER_OPEN_OUTLINE,
                "Show " + EffectPresets.FILE + " in the file explorer (copy it to another campaign or edit it by hand)", this::showFile);
        HBox presetButtons = new HBox(8, newPreset, oneOffButton, showFile);
        presetButtons.setAlignment(Pos.CENTER_LEFT);
        VBox presetColumn = new VBox(10, step(1, "Choose an effect", null), search, filterBar, presetScroll, presetButtons);
        presetColumn.getStyleClass().add("effects-column");
        presetColumn.setPrefWidth(310);
        presetColumn.setMinWidth(260);

        selectedCount.getStyleClass().add("effects-summary");
        Button everyoneButton = new Button("Whole party");
        everyoneButton.setGraphic(Icons.icon(MaterialDesignA.ACCOUNT_GROUP, 15));
        everyoneButton.setOnAction(e -> {
            party.forEach(actor -> chosen.add(actor.getId()));
            renderSelection();
        });
        Button clear = new Button("Clear");
        clear.setOnAction(e -> {
            chosen.clear();
            renderSelection();
        });
        tiles.setPrefTileWidth(172);
        tiles.setPadding(new Insets(2));
        for (Campaign.Actor actor : party) {
            Tile tile = new Tile(actor);
            tileById.put(actor.getId(), tile);
            tiles.getChildren().add(tile.node);
        }
        Node partyContent = tiles;
        if (party.isEmpty()) {
            Label none = new Label("No player characters yet. Assign characters to players in the campaign first.");
            none.getStyleClass().add("effects-empty");
            none.setWrapText(true);
            partyContent = none;
        }
        ScrollPane tileScroll = scroll(partyContent);
        VBox.setVgrow(tileScroll, Priority.ALWAYS);
        HBox partyButtons = new HBox(8, everyoneButton, clear);
        VBox partyColumn = new VBox(10, step(2, "Choose who gets it", selectedCount), partyButtons, tileScroll);
        partyColumn.getStyleClass().add("effects-pane");

        apply.setDefaultButton(true);
        apply.setOnAction(e -> applySelected());
        summary.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(summary, Priority.ALWAYS);
        Label three = new Label("3");
        three.getStyleClass().add("effects-step-number");
        HBox footer = new HBox(12, three, summary, apply);
        footer.getStyleClass().add("effects-footer");

        applyPage.setLeft(presetColumn);
        applyPage.setCenter(partyColumn);
        applyPage.setBottom(footer);
    }

    private void showApply() {
        applyTab.setSelected(true);
        content.setCenter(applyPage);
        renderPresets();
        renderSelection();
    }

    private void renderPresets() {
        String query = search.getText() == null ? "" : search.getText().strip().toLowerCase(Locale.ROOT);
        presetList.getChildren().clear();
        if (fileProblem != null) {
            Label problem = new Label(fileProblem + " Fix the file, then open this window again.");
            problem.setWrapText(true);
            problem.getStyleClass().add("effects-problem");
            presetList.getChildren().add(problem);
        }
        if (oneOff != null && (filter.equals("all") || filter.equals(oneOff.path("kind").asText()))) {
            section("One-off (not saved)");
            presetList.getChildren().add(presetRow(ONE_OFF, oneOff.path("name").asText(), oneOff.path("kind").asText(),
                    EffectRules.summary(oneOff), null,
                    () -> openEditor(EffectPresetEditor.Mode.ONE_OFF, null, oneOff)));
        }
        List<EffectPresets.Preset> shown = presets.stream()
                .filter(p -> filter.equals("all") || filter.equals(p.kind()))
                .filter(p -> query.isEmpty() || p.name().toLowerCase(Locale.ROOT).contains(query))
                .sorted(Comparator.comparing(p -> p.name().toLowerCase(Locale.ROOT))).toList();
        for (String kind : List.of("buff", "debuff")) {
            List<EffectPresets.Preset> group = shown.stream().filter(p -> p.kind().equals(kind)).toList();
            if (group.isEmpty()) continue;
            section(kind.equals("buff") ? "Buffs" : "Debuffs");
            for (EffectPresets.Preset preset : group)
                presetList.getChildren().add(presetRow(preset.id(), preset.name(), preset.kind(),
                        preset.valid() ? EffectRules.summary(preset.entry()) : null, preset.problem(),
                        () -> openEditor(EffectPresetEditor.Mode.EDIT, preset.id(), preset.definition())));
        }
        if (presets.isEmpty() && fileProblem == null && oneOff == null) {
            Label empty = new Label("No presets yet. Click \"New preset\" to make one; it is saved for this campaign.");
            empty.setWrapText(true);
            empty.getStyleClass().add("effects-summary");
            empty.setPadding(new Insets(8, 4, 0, 4));
            presetList.getChildren().add(empty);
        } else if (shown.isEmpty() && oneOff == null && !presets.isEmpty()) {
            Label none = new Label("No preset matches.");
            none.getStyleClass().add("effects-summary");
            none.setPadding(new Insets(8, 4, 0, 4));
            presetList.getChildren().add(none);
        }
    }

    private void section(String text) {
        Label label = new Label(text.toUpperCase(Locale.ROOT));
        label.getStyleClass().add("effects-section-label");
        presetList.getChildren().add(label);
    }

    private Node presetRow(String id, String name, String kind, String summaryText, String problem, Runnable edit) {
        Label nameLabel = new Label(name);
        nameLabel.getStyleClass().add("effects-name");
        Label line = new Label(problem == null ? summaryText : "Can't be used: " + problem);
        line.getStyleClass().add(problem == null ? "effects-summary" : "effects-problem");
        line.setWrapText(true);
        VBox text = new VBox(2, nameLabel, line);
        HBox.setHgrow(text, Priority.ALWAYS);
        text.setMinWidth(0);
        Button editButton = Icons.button(MaterialDesignP.PENCIL, id.equals(ONE_OFF) ? "Edit this one-off effect" : "Edit preset", edit);
        HBox row = new HBox(10, kindIcon(kind), text, editButton);
        row.getStyleClass().add("effects-preset");
        if (problem != null) row.getStyleClass().add("broken");
        if (id.equals(selected)) row.getStyleClass().add("selected");
        row.setOnMouseClicked(e -> {
            if (problem != null) {
                edit.run();
                return;
            }
            selected = id.equals(selected) ? null : id;
            renderPresets();
            renderSelection();
        });
        return row;
    }

    /** The name of the chosen effect, or null. */
    private String selectedName() {
        ObjectNode definition = selectedDefinition();
        return definition == null ? null : definition.path("name").asText().strip();
    }

    private void renderSelection() {
        String effectName = selectedName();
        for (Tile tile : tileById.values()) tile.update(effectName);
        selectedCount.setText(chosen.size() + " selected");
        List<String> names = party.stream().filter(a -> chosen.contains(a.getId())).map(Campaign.Actor::getName).toList();
        summary.getChildren().clear();
        if (effectName == null && names.isEmpty()) summary.getChildren().add(text("Choose an effect and at least one character.", false));
        else if (effectName == null) summary.getChildren().add(text("Now choose an effect on the left.", false));
        else if (names.isEmpty()) summary.getChildren().addAll(text(effectName, true), text(" — now choose who gets it.", false));
        else {
            String who = names.size() == party.size() && party.size() > 1 ? "the whole party"
                    : names.size() > 3 ? String.join(", ", names.subList(0, 3)) + " and " + (names.size() - 3) + " more"
                    : String.join(", ", names);
            summary.getChildren().addAll(text("Give ", false), text(effectName, true), text(" to ", false), text(who, true));
        }
        boolean ready = effectName != null && !names.isEmpty();
        apply.setDisable(!ready);
        apply.setText(ready ? "Apply to " + names.size() : "Apply");
    }

    private static Text text(String value, boolean strong) {
        Text text = new Text(value);
        text.getStyleClass().add("effects-footer-text");
        if (strong) text.getStyleClass().add("strong");
        return text;
    }

    private void applySelected() {
        ObjectNode definition = selectedDefinition();
        List<String> ids = party.stream().map(Campaign.Actor::getId).filter(chosen::contains).toList();
        if (definition == null || ids.isEmpty()) return;
        try {
            Map<String, ArrayNode> before = snapshot(ids);
            server.applyDmEffect(ids, definition, true);
            chosen.clear();
            reload();
            renderSelection();
            String name = definition.path("name").asText().strip();
            showToast("Gave " + name + " to " + count(ids.size()), () -> server.setDmEffects(before));
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            Dialogs.error(owner, "Could not apply the effect", String.valueOf(e.getMessage()));
        }
    }

    private static String count(int characters) {
        return characters == 1 ? "1 character" : characters + " characters";
    }

    /** A character tile of the Apply page: portrait, character and player name, its effects as dots, and a tick. */
    private final class Tile {
        final Campaign.Actor actor;
        final StackPane node = new StackPane();
        final StackPane check = new StackPane();
        final FlowPane dots = new FlowPane(3, 3);
        final Label has = new Label("has it — will refresh");

        Tile(Campaign.Actor actor) {
            this.actor = actor;
            Label name = new Label(actor.getName());
            name.getStyleClass().add("effects-name");
            name.setMaxWidth(110);
            Campaign.Player player = campaign.player(actor.getOwnerId());
            Label playerName = new Label(player == null ? "" : player.getName());
            playerName.getStyleClass().add("effects-player");
            has.getStyleClass().add("effects-has");
            VBox text = new VBox(1, name, playerName, dots, has);
            VBox.setMargin(dots, new Insets(3, 0, 0, 0));
            HBox body = new HBox(9, portrait(actor, 36), text);
            body.setAlignment(Pos.CENTER_LEFT);
            check.getStyleClass().add("effects-check");
            StackPane.setAlignment(check, Pos.TOP_RIGHT);
            node.getChildren().addAll(body, check);
            node.getStyleClass().add("effects-tile");
            node.setOnMouseClicked(e -> {
                if (!chosen.remove(actor.getId())) chosen.add(actor.getId());
                renderSelection();
            });
        }

        void update(String effectName) {
            boolean on = chosen.contains(actor.getId());
            node.getStyleClass().remove("selected");
            if (on) node.getStyleClass().add("selected");
            check.getChildren().setAll(on ? List.of(Icons.icon(MaterialDesignC.CHECK, 13)) : List.of());
            dots.getChildren().clear();
            List<String> names = new ArrayList<>();
            boolean hasIt = false;
            for (JsonNode effect : current.getOrDefault(actor.getId(), MAPPER.createArrayNode())) {
                Circle dot = new Circle(4);
                dot.getStyleClass().addAll("effects-dot", "debuff".equals(effect.path("kind").asText()) ? "debuff" : "buff");
                dots.getChildren().add(dot);
                String name = effect.path("name").asText();
                names.add(name);
                if (name.equals(effectName)) hasIt = true;
            }
            if (!names.isEmpty()) Tooltip.install(dots, new Tooltip(String.join(", ", names)));
            dots.setVisible(!names.isEmpty());
            dots.setManaged(!names.isEmpty());
            has.setVisible(hasIt);
            has.setManaged(hasIt);
        }
    }

    // ---------------------------------------------------------------- Active page

    private void buildActivePage() {
        Label heading = new Label("Running right now");
        heading.getStyleClass().add("effects-step");
        Label showBy = new Label("Show by");
        showBy.getStyleClass().add("effects-summary");
        HBox groupBar = switchBar(List.of(choice("Effect", null), choice("Character", null)));
        List<ToggleButton> groups = toggles(groupBar);
        groups.get(0).setOnAction(e -> {
            byCharacter = false;
            renderActive();
        });
        groups.get(1).setOnAction(e -> {
            byCharacter = true;
            renderActive();
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(8, heading, spacer, showBy, groupBar);
        header.setAlignment(Pos.CENTER_LEFT);
        ScrollPane list = scroll(activeList);
        VBox page = new VBox(10, header, list);
        VBox.setVgrow(list, Priority.ALWAYS);
        page.getStyleClass().add("effects-pane");
        activePage.setCenter(page);
    }

    private void showActive() {
        activeTab.setSelected(true);
        content.setCenter(activePage);
        reload();
        renderActive();
    }

    private record Running(Campaign.Actor actor, JsonNode effect) {
    }

    private void renderActive() {
        activeList.getChildren().clear();
        List<Running> running = new ArrayList<>();
        for (Campaign.Actor actor : everyone)
            for (JsonNode effect : current.getOrDefault(actor.getId(), MAPPER.createArrayNode())) running.add(new Running(actor, effect));
        if (running.isEmpty()) {
            Label none = new Label("No effects are running. Apply one on the Apply tab.");
            none.getStyleClass().add("effects-empty");
            none.setPadding(new Insets(20));
            activeList.getChildren().add(none);
            return;
        }
        if (byCharacter) {
            for (Campaign.Actor actor : everyone) {
                List<Running> own = running.stream().filter(r -> r.actor() == actor).toList();
                if (own.isEmpty()) continue;
                Campaign.Player player = campaign.player(actor.getOwnerId());
                Label name = new Label(actor.getName() + (player == null ? "" : "  ·  " + player.getName())
                        + (actor.isDisabled() ? "  (disabled)" : ""));
                name.getStyleClass().add("effects-name");
                FlowPane chips = new FlowPane(6, 6);
                for (Running r : own) {
                    Circle dot = new Circle(4);
                    dot.getStyleClass().addAll("effects-dot", "debuff".equals(r.effect().path("kind").asText()) ? "debuff" : "buff");
                    StackPane dotBox = new StackPane(dot);
                    dotBox.setPadding(new Insets(0, 0, 0, 6));
                    chips.getChildren().add(chip(dotBox, r.effect().path("name").asText(),
                            ends(r.effect()) + uses(r.effect()), r));
                }
                VBox main = new VBox(8, name, chips);
                chips.prefWrapLengthProperty().bind(main.widthProperty());
                HBox.setHgrow(main, Priority.ALWAYS);
                HBox card = new HBox(12, portrait(actor, 36), main);
                card.getStyleClass().add("effects-card");
                activeList.getChildren().add(card);
            }
            return;
        }
        Map<String, List<Running>> byEffect = new LinkedHashMap<>();
        for (Running r : running)
            byEffect.computeIfAbsent(r.effect().path("kind").asText() + "|" + r.effect().path("name").asText(), k -> new ArrayList<>()).add(r);
        for (List<Running> group : byEffect.values()) {
            JsonNode first = group.get(0).effect();
            Label name = new Label(first.path("name").asText());
            name.getStyleClass().add("effects-name");
            // The definition it came from: the preset of that name, or the one-off effect.
            String effectName = first.path("name").asText();
            JsonNode source = presets.stream().filter(p -> p.valid() && p.name().equals(effectName)).findFirst()
                    .map(p -> (JsonNode) p.entry())
                    .orElse(oneOff != null && oneOff.path("name").asText().strip().equals(effectName) ? oneOff : null);
            // A described effect shows only its description; otherwise its rules and when it ends.
            String description = source == null ? "" : source.path("text").asText("").strip();
            String what = source == null ? "" : rulesOnly(source);
            Label meta = new Label(!description.isEmpty() ? description
                    : (what.isEmpty() ? "" : what + " · ") + "ends: " + ends(first));
            meta.getStyleClass().add("effects-summary");
            meta.setWrapText(true);
            FlowPane chips = new FlowPane(6, 6);
            for (Running r : group)
                chips.getChildren().add(chip(portrait(r.actor(), 20), r.actor().getName(), uses(r.effect()), r));
            VBox main = new VBox(2, name, meta, chips);
            chips.prefWrapLengthProperty().bind(main.widthProperty());
            VBox.setMargin(chips, new Insets(6, 0, 0, 0));
            HBox.setHgrow(main, Priority.ALWAYS);
            main.setMinWidth(0);
            Button removeAll = new Button("Remove from all");
            removeAll.setOnAction(e -> remove(group));
            HBox card = new HBox(12, kindIcon(first.path("kind").asText()), main, removeAll);
            card.getStyleClass().add("effects-card");
            activeList.getChildren().add(card);
        }
    }

    private static String rulesOnly(JsonNode definition) {
        List<String> pieces = new ArrayList<>();
        for (JsonNode part : definition.path("parts")) pieces.add(EffectRules.sentence(part));
        return String.join(", ", pieces);
    }

    private static String ends(JsonNode effect) {
        String label = EffectRules.durationLabel(effect.path("until").asText("manual"));
        return label.equals("Until I remove it") ? "when you remove it" : label.substring(0, 1).toLowerCase() + label.substring(1);
    }

    private String uses(JsonNode effect) {
        Integer left = usesLeft.get(effect.path("id").asText());
        return left == null ? "" : (left == 1 ? " · 1 use left" : " · " + left + " uses left");
    }

    private HBox chip(Node graphic, String name, String detail, Running running) {
        Label nameLabel = new Label(name);
        Label detailLabel = new Label(detail.startsWith(" · ") ? detail.substring(1) : detail.isEmpty() ? "" : "· " + detail);
        detailLabel.getStyleClass().add("effects-player");
        Button remove = Icons.button(MaterialDesignC.CLOSE, "Remove " + running.effect().path("name").asText()
                + " from " + running.actor().getName(), () -> remove(List.of(running)));
        remove.getStyleClass().add("danger");
        HBox chip = new HBox(6, graphic, nameLabel);
        if (!detailLabel.getText().isEmpty()) chip.getChildren().add(detailLabel);
        chip.getChildren().add(remove);
        chip.getStyleClass().add("effects-chip");
        return chip;
    }

    private void remove(List<Running> removed) {
        try {
            Set<String> actorIds = new LinkedHashSet<>();
            for (Running r : removed) actorIds.add(r.actor().getId());
            Map<String, ArrayNode> before = snapshot(actorIds);
            Map<String, ArrayNode> after = new LinkedHashMap<>();
            for (var entry : before.entrySet()) {
                ArrayNode kept = MAPPER.createArrayNode();
                for (JsonNode effect : entry.getValue()) {
                    boolean gone = removed.stream().anyMatch(r -> r.actor().getId().equals(entry.getKey())
                            && r.effect().path("id").asText().equals(effect.path("id").asText()));
                    if (!gone) kept.add(effect);
                }
                after.put(entry.getKey(), kept);
            }
            server.setDmEffects(after);
            reload();
            renderActive();
            String name = removed.get(0).effect().path("name").asText();
            boolean sameEffect = removed.stream().allMatch(r -> r.effect().path("name").asText().equals(name));
            String who = removed.size() == 1 ? removed.get(0).actor().getName() : count(actorIds.size());
            showToast("Removed " + (sameEffect ? name : "effects") + " from " + who, () -> server.setDmEffects(before));
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            Dialogs.error(owner, "Could not remove the effect", String.valueOf(e.getMessage()));
            reload();
            renderActive();
        }
    }

    // ---------------------------------------------------------------- undo message

    private interface Undo {
        void run() throws IOException;
    }

    private void showToast(String message, Undo undo) {
        Label label = new Label(message);
        toast.getChildren().setAll(label);
        if (undo != null) {
            Button undoButton = new Button("Undo");
            undoButton.setGraphic(Icons.icon(MaterialDesignU.UNDO, 15));
            undoButton.setOnAction(e -> {
                toast.setVisible(false);
                try {
                    undo.run();
                } catch (IllegalArgumentException | IllegalStateException | IOException ex) {
                    Dialogs.error(owner, "Could not undo", String.valueOf(ex.getMessage()));
                }
                reload();
                if (content.getCenter() == activePage) renderActive();
                else renderSelection();
            });
            toast.getChildren().add(undoButton);
        }
        toast.setVisible(true);
        toastTimer.playFromStart();
    }

    // ---------------------------------------------------------------- editor and presets file

    private void openEditor(EffectPresetEditor.Mode mode, String id, JsonNode definition) {
        applyTab.setSelected(true);
        toast.setVisible(false);
        editor.open(mode, id, definition);
        content.setCenter(editor);
    }

    private final class EditorActions implements EffectPresetEditor.Actions {
        @Override
        public void back() {
            showApply();
        }

        @Override
        public String save(String id, ObjectNode definition, boolean thenChooseWho) {
            // Re-read the file so hand edits made while the window was open are kept.
            EffectPresets.Loaded fresh = EffectPresets.read(presetsFile);
            if (fresh.problem() != null) return "Fix " + EffectPresets.FILE + " first: " + fresh.problem();
            String name = definition.path("name").asText().strip();
            for (EffectPresets.Preset other : fresh.presets())
                if (!other.id().equals(id) && other.name().equalsIgnoreCase(name))
                    return "A preset called \"" + other.name() + "\" already exists. Choose another name.";
            EffectPresets.Preset saved = EffectPresets.create(id, definition, fresh.presets());
            List<EffectPresets.Preset> list = new ArrayList<>(fresh.presets());
            int index = -1;
            for (int i = 0; i < list.size(); i++) if (list.get(i).id().equals(saved.id())) index = i;
            if (index >= 0) list.set(index, saved);
            else list.add(saved);
            try {
                EffectPresets.write(presetsFile, list);
            } catch (IOException e) {
                return "Could not save " + EffectPresets.FILE + ": " + e.getMessage();
            }
            readPresets();
            selected = saved.id();
            showApply();
            if (!thenChooseWho) showToast("Saved preset " + saved.name(), null);
            return null;
        }

        @Override
        public void delete(String id) {
            EffectPresets.Preset preset = preset(id);
            if (preset == null) return;
            if (!Dialogs.confirmDanger(owner, "Delete preset", "Delete \"" + preset.name() + "\"?",
                    "It is removed from " + EffectPresets.FILE + ". Effects already given to characters stay.", "Delete"))
                return;
            EffectPresets.Loaded fresh = EffectPresets.read(presetsFile);
            if (fresh.problem() != null) {
                Dialogs.error(owner, "Could not delete the preset", "Fix " + EffectPresets.FILE + " first: " + fresh.problem());
                return;
            }
            try {
                EffectPresets.write(presetsFile, fresh.presets().stream().filter(p -> !p.id().equals(id)).toList());
            } catch (IOException e) {
                Dialogs.error(owner, "Could not delete the preset", String.valueOf(e.getMessage()));
                return;
            }
            readPresets();
            if (id.equals(selected)) selected = null;
            showApply();
            showToast("Deleted preset " + preset.name(), null);
        }

        @Override
        public String useOneOff(ObjectNode definition) {
            DmCustomEffects.create(definition);
            oneOff = definition;
            selected = ONE_OFF;
            showApply();
            return null;
        }
    }

    /** Shows the presets file (or the campaign folder, before the first save) in the system's file explorer. */
    private void showFile() {
        if (presetsFile == null) return;
        Path file = presetsFile;
        Thread thread = new Thread(() -> {
            try {
                Files.createDirectories(file.getParent());
                boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
                if (windows && Files.isRegularFile(file)) new ProcessBuilder("explorer.exe", "/select," + file.toAbsolutePath()).start();
                else if (java.awt.Desktop.isDesktopSupported()) java.awt.Desktop.getDesktop().open(file.getParent().toFile());
            } catch (IOException | RuntimeException e) {
                javafx.application.Platform.runLater(() -> Dialogs.error(owner, "Could not open the folder", String.valueOf(e.getMessage())));
            }
        }, "effect-presets-folder");
        thread.setDaemon(true);
        thread.start();
    }
}
