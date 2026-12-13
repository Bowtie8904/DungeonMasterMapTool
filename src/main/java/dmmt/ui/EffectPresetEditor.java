package dmmt.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dmmt.fx.Icons;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.materialdesign2.MaterialDesignA;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignD;

import java.util.ArrayList;
import java.util.List;

/**
 * The preset editor page of the Effects window: name and Buff/Debuff, an optional token icon, the rules as plain sentences ({@link EffectRules}),
 * how long the effect lasts and an optional use limit, a note for the player, and a live "Players will see" preview.
 */
final class EffectPresetEditor extends BorderPane {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** What the editor makes: a new preset, a change to a saved one, or a one-off effect that is not saved. */
    enum Mode { NEW, EDIT, ONE_OFF }

    /** What the window does with the editor's buttons. */
    interface Actions {
        void back();

        /** Saves the definition as the preset {@code id} (null: a new one); returns an error, or null when saved. */
        String save(String id, ObjectNode definition, boolean thenChooseWho);

        void delete(String id);

        /** Uses the one-off definition for the Apply page; returns an error, or null. */
        String useOneOff(ObjectNode definition);
    }

    private final Actions actions;
    private Mode mode;
    private String id;
    private final Label title = new Label();
    private final TextField name = new TextField();
    private final List<ToggleButton> kind;
    private final ConditionIconPicker icon = new ConditionIconPicker(true);
    private final VBox rules = new VBox(6);
    private final List<EffectRules.Row> rows = new ArrayList<>();
    private final List<ToggleButton> duration;
    private final CheckBox limited = new CheckBox("Ends early after a number of uses");
    private final EffectRules.Stepper uses = new EffectRules.Stepper(1, 100, 1, false, false);
    private final ComboBox<String> usesOn = EffectRules.combo(EffectRules.USES_ON, "selected");
    private final TextArea note = new TextArea();
    private final VBox preview = new VBox(5);
    private final Label error = new Label();
    private final Button delete;
    private final Button duplicate;
    private final Button saveOnly = new Button("Save preset");
    private final Button saveAndChoose = new Button();

