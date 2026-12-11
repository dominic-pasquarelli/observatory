package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.ExportResult;
import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.api.ObservatoryPanel.SchedulePreview;
import dev.observatory.api.ObservatoryPanel.State;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.model.HorseBreeding;
import dev.observatory.model.HorsePairing;
import dev.observatory.model.InspectionData.EnclosureStatus;
import dev.observatory.model.InspectionData.EnclosureView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionLimits;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Session-local workflow shared by the native panel and the SDK adapter. */
public final class ClientPanel {
    private static Tab tab = Tab.NEARBY;
    private static boolean explicitTab;
    private static boolean worldChooser;
    private static UUID lastSelection;
    private static NearbyCategory category = NearbyCategory.ALL;
    private static String search = "";
    private static NearbyOrder.Sort nearbySort = NearbyOrder.Sort.KEPT;
    private static List<UUID> nearbyOrder = List.of();
    private static UUID nearbySelection;
    private static UUID animalSelection;
    private static boolean nearbySelectionSet;
    private static boolean animalSelectionSet;
    private static WorldLayer draftLayer;
    private static int draftOffset;
    private static int golemOffset;
    private static int spawnerOffset;
    /** The chosen preview time, or null to follow the observed time of day. */
    private static Integer previewTick;
    private static UUID primaryHorse;
    private static UUID horseMate;
    private static HorsePairing.Goal goal = HorsePairing.Goal.BALANCED;
    private static EnclosureView rankedEnclosure;
    private static HorsePairing.Goal rankedGoal;
    private static List<HorsePairing.Pair> ranked = List.of();
    private static UUID inspectorAnchor;

    private ClientPanel() {}

