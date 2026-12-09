package dev.observatory.client.palette;

import com.mojang.blaze3d.platform.NativeImage;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.SpriteSampler;
import dev.observatory.palette.SpriteSampler.PixelRect;
import dev.observatory.palette.PatternSampler;
import dev.observatory.palette.SwatchBuilder;
import dev.observatory.palette.TexturePattern;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.GameMasterBlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.common.Tags;
import org.jetbrains.annotations.Nullable;

/**
 * Reads a block's colors from the baked model and block atlas the client is drawing with, so the
 * active resource packs are included. Runs on the client thread only: the atlas images it reads are
 * freed when resources reload.
 */
final class SwatchExtractor {
    private static final Direction[] SIDES_AND_GENERAL = {
            Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, null};
    private final Map<SpriteKey, SpriteSampler.Sample> samples = new HashMap<>();
    private final Map<SpriteKey, TexturePattern> patterns = new HashMap<>();
    private final RandomSource random = RandomSource.create();

    private record SpriteKey(ResourceLocation atlas, ResourceLocation sprite, PixelRect rect, int tint) {}

    /**
     * @param level and {@code position} give a placed block its biome tint; pass null for the
     *     game's default tint
     * @return null when the block draws nothing this reader can see, or its model failed to load
     */
    @Nullable
    BlockSwatch extract(BlockState state, @Nullable BlockAndTintGetter level, @Nullable BlockPos position) {
        var game = Minecraft.getInstance();
        Block block = state.getBlock();
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        var traits = EnumSet.noneOf(Trait.class);
        var builder = new SwatchBuilder();
        RenderShape shape = state.getRenderShape();

        if (shape == RenderShape.INVISIBLE && !state.getFluidState().isEmpty()) {
            if (!addFluid(state, level, position, builder)) return null;
            traits.add(Trait.TINTED);
        } else if (shape == RenderShape.INVISIBLE) {
            return null;
        } else {
            var model = game.getBlockRenderer().getBlockModel(state);
            for (Direction direction : SIDES_AND_GENERAL) {
                random.setSeed(42L);
                for (BakedQuad quad : model.getQuads(state, direction, random, ModelData.EMPTY, null)) {
                    TextureAtlasSprite sprite = quad.getSprite();
                    if (missing(sprite)) continue;
                    int tint = 0xFFFFFF;
                    if (quad.isTinted()) {
                        traits.add(Trait.TINTED);
                        tint = tint(state, level, position, quad.getTintIndex());
                    }
                    PixelRect rect = rect(quad, sprite);
                    builder.add(side(quad.getDirection()), sample(sprite, rect, tint), pattern(sprite, rect, tint),
                            area(quad.getVertices()));
                }
            }
            if (shape != RenderShape.MODEL) traits.add(Trait.APPROXIMATE);
            if (builder.isEmpty()) {
                // Block-entity renderers such as chests draw outside the block model.
                TextureAtlasSprite particle = model.getParticleIcon(ModelData.EMPTY);
                if (missing(particle)) return null;
                var whole = PixelRect.whole(particle.contents().width(), particle.contents().height());
                builder.add(SwatchBuilder.Side.HORIZONTAL, sample(particle, whole, 0xFFFFFF), pattern(particle, whole, 0xFFFFFF), 1);
                traits.add(Trait.APPROXIMATE);
            }
        }
        // Command, structure and jigsaw blocks are for operators only; nobody builds with them.
        var item = block.asItem();
        if (item != Items.AIR && !(item instanceof GameMasterBlockItem)) traits.add(Trait.ITEM);
        if (block instanceof FallingBlock) traits.add(Trait.FALLS);
        if (state.is(Tags.Blocks.ORES)) traits.add(Trait.ORE);
        if (state.hasBlockEntity()) traits.add(Trait.BLOCK_ENTITY);
        if (faces(state)) traits.add(Trait.FACING);
        if (block instanceof InfestedBlock) traits.add(Trait.INFESTED);
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) traits.add(Trait.PICKAXE);
        if (state.is(BlockTags.MINEABLE_WITH_AXE)) traits.add(Trait.AXE);
        if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) traits.add(Trait.SHOVEL);
        if (state.is(BlockTags.MINEABLE_WITH_HOE)) traits.add(Trait.HOE);
        try {
            if (state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) traits.add(Trait.FULL_BLOCK);
            if (Block.isShapeFullBlock(state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))) traits.add(Trait.CUBE);
            if (state.getLightEmission(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) > 0) traits.add(Trait.LIGHT);
        } catch (RuntimeException exception) {
            // Some modded shapes need a real world; treat the block as neither full nor lit.
        }
        return builder.build(id, traits);
    }

    private boolean addFluid(BlockState state, @Nullable BlockAndTintGetter level, @Nullable BlockPos position,
            SwatchBuilder builder) {
        var fluid = state.getFluidState();
        var extensions = IClientFluidTypeExtensions.of(fluid);
        ResourceLocation texture = level != null && position != null
                ? extensions.getStillTexture(fluid, level, position) : extensions.getStillTexture();
        if (texture == null) return false;
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(texture);
        if (missing(sprite)) return false;
        int tint = level != null && position != null
                ? extensions.getTintColor(fluid, level, position) : extensions.getTintColor();
        var whole = PixelRect.whole(sprite.contents().width(), sprite.contents().height());
        builder.add(SwatchBuilder.Side.UP, sample(sprite, whole, tint & 0xFFFFFF), pattern(sprite, whole, tint & 0xFFFFFF), 1);
        return true;
    }

    /** Whether the block has a front: a direction property named like vanilla's, which mods reuse. */
    private static boolean faces(BlockState state) {
        for (Property<?> property : state.getProperties()) {
            if (property instanceof DirectionProperty && property.getName().equals("facing")) return true;
        }
        return false;
    }

    static int tint(BlockState state, @Nullable BlockAndTintGetter level, @Nullable BlockPos position, int index) {
        try {
            int color = Minecraft.getInstance().getBlockColors().getColor(state, level, position, index);
            return color == -1 ? 0xFFFFFF : color & 0xFFFFFF;
        } catch (RuntimeException exception) {
            // A mod's color handler that needs a world position; fall back to the untinted texture.
            return 0xFFFFFF;
        }
    }

    private static boolean missing(TextureAtlasSprite sprite) {
        return sprite == null || MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name());
    }

    private static SwatchBuilder.Side side(Direction direction) {
        if (direction == Direction.UP) return SwatchBuilder.Side.UP;
        if (direction == Direction.DOWN) return SwatchBuilder.Side.DOWN;
        return SwatchBuilder.Side.HORIZONTAL;
    }

    /** The texture rectangle a quad shows, from its texture coordinates. */
    private static PixelRect rect(BakedQuad quad, TextureAtlasSprite sprite) {
        int[] vertices = quad.getVertices();
        double minU = 1, minV = 1, maxU = 0, maxV = 0;
        for (int vertex = 0; vertex < 4; vertex++) {
            int base = vertex * IQuadTransformer.STRIDE + IQuadTransformer.UV0;
            double u = sprite.getUOffset(Float.intBitsToFloat(vertices[base]));
            double v = sprite.getVOffset(Float.intBitsToFloat(vertices[base + 1]));
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
        }
        var contents = sprite.contents();
        return PixelRect.fromFractions(minU, minV, maxU, maxV, contents.width(), contents.height());
    }

    /** A quad's area in square blocks, from its two diagonals. */
    private static double area(int[] vertices) {
        float[][] points = new float[4][3];
        for (int vertex = 0; vertex < 4; vertex++) {
            int base = vertex * IQuadTransformer.STRIDE + IQuadTransformer.POSITION;
            for (int axis = 0; axis < 3; axis++) points[vertex][axis] = Float.intBitsToFloat(vertices[base + axis]);
        }
        double ax = points[2][0] - points[0][0], ay = points[2][1] - points[0][1], az = points[2][2] - points[0][2];
        double bx = points[3][0] - points[1][0], by = points[3][1] - points[1][1], bz = points[3][2] - points[1][2];
        double cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
        return Math.sqrt(cx * cx + cy * cy + cz * cz) / 2;
    }

    private SpriteSampler.Sample sample(TextureAtlasSprite sprite, PixelRect rect, int tint) {
        var key = new SpriteKey(sprite.atlasLocation(), sprite.contents().name(), rect, tint);
        var cached = samples.get(key);
        if (cached != null) return cached;
        var contents = sprite.contents();
        NativeImage image = contents.getOriginalImage();
        SpriteSampler.Sample sample = image.format() != NativeImage.Format.RGBA
                ? new SpriteSampler.Sample(new dev.observatory.palette.ColorAccumulator(), 0)
                : SpriteSampler.sample(new NativePixels(image), contents.width(), contents.height(), rect, tint);
        samples.put(key, sample);
        return sample;
    }

    private TexturePattern pattern(TextureAtlasSprite sprite, PixelRect rect, int tint) {
        var key = new SpriteKey(sprite.atlasLocation(), sprite.contents().name(), rect, tint);
        var cached = patterns.get(key);
        if (cached != null) return cached;
        var contents = sprite.contents();
        NativeImage image = contents.getOriginalImage();
        TexturePattern pattern = image.format() != NativeImage.Format.RGBA ? TexturePattern.UNKNOWN
                : PatternSampler.measure(new NativePixels(image), contents.width(), contents.height(), rect, tint);
        patterns.put(key, pattern);
        return pattern;
    }

    private record NativePixels(NativeImage image) implements SpriteSampler.PixelImage {
        @Override public int width() { return image.getWidth(); }
        @Override public int height() { return image.getHeight(); }
        @Override public int abgr(int x, int y) { return image.getPixelRGBA(x, y); }
    }
}
