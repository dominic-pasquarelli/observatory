/**
 * Colours, glyphs and names for the seed explorer. Vanilla biomes and structures have chosen
 * colours; anything else, including every modded entry, gets a colour derived from what the
 * server reports about it (its biome tags, climate and colour overrides) plus a small stable
 * variation from its id, so neighbouring modded biomes stay distinguishable. Pure functions.
 */

const vanillaBiomes = {
  "minecraft:ocean": 0x2f5fb0, "minecraft:deep_ocean": 0x1e3c78, "minecraft:warm_ocean": 0x2f8fb8,
  "minecraft:lukewarm_ocean": 0x2f74b8, "minecraft:deep_lukewarm_ocean": 0x204f8a, "minecraft:cold_ocean": 0x2d4f9a,
  "minecraft:deep_cold_ocean": 0x1d3570, "minecraft:frozen_ocean": 0x6c8fc4, "minecraft:deep_frozen_ocean": 0x45659e,
  "minecraft:mushroom_fields": 0xa86fb0, "minecraft:river": 0x3f7fd6, "minecraft:frozen_river": 0x9cb9e6,
  "minecraft:beach": 0xe0d496, "minecraft:snowy_beach": 0xeee8cc, "minecraft:stony_shore": 0x8d9393,
  "minecraft:plains": 0x8db360, "minecraft:sunflower_plains": 0xa8c15a, "minecraft:snowy_plains": 0xe8f0f2,
  "minecraft:ice_spikes": 0xb8dbf0, "minecraft:desert": 0xe4cb7b, "minecraft:swamp": 0x4f6e3c,
  "minecraft:mangrove_swamp": 0x3e6a42, "minecraft:forest": 0x3f7f2f, "minecraft:flower_forest": 0x7fb04a,
  "minecraft:birch_forest": 0x6fa851, "minecraft:old_growth_birch_forest": 0x5d9445, "minecraft:dark_forest": 0x2c5120,
  "minecraft:taiga": 0x3b6b52, "minecraft:old_growth_pine_taiga": 0x4d5e3f, "minecraft:old_growth_spruce_taiga": 0x3f5a3c,
  "minecraft:snowy_taiga": 0x9fb8b2, "minecraft:savanna": 0xbda950, "minecraft:savanna_plateau": 0xa7974a,
  "minecraft:windswept_savanna": 0x9f9a5e, "minecraft:windswept_hills": 0x7c8a78, "minecraft:windswept_gravelly_hills": 0x8f938c,
  "minecraft:windswept_forest": 0x51735a, "minecraft:jungle": 0x3a9a26, "minecraft:sparse_jungle": 0x62a83c,
  "minecraft:bamboo_jungle": 0x5fae2c, "minecraft:badlands": 0xc86a35, "minecraft:eroded_badlands": 0xd77c40,
  "minecraft:wooded_badlands": 0xa8683a, "minecraft:meadow": 0x8fc271, "minecraft:cherry_grove": 0xe7a7c6,
  "minecraft:grove": 0xc4d8d0, "minecraft:snowy_slopes": 0xdbe6ea, "minecraft:frozen_peaks": 0xf2f7fa,
  "minecraft:jagged_peaks": 0xdfe6ea, "minecraft:stony_peaks": 0x9aa0a0, "minecraft:deep_dark": 0x10343c,
  "minecraft:dripstone_caves": 0x7a6450, "minecraft:lush_caves": 0x4fae5c, "minecraft:the_void": 0x111111,
  "minecraft:nether_wastes": 0x8a3a2c, "minecraft:soul_sand_valley": 0x5c4a3c, "minecraft:crimson_forest": 0xa3202f,
  "minecraft:warped_forest": 0x1f8a80, "minecraft:basalt_deltas": 0x4a4a50, "minecraft:the_end": 0xc9c48a,
  "minecraft:end_highlands": 0xd8d49a, "minecraft:end_midlands": 0xc2be86, "minecraft:small_end_islands": 0xa9a676,
  "minecraft:end_barrens": 0x9c9a72
};

// The first matching category sets a modded biome's base colour; later ones only tint it.
const categoryColors = [
  ["deep_ocean", 0x1f3a72], ["ocean", 0x2f5fb0], ["river", 0x3f7fd6], ["beach", 0xe0d496], ["stony_shores", 0x8d9393],
  ["mushroom", 0xa86fb0], ["nether", 0x8a3a2c], ["end", 0xc9c48a], ["underground", 0x6a5a4a], ["peak", 0xe6ecef],
  ["slope", 0xcbd6dc], ["badlands", 0xc86a35], ["desert", 0xe4cb7b], ["savanna", 0xbda950], ["jungle", 0x3a9a26],
  ["swamp", 0x4f6e3c], ["spooky", 0x5c5254], ["magical", 0x8a6fc4], ["taiga", 0x3b6b52], ["birch", 0x6fa851],
  ["flower", 0x7fb04a], ["forest", 0x3f7f2f], ["windswept", 0x7c8a78], ["mountain", 0x8c9499], ["hill", 0x6f8f55],
  ["lush", 0x5fbf6f], ["plains", 0x8db360], ["snowy", 0xe6eef0]
];

const unknownColor = 0x3a3f44;

/** A 32-bit FNV-1a hash of `text`. */
export function hashText(text) {
  let hash = 0x811c9dc5;
  for (let index = 0; index < text.length; index++) {
    hash ^= text.charCodeAt(index);
    hash = Math.imul(hash, 0x01000193) >>> 0;
  }
  return hash >>> 0;
}

function mix(color, other, amount) {
  const channel = shift => Math.round(((color >> shift) & 255) * (1 - amount) + ((other >> shift) & 255) * amount);
  return (channel(16) << 16) | (channel(8) << 8) | channel(0);
}

