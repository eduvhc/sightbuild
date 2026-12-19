package com.sightbuild.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LocalCliTest {
	@TempDir Path home;

	@Test
	void windowsRecoversFromAnOldCodexAppPath() throws IOException {
		Path local = home.resolve("AppData/Local");
		Path current = executable(local.resolve("Programs/OpenAI/Codex/bin/codex.exe"));
		Path missing = home.resolve("WindowsApps/OpenAI.Codex_old/app/resources/codex.exe");
		List<LocalCli.Invocation> found = LocalCli.discover(LocalCli.Tool.CODEX, missing.toString(),
				"windows 11", home, Map.of("LOCALAPPDATA", local.toString()));
		assertEquals(List.of(current.toString()), found.getFirst().command());
	}

	@Test
	void windowsDiscoversBothNativeProvidersAndHonorsValidOverrides() throws IOException {
		Path claude = executable(home.resolve(".local/bin/claude.exe"));
		Path custom = executable(home.resolve("Custom Folder/custom-claude.exe"));
		assertEquals(List.of(claude.toString()), LocalCli.discover(LocalCli.Tool.CLAUDE, "",
				"windows", home, Map.of()).getFirst().command());
		assertEquals(List.of(custom.toString()), LocalCli.discover(LocalCli.Tool.CLAUDE, custom.toString(),
				"windows", home, Map.of()).getFirst().command());
	}

	@Test
	void windowsNpmLaunchesThroughNodeWithoutCommandShell() throws IOException {
		Path npm = home.resolve("AppData/Roaming/npm");
		Path node = executable(home.resolve("Program Files/nodejs/node.exe"));
		Path script = executable(npm.resolve("node_modules/@openai/codex/bin/codex.js"));
		executable(npm.resolve("codex.cmd"));
		var environment = Map.of("APPDATA", npm.getParent().toString(),
				"ProgramFiles", node.getParent().getParent().toString());
		var found = LocalCli.discover(LocalCli.Tool.CODEX, "", "windows", home, environment);
		assertEquals(List.of(node.toString(), script.toString()), found.getFirst().command());
	}

	@Test
	void linuxSteamOsUserInstallAndNvmWorksWithoutLauncherPath() throws IOException {
		Path codex = executable(home.resolve(".nvm/versions/node/v24.2.0/bin/codex"));
		Path claude = executable(home.resolve(".local/bin/claude"));
		var codexCandidates = LocalCli.discover(LocalCli.Tool.CODEX, "missing", "linux", home, Map.of());
		assertEquals(List.of(codex.toString()), codexCandidates.getFirst().command());
		assertTrue(codexCandidates.getFirst().path().contains(codex.getParent().toString()));
		assertEquals(List.of(claude.toString()), LocalCli.discover(LocalCli.Tool.CLAUDE, "",
				"linux", home, Map.of()).getFirst().command());
	}

	@Test
	void macGuiLaunchCanFindUserCodexApp() throws IOException {
		Path codex = executable(home.resolve("Applications/Codex.app/Contents/Resources/codex"));
		var found = LocalCli.discover(LocalCli.Tool.CODEX, "", "mac os x", home, Map.of());
		assertTrue(found.stream().anyMatch(candidate -> candidate.command().equals(List.of(codex.toString()))));
	}

	@Test
	void pathWinsAndRelativeEntriesAreIgnored() throws IOException {
		Path custom = executable(home.resolve("custom path/codex.exe"));
		executable(home.resolve(".local/bin/codex.exe"));
		String path = "relative;" + custom.getParent();
		var found = LocalCli.discover(LocalCli.Tool.CODEX, "", "windows", home, Map.of("PATH", path));
		assertEquals(List.of(custom.toString()), found.getFirst().command());
		assertFalse(found.getFirst().path().startsWith("relative"));
	}

	@Test
	void flatpakHostInvocationUsesPositionalArgumentsAndStripsApiCredentials() throws IOException {
		Path spawn = executable(home.resolve("flatpak-spawn"));
		Path working = home.resolve("shared cache");
		var invocation = LocalCli.flatpakHost(LocalCli.Tool.CODEX, working,
				List.of("OPENAI_API_KEY", "CODEX_API_KEY"),
				Map.of("HOST_XDG_CONFIG_HOME", home.resolve(".config").toString()), spawn);
		assertNotNull(invocation);
		List<String> command = invocation.command();
		assertEquals(List.of(spawn.toString(), "--host", "--watch-bus", "--directory=" + working,
				"/usr/bin/env"), command.subList(0, 5));
		assertEquals("-u", command.get(command.indexOf("OPENAI_API_KEY") - 1));
		assertEquals("-u", command.get(command.indexOf("CODEX_API_KEY") - 1));
		assertTrue(command.contains("XDG_CONFIG_HOME=" + home.resolve(".config")));
		assertEquals("codex", command.getLast());
	}

	@Test
	void claudeUsageLimitIsDistinguishedFromDiscoveryFailure() {
		assertTrue(ClaudeCodeBuildClient.isUsageLimit(JsonParser.parseString(
				"{\"api_error_status\":429,\"api_error\":\"usage_limit_reached\"}").getAsJsonObject()));
		assertFalse(ClaudeCodeBuildClient.isUsageLimit(JsonParser.parseString(
				"{\"api_error_status\":401}").getAsJsonObject()));
	}

	private Path executable(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, "fixture");
		file.toFile().setExecutable(true);
		return file;
	}
}
