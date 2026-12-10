package dmmt.render;

import dmmt.model.AdversaryMarkerColors;
import dmmt.model.DmProject;
import dmmt.model.TokenConditionIcons;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import static dmmt.render.CanvasMapRenderer.*;

/**
 * Tokens and what is drawn on them: the artwork, the defeated cross, condition badges, and the HUD (HP and
 * Stress bars, Armor and Hope counters, an adversary's Difficulty target and threshold badge, name label, hidden badge).
 */
final class TokenDecorations {
    private final CanvasMapRenderer renderer;
    static final Map<String, Image> CONDITION_ICONS = new ConcurrentHashMap<>();
    String resourceCampaignId;
    Map<String, TokenResources> actorResources = Map.of();

    TokenDecorations(CanvasMapRenderer renderer) {
        this.renderer = renderer;
    }

    void setActorResources(String campaignId, Map<String, ? extends TokenResources> values) {
        resourceCampaignId = campaignId;
        actorResources = Map.copyOf(values);
    }

    TokenResources resourcesOf(DmProject.TokenInstance token) {
        return token.getActorId() != null && resourceCampaignId != null && resourceCampaignId.equals(token.getCampaignId())
                ? actorResources.get(token.getActorId()) : null;
    }

    /** HUD data for the DM canvas: player actor resources, or the adversary's marked HP/Stress, Difficulty and thresholds. */
    TokenResources hudOf(DmProject project, DmProject.TokenInstance token) {
        var resources = resourcesOf(token);
        if (resources != null) return resources;
        DmProject.TokenDefinition definition = project.getTokenDefinitions().get(token.getDefinitionId());
        return definition == null ? null : adversaryResources(definition, token);
    }

    record TokenDecorationState(double x, double y, double size, double rotation, DmProject.TokenShape shape,
                                boolean playerVisible, boolean nameVisible, String name,
                                TokenResources resources) {
    }

    record TokenState(String id, double x, double y, double size, double rotation, String image, String color,
                      DmProject.TokenShape shape, boolean border, boolean visible, List<String> conditions, boolean dead) {
        static TokenState of(DmProject.TokenInstance token, DmProject project) {
            var definition = project.getTokenDefinitions().get(token.getDefinitionId());
            return new TokenState(token.getDefinitionId(), token.getX(), token.getY(), token.effectiveSizeTiles(), token.getRotationDeg(),
                    definition == null ? null : definition.getImage(), definition == null ? null : definition.getColor(),
                    definition == null ? null : definition.getShape(), definition != null && definition.isBorder(),
                    token.isPlayerVisible(), conditionState(token), isDefeated(token));
        }
    }

    /** Whether the token has the Hidden condition (from an Online Play effect or set by the DM). */
    static boolean hasHiddenCondition(DmProject.TokenInstance token) {
        return token.getConditions() != null && token.getConditions().stream()
                .anyMatch(condition -> condition != null && "hidden".equals(condition.getType()));
    }

    static boolean isDefeated(DmProject.TokenInstance token) {
        return token.getAdversaryState() != null && token.getAdversaryState().isDead();
    }

    static void drawDefeatedCross(GraphicsContext gc, double diameter) {
        double half = diameter * .4;
        gc.save();
        gc.setLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        gc.setLineWidth(Math.max(3, diameter * .12));
        gc.setStroke(Color.color(0, 0, 0, .75));
        gc.strokeLine(-half, -half, half, half);
        gc.strokeLine(-half, half, half, -half);
        gc.setLineWidth(Math.max(2, diameter * .07));
        gc.setStroke(Color.web("#e53935"));
        gc.strokeLine(-half, -half, half, half);
        gc.strokeLine(-half, half, half, -half);
        gc.restore();
    }

    static List<String> conditionState(DmProject.TokenInstance token) {
        return token.getConditions() == null ? List.of() : token.getConditions().stream()
                .filter(Objects::nonNull)
                .map(condition -> Objects.toString(condition.getId(), "") + ":"
                        + Objects.toString(condition.getType(), "") + ":" + Objects.toString(condition.getName(), ""))
                .toList();
    }

