package com.sightbuild.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Sends a text-only blueprint request through the player's own Claude Code installation. */
final class ClaudeCodeBuildClient implements BuildModelClient {
	private static final List<String> CREDENTIAL_ENV = List.of(
			"ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "CLAUDE_CODE_OAUTH_TOKEN",
			"ANTHROPIC_BASE_URL", "ANTHROPIC_CUSTOM_HEADERS", "CLAUDE_CODE_USE_BEDROCK",
			"CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY", "CLAUDECODE");

	@Override
	public CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context,
			String userPrompt, ProgressListener listener) {
		ProgressListener progress = ProviderSupport.orSilent(listener);
		String effort = config.effortLevel();
		String model = config.selectedModel();
		String configuredExecutable = config.claudeExecutable;
		String prompt = BuildPrompt.user(context, userPrompt, config.maxBlocks);
		int radius = config.buildRadius();
		int blockLimit = config.maxBlocks;
		return CompletableFuture.supplyAsync(() -> {
			Path directory = null;
			try {
				directory = LocalCli.createDirectory("sightbuild-claude-");
				Path input = directory.resolve("request.txt");
				Path output = directory.resolve("response.json");
				Path system = directory.resolve("instructions.txt");
				LocalCli.Invocation executable = signedIn(configuredExecutable, directory, output, progress);
				Files.writeString(system, BuildPrompt.system(context));
				Files.writeString(input, prompt);
				var arguments = new ArrayList<>(List.of("--print", "--safe-mode", "--strict-mcp-config",
						"--tools", "", "--disallowedTools", "*", "--disable-slash-commands",
						"--no-session-persistence", "--model", model, "--max-turns", "1",
						"--output-format", "stream-json", "--verbose", "--include-partial-messages",
						"--system-prompt-file", system.toString()));
				if (!effort.isBlank()) arguments.addAll(List.of("--effort", effort));
				progress.onProgress("Waiting for Claude Code", model, 0, 0, "");
				ClaudeBuildClient.Events events = new ClaudeBuildClient.Events("Claude Code", progress);
				if (LocalModelProcess.run(executable, arguments, directory, input, output, CREDENTIAL_ENV, false,
						REQUEST_TIMEOUT_SECONDS, line -> streamEvent(line, events)) != 0) {
					if (Files.isRegularFile(output)) {
						JsonObject failure = readOptionalResult(output);
						if (failure != null && isUsageLimit(failure)) {
							throw new IllegalStateException("Claude Code subscription usage limit reached. Try later or switch provider.");
						}
					}
					LocalCli.forget(LocalCli.Tool.CLAUDE);
					throw new IllegalStateException("Claude Code could not complete the request. Check your sign-in and usage in Claude Code.");
				}
				JsonObject response = readResult(output);
				if (!"success".equals(ProviderSupport.str(response, "subtype"))
						|| "true".equals(ProviderSupport.str(response, "is_error"))) {
					LocalCli.forget(LocalCli.Tool.CLAUDE);
					throw new IllegalStateException("Claude Code returned an unsuccessful response.");
				}
				String text = ProviderSupport.str(response, "result");
				BuildPlan plan = BuildPlan.fromProviderResponse(text, blockLimit, radius, "Claude Code",
						readUsage(response, model));
				progress.onProgress("Blueprint received", "", text.length(), plan.ops.size(), plan.name);
				return plan;
			} catch (IOException ex) {
				LocalCli.forget(LocalCli.Tool.CLAUDE);
				throw new IllegalStateException("Could not run Claude Code. Check that the local CLI is installed.");
			} finally {
				LocalModelProcess.cleanUp(directory, "request.txt", "instructions.txt", "response.json");
			}
		});
	}

	/** the Claude Code to run, checked for a Claude subscription sign-in once per session. */
	private static LocalCli.Invocation signedIn(String configured, Path directory, Path output,
			ProgressListener progress) throws IOException {
		LocalCli.Invocation known = LocalCli.verified(LocalCli.Tool.CLAUDE, configured);
		if (known != null) return known;
		LocalCli.Invocation executable = LocalCli.resolve(LocalCli.Tool.CLAUDE, configured, directory, output, CREDENTIAL_ENV);
		progress.onProgress("Checking Claude Code sign-in", "", 0, 0, "");
		if (LocalModelProcess.run(executable, List.of("auth", "status"), directory, null, output,
				CREDENTIAL_ENV, false, 15) != 0) {
			throw new IllegalStateException("Sign in to Claude Code with your Claude account, then retry.");
		}
		JsonObject account = readResponse(output);
		if (!"true".equals(ProviderSupport.str(account, "loggedIn"))
				|| !"claude.ai".equals(ProviderSupport.str(account, "authMethod"))
				|| !"firstParty".equals(ProviderSupport.str(account, "apiProvider"))) {
			throw new IllegalStateException("Claude Code needs a Claude subscription sign-in for this mode.");
		}
		LocalCli.remember(LocalCli.Tool.CLAUDE, configured, executable);
		return executable;
	}

	static boolean isUsageLimit(JsonObject response) {
		return "429".equals(ProviderSupport.str(response, "api_error_status"))
				|| "rate_limit_error".equals(ProviderSupport.str(response, "api_error_type"))
				|| "usage_limit_reached".equals(ProviderSupport.str(response, "api_error"));
	}

	/** hands one stream-json line to the hud when it wraps a Messages API event. */
	static void streamEvent(String line, ClaudeBuildClient.Events events) {
		JsonObject message = JsonParser.parseString(line).getAsJsonObject();
		JsonObject event = ProviderSupport.obj(message, "event");
		if ("stream_event".equals(ProviderSupport.str(message, "type")) && event != null) events.accept(event);
	}

	/** stream-json writes a line per token, thinking included, so a full run is far larger than its reply. */
	private static final long STREAM_LIMIT_BYTES = 64L * 1024 * 1024;

	/** the last {@code result} message of a stream-json run, which carries the reply, status and usage. */
	static JsonObject readResult(Path path) throws IOException {
		List<String> lines = LocalModelProcess.readText(path, STREAM_LIMIT_BYTES).lines().toList();
		for (String line : lines.reversed()) {
			try {
				JsonObject message = JsonParser.parseString(line).getAsJsonObject();
				if ("result".equals(ProviderSupport.str(message, "type"))) return message;
			} catch (RuntimeException ignored) {
				// other lines are progress events or diagnostics
			}
		}
		throw new IllegalStateException("Could not read the response from Claude Code.");
	}

	private static JsonObject readOptionalResult(Path path) {
		try {
			return readResult(path);
		} catch (IOException | IllegalStateException ignored) {
			return null;
		}
	}

	static GenerationUsage readUsage(JsonObject response, String requested) {
		if (!response.has("usage") || !response.get("usage").isJsonObject()) return null;
		JsonObject usage = response.getAsJsonObject("usage");
		if (!usage.has("input_tokens") || !usage.has("output_tokens")) return null;
		String model = requested;
		long maxOutput = -1;
		if (response.has("modelUsage") && response.get("modelUsage").isJsonObject()) {
			for (var entry : response.getAsJsonObject("modelUsage").entrySet()) {
				if (!entry.getValue().isJsonObject()) continue;
				JsonObject details = entry.getValue().getAsJsonObject();
				long output = GenerationUsage.count(details, "outputTokens");
				if (output > maxOutput) {
					String canonical = ProviderSupport.str(details, "canonicalModel");
					model = SightbuildConfig.isModelId(canonical) ? canonical : entry.getKey();
					maxOutput = output;
				}
			}
		}
		long input = GenerationUsage.count(usage, "input_tokens")
				+ GenerationUsage.count(usage, "cache_read_input_tokens")
				+ GenerationUsage.count(usage, "cache_creation_input_tokens");
		return new GenerationUsage(model, input, GenerationUsage.count(usage, "output_tokens"));
	}

	private static JsonObject readResponse(Path path) throws IOException {
		String text = LocalModelProcess.readText(path);
		try {
			return JsonParser.parseString(text).getAsJsonObject();
		} catch (RuntimeException ex) {
			throw new IllegalStateException("Could not read the response from Claude Code.");
		}
	}
}
