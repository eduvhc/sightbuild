package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.sightbuild.core.ProviderSupport.fail;
import static com.sightbuild.core.ProviderSupport.obj;
import static com.sightbuild.core.ProviderSupport.str;

/** Generates build plans with the Anthropic Messages API, streaming when it can. */
public class ClaudeBuildClient implements BuildModelClient {
	private static final URI MESSAGES_URI = URI.create("https://api.anthropic.com/v1/messages");
	private static final String ANTHROPIC_VERSION = "2023-06-01";
	private static final Gson GSON = new Gson();

	private final HttpClient http;

	public ClaudeBuildClient() {
		this.http = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(15))
				.build();
	}

	@Override
	public CompletableFuture<BuildPlan> generate(
			SightbuildConfig config,
			BuildContext context,
			String userPrompt,
			ProgressListener listener
	) {
		String apiKey = config.resolveApiKey();
		if (apiKey.isEmpty()) {
			return fail("No Anthropic API key configured. Run /sightbuild apikey <key> or set ANTHROPIC_API_KEY.");
		}

		ProgressListener cb = ProviderSupport.orSilent(listener);
		cb.onProgress("Sending to " + BuildModels.displayName(config.model), config.model, 0, 0, null);

		// when a stream stalls or is cut off, fall back to one plain request
		if (!ProviderSupport.preferStream()) return send(config, context, userPrompt, apiKey, false, cb);
		return send(config, context, userPrompt, apiKey, true, cb)
				// fable and opus at high effort can think for several minutes before the first plan token
				.orTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
				.exceptionallyCompose(err -> {
					if (!ProviderSupport.isStreamFailure(err)) return CompletableFuture.failedFuture(err);
					cb.onProgress("Retrying without streaming", "The live stream stalled, waiting for the full plan...", 0, 0, null);
					return send(config, context, userPrompt, apiKey, false, cb);
				});
	}

	private CompletableFuture<BuildPlan> send(SightbuildConfig config, BuildContext context, String userPrompt,
			String apiKey, boolean stream, ProgressListener cb) {
		JsonObject payload = buildRequestPayload(config, context, userPrompt, stream);
		HttpRequest request = HttpRequest.newBuilder(MESSAGES_URI)
				// detailed plans take minutes at high effort; a short limit cuts them off mid-stream
				.timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
				.header("content-type", "application/json")
				.header("accept", stream ? "text/event-stream" : "application/json")
				.header("x-api-key", apiKey)
				.header("anthropic-version", ANTHROPIC_VERSION)
				.POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(payload)))
				.build();

		// parseSseStream also reads a plain (non-streamed) json response
		String label = BuildModels.displayName(config.model);
		return http.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
				.thenCompose(response -> {
					try (Stream<String> lines = response.body()) {
						if (response.statusCode() < 200 || response.statusCode() >= 300) {
							String errBody = lines.limit(20).reduce("", (a, b) -> a + b);
							return fail(label + " API HTTP " + response.statusCode() + ": " + ProviderSupport.truncate(errBody, 280));
						}
						StreamResult result = parseSseStream(lines, label, cb);
						String problem = describeFailure(result, label, config.maxTokens);
						if (problem != null) return fail(problem);
						String text = result.text.trim();
						cb.onProgress("Compiling blueprint", result.detectedName != null ? result.detectedName : "Parsing JSON...",
								text.length(), result.opsDetected, result.detectedName);
						return CompletableFuture.completedFuture(BuildPlan.fromProviderResponse(text, config.maxBlocks,
								config.buildRadius(), label, null));
					}
				});
	}

	/**
	 * the chat-safe reason a finished stream produced no usable plan, or null when the text can be parsed.
	 */
	static String describeFailure(StreamResult result, String label, int maxTokens) {
		if (result.errorMessage != null) return label + " stream error: " + result.errorMessage;
		// no server-side fallback on purpose: a silent switch to another model would mislabel comparison clips
		if ("refusal".equals(result.stopReason)) {
			return label + " declined this request. Try describing the build differently.";
		}
		String text = result.text.trim();
		if (text.isEmpty()) {
			return label + " returned no JSON text (stop_reason=" + result.stopReason
					+ ", thinkingChars=" + result.thinkingChars + ", events=" + result.eventCount + ")";
		}
		if ("max_tokens".equals(result.stopReason) && !text.endsWith("}")) {
			return label + " hit max_tokens (" + maxTokens + ") before finishing the JSON build. Try a smaller build or raise maxTokens.";
		}
		return null;
	}

	public record StreamResult(
			String text,
			int thinkingChars,
			int opsDetected,
			String detectedName,
			String stopReason,
			String errorMessage,
			int eventCount
	) {}

	static StreamResult parseSseStream(Stream<String> lines, ProgressListener cb) {
		return parseSseStream(lines, "Claude", cb);
	}

	static StreamResult parseSseStream(Stream<String> lines, String label, ProgressListener cb) {
		Events events = new Events(label, cb);
		var iterator = lines.iterator();
		while (iterator.hasNext()) {
			String line = iterator.next();
			if (line == null || line.isEmpty() || line.startsWith(":")) continue;

			// a proxy may answer with one plain json response instead of an event stream
			if (events.count == 0 && line.trim().startsWith("{")) {
				StringBuilder full = new StringBuilder(line);
				while (iterator.hasNext()) full.append('\n').append(iterator.next());
				return parsePlainResponse(full.toString());
			}

			if (!line.startsWith("data:")) continue;
			String data = line.substring(5).trim();
			if (data.isEmpty() || "[DONE]".equals(data)) continue;

			JsonObject evt;
			try {
				evt = JsonParser.parseString(data).getAsJsonObject();
			} catch (Exception ignored) {
				continue;
			}
			events.accept(evt);
		}
		return events.result();
	}

	/**
	 * folds Messages API stream events into the plan text and the hud's progress. Claude Code's stream-json
	 * output wraps the same events, so it reuses this.
	 */
	static final class Events {
		private final ProviderSupport.PlanText plan = new ProviderSupport.PlanText();
		private final StringBuilder thinking = new StringBuilder();
		private final String label;
		private final ProgressListener cb;
		private String stopReason = "unknown";
		private String errorMessage;
		private int count;

		Events(String label, ProgressListener cb) {
			this.label = label;
			this.cb = cb;
		}

		void accept(JsonObject evt) {
			count++;
			switch (str(evt, "type")) {
				case "message_start" -> cb.onProgress("Connected to " + label, "Waiting for first tokens...", 0, 0, null);
				case "content_block_start" -> {
					String blockType = str(obj(evt, "content_block"), "type");
					if ("thinking".equals(blockType)) {
						cb.onProgress(label + " is thinking", "Planning layout & materials...", thinking.length(), plan.ops(), plan.name());
					} else if ("text".equals(blockType)) {
						cb.onProgress("Designing blueprint", "Streaming build plan...", plan.text.length(), plan.ops(), plan.name());
					}
				}
				case "content_block_delta" -> {
					JsonObject delta = obj(evt, "delta");
					switch (str(delta, "type")) {
						case "thinking_delta" -> {
							thinking.append(str(delta, "thinking"));
							cb.onProgress(label + " is thinking", ProviderSupport.lastLineSnippet(thinking, 38),
									thinking.length(), plan.ops(), plan.name());
						}
						case "text_delta" -> plan.append(str(delta, "text"), cb);
						case "input_json_delta" -> plan.append(str(delta, "partial_json"), cb);
						default -> {}
					}
				}
				case "message_delta" -> {
					JsonObject delta = obj(evt, "delta");
					if (delta != null && delta.has("stop_reason") && !delta.get("stop_reason").isJsonNull()) {
						stopReason = delta.get("stop_reason").getAsString();
					}
				}
				case "error" -> {
					JsonObject err = obj(evt, "error");
					errorMessage = err != null ? str(err, "message") : evt.toString();
				}
				default -> {}
			}
		}

		StreamResult result() {
			return new StreamResult(plan.text.toString(), thinking.length(), plan.ops(), plan.name(), stopReason, errorMessage, count);
		}
	}

	JsonObject buildRequestPayload(SightbuildConfig config, BuildContext context, String userPrompt, boolean stream) {
		JsonObject root = new JsonObject();
		root.addProperty("model", config.model);
		root.addProperty("max_tokens", config.maxTokens);
		root.addProperty("stream", stream);
		root.add("system", cachedSystem(BuildPrompt.system(context)));
		// opus 5.5 defaults to medium effort, so the configured level is sent explicitly for a fair comparison
		String effort = config.effortLevel();
		if (!effort.isEmpty() && BuildModels.claudeSupportsEffort(config.model)) {
			JsonObject outputConfig = new JsonObject();
			outputConfig.addProperty("effort", effort);
			root.add("output_config", outputConfig);
		}

		JsonArray content = new JsonArray();
		if (config.includeScreenshot && context.screenshotBase64Png() != null && !context.screenshotBase64Png().isBlank()) {
			JsonObject img = new JsonObject();
			img.addProperty("type", "image");
			JsonObject source = new JsonObject();
			source.addProperty("type", "base64");
			source.addProperty("media_type", "image/png");
			source.addProperty("data", context.screenshotBase64Png());
			img.add("source", source);
			content.add(img);
		}

		JsonObject textBlock = new JsonObject();
		textBlock.addProperty("type", "text");
		textBlock.addProperty("text", BuildPrompt.user(context, userPrompt, config.maxBlocks));
		content.add(textBlock);

		JsonObject userMessage = new JsonObject();
		userMessage.addProperty("role", "user");
		userMessage.add("content", content);

		JsonArray messages = new JsonArray();
		messages.add(userMessage);
		root.add("messages", messages);
		return root;
	}

	/**
	 * the system prompt as one cached text block: it is static per mode, so every build after the first reads it
	 * from the prompt cache at a fraction of the input price.
	 */
	static JsonArray cachedSystem(String text) {
		JsonObject cache = new JsonObject();
		cache.addProperty("type", "ephemeral");
		JsonObject block = new JsonObject();
		block.addProperty("type", "text");
		block.addProperty("text", text);
		block.add("cache_control", cache);
		JsonArray system = new JsonArray();
		system.add(block);
		return system;
	}

	static StreamResult parsePlainResponse(String body) {
		JsonObject json = JsonParser.parseString(body).getAsJsonObject();
		JsonObject error = obj(json, "error");
		if (error != null) {
			String msg = str(error, "message");
			return new StreamResult("", 0, 0, null, "error", msg.isEmpty() ? body : msg, 1);
		}
		String stopReason = str(json, "stop_reason");
		if (stopReason.isEmpty()) {
			stopReason = "end_turn";
		}
		JsonArray content = json.has("content") && json.get("content").isJsonArray()
				? json.getAsJsonArray("content") : null;
		if (content == null || content.isEmpty()) {
			if (!"end_turn".equals(stopReason)) {
				return new StreamResult("", 0, 0, null, stopReason, null, 1);
			}
			throw new IllegalStateException("Claude response had no content blocks");
		}
		StringBuilder sb = new StringBuilder();
		int thinkingChars = 0;
		for (JsonElement el : content) {
			if (!el.isJsonObject()) continue;
			JsonObject block = el.getAsJsonObject();
			String blockType = str(block, "type");
			if ("text".equals(blockType)) {
				sb.append(str(block, "text"));
			} else if ("thinking".equals(blockType)) {
				thinkingChars += str(block, "thinking").length();
			}
		}
		String plainText = sb.toString();
		return new StreamResult(plainText, thinkingChars, ProviderSupport.countOps(plainText),
				ProviderSupport.extractFirstName(plainText), stopReason, null, 1);
	}
}
