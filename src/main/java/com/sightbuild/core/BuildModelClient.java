package com.sightbuild.core;

import java.util.concurrent.CompletableFuture;

/**
 * A model provider that turns a captured build context into a build plan.
 *
 * <p>The returned future completes with the plan, or fails with a message that is safe to show in chat.
 */
public interface BuildModelClient {
	/** long enough for a high-effort plan, short enough that a dead stream gives up. */
	int REQUEST_TIMEOUT_SECONDS = 900;

	final class UnusablePlanException extends IllegalStateException {
		private final GenerationUsage usage;

		UnusablePlanException(String label, GenerationUsage usage) {
			super(label + " did not return a usable blueprint.");
			this.usage = usage;
		}

		public GenerationUsage usage() {
			return usage;
		}
	}

	/** live progress for the hud while a plan streams in. */
	interface ProgressListener {
		void onProgress(String stage, String detail, int charsReceived, int opsDetected, String detectedName);
	}

	CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context, String userPrompt, ProgressListener listener);
}
