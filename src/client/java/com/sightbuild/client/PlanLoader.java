package com.sightbuild.client;

import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.GenerationUsage;
import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Turns a model's plan into the active blueprint, or into the reason the game cannot use it. */
final class PlanLoader {
	private PlanLoader() {}

	/**
	 * compiles the plan at the scanned site, checks it in Survival, makes it the active hologram and reports it.
	 *
	 * @param designedBy the model's display name, shown in chat and the hud so recordings label themselves; blank for the demo
	 * @return null once loaded, or why the plan cannot be built, phrased for the model to fix
	 */
	static String load(FabricClientCommandSource source, BuildContext ctx, BuildPlan plan, String designedBy,
			GenerationUsage usage, SightbuildConfig settings) {
		boolean survival = ctx.survivalSite() != null;
		BuildPlan.CompiledPlan compiled = plan.compile(settings.maxBlocks + (survival ? 1 : 0), settings.buildRadius(), ctx::groundAt);
		BlockPos anchor = new BlockPos(ctx.anchorX(), ctx.anchorY(), ctx.anchorZ());
		ActiveBlueprint bp = ActiveBlueprint.fromCompiled(compiled, anchor, source.getLevel(), designedBy, usage);
		if (survival) {
			if (bp.invalid > 0) return "One or more block IDs were invalid.";
			bp = bp.newPlacements(source.getLevel());
			String problem = survivalProblem(source, ctx, bp, settings.maxBlocks);
			if (problem != null) return problem;
		}
		SightbuildClient.activate(source.getLevel(), bp);
		report(source, bp, survival ? SurvivalMaterials.missing(bp.requiredBaseBlocks, ctx.inventoryBlocks())
				: compiled.audit(ctx.inventoryBlocks()).missing(), survival);
		return null;
	}

	private static String survivalProblem(FabricClientCommandSource source, BuildContext ctx, ActiveBlueprint bp, int maxBlocks) {
		if (bp.blocks.isEmpty()) return "The plan changes nothing that is not already there.";
		List<String> problems = new ArrayList<>();
		if (bp.blocks.size() - bp.removals() > maxBlocks) problems.add("Too many blocks for the configured limit.");
		Map<String, Integer> planned = bp.requiredBaseBlocks;
		Map<String, Integer> owned = ctx.inventoryBlocks();
		var missing = SurvivalMaterials.missing(planned, owned);
		if (!missing.isEmpty()) problems.add("More blocks than the inventory holds: " + missing.keySet().stream()
				.map(id -> id.replace("minecraft:", "") + " planned " + planned.get(id) + ", owned " + owned.getOrDefault(id, 0))
				.collect(Collectors.joining("; ")));
		var unsupported = bp.blocks.values().stream().filter(state -> !state.isAir() && !SurvivalMaterials.supported(state))
				.map(state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()).distinct().toList();
		if (!unsupported.isEmpty()) problems.add("Unsupported placement states: " + unsupported);
		if (!problems.isEmpty()) return String.join("; ", problems);
		return SurvivalBuilder.validate(source.getClient(), bp);
	}

	private static void report(FabricClientCommandSource source, ActiveBlueprint bp, Map<String, Integer> unavailable, boolean survival) {
		String byline = bp.designedBy.isBlank() ? "Loaded blueprint: " : bp.designedBy + " designed: ";
		int removals = bp.removals();
		Chat.info(source, byline + bp.name + " (" + (bp.blocks.size() - removals) + " blocks"
				+ (removals > 0 ? ", " + removals + " to dig out" : "") + ")");
		if (bp.kept > 0) {
			Chat.info(source, "Kept " + bp.kept + " container, fluid or unbreakable block" + (bp.kept == 1 ? "" : "s")
					+ " the design would have removed.");
		}
		if (!bp.usageText.isBlank()) Chat.info(source, bp.usageText);
		if (!bp.summary.isBlank()) Chat.detail(source, "  " + bp.summary, ChatFormatting.GRAY);
		if (unavailable.isEmpty()) {
			Chat.detail(source, "  All materials are already in your inventory!", ChatFormatting.GREEN);
		} else {
			Chat.detail(source, "  Missing / to craft:", ChatFormatting.GOLD);
			unavailable.entrySet().stream().limit(8)
					.forEach(e -> Chat.detail(source, "   - " + e.getKey() + " x" + e.getValue(), ChatFormatting.YELLOW));
		}
		Chat.detail(source, "  Cyan = in inventory | Amber = need to gather/craft | Red = dig out first", ChatFormatting.DARK_AQUA);
		if (source.getPlayer().isCreative()) {
			Chat.detail(source, "  Creative mode: run /sightbuild build to place it instantly.", ChatFormatting.LIGHT_PURPLE);
		} else if (survival) {
			Chat.info(source, "Survival: use /sightbuild build to place blocks from your inventory.");
		}
	}
}
