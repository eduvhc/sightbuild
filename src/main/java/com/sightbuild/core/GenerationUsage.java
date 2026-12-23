package com.sightbuild.core;

import com.google.gson.JsonObject;
import java.util.Locale;

/** Token usage reported by the provider for one completed blueprint request. */
public record GenerationUsage(String model, long inputTokens, long outputTokens) {
	public String describe() {
		return String.format(Locale.ROOT, "%,d tokens (%,d in / %,d out)",
				inputTokens + outputTokens, inputTokens, outputTokens);
	}

	/** what two requests used together, such as a plan and its revision, under the later one's model; either may be null. */
	public static GenerationUsage sum(GenerationUsage first, GenerationUsage last) {
		if (first == null) return last;
		if (last == null) return first;
		return new GenerationUsage(last.model(), first.inputTokens() + last.inputTokens(), first.outputTokens() + last.outputTokens());
	}

	static long count(JsonObject usage, String key) {
		var value = usage.get(key);
		return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
				? Math.max(0, value.getAsLong()) : 0;
	}
}
