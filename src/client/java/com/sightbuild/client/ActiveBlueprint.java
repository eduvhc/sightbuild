package com.sightbuild.client;

import com.sightbuild.core.BlockSpec;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.GenerationUsage;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.Map;

public class ActiveBlueprint {
	public final String name;
	public final String summary;
	/** the model that designed this plan, blank for the offline demo. */
	public final String designedBy;
	public final GenerationUsage usage;
	public final String usageText;
	public final BlockPos anchor;
	/** every cell the plan changes: a block to place, or air for a cell to empty. */
	public final Map<BlockPos, BlockState> blocks;
	public final Map<String, Integer> requiredBaseBlocks;
	/** planned changes left out because they would destroy a container, bedrock or a fluid. */
	public final int kept;
	/** planned block ids the game does not know. */
	public final int invalid;

	private ActiveBlueprint(
			String name,
			String summary,
			String designedBy,
			GenerationUsage usage,
			BlockPos anchor,
			Map<BlockPos, BlockState> blocks,
			Map<String, Integer> requiredBaseBlocks,
			int kept,
			int invalid
	) {
		this.name = name;
		this.summary = summary;
		this.designedBy = designedBy;
		this.usage = usage;
		this.usageText = usage == null ? "" : usage.describe();
		this.anchor = anchor;
		this.blocks = blocks;
		this.requiredBaseBlocks = requiredBaseBlocks;
		this.kept = kept;
		this.invalid = invalid;
	}

	public static ActiveBlueprint fromCompiled(BuildPlan.CompiledPlan compiled, BlockPos anchor, ClientLevel level,
			String designedBy, GenerationUsage usage) {
		Map<BlockPos, BlockState> resolved = new LinkedHashMap<>();
		Map<String, Integer> required = new LinkedHashMap<>();
		var blockLookup = level.holderLookup(Registries.BLOCK);
		int kept = 0, invalid = 0;

		for (BuildPlan.RelPos rel : compiled.removals()) {
			BlockPos worldPos = anchor.offset(rel.x(), rel.y(), rel.z());
			BlockState actual = level.getBlockState(worldPos);
			if (actual.isAir()) continue;
			if (protectedBlock(level, worldPos, actual)) {
				kept++;
				continue;
			}
			resolved.put(worldPos, Blocks.AIR.defaultBlockState());
		}
		for (Map.Entry<BuildPlan.RelPos, String> entry : compiled.blocks().entrySet()) {
			BuildPlan.RelPos rel = entry.getKey();
			BlockState state = parseBlockState(entry.getValue(), blockLookup);
			if (state == null) invalid++;
			if (state == null || state.isAir()) continue;
			BlockPos worldPos = anchor.offset(rel.x(), rel.y(), rel.z());
			BlockState actual = level.getBlockState(worldPos);
			if (!actual.equals(state) && actual.getFluidState().isEmpty() && protectedBlock(level, worldPos, actual)) {
				kept++;
				continue;
			}
			resolved.put(worldPos, state);
			String baseId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
			required.merge(baseId, 1, Integer::sum);
		}
		return new ActiveBlueprint(compiled.name(), compiled.summary(), designedBy, usage, anchor, resolved, required, kept, invalid);
	}

	/**
	 * blocks a plan never removes or replaces: anything holding a block entity (chests, furnaces, beds, signs,
	 * spawners), blocks that cannot be broken, and fluids, which flow back into any dug cell.
	 */
	static boolean protectedBlock(net.minecraft.world.level.BlockGetter level, BlockPos pos, BlockState state) {
		return state.hasBlockEntity() || state.getDestroySpeed(level, pos) < 0 || !state.getFluidState().isEmpty();
	}

	/** whether a cell holds the planned block, in any state; a cell to empty counts once only air or fluid is left. */
	static boolean done(BlockState actual, BlockState expected) {
		return expected.isAir() ? actual.isAir() || !actual.getFluidState().isEmpty()
				: actual.getBlock() == expected.getBlock() || grown(actual, expected);
	}

	/** whether a cell holds exactly the planned state, as the survival builder needs before it moves on. */
	static boolean exact(BlockState actual, BlockState expected) {
		return expected.isAir() ? actual.isAir() || !actual.getFluidState().isEmpty()
				: actual.equals(expected) || grown(actual, expected);
	}

	/** grass spreads onto placed dirt on its own, so planned dirt that greened over is finished, not wrong. */
	private static boolean grown(BlockState actual, BlockState expected) {
		return expected.is(Blocks.DIRT) && actual.is(Blocks.GRASS_BLOCK);
	}

	/** cells this blueprint empties. */
	public int removals() {
		return (int) blocks.values().stream().filter(BlockState::isAir).count();
	}

	/** Existing matching blocks need no inventory item and no placement action. */
	ActiveBlueprint newPlacements(ClientLevel level) {
		Map<BlockPos, BlockState> remaining = new LinkedHashMap<>();
		Map<String, Integer> required = new LinkedHashMap<>();
		for (var entry : blocks.entrySet()) {
			BlockState expected = entry.getValue();
			if (level.hasChunkAt(entry.getKey())) {
				BlockState actual = level.getBlockState(entry.getKey());
				if (exact(actual, expected)) continue;
			}
			remaining.put(entry.getKey(), expected);
			if (!expected.isAir()) required.merge(BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString(), 1, Integer::sum);
		}
		return new ActiveBlueprint(name, summary, designedBy, usage, anchor, remaining, required, kept, invalid);
	}

	private static BlockState parseBlockState(
			String raw,
			net.minecraft.core.HolderLookup<Block> blockLookup
	) {
		try {
			return BlockStateParser.parseForBlock(blockLookup, raw, false).blockState();
		} catch (Exception ignored) {
			String baseId = BlockSpec.baseBlockId(raw);
			Identifier id = Identifier.tryParse(baseId);
			if (id == null) return null;
			Block block = BuiltInRegistries.BLOCK.getValue(id);
			if (block == Blocks.AIR && !baseId.equals("minecraft:air")) {
				return null;
			}
			return block.defaultBlockState();
		}
	}

	public record Progress(
			int placed,
			int wrong,
			int remaining,
			int total,
			Map<String, Integer> remainingByBlock
	) {}

	public Progress computeProgress(ClientLevel level) {
		return computeProgress(level, true);
	}

	public Progress computeSummary(ClientLevel level) {
		return computeProgress(level, false);
	}

	private Progress computeProgress(ClientLevel level, boolean includeRemainingByBlock) {
		int placed = 0;
		int wrong = 0;
		int remaining = 0;
		Map<String, Integer> remainingByBlock = includeRemainingByBlock ? new LinkedHashMap<>() : Map.of();

		for (Map.Entry<BlockPos, BlockState> entry : blocks.entrySet()) {
			BlockState actual = level.getBlockState(entry.getKey());
			BlockState expected = entry.getValue();
			if (done(actual, expected)) {
				placed++;
			} else {
				remaining++;
				if (!actual.isAir() && !actual.canBeReplaced()) {
					wrong++;
				}
				if (includeRemainingByBlock && !expected.isAir()) {
					String baseId = BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString();
					remainingByBlock.merge(baseId, 1, Integer::sum);
				}
			}
		}
		return new Progress(placed, wrong, remaining, blocks.size(), remainingByBlock);
	}
}
