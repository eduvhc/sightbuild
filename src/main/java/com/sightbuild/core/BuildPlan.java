package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntBinaryOperator;

public class BuildPlan {
	// Usage is supplied by the provider, so blueprint JSON cannot set it.
	transient GenerationUsage usage;

	public GenerationUsage usage() {
		return usage;
	}
	private static final Gson GSON = new GsonBuilder().registerTypeAdapterFactory(new BuildOpJson()).create();

	public String name = "Generated Build";
	public String summary = "";
	public Map<String, String> palette = new LinkedHashMap<>();
	public List<BuildOp> ops = new ArrayList<>();

	public record RelPos(int x, int y, int z) {}

	/** one model-written operation; {@link Primitive} lists the types and the fields each one reads. */
	public static class BuildOp {
		@SerializedName(value = "type", alternate = {"op"})
		public String type;
		/** palette key, block id with optional [states], or mix(id:weight,...); roofs use it as their stairs. */
		public String block;
		public int x1, y1, z1;
		public int x2, y2, z2;
		public int x, y, z;
		public int radius;
		public int height;
		public boolean hollow;
		/** gable_roof: "x" runs the ridge along X, anything else along Z. */
		public String axis;
		public String stairBlock;
		@SerializedName(value = "ridgeBlock", alternate = {"ridge"})
		public String ridgeBlock;
		@SerializedName(value = "gableBlock", alternate = {"gable"})
		public String gableBlock;
		/** contrasting stairs on the two outer gable or side edges. */
		@SerializedName(value = "trimStairBlock", alternate = {"trim"})
		public String trimStairBlock;
		/** upside-down stairs under the overhanging edges; null means true. */
		public Boolean eaveTrim;
		/** lean_to_roof: the low eave side, "north"|"south"|"east"|"west". */
		public String facing;
		/** ground: the surface block of each column; null means the fill block. */
		public String top;
		/** ground: how many columns around the area slope back to the existing ground. */
		public int blend;
	}

	/** what a plan does: the blocks it places, and the cells it empties of whatever is there now. */
	public record CompiledPlan(
			String name,
			String summary,
			Map<RelPos, String> blocks,
			Set<RelPos> removals,
			Map<String, Integer> requiredBaseBlocks
	) {
		public MaterialAudit audit(Map<String, Integer> inventory) {
			Map<String, Integer> have = new LinkedHashMap<>();
			Map<String, Integer> missing = new LinkedHashMap<>();
			for (Map.Entry<String, Integer> entry : requiredBaseBlocks.entrySet()) {
				String baseId = entry.getKey();
				int needed = entry.getValue();
				int owned = inventory.getOrDefault(baseId, 0);
				have.put(baseId, Math.min(owned, needed));
				if (owned < needed) {
					missing.put(baseId, needed - owned);
				}
			}
			return new MaterialAudit(blocks.size(), have, missing);
		}
	}

	public record MaterialAudit(
			int totalBlocks,
			Map<String, Integer> have,
			Map<String, Integer> missing
	) {
		public boolean isFullyAffordable() {
			return missing.isEmpty();
		}
	}

	public static BuildPlan fromJson(String raw) {
		String cleaned = extractJsonObject(raw);
		if (cleaned == null || cleaned.isBlank()) {
			throw new IllegalArgumentException("Empty JSON build plan (raw length=" + (raw == null ? 0 : raw.length()) + ")");
		}
		try {
			BuildPlan plan = GSON.fromJson(cleaned, BuildPlan.class);
			if (plan == null) {
				String preview = raw.length() > 120 ? raw.substring(0, 120) + "..." : raw;
				throw new IllegalArgumentException("Empty JSON build plan (raw: " + preview.replace('\n', ' ') + ")");
			}
			if (plan.palette == null) plan.palette = new LinkedHashMap<>();
			if (plan.ops == null) plan.ops = new ArrayList<>();
			plan.ops.removeIf(java.util.Objects::isNull);
			if (plan.name == null || plan.name.isBlank()) plan.name = "Generated Build";
			if (plan.summary == null) plan.summary = "";
			return plan;
		} catch (JsonSyntaxException e) {
			throw new IllegalArgumentException("Invalid JSON from model: " + e.getMessage(), e);
		}
	}

	static BuildPlan fromProviderResponse(String text, int blockLimit, int radius, String label, GenerationUsage usage) {
		try {
			BuildPlan plan = fromJson(text);
			CompiledPlan compiled = plan.compile(blockLimit, radius);
			if (!compiled.blocks().isEmpty() || !compiled.removals().isEmpty()) {
				plan.usage = usage;
				return plan;
			}
		} catch (RuntimeException ignored) {
			// The provider response may contain private context; report the invalid plan without logging it.
		}
		throw new BuildModelClient.UnusablePlanException(label, usage);
	}

	static String extractJsonObject(String raw) {
		if (raw == null) return "{}";
		String trimmed = raw.trim();
		int firstBrace = trimmed.indexOf('{');
		int lastBrace = trimmed.lastIndexOf('}');
		if (firstBrace >= 0 && lastBrace > firstBrace) {
			return trimmed.substring(firstBrace, lastBrace + 1);
		}
		return trimmed;
	}
	/** compiles on flat ground one block below the anchor; see {@link #compile(int, int, IntBinaryOperator)}. */
	public CompiledPlan compile(int maxBlocks, int maxRadius) {
		return compile(maxBlocks, maxRadius, (x, z) -> -1);
	}

	/**
	 * expands the ops into the cells they set, in order, so a later op replaces an earlier one.
	 *
	 * @param ground the existing ground's top y in each column, which {@code ground} ops raise or dig down to
	 */
	public CompiledPlan compile(int maxBlocks, int maxRadius, IntBinaryOperator ground) {
		return PlanCompiler.compile(this, maxBlocks, maxRadius, ground);
	}
}
