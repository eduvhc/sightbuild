package com.sightbuild.core;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class SurvivalSiteTest {
	@Test
	void capturesTerrainObstaclesAndAirAboveAndBelowOverhangs() {
		SurvivalSite site = SurvivalSite.capture(2, pos -> pos.y() < 0
				|| (pos.x() == 1 && pos.z() == 0 && pos.y() == 2), List.of());
		assertTrue(site.unavailable(new BuildPlan.RelPos(0, -1, 0)));
		assertTrue(site.unavailable(new BuildPlan.RelPos(1, 2, 0)));
		assertFalse(site.unavailable(new BuildPlan.RelPos(1, 1, 0)));
		assertFalse(site.unavailable(new BuildPlan.RelPos(1, 3, 0)));
		assertTrue(site.unavailable(new BuildPlan.RelPos(3, 0, 0)));
		assertTrue(site.unavailable(new BuildPlan.RelPos(0, 5, 0)));
		assertTrue(site.unavailable(new BuildPlan.RelPos(Integer.MIN_VALUE, 0, 0)));
		assertEquals(-1, site.groundY(0, 0));
		assertEquals(List.of("2"), site.occupiedAboveGround(1, 0));
		assertEquals(List.of(), site.occupiedAboveGround(0, 0));
	}

	@Test
	void strictContextUsesOnlyOwnedMaterialsAndAvailableLights() {
		SurvivalSite site = SurvivalSite.capture(1, pos -> pos.y() < 0, List.of("minecraft:glowstone"));
		BuildContext context = context().withSurvivalSite(Map.of("minecraft:bricks", 5, "minecraft:glowstone", 1), site);
		String text = BuildPrompt.user(context, "a trading stall with torches", 1024);
		assertTrue(text.contains("MAX BLOCKS: 6"));
		assertTrue(text.contains("LIGHTING: glowstone"));
		assertTrue(text.contains("INVENTORY (exact counts): bricks 5, glowstone 1"));
		assertTrue(text.contains("PLACEMENT: x and z -1..1, y -1..2."));
		assertTrue(text.contains("z=-1..1: all -1"));
		assertTrue(text.contains("OCCUPIED above ground: none"));
		assertFalse(text.contains("CRAFTABLE"));
		assertTrue(text.strip().endsWith("REQUEST: a trading stall with torches"));
		String system = BuildPrompt.system(context);
		assertTrue(system.contains("use only block ids listed in INVENTORY"));
		assertTrue(system.contains("leave lighting out"));
		assertFalse(system.contains("Mossy Hearth Cottage"));
		assertFalse(system.contains("gable_roof"));
		assertTrue(BuildPrompt.system(context()).contains("Mossy Hearth Cottage"));
	}

	@Test
	void acceptsObservedCodexOperationAliasAndPreservesProviderUsage() {
		var usage = new GenerationUsage("gpt-6.2-sol", 14401, 132);
		var plan = BuildPlan.fromProviderResponse("""
				{"name":"Centered Brick Row","palette":{"brick":"minecraft:bricks"},
				"ops":[{"op":"line","block":"brick","x1":-1,"y1":0,"z1":0,"x2":1,"y2":0,"z2":0}]}
				""", 3, 10, "ChatGPT", usage);
		assertEquals(Map.of("minecraft:bricks", 3), plan.compile(3, 10).requiredBaseBlocks());
		assertEquals(usage, plan.usage());
		var failure = assertThrows(BuildModelClient.UnusablePlanException.class, () ->
				BuildPlan.fromProviderResponse("{\"ops\":[]}", 3, 10, "ChatGPT", usage));
		assertEquals(usage, failure.usage());
	}

	private BuildContext context() {
		return new BuildContext(0, 64, 0, 0, 0, 1, "NORTH", "minecraft:plains", "minecraft:overworld", 1,
				new int[3][3], new String[3][3], new int[3][3], List.of(), Map.of("minecraft:bricks", 5),
				Map.of("minecraft:torch", 32), null);
	}
}
