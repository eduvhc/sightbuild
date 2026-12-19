package com.sightbuild.core;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacementPriorityTest {
	private static final Vec3 EYE = new Vec3(0.5, 1.5, 0.5);
	private static final BlockPos EAST = new BlockPos(3, 1, 0);
	private static final BlockPos WEST = new BlockPos(-2, 1, 0);

	@Test
	void gazeOverridesWorldCoordinatesAndDistance() {
		Vec3 east = new Vec3(1, 0, 0);
		Vec3 west = new Vec3(-1, 0, 0);
		assertTrue(PlacementPriority.at(EYE, east, null, EAST)
				.compareTo(PlacementPriority.at(EYE, east, null, WEST)) < 0);
		assertTrue(PlacementPriority.at(EYE, west, null, WEST)
				.compareTo(PlacementPriority.at(EYE, west, null, EAST)) < 0);
	}

	@Test
	void exactCrosshairAndNearbyCollinearTargetsTakePriority() {
		Vec3 east = new Vec3(1, 0, 0);
		BlockPos near = new BlockPos(1, 1, 0);
		assertTrue(PlacementPriority.at(EYE, east, EAST, EAST)
				.compareTo(PlacementPriority.at(EYE, east, EAST, near)) < 0);
		assertTrue(PlacementPriority.at(EYE, east, null, near)
				.compareTo(PlacementPriority.at(EYE, east, null, EAST)) < 0);
	}
}
