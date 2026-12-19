package com.sightbuild.client;

import com.sightbuild.core.PlacementPriority;
import com.sightbuild.client.mixin.ClientLevelAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Places nearby blueprint blocks using regular survival inventory and interaction packets. */
final class SurvivalBuilder {
	private ActiveBlueprint blueprint;
	private ClientLevel level;
	private BlockPos pending;
	private int pendingSequence;
	private int acknowledgementTicks;
	private int cooldown;
	private boolean waitingForReach;
	private BlockPos focus;

	private record Candidate(BlockPos pos, BlockState state, PlacementPriority priority) {}
	private record Validation(String error, boolean remaining) {}

	boolean active() { return blueprint != null; }
	BlockPos focus() { return focus; }
	boolean waitingForReach() { return waitingForReach; }

	String start(Minecraft client, ActiveBlueprint plan) {
		if (active()) return "Already building. Use /sightbuild stop to pause.";
		if (!isSurvival(client)) return "Auto-build requires Survival mode.";
		if (plan == null) return "Generate a blueprint first.";
		String error = validate(client, plan);
		if (error != null) return error;
		blueprint = plan;
		level = client.level;
		focus = null;
		cooldown = 0;
		waitingForReach = false;
		return "Survival building started. Look at a section to prioritize it. Follow the green target. Use /sightbuild stop to pause.";
	}

	private static boolean isSurvival(Minecraft client) {
		return client.player != null && client.level != null && client.gameMode != null
				&& client.gameMode.getPlayerMode() == GameType.SURVIVAL && client.player.mayBuild();
	}

	static String validate(Minecraft client, ActiveBlueprint plan) {
		return inspect(client, plan, entry -> {}).error();
	}

	private static Validation inspect(Minecraft client, ActiveBlueprint plan,
			Consumer<Map.Entry<BlockPos, BlockState>> onRemaining) {
		Map<String, Integer> remaining = new LinkedHashMap<>();
		for (var entry : plan.blocks.entrySet()) {
			var pos = entry.getKey();
			if (!client.level.isInWorldBounds(pos) || !client.level.hasChunkAt(pos)
					|| !client.level.getWorldBorder().isWithinBounds(pos)) {
				return new Validation("Part of the build is outside the loaded build area.", false);
			}
			BlockState expected = entry.getValue();
			BlockState actual = client.level.getBlockState(pos);
			if (actual.equals(expected)) continue;
			if (!actual.isAir()) return new Validation("Build site obstructed at " + pos.toShortString() + ". Clear it manually.", false);
			if (!SurvivalMaterials.supported(expected)) {
				return new Validation("Auto-build cannot place " + expected.getBlock().getName().getString() + ".", false);
			}
			String id = BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString();
			remaining.merge(id, 1, Integer::sum);
			onRemaining.accept(entry);
		}
		var missing = SurvivalMaterials.missing(remaining, SurvivalMaterials.inventory(client.player.getInventory()));
		return new Validation(missing.isEmpty() ? null : "Not enough inventory blocks: " + missing, !remaining.isEmpty());
	}

