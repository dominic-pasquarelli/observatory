package dev.observatory.client.palette;

import dev.observatory.palette.BlockSwatch.Face;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.jetbrains.annotations.Nullable;

/**
 * A block's default appearance seen straight from above and straight from the south, as flat
 * textured quads in a unit square, without lighting or shading. Captured from the client's baked
 * model, so resource packs and connected-texture mods show their default (unconnected) texture.
 * Holds atlas texture coordinates: discard it whenever resources reload.
 */
public record BlockLook(Map<View, List<FlatQuad>> views, boolean approximate) {
    /** Which way the block is seen. */
    public enum View {
        /** From above, north at the top. */
        TOP,
        /** From the south, up at the top. */
        SIDE
    }

    /**
     * One quad of the projection: corner positions in the unit square (0,0 top-left), atlas texture
     * coordinates, the tint to multiply the texture by, and how far from the viewer it lies.
     */
    public record FlatQuad(ResourceLocation atlas, ResourceLocation sprite, float[] x, float[] y, float[] u, float[] v, int tint,
            float depth) {}

    public static final BlockLook EMPTY = new BlockLook(Map.of(View.TOP, List.of(), View.SIDE, List.of()), true);

    public BlockLook {
        views = Map.copyOf(views);
    }

    public List<FlatQuad> quads(View view) { return views.getOrDefault(view, List.of()); }

    public boolean isEmpty() { return quads(View.TOP).isEmpty() && quads(View.SIDE).isEmpty(); }

    /**
     * The view that shows the chosen face. For all faces, the side unless the block is seen mostly
     * from above, as with carpets, rails and pressure plates.
     */
    public View view(Face face) {
        return switch (face) {
            case TOP -> View.TOP;
            case SIDES -> View.SIDE;
            case ALL -> area(View.SIDE) >= area(View.TOP) || quads(View.TOP).isEmpty() ? View.SIDE : View.TOP;
        };
    }

    private double area(View view) {
        double total = 0;
        for (FlatQuad quad : quads(view)) {
            float[] x = quad.x(), y = quad.y();
            total += Math.abs((x[2] - x[0]) * (y[3] - y[1]) - (x[3] - x[1]) * (y[2] - y[0])) / 2;
        }
        return total;
    }

    private static final Direction[] SIDES_AND_GENERAL = {
            Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};

    /** Reads a block state's look. Client thread only. */
    static BlockLook capture(BlockState state) {
        var game = Minecraft.getInstance();
        RenderShape shape = state.getRenderShape();
        if (shape == RenderShape.INVISIBLE && !state.getFluidState().isEmpty()) return fluid(state);
        if (shape == RenderShape.INVISIBLE) return EMPTY;
        var model = game.getBlockRenderer().getBlockModel(state);
        var random = RandomSource.create();
        var top = new ArrayList<FlatQuad>();
        var side = new ArrayList<FlatQuad>();
        for (Direction direction : SIDES_AND_GENERAL) {
            random.setSeed(42L);
            for (BakedQuad quad : model.getQuads(state, direction, random, ModelData.EMPTY, null)) {
                if (missing(quad.getSprite())) continue;
                int tint = quad.isTinted() ? SwatchExtractor.tint(state, null, null, quad.getTintIndex()) : 0xFFFFFF;
                project(quad, tint, View.TOP, top);
                project(quad, tint, View.SIDE, side);
            }
        }
        boolean approximate = shape != RenderShape.MODEL;
        if (top.isEmpty() && side.isEmpty()) {
            // Block-entity renderers such as chests draw outside the block model.
            TextureAtlasSprite particle = model.getParticleIcon(ModelData.EMPTY);
            if (missing(particle)) return EMPTY;
            var whole = List.of(square(particle, 0xFFFFFF));
            return new BlockLook(new EnumMap<>(Map.of(View.TOP, whole, View.SIDE, whole)), true);
        }
        Comparator<FlatQuad> farFirst = Comparator.comparingDouble(FlatQuad::depth).reversed();
        top.sort(farFirst);
        side.sort(farFirst);
        var views = new EnumMap<View, List<FlatQuad>>(View.class);
        views.put(View.TOP, List.copyOf(top));
        views.put(View.SIDE, List.copyOf(side));
        return new BlockLook(views, approximate);
    }

