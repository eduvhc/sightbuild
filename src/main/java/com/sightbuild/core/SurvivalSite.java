package com.sightbuild.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Snapshot of every occupied or unavailable cell inside the compiler's survival placement bounds. */
public final class SurvivalSite {
	private final int radius;
	private final long[][] blocked;
	private final List<String> lights;

	private SurvivalSite(int radius, long[][] blocked, List<String> lights) {
		this.radius = radius;
		this.blocked = blocked;
		this.lights = List.copyOf(lights);
	}

	public static SurvivalSite capture(int radius, Predicate<BuildPlan.RelPos> unavailable, List<String> lights) {
		if (radius < 1 || radius > 20) throw new IllegalArgumentException("Invalid build radius");
		int size = radius * 2 + 1;
		long[][] blocked = new long[size][size];
		for (int x = -radius; x <= radius; x++) {
			for (int z = -radius; z <= radius; z++) {
				long mask = 0;
				for (int y = -radius; y <= radius * 2; y++) {
					if (unavailable.test(new BuildPlan.RelPos(x, y, z))) mask |= 1L << (y + radius);
				}
				blocked[x + radius][z + radius] = mask;
			}
		}
		return new SurvivalSite(radius, blocked, lights);
	}

	public boolean unavailable(BuildPlan.RelPos pos) {
		if (pos.x() < -radius || pos.x() > radius || pos.z() < -radius || pos.z() > radius
				|| pos.y() < -radius || pos.y() > radius * 2) return true;
		return (blocked[pos.x() + radius][pos.z() + radius] & (1L << (pos.y() + radius))) != 0;
	}

	public int radius() {
		return radius;
	}

	public int minY() {
		return -radius;
	}

	public int maxY() {
		return radius * 2;
	}

	public List<String> lights() {
		return lights;
	}

	/**
	 * the highest y of the occupied run that starts at {@link #minY()}, i.e. the ground the column stands on,
	 * or {@code minY() - 1} when the bottom cell is air.
	 */
	public int groundY(int x, int z) {
		return minY() - 1 + Long.numberOfTrailingZeros(~column(x, z));
	}

	/** occupied cells above {@link #groundY}, as inclusive y ranges such as {@code "5..9"} or {@code "12"}. */
	public List<String> occupiedAboveGround(int x, int z) {
		long mask = column(x, z);
		int ground = groundY(x, z);
		List<String> values = new ArrayList<>();
		for (int y = ground + 1; y <= maxY(); y++) {
			if ((mask & bit(y)) == 0) continue;
			int start = y;
			while (y < maxY() && (mask & bit(y + 1)) != 0) y++;
			values.add(start == y ? Integer.toString(start) : start + ".." + y);
		}
		return values;
	}

	private long column(int x, int z) {
		return blocked[x + radius][z + radius];
	}

	private long bit(int y) {
		return 1L << (y + radius);
	}
}