    private static Minecraft game() {
        var minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) throw new IllegalStateException("Client panel requires the owning client thread");
        return minecraft;
    }

    public static State state() {
        return new State(game().screen instanceof ObservatoryScreen, tab, worldChooser, category, search,
                highlightedNearby(), highlightedAnimal(), worldLayer(), worldOffset(), previewTick(), horseMate(), goal);
    }

    public static boolean open(Tab requested) {
        var minecraft = game();
        if (minecraft.level == null || minecraft.player == null) return false;
        if (requested != null) selectTab(requested);
        if (!(minecraft.screen instanceof ObservatoryScreen)) ClientState.openScreen();
        return true;
    }

    static void opened(Tab focus) {
        UUID selected = ClientState.selected();
        if (focus != null) changeTab(focus);
        else if (!explicitTab) {
            if (selected != null && !Objects.equals(selected, lastSelection)) changeTab(Tab.INSPECTOR);
            else if (tab == Tab.ENCLOSURE && !ClientState.hasEnclosureAnchor()
                    || tab == Tab.BEES && !ApiaryClient.hasAnchor() && ClientState.clientOnly()
                    || tab == Tab.VILLAGE && !VillageClient.hasTarget() && ClientState.clientOnly()
                    || tab == Tab.WORLD && ClientState.clientOnly()
                    || tab == Tab.INSPECTOR && selected == null) changeTab(Tab.NEARBY);
        }
        explicitTab = false;
    }

    static void closed() {
        lastSelection = ClientState.selected();
        worldChooser = false;
    }

    static void reset() {
        tab = Tab.NEARBY;
        explicitTab = false;
        worldChooser = false;
        lastSelection = null;
        category = NearbyCategory.ALL;
        search = "";
        nearbySort = NearbyOrder.Sort.KEPT;
        nearbyOrder = List.of();
        nearbySelection = null;
        animalSelection = null;
        nearbySelectionSet = false;
        animalSelectionSet = false;
        draftLayer = null;
        draftOffset = 0;
        golemOffset = 0;
        spawnerOffset = 0;
        previewTick = null;
        primaryHorse = null;
        horseMate = null;
        goal = HorsePairing.Goal.BALANCED;
        rankedEnclosure = null;
        rankedGoal = null;
        ranked = List.of();
        inspectorAnchor = null;
    }

    public static boolean close() {
        if (!(game().screen instanceof ObservatoryScreen screen)) return false;
        screen.closePanel();
        return true;
    }

    public static void selectTab(Tab requested) {
        explicitTab = !(game().screen instanceof ObservatoryScreen);
        changeTab(requested);
    }

    static void changeTab(Tab requested) {
        tab = Objects.requireNonNull(requested, "tab");
        worldChooser = false;
        if (tab == Tab.WORLD) ClientState.setEnclosureFocus(false);
        else if (tab == Tab.ENCLOSURE) ClientState.setEnclosureFocus(true);
    }

    static Tab tab() { return tab; }
    static boolean worldChooserOpen() { return worldChooser; }
    static NearbyCategory category() { return category; }
    static String search() { return search; }
    static NearbyOrder.Sort nearbySort() { return nearbySort; }
    static void setNearbySort(NearbyOrder.Sort sort) { nearbySort = Objects.requireNonNull(sort, "sort"); }
    /** The Nearby row order last shown, kept for the session so reopening the panel does not reshuffle it. */
    static List<UUID> nearbyOrder() { return nearbyOrder; }
    static void setNearbyOrder(List<UUID> order) { nearbyOrder = List.copyOf(order); }

    public static boolean pickInWorld() {
        var minecraft = game();
        if (minecraft.level == null || minecraft.player == null) return false;
        ClientState.setInspect(true);
        close();
        return true;
    }

    public static void setFilter(NearbyCategory value, String query) {
        game();
        category = Objects.requireNonNull(value, "category");
        Objects.requireNonNull(query, "search");
        search = query.substring(0, Math.min(64, query.length()));
    }

    public static List<MobView> nearbyMobs() {
        game();
        return ClientState.latestObservation().map(observation -> matchingMobs(observation.snapshot().mobs()))
                .orElseGet(List::of);
    }

    static List<MobView> matchingMobs(List<MobView> mobs) {
        String query = search.strip().toLowerCase(Locale.ROOT);
        return mobs.stream().filter(mob -> category == NearbyCategory.ALL || category.name().equalsIgnoreCase(mob.category()))
                .filter(mob -> query.isEmpty() || mob.name().toLowerCase(Locale.ROOT).contains(query)
                        || mob.type().toLowerCase(Locale.ROOT).contains(query)
                        || translatedType(mob).toLowerCase(Locale.ROOT).contains(query)
                        || shortId(mob.profession()).toLowerCase(Locale.ROOT).replace('_', ' ').contains(query))
                .toList();
    }

    private static String translatedType(MobView mob) {
        String id = mob.type();
        return Component.translatableWithFallback("entity." + id.replace(':', '.'),
                shortId(id).replace('_', ' ')).getString();
    }

    private static String shortId(String value) { return value.substring(value.indexOf(':') + 1); }

    static UUID highlightedNearby() {
        return nearbySelectionSet ? nearbySelection : ClientState.selected();
    }
    static UUID highlightedAnimal() {
        return animalSelectionSet ? animalSelection : ClientState.locatedEnclosureAnimal();
    }
    static void setNearbyRow(UUID mob) {
        nearbySelection = mob;
        nearbySelectionSet = true;
    }
    static void setAnimalRow(UUID mob) {
        animalSelection = mob;
        animalSelectionSet = true;
    }

    public static boolean highlightNearby(UUID mob) {
        game();
        if (mob != null && nearbyMobs().stream().noneMatch(candidate -> mob.equals(candidate.id()))) return false;
        setNearbyRow(mob);
        return true;
    }

    public static boolean highlightEnclosureAnimal(UUID mob) {
        game();
        if (mob != null && !isEnclosureAnimal(mob)) return false;
        setAnimalRow(mob);
        return true;
    }

    private static boolean isEnclosureAnimal(UUID mob) {
        EnclosureView enclosure = liveEnclosure();
        return mob != null && enclosure != null && enclosure.animals().stream().anyMatch(animal -> mob.equals(animal.id()));
    }

    public static boolean inspectHighlightedMob() {
        game();
        UUID mob = highlightedNearby();
        if (mob == null || nearbyMobs().stream().noneMatch(candidate -> mob.equals(candidate.id()))) return false;
        ClientState.select(mob);
        selectTab(Tab.INSPECTOR);
        return true;
    }

    public static boolean inspectHighlightedAnimal() {
        game();
        UUID mob = highlightedAnimal();
        if (!isEnclosureAnimal(mob)) return false;
        ClientState.select(mob);
        selectTab(Tab.INSPECTOR);
        return true;
    }

    /** Checks the wander odds of the animal highlighted in the Enclosure tab and shows them in the Inspector. */
    public static boolean wanderHighlightedAnimal() {
        game();
        UUID mob = highlightedAnimal();
        if (!isEnclosureAnimal(mob) || !WanderClient.check(mob)) return false;
        selectTab(Tab.INSPECTOR);
        return true;
    }

    /** Checks the wander odds of the selected mob and shows them in the Inspector. */
    public static boolean wanderSelected() {
        game();
        if (!WanderClient.checkSelected()) return false;
        selectTab(Tab.INSPECTOR);
        return true;
    }

    public static boolean locateHighlightedAnimal() {
        game();
        UUID mob = highlightedAnimal();
        if (!isEnclosureAnimal(mob)) return false;
        if (mob.equals(ClientState.locatedEnclosureAnimal())) {
            ClientState.clearLocatedEnclosureAnimal();
            return true;
        }
        if (!ClientState.locateEnclosureAnimal(mob)) return false;
        ClientState.setInspect(false);
        close();
        return true;
    }

    public static void setWorldChooser(boolean open) {
        game();
        selectTab(Tab.WORLD);
        worldChooser = open;
    }

    static WorldLayer worldLayer() {
        if (draftLayer != null) return draftLayer;
        return ClientState.worldLayer == WorldLayer.NONE ? WorldLayer.HOSTILE_SPAWN : ClientState.worldLayer;
    }

    static void changeWorldLayer(WorldLayer layer) {
        if (Objects.requireNonNull(layer, "layer") == WorldLayer.NONE) {
            throw new IllegalArgumentException("NONE is not a selectable World overlay");
        }
        if (draftLayer == null) {
            switch (ClientState.worldLayer) {
                case GOLEM_SPAWN -> golemOffset = clampOffset(WorldLayer.GOLEM_SPAWN, ClientState.worldOffset);
                case SPAWNER -> spawnerOffset = ClientState.worldOffset;
                case STRUCTURES -> { }
                default -> draftOffset = ClientState.worldOffset;
            }
        }
        draftLayer = layer;
    }

    static int worldOffset() {
        WorldLayer layer = worldLayer();
        if (draftLayer == null) return clampOffset(layer, ClientState.worldOffset);
        return switch (layer) {
            case GOLEM_SPAWN -> golemOffset;
            case SPAWNER -> spawnerOffset;
            case STRUCTURES -> 0;
            default -> draftOffset;
        };
    }

    private static int clampOffset(WorldLayer layer, int value) {
        return switch (layer) {
            // The spawner check covers its three feet heights; the World tab filters them instead.
            case STRUCTURES, SPAWNER -> 0;
            case GOLEM_SPAWN -> Math.clamp(value, -InspectionLimits.GOLEM_VERTICAL_RANGE, InspectionLimits.GOLEM_VERTICAL_RANGE);
            default -> Math.clamp(value, -InspectionLimits.MAX_WORLD_OFFSET, InspectionLimits.MAX_WORLD_OFFSET);
        };
    }

    public static void setWorldDraft(WorldLayer layer, int offset) {
        game();
        changeWorldLayer(layer);
        int clamped = clampOffset(layer, offset);
        switch (layer) {
            case GOLEM_SPAWN -> golemOffset = clamped;
            case SPAWNER -> spawnerOffset = clamped;
            case STRUCTURES -> { }
            default -> draftOffset = clamped;
        }
    }

    public static boolean scanWorldDraft() {
        var minecraft = game();
        if (minecraft.level == null || minecraft.player == null || !ClientState.serverToolsAvailable()) return false;
        if (worldLayer() == WorldLayer.GOLEM_SPAWN) {
            var selected = ClientState.selectedView();
            if (!ClientState.isFresh() || selected == null || !"villager".equals(selected.category())) return false;
        }
        return ClientState.scanWorld(worldLayer(), worldOffset());
    }

    static int previewTick() {
        if (previewTick != null) return previewTick;
        int now = currentDayTick();
        return now >= 0 ? now : 6000;
    }

    /** The observed time of day, or -1 before the first usable snapshot. */
    static int currentDayTick() {
        var snapshot = ClientState.snapshot();
        return "ok".equals(snapshot.status()) ? (int) Math.floorMod(snapshot.dayTime(), 24000) : -1;
    }

    /** True until the preview is moved; it then keeps its time for the session or until {@link #followSchedulePreviewNow()}. */
    static boolean schedulePreviewFollowsNow() { return previewTick == null; }

    static void followSchedulePreviewNow() { previewTick = null; }


    public static void setSchedulePreviewTick(int tick) {
        game();
        previewTick = Math.clamp(tick, 0, 23999);
    }

    public static Optional<SchedulePreview> schedulePreview() {
        game();
        return ClientState.latestObservation().flatMap(observation -> schedulePreview(ClientState.selectedView()));
    }

    static Optional<SchedulePreview> schedulePreview(MobView mob) {
        if (mob == null || mob.schedule().isEmpty()) return Optional.empty();
        int preview = previewTick();
        String activity = mob.schedule().getLast().activity();
        int latestTick = -1;
        for (var entry : mob.schedule()) {
            if (entry.tick() <= preview && entry.tick() > latestTick) {
                latestTick = entry.tick();
                activity = entry.activity();
            }
        }
        String kind = switch (shortId(activity)) {
            case "rest" -> "home";
            case "work" -> "work";
            case "meet" -> "meeting";
            default -> "";
        };
        var destination = mob.destinations().stream().filter(value -> value.kind().equals(kind)).findFirst();
        return Optional.of(new SchedulePreview(preview, activity, destination));
    }

    public static boolean showTrades() {
        game();
        var selected = ClientState.selectedView();
        if (ClientState.latestObservation().isEmpty() || selected == null || selected.trades() == null) return false;
        selectTab(Tab.INSPECTOR);
        inspectorAnchor = selected.id();
        return true;
    }

    static boolean takeInspectorAnchor() {
        boolean requested = inspectorAnchor != null && inspectorAnchor.equals(ClientState.selected());
        inspectorAnchor = null;
        return requested;
    }

    static UUID horseMate() {
        var selected = ClientState.selectedView();
        UUID current = selected != null && selected.horse() != null ? selected.id() : null;
        if (!Objects.equals(current, primaryHorse)) {
            primaryHorse = current;
            horseMate = null;
        }
        return horseMate;
    }

    public static List<MobView> horseMateCandidates() {
        game();
        return ClientState.latestObservation().map(observation ->
                horseMateCandidates(ClientState.selectedView(), observation.snapshot().mobs())).orElseGet(List::of);
    }

    static List<MobView> horseMateCandidates(MobView selected, List<MobView> mobs) {
        if (selected == null || selected.horse() == null || selected.age() < 0) return List.of();
        return mobs.stream().filter(mob -> mob.horse() != null && mob.age() >= 0 && !mob.id().equals(selected.id()))
                .sorted(Comparator.comparing(MobView::name, String.CASE_INSENSITIVE_ORDER).thenComparing(MobView::id))
                .toList();
    }

    public static boolean setHorseMate(UUID mate) {
        game();
        horseMate();
        if (mate != null && horseMateCandidates().stream().noneMatch(candidate -> mate.equals(candidate.id()))) return false;
        horseMate = mate;
        return true;
    }

    public static Optional<HorseBreeding.Comparison> horseComparison() {
        game();
        var selected = ClientState.selectedView();
        UUID mate = horseMate();
        if (selected == null || mate == null) return Optional.empty();
        return horseMateCandidates().stream().filter(candidate -> mate.equals(candidate.id())).findFirst()
                .map(candidate -> HorseBreeding.compare(selected.horse(), candidate.horse()));
    }

    static HorsePairing.Goal pairingGoal() { return goal; }

    public static void setPairingGoal(HorsePairing.Goal choice) {
        game();
        goal = Objects.requireNonNull(choice, "goal");
    }

    private static EnclosureView liveEnclosure() {
        if (ClientState.enclosurePending()) return null;
        return ClientState.latestObservation().map(observation -> observation.snapshot().enclosure())
                .filter(view -> view.status().enclosed()).orElse(null);
    }

    public static List<HorsePairing.Pair> recommendedPairs() {
        game();
        return rankedPairs(liveEnclosure());
    }

    static List<HorsePairing.Pair> rankedPairs(EnclosureView enclosure) {
        if (!Objects.equals(enclosure, rankedEnclosure) || goal != rankedGoal) {
            rankedEnclosure = enclosure;
            rankedGoal = goal;
            ranked = enclosure != null && enclosure.status().enclosed()
                    ? HorsePairing.rank(enclosure.animals(), goal) : List.of();
        }
        return ranked;
    }

    public static boolean setRecommendedPairHighlighted(boolean highlight) {
        game();
        if (!highlight) {
            ClientState.highlightPair(null, null);
            return true;
        }
        return recommendedPairs().stream().findFirst().map(pair -> {
            ClientState.highlightPair(pair.first().id(), pair.second().id());
            return ClientState.pairHighlighted(pair.first().id(), pair.second().id());
        }).orElse(false);
    }

    public static CompletableFuture<ExportResult> exportJson() {
        game();
        return ClientSnapshotExport.request();
    }
}
