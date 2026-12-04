package dmmt.online;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files players read: handouts (listing, images, the DM showing one), campaign notes, actor artwork, map assets and
 * tiles with range requests, and the page itself.
 *
 * <p>Locking: {@link #handouts} is guarded by {@link #handoutsLock}; notes and artwork changes hold the shared lock.
 */
final class HandoutAssetEndpoints extends SessionService {
    private final Object handoutsLock = new Object();

    // Guarded by handoutsLock.
    CampaignHandouts handouts;

    HandoutAssetEndpoints(SessionContext session) {
        super(session);
    }

    @Override
    void registerRoutes(Javalin app) {
        app.get("/api/notes", ctx -> handleNotes(ctx, "list"));
        app.get("/api/notes/content", ctx -> handleNotes(ctx, "read"));
        app.post("/api/notes", ctx -> handleNotes(ctx, "edit"));
        app.get("/api/handouts", this::handleHandoutList);
        app.get("/api/handouts/{id}", this::handleHandoutImage);
        app.put("/api/actors/{id}/artwork", this::handleArtwork);
        app.get("/api/actors/{id}/artwork", this::handleArtworkSettings);
        app.get("/a/{name}", this::handleAsset);
        app.get("/t/{key}/{level}/{tile}", this::handleTile);
        app.get("/sheet/{id}", this::serveIndex);
        app.get("/", this::serveIndex);
    }

    /** The handout library of the hosted campaign; players see it filtered by their grants. */
    CampaignHandouts handouts() {
        Campaign c = campaign();
        synchronized (handoutsLock) {
            if (handouts == null || !handouts.campaignId().equals(c.getId())) {
                handouts = new CampaignHandouts(store.root(), c.getId());
                handouts.addListener(this::publishHandouts);
            }
            return handouts;
        }
    }

    /** Sends every connected player their own filtered handout list; {@code showId} also opens that image for all. */
    private void publishHandouts(String showId) {
        CampaignHandouts library = handouts();
        for (OnlineClient client : channels().clients.values()) {
            sendHandouts(library, client);
        }
        if (showId != null) {
            try {
                CampaignHandouts.FileEntry entry = library.find(showId);
                if (entry != null) {
                    channels().broadcast(MAPPER.createObjectNode().put("type", "handoutShow").put("id", entry.id)
                            .put("name", entry.name).toString());
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Could not show handout " + showId, e);
            }
        }
    }

    void sendHandouts(CampaignHandouts library, OnlineClient client) {
        try {
            channels().sendTo(client.ctx, handoutsJson(library.listFor(client.playerId)));
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not list the handouts of player " + client.playerId, e);
        }
    }

    static String handoutsJson(CampaignHandouts.Listing listing) {
        ObjectNode message = MAPPER.createObjectNode().put("type", "handouts");
        ArrayNode folders = message.putArray("folders");
        listing.folders().forEach(folders::add);
        ArrayNode files = message.putArray("files");
        for (CampaignHandouts.FileEntry f : listing.files()) {
            files.addObject().put("id", f.id).put("name", f.name).put("folder", f.folder).put("ext", f.ext).put("size", f.size);
        }
        return message.toString();
    }

    void handleHandoutList(Context ctx) {
        String player = players().requirePlayer(ctx);
        if (player == null) return;
        ctx.header("Cache-Control", "no-store");
        try {
            ctx.contentType("application/json").result(handoutsJson(handouts().listFor(player)));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the handouts."));
        }
    }

    void handleHandoutImage(Context ctx) {
        String player = players().requirePlayer(ctx);
        if (player == null) return;
        String id = ctx.pathParam("id");
        if (!CampaignStore.safeId(id)) {
            json(ctx, 404, errorBody("Unknown handout."));
            return;
        }
        try {
            CampaignHandouts library = handouts();
            CampaignHandouts.FileEntry entry = library.find(id);
            Path file = library.open(id, player, false);
            ctx.header("Cache-Control", "private, no-cache");
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.contentType(CampaignHandouts.contentType(entry.ext));
            ctx.result(Files.newInputStream(file));
        } catch (CampaignHandouts.Rejected e) {
            json(ctx, e.status(), errorBody(e.getMessage()));
        } catch (IOException e) {
            json(ctx, 500, errorBody("Could not read the handout."));
        }
    }

    void handleNotes(Context ctx, String operation) {
        synchronized (lock) {
            String player = players().requirePlayer(ctx);
            if (player == null) return;
            ctx.header("Cache-Control", "no-store");
            Campaign c = campaign();
            if (c == null || c.player(player) == null) {
                json(ctx, 403, errorBody("Campaign player is unavailable."));
                return;
            }
            try {
                Object result;
                if ("list".equals(operation)) {
                    result = notes.list(c.getId(), player);
                } else if ("read".equals(operation)) {
                    result = notes.read(c.getId(), player, ctx.queryParam("path"));
                } else {
                    if (ctx.bodyAsBytes().length > CampaignNotes.MAX_TEXT_BYTES * 6 + 4096) {
                        json(ctx, 413, errorBody("Note request is too large."));
                        return;
                    }
                    JsonNode request = MAPPER.readTree(ctx.body());
                    if (request == null || !request.isObject())
                        throw new CampaignNotes.Rejected(400, "Invalid note request.");
                    String path = noteString(request, "path");
                    result = switch (noteString(request, "action")) {
                        case "create" -> {
                            if (!request.path("folder").isBoolean())
                                throw new CampaignNotes.Rejected(400, "Specify whether to create a note or folder.");
                            yield notes.create(c.getId(), player, path, noteString(request, "name"), request.path("folder").asBoolean());
                        }
                        case "rename" -> notes.rename(c.getId(), player, path, noteString(request, "name"));
                        case "delete" -> {
                            notes.delete(c.getId(), player, path);
                            yield Map.of("ok", true);
                        }
                        case "save" -> notes.save(c.getId(), player, path, noteString(request, "text"), noteString(request, "revision"));
                        default -> throw new CampaignNotes.Rejected(400, "Unknown notes action.");
                    };
                }
                json(ctx, 200, MAPPER.valueToTree(result));
            } catch (CampaignNotes.Rejected e) {
                json(ctx, e.status(), errorBody(e.getMessage()));
            } catch (JsonProcessingException e) {
                json(ctx, 400, errorBody("Invalid note request JSON."));
            } catch (IOException e) {
                json(ctx, 500, errorBody("Could not access campaign notes. Your changes were not confirmed; reload before retrying."));
            }
        }
    }

    private static String noteString(JsonNode request, String field) {
        if (!request.path(field).isTextual())
            throw new CampaignNotes.Rejected(400, "Missing or invalid notes field: " + field);
        return request.path(field).textValue();
    }

    void handleArtworkSettings(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) return;
            Campaign.Actor actor = campaign() == null ? null : campaign().actor(ctx.pathParam("id"));
            if (actor == null || !playerId.equals(actor.getOwnerId())) {
                json(ctx, 403, errorBody("Not your actor"));
                return;
            }
            Campaign.ActorArtwork art = actor.getTokenArtwork();
            boolean dm = ctx.header("Authorization") != null && ctx.header("Authorization").startsWith("Bearer ");
            Campaign.Player player = campaign().player(playerId);
            ObjectNode result = MAPPER.createObjectNode();
            result.put("color", art == null ? dm ? campaign().getDmColor() : player.getColor() : art.getColor());
            result.put("sizeTiles", art == null ? 1 : art.getSizeTiles());
            result.put("zoom", art == null ? 1 : art.getZoom());
            result.put("centerX", art == null ? .5 : art.getCenterX());
            result.put("centerY", art == null ? .5 : art.getCenterY());
            String source = art == null ? actor.getArtwork() : art.getSource();
            if (source != null) result.put("source", assets.artworkUrl(campaign().getId(), source));
            ctx.header("Cache-Control", "no-store");
            json(ctx, 200, result);
        }
    }

    void handleArtwork(Context ctx) {
        synchronized (lock) {
            String playerId = players().requirePlayer(ctx);
            if (playerId == null) {
                return;
            }
            Campaign c = campaign();
            Campaign.Actor actor = c == null ? null : c.actor(ctx.pathParam("id"));
            if (actor == null || !playerId.equals(actor.getOwnerId())) {
                json(ctx, 403, errorBody("Not your actor"));
                return;
            }
            String previous = actor.getArtwork();
            Campaign.ActorArtwork previousSettings = actor.getTokenArtwork();
            try {
                String hash;
                Campaign.ActorArtwork settings = null;
                if (ctx.contentType() != null && ctx.contentType().startsWith("application/json")) {
                    JsonNode request = MAPPER.readTree(ctx.body());
                    if (request == null || !request.isObject()) throw new IOException("Invalid token artwork request.");
                    settings = MAPPER.treeToValue(request, Campaign.ActorArtwork.class);
                    ActorTokenArtwork.validate(settings);
                    String source = previousSettings == null ? previous : previousSettings.getSource();
                    if (request.has("image")) {
                        String image = request.path("image").asText();
                        if (!image.startsWith("data:image/") || !image.contains(";base64,"))
                            throw new IOException("Choose or paste an image.");
                        byte[] bytes;
                        try { bytes = Base64.getDecoder().decode(image.substring(image.indexOf(";base64,") + 8)); }
                        catch (IllegalArgumentException ex) { throw new IOException("Invalid image encoding.", ex); }
                        source = store.storeArtwork(c.getId(), bytes);
                    }
                    if (source == null) throw new IOException("Choose or paste an image.");
                    settings.setSource(source);
                    hash = store.storeArtwork(c.getId(), ActorTokenArtwork.render(store.artworkPath(c.getId(), source), settings));
                } else {
                    hash = store.storeArtwork(c.getId(), ctx.bodyAsBytes());
                }
                actor.setArtwork(hash);
                actor.setTokenArtwork(settings);
                store.save(c);
                host.campaignChanged(c);
                json(ctx, 200, MAPPER.createObjectNode().put("artwork", assets.artworkUrl(c.getId(), hash)));
            } catch (IOException e) {
                actor.setArtwork(previous);
                actor.setTokenArtwork(previousSettings);
                json(ctx, 400, errorBody(e.getMessage() == null ? "Invalid image" : e.getMessage()));
            }
        }
    }

    void handleAsset(Context ctx) throws IOException {
        sendAsset(ctx, assets.resolve(ctx.pathParam("name")));
    }

    void handleTile(Context ctx) throws IOException {
        Matcher m = Pattern.compile("(\\d{1,6})_(\\d{1,6})(\\.\\w+)?")
                .matcher(ctx.pathParam("tile"));
        String key = ctx.pathParam("key");
        String level = ctx.pathParam("level");
        if (!m.matches() || !CampaignStore.safeId(key) || !level.matches("\\d{1,2}")) {
            ctx.status(404);
            return;
        }
        sendAsset(ctx, assets.resolveTile(key, Integer.parseInt(level), Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2))));
    }

    private void sendAsset(Context ctx, AssetRegistry.Asset asset) throws IOException {
        if (asset == null) {
            ctx.status(404);
            return;
        }
        ctx.header("Cache-Control", "public, max-age=31536000, immutable");
        ctx.header("Accept-Ranges", "bytes");
        ctx.contentType(asset.contentType());
        long size = Files.size(asset.file());
        long[] range = parseRange(ctx.header("Range"), size);
        if (range == null) {
            ctx.result(Files.newInputStream(asset.file()));
            return;
        }
        if (range[0] < 0) {
            ctx.status(416).header("Content-Range", "bytes */" + size);
            return;
        }
        long length = Math.min(range[1] - range[0] + 1, 8L * 1024 * 1024);
        range[1] = range[0] + length - 1;
        InputStream in = Files.newInputStream(asset.file());
        in.skipNBytes(range[0]);
        ctx.status(206).header("Content-Range", "bytes " + range[0] + "-" + range[1] + "/" + size);
        ctx.header("Content-Length", String.valueOf(length));
        ctx.result(in.readNBytes((int) length));
        in.close();
    }

    /** Parses a single {@code bytes=a-b} range: null = no range, {-1,-1} = unsatisfiable, else {start, end}. */
    static long[] parseRange(String header, long size) {
        if (header == null || !header.startsWith("bytes=") || header.contains(",")) {
            return null;
        }
        String spec = header.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        try {
            String a = spec.substring(0, dash);
            String b = spec.substring(dash + 1);
            long start;
            long end;
            if (a.isEmpty()) {
                long suffix = Long.parseLong(b);
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(a);
                end = b.isEmpty() ? size - 1 : Math.min(Long.parseLong(b), size - 1);
            }
            if (start < 0 || start >= size || end < start) {
                return new long[]{-1, -1};
            }
            return new long[]{start, end};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    void serveIndex(Context ctx) throws IOException {
        try (InputStream in = OnlineSessionServer.class.getResourceAsStream("/web/index.html")) {
            if (in == null) {
                ctx.status(503).contentType("text/html; charset=utf-8").result(
                        "<h1>Online Play client not built</h1><p>Run <code>npm run build</code> in <code>web/</code>.</p>");
                return;
            }
            ctx.header("Cache-Control", "no-cache");
            ctx.contentType("text/html; charset=utf-8").result(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
