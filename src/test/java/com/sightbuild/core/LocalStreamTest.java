package com.sightbuild.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LocalStreamTest {
	@Test
	void tailHandsOverOnlyCompleteLinesAsTheFileGrows(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("out.jsonl");
		List<String> lines = new ArrayList<>();
		LocalModelProcess.LineTail tail = new LocalModelProcess.LineTail(file, lines::add);
		tail.read();
		Files.writeString(file, "{\"a\":1}\n{\"b\":\"é");
		tail.read();
		assertEquals(List.of("{\"a\":1}"), lines);
		Files.writeString(file, "\"}\n\n", StandardOpenOption.APPEND);
		tail.read();
		assertEquals(List.of("{\"a\":1}", "{\"b\":\"é\"}"), lines);
	}

	@Test
	void claudeCodeStreamDrivesTheHudAndItsResultLineCarriesThePlan(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("response.json");
		Files.writeString(file, """
				{"type":"system","subtype":"init"}
				{"type":"stream_event","event":{"type":"content_block_start","content_block":{"type":"text","text":""}}}
				{"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"{\\"name\\":\\"Hut\\",\\"ops\\":[[\\"set\\""}}}
				{"type":"result","subtype":"success","is_error":false,"result":"{\\"name\\":\\"Hut\\"}","usage":{"input_tokens":10,"output_tokens":5}}
				""");
		List<String> stages = new ArrayList<>();
		ClaudeBuildClient.Events events = new ClaudeBuildClient.Events("Claude Code",
				(stage, detail, chars, ops, name) -> stages.add(stage + "|" + detail));
		new LocalModelProcess.LineTail(file, line -> ClaudeCodeBuildClient.streamEvent(line, events)).read();
		assertEquals(List.of("Designing blueprint|Streaming build plan...", "Designing blueprint|\"Hut\" (1 ops)"), stages);
		var result = ClaudeCodeBuildClient.readResult(file);
		assertEquals("{\"name\":\"Hut\"}", ProviderSupport.str(result, "result"));
		assertEquals(new GenerationUsage("sonnet", 10, 5), ClaudeCodeBuildClient.readUsage(result, "sonnet"));
	}

	@Test
	void codexEventsShowReasoningThenThePlan() {
		List<String> stages = new ArrayList<>();
		ChatGptBuildClient.Events events = new ChatGptBuildClient.Events((stage, detail, chars, ops, name) ->
				stages.add(stage + "|" + detail));
		events.accept("{\"type\":\"turn.started\"}");
		events.accept("{\"type\":\"item.completed\",\"item\":{\"id\":\"1\",\"type\":\"reasoning\",\"text\":\"Placing the tower on the ridge\"}}");
		events.accept("{\"type\":\"item.completed\",\"item\":{\"id\":\"2\",\"type\":\"agent_message\",\"text\":\"{\\\"name\\\":\\\"Ridge Tower\\\",\\\"ops\\\":[[\\\"box\\\",\\\"stone\\\",0,0,0,1,1,1]]}\"}}");
		assertEquals(List.of("Connected to ChatGPT|Waiting for first tokens...",
				"ChatGPT is thinking|Placing the tower on the ridge",
				"Designing blueprint|\"Ridge Tower\" (1 ops)"), stages);
	}
}
