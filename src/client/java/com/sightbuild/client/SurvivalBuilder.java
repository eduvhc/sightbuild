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
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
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

/**
 * Builds nearby blueprint cells with regular survival interaction packets: mines the cells the plan empties or
 * replaces, top down and with the player's best tool, then places blocks from the inventory.
 */
final class SurvivalBuilder {
	/** {@link #tool} result when the block drops nothing without a tool the player lacks. */
	private static final int NO_TOOL = -2;
	/** ticks one block may take to mine before the builder gives up on it, 30 seconds. */
	private static final int DIG_TIMEOUT = 600;

	private ActiveBlueprint blueprint;
	private ClientLevel level;
	private BlockPos pending;
	private int pendingSequence;
	private int acknowledgementTicks;
	private int cooldown;
	private boolean waitingForReach;
	private BlockPos focus;
	private BlockPos digging;
	private int digTicks;

	private record Candidate(BlockPos pos, BlockState state, PlacementPriority priority) {}
	/** one cell still to do; {@code dig} when what stands there must be mined first. */
	private record Work(BlockPos pos, BlockState expected, boolean dig) {}
	private record Validation(String error, boolean remaining) {}

	boolean active() { return blueprint != null; }
	boolean digging() { return digging != null; }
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
		return inspect(client, plan, work -> {}).error();
	}

	/** whether the block in a cell must be mined first: anything in a cell to empty, or a solid block where another goes. */
	static boolean needsDig(BlockState actual, BlockState expected) {
		if (actual.isAir() || !actual.getFluidState().isEmpty()) return false;
		return expected.isAir() || (!ActiveBlueprint.exact(actual, expected) && !actual.canBeReplaced());
	}

	private static Validation inspect(Minecraft client, ActiveBlueprint plan, Consumer<Work> onRemaining) {
		Map<String, Integer> materials = new LinkedHashMap<>();
		Map<Block, Boolean> harvestable = new java.util.HashMap<>();
		Inventory inventory = client.player.getInventory();
		int remaining = 0;
		for (var entry : plan.blocks.entrySet()) {
			var pos = entry.getKey();
			if (!client.level.isInWorldBounds(pos) || !client.level.hasChunkAt(pos)
					|| !client.level.getWorldBorder().isWithinBounds(pos)) {
				return new Validation("Part of the build is outside the loaded build area.", false);
			}
			BlockState expected = entry.getValue();
			BlockState actual = client.level.getBlockState(pos);
			if (ActiveBlueprint.exact(actual, expected)) continue;
			boolean dig = needsDig(actual, expected);
			if (dig) {
				String name = actual.getBlock().getName().getString();
				if (ActiveBlueprint.protectedBlock(client.level, pos, actual)) {
					return new Validation("Auto-build will not remove the " + name + " at " + pos.toShortString() + ".", false);
				}
				if (!harvestable.computeIfAbsent(actual.getBlock(), block -> tool(inventory, actual) != NO_TOOL)) {
					return new Validation("No tool in your inventory can harvest " + name + " at " + pos.toShortString()
							+ ". Bring one, or ask for a design that keeps it.", false);
				}
			}
			if (!expected.isAir()) {
				if (!SurvivalMaterials.supported(expected)) {
					return new Validation("Auto-build cannot place " + expected.getBlock().getName().getString() + ".", false);
				}
				materials.merge(BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString(), 1, Integer::sum);
			}
			remaining++;
			onRemaining.accept(new Work(pos, expected, dig));
		}
		var missing = SurvivalMaterials.missing(materials, SurvivalMaterials.inventory(inventory));
		return new Validation(missing.isEmpty() ? null : "Not enough inventory blocks: " + missing, remaining > 0);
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
				|| !client.player.containerMenu.getCarried().isEmpty() || client.player.isUsingItem()) {
			stopDigging(client);
			return;
		}
		if (digging != null) {
			continueDigging(client);
			return;
		}
		if (cooldown-- > 0) return;
		LocalPlayer player = client.player;
		Vec3 eye = player.getEyePosition();
		Vec3 look = player.getLookAngle();
		BlockHitResult aimedHit = client.hitResult instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK
				&& look.dot(hit.getLocation().subtract(eye).normalize()) > 0.95 ? hit : null;
		BlockPos aimed = aimedHit == null ? null : aimedHit.getBlockPos().relative(aimedHit.getDirection());
		List<Candidate> reachable = new ArrayList<>();
		List<Candidate> diggable = new ArrayList<>();
		Validation validation = inspect(client, blueprint, work -> {
			BlockPos pos = work.pos();
			if (!player.isWithinBlockInteractionRange(pos, 0)) return;
			if (work.dig()) {
				diggable.add(new Candidate(pos, work.expected(), PlacementPriority.at(eye, look,
						aimedHit == null ? null : aimedHit.getBlockPos(), pos)));
			} else if (!work.expected().isAir() && !player.getBoundingBox().intersects(new AABB(pos))) {
				reachable.add(new Candidate(pos, work.expected(), PlacementPriority.at(eye, look, aimed, pos)));
			}
		});
		if (validation.error() != null) {
			pause(client, validation.error());
			return;
		}
		// top down, so nothing falls into a dug cell, then by where the player looks
		diggable.sort(java.util.Comparator.comparingInt((Candidate c) -> -c.pos().getY()).thenComparing(Candidate::priority));
		for (Candidate candidate : diggable) {
			if (visibleFace(player, candidate.pos()) == null) continue;
			focus = candidate.pos();
			waitingForReach = false;
			digging = candidate.pos();
			digTicks = 0;
			continueDigging(client);
			return;
		}
		// the crosshair's block first, then the lowest layer, farthest first, so a placed block never hides the
		// support face of one still to place behind it
		reachable.sort(java.util.Comparator.comparing((Candidate c) -> !c.priority().crosshair())
				.thenComparingInt(c -> c.pos().getY())
				.thenComparing(c -> -c.priority().distanceSquared()));
		for (Candidate candidate : reachable) {
			BlockPos pos = candidate.pos();
			BlockState expected = candidate.state();
			int slot = findSlot(player.getInventory(), expected.getBlock());
			if (slot == -1) continue;
			BlockHitResult hit = visiblePlacement(player, pos, expected, player.getInventory().getItem(slot), aimedHit);
			if (hit == null) continue;
			focus = pos;
			waitingForReach = false;
			if (!select(client, slot) || !SurvivalMaterials.matches(player.getInventory().getSelectedItem(), expected.getBlock())) {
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
		if (!ActiveBlueprint.exact(world.getBlockState(pos), blueprint.blocks.get(pos))) {
			pause(client, "Server declined the placement at " + pos.toShortString() + ".");
			return;
		}
		cooldown = 5;
	}

	/** mines {@link #digging} one more tick with the best tool, and lets go once the cell no longer needs it. */
	private void continueDigging(Minecraft client) {
		LocalPlayer player = client.player;
		BlockPos pos = digging;
		BlockState expected = blueprint.blocks.get(pos);
		BlockState actual = level.getBlockState(pos);
		if (expected == null || !needsDig(actual, expected)) {
			digging = null;
			cooldown = 2;
			return;
		}
		Direction face = player.isWithinBlockInteractionRange(pos, 0) ? visibleFace(player, pos) : null;
		if (face == null) {
			stopDigging(client);
			return;
		}
		if (++digTicks > DIG_TIMEOUT) {
			pause(client, "Mining " + actual.getBlock().getName().getString() + " at " + pos.toShortString() + " took too long.");
			return;
		}
		Inventory inventory = player.getInventory();
		int slot = tool(inventory, actual);
		if (slot == NO_TOOL) {
			pause(client, "No tool in your inventory can harvest " + actual.getBlock().getName().getString() + ".");
			return;
		}
		if (slot == -1) slot = handSlot(inventory);
		if (slot != inventory.getSelectedSlot()) {
			client.gameMode.stopDestroyBlock();
			if (!select(client, slot)) cooldown = 5;
			return;
		}
		if (client.gameMode.continueDestroyBlock(pos, face)) {
			player.swing(InteractionHand.MAIN_HAND, inventory.getSelectedItem().getAttackAnimation(), false);
			player.connection.send(ServerboundPunchPacket.INSTANCE);
		}
	}

	private void stopDigging(Minecraft client) {
		if (digging == null) return;
		digging = null;
		if (client.gameMode != null) client.gameMode.stopDestroyBlock();
	}

	/** a face of the block the player can see from where they stand, within reach. */
	private Direction visibleFace(LocalPlayer player, BlockPos pos) {
		Vec3 eye = player.getEyePosition();
		double reach = player.blockInteractionRange();
		for (Direction face : Direction.values()) {
			Vec3 point = Vec3.atCenterOf(pos).relative(face, 0.49);
			if (eye.distanceToSqr(point) > reach * reach) continue;
			var hit = level.clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
			if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(pos)) return hit.getDirection();
		}
		return null;
	}

	/**
	 * the slot to mine a block with: the fastest item that still harvests it, -1 when the bare hand does as well,
	 * or {@link #NO_TOOL} when the block needs a tool the player lacks. tools one use from breaking are left alone.
	 */
	static int tool(Inventory inventory, BlockState state) {
		int best = -1;
		float bestSpeed = 1;
		for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.isEmpty() || (stack.isDamageableItem() && stack.getMaxDamage() - stack.getDamageValue() <= 1)) continue;
			if (state.requiresCorrectToolForDrops() && !stack.isCorrectToolForDrops(state)) continue;
			float speed = stack.getDestroySpeed(state);
			if (speed > bestSpeed || (speed == bestSpeed && best != -1 && slot == inventory.getSelectedSlot())) {
				best = slot;
				bestSpeed = speed;
			}
		}
		return best == -1 && state.requiresCorrectToolForDrops() ? NO_TOOL : best;
	}

	/** a hotbar slot whose item takes no wear from mining by hand, so no tool is spent where it does not help. */
	private static int handSlot(Inventory inventory) {
		if (!inventory.getSelectedItem().isDamageableItem()) return inventory.getSelectedSlot();
		for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
			if (!inventory.getItem(slot).isDamageableItem()) return slot;
		}
		return inventory.getSelectedSlot();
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
			BlockState actual = level.getBlockState(pos);
			if (ActiveBlueprint.exact(actual, expected)) continue;
			PlacementPriority priority = PlacementPriority.at(eye, look, null, pos);
			if (priority.distanceSquared() < nearestDistance) {
				nearest = pos;
				nearestDistance = priority.distanceSquared();
			}
			// Only check support when this candidate could improve the guidance.
			double score = Math.sqrt(priority.distanceSquared()) + (1 - priority.alignment()) * 1.5;
			if (score >= bestScore) continue;
			if (needsDig(actual, expected)) {
				best = pos;
				bestScore = score;
				continue;
			}
			if (expected.isAir()) continue;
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

	/** selects a slot; one outside the hotbar is swapped in first, and the caller retries once it has synchronized. */
	private static boolean select(Minecraft client, int slot) {
		var player = client.player;
		Inventory inventory = player.getInventory();
		if (Inventory.isHotbarSlot(slot)) {
			inventory.setSelectedSlot(slot);
			return true;
		}
		int hotbar = inventory.getSelectedSlot();
		int menuSlot = player.inventoryMenu.findSlot(inventory, slot).orElse(-1);
		if (menuSlot == -1) return false;
		client.gameMode.handleContainerInput(player.inventoryMenu.containerId, menuSlot, hotbar, ContainerInput.SWAP, player);
		return false; // Give the ordinary inventory swap time to synchronize before using the item.
	}

	void stop() {
		if (digging != null) {
			Minecraft client = Minecraft.getInstance();
			if (client.gameMode != null) client.gameMode.stopDestroyBlock();
		}
		digging = null;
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
