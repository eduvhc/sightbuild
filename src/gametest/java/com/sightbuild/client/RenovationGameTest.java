package com.sightbuild.client;

import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.BuildPrompt;
import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Renovates a prepared site end to end: survival on a real dedicated server, mining with the player's own tools
 * through the network, then creative on an integrated server. Plans are written here, so no model is called.
 */
@SuppressWarnings("UnstableApiUsage")
public final class RenovationGameTest implements FabricClientGameTest {
	/** the anchor's height: the site's grass top is one below it. */
	private static final int ANCHOR_Y = 201;

	@Override
	public void runTest(ClientGameTestContext context) {
		survivalOnADedicatedServer(context);
		creativeOnAnIntegratedServer(context);
	}

	private static void survivalOnADedicatedServer(ClientGameTestContext context) {
		try (var server = context.worldBuilder().createServer(); var connection = server.connect()) {
			connection.waitForChunksRender();
			BlockPos anchor = prepareSite(server, connection);
			server.runCommand("gamemode survival @a");
			server.runCommand("setblock " + at(anchor, 2, 3, 0) + " cobblestone");
			server.runCommand("setblock " + at(anchor, -2, 0, 0) + " oak_planks");
			server.runCommand("setblock " + at(anchor, 0, 0, 2) + " chest");
			server.runCommand("give @a stone_bricks 2");
			server.runCommand("give @a dirt 8");
			connection.waitForClientboundPackets();
			context.waitFor(client -> client.level.getBlockState(anchor.offset(0, 0, 2)).is(Blocks.CHEST), 100);

			String plan = """
					{"name":"Renovation Test","ops":[
					["set","air",2,3,0],
					["set","stone_bricks",-2,0,0],
					["ground","dirt",1,-2,2,-1,0],
					["ground","dirt",-2,1,-1,2,-2],
					["set","air",0,0,2]]}""";
			String withoutTool = load(context, plan, true);
			expect(withoutTool != null && withoutTool.contains("No tool"), "cobblestone needs a pickaxe, got: " + withoutTool);

			server.runCommand("give @a wooden_pickaxe 1");
			connection.waitForClientboundPackets();
			context.waitFor(client -> client.player.getInventory().contains(new net.minecraft.world.item.ItemStack(
					net.minecraft.world.item.Items.WOODEN_PICKAXE)), 100);
			String problem = load(context, plan, true);
			expect(problem == null, "the plan loads once a pickaxe is carried, got: " + problem);
			int kept = context.computeOnClient(client -> SightbuildClient.getActiveBlueprint().kept);
			expect(kept == 1, "the chest is kept, kept=" + kept);

			context.runOnClient(client -> client.player.connection.sendCommand("sightbuild build"));
			context.waitFor(client -> SightbuildClient.isBuilding(), 40);
			try {
				int ticks = context.waitFor(client -> !SightbuildClient.isBuilding(), 2400);
				System.out.println("Survival renovation finished in " + ticks + " ticks");
			} finally {
				System.out.println("Unfinished cells: " + context.computeOnClient(client -> unfinished(client, anchor)));
				context.takeScreenshot("sightbuild-survival-renovation-end");
			}
			connection.waitForServerboundPackets();

			assertBlock(server, anchor, 2, 3, 0, Blocks.AIR, "the roof block is mined");
			assertBlock(server, anchor, -2, 0, 0, Blocks.STONE_BRICKS, "the planks are replaced");
			for (int x = 1; x <= 2; x++) for (int z = -2; z <= -1; z++) assertBlock(server, anchor, x, 0, z, Blocks.DIRT, "the yard is raised");
			for (int x = -2; x <= -1; x++) for (int z = 1; z <= 2; z++) assertBlock(server, anchor, x, -1, z, Blocks.AIR, "the bed is dug");
			assertBlock(server, anchor, 0, 0, 2, Blocks.CHEST, "the chest stays");
			assertClientComplete(context, connection);
			context.takeScreenshot("sightbuild-survival-renovation");
		}
	}

