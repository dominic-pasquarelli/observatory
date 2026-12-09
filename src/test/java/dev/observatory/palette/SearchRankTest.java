package dev.observatory.palette;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SearchRankTest {
    @Test void wholeWordsOutrankLettersInsideAWord() {
        // "pl" is inside "sapling" but starts "Planks": a player typing "oak pl" means planks.
        int planks = SearchRank.of("Dark Oak Planks", "minecraft:dark_oak_planks", "oak pl");
        int sapling = SearchRank.of("Oak Sapling", "minecraft:oak_sapling", "oak pl");
        assertEquals(SearchRank.WORD_STARTS, planks);
        assertEquals(SearchRank.CONTAINS, sapling);
        assertTrue(planks < sapling);
    }

    @Test void exactAndPrefixMatchesComeFirst() {
        assertEquals(SearchRank.EXACT, SearchRank.of("Stone", "minecraft:stone", " STONE "));
        assertEquals(SearchRank.EXACT, SearchRank.of("Stone", "minecraft:stone", "minecraft:stone"));
        assertEquals(SearchRank.PREFIX, SearchRank.of("Stone Bricks", "minecraft:stone_bricks", "stone b"));
        assertEquals(SearchRank.PREFIX, SearchRank.of("Weathered Copper", "minecraft:weathered_copper", "minecraft:wea"));
    }

    @Test void idWordsCountWhenTheNameDiffers() {
        // A resource pack or mod can name a block differently from its ID.
        assertEquals(SearchRank.WORD_STARTS, SearchRank.of("Smooth Basalt", "create:polished_basalt", "smooth pol"));
        assertEquals(SearchRank.WORD_STARTS, SearchRank.of("Andesite Casing", "create:andesite_casing", "create cas"));
    }
}