    void drawTokens(GraphicsContext gc, DmProject project, double width, double height,
                    DmProject.CameraState camera, boolean playerMode, boolean decorations) {
        for (DmProject.TokenInstance token : project.getTokens()) {
            if (playerMode && !token.isPlayerVisible()) continue;
            DmProject.TokenDefinition definition = project.getTokenDefinitions().get(token.getDefinitionId());
            if (definition == null) continue;
            double x = renderer.worldToScreenX(token.getX(), width, camera);
            double y = renderer.worldToScreenY(token.getY(), height, camera);
            double diameter = token.effectiveSizeTiles() * project.getMap().getGrid().getPixelsPerCell() * camera.getZoom();
            double radius = TokenGeometry.halfExtent(project, token) * camera.getZoom();
            if (x + radius < 0 || y + radius < 0 || x - radius > width || y - radius > height) continue;
            if (!decorations) {
                gc.save();
                // The DM sees tokens hidden from the players, and tokens with the Hidden condition, faded.
                if (!playerMode && (!token.isPlayerVisible() || hasHiddenCondition(token))) gc.setGlobalAlpha(.55);
                gc.translate(x, y);
                gc.rotate(token.getRotationDeg());
                TokenArt.draw(gc, definition, 0, 0, diameter);
                if (isDefeated(token)) {
                    gc.rotate(-token.getRotationDeg());
                    drawDefeatedCross(gc, diameter);
                }
                gc.restore();
            }
            if (!decorations) drawTokenConditionBadges(gc, token, x, y, radius);
            if (decorations) {
                gc.save();
                var resources = hudOf(project, token);
                double labelY = y + radius + 3;
                if (resources != null) {
                    double scale = Math.min(1, diameter / 64);
                    double barWidth = Math.min(56, diameter - 48 * scale);
                    double barY = y + diameter / 2 - 22 * scale;
                    drawResourceBar(gc, x, barY, barWidth, scale, resources.hp(), resources.maxHp(), Color.web("#ef5350"));
                    drawResourceBar(gc, x, barY + 10 * scale, barWidth, scale, resources.stress(), resources.maxStress(),
                            Color.web("#ab7df0"));
                    double counterOffset = barWidth / 2 + 12 * scale;
                    if (resources.armor() != null)
                        drawResourceCounter(gc, x - counterOffset, barY, scale, resources.armor(),
                                resources.adversary() ? CounterIcon.DIFFICULTY : CounterIcon.ARMOR);
                    if (resources.hope() != null)
                        drawResourceCounter(gc, x + counterOffset, barY, scale, resources.hope(), CounterIcon.HOPE);
                    else if (resources.majorThreshold() != null && resources.severeThreshold() != null)
                        drawThresholdBadge(gc, x + counterOffset, barY, scale,
                                resources.majorThreshold(), resources.severeThreshold());
                }
                var marker = AdversaryMarkerColors.isAdversary(project, token)
                        ? AdversaryMarkerColors.of(token.getMarkerColor()) : null;
                if (marker != null) drawMarkerArc(gc, x, y, diameter, Color.web(marker.hex()));
                if (!token.isPlayerVisible()) {
                    renderer.overlayPass.drawHiddenBadge(gc, x, y);
                }
                if (token.isNameVisible()) {
                    gc.setFont(javafx.scene.text.Font.font(12));
                    gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                    gc.setFill(Color.color(0, 0, 0, .85));
                    double labelWidth = Math.max(40, definition.getName().length() * 7 + 12);
                    gc.fillRoundRect(x - labelWidth / 2, labelY, labelWidth, 20, 5, 5);
                    gc.setFill(Color.WHITE);
                    gc.setTextBaseline(VPos.BASELINE);
                    gc.fillText(definition.getName(), x, labelY + 14);
                }
                gc.restore();
            }
        }
    }