	private static void creativeOnAnIntegratedServer(ClientGameTestContext context) {
		try (var world = context.worldBuilder().adjustSettings(settings ->
				settings.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE)).create()) {
			TestServerConnection connection = world.getConnection();
			connection.waitForChunksRender();
			TestServerContext server = world.getServer();
			BlockPos anchor = prepareSite(server, connection);
			server.runCommand("fill " + at(anchor, 1, 0, -1) + " " + at(anchor, 3, 2, 1) + " cobblestone hollow");
			server.runCommand("fill " + at(anchor, 1, 3, -1) + " " + at(anchor, 3, 3, 1) + " cobblestone");
			server.runCommand("setblock " + at(anchor, 0, 0, 2) + " chest");
			connection.waitForClientboundPackets();
			context.waitFor(client -> client.level.getBlockState(anchor.offset(2, 3, 0)).is(Blocks.COBBLESTONE), 100);

			BuildContext scanned = context.computeOnClient(client -> scan(client, false));
			expect("cobblestone".equals(scanned.existing().get(new BuildPlan.RelPos(1, 0, -1))), "EXISTING lists the hut wall");
			expect(!scanned.existing().containsKey(new BuildPlan.RelPos(0, -1, 0)), "EXISTING leaves the grass out");
			expect(!scanned.existing().containsKey(new BuildPlan.RelPos(0, -3, 0)), "EXISTING leaves buried stone out");
			expect(scanned.surfaceOffsetAt(2, 0) == -1, "GROUND is the grass under the hut, got " + scanned.surfaceOffsetAt(2, 0));
			String prompt = BuildPrompt.user(scanned, "improve my hut", 1024);
			expect(prompt.contains("y=3 cobblestone z=-1..1 x=1..3"), "the prompt shows the flat roof:\n" + prompt);
			System.out.println("Creative scan prompt:\n" + prompt);

			String problem = load(context, """
					{"name":"Hut Upgrade","ops":[
					["box","air",1,3,-1,3,3,1],
					["gable_roof","spruce_stairs",0,-2,4,2,3,"x"],
					["set","stone_bricks",1,0,-1],
					["ground","dirt",-4,-4,-3,-3,1,{"top":"grass_block"}],
					["set","air",0,0,2]]}""", false);
			expect(problem == null, "the creative plan loads, got: " + problem);
			context.runOnClient(client -> client.player.connection.sendCommand("sightbuild build"));
			server.waitFor(s -> s.overworld().getBlockState(anchor.offset(1, 0, -1)).is(Blocks.STONE_BRICKS), 200);

			assertBlock(server, anchor, 2, 3, 0, Blocks.AIR, "the flat roof's middle is cleared");
			assertBlock(server, anchor, 1, 0, -1, Blocks.STONE_BRICKS, "the wall block is replaced");
			assertBlock(server, anchor, -4, 1, -4, Blocks.GRASS_BLOCK, "the mound is topped with grass");
			assertBlock(server, anchor, -4, 0, -4, Blocks.DIRT, "the mound is filled with dirt");
			assertBlock(server, anchor, 0, 0, 2, Blocks.CHEST, "the chest stays");
			String roof = server.computeOnServer(s -> BuiltInRegistries.BLOCK.getKey(
					s.overworld().getBlockState(anchor.offset(2, 3, -2)).getBlock()).getPath());
			expect(roof.equals("spruce_stairs"), "the gable roof stands where the flat roof was, found " + roof);
			assertClientComplete(context, connection);
			context.takeScreenshot("sightbuild-creative-renovation");
		}
	}

	/** the client's own progress, which the HUD shows, agrees once its world has caught up with the server. */
	private static void assertClientComplete(ClientGameTestContext context, TestServerConnection connection) {
		connection.waitForClientboundPackets();
		context.waitTicks(5);
		var progress = context.computeOnClient(client -> SightbuildClient.getActiveBlueprint().computeProgress(client.level));
		expect(progress.remaining() == 0, "the HUD still counts " + progress.remaining() + " of " + progress.total() + " cells");
	}

	/** every blueprint cell not yet as planned, relative to the anchor, with what stands there now. */
	private static String unfinished(Minecraft client, BlockPos anchor) {
		ActiveBlueprint bp = SightbuildClient.getActiveBlueprint();
		if (bp == null) return "no blueprint";
		StringBuilder out = new StringBuilder();
		bp.blocks.forEach((pos, expected) -> {
			var actual = client.level.getBlockState(pos);
			if (ActiveBlueprint.done(actual, expected)) return;
			out.append("\n  (").append(pos.getX() - anchor.getX()).append(',').append(pos.getY() - anchor.getY()).append(',')
					.append(pos.getZ() - anchor.getZ()).append(") want ").append(expected).append(" have ").append(actual)
					.append(" reach=").append(client.player.isWithinBlockInteractionRange(pos, 0));
		});
		return out.isEmpty() ? "none" : out.toString();
	}

	/** a flat grass site 21 by 21 high above the terrain, with the player standing on its centre looking down. */
	private static BlockPos prepareSite(TestServerContext server, TestServerConnection connection) {
		BlockPos feet = server.computeOnServer(s -> connection.getServerPlayer().blockPosition());
		BlockPos anchor = new BlockPos(feet.getX(), ANCHOR_Y, feet.getZ());
		server.runCommand("difficulty peaceful");
		server.runCommand("time set noon");
		server.runCommand("fill " + at(anchor, -10, -5, -10) + " " + at(anchor, 10, -3, 10) + " stone");
		server.runCommand("fill " + at(anchor, -10, -2, -10) + " " + at(anchor, 10, -2, 10) + " dirt");
		server.runCommand("fill " + at(anchor, -10, -1, -10) + " " + at(anchor, 10, -1, 10) + " grass_block");
		server.runCommand("fill " + at(anchor, -10, 0, -10) + " " + at(anchor, 10, 15, 10) + " air");
		server.runCommand("tp @a " + (anchor.getX() + 0.5) + " " + anchor.getY() + " " + (anchor.getZ() + 0.5) + " 0 90");
		connection.waitForClientboundPackets();
		return anchor;
	}

	/** scans the site as /sightbuild does before asking a model. */
	private static BuildContext scan(Minecraft client, boolean survival) {
		SightbuildConfig settings = new SightbuildConfig();
		BuildContext captured = ContextScanner.capture(client, settings.scanRadius, false).join();
		BuildContext scanned = ContextScanner.withExisting(client, captured, settings.buildRadius());
		return survival ? ContextScanner.withSurvivalSite(client, scanned, settings.buildRadius()) : scanned;
	}

	/** loads a plan as the active blueprint, as a model's answer would be, and returns the game's objection if any. */
	private static String load(ClientGameTestContext context, String json, boolean survival) {
		return context.computeOnClient(client -> {
			BuildContext ctx = scan(client, survival);
			BlockPos anchor = new BlockPos(ctx.anchorX(), ctx.anchorY(), ctx.anchorZ());
			expect(anchor.getY() == ANCHOR_Y, "the player aims at the site's centre, anchor " + anchor);
			var source = (FabricClientCommandSource) client.getConnection().getSuggestionsProvider();
			return SightbuildClient.applyPlan(source, ctx, BuildPlan.fromJson(json), "test", null, new SightbuildConfig());
		});
	}

	private static void assertBlock(TestServerContext server, BlockPos anchor, int x, int y, int z, Block expected, String what) {
		String found = server.computeOnServer(s -> BuiltInRegistries.BLOCK.getKey(
				s.overworld().getBlockState(anchor.offset(x, y, z)).getBlock()).toString());
		expect(found.equals(BuiltInRegistries.BLOCK.getKey(expected).toString()),
				what + ": expected " + expected + " at (" + x + "," + y + "," + z + "), found " + found);
	}

	private static String at(BlockPos anchor, int x, int y, int z) {
		return (anchor.getX() + x) + " " + (anchor.getY() + y) + " " + (anchor.getZ() + z);
	}

	private static void expect(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
