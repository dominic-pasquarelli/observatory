package dev.observatory.map;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.observatory.map.BlockTextureResolver.ResourceSource;
import dev.observatory.map.BlockTextureResolver.Sprite;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Builds a bounded map texture and model bank from installed resources. */
public final class MapMaterials implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(MapMaterials.class);
    private static final Gson JSON = new Gson();
    private static final int SIDE = 16;
    private static final int MAX_LAYERS = 256;
    private static final int MAX_STATES = 384;
    private static final int MAX_CACHED_IMAGES = 512;
    private static final int MAX_CACHED_STATES = 1024;
    private static final int MAX_CACHED_MODELS = 192;
    private static final int MAX_CACHED_BANKS = 8;
    private static final long MAX_BANK_BYTES = 12L * 1024 * 1024;
    private static final int MAX_CACHED_MODEL_TRIANGLES = 32_000;
    private static final int MAX_MODEL_TRIANGLES = 2_400;
    private static final int MAX_BANK_TRIANGLES = 24_000;
    private static final int TRIANGLE_FLOATS = 17;
    private static final int MAX_PNG_BYTES = 4 * 1024 * 1024;
    private static final long MAX_SOURCE_PIXELS = 4L * 1024 * 1024;
    private static final byte[] MISSING = new byte[0];
    private static volatile ClientResources clientResources = new ClientResources(null);

    private final ResourceSource resources;
    private final Path suppliedPack;
    // The resolver and these caches are single-threaded. Only a bank build holds this monitor.
    private final Object resolving = new Object();
    private final LinkedHashMap<String, Sprite[]> states = new LinkedHashMap<>(64, 0.75f, true);
    private final LinkedHashMap<String, Optional<List<ModelTriangle>>> models = new LinkedHashMap<>(32, 0.75f, true);
    private final LinkedHashMap<Sprite, byte[]> images = new LinkedHashMap<>(64, 0.75f, true);
    // Guarded by its own monitor, so a finished bank is served while another one builds.
    private final LinkedHashMap<BankKey, HttpPayload> banks = new LinkedHashMap<>(8, 0.75f, true);
    private final InFlight<BankKey, HttpPayload> building = new InFlight<>();
    private Map<String, List<Path>> installedRoots;
    // A supplied archive opens on the first bank and stays open until the map session closes.
    private ZipFile packArchive;
    private boolean packOpened;
    private boolean closed;

    private ClientResources generation;
    private BlockTextureResolver resolver;
    private long cachedBankBytes;
    private int cachedModelTriangles;

    public MapMaterials() {
        this.suppliedPack = configuredPack();
        this.resources = this::openInstalled;
    }

    MapMaterials(ResourceSource source) {
        this.suppliedPack = null;
        this.resources = source;
    }

    /** Installed only by the physical client's resource reload listener. */
    public static void setClientResources(ResourceManager resources) {
        clientResources = new ClientResources(resources);
    }

    /** Returns a cached bank at once. Concurrent requests for the same uncached bank share one build. */
    HttpPayload json(Set<String> observedStateKeys) {
        var key = new BankKey(clientResources, observedStateKeys.stream().limit(MAX_STATES).toList());
        var cached = cachedBank(key);
        return cached != null ? cached : building.compute(key, () -> build(key));
    }

    private HttpPayload cachedBank(BankKey key) {
        synchronized (banks) { return banks.get(key); }
    }

    private HttpPayload build(BankKey key) {
        var cached = cachedBank(key);
        if (cached != null) return cached;
        HttpPayload encoded = null;
        synchronized (resolving) {
            if (generation != key.generation()) {
                generation = key.generation();
                resolver = new BlockTextureResolver(resources);
                states.clear();
                models.clear();
                cachedModelTriangles = 0;
                images.clear();
                synchronized (banks) {
                    banks.clear();
                    cachedBankBytes = 0;
                }
            }
            if (!packOpened && !closed) {
                packOpened = true;
                packArchive = openPackArchive();
            }
            encoded = HttpPayload.of(JSON.toJson(bank(key.states())).getBytes(StandardCharsets.UTF_8));
        }
        if (encoded != null) {
            synchronized (banks) {
                banks.put(key, encoded);
                cachedBankBytes += encoded.size();
                while (banks.size() > MAX_CACHED_BANKS || cachedBankBytes > MAX_BANK_BYTES) {
                    cachedBankBytes -= banks.pollFirstEntry().getValue().size();
                }
            }
        }
        return encoded;
    }

    /** Releases the supplied texture archive. Called once the listener has stopped. */
    @Override
    public void close() {
        synchronized (resolving) {
            closed = true;
            if (packArchive == null) return;
            try {
                packArchive.close();
            } catch (IOException unreadable) {
                LOGGER.debug("The map could not close its texture pack", unreadable);
            }
            packArchive = null;
        }
    }

    private TextureBank bank(List<String> keys) {
        var materials = new LinkedHashMap<String, int[]>();
        var textures = new ArrayList<String>();
        var layers = new HashMap<Sprite, Integer>();
        if (keys.stream().anyMatch(BlockMaterials::sharesWaterCell)) {
            collectMaterial(BlockMaterials.WATER_SURFACE, materials, layers, textures);
        }
        // Reserve their actual sprite layers before allocating the remaining cube textures.
        var shapes = modelBank(keys, layers, textures);
        for (String key : keys) {
            if (!key.isEmpty() && key.length() <= 512 && !materials.containsKey(key)) {
                collectMaterial(key, materials, layers, textures);
            }
        }
        return new TextureBank(1, materials, textures, shapes);
    }

    private void collectMaterial(String key, Map<String, int[]> materials, Map<Sprite, Integer> layers,
            List<String> textures) {
        var faces = states.computeIfAbsent(key, resolver::blockFaces);
        if (states.size() > MAX_CACHED_STATES) states.pollFirstEntry();
        int[] indices = new int[faces.length];
        boolean textured = false;
        for (int side = 0; side < faces.length; side++) {
            indices[side] = layer(faces[side], layers, textures);
            textured |= indices[side] >= 0;
        }
        if (textured) materials.put(key, indices);
    }

    private Map<String, String> modelBank(List<String> keys, Map<Sprite, Integer> layers, List<String> textures) {
        var shapes = new LinkedHashMap<String, String>();
        int used = 0;
        for (String key : keys) {
            if (key.length() > 512 || !BlockMaterials.hasPreviewModel(key)) continue;
            var cached = cachedModel(key);
            if (cached.isEmpty()) continue;
            var model = cached.get();
            if (model.size() > MAX_BANK_TRIANGLES - used) continue;
            var buffer = ByteBuffer.allocate(model.size() * TRIANGLE_FLOATS * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            for (var triangle : model) {
                putVertex(buffer, triangle.a());
                putVertex(buffer, triangle.b());
                putVertex(buffer, triangle.c());
                buffer.putFloat(layer(triangle.sprite(), layers, textures)).putFloat((float) triangle.shade());
            }
            shapes.put(key, Base64.getEncoder().encodeToString(buffer.array()));
            used += model.size();
        }
        return shapes;
    }

    private Optional<List<ModelTriangle>> cachedModel(String key) {
        var cached = models.get(key);
        if (cached != null) return cached;
        var model = readModel(key);
        models.put(key, model);
        cachedModelTriangles += model.map(List::size).orElse(0);
        while (models.size() > MAX_CACHED_MODELS || cachedModelTriangles > MAX_CACHED_MODEL_TRIANGLES) {
            cachedModelTriangles -= models.pollFirstEntry().getValue().map(List::size).orElse(0);
        }
        return model;
    }

    private Optional<List<ModelTriangle>> readModel(String key) {
        try {
            if (resolver.usesOpaqueCube(key)) return Optional.empty();
            var triangles = resolver.modelTriangles(key);
            if (triangles != null && triangles.size() <= MAX_MODEL_TRIANGLES) return Optional.of(List.copyOf(triangles));
        } catch (RuntimeException unsupportedModel) {
            // Custom model or malformed pack data can still use the existing voxel preview.
        }
        return Optional.empty();
    }

    private static void putVertex(ByteBuffer buffer, ModelTriangle.Vertex vertex) {
        buffer.putFloat((float) vertex.x()).putFloat((float) vertex.y()).putFloat((float) vertex.z())
                .putFloat((float) vertex.u()).putFloat((float) vertex.v());
    }

    private int layer(Sprite sprite, Map<Sprite, Integer> layers, List<String> textures) {
        if (sprite == null) return -1;
        var assigned = layers.get(sprite);
        if (assigned != null) return assigned;
        if (textures.size() >= MAX_LAYERS) return -1;
        byte[] pixels = images.computeIfAbsent(sprite, this::pixels);
        if (images.size() > MAX_CACHED_IMAGES) images.pollFirstEntry();
        if (pixels.length == 0) return -1;
        int next = textures.size();
        textures.add(Base64.getEncoder().encodeToString(pixels));
        layers.put(sprite, next);
        return next;
    }

    private byte[] pixels(Sprite sprite) {
        var location = BlockTextureResolver.resource(sprite.id(), "textures/", ".png");
        try (var input = resources.open(location)) {
            if (input == null) return MISSING;
            byte[] compressed = input.readNBytes(MAX_PNG_BYTES + 1);
            if (compressed.length > MAX_PNG_BYTES) return MISSING;
            return decode(sprite, location, compressed);
        } catch (IOException | RuntimeException unreadable) {
            return MISSING;
        }
    }

    private byte[] decode(Sprite sprite, ResourceLocation location, byte[] compressed) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(compressed))) {
            var readers = ImageIO.getImageReadersByFormatName("png");
            if (!readers.hasNext()) return MISSING;
            var reader = readers.next();
            try {
                reader.setInput(stream, false, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > MAX_SOURCE_PIXELS) return MISSING;
                var image = reader.read(0);
                var frame = frame(location, width, height);
                byte[] rgba = new byte[SIDE * SIDE * 4];
                int next = 0;
                for (int y = 0; y < SIDE; y++) {
                    int sourceY = frame.y() + y * frame.height() / SIDE;
                    for (int x = 0; x < SIDE; x++) {
                        int argb = image.getRGB(frame.x() + x * frame.width() / SIDE, sourceY);
                        rgba[next++] = tint(argb, sprite.tint(), 16);
                        rgba[next++] = tint(argb, sprite.tint(), 8);
                        rgba[next++] = tint(argb, sprite.tint(), 0);
                        rgba[next++] = (byte) (argb >>> 24);
                    }
                }
                return rgba;
            } finally {
                reader.dispose();
            }
        }
    }

    private static byte tint(int argb, int tint, int shift) {
        return (byte) (((argb >>> shift) & 0xff) * ((tint >>> shift) & 0xff) / 255);
    }

    private SpriteFrame frame(ResourceLocation location, int width, int height) {
        var metadata = resolver.json(BlockTextureResolver.resource(location, "", ".mcmeta"));
        var animation = metadata == null ? null : BlockTextureResolver.object(metadata.get("animation"));
        if (animation == null) return new SpriteFrame(0, 0, width, height);

        int frameWidth = integer(animation.get("width"), -1);
        int frameHeight = integer(animation.get("height"), -1);
        if (frameWidth < 1 && frameHeight < 1) {
            frameWidth = frameHeight = Math.min(width, height);
        } else {
            if (frameWidth < 1) frameWidth = width;
            if (frameHeight < 1) frameHeight = height;
        }
        if (frameWidth > width || frameHeight > height) return new SpriteFrame(0, 0, width, height);

        int frameIndex = firstFrame(animation);
        int across = width / frameWidth;
        int down = height / frameHeight;
        if (frameIndex < 0 || frameIndex >= across * down) frameIndex = 0;
        return new SpriteFrame(frameIndex % across * frameWidth, frameIndex / across * frameHeight,
                frameWidth, frameHeight);
    }

    private static int firstFrame(JsonObject animation) {
        var frames = animation.get("frames");
        if (frames == null || !frames.isJsonArray() || frames.getAsJsonArray().isEmpty()) return 0;
        var first = frames.getAsJsonArray().get(0);
        return integer(first.isJsonObject() ? first.getAsJsonObject().get("index") : first, 0);
    }

    private static int integer(JsonElement value, int fallback) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                ? value.getAsInt() : fallback;
    }

    private InputStream openInstalled(ResourceLocation resource) throws IOException {
        ResourceManager manager = generation.manager();
        if (manager != null) {
            try {
                var active = manager.getResource(resource);
                if (active.isPresent()) return active.get().open();
            } catch (IOException | RuntimeException reloading) {
                // An in-progress pack reload can close the previous generation's files.
            }
        }

        if (suppliedPack != null) {
            String entryPath = "assets/" + resource.getNamespace() + "/" + resource.getPath();
            if (packArchive != null) {
                var entry = packArchive.getEntry(entryPath);
                if (entry != null && !entry.isDirectory()) return packArchive.getInputStream(entry);
            } else if (Files.isDirectory(suppliedPack)) {
                Path file = suppliedPack.resolve(entryPath);
                if (Files.isRegularFile(file)) return Files.newInputStream(file);
            }
        }

        if (installedRoots == null) installedRoots = modAssetRoots();
        for (var root : installedRoots.getOrDefault(resource.getNamespace(), List.of())) {
            var file = root.resolve(resource.getPath());
            if (Files.isRegularFile(file)) return Files.newInputStream(file);
        }
        return null;
    }

    private static Map<String, List<Path>> modAssetRoots() {
        var roots = new HashMap<String, List<Path>>();
        var modList = ModList.get();
        if (modList == null) return roots;
        for (var mod : modList.getModFiles()) {
            var assets = mod.getFile().findResource("assets");
            if (!Files.isDirectory(assets)) continue;
            try (var namespaces = Files.list(assets)) {
                namespaces.filter(Files::isDirectory).forEach(namespace -> roots
                        .computeIfAbsent(namespace.getFileName().toString(), ignored -> new ArrayList<>()).add(namespace));
            } catch (IOException | UncheckedIOException | SecurityException ignored) {
                // One unreadable file does not remove other installed asset sources.
            }
        }
        return roots;
    }

    private ZipFile openPackArchive() {
        if (suppliedPack == null || !Files.isRegularFile(suppliedPack)) return null;
        try {
            return new ZipFile(suppliedPack.toFile());
        } catch (IOException unreadable) {
            LOGGER.debug("The map could not open its configured texture pack", unreadable);
            return null;
        }
    }

    private static Path configuredPack() {
        String location = System.getenv("OBSERVATORY_TEXTURE_PACK");
        if (location == null || location.isBlank()) return null;
        try {
            return Path.of(location).toAbsolutePath();
        } catch (RuntimeException invalid) {
            LOGGER.warn("Ignoring an invalid OBSERVATORY_TEXTURE_PACK path");
            return null;
        }
    }

    private record ClientResources(ResourceManager manager) {}
    // Generations compare by identity, so a resource reload never serves a bank built from older resources.
    private record BankKey(ClientResources generation, List<String> states) {
        @Override public boolean equals(Object other) {
            return other instanceof BankKey key && key.generation == generation && key.states.equals(states);
        }

        @Override public int hashCode() { return System.identityHashCode(generation) * 31 + states.hashCode(); }
    }
    private record SpriteFrame(int x, int y, int width, int height) {}
    private record TextureBank(int schemaVersion, Map<String, int[]> materials, List<String> textures,
            Map<String, String> models) {}
}