    /**
     * The DM-only marker color of an adversary: a short arc on the top-left of the token's rim (the top right holds the
     * condition badges, the bottom the HUD), outlined in near-black so it reads on any artwork and beside the token's border.
     */
    static void drawMarkerArc(GraphicsContext gc, double x, double y, double diameter, Color color) {
        double scale = Math.min(1, diameter / 64);
        double r = diameter / 2 + 1;
        gc.save();
        gc.setLineCap(StrokeLineCap.ROUND);
        gc.setLineWidth(Math.max(6, 8 * scale));
        gc.setStroke(Color.web("#0b0d10"));
        gc.strokeArc(x - r, y - r, 2 * r, 2 * r, MARKER_ARC_START, MARKER_ARC_EXTENT, javafx.scene.shape.ArcType.OPEN);
        gc.setLineWidth(Math.max(3.5, 5 * scale));
        gc.setStroke(color);
        gc.strokeArc(x - r, y - r, 2 * r, 2 * r, MARKER_ARC_START, MARKER_ARC_EXTENT, javafx.scene.shape.ArcType.OPEN);
        gc.restore();
    }

    /** The marker arc in JavaFX degrees (counter-clockwise from 3 o'clock): from about 11 to 9:30 on the clock face. */
    static final double MARKER_ARC_START = 104.4;
    static final double MARKER_ARC_EXTENT = 61.2;

    /**
     * DM-only HUD data for adversary tokens: marked HP/Stress slots, Difficulty in the target and the damage thresholds
     * in the badge on the right.
     */
    static TokenResources adversaryResources(DmProject.TokenDefinition definition,
                                                  DmProject.TokenInstance token) {
        var adversary = definition.getAdversary();
        if (adversary == null) return null;
        var state = token.getAdversaryState();
        int hp = Math.max(0, adversary.getMaxHp());
        int stress = Math.max(0, adversary.getMaxStress());
        int[] thresholds = parseThresholds(adversary.getDamageThresholds());
        return new TokenResources.AdversaryValues(
                state == null ? 0 : Math.min(hp, Math.max(0, state.getMarkedHp())), hp,
                state == null ? 0 : Math.min(stress, Math.max(0, state.getMarkedStress())), stress,
                adversary.getDifficulty(), null,
                thresholds == null ? null : thresholds[0], thresholds == null ? null : thresholds[1]);
    }