    private static BlockLook fluid(BlockState state) {
        var fluid = state.getFluidState();
        var extensions = IClientFluidTypeExtensions.of(fluid);
        ResourceLocation texture = extensions.getStillTexture();
        if (texture == null) return EMPTY;
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(texture);
        if (missing(sprite)) return EMPTY;
        var whole = List.of(square(sprite, extensions.getTintColor() & 0xFFFFFF));
        return new BlockLook(Map.of(View.TOP, whole, View.SIDE, whole), false);
    }

    private static FlatQuad square(TextureAtlasSprite sprite, int tint) {
        return new FlatQuad(sprite.atlasLocation(), sprite.contents().name(), new float[] {0, 0, 1, 1}, new float[] {0, 1, 1, 0},
                new float[] {sprite.getU0(), sprite.getU0(), sprite.getU1(), sprite.getU1()},
                new float[] {sprite.getV0(), sprite.getV1(), sprite.getV1(), sprite.getV0()}, tint, 0);
    }

    /**
     * Adds the quad as seen in {@code view} if it faces the viewer. Quads seen edge-on or from behind
     * are left out; the remaining ones are drawn furthest first.
     */
    private static void project(BakedQuad quad, int tint, View view, List<FlatQuad> out) {
        int[] vertices = quad.getVertices();
        float[][] points = new float[4][3];
        float[] u = new float[4], v = new float[4];
        int color = -1;
        for (int vertex = 0; vertex < 4; vertex++) {
            int base = vertex * IQuadTransformer.STRIDE;
            for (int axis = 0; axis < 3; axis++) {
                points[vertex][axis] = Float.intBitsToFloat(vertices[base + IQuadTransformer.POSITION + axis]);
            }
            u[vertex] = Float.intBitsToFloat(vertices[base + IQuadTransformer.UV0]);
            v[vertex] = Float.intBitsToFloat(vertices[base + IQuadTransformer.UV0 + 1]);
            if (vertex == 0) color = vertices[base + IQuadTransformer.COLOR];
        }
        // Outward normal from the diagonals; baked quads wind counter-clockwise seen from outside.
        float ax = points[2][0] - points[0][0], ay = points[2][1] - points[0][1], az = points[2][2] - points[0][2];
        float bx = points[3][0] - points[1][0], by = points[3][1] - points[1][1], bz = points[3][2] - points[1][2];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        double length = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (length < 1e-6) return;
        double facing = (view == View.TOP ? ny : nz) / length;
        if (facing < 0.05) return;
        float[] x = new float[4], y = new float[4];
        float depth = 0;
        for (int vertex = 0; vertex < 4; vertex++) {
            float[] point = points[vertex];
            if (view == View.TOP) {
                x[vertex] = point[0];
                y[vertex] = point[2];
                depth += 1 - point[1];
            } else {
                x[vertex] = point[0];
                y[vertex] = 1 - point[1];
                depth += 1 - point[2];
            }
        }
        out.add(new FlatQuad(quad.getSprite().atlasLocation(), quad.getSprite().contents().name(), x, y, u, v, multiply(tint, abgrToRgb(color)), depth / 4));
    }

    private static int abgrToRgb(int abgr) {
        return (abgr & 0xFF) << 16 | (abgr >> 8 & 0xFF) << 8 | (abgr >> 16 & 0xFF);
    }

    static int multiply(int first, int second) {
        int r = (first >> 16 & 0xFF) * (second >> 16 & 0xFF) / 255;
        int g = (first >> 8 & 0xFF) * (second >> 8 & 0xFF) / 255;
        int b = (first & 0xFF) * (second & 0xFF) / 255;
        return r << 16 | g << 8 | b;
    }

    private static boolean missing(@Nullable TextureAtlasSprite sprite) {
        return sprite == null || MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name());
    }
}
