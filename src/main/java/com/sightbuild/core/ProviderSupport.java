package com.sightbuild.core;

import com.google.gson.JsonObject;

import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What every {@link BuildModelClient} shares: timeouts, chat-safe failures, json reads and live plan progress. */
final class ProviderSupport {
	private ProviderSupport() {}

	private static final Pattern NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]{1,48})\"");

	static final BuildModelClient.ProgressListener SILENT = (stage, detail, chars, ops, name) -> {};

	static BuildModelClient.ProgressListener orSilent(BuildModelClient.ProgressListener listener) {
		return listener != null ? listener : SILENT;
	}

	/** streaming gives live progress; {@code -Dsightbuild.stream=false} asks for one plain response instead. */
	static boolean preferStream() {
		return !"false".equalsIgnoreCase(System.getProperty("sightbuild.stream", "true"));
	}

	/** timeouts and dropped connections mid-stream, as opposed to http or model-output errors. */
	static boolean isStreamFailure(Throwable err) {
		Throwable t = err;
		while (t.getCause() != null && (t instanceof java.util.concurrent.CompletionException || t instanceof java.io.UncheckedIOException)) t = t.getCause();
		String m = String.valueOf(t.getMessage()).toLowerCase();
		return t instanceof java.util.concurrent.TimeoutException || t instanceof java.net.http.HttpTimeoutException
				|| t instanceof java.io.IOException || m.contains("closed") || m.contains("timed out");
	}

	static <T> CompletableFuture<T> fail(String message) {
		return CompletableFuture.failedFuture(new IllegalStateException(message));
	}

	/** a primitive member as text, or "" when it is absent or not a primitive. */
	static String str(JsonObject obj, String key) {
		if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return "";
		return obj.get(key).getAsString();
	}

	static JsonObject obj(JsonObject o, String key) {
		return o != null && o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
	}

	static String truncate(String s, int max) {
		if (s == null) return "";
		return s.length() <= max ? s : s.substring(0, max) + "...";
	}

	static String extractFirstName(CharSequence text) {
		Matcher m = NAME.matcher(text);
		return m.find() ? m.group(1) : null;
	}

	static int countOps(CharSequence text) {
		Matcher m = Primitive.IN_STREAM.matcher(text);
		int count = 0;
		while (m.find()) count++;
		return count;
	}

	/** the end of the latest thinking, on one line, for the hud. */
	static String lastLineSnippet(StringBuilder buf, int maxLen) {
		int end = buf.length();
		while (end > 0 && buf.charAt(end - 1) <= ' ') end--;
		int start = 0;
		while (start < end && buf.charAt(start) <= ' ') start++;
		int len = end - start;
		if (len <= maxLen) return buf.substring(start, end).replace('\n', ' ');
		return "..." + buf.substring(end - (maxLen - 3), end).replace('\n', ' ');
	}

	/**
	 * the plan text as it streams in, with the name and op count the hud shows; each chunk scans only the text
	 * not yet matched, so a long plan is not rescanned on every token.
	 */
	static final class PlanText {
		final StringBuilder text = new StringBuilder();
		private String name;
		private int ops;
		private int scanned;

		void append(String chunk, BuildModelClient.ProgressListener cb) {
			text.append(chunk);
			if (name == null) name = extractFirstName(text);
			Matcher m = Primitive.IN_STREAM.matcher(text).region(scanned, text.length());
			while (m.find()) {
				ops++;
				scanned = m.end();
			}
			String detail = (name != null ? "\"" + name + "\"" : "Writing ops") + (ops > 0 ? " (" + ops + " ops)" : "");
			cb.onProgress("Designing blueprint", detail, text.length(), ops, name);
		}

		String name() {
			return name;
		}

		int ops() {
			return ops;
		}
	}
}
