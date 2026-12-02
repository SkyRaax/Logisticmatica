package com.logisticmatica.client;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.container.LitematicaBitArray;
import fi.dy.masa.litematica.schematic.container.LitematicaBlockStateContainer;
import fi.dy.masa.litematica.util.BlockUtils;

/**
 * Pure helpers for material substitution: mapping one block onto another while preserving matching
 * block-state properties (so spruce stairs facing east become oak stairs facing east), enumerating a
 * schematic's original blocks, and (de)serialising blocks by registry id. No state of its own.
 */
public final class Substitutions {
	private Substitutions() {
	}

	/**
	 * The {@code from} state re-expressed as {@code toBlock}, copying every property the two blocks
	 * share (facing, axis, half, …). If the blocks have different property sets — e.g. a stair for a
	 * slab — we fall back to the target's default state rather than guess. A no-op maps to itself.
	 */
	public static BlockState withProperties(BlockState from, Block toBlock) {
		if (from.getBlock() == toBlock) {
			return from;
		}

		BlockState result = toBlock.defaultBlockState();

		if (haveSameProperties(from, result)) {
			for (Property<?> property : from.getProperties()) {
				result = copyProperty(result, from, property);
			}
		}

		return result;
	}

	@SuppressWarnings("unchecked")
	private static <T extends Comparable<T>> BlockState copyProperty(BlockState target, BlockState source, Property<T> property) {
		return target.setValue(property, source.getValue(property));
	}

	/** True when {@code to} keeps every block-state property of {@code from} (facing, half, ...). */
	public static boolean compatible(Block from, Block to) {
		return haveSameProperties(from.defaultBlockState(), to.defaultBlockState());
	}

	/** True if both blocks define exactly the same set of properties (same impl Litematica uses). */
	private static boolean haveSameProperties(BlockState a, BlockState b) {
		return a.getBlock().getStateDefinition().getProperties()
				.equals(b.getBlock().getStateDefinition().getProperties());
	}

	/**
	 * Every distinct, item-having block that actually appears in the schematic, read straight from the
	 * subregion palettes so the result is the <em>original</em> blocks even when a substitution overlay
	 * is active (palette reads bypass the {@code get()} overlay). Sorted by display name.
	 */
	public static List<Block> originalBlocks(LitematicaSchematic schematic) {
		Set<Block> blocks = new LinkedHashSet<>();

		for (String region : schematic.getAreas().keySet()) {
			LitematicaBlockStateContainer container = schematic.getSubRegionContainer(region);

			if (container == null) {
				continue;
			}

			for (BlockState state : container.getPalette().fromMapping()) {
				Block block = state.getBlock();

				// Skip air and blocks with no item — you cannot hold or count those as a material.
				if (block != Blocks.AIR && block.asItem() != Items.AIR) {
					blocks.add(block);
				}
			}
		}

		List<Block> out = new ArrayList<>(blocks);
		out.sort(Comparator.comparing(block -> block.getName().getString()));
		return out;
	}

	/**
	 * How many of each original block the schematic contains, counted from the palette ids
	 * (original blocks, unaffected by the substitution overlay). Used by the substitution editor (F6).
	 */
	public static Map<Block, Long> blockCounts(LitematicaSchematic schematic) {
		Map<Block, Long> counts = new HashMap<>();
		for (String region : schematic.getAreas().keySet()) {
			LitematicaBlockStateContainer container = schematic.getSubRegionContainer(region);
			if (container == null) continue;
			// Litematica only keeps getBlockCounts() up to date for blocks set in memory; a schematic
			// read from a file reports zeros. Count the palette ids straight from the backing array,
			// which also bypasses the substitution overlay on get().
			List<BlockState> mapping = container.getPalette().fromMapping();
			long[] perId = new long[mapping.size()];
			LitematicaBitArray array = container.getArray();
			for (long index = 0, size = array.size(); index < size; index++) {
				int id = array.getAt(index);
				if (id >= 0 && id < perId.length) perId[id]++;
			}
			for (int id = 0; id < perId.length; id++) {
				BlockState state = mapping.get(id);
				if (perId[id] > 0 && state != null && !state.isAir()) counts.merge(state.getBlock(), perId[id], Long::sum);
			}
		}
		return counts;
	}

	/** The last part of a block id, e.g. "stairs" for oak_stairs; used to suggest matching shapes. */
	public static String shape(Block block) {
		String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
		int index = path.lastIndexOf('_');
		return index >= 0 ? path.substring(index + 1) : path;
	}

	// ------------------------------------------------------------------ families (F5)