    EffectPresetEditor(Actions actions) {
        this.actions = actions;
        getStyleClass().add("effects-window");

        Button back = Icons.button(MaterialDesignA.ARROW_LEFT, "Back to Apply", actions::back);
        title.getStyleClass().add("effects-name");
        HBox heading = new HBox(6, back, title);
        heading.setAlignment(Pos.CENTER_LEFT);

        name.setPromptText("For example: Bless");
        name.setPrefColumnCount(18);
        HBox kindBar = DmEffectsDialog.switchBar(List.of(
                DmEffectsDialog.choice("Buff", MaterialDesignA.ARROW_UP_BOLD), DmEffectsDialog.choice("Debuff", MaterialDesignA.ARROW_DOWN_BOLD)));
        kind = DmEffectsDialog.toggles(kindBar);
        HBox nameRow = new HBox(10, name, kindBar);
        nameRow.setAlignment(Pos.CENTER_LEFT);

        GridPane adders = new GridPane();
        adders.setHgap(8);
        adders.setVgap(8);
        for (int i = 0; i < 3; i++) {
            ColumnConstraints column = new ColumnConstraints();
            column.setPercentWidth(100 / 3.0);
            adders.getColumnConstraints().add(column);
        }
        int index = 0;
        for (EffectRules.Kind ruleKind : EffectRules.Kind.values()) {
            Label heading2 = new Label(ruleKind.title);
            heading2.setStyle("-fx-font-weight: bold;");
            Label example = new Label(ruleKind.example);
            example.getStyleClass().add("effects-player");

            StackPane icon = new StackPane(Icons.icon(ruleKind.icon));
            icon.getStyleClass().add("effects-rule-icon");
            HBox content = new HBox(9, icon, new VBox(2, heading2, example));
            Button adder = new Button();
            adder.setGraphic(content);
            adder.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            adder.getStyleClass().add("effects-adder");
            adder.setMaxWidth(Double.MAX_VALUE);
            // A fixed height: the wrapped example would otherwise let the grid stretch the boxes.
            adder.setMinHeight(58);
            adder.setPrefHeight(58);
            adder.setMaxHeight(58);
            adder.setOnAction(e -> addRow(ruleKind, null));
            adders.add(adder, index % 3, index / 3);
            index++;
        }
        Label addHint = new Label("Add a rule:");
        addHint.getStyleClass().add("effects-summary");

        HBox durationBar = DmEffectsDialog.switchBar(EffectRules.DURATIONS.keySet().stream()
                .map(label -> DmEffectsDialog.choice(label, null)).toList());
        duration = DmEffectsDialog.toggles(durationBar);
        FlowPane usesRow = new FlowPane(8, 6, EffectRules.label("Ends after"), uses, EffectRules.label("use(s), counted when"), usesOn);
        usesRow.setAlignment(Pos.CENTER_LEFT);
        usesRow.visibleProperty().bind(limited.selectedProperty());
        usesRow.managedProperty().bind(limited.selectedProperty());
        VBox durationBox = new VBox(10, durationBar, limited, usesRow);

        note.setPrefRowCount(2);
        note.setWrapText(true);
        note.setPromptText("For example: Add 1d4 to your next attack roll. The bard's song still rings in your ears.");

        VBox form = new VBox(18,
                heading,
                field("Name", nameRow),
                field("Icon on the token (optional)", new VBox(4, icon, iconHint())),
                field("What does it do?", new VBox(6, rules, addHint, adders)),
                field("How long does it last?", durationBox),
                field("Description (optional)", new VBox(4, note, descriptionHint())));
        form.setPadding(new Insets(14, 18, 18, 18));
        ScrollPane formScroll = new ScrollPane(form);
        formScroll.setFitToWidth(true);
        formScroll.getStyleClass().add("effects-list");

        Label previewTitle = new Label("PLAYERS WILL SEE");
        previewTitle.getStyleClass().add("effects-section-label");
        preview.getStyleClass().add("effects-preview-card");
        Label fileHint = new Label("Presets are saved in this campaign's " + dmmt.online.EffectPresets.FILE
                + ". Editing a preset doesn't change copies that are already applied.");
        fileHint.setWrapText(true);
        fileHint.getStyleClass().add("effects-player");
        VBox side = new VBox(8, previewTitle, preview, fileHint);
        VBox.setMargin(fileHint, new Insets(8, 0, 0, 0));
        side.getStyleClass().add("effects-preview");
        side.setPrefWidth(290);
        side.setMinWidth(240);

        delete = Icons.button(MaterialDesignD.DELETE_OUTLINE, "Delete this preset", () -> actions.delete(id));
        delete.getStyleClass().add("danger");
        duplicate = Icons.button(MaterialDesignC.CONTENT_COPY, "Duplicate: make a new preset from this one", this::duplicate);
        Button cancel = new Button("Cancel");
        cancel.setOnAction(e -> actions.back());
        cancel.setCancelButton(true);
        saveOnly.setOnAction(e -> save(false));
        saveAndChoose.setDefaultButton(true);
        saveAndChoose.setOnAction(e -> save(true));
        error.getStyleClass().add("effects-error");
        error.setWrapText(true);
        error.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(error, Priority.ALWAYS);
        HBox footer = new HBox(8, delete, duplicate, error, cancel, saveOnly, saveAndChoose);
        footer.getStyleClass().add("effects-footer");

        BorderPane body = new BorderPane(formScroll);
        body.setRight(side);
        setCenter(body);
        setBottom(footer);

        name.textProperty().addListener((o, a, b) -> refreshPreview());
        note.textProperty().addListener((o, a, b) -> refreshPreview());
        limited.selectedProperty().addListener((o, a, b) -> refreshPreview());
        usesOn.valueProperty().addListener((o, a, b) -> refreshPreview());
        uses.onChange = this::refreshPreview;
        for (ToggleButton toggle : kind) toggle.selectedProperty().addListener((o, a, b) -> refreshPreview());
        for (ToggleButton toggle : duration) toggle.selectedProperty().addListener((o, a, b) -> refreshPreview());
    }

