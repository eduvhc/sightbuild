package com.sightbuild.core;

import java.util.List;
import java.util.Map;

public record BuildContext(
		int anchorX,
		int anchorY,
		int anchorZ,
		int playerRelX,
		int playerRelY,
		int playerRelZ,
		String facing,
		String biome,
		String dimension,
		int scanRadius,
		int[][] relativeHeightmap,
		String[][] surfaceBlocks,
		int[][] waterDepth,
		List<String> nearbyNotableBlocks,
		Map<String, Integer> inventoryBlocks,
		Map<String, Integer> craftableSuggestions,
		String screenshotBase64Png,
		SurvivalSite survivalSite,
		/** built blocks around the anchor by relative cell, ids without "minecraft:"; natural terrain, plants and water are left out. */
		Map<BuildPlan.RelPos, String> existing
) {
	public BuildContext(int anchorX, int anchorY, int anchorZ, int playerRelX, int playerRelY, int playerRelZ,
			String facing, String biome, String dimension, int scanRadius, int[][] relativeHeightmap,
			String[][] surfaceBlocks, int[][] waterDepth, List<String> nearbyNotableBlocks,
			Map<String, Integer> inventoryBlocks, Map<String, Integer> craftableSuggestions, String screenshotBase64Png) {
		this(anchorX, anchorY, anchorZ, playerRelX, playerRelY, playerRelZ, facing, biome, dimension,
				scanRadius, relativeHeightmap, surfaceBlocks, waterDepth, nearbyNotableBlocks, inventoryBlocks,
				craftableSuggestions, screenshotBase64Png, null, null);
	}

	public int gridSize() {
		return scanRadius * 2 + 1;
	}

	public BuildContext withOwnedBuildingBlocks(Map<String, Integer> ownedBlocks) {
		return withSurvivalSite(ownedBlocks, survivalSite);
	}

	public BuildContext withSurvivalSite(Map<String, Integer> ownedBlocks, SurvivalSite site) {
		return new BuildContext(anchorX, anchorY, anchorZ, playerRelX, playerRelY, playerRelZ,
				facing, biome, dimension, scanRadius, relativeHeightmap, surfaceBlocks, waterDepth,
				nearbyNotableBlocks, Map.copyOf(ownedBlocks), Map.of(), screenshotBase64Png, site, existing);
	}

	public BuildContext withExisting(Map<BuildPlan.RelPos, String> blocks) {
		return new BuildContext(anchorX, anchorY, anchorZ, playerRelX, playerRelY, playerRelZ,
				facing, biome, dimension, scanRadius, relativeHeightmap, surfaceBlocks, waterDepth,
				nearbyNotableBlocks, inventoryBlocks, craftableSuggestions, screenshotBase64Png, survivalSite,
				Map.copyOf(blocks));
	}

	/**
	 * the natural ground's top y in a column, for terraforming: the scanned heightmap inside the scan, the survival
	 * site beyond it, and otherwise the nearest scanned edge.
	 */
	public int groundAt(int relX, int relZ) {
		int r = scanRadius;
		if (Math.abs(relX) <= r && Math.abs(relZ) <= r) return surfaceOffsetAt(relX, relZ);
		if (survivalSite != null && Math.abs(relX) <= survivalSite.radius() && Math.abs(relZ) <= survivalSite.radius()) {
			return survivalSite.groundY(relX, relZ);
		}
		return surfaceOffsetAt(Math.max(-r, Math.min(r, relX)), Math.max(-r, Math.min(r, relZ)));
	}

	public int surfaceOffsetAt(int relX, int relZ) {
		int gx = relX + scanRadius;
		int gz = relZ + scanRadius;
		if (gx < 0 || gz < 0 || gx >= relativeHeightmap.length || gz >= relativeHeightmap[0].length) {
			return 0;
		}
		return relativeHeightmap[gx][gz];
	}
}
