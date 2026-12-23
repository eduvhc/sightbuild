package com.sightbuild.eval;

import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildPrompt;
import com.sightbuild.core.SurvivalSite;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * keeps every prompt within a size budget, so a change that bloats what the model reads fails here first, and
 * writes each prompt to build/prompts for reading. budgets are characters; about 3 characters make one token.
 */
class PromptBudgetTest {
	private static final Path OUT = Path.of("build/prompts");

	@Test
	void creativePromptsStayCompact() throws IOException {
		assertWithin("creative.system.txt", BuildPrompt.creativeSystem(), 12_500);
		for (Scenarios.Scenario sc : Scenarios.all()) {
			assertWithin(sc.id() + ".user.txt", BuildPrompt.user(sc.context(), sc.prompt(), 1024), 1_400);
		}
	}

	@Test
	void survivalPromptsStayCompact() throws IOException {
		Scenarios.Scenario sc = Scenarios.cliffTower();
		Terrain t = sc.terrain();
		SurvivalSite site = SurvivalSite.capture(10,
				p -> t.solid(p.x(), p.y(), p.z()) || t.waterCell(p.x(), p.y(), p.z()), List.of("minecraft:torch"));
		BuildContext ctx = sc.context().withSurvivalSite(Map.of("minecraft:cobblestone", 128,
				"minecraft:oak_planks", 64, "minecraft:oak_log", 16, "minecraft:torch", 8), site);
		assertWithin("survival.system.txt", BuildPrompt.system(ctx), 3_600);
		assertWithin("survival.user.txt", BuildPrompt.user(ctx, "small watchtower", 1024), 1_400);
	}

	private static void assertWithin(String name, String prompt, int budget) throws IOException {
		Files.createDirectories(OUT);
		Files.writeString(OUT.resolve(name), prompt);
		assertTrue(prompt.length() <= budget, name + " is " + prompt.length() + " characters, over its budget of " + budget);
	}
}