    private static Label iconHint() {
        Label hint = new Label("Shown on the character's token while the effect lasts, like a custom condition.");
        hint.setWrapText(true);
        hint.getStyleClass().add("effects-player");
        return hint;
    }

    private static Label descriptionHint() {
        Label hint = new Label("Write what the effect does in your own words. It replaces the list of rules in the text players read.");
        hint.setWrapText(true);
        hint.getStyleClass().add("effects-player");
        return hint;
    }

    private static VBox field(String label, javafx.scene.Node content) {
        Label heading = new Label(label);
        heading.getStyleClass().add("effects-field-label");
        return new VBox(6, heading, content);
    }

    /** Shows the editor for a new preset, a saved one ({@code id} and its definition), or a one-off effect. */
    void open(Mode mode, String id, JsonNode definition) {
        this.mode = mode;
        this.id = mode == Mode.EDIT ? id : null;
        JsonNode d = definition == null ? MAPPER.createObjectNode() : definition;
        name.setText(d.path("name").asText(""));
        kind.get("debuff".equals(d.path("kind").asText()) ? 1 : 0).setSelected(true);
        icon.select(d.path("iconId").asText(null));
        String until = d.path("until").asText("scene");
        String untilLabel = EffectRules.durationLabel(until);
        duration.stream().filter(t -> t.getText().equals(untilLabel)).findFirst().orElse(duration.get(1)).setSelected(true);
        int count = d.path("uses").asInt(0);
        limited.setSelected(count > 0);
        uses.set(Math.max(1, count));
        usesOn.setValue(EffectRules.key(EffectRules.USES_ON, d.path("consumeOn").asText("selected"), usesOn.getItems().get(0)));
        note.setText(d.path("text").asText(""));
        rows.clear();
        rules.getChildren().clear();
        for (JsonNode part : d.path("parts")) {
            EffectRules.Kind ruleKind = EffectRules.Kind.of(part.path("type").asText());
            if (ruleKind != null) addRow(ruleKind, part);
        }
        error.setText("");
        updateMode();
        refreshPreview();
    }

    private void updateMode() {
        title.setText(switch (mode) {
            case NEW -> "New preset";
            case EDIT -> "Edit preset";
            case ONE_OFF -> "One-off effect (not saved)";
        });
        boolean saved = mode == Mode.EDIT;
        delete.setVisible(saved);
        duplicate.setVisible(saved);
        saveOnly.setVisible(mode != Mode.ONE_OFF);
        saveOnly.setManaged(mode != Mode.ONE_OFF);
        saveAndChoose.setText(mode == Mode.ONE_OFF ? "Choose who" : "Save and choose who");
    }

    private void duplicate() {
        mode = Mode.NEW;
        id = null;
        name.setText(name.getText().strip() + " (copy)");
        updateMode();
    }

    private void addRow(EffectRules.Kind ruleKind, JsonNode part) {
        EffectRules.Row[] holder = new EffectRules.Row[1];
        holder[0] = EffectRules.row(ruleKind, part, () -> {
            rows.remove(holder[0]);
            rules.getChildren().remove(holder[0].node);
            refreshPreview();
        });
        holder[0].changed = this::refreshPreview;
        rows.add(holder[0]);
        rules.getChildren().add(holder[0].node);
        refreshPreview();
    }

    /** The effect definition of the form; a field the effect cannot use throws with a reason. */
    ObjectNode definition() {
        ObjectNode definition = MAPPER.createObjectNode();
        definition.put("name", name.getText().strip()).put("kind", kind.get(1).isSelected() ? "debuff" : "buff")
                .put("until", EffectRules.DURATIONS.get(selected(duration).getText())).put("text", note.getText().strip());
        if (icon.selected() != null) definition.put("iconId", icon.selected());
        if (limited.isSelected()) definition.put("uses", uses.value()).put("consumeOn", EffectRules.USES_ON.get(usesOn.getValue()));
        ArrayNode parts = definition.putArray("parts");
        for (EffectRules.Row row : rows) parts.add(row.part());
        return definition;
    }

