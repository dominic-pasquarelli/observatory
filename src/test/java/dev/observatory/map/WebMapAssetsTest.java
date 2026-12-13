package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WebMapAssetsTest {
    private static final String UPDATE = "/api/v1/web-update";
    private static final List<String> NAMES = List.of("index.html", "app.css", "app.js", "protocol.js", "feed.js", "camera.js", "overlay.js", "panels.js",
            "navigation.js", "navigation-geometry.js", "navigation-draw.js", "approach-legs.js", "navigation-areas.js", "navigation-controls.js", "procedure-draw.js", "procedure-editor.js", "airfields-panel.js", "procedures.js",
            "trail-camera.js", "flight-instruments.js", "relief.js", "relief-mesh.js", "relief-jobs.js", "relief-worker.js",
            "overhead.js", "airship-top.js", "web-update.js", "terrain-schedule.js", "ship-controls.js", "panel-dom.js", "map-pick.js", "area-survey.js",
            "terrain-detail.js", "terrain-store.js", "chart-svg.js", "chart-viewer.js", "map-edit.js", "map-editor.js",
            "seed-tiles.js", "seed-palette.js", "seed-client.js", "seed-explorer.js", "seed-panel.js");

    @TempDir Path config;

    @Test
    void activatesACheckedGenerationAndPersistsRollbackWithoutApplyingStagedFilesAtStartup() throws Exception {
        var assets = new WebMapAssets(config, "alpha.host");
        var bundled = assets.status();
        assertEquals("bundled", bundled.source());
        assertFalse(bundled.staged());
        assertTrue(text(assets.resource("/").body()).contains(scriptPath(bundled.bundleId())));
        stage("alpha.previous", 1, false, false);
        assertTrue(assets.status().staged());
        assertEquals(bundled.bundleId(), new WebMapAssets(config, "alpha.host").status().bundleId());

        var first = assets.update(false);
        assertEquals("alpha.previous", first.version());
        assertEquals("installed", first.source());
        assertTrue(first.rollbackAvailable());
        assertFalse(first.staged());
        assertNotEquals(bundled.bundleId(), first.bundleId());
        assertTrue(text(assets.resource("/").body()).contains(scriptPath(first.bundleId())));
        assertEquals("// alpha.previous app.js", text(assets.resource(scriptPath(first.bundleId())).body()));
        assertTrue(text(assets.resource(scriptPath(bundled.bundleId())).body()).contains("MapNavigation"));

        stage("alpha.current", 1, false, false);
        var second = assets.update(false);
        var restarted = new WebMapAssets(config, "alpha.host");
        assertEquals(second, restarted.status());
        assertEquals(first.bundleId(), restarted.update(true).bundleId());
        assertEquals(first.bundleId(), new WebMapAssets(config, "alpha.host").status().bundleId());
        assertFalse(restarted.status().staged());
        assertEquals(second.bundleId(), restarted.update(true).bundleId());
    }

    @Test
    void rejectsModifiedIncompatibleAndUnexpectedFilesWithoutChangingActiveGeneration() throws Exception {
        var assets = new WebMapAssets(config, "alpha.host");
        String active = assets.status().bundleId();
        stage("bad-checksum", 1, true, false);
        assertEquals(422, assertThrows(WebMapAssets.UpdateFailure.class, () -> assets.update(false)).status());
        stage("bad-version", 2, false, false);
        assertEquals(422, assertThrows(WebMapAssets.UpdateFailure.class, () -> assets.update(false)).status());
        stage("bad-entry", 1, false, true);
        assertEquals(422, assertThrows(WebMapAssets.UpdateFailure.class, () -> assets.update(false)).status());
        assertEquals(active, assets.status().bundleId());
        assertTrue(text(assets.resource("/").body()).contains(scriptPath(active)));
        assertFalse(Files.exists(config.resolve("browser-selection-v1")));
        assertEquals(409, assertThrows(WebMapAssets.UpdateFailure.class, () -> assets.update(true)).status());
    }

    @Test
    void ownerCanApplyAndRollBackWithoutChangingListenerOrViewerAccess() throws Exception {
        var assets = new WebMapAssets(config, "alpha.host");
        String view = MapHttp.newKey();
        String management = MapHttp.newKey();
        try (var map = MapHttp.builder(MapHttp.payloads(() -> "{}".getBytes(StandardCharsets.UTF_8))).key(view)
                .editing(new MapHttp.AirshipEditing(management, (id, name) -> null)).browserAssets(assets).start(0);
                var client = HttpClient.newHttpClient()) {
            var bundled = request(client, map, UPDATE, view, false, null);
            String run = bundled.headers().firstValue("X-Observatory-Run").orElseThrow();
            String original = JsonParser.parseString(bundled.body()).getAsJsonObject().get("bundleId").getAsString();
            stage("alpha.visible", 1, false, false);
            assertEquals(401, request(client, map, UPDATE, null, false, null).statusCode());
            assertEquals(401, request(client, map, UPDATE, view, true, null).statusCode());
            assertEquals(403, request(client, map, UPDATE, management, true, "http://localhost:9").statusCode());
            assertEquals(original, assets.status().bundleId());

            var applied = request(client, map, UPDATE, management, true, null);
            assertEquals(200, applied.statusCode());
            String active = JsonParser.parseString(applied.body()).getAsJsonObject().get("bundleId").getAsString();
            assertNotEquals(original, active);
            assertEquals(run, applied.headers().firstValue("X-Observatory-Run").orElseThrow());
            assertTrue(request(client, map, "/", null, false, null).body().contains(scriptPath(active)));
            assertEquals("// alpha.visible app.js", request(client, map, scriptPath(active), null, false, null).body());
            assertEquals(404, request(client, map, scriptPath(active).replace("app.js", "browser.json"), null, false, null).statusCode());
            assertEquals(run, request(client, map, "/api/v1/map", view, false, null).headers().firstValue("X-Observatory-Run").orElseThrow());
            assertEquals(409, request(client, map, UPDATE, management, true, null).statusCode());
            assertEquals(200, request(client, map, UPDATE + "?action=rollback", management, true, null).statusCode());
            assertTrue(request(client, map, "/", null, false, null).body().contains(scriptPath(original)));
        }
    }

    private void stage(String version, int apiVersion, boolean checksumMismatch, boolean unexpected) throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        for (String name : NAMES) {
            String body = name.equals("index.html") ? "<!doctype html><html><head><link href=\"/app.css\">"
                    + "<script src=\"/app.js\"></script></head></html>" : "// " + version + " " + name;
            files.put(name, body.getBytes(StandardCharsets.UTF_8));
        }
        var digests = new LinkedHashMap<String, String>();
        for (var entry : files.entrySet()) {
            digests.put(entry.getKey(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(entry.getValue())));
        }
        var info = new Gson().toJson(Map.of("schemaVersion", 1, "apiVersion", apiVersion, "version", version, "files", digests));
        files.put("browser.json", info.getBytes(StandardCharsets.UTF_8));
        if (checksumMismatch) files.put("app.js", "modified after manifest".getBytes(StandardCharsets.UTF_8));
        if (unexpected) files.put("other.js", "unexpected".getBytes(StandardCharsets.UTF_8));
        try (var zip = new ZipOutputStream(Files.newOutputStream(config.resolve(WebMapAssets.STAGED_FILE)))) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    private static String scriptPath(String id) { return "/map-assets/" + id + "/app.js"; }

    private static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }

    private static HttpResponse<String> request(HttpClient client, MapHttp map, String path, String bearer,
            boolean post, String origin) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + map.port() + path)).timeout(Duration.ofSeconds(4));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        if (post) request.POST(HttpRequest.BodyPublishers.noBody());
        if (origin != null) request.header("Origin", origin);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
