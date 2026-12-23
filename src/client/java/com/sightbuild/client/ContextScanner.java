package com.sightbuild.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.Craftables;
import com.sightbuild.core.SurvivalSite;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

public final class ContextScanner {
	private static final Set<String> NATURAL_SURFACE_BLOCKS = Set.of(
			"air", "cave_air", "void_air", "grass_block", "dirt", "coarse_dirt", "podzol",
			"sand", "red_sand", "gravel", "stone", "deepslate", "andesite", "diorite", "granite",
			"water", "lava", "snow", "snow_block", "ice", "packed_ice", "clay", "mud",
			"short_grass", "tall_grass", "fern", "dandelion", "poppy", "oak_leaves", "birch_leaves",
			"spruce_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves", "mangrove_leaves",
			"cherry_leaves", "pale_oak_leaves", "bedrock", "netherrack", "soul_sand", "end_stone"
	);

	private ContextScanner() {}

	public static CompletableFuture<BuildContext> capture(Minecraft client, int scanRadius, boolean includeScreenshot) {
		ClientLevel level = client.level;
		LocalPlayer player = client.player;
		if (level == null || player == null) {
			return CompletableFuture.failedFuture(new IllegalStateException("Player must be in a world."));
		}

		BlockPos anchor = resolveAnchor(player, level);
		int playerRelX = player.blockPosition().getX() - anchor.getX();
		int playerRelY = player.blockPosition().getY() - anchor.getY();
		int playerRelZ = player.blockPosition().getZ() - anchor.getZ();
		String facing = player.getDirection().getName().toUpperCase();
		String biome = level.getBiome(anchor).unwrapKey()
				.map(k -> k.identifier().toString())
				.orElse("minecraft:unknown");
		String dimension = level.dimension().identifier().toString();

		int size = scanRadius * 2 + 1;
		int[][] heightmap = new int[size][size];
		String[][] surfaceBlocks = new String[size][size];
		int[][] waterDepth = new int[size][size];
		List<String> notable = new ArrayList<>();

		for (int dx = -scanRadius; dx <= scanRadius; dx++) {
			for (int dz = -scanRadius; dz <= scanRadius; dz++) {
				int wx = anchor.getX() + dx;
				int wz = anchor.getZ() + dz;
				int topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz) - 1;
				String topId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(new BlockPos(wx, topY, wz)).getBlock()).getPath();
				if (!NATURAL_SURFACE_BLOCKS.contains(topId) && notable.size() < 25) {
					notable.add(topId + " at (" + dx + "," + (topY - anchor.getY()) + "," + dz + ")");
				}

				int surfaceY = naturalGround(level, wx, topY, wz);
				heightmap[dx + scanRadius][dz + scanRadius] = surfaceY - anchor.getY();
				BlockState surfaceState = level.getBlockState(new BlockPos(wx, surfaceY, wz));
				surfaceBlocks[dx + scanRadius][dz + scanRadius] = BuiltInRegistries.BLOCK.getKey(surfaceState.getBlock()).getPath();
				waterDepth[dx + scanRadius][dz + scanRadius] = measureWaterDepth(level, wx, surfaceY, wz);
			}
		}

		Map<String, Integer> inventoryBlocks = scanInventoryBlocks(player.getInventory());
		Map<String, Integer> craftable = Craftables.deriveSuggestions(inventoryBlocks);

		if (!includeScreenshot) {
			return CompletableFuture.completedFuture(new BuildContext(
					anchor.getX(), anchor.getY(), anchor.getZ(),
					playerRelX, playerRelY, playerRelZ,
					facing, biome, dimension, scanRadius,
					heightmap, surfaceBlocks, waterDepth, notable,
					inventoryBlocks, craftable, null
			));
		}

		CompletableFuture<BuildContext> future = new CompletableFuture<>();
		try {
			Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), 2, nativeImage -> {
				String base64 = encodePngAndClose(nativeImage);
				future.complete(new BuildContext(
						anchor.getX(), anchor.getY(), anchor.getZ(),
						playerRelX, playerRelY, playerRelZ,
						facing, biome, dimension, scanRadius,
						heightmap, surfaceBlocks, waterDepth, notable,
						inventoryBlocks, craftable, base64
				));
			});
		} catch (Exception e) {
			SightbuildClient.LOGGER.warn("Screenshot capture failed; continuing with terrain + inventory only", e);
			future.complete(new BuildContext(
					anchor.getX(), anchor.getY(), anchor.getZ(),
					playerRelX, playerRelY, playerRelZ,
					facing, biome, dimension, scanRadius,
					heightmap, surfaceBlocks, waterDepth, notable,
					inventoryBlocks, craftable, null
			));
		}
		return future;
	}

	static BuildContext withSurvivalSite(Minecraft client, BuildContext context, int radius) {
		ClientLevel level = client.level;
		BlockPos anchor = new BlockPos(context.anchorX(), context.anchorY(), context.anchorZ());
		Map<String, Integer> inventory = SurvivalMaterials.inventory(client.player.getInventory());
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		SurvivalSite site = SurvivalSite.capture(radius, relative -> {
			pos.set(anchor.getX() + relative.x(), anchor.getY() + relative.y(), anchor.getZ() + relative.z());
			return !level.isInWorldBounds(pos) || !level.hasChunkAt(pos)
					|| !level.getWorldBorder().isWithinBounds(pos) || !level.getBlockState(pos).isAir();
		}, SurvivalMaterials.lightSources(inventory));
		return context.withSurvivalSite(inventory, site);
	}

	/**
	 * the built blocks within {@code radius} of the anchor, so the model can improve them instead of building blind.
	 * stone- and earth-like blocks at or below their column's natural ground are bedrock geology, not builds.
	 */
	static BuildContext withExisting(Minecraft client, BuildContext context, int radius) {
		ClientLevel level = client.level;
		Map<BuildPlan.RelPos, String> built = new LinkedHashMap<>();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = -radius; x <= radius; x++) {
			for (int z = -radius; z <= radius; z++) {
				int wx = context.anchorX() + x, wz = context.anchorZ() + z;
				pos.set(wx, context.anchorY(), wz);
				if (!level.hasChunkAt(pos)) continue;
				int ground = naturalGround(level, wx, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz) - 1, wz);
				for (int y = -radius; y <= radius * 2; y++) {
					pos.setY(context.anchorY() + y);
					BlockState state = level.getBlockState(pos);
					if (natural(state) || (pos.getY() <= ground && geology(state))) continue;
					Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
					built.put(new BuildPlan.RelPos(x, y, z), "minecraft".equals(id.getNamespace()) ? id.getPath() : id.toString());
				}
			}
		}
		return context.withExisting(built);
	}

	private static final Set<String> GEOLOGY = Set.of(
			"sandstone", "red_sandstone", "terracotta", "gravel", "clay", "calcite", "dripstone_block", "smooth_basalt",
			"magma_block", "amethyst_block", "budding_amethyst", "obsidian");

	/** blocks the world generates in the ground, which players also build with above it. */
	private static boolean geology(BlockState state) {
		return state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER) || state.is(BlockTags.DIRT)
				|| state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA) || state.is(BlockTags.ICE) || state.is(BlockTags.SNOW)
				|| state.is(BlockTags.SUBSTRATE_OVERWORLD)
				|| GEOLOGY.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath());
	}

	/** air, fluids, plants, leaves, ores and the natural ground blocks: everything a build did not put there. */
	static boolean natural(BlockState state) {
		if (state.isAir() || !state.getFluidState().isEmpty() || state.canBeReplaced() || state.is(BlockTags.LEAVES)) return true;
		String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		return NATURAL_SURFACE_BLOCKS.contains(path) || path.endsWith("_ore") || state.is(BlockTags.FLOWERS)
				|| state.is(BlockTags.SAPLINGS);
	}

	/** the top natural ground block at or below {@code topY}, looking under buildings and tree trunks. */
	private static int naturalGround(ClientLevel level, int wx, int topY, int wz) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(wx, topY, wz);
		for (int y = topY; y > topY - 48 && y >= level.getMinY(); y--) {
			BlockState state = level.getBlockState(pos.setY(y));
			if (!state.getFluidState().isEmpty()) return y;
			if (natural(state) && !state.isAir() && !state.canBeReplaced() && !state.is(BlockTags.LEAVES)
					&& state.isSolid()) return y;
		}
		return topY;
	}

	private static final Set<String> WATER_COLUMN_BLOCKS = Set.of(
			"water", "kelp", "kelp_plant", "seagrass", "tall_seagrass", "bubble_column"
	);

	/** counts water (and underwater plant) blocks from the surface down, so piers can be sized to the riverbed. */
	private static int measureWaterDepth(ClientLevel level, int wx, int surfaceY, int wz) {
		int depth = 0;
		while (depth < 24) {
			BlockState state = level.getBlockState(new BlockPos(wx, surfaceY - depth, wz));
			String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
			if (!WATER_COLUMN_BLOCKS.contains(id)) break;
			depth++;
		}
		return depth;
	}

	public static BlockPos resolveAnchor(LocalPlayer player, ClientLevel level) {
		HitResult hit = player.pick(48.0, 0.0f, false);
		if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
			return blockHit.getBlockPos().above();
		}
		Vec3 look = player.getLookAngle().scale(5.0);
		int tx = (int) Math.floor(player.getX() + look.x);
		int tz = (int) Math.floor(player.getZ() + look.z);
		int ty = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
		return new BlockPos(tx, ty, tz);
	}

	public static Map<String, Integer> scanInventoryBlocks(Inventory inventory) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		int size = inventory.getContainerSize();
		for (int i = 0; i < size; i++) {
			ItemStack stack = inventory.getItem(i);
			if (stack.isEmpty()) continue;
			if (stack.getItem() instanceof BlockItem blockItem) {
				Block block = blockItem.getBlock();
				Identifier key = BuiltInRegistries.BLOCK.getKey(block);
				counts.merge(key.toString(), stack.getCount(), Integer::sum);
			}
		}
		return counts.entrySet().stream()
				.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
				.collect(LinkedHashMap::new, (m, e) -> m.put(e.getKey(), e.getValue()), Map::putAll);
	}

	private static String encodePngAndClose(NativeImage image) {
		Path temp = null;
		try (image) {
			temp = Files.createTempFile("sightbuild-view-", ".png");
			image.writeToFile(temp);
			byte[] bytes = Files.readAllBytes(temp);
			return Base64.getEncoder().encodeToString(bytes);
		} catch (Exception e) {
			SightbuildClient.LOGGER.warn("Failed to encode screenshot PNG", e);
			return null;
		} finally {
			if (temp != null) {
				try {
					Files.deleteIfExists(temp);
				} catch (Exception ignored) {
				}
			}
		}
	}
}
