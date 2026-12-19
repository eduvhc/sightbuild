package com.sightbuild.core;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Recomputed for the current player view before each placement. */
public record PlacementPriority(boolean crosshair, double alignment, double distanceSquared)
		implements Comparable<PlacementPriority> {

	public static PlacementPriority at(Vec3 eye, Vec3 look, BlockPos crosshairTarget, BlockPos pos) {
		Vec3 offset = Vec3.atCenterOf(pos).subtract(eye);
		double distanceSquared = offset.lengthSqr();
		double alignment = distanceSquared == 0 ? 1 : look.dot(offset) / Math.sqrt(distanceSquared);
		return new PlacementPriority(pos.equals(crosshairTarget), alignment, distanceSquared);
	}

	@Override
	public int compareTo(PlacementPriority other) {
		int direct = Boolean.compare(other.crosshair, crosshair);
		if (direct != 0) return direct;
		int facing = Double.compare(other.alignment, alignment);
		if (facing != 0) return facing;
		return Double.compare(distanceSquared, other.distanceSquared);
	}
}