    /** Major and Severe from a statblock's "8/15"; null for "None" (Minions), blank or malformed text. */
    static int[] parseThresholds(String text) {
        if (text == null) return null;
        String[] parts = text.split("/", -1);
        if (parts.length != 2) return null;
        try {
            int major = Integer.parseInt(parts[0].trim());
            int severe = Integer.parseInt(parts[1].trim());
            return major < 0 || severe < 0 ? null : new int[]{major, severe};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A red disc with an inner ring and the Difficulty in white, in the counter's unscaled 20 x 22 box. */
    private static void drawDifficultyTarget(GraphicsContext gc, int value) {
        gc.setFill(Color.web("#c94c4c"));
        gc.fillOval(-10.5, -10.5, 21, 21);
        gc.setStroke(Color.web("#151a20"));
        gc.setLineWidth(.7);
        gc.strokeOval(-10.5, -10.5, 21, 21);
        gc.setStroke(Color.color(1, 1, 1, .35));
        gc.setLineWidth(1);
        gc.strokeOval(-7.6, -7.6, 15.2, 15.2);
        gc.setFont(Font.font("System", FontWeight.BOLD, 14));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        String text = Integer.toString(value);
        gc.setStroke(Color.color(0, 0, 0, .85));
        gc.setLineWidth(2.3);
        gc.strokeText(text, 0, 0, 16);
        gc.setFill(Color.WHITE);
        gc.fillText(text, 0, 0, 16);
    }

    /** Major (orange) over Severe (red) on a dark plate the size of the Difficulty shield, beside the HP/Stress bars. */
    void drawThresholdBadge(GraphicsContext gc, double x, double y, double scale, int major, int severe) {
        gc.save();
        gc.translate(x, y + 9.5 * scale);
        gc.scale(scale, scale);
        gc.setFill(Color.web("#151a20"));
        gc.fillRoundRect(-10, -11, 20, 22, 6, 6);
        gc.setStroke(Color.color(1, 1, 1, .55));
        gc.setLineWidth(.6);
        gc.strokeRoundRect(-10, -11, 20, 22, 6, 6);
        gc.setStroke(Color.color(1, 1, 1, .3));
        gc.strokeLine(-7, 0, 7, 0);
        gc.setFont(Font.font("System", FontWeight.BOLD, 9.5));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setFill(Color.web("#ff9f43"));
        gc.fillText(Integer.toString(major), 0, -5.2, 18);
        gc.setFill(Color.web("#ff6b66"));
        gc.fillText(Integer.toString(severe), 0, 5.5, 18);
        gc.restore();
    }

    /** The counters beside the HUD bars: a player's Armor shield and Hope star, an adversary's Difficulty target. */
    enum CounterIcon { ARMOR, HOPE, DIFFICULTY }

    void drawResourceCounter(GraphicsContext gc, double x, double y, double scale, int value, CounterIcon icon) {
        gc.save();
        gc.translate(x, y + 9.5 * scale);
        gc.scale(scale, scale);
        if (icon == CounterIcon.DIFFICULTY) {
            drawDifficultyTarget(gc, value);
            gc.restore();
            return;
        }
        boolean hope = icon == CounterIcon.HOPE;
        gc.beginPath();
        if (hope) {
            for (int i = 0; i < 10; i++) {
                double angle = -Math.PI / 2 + i * Math.PI / 5;
                double radius = i % 2 == 0 ? 11 : 6.5;
                double px = Math.cos(angle) * radius, py = Math.sin(angle) * radius;
                if (i == 0) gc.moveTo(px, py);
                else gc.lineTo(px, py);
            }
        } else {
            gc.moveTo(-10, -11);
            gc.lineTo(10, -11);
            gc.lineTo(10, 1);
            gc.quadraticCurveTo(10, 7, 0, 11);
            gc.quadraticCurveTo(-10, 7, -10, 1);
        }
        gc.closePath();
        gc.setFill(Color.web(hope ? "#f5b942" : "#78909c"));
        gc.fill();
        gc.setStroke(Color.web("#151a20"));
        gc.setLineWidth(.7);
        gc.stroke();
        gc.setFont(Font.font("System", FontWeight.BOLD, 14));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.setFill(Color.web("#151a20"));
        gc.fillText(Integer.toString(value), 0, 0, 16);
        gc.restore();
    }

    void drawResourceBar(GraphicsContext gc, double x, double y, double width, double scale,
                         int value, int maximum, Color color) {
        double left = x - width / 2;
        double height = 9 * scale;
        double rounding = 2 * scale;
        gc.setFill(Color.web("#151a20"));
        gc.fillRoundRect(left, y, width, height, rounding, rounding);
        double filled = maximum > 0 ? width * value / maximum : 0;
        if (filled > 0) {
            gc.setFill(color);
            gc.fillRoundRect(left, y, filled, height, rounding, rounding);
        }
        gc.setStroke(Color.color(1, 1, 1, .65));
        gc.setLineWidth(.5 * scale);
        gc.strokeRoundRect(left, y, width, height, rounding, rounding);
        gc.setFont(Font.font("System", FontWeight.BOLD, 9 * scale));
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        String text = value + "/" + maximum;
        gc.setStroke(Color.color(0, 0, 0, .85));
        gc.setLineWidth(1.5 * scale);
        gc.strokeText(text, x, y + height / 2, width - 2 * scale);
        gc.setFill(Color.WHITE);
        gc.fillText(text, x, y + height / 2, width - 2 * scale);
    }

    void drawTokenConditionBadges(GraphicsContext gc, DmProject.TokenInstance token,
                                  double x, double y, double radius) {
        List<DmProject.TokenCondition> conditions = token.getConditions();
        if (conditions == null || conditions.isEmpty()) return;
        double badge = 19;
        for (int i = 0; i < Math.min(conditions.size(), 5); i++) {
            DmProject.TokenCondition condition = conditions.get(i);
            if (condition == null) continue;
            String type = condition.getType();
            double bx = x + radius - badge / 2;
            double by = y - radius + badge / 2 + i * badge * .9;
            String iconId = TokenConditionIcons.iconId(type, condition.getIconId());
            gc.drawImage(conditionIcon(iconId), bx - badge / 2, by - badge / 2, badge, badge);
        }
    }

    static Image conditionIcon(String iconId) {
        return CONDITION_ICONS.computeIfAbsent(iconId, id -> {
            var resource = Objects.requireNonNull(CanvasMapRenderer.class
                    .getResource("/condition-icons/" + id + "_round.png"),
                    "Missing bundled condition icon: " + id);
            return new Image(resource.toExternalForm(), false);
        });
    }
}