	void tick(Minecraft client) {
		if (!active()) return;
		if (client.level != level || !isSurvival(client) || !client.player.isAlive()) {
			stop();
			return;
		}
		if (pending != null) {
			if (++acknowledgementTicks > 100) pause(client, "Server did not confirm the placement.");
			return;
		}
		if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu
				|| !client.player.containerMenu.getCarried().isEmpty() || client.player.isUsingItem()) return;
		if (cooldown-- > 0) return;
		LocalPlayer player = client.player;
		Vec3 eye = player.getEyePosition();
		Vec3 look = player.getLookAngle();
		BlockHitResult aimedHit = client.hitResult instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK
				&& look.dot(hit.getLocation().subtract(eye).normalize()) > 0.95 ? hit : null;
		BlockPos aimed = aimedHit == null ? null : aimedHit.getBlockPos().relative(aimedHit.getDirection());
		List<Candidate> reachable = new ArrayList<>();
		Validation validation = inspect(client, blueprint, entry -> {
			BlockPos pos = entry.getKey();
			BlockState expected = entry.getValue();
			if (!player.isWithinBlockInteractionRange(pos, 0) || player.getBoundingBox().intersects(new AABB(pos))) return;
			reachable.add(new Candidate(pos, expected, PlacementPriority.at(eye, look, aimed, pos)));
		});
		if (validation.error() != null) {
			pause(client, validation.error());
			return;
		}
		reachable.sort((first, second) -> first.priority().compareTo(second.priority()));
		for (Candidate candidate : reachable) {
			BlockPos pos = candidate.pos();
			BlockState expected = candidate.state();
			int slot = findSlot(player.getInventory(), expected.getBlock());
			if (slot == -1) continue;
			BlockHitResult hit = visiblePlacement(player, pos, expected, player.getInventory().getItem(slot), aimedHit);
			if (hit == null) continue;
			focus = pos;
			waitingForReach = false;
			if (!select(client, slot, expected.getBlock())) {
				cooldown = 5;
				return;
			}
			var result = client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
			if (!result.consumesAction()) {
				pause(client, "Block placement was refused.");
				return;
			}
			pending = pos;
			pendingSequence = ((ClientLevelAccessor) level).sightbuild$getPredictionHandler().currentSequence();
			acknowledgementTicks = 0;
			return;
		}
		if (!validation.remaining()) {
			stop();
			message(client, "Survival build complete.");
		} else {
			focus = nextSupportedTarget(eye, look);
			if (!waitingForReach) message(client, "Follow the green target and HUD direction to the next buildable block.");
			waitingForReach = true;
			cooldown = 10;
		}
	}

	void acknowledged(Minecraft client, ClientLevel world, int sequence) {
		if (!active() || level != world || pending == null || sequence < pendingSequence) return;
		BlockPos pos = pending;
		pending = null;
		if (!world.getBlockState(pos).equals(blueprint.blocks.get(pos))) {
			pause(client, "Server declined the placement at " + pos.toShortString() + ".");
			return;
		}
		cooldown = 5;
	}

	private BlockHitResult visiblePlacement(LocalPlayer player, BlockPos pos, BlockState expected,
			ItemStack stack, BlockHitResult aimedHit) {
		Vec3 eye = player.getEyePosition();
		double reach = player.blockInteractionRange();
		if (!level.getEntities((Entity) null, new AABB(pos), entity -> entity.isAlive() && !entity.isSpectator()).isEmpty()) return null;
		if (aimedHit != null && aimedHit.getBlockPos().relative(aimedHit.getDirection()).equals(pos)
				&& eye.distanceToSqr(aimedHit.getLocation()) <= reach * reach
				&& usableSupport(pos, expected, aimedHit.getDirection())) {
			Vec3 point = aimedHit.getLocation().relative(aimedHit.getDirection().getOpposite(), 0.001);
			var fresh = level.clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
			if (fresh.getType() == HitResult.Type.BLOCK && fresh.getBlockPos().equals(aimedHit.getBlockPos())
					&& fresh.getDirection() == aimedHit.getDirection()
					&& matchesPlacement(player, pos, expected, stack, fresh)) return fresh;
		}
		for (Direction face : Direction.values()) {
			if (!usableSupport(pos, expected, face)) continue;
			BlockPos support = pos.relative(face.getOpposite());
			Vec3 point = Vec3.atCenterOf(support).relative(face, 0.499);
			if (eye.distanceToSqr(point) > reach * reach) continue;
			var hit = level.clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
			if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(support) || hit.getDirection() != face) continue;
			if (matchesPlacement(player, pos, expected, stack, hit)) return hit;
		}
		return null;
	}

	private boolean usableSupport(BlockPos pos, BlockState expected, Direction face) {
		if (SurvivalMaterials.requiresFloor(expected.getBlock()) && face != Direction.UP) return false;
		BlockPos support = pos.relative(face.getOpposite());
		if (!level.hasChunkAt(support)) return false;
		BlockState state = level.getBlockState(support);
		return SurvivalMaterials.safeSupport(state) && state.isFaceSturdy(level, support, face);
	}

	private static boolean matchesPlacement(LocalPlayer player, BlockPos pos, BlockState expected,
			ItemStack stack, BlockHitResult hit) {
		var placementContext = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
		return placementContext.getClickedPos().equals(pos)
				&& expected.equals(expected.getBlock().getStateForPlacement(placementContext));
	}

	private BlockPos nextSupportedTarget(Vec3 eye, Vec3 look) {
		BlockPos best = null;
		double bestScore = Double.POSITIVE_INFINITY;
		BlockPos nearest = null;
		double nearestDistance = Double.POSITIVE_INFINITY;
		for (var entry : blueprint.blocks.entrySet()) {
			BlockPos pos = entry.getKey();
			BlockState expected = entry.getValue();
			if (level.getBlockState(pos).equals(expected)) continue;
			PlacementPriority priority = PlacementPriority.at(eye, look, null, pos);
			if (priority.distanceSquared() < nearestDistance) {
				nearest = pos;
				nearestDistance = priority.distanceSquared();
			}
			// Only check support when this candidate could improve the guidance.
			double score = Math.sqrt(priority.distanceSquared()) + (1 - priority.alignment()) * 1.5;
			if (score >= bestScore) continue;
			for (Direction face : Direction.values()) {
				if (usableSupport(pos, expected, face)) {
					best = pos;
					bestScore = score;
					break;
				}
			}
		}
		return best == null ? nearest : best;
	}

	private static int findSlot(Inventory inventory, Block block) {
		int selected = inventory.getSelectedSlot();
		if (SurvivalMaterials.matches(inventory.getItem(selected), block)) return selected;
		for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
			if (SurvivalMaterials.matches(inventory.getItem(slot), block)) return slot;
		}
		return -1;
	}

	private static boolean select(Minecraft client, int slot, Block block) {
		var player = client.player;
		Inventory inventory = player.getInventory();
		if (Inventory.isHotbarSlot(slot)) {
			inventory.setSelectedSlot(slot);
			return SurvivalMaterials.matches(inventory.getSelectedItem(), block);
		}
		int hotbar = inventory.getSelectedSlot();
		int menuSlot = player.inventoryMenu.findSlot(inventory, slot).orElse(-1);
		if (menuSlot == -1) return false;
		client.gameMode.handleContainerInput(player.inventoryMenu.containerId, menuSlot, hotbar, ContainerInput.SWAP, player);
		return false; // Give the ordinary inventory swap time to synchronize before placing.
	}

	void stop() {
		blueprint = null;
		level = null;
		pending = null;
		focus = null;
		waitingForReach = false;
	}

	private void pause(Minecraft client, String reason) {
		stop();
		message(client, "Survival build paused. " + reason + " Use /sightbuild build to retry.");
	}

	private static void message(Minecraft client, String text) {
		if (client.player != null) client.player.sendSystemMessage(Component.literal("[Sightbuild] " + text));
	}
}
