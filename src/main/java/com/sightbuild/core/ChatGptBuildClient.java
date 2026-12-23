package com.sightbuild.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Uses the player's ChatGPT sign-in through the locally installed Codex CLI. */
final class ChatGptBuildClient implements BuildModelClient {
	private static final List<String> CREDENTIAL_ENV = List.of(
			"OPENAI_API_KEY", "CODEX_API_KEY", "OPENAI_BASE_URL");

	@Override
	public CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context,
			String userPrompt, ProgressListener listener) {
		ProgressListener progress = ProviderSupport.orSilent(listener);
		String effort = config.effortLevel();
		String configuredExecutable = config.codexExecutable;
		String model = config.selectedModel();
		int blockLimit = config.maxBlocks;
		int radius = config.buildRadius();
		String prompt = BuildPrompt.system(context)
				+ "\nReturn only the blueprint JSON. Use the context below and do not call tools.\n\n"
				+ BuildPrompt.user(context, userPrompt, blockLimit);
		return CompletableFuture.supplyAsync(() -> {
			Path directory = null;
			try {
				directory = LocalCli.createDirectory("sightbuild-chatgpt-");
				Path input = directory.resolve("request.txt");
				Path status = directory.resolve("status.txt");
				Path response = directory.resolve("blueprint.json");
				LocalCli.Invocation executable = signedIn(configuredExecutable, directory, status, progress);
				Files.writeString(input, prompt);
				var arguments = new ArrayList<>(List.of("exec", "--cd", directory.toString(),
						"--skip-git-repo-check", "--ephemeral", "--ignore-user-config", "--sandbox", "read-only",
						"--disable", "shell_tool", "--disable", "unified_exec", "--disable", "shell_snapshot",
						"--disable", "apps", "--disable", "multi_agent", "--disable", "hooks",
						"-c", "web_search=\"disabled\"", "-c", "approval_policy=\"never\"",
						"-c", "forced_login_method=\"chatgpt\"", "--color", "never",
						"--model", model, "--json", "--output-last-message", response.toString()));
				if (!effort.isBlank()) {
					String reasoning = "max".equals(effort) ? "xhigh" : effort;
					arguments.addAll(List.of("-c", "model_reasoning_effort=\"" + reasoning + "\""));
				}
				arguments.add("-");
				progress.onProgress("Waiting for ChatGPT", model, 0, 0, "");
				Events events = new Events(progress);
				if (LocalModelProcess.run(executable, arguments, directory, input, status, CREDENTIAL_ENV, false,
						REQUEST_TIMEOUT_SECONDS, events::accept) != 0 || !Files.isRegularFile(response)) {
					LocalCli.forget(LocalCli.Tool.CODEX);
					throw new IllegalStateException("Codex could not complete the request. Check your ChatGPT sign-in and usage in Codex.");
				}
				String text = LocalModelProcess.readText(response);
				GenerationUsage usage = readUsage(LocalModelProcess.readText(status), model);
				BuildPlan plan = BuildPlan.fromProviderResponse(text, blockLimit, radius, "ChatGPT", usage);
				progress.onProgress("Blueprint received", "", text.length(), plan.ops.size(), plan.name);
				return plan;
			} catch (IOException ex) {
				LocalCli.forget(LocalCli.Tool.CODEX);
				throw new IllegalStateException("Could not run Codex. Check the local CLI installation and retry.");
			} finally {
				LocalModelProcess.cleanUp(directory, "request.txt", "status.txt", "blueprint.json");
			}
		});
	}

	/** the Codex to run, checked for a ChatGPT sign-in once per session. */
	private static LocalCli.Invocation signedIn(String configured, Path directory, Path status,
			ProgressListener progress) throws IOException {
		LocalCli.Invocation known = LocalCli.verified(LocalCli.Tool.CODEX, configured);
		if (known != null) return known;
		LocalCli.Invocation executable = LocalCli.resolve(LocalCli.Tool.CODEX, configured, directory, status, CREDENTIAL_ENV);
		progress.onProgress("Checking ChatGPT sign-in", "", 0, 0, "");
		if (LocalModelProcess.run(executable, List.of("login", "status"), directory, null, status,
				CREDENTIAL_ENV, true, 15) != 0
				|| !LocalModelProcess.readText(status).contains("Logged in using ChatGPT")) {
			throw new IllegalStateException("Sign in to Codex with your ChatGPT account, then retry.");
		}
		LocalCli.remember(LocalCli.Tool.CODEX, configured, executable);
		return executable;
	}

	/** turns codex's --json events into hud progress: its reasoning summaries, then the finished plan. */
	static final class Events {
		private final ProgressListener cb;
		private final StringBuilder thinking = new StringBuilder();

		Events(ProgressListener cb) {
			this.cb = cb;
		}

		void accept(String line) {
			JsonObject event = JsonParser.parseString(line).getAsJsonObject();
			String type = ProviderSupport.str(event, "type");
			if ("turn.started".equals(type)) {
				cb.onProgress("Connected to ChatGPT", "Waiting for first tokens...", 0, 0, null);
				return;
			}
			JsonObject item = ProviderSupport.obj(event, "item");
			if (!type.startsWith("item.") || item == null) return;
			String text = ProviderSupport.str(item, "text");
			switch (ProviderSupport.str(item, "type")) {
				case "reasoning" -> {
					if (text.isBlank()) return;
					thinking.setLength(0);
					thinking.append(text);
					cb.onProgress("ChatGPT is thinking", ProviderSupport.lastLineSnippet(thinking, 38),
							thinking.length(), 0, null);
				}
				case "agent_message" -> {
					if (!"item.completed".equals(type)) return;
					new ProviderSupport.PlanText().append(text, cb);
				}
				default -> {}
			}
		}
	}

	static GenerationUsage readUsage(String events, String model) {
		for (String line : events.lines().toList().reversed()) {
			try {
				var event = JsonParser.parseString(line).getAsJsonObject();
				if (!"turn.completed".equals(ProviderSupport.str(event, "type"))
						|| !event.has("usage") || !event.get("usage").isJsonObject()) continue;
				var usage = event.getAsJsonObject("usage");
				if (!usage.has("input_tokens") || !usage.has("output_tokens")) return null;
				return new GenerationUsage(model, GenerationUsage.count(usage, "input_tokens"),
						GenerationUsage.count(usage, "output_tokens"));
			} catch (RuntimeException ignored) {
				// Skip unrelated CLI diagnostics and preserve the usable blueprint.
			}
		}
		return null;
	}

}
