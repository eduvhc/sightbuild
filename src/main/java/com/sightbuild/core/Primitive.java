package com.sightbuild.core;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Every build operation a model may write, in one place.
 *
 * <p>The parser, the compiler and the prompt all read this list, so a new primitive is one constant here plus
 * one case in {@link BuildPlan#compile}; the compiler's exhaustive switch points at the missing case.
 *
 * <p>An op is written as a compact JSON array, {@code [type, block, args..., {options}]}: {@link #args} names the
 * {@link BuildPlan.BuildOp} field each positional value fills, trailing args may be omitted, and the optional
 * last object sets any field by name. The older object form ({@code {"type":"box","block":...}}) still parses.
 */
public enum Primitive {
	BOX("box", "x1 y1 z1 x2 y2 z2", "", true, true, "solid cuboid"),
	WALLS("walls", "x1 y1 z1 x2 y2 z2", "", true, true, "4 perimeter walls only, open floor and ceiling"),
	PILLARS("pillars", "x1 y1 z1 x2 y2 z2", "", true, true, "4 corner columns of that box"),
	LINE("line", "x1 y1 z1 x2 y2 z2", "", true, true, "straight line"),
	SET("set", "x y z", "", true, true, "one block"),
	CYLINDER("cylinder", "x y z radius height hollow", "", true, false,
			"vertical cylinder, center x,z, bottom y; hollow is true|false"),
	GABLE_ROOF("gable_roof", "x1 z1 x2 z2 y axis", "trim ridge gable eaveTrim", true, false,
			"pitched stair roof with ridge and closed gable ends; block is the stairs; axis \"x\"|\"z\" is the ridge direction"),
	LEAN_TO_ROOF("lean_to_roof", "x1 z1 x2 z2 y facing", "trim gable eaveTrim", true, false,
			"single-slope stair roof; facing north|south|east|west is the LOW edge, rising 1 per row away from it"),
	GROUND("ground", "x1 z1 x2 z2 y", "top blend", true, true,
			"terraform: each column's ground top becomes y, filled with BLOCK or dug down; top is the surface block; blend N slopes N columns around it back to the existing ground"),
	HOLLOW_BOX("hollow_box", "x1 y1 z1 x2 y2 z2", "", false, false, "closed shell");

	public final String id;
	/** BuildOp field names filled, in order, by the array values after the block. */
	public final List<String> args;
	/** named options a trailing object may set, as shown to the model. */
	public final List<String> options;
	/** listed in the creative prompt; hidden ones still parse so old plans keep working. */
	public final boolean advertised;
	/** places only plain full blocks, so survival plans may use it. */
	public final boolean survival;
	public final String description;

	Primitive(String id, String args, String options, boolean advertised, boolean survival, String description) {
		this.id = id;
		this.args = words(args);
		this.options = words(options);
		this.advertised = advertised;
		this.survival = survival;
		this.description = description;
	}

	/** the primitive written as {@code name} by a model, or null when it is not one. */
	public static Primitive named(String name) {
		if (name == null) return null;
		String wanted = name.trim().toLowerCase(Locale.ROOT);
		for (Primitive p : values()) {
			if (p.id.equals(wanted)) return p;
		}
		return null;
	}

	/** the array shape shown to the model, e.g. {@code ["box",BLOCK,x1,y1,z1,x2,y2,z2]}. */
	public String signature() {
		StringBuilder sb = new StringBuilder("[\"").append(id).append("\",BLOCK");
		for (String arg : args) sb.append(',').append(arg);
		if (!options.isEmpty()) sb.append(",{").append(String.join(",", options)).append('}');
		return sb.append(']').toString();
	}

	/** one line per primitive for the prompt's op table. */
	public static String table(boolean survivalOnly) {
		return Arrays.stream(values())
				.filter(p -> p.advertised && (!survivalOnly || p.survival))
				.map(p -> p.signature() + " " + p.description)
				.collect(Collectors.joining("\n"));
	}

	/** finds op type names in partial model output, in either the array or the object form, for live progress. */
	static final Pattern IN_STREAM = Pattern.compile(
			"(?:\\[\\s*|\"(?:type|op)\"\\s*:\\s*)\"(?:" + Arrays.stream(values()).map(p -> p.id).collect(Collectors.joining("|")) + ")\"");

	private static List<String> words(String s) {
		return s.isBlank() ? List.of() : List.of(s.trim().split("\\s+"));
	}
}