    private void save(boolean thenChooseWho) {
        if (name.getText().isBlank()) {
            error.setText("Give the effect a name.");
            return;
        }
        if (rows.isEmpty()) {
            error.setText("Add at least one rule: click one of the boxes under \"What does it do?\".");
            return;
        }
        String problem;
        try {
            ObjectNode definition = definition();
            problem = mode == Mode.ONE_OFF ? actions.useOneOff(definition) : actions.save(id, definition, thenChooseWho);
        } catch (IllegalArgumentException e) {
            problem = e.getMessage();
        }
        error.setText(problem == null ? "" : problem);
    }

    private static ToggleButton selected(List<ToggleButton> toggles) {
        return toggles.stream().filter(ToggleButton::isSelected).findFirst().orElse(toggles.get(0));
    }

    private void refreshPreview() {
        boolean debuff = kind.get(1).isSelected();
        preview.getStyleClass().remove("debuff");
        if (debuff) preview.getStyleClass().add("debuff");
        Label nameLabel = new Label(name.getText().isBlank() ? "Unnamed" : name.getText().strip());
        nameLabel.getStyleClass().add("effects-name");
        Label kindTag = tag(debuff ? "Debuff" : "Buff", debuff ? "debuff" : null);
        HBox header = new HBox(6, nameLabel, kindTag);
        header.setAlignment(Pos.CENTER_LEFT);
        if (limited.isSelected()) header.getChildren().add(tag(uses.value() + "/" + uses.value() + " uses", "neutral"));
        String until = selected(duration).getText();
        Label ends = new Label("Ends: " + until.substring(0, 1).toLowerCase() + until.substring(1)
                + (limited.isSelected() ? " or after " + uses.value() + " use(s)" : ""));
        ends.getStyleClass().add("effects-player");
        ends.setWrapText(true);
        preview.getChildren().setAll(header, ends);
        // A description replaces the list of rules in the text; the sheet still shows the modifier badges and buttons.
        boolean described = !note.getText().isBlank();
        if (described) {
            Label description = new Label(note.getText().strip());
            description.setWrapText(true);
            VBox.setMargin(description, new Insets(4, 0, 0, 0));
            preview.getChildren().add(description);
        }
        List<String> buttons = new ArrayList<>();
        List<String> badges = new ArrayList<>();
        for (EffectRules.Row row : rows) {
            String text;
            try {
                ObjectNode part = row.part();
                if ("action".equals(part.path("type").asText())) {
                    buttons.add(part.path("label").asText());
                    continue;
                }
                String badge = EffectRules.badge(part);
                if (badge != null) badges.add(badge);
                text = EffectRules.sentence(part);
            } catch (IllegalArgumentException e) {
                text = "…";
            }
            if (described) continue;
            Label line = new Label("•  " + text);
            line.setWrapText(true);
            preview.getChildren().add(line);
        }
        if (described && !badges.isEmpty()) {
            FlowPane badgeRow = new FlowPane(6, 6);
            for (String badge : badges) badgeRow.getChildren().add(tag(badge, "neutral"));
            VBox.setMargin(badgeRow, new Insets(4, 0, 0, 0));
            preview.getChildren().add(badgeRow);
        }
        if (!buttons.isEmpty()) {
            FlowPane buttonRow = new FlowPane(6, 6);
            for (String label : buttons) {
                Label button = new Label(label.isBlank() ? "…" : label);
                button.getStyleClass().add("effects-sheet-button");
                buttonRow.getChildren().add(button);
            }
            VBox.setMargin(buttonRow, new Insets(4, 0, 0, 0));
            preview.getChildren().add(buttonRow);
        }
    }

    static Label tag(String text, String style) {
        Label tag = new Label(text);
        tag.getStyleClass().add("effects-tag");
        if (style != null) tag.getStyleClass().add(style);
        return tag;
    }
}
