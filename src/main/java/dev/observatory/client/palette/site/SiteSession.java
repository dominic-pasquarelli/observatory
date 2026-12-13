package dev.observatory.client.palette.site;

import dev.observatory.client.palette.SafeTextFile;
import dev.observatory.palette.site.Paint;
import dev.observatory.palette.site.SiteBox;
import dev.observatory.palette.site.SiteCapture;
import dev.observatory.palette.site.SiteJson;
import dev.observatory.palette.site.SiteJson.Book;
import dev.observatory.palette.site.SiteJson.Saved;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import dev.observatory.palette.site.StyleGuide;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The site plans of the world being played, the one open, its baseline and worked-out layout, and
 * the style packs shared by every world. Saved after each change in {@code observatory/sites/<world>.json}
 * and {@code observatory/style-packs.json} in the game profile. Client thread only.
 */
public final class SiteSession {
    private static final Logger LOGGER = LoggerFactory.getLogger(SiteSession.class);
    /** Site files hold baselines and paint; a large plan can take a few megabytes. */
    private static final int MAX_BYTES = 16 << 20;
    private static final int PACK_BYTES = 1 << 20;

    private static String loadedKey;
    private static SafeTextFile file;
    private static Book book = Book.empty();
    private static SafeTextFile packFile;
    private static List<StyleGuide> packs;
    private static SiteLayout layout;
    private static String problem;
    private static int revision;

    private SiteSession() {}

    /** Increases whenever the open site, its layout or the packs change. */
    public static int revision() { return revision; }

    /** The last save or read problem, or null. */
    public static @Nullable String problem() { return problem; }

    private static Minecraft game() {
        var game = Minecraft.getInstance();
        if (!game.isSameThread()) throw new IllegalStateException("Site plans require the client thread");
        return game;
    }

    /** Loads the current world's sites once per world; false outside a world. */
    private static boolean ensureLoaded() {
        var game = game();
        String key = SiteWorld.worldKey(game);
        if (key == null) return false;
        if (key.equals(loadedKey)) return true;
        loadedKey = key;
        layout = null;
        Path dir = game.gameDirectory.toPath().resolve("observatory").resolve("sites");
        file = new SafeTextFile(dir.resolve(key + ".json"), MAX_BYTES);
        try {
            book = file.read(SiteJson::decodeBook, Book.empty());
            problem = null;
        } catch (IOException | RuntimeException failure) {
            book = Book.empty();
            problem = "Could not read " + file.file().getFileName() + "; it will be kept beside your next save";
            LOGGER.warn("Could not read Observatory site plans from {}", file.file(), failure);
        }
        revision++;
        return true;
    }

    public static Book book() {
        ensureLoaded();
        return book;
    }

    public static @Nullable Saved current() {
        return ensureLoaded() ? book.current() : null;
    }

    public static @Nullable SitePlan plan() {
        Saved saved = current();
        return saved == null ? null : saved.plan();
    }

    /** The open site worked out over its baseline, or null without a site or baseline. */
    public static @Nullable SiteLayout layout() {
        Saved saved = current();
        if (saved == null || saved.baseline() == null) return null;
        if (layout == null || layout.plan() != saved.plan() || layout.capture() != saved.baseline()) {
            layout = SiteLayout.of(saved.plan(), saved.baseline());
        }
        return layout;
    }

    /** Starts a new site over a box and reads its baseline; replaces nothing. */
    public static boolean create(String frame, SiteBox box, StyleGuide guide) {
        if (!ensureLoaded() || book.sites().size() >= SiteJson.MAX_PLANS) return false;
        var game = game();
        if (game.level == null) return false;
        var sites = new ArrayList<>(book.sites());
        String name = "Site " + (sites.size() + 1);
        sites.add(new Saved(SitePlan.of(name, frame, box, guide), SiteWorld.capture(game.level, box)));
        return store(new Book(sites, sites.size() - 1));
    }

    /** Moves the open site to a new box and reads its baseline again. */
    public static boolean rebox(String frame, SiteBox box) {
        Saved saved = current();
        var game = game();
        if (saved == null || game.level == null) return false;
        return replace(new Saved(saved.plan().withBox(frame, box), SiteWorld.capture(game.level, box)));
    }

