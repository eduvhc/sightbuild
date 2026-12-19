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
		StringBuilder prompt = new StringBuilder();
		site.appendPrompt(prompt);
		assertTrue(prompt.toString().contains("x=1 y=-2..-1,2"));
		assertTrue(prompt.toString().contains("AVAILABLE LIGHTING ITEMS: none"));
	}

	@Test
	void strictContextUsesOnlyOwnedMaterialsAndAvailableLights() {
		SurvivalSite site = SurvivalSite.capture(1, pos -> pos.y() < 0, List.of("minecraft:glowstone"));
		BuildContext context = context().withSurvivalSite(Map.of("minecraft:bricks", 5, "minecraft:glowstone", 1), site);
		String text = context.toPromptText("a trading stall with torches", 1024);
		assertTrue(text.contains("Max total blocks allowed: 6"));
		assertTrue(text.contains("AVAILABLE LIGHTING ITEMS (counts are in inventory below): minecraft:glowstone"));
		assertTrue(text.contains("minecraft:glowstone: 1"));
		assertFalse(text.contains("EASILY CRAFTABLE"));
		String system = ClaudeBuildClient.systemPrompt(context);
		assertTrue(system.contains("Every final NEW block"));
		assertTrue(system.contains("omit lighting entirely"));
		assertFalse(system.contains("Mossy Hearth Cottage"));
		assertTrue(ClaudeBuildClient.systemPrompt(context()).contains("Mossy Hearth Cottage"));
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
