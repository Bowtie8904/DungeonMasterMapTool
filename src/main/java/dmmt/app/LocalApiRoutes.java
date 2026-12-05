package dmmt.app;

import dmmt.api.DmControlApi;
import dmmt.api.FxApiDispatcher;
import dmmt.api.LocalApiServer;
import dmmt.app.editor.EditorState;
import dmmt.model.DmProject;
import dmmt.model.MultiLevelManifest;
import dmmt.online.Campaign;
import dmmt.service.MapLibraryService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * The endpoints of the local control API ({@code docs/API.md}).
 *
 * <p>{@link #handle} runs on the API server's worker threads. Everything that touches the editor goes through
 * {@link FxApiDispatcher#call} and so runs on the JavaFX application thread; only library lookups run on the worker.
 */
public final class LocalApiRoutes {

    /** What the routes need from the application. Called on the JavaFX application thread unless noted. */
    public interface Host {
        DmControlApi controlApi();

        /** Thread-safe; also called on API worker threads. */
        MapLibraryService mapLibrary();

        /** The address clients use to reach this API, for example {@code http://127.0.0.1:7071}. */
        String baseUrl();

        /** True while this editor is a replica of a remote workspace. */
        boolean remoteReplica();

        /** True while a mouse gesture or fog drag on the DM map is unfinished. */
        boolean gestureInProgress();

        /** Commits an arrow-key nudge in progress so it becomes its own history step. */
        void finishNudge();

        /** Records the API call as user input, which keeps the map at its full frame rate. */
        void markInput();

        void commitTextEdit();

        boolean hasContent(DmProject project);

        /** Starts switching to a map (and level); loading continues in the background. */
        void switchToMap(Path file, String levelId);

        /** The library file of the open map (the manifest for a multilevel map), or {@code null}. */
        Path openMapFile();

        boolean playerFrozen();

        /** The name the DM sees for a library map file. */
        String mapDisplayName(Path file);

        void setCharacterLight(String lightId, Campaign.ActorLightSettings settings, String label) throws IOException;
    }

    /** A route handler; {@code id} is the path part between the route's prefix and suffix. */
    private interface Handler {
        Object handle(String id, Map<String, String> query) throws IOException;
    }

    /**
     * One endpoint. An exact route matches its prefix only; otherwise the path must start with the prefix and end with
     * the suffix. {@code parameters} lists the accepted query parameters, or is {@code null} when the handler checks
     * them itself.
     */
    private record Route(String prefix, String suffix, boolean exact, Set<String> parameters, Handler handler) {
        static Route exact(String path, Set<String> parameters, Handler handler) {
            return new Route(path, "", true, parameters, handler);
        }

        static Route between(String prefix, String suffix, Set<String> parameters, Handler handler) {
            return new Route(prefix, suffix, false, parameters, handler);
        }

        String match(String path) {
            if (exact) return path.equals(prefix) ? "" : null;
            if (!path.startsWith(prefix) || !path.endsWith(suffix)) return null;
            return path.substring(prefix.length(), path.length() - suffix.length());
        }
    }

    private final EditorState state;
    private final Host host;
    private final List<Route> routes = List.of(
            Route.exact("/api/controls", Set.of("ids"), (id, query) -> describeControls(query)),
            Route.between("/api/controls/", "/image", Set.of("operation"), this::controlImage),
            Route.between("/api/controls/", "", null, this::executeControl),
            Route.exact("/api/character-lights", Set.of(), (id, query) -> characterLights()),
            Route.between("/api/character-lights/", "", Set.of("rangeTiles", "color", "brightness", "enabled",
                            "castsShadows", "revealMode", "flicker", "flickerSpeed", "ownerOnly", "reset"),
                    (tokenId, query) -> FxApiDispatcher.call(() -> characterLight(tokenId, query))),
            Route.exact("/api/maps", Set.of(), (id, query) -> listMaps()),
            Route.between("/api/maps/", "/switch", Set.of("level"), this::switchMap),
            Route.exact("/api/state", Set.of(), (id, query) -> editorState()));
    /** True while a control action runs; other code then knows the change came from the API. */
    private volatile boolean actionRunning;
    private volatile Path stateMapFile;
    private volatile String stateMapId = "";

    public LocalApiRoutes(EditorState state, Host host) {
        this.state = state;
        this.host = host;
    }

    public boolean isActionRunning() {
        return actionRunning;
    }

    /** Answers one API request. Called on an API worker thread. */
    public Object handle(String path, Map<String, String> query) {
        try {
            for (Route route : routes) {
                String id = route.match(path);
                if (id == null) continue;
                if (route.parameters() != null) requireParameters(query, route.parameters());
                return route.handler().handle(id, query);
            }
            throw new LocalApiServer.ApiException(404, "Unknown API endpoint.");
        } catch (IOException ex) {
            throw new LocalApiServer.ApiException(500, "Map library operation failed: " + ex.getMessage());
        }
    }

    private Object describeControls(Map<String, String> query) {
        if (query.containsKey("ids")) {
            List<String> ids = controlIds(query.get("ids"));
            return FxApiDispatcher.call(() -> host.controlApi().describe(ids));
        }
        return FxApiDispatcher.call(() -> host.controlApi().describe());
    }

    private Object controlImage(String path, Map<String, String> query) {
        String id = path.replace('/', '.');
        String operation = query.get("operation");
        if (operation != null && !operation.equals("increment") && !operation.equals("decrement")) {
            throw new LocalApiServer.ApiException(400, "Key image operation must be 'increment' or 'decrement'.");
        }
        return new LocalApiServer.Binary("image/png",
                FxApiDispatcher.call(() -> host.controlApi().keyImage(id, operation)), 60);
    }

    private Object executeControl(String path, Map<String, String> query) {
        String id = path.replace('/', '.');
        return FxApiDispatcher.call(() -> {
            ensureCanAct(false);
            host.finishNudge();
            host.markInput();
            return runAction(() -> host.controlApi().execute(id, query));
        });
    }

    /**
     * Runs {@code action} as a control action: while it runs, {@link #isActionRunning()} tells other code that the
     * change came from the API. Runs on the JavaFX application thread.
     */
    public <T> T runAction(Supplier<T> action) {
        actionRunning = true;
        try {
            return action.get();
        } finally {
            actionRunning = false;
        }
    }

    private Object characterLights() {
        return FxApiDispatcher.call(() -> state.getProject().getTokens().stream()
                .filter(token -> token.getActorId() != null && token.getCampaignId() != null
                        && token.getEquipmentLight() != null)
                .map(this::characterLightState).toList());
    }

    private Object listMaps() throws IOException {
        requireIdle();
        return host.mapLibrary().listApiMaps().stream().map(map -> Map.of(
                "id", map.id(), "name", map.name(), "multilevel", map.multilevel(),
                "url", host.baseUrl() + "/api/maps/" + map.id() + "/switch")).toList();
    }

    private Object switchMap(String id, Map<String, String> query) throws IOException {
        requireIdle();
        try {
            if (!UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                throw new IllegalArgumentException("UUID must use its canonical form.");
            }
        } catch (IllegalArgumentException ex) {
            throw new LocalApiServer.ApiException(400, "Invalid map UUID.");
        }
        MapLibraryService library = host.mapLibrary();
        var map = library.resolveApiMap(id).orElseThrow(
                () -> new LocalApiServer.ApiException(404, "Map ID is not in the library."));
        String levelId = null;
        if (query.containsKey("level")) {
            if (!map.multilevel()) {
                throw new LocalApiServer.ApiException(400, "Only multilevel maps accept a level index.");
            }
            int index;
            try {
                index = Integer.parseInt(query.get("level"));
            } catch (NumberFormatException ex) {
                throw new LocalApiServer.ApiException(400, "Level index must be an integer.");
            }
            MultiLevelManifest manifest = library.multiLevels().loadManifest(map.path());
            if (index < 0 || index >= manifest.getLevels().size()) {
                throw new LocalApiServer.ApiException(400, "Level index is outside this map's range.");
            }
            levelId = manifest.getLevels().get(index).getId();
        }
        String desiredLevel = levelId;
        return FxApiDispatcher.call(() -> {
            ensureCanAct(false);
            host.commitTextEdit();
            if (state.getProjectFile() == null && host.hasContent(state.getProject())) {
                throw new LocalApiServer.ApiException(409, "Save the new map before switching via the API.");
            }
            host.finishNudge();
            host.switchToMap(map.path(), desiredLevel);
            Path open = host.openMapFile();
            boolean alreadyOpen = open != null
                    && map.path().toAbsolutePath().normalize().equals(open.toAbsolutePath().normalize())
                    && (desiredLevel == null || desiredLevel.equals(state.getCurrentLevelId()));
            if (!state.isIoBusy() && !alreadyOpen) {
                throw new LocalApiServer.ApiException(500, "Map switch could not be started; see the DM status bar.");
            }
            return Map.of("accepted", true, "id", id, "message",
                    "Map switch requested; loading and any errors are shown in the DM window.");
        });
    }

    private Object editorState() {
        AtomicReference<Path> openFile = new AtomicReference<>();
        Map<String, Object> values = FxApiDispatcher.call(() -> {
            Path open = host.openMapFile();
            openFile.set(open);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("busy", state.isIoBusy());
            result.put("map", open == null ? "" : host.mapDisplayName(open));
            result.put("level", state.getMultiLevelManifest() == null ? -1
                    : state.getMultiLevelManifest().indexOf(state.getCurrentLevelId()));
            result.put("frozen", host.playerFrozen());
            return result;
        });
        // Resolved off the JavaFX thread and cached, so polling never scans the library per request.
        values.put("id", openMapId(openFile.get()));
        return Map.copyOf(values);
    }

    private Map<String, Object> characterLightState(DmProject.TokenInstance token) {
        return Map.of("tokenId", token.getId(), "actorId", token.getActorId(), "campaignId", token.getCampaignId(),
                "lightId", token.getEquipmentLight().getId(), "settings",
                Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                        state.getProject().getMap().getGrid().getPixelsPerCell()));
    }

    private Object characterLight(String tokenId, Map<String, String> query) {
        var token = state.getProject().getTokens().stream()
                .filter(candidate -> tokenId.equals(candidate.getId())).findFirst().orElse(null);
        if (token == null || token.getEquipmentLight() == null || token.getActorId() == null || token.getCampaignId() == null)
            throw new LocalApiServer.ApiException(404, "Token has no equipped character light.");
        if (query.isEmpty()) return characterLightState(token);
        ensureCanAct(true);
        var current = Campaign.ActorLightSettings.from(token.getEquipmentLight(),
                state.getProject().getMap().getGrid().getPixelsPerCell());
        try {
            Campaign.ActorLightSettings next;
            if (query.containsKey("reset")) {
                if (query.size() != 1 || !"true".equals(query.get("reset")))
                    throw new IllegalArgumentException("Use reset=true alone to restore the equipped weapon's light values.");
                next = null;
            } else {
                next = new Campaign.ActorLightSettings(
                        number(query, "rangeTiles", current.rangeTiles()), query.getOrDefault("color", current.color()),
                        number(query, "brightness", current.brightness()),
                        bool(query, "enabled", current.enabled()),
                        bool(query, "castsShadows", current.castsShadows()),
                        DmProject.RevealMode.valueOf(query.getOrDefault("revealMode", current.revealMode().name())),
                        number(query, "flicker", current.flicker()),
                        number(query, "flickerSpeed", current.flickerSpeed()),
                        bool(query, "ownerOnly", current.ownerOnly()));
            }
            host.setCharacterLight(token.getEquipmentLight().getId(), next,
                    next == null ? "Reset character light" : "Change character light");
            return Map.of("accepted", true, "actorId", token.getActorId(), "campaignId", token.getCampaignId());
        } catch (IllegalArgumentException ex) {
            throw new LocalApiServer.ApiException(400, ex.getMessage());
        } catch (IOException ex) {
            throw new LocalApiServer.ApiException(500, "Could not save the character light: " + ex.getMessage());
        }
    }

    private static double number(Map<String, String> query, String key, double current) {
        if (!query.containsKey(key)) return current;
        try {
            return Double.parseDouble(query.get(key));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " must be a number.");
        }
    }

    private static boolean bool(Map<String, String> query, String key, boolean current) {
        if (!query.containsKey(key)) return current;
        if (!"true".equals(query.get(key)) && !"false".equals(query.get(key)))
            throw new IllegalArgumentException(key + " must be true or false.");
        return Boolean.parseBoolean(query.get(key));
    }

    private static void requireParameters(Map<String, String> query, Set<String> allowed) {
        if (!allowed.containsAll(query.keySet())) {
            throw new LocalApiServer.ApiException(400, "Unsupported query parameter.");
        }
    }

    /** Rejects the request with 409 while a map file operation runs. Called on an API worker thread. */
    private void requireIdle() {
        FxApiDispatcher.call(() -> {
            if (state.isIoBusy()) {
                throw new LocalApiServer.ApiException(409, "A map file operation is in progress.");
            }
            return null;
        });
    }

    /**
     * The library UUID of the open map for {@code /api/state}, cached per map file so that polling a map key does not
     * rescan the library. Called on an API worker thread, never on the JavaFX thread.
     */
    private String openMapId(Path file) {
        if (file == null) {
            stateMapFile = null;
            stateMapId = "";
            return "";
        }
        if (file.equals(stateMapFile)) {
            return stateMapId;
        }
        String id;
        try {
            id = host.mapLibrary().findApiMap(file).map(MapLibraryService.ApiMap::id).orElse("");
        } catch (IOException ex) {
            return "";
        }
        stateMapFile = file;
        stateMapId = id;
        return id;
    }

    /** Parses the comma-separated {@code ids} filter of batched control discovery. */
    private static List<String> controlIds(String value) {
        List<String> ids = new ArrayList<>();
        for (String part : value.split(",", -1)) {
            String id = part.trim();
            if (id.isEmpty()) {
                throw new LocalApiServer.ApiException(400, "The ids parameter contains an empty control id.");
            }
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            throw new LocalApiServer.ApiException(400, "The ids parameter must list at least one control id.");
        }
        if (ids.size() > 128) {
            throw new LocalApiServer.ApiException(400, "At most 128 control ids can be requested at once.");
        }
        return List.copyOf(ids);
    }

    /**
     * Throws 409 unless the DM is idle: no file operation, API action, unfinished map gesture or modal dialog, and,
     * unless {@code allowRemote}, no remote workspace replica.
     */
    private void ensureCanAct(boolean allowRemote) {
        if ((!allowRemote && host.remoteReplica()) || state.isIoBusy() || actionRunning || host.gestureInProgress()) {
            throw new LocalApiServer.ApiException(409, "A DM operation is in progress.");
        }
        boolean modalDialog = Window.getWindows().stream()
                .anyMatch(window -> window instanceof Stage stage && stage.isShowing()
                        && stage.getModality() != Modality.NONE);
        if (modalDialog) {
            throw new LocalApiServer.ApiException(409, "Close the modal DM dialog before sending commands.");
        }
    }
}