    /** Reads the open site's baseline again from the world, for after a change made outside the plan. */
    public static boolean reread() {
        Saved saved = current();
        var game = game();
        if (saved == null || game.level == null) return false;
        return replace(new Saved(saved.plan(), SiteWorld.capture(game.level, saved.plan().box())));
    }

    /** Applies a change to the open plan and saves; false without a site or when nothing changed. */
    public static boolean edit(UnaryOperator<SitePlan> change) {
        Saved saved = current();
        if (saved == null) return false;
        SitePlan after = change.apply(saved.plan());
        if (after == saved.plan() || after.equals(saved.plan())) return false;
        return replace(new Saved(after, saved.baseline()));
    }

    public static boolean paint(int x, int y, int z, @Nullable Paint paint) {
        return edit(plan -> plan.painted(x, y, z, paint));
    }

    public static boolean select(int index) {
        if (!ensureLoaded() || index < 0 || index >= book.sites().size() || index == book.active()) return false;
        return store(new Book(book.sites(), index));
    }

    public static boolean deleteCurrent() {
        if (!ensureLoaded() || book.sites().isEmpty()) return false;
        var sites = new ArrayList<>(book.sites());
        sites.remove(book.active());
        return store(new Book(sites, Math.max(0, book.active() - 1)));
    }

    private static boolean replace(Saved saved) {
        var sites = new ArrayList<>(book.sites());
        sites.set(book.active(), saved);
        return store(new Book(sites, book.active()));
    }

    private static boolean store(Book next) {
        book = next;
        layout = null;
        revision++;
        try {
            file.write(SiteJson.encodeBook(book));
            problem = null;
        } catch (IOException | RuntimeException failure) {
            problem = "Could not save site plans: " + failure.getMessage();
            LOGGER.warn("Could not save Observatory site plans to {}", file.file(), failure);
        }
        return true;
    }

    // Style packs, shared by every world

    public static List<StyleGuide> packs() {
        if (packs == null) {
            packFile = new SafeTextFile(game().gameDirectory.toPath().resolve("observatory").resolve("style-packs.json"), PACK_BYTES);
            try {
                packs = packFile.read(SiteJson::decodePacks, List.of());
            } catch (IOException | RuntimeException failure) {
                packs = List.of();
                problem = "Could not read style-packs.json; it will be kept beside your next save";
                LOGGER.warn("Could not read Observatory style packs from {}", packFile.file(), failure);
            }
        }
        return packs;
    }

    /** Saves {@code guide} as a pack, replacing one with the same name; false when full. */
    public static boolean savePack(StyleGuide guide) {
        var list = new ArrayList<>(packs());
        list.removeIf(pack -> pack.name().equalsIgnoreCase(guide.name()));
        if (list.size() >= SiteJson.MAX_PACKS) return false;
        list.add(guide);
        packs = List.copyOf(list);
        revision++;
        try {
            packFile.write(SiteJson.encodePacks(packs));
        } catch (IOException | RuntimeException failure) {
            problem = "Could not save style packs: " + failure.getMessage();
            LOGGER.warn("Could not save Observatory style packs to {}", packFile.file(), failure);
        }
        return true;
    }

    public static boolean deletePack(String name) {
        var list = new ArrayList<>(packs());
        if (!list.removeIf(pack -> pack.name().equalsIgnoreCase(name))) return false;
        packs = List.copyOf(list);
        revision++;
        try {
            packFile.write(SiteJson.encodePacks(packs));
        } catch (IOException | RuntimeException failure) {
            problem = "Could not save style packs: " + failure.getMessage();
        }
        return true;
    }

    /** Reads a capture of the open site from the live world, for progress and ghosts; null without one. */
    static @Nullable SiteCapture live(ClientLevel level) {
        SitePlan plan = plan();
        return plan == null ? null : SiteWorld.capture(level, plan.box());
    }

    /** Forgets the loaded world on logout; files stay on disk. */
    public static void reset() {
        loadedKey = null;
        file = null;
        book = Book.empty();
        layout = null;
        revision++;
    }
}
