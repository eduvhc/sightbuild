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

	public void appendPrompt(StringBuilder text) {
		text.append("\nEXACT SURVIVAL PLACEMENT SPACE (relative to anchor; x,z=-")
				.append(radius).append("..").append(radius).append(", y=-").append(radius)
				.append("..").append(radius * 2).append("):\n")
				.append("Each row lists inclusive occupied/unavailable Y ranges for consecutive X columns at that Z. ")
				.append("Only unlisted cells INSIDE these bounds are air and available for new blocks. ")
				.append("Never place a block in an occupied range, even if it is terrain or vegetation. ")
				.append("Use existing solid ground as support and as a floor wherever suitable.\n");
		for (int z = -radius; z <= radius; z++) {
			text.append("z=").append(z).append(": ");
			List<String> columns = new ArrayList<>();
			for (int start = -radius; start <= radius;) {
				long mask = blocked[start + radius][z + radius];
				int end = start;
				while (end < radius && blocked[end + 1 + radius][z + radius] == mask) end++;
				if (mask != 0) columns.add("x=" + range(start, end) + " y=" + ranges(mask));
				start = end + 1;
			}
			text.append(columns.isEmpty() ? "all air" : String.join("; ", columns)).append('\n');
		}
		if (lights.isEmpty()) {
			text.append("AVAILABLE LIGHTING ITEMS: none. Omit all new lighting; keep daylight openings ")
					.append("where appropriate and state that lighting must be added later.\n");
		} else {
			text.append("AVAILABLE LIGHTING ITEMS (counts are in inventory below): ")
					.append(String.join(", ", lights)).append(". Use only these if lighting is needed.\n");
		}
	}

	private String ranges(long mask) {
		List<String> values = new ArrayList<>();
		for (int y = -radius; y <= radius * 2; y++) {
			if ((mask & (1L << (y + radius))) == 0) continue;
			int start = y;
			while (y < radius * 2 && (mask & (1L << (y + 1 + radius))) != 0) y++;
			values.add(range(start, y));
		}
		return String.join(",", values);
	}

	private static String range(int start, int end) {
		return start == end ? Integer.toString(start) : start + ".." + end;
	}
}
