package com.sightbuild.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Block specs as plans write them: a state such as {@code oak_stairs[facing=east]}, with or without its
 * namespace, or a {@code mix(id:weight,...)} that textures a surface by picking one entry per cell.
 */
public final class BlockSpec {
	/** a mix entry with an optional trailing weight, e.g. "minecraft:stone_bricks[foo=bar]:5". */
	private static final Pattern WEIGHTED = Pattern.compile("^(.*?):(\\d{1,4})$");

	private BlockSpec() {}

	static String withNamespace(String state) {
		int bracket = state.indexOf('[');
		String id = bracket >= 0 ? state.substring(0, bracket) : state;
		return id.contains(":") ? state : "minecraft:" + state;
	}

	/** one weighted mix entry. */
	record MixEntry(String state, int weight) {}

	static boolean isMix(String spec) {
		if (spec == null) return false;
		String t = spec.trim();
		return t.regionMatches(true, 0, "mix(", 0, 4) && t.endsWith(")");
	}

	/** parses mix(a:5,b:3,c) into entries; malformed or zero-weight entries are skipped, never thrown. */
	static List<MixEntry> parseMix(String spec) {
		List<MixEntry> out = new ArrayList<>();
		if (!isMix(spec)) return out;
		String body = spec.trim();
		body = body.substring(4, body.length() - 1);
		for (String part : splitTopLevel(body)) {
			String p = part.trim();
			if (p.isEmpty()) continue;
			int weight = 1;
			Matcher m = WEIGHTED.matcher(p);
			if (m.matches()) {
				p = m.group(1).trim();
				weight = Integer.parseInt(m.group(2));
			}
			if (p.isEmpty() || weight <= 0 || isMix(p)) continue;
			out.add(new MixEntry(p, weight));
		}
		return out;
	}

	/** splits on commas that are not inside [...] block-state brackets. */
	private static List<String> splitTopLevel(String body) {
		List<String> parts = new ArrayList<>();
		int depth = 0, start = 0;
		for (int i = 0; i < body.length(); i++) {
			char c = body.charAt(i);
			if (c == '[') depth++;
			else if (c == ']') depth = Math.max(0, depth - 1);
			else if (c == ',' && depth == 0) {
				parts.add(body.substring(start, i));
				start = i + 1;
			}
		}
		parts.add(body.substring(start));
		return parts;
	}

	static String formatMix(List<MixEntry> entries) {
		StringBuilder sb = new StringBuilder("mix(");
		for (int i = 0; i < entries.size(); i++) {
			if (i > 0) sb.append(',');
			sb.append(entries.get(i).state()).append(':').append(entries.get(i).weight());
		}
		return sb.append(')').toString();
	}

	/** applies a per-id transform to a plain state or to every entry of a mix, keeping the weights. */
	static String mapIds(String spec, UnaryOperator<String> fn) {
		if (spec == null) return null;
		if (!isMix(spec)) return fn.apply(spec);
		List<MixEntry> out = new ArrayList<>();
		for (MixEntry e : parseMix(spec)) out.add(new MixEntry(fn.apply(e.state()), e.weight()));
		return out.isEmpty() ? null : formatMix(out);
	}

	/**
	 * the concrete state for one cell: plain specs pass through, mix specs pick an entry by a deterministic
	 * hash of (x, y, z) so the same plan always compiles to the same blocks.
	 */
	static String pick(String spec, int x, int y, int z) {
		if (!isMix(spec)) return spec;
		List<MixEntry> entries = parseMix(spec);
		if (entries.isEmpty()) return null;
		int total = 0;
		for (MixEntry e : entries) total += e.weight();
		long h = x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L;
		h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
		h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
		h ^= h >>> 31;
		int roll = (int) Math.floorMod(h, (long) total);
		for (MixEntry e : entries) {
			roll -= e.weight();
			if (roll < 0) return e.state();
		}
		return entries.get(entries.size() - 1).state();
	}

	/** merges block-state properties into a state, overriding existing keys: withProps("a[x=1]", "x=2,y=3") -> "a[x=2,y=3]". */
	static String withProps(String state, String props) {
		int bracket = state.indexOf('[');
		String id = bracket >= 0 ? state.substring(0, bracket) : state;
		Map<String, String> merged = new LinkedHashMap<>();
		if (bracket >= 0) {
			String inner = state.substring(bracket + 1).replace("]", "");
			for (String kv : inner.split(",")) {
				String[] parts = kv.split("=", 2);
				if (parts.length == 2 && !parts[0].isBlank()) merged.put(parts[0].trim(), parts[1].trim());
			}
		}
		for (String kv : props.split(",")) {
			String[] parts = kv.split("=", 2);
			if (parts.length == 2 && !parts[0].isBlank()) merged.put(parts[0].trim(), parts[1].trim());
		}
		if (merged.isEmpty()) return id;
		StringBuilder sb = new StringBuilder(id).append('[');
		int i = 0;
		for (Map.Entry<String, String> e : merged.entrySet()) {
			if (i++ > 0) sb.append(',');
			sb.append(e.getKey()).append('=').append(e.getValue());
		}
		return sb.append(']').toString();
	}

	public static String baseBlockId(String stateStr) {
		int bracket = stateStr.indexOf('[');
		String id = bracket >= 0 ? stateStr.substring(0, bracket) : stateStr;
		id = id.trim();
		return id.contains(":") ? id : "minecraft:" + id;
	}

	static String slabFor(String state) {
		return baseBlockId(state).replace("_stairs", "_slab");
	}

	/** full block matching a stair material, e.g. spruce_stairs -> spruce_planks, stone_brick_stairs -> stone_bricks. */
	static String defaultGableBlock(String stairBaseId) {
		String id = stairBaseId.endsWith("_stairs") ? stairBaseId.substring(0, stairBaseId.length() - "_stairs".length()) : stairBaseId;
		String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
		String[] woods = {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak", "bamboo", "crimson", "warped"};
		for (String w : woods) {
			if (name.equals(w)) return "minecraft:" + w + "_planks";
		}
		if (name.endsWith("brick") || name.endsWith("tile")) return "minecraft:" + name + "s";
		return "minecraft:" + name;
	}
}