/** Varies lightness by up to ±`amount` from a stable hash, so related biomes stay apart. */
function vary(color, id, amount) {
  const offset = ((hashText(id) & 0xff) / 255 - .5) * 2 * amount;
  return offset >= 0 ? mix(color, 0xffffff, offset) : mix(color, 0x000000, -offset);
}

/** The RGB colour for a biome catalog entry. */
export function biomeColor(biome) {
  if (!biome) return unknownColor;
  const known = vanillaBiomes[biome.id];
  if (known !== undefined) return known;
  const categories = new Set(biome.categories ?? []);
  let base = null;
  for (const [category, color] of categoryColors) {
    if (categories.has(category)) {
      base = color;
      break;
    }
  }
  if (base === null) base = biome.grass ?? biome.foliage ?? climateColor(biome);
  if (categories.has("snowy") && base !== categoryColors.at(-1)[1]) base = mix(base, 0xf2f6f8, .38);
  if (categories.has("ocean") || categories.has("river")) {
    // Warm water reads lighter and greener, cold water paler.
    if (biome.temperature >= .8) base = mix(base, 0x2fa0b8, .35);
    else if (biome.temperature <= .1) base = mix(base, 0x9cb9e6, .35);
  }
  return vary(base, biome.id, .12);
}

function climateColor(biome) {
  const temperature = Math.max(-1, Math.min(2, biome.temperature ?? .5));
  const downfall = Math.max(0, Math.min(1, biome.downfall ?? .5));
  if (temperature < .15) return 0xdfe8ea;
  if (temperature > 1.5 && downfall < .2) return 0xd6bd6c;
  // Greener and darker with more rain, yellower when warm and dry.
  return mix(mix(0xa6b45a, 0x2f7a2c, downfall), 0xc9b45a, Math.max(0, (temperature - 1) / 1.5) * .5);
}

export function cssColor(color, alpha = 1) {
  const red = (color >> 16) & 255;
  const green = (color >> 8) & 255;
  const blue = color & 255;
  return alpha >= 1 ? `rgb(${red} ${green} ${blue})` : `rgb(${red} ${green} ${blue} / ${alpha})`;
}

/** Whether dark text reads better than light text on `color`. */
export function lightBackground(color) {
  return .2126 * ((color >> 16) & 255) + .7152 * ((color >> 8) & 255) + .0722 * (color & 255) > 150;
}

const vanillaStructures = {
  village: [0x58c46a, "V"], pillager_outpost: [0xe0574c, "Po"], mansion: [0x9a6a3e, "Mn"], monument: [0x45c8d8, "Om"],
  desert_pyramid: [0xe0c070, "Dp"], jungle_pyramid: [0x4f9a3a, "Jt"], swamp_hut: [0x6c7f52, "Wh"], igloo: [0xdfeaf2, "Ig"],
  shipwreck: [0xa57a4f, "Sw"], ocean_ruin: [0x5fb0b0, "Or"], buried_treasure: [0xf2c94c, "Bt"], ruined_portal: [0xa56ad8, "Rp"],
  mineshaft: [0x9aa0a6, "Ms"], stronghold: [0xc58cff, "St"], ancient_city: [0x2fa7c0, "Ac"], trail_ruins: [0xd88c4a, "Tr"],
  trial_chambers: [0xd07a40, "Tc"], fortress: [0xb33a3a, "Nf"], bastion_remnant: [0x6a6070, "Br"], nether_fossil: [0xe6dcc0, "Fo"],
  end_city: [0xd6a8f0, "Ec"]
};

/** Readable words for a registry id's path: `minecraft:village_plains` → `Village plains`. */
export function words(id) {
  const path = String(id).split(":").pop().split("/").pop().replaceAll("_", " ").trim();
  return path ? path[0].toUpperCase() + path.slice(1) : String(id);
}

export function namespace(id) {
  const index = String(id).indexOf(":");
  return index > 0 ? id.slice(0, index) : "minecraft";
}

/**
 * The colour, short glyph and shape for a structure: a vanilla family by its id, otherwise a
 * colour from its id and its initials. Underground structures draw as squares.
 */
export function structureStyle(structure) {
  const id = structure?.id ?? "";
  const path = id.split(":").pop();
  if (namespace(id) === "minecraft") {
    for (const [family, [color, glyph]] of Object.entries(vanillaStructures)) {
      if (path === family || path.startsWith(family + "_") || path.endsWith("_" + family)) {
        return { color, glyph, shape: family === "stronghold" ? "star" : shapeOf(structure) };
      }
    }
  }
  const hue = hashText(id) % 360;
  const glyph = path.split(/[_/]/).filter(Boolean).slice(0, 2).map(part => part[0].toUpperCase()).join("") || "?";
  return { color: hslColor(hue, .55, .6), glyph, shape: shapeOf(structure) };
}

function shapeOf(structure) {
  return structure?.step === "underground_structures" || structure?.step === "strongholds" ? "square" : "circle";
}

function hslColor(hue, saturation, lightness) {
  const chroma = (1 - Math.abs(2 * lightness - 1)) * saturation;
  const sector = hue / 60;
  const second = chroma * (1 - Math.abs(sector % 2 - 1));
  const [red, green, blue] = sector < 1 ? [chroma, second, 0] : sector < 2 ? [second, chroma, 0]
    : sector < 3 ? [0, chroma, second] : sector < 4 ? [0, second, chroma] : sector < 5 ? [second, 0, chroma] : [chroma, 0, second];
  const offset = lightness - chroma / 2;
  const channel = value => Math.round((value + offset) * 255);
  return (channel(red) << 16) | (channel(green) << 8) | channel(blue);
}
