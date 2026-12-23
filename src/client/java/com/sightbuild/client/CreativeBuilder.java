package com.sightbuild.client;

import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Builds the whole blueprint at once in Creative: on the integrated server directly, or with /setblock on a server. */
final class CreativeBuilder {
	private CreativeBuilder() {}

	static void build(FabricClientCommandSource source, ActiveBlueprint bp) {
		Minecraft client = source.getClient();
		IntegratedServer server = client.getSingleplayerServer();
		List<Map.Entry<BlockPos, BlockState>> order = order(bp);
		if (server == null) {
			int sent = 0;
			for (Map.Entry<BlockPos, BlockState> cell : order) {
				if (!needed(source.getLevel(), cell)) continue;
				BlockPos pos = cell.getKey();
				source.getPlayer().connection.sendCommand("setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ()
						+ " " + BlockStateParser.serialize(cell.getValue()));
				sent++;
			}
			Chat.info(source, "Sent " + sent + " /setblock commands for \"" + bp.name + "\" (requires OP on multiplayer).");
			return;
		}
		WeakReference<ClientLevel> origin = new WeakReference<>(client.level);
		var dimension = source.getLevel().dimension();
		server.execute(() -> {
			ServerLevel level = server.getLevel(dimension);
			if (level == null) return;
			int placed = 0, cleared = 0;
			for (Map.Entry<BlockPos, BlockState> cell : order) {
				if (!needed(level, cell)) continue;
				level.setBlock(cell.getKey(), cell.getValue(), Block.UPDATE_ALL);
				if (cell.getValue().isAir()) cleared++;
				else placed++;
			}
			String report = "Instantly built " + placed + " blocks" + (cleared > 0 ? " and cleared " + cleared : "")
					+ " for \"" + bp.name + "\"!";
			client.execute(() -> {
				if (client.player != null && client.level != null && client.level == origin.get()) Chat.info(source, report);
			});
		});
	}

	/** whether a cell still differs from the plan and may change: protected blocks stay, and blocks can be built into fluid. */
	private static boolean needed(BlockGetter level, Map.Entry<BlockPos, BlockState> cell) {
		BlockState actual = level.getBlockState(cell.getKey());
		if (ActiveBlueprint.exact(actual, cell.getValue())) return false;
		return !actual.getFluidState().isEmpty() || !ActiveBlueprint.protectedBlock(level, cell.getKey(), actual);
	}

	/** digs first, top down so sand and gravel do not fall into the work, then builds bottom up so every block has its support. */
	static List<Map.Entry<BlockPos, BlockState>> order(ActiveBlueprint bp) {
		List<Map.Entry<BlockPos, BlockState>> order = new ArrayList<>(bp.blocks.entrySet());
		order.sort(Comparator.<Map.Entry<BlockPos, BlockState>, Boolean>comparing(e -> !e.getValue().isAir())
				.thenComparingInt(e -> e.getValue().isAir() ? -e.getKey().getY() : e.getKey().getY()));
		return order;
	}
}