	/** Wood and stone families whose blocks share a common id prefix, longest prefixes first. */
	public static final List<String> WOOD_FAMILIES = List.of("pale_oak", "dark_oak", "oak", "spruce", "birch", "jungle",
			"acacia", "mangrove", "cherry", "bamboo", "crimson", "warped");
	public static final List<String> STONE_FAMILIES = List.of("polished_blackstone_brick", "polished_blackstone",
			"blackstone", "mossy_stone_brick", "stone_brick", "mossy_cobblestone", "cobblestone", "smooth_stone",
			"stone", "polished_granite", "granite", "polished_diorite", "diorite", "polished_andesite", "andesite",
			"cobbled_deepslate", "polished_deepslate", "deepslate_brick", "deepslate_tile", "smooth_sandstone",
			"cut_sandstone", "sandstone", "smooth_red_sandstone", "cut_red_sandstone", "red_sandstone",
			"prismarine_brick", "dark_prismarine", "prismarine", "red_nether_brick", "nether_brick", "smooth_quartz",
			"quartz", "purpur", "end_stone_brick", "mud_brick", "polished_tuff", "tuff_brick", "tuff",
			"resin_brick", "brick");

	/** The family a block belongs to, or null. */
	@Nullable
	public static String familyOf(Block block) {
		String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
		String best = null;
		for (List<String> families : List.of(WOOD_FAMILIES, STONE_FAMILIES)) {
			for (String family : families) {
				if ((path.equals(family) || path.startsWith(family + "_") || path.equals(family + "s"))
						&& (best == null || family.length() > best.length())) {
					best = family;
				}
			}
		}
		return best;
	}

	/** "dark_oak" -> "Dark Oak". */
	public static String familyName(String family) {
		StringBuilder out = new StringBuilder();
		for (String part : family.split("_")) {
			if (part.isEmpty()) continue;
			if (!out.isEmpty()) out.append(' ');
			out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
		}
		return out.toString();
	}

	public static boolean isWoodFamily(String family) {
		return WOOD_FAMILIES.contains(family);
	}

	/** The families present among these blocks, in a stable order. */
	public static List<String> familiesIn(List<Block> blocks) {
		Set<String> found = new LinkedHashSet<>();
		for (Block block : blocks) {
			String family = familyOf(block);
			if (family != null) found.add(family);
		}
		List<String> out = new ArrayList<>(found);
		out.sort(Comparator.naturalOrder());
		return out;
	}

	/**
	 * Maps every block of family {@code from} in {@code blocks} onto the same shape of family {@code to},
	 * e.g. oak_stairs to spruce_stairs and oak_planks to spruce_planks. Blocks without a counterpart are
	 * left out; the result keeps the original order.
	 */
	public static Map<Block, Block> familySwap(List<Block> blocks, String from, String to) {
		Map<Block, Block> out = new LinkedHashMap<>();
		for (Block block : blocks) {
			if (!from.equals(familyOf(block))) continue;
			String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
			String rest = path.substring(from.length());
			Block target = blockByPath(to + rest);
			// Plural/singular quirks: stone_bricks <-> stone_brick_*, bricks <-> brick_*.
			if (target == null && rest.equals("s")) target = blockByPath(to);
			if (target == null && rest.isEmpty()) target = blockByPath(to + "s");
			if (target != null && target != block) out.put(block, target);
		}
		return out;
	}

	@Nullable
	private static Block blockByPath(String path) {
		Identifier id = Identifier.tryParse("minecraft:" + path);
		if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) return null;
		Block block = BuiltInRegistries.BLOCK.getValue(id);
		return block == Blocks.AIR || block.asItem() == Items.AIR ? null : block;
	}

	/** Every block that can be a substitution target — i.e. has an item so it can be picked. Cached per language. */
	private static List<Block> substitutableBlocks;
	@Nullable private static String substitutableLanguage;

	public static List<Block> substitutableBlocks() {
		String language = Minecraft.getInstance().getLanguageManager().getSelected();
		if (!Objects.equals(language, substitutableLanguage)) {
			substitutableBlocks = null;
			substitutableLanguage = language;
		}
		if (substitutableBlocks == null) {
			List<Block> blocks = new ArrayList<>();

			for (Block block : BuiltInRegistries.BLOCK) {
				if (block != Blocks.AIR && block.asItem() != Items.AIR) {
					blocks.add(block);
				}
			}

			blocks.sort(Comparator.comparing(block -> block.getName().getString()));
			substitutableBlocks = blocks;
		}

		return substitutableBlocks;
	}

	public static String idOf(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).toString();
	}

	@Nullable
	public static Block blockOf(String id) {
		// Litematica's helper resolves the id through the block registry (and tolerates a trailing
		// "[properties]" suffix), which spares us referencing the resource-location type directly.
		return BlockUtils.getBlockFromString(id).orElse(null);
	}
}
