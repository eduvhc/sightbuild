package com.sightbuild.core;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class RenovationTest {
	private static BuildPlan.RelPos at(int x, int y, int z) {
		return new BuildPlan.RelPos(x, y, z);
	}

	private static BuildPlan.CompiledPlan compile(String json, int maxBlocks, IntBinaryOperator ground) {
		return BuildPlan.fromJson(json).compile(maxBlocks, 12, ground);
	}

	@Test
	void airEmptiesCellsWithoutSpendingTheBlockBudget() {
		var c = compile("""
				{"ops":[["box","stone",0,0,0,2,0,0],["box","air",-3,0,-3,-1,1,-1],["set","air",1,0,0]]}""", 3, (x, z) -> -1);
		assertEquals(Map.of(at(0, 0, 0), "minecraft:stone", at(2, 0, 0), "minecraft:stone"), c.blocks());
		assertEquals(19, c.removals().size());
		assertTrue(c.removals().contains(at(1, 0, 0)));
		assertFalse(c.requiredBaseBlocks().containsKey("minecraft:air"));
	}

	@Test
	void aLaterOpDecidesEachCell() {
		var c = compile("""
				{"ops":[["set","air",0,0,0],["set","stone",0,0,0],["set","stone",1,0,0],["set","air",1,0,0]]}""", 1, (x, z) -> -1);
		assertEquals(Map.of(at(0, 0, 0), "minecraft:stone"), c.blocks());
		assertEquals(java.util.Set.of(at(1, 0, 0)), c.removals());
	}

	@Test
	void anAirOnlyPlanIsStillAUsablePlan() {
		var plan = BuildPlan.fromProviderResponse("{\"ops\":[[\"box\",\"air\",0,0,0,1,1,1]]}", 10, 10, "ChatGPT", null);
		assertEquals(8, plan.compile(10, 10).removals().size());
	}

	@Test
	void groundFillsUpOrDigsDownToItsHeightAndTopsTheSurface() {
		IntBinaryOperator hill = (x, z) -> x < 0 ? -3 : 1;
		var c = compile("""
				{"ops":[["ground","dirt",-2,-1,2,1,-1,{"top":"grass_block"}]]}""", 1024, hill);
		assertEquals("minecraft:dirt", c.blocks().get(at(-1, -2, 0)));
		assertEquals("minecraft:grass_block", c.blocks().get(at(-1, -1, 0)));
		assertFalse(c.blocks().containsKey(at(-1, -3, 0)), "existing ground below the fill stays");
		assertTrue(c.removals().containsAll(List.of(at(1, 0, 0), at(1, 1, 0))));
		assertEquals("minecraft:grass_block", c.blocks().get(at(1, -1, 0)));
		assertFalse(c.blocks().containsKey(at(3, -1, 0)), "no blend means nothing outside the area");
	}

	@Test
	void blendSlopesTheEdgesBackToTheLandWithoutAStraightTerrace() {
		var c = compile("""
				{"ops":[["ground","dirt",-2,-2,2,2,4,{"blend":4}]]}""", 4096, (x, z) -> -1);
		Map<Integer, Integer> tops = new HashMap<>();
		c.blocks().keySet().forEach(p -> {
			if (p.z() == 0) tops.merge(p.x(), p.y(), Math::max);
		});
		assertEquals(4, tops.get(2));
		assertTrue(tops.get(4) < 4 && tops.get(4) > -1, tops.toString());
		assertTrue(tops.get(5) <= tops.get(4), tops.toString());
		assertFalse(tops.containsKey(8), "beyond the blend the land is untouched");
		long ringHeights = java.util.stream.IntStream.rangeClosed(-6, 6)
				.map(z -> c.blocks().keySet().stream().filter(p -> p.x() == 4 && p.z() == z).mapToInt(BuildPlan.RelPos::y).max().orElse(-1))
				.distinct().count();
		assertTrue(ringHeights > 1, "the slope's contour varies along the edge");
		assertEquals(c.blocks(), compile("""
				{"ops":[["ground","dirt",-2,-2,2,2,4,{"blend":4}]]}""", 4096, (x, z) -> -1).blocks(), "deterministic");
	}

	@Test
	void theRenovationExampleReplacesTheFlatRoofAndTerraformsTheYard() {
		String p = BuildPrompt.creativeSystem();
		int start = p.indexOf('{', p.indexOf("EXAMPLE 3"));
		var c = BuildPlan.fromJson(p.substring(start)).compile(1024, 10, (x, z) -> (x + z) % 3 == 0 ? -2 : -1);
		assertTrue(c.removals().contains(at(0, 4, 0)), "the flat roof is dug out");
		assertTrue(c.blocks().get(at(0, 4, -3)).startsWith("minecraft:"), "an overhanging stair roof replaces it");
		assertEquals("minecraft:spruce_door[facing=south,half=lower]", c.blocks().get(at(0, 1, 2)));
		assertTrue(c.blocks().containsKey(at(-6, -1, -5)) || c.removals().contains(at(-6, -1, -5)) || c.blocks().containsKey(at(-6, -2, -5)));
		assertTrue(c.blocks().size() < 700, c.blocks().size() + " blocks");
		assertTrue(c.blocks().values().stream().noneMatch(v -> v.contains("mix(")));
	}

	@Test
	void existingBlocksReachThePromptAsMergedRows() {
		Map<BuildPlan.RelPos, String> hut = new HashMap<>();
		for (int z = -2; z <= 2; z++) {
			hut.put(at(-3, 1, z), "oak_planks");
			hut.put(at(1, 1, z), "oak_planks");
			hut.put(at(2, 1, z), "oak_planks");
		}
		hut.put(at(0, 0, 0), "chest");
		BuildContext context = context().withExisting(hut);
		String text = BuildPrompt.user(context, "improve my house", 1024);
		assertTrue(text.contains("y=0 chest z=0 x=0\n"), text);
		assertTrue(text.contains("y=1 oak_planks z=-2..2 x=-3,1..2\n"), text);
		assertFalse(text.contains("NEARBY STRUCTURES"));
		assertTrue(BuildPrompt.user(context().withExisting(Map.of()), "a hut", 1024).contains("EXISTING: nothing built here"));
	}

	@Test
	void groundBeyondTheScanFollowsTheNearestScannedColumn() {
		int[][] heights = {{0, 1, 2}, {3, 4, 5}, {6, 7, 8}};
		BuildContext c = new BuildContext(0, 64, 0, 0, 0, 1, "NORTH", "minecraft:plains", "minecraft:overworld", 1,
				heights, new String[3][3], new int[3][3], List.of(), Map.of(), Map.of(), null);
		assertEquals(4, c.groundAt(0, 0));
		assertEquals(8, c.groundAt(5, 9));
		assertEquals(0, c.groundAt(-7, -7));
	}

	private static BuildContext context() {
		return new BuildContext(0, 64, 0, 0, 0, 1, "NORTH", "minecraft:plains", "minecraft:overworld", 1,
				new int[3][3], new String[3][3], new int[3][3], List.of("oak_planks at (1,1,0)"), Map.of(), Map.of(), null);
	}
}
