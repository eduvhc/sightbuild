package com.sightbuild.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class LocalCli {
	enum Tool {
		CODEX("codex", "Codex CLI", "@openai/codex"),
		CLAUDE("claude", "Claude Code", "@anthropic-ai/claude-code");

		final String executable;
		final String label;
		final String npmPackage;

		Tool(String executable, String label, String npmPackage) {
			this.executable = executable;
			this.label = label;
			this.npmPackage = npmPackage;
		}
	}

	record Invocation(List<String> command, String path) {}

	/** a CLI that started and passed its sign-in check, for the executable setting it was found with. */
	private record Verified(String configured, Invocation invocation) {}

	/**
	 * finding a CLI and checking its sign-in start two or three processes, about 1 s for Codex and 2 s for Claude
	 * Code, so they run once per game session; a failed request forgets the result and the next one checks again.
	 */
	private static final Map<Tool, Verified> VERIFIED = new ConcurrentHashMap<>();

	private LocalCli() {}

	/** the invocation that passed its sign-in check this session, or null when it must be found and checked. */
	static Invocation verified(Tool tool, String configured) {
		Verified v = VERIFIED.get(tool);
		return v != null && v.configured().equals(String.valueOf(configured)) ? v.invocation() : null;
	}

	static void remember(Tool tool, String configured, Invocation invocation) {
		VERIFIED.put(tool, new Verified(String.valueOf(configured), invocation));
	}

	static void forget(Tool tool) {
		VERIFIED.remove(tool);
	}

	static Path createDirectory(String prefix) throws IOException {
		if (!env(System.getenv(), "FLATPAK_ID").isBlank()) {
			Path cache = path(env(System.getenv(), "XDG_CACHE_HOME"));
			if (cache != null && cache.isAbsolute()) {
				Files.createDirectories(cache);
				return Files.createTempDirectory(cache, prefix);
			}
		}
		return Files.createTempDirectory(prefix);
	}

	static Invocation resolve(Tool tool, String configured, Path directory, Path output,
			List<String> ignoredEnvironment) {
		String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
		var environment = System.getenv();
		Path home = Path.of(System.getProperty("user.home"));
		boolean flatpak = !env(environment, "FLATPAK_ID").isBlank();
		if (flatpak) {
			Invocation host = flatpakHost(tool, directory, ignoredEnvironment, environment,
					Path.of("/usr/bin/flatpak-spawn"));
			if (host != null) {
				Invocation found = firstWorking(List.of(host), directory, output, ignoredEnvironment);
				if (found != null) return found;
			}
		}
		List<Invocation> candidates = discover(tool, configured, os, home, environment);
		Invocation found = firstWorking(candidates, directory, output, ignoredEnvironment);
		if (found != null) return found;
		if (os.startsWith("windows") && tool == Tool.CODEX) {
			found = firstWorking(windowsAppCandidates(environment, directory, output, ignoredEnvironment),
					directory, output, ignoredEnvironment);
			if (found != null) return found;
		}
		if (flatpak) {
			throw new IllegalStateException(tool.label + " is not accessible inside the Flatpak launcher. "
					+ "Use a native launcher or a Flatpak that already permits host CLI access.");
		}
		throw new IllegalStateException(tool.label + " could not be found or started. "
				+ "Install the official CLI, sign in, and retry.");
	}

	static Invocation flatpakHost(Tool tool, Path directory, List<String> ignoredEnvironment,
			Map<String, String> environment, Path spawn) {
		String inherited = env(environment, "PATH");
		if (!executable(spawn, false)) return null;
		List<String> command = new ArrayList<>(List.of(spawn.toString(), "--host", "--watch-bus",
				"--directory=" + directory, "/usr/bin/env"));
		Set<String> unset = new LinkedHashSet<>(ignoredEnvironment);
		unset.addAll(List.of("FLATPAK_ID", "LD_LIBRARY_PATH", "LD_PRELOAD"));
		for (String key : List.of("XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_STATE_HOME")) {
			unset.add(key);
		}
		for (String key : unset) command.addAll(List.of("-u", key));
		for (String key : List.of("XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_STATE_HOME")) {
			String value = env(environment, "HOST_" + key);
			if (!value.isBlank()) command.add(key + "=" + value);
		}
		// The host may have a different PATH and home permissions than the Flatpak.
		// Arguments are passed positionally; the prompt is never interpolated into the script.
		command.addAll(List.of("/bin/sh", "-c", """
				PATH="$HOME/.local/bin:$HOME/bin:$HOME/.volta/bin:$HOME/.asdf/shims:$HOME/.local/share/mise/shims:$HOME/.npm-global/bin:/usr/local/bin:/usr/bin:/bin:/home/linuxbrew/.linuxbrew/bin"
				for dir in "$HOME"/.nvm/versions/node/*/bin "$HOME"/.local/share/mise/installs/node/*/bin "$HOME"/.asdf/installs/nodejs/*/bin "$HOME"/.local/share/fnm/node-versions/*/installation/bin; do
				    if [ -d "$dir" ]; then PATH="$PATH:$dir"; fi
				done
				export PATH
				exec "$@"
				""", "sightbuild", tool.executable));
		return new Invocation(List.copyOf(command), inherited);
	}

	private static Invocation firstWorking(List<Invocation> candidates, Path directory, Path output,
			List<String> ignoredEnvironment) {
		for (Invocation candidate : candidates) {
			try {
				if (LocalModelProcess.run(candidate, List.of("--version"), directory, null, output,
						ignoredEnvironment, true, 5) == 0) return candidate;
			} catch (IOException | IllegalStateException ignored) {
				if (Thread.currentThread().isInterrupted()) {
					throw new IllegalStateException("The local provider request was interrupted.");
				}
			}
		}
		return null;
	}

	private static List<Invocation> windowsAppCandidates(Map<String, String> environment,
			Path directory, Path output, List<String> ignoredEnvironment) {
		Path powershell = child(path(env(environment, "SystemRoot")),
				"System32/WindowsPowerShell/v1.0/powershell.exe");
		if (!executable(powershell, true)) return List.of();
		String inherited = env(environment, "PATH");
		Invocation query = new Invocation(List.of(powershell.toString()), inherited);
		Set<Invocation> candidates = new LinkedHashSet<>();
		try {
			if (LocalModelProcess.run(query, List.of("-NoProfile", "-NonInteractive", "-Command",
					"[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; "
							+ "Get-AppxPackage -Name OpenAI.Codex | Select-Object -ExpandProperty InstallLocation"),
					directory, null, output, ignoredEnvironment, false, 5) == 0) {
				for (String line : LocalModelProcess.readText(output).lines().toList()) {
					Path install = path(line);
					Path file = child(install, "app/resources/codex.exe");
					if (install != null && install.isAbsolute() && executable(file, true)) {
						addCommand(candidates, inherited, file);
					}
				}
			}
		} catch (IOException | IllegalStateException ignored) {
			if (Thread.currentThread().isInterrupted()) {
				throw new IllegalStateException("The local provider request was interrupted.");
			}
		}
		return List.copyOf(candidates);
	}

	static List<Invocation> discover(Tool tool, String configured, String os, Path home,
			Map<String, String> environment) {
		boolean windows = os.startsWith("windows");
		String separator = windows ? ";" : ":";
		String suffix = windows ? ".exe" : "";
		Set<Path> dirs = new LinkedHashSet<>();
		String inherited = env(environment, "PATH");
		for (String entry : inherited.split(Pattern.quote(separator))) {
			add(dirs, path(entry));
		}
		add(dirs, home.resolve(".local/bin"));
		add(dirs, home.resolve("bin"));
		add(dirs, home.resolve(".volta/bin"));
		add(dirs, home.resolve(".asdf/shims"));
		add(dirs, home.resolve(".local/share/mise/shims"));
		add(dirs, home.resolve(".npm-global/bin"));
		add(dirs, home.resolve(".npm/bin"));
		add(dirs, child(path(env(environment, "XDG_DATA_HOME")), "mise/shims"));
		add(dirs, child(path(env(environment, "VOLTA_HOME")), "bin"));
		add(dirs, child(path(env(environment, "NPM_CONFIG_PREFIX")), windows ? "" : "bin"));
		add(dirs, child(path(env(environment, "FNM_MULTISHELL_PATH")), windows ? "" : "bin"));
		add(dirs, child(path(env(environment, "NVM_SYMLINK")), ""));
		addVersions(dirs, home.resolve(".nvm/versions/node"), "bin");
		addVersions(dirs, child(path(env(environment, "NVM_DIR")), "versions/node"), "bin");
		addVersions(dirs, home.resolve(".local/share/mise/installs/node"), "bin");
		addVersions(dirs, home.resolve(".asdf/installs/nodejs"), "bin");
		addVersions(dirs, home.resolve(".local/share/fnm/node-versions"), "installation/bin");
		addVersions(dirs, child(path(env(environment, "FNM_DIR")), "node-versions"),
				windows ? "installation" : "installation/bin");

		if (windows) {
			Path local = path(env(environment, "LOCALAPPDATA"));
			Path roaming = path(env(environment, "APPDATA"));
			Path programs = path(env(environment, "ProgramFiles"));
			add(dirs, child(local, "Programs/OpenAI/Codex/bin"));
			add(dirs, child(local, "Microsoft/WindowsApps"));
			add(dirs, child(local, "Microsoft/WinGet/Links"));
			add(dirs, child(local, "Programs/nodejs"));
			add(dirs, child(roaming, "npm"));
			add(dirs, child(programs, "nodejs"));
			add(dirs, home.resolve("scoop/shims"));
			add(dirs, child(path(env(environment, "ChocolateyInstall")), "bin"));
			addVersions(dirs, path(env(environment, "NVM_HOME")), "");
			if (tool == Tool.CODEX) {
				addCodexAppPackages(dirs, child(programs, "WindowsApps"));
			}
		} else {
			add(dirs, Path.of("/opt/homebrew/bin"));
			add(dirs, Path.of("/usr/local/bin"));
			add(dirs, Path.of("/usr/bin"));
			add(dirs, Path.of("/bin"));
			add(dirs, Path.of("/opt/local/bin"));
			add(dirs, Path.of("/home/linuxbrew/.linuxbrew/bin"));
			if (os.contains("mac") && tool == Tool.CODEX) {
				add(dirs, home.resolve("Applications/Codex.app/Contents/Resources"));
				add(dirs, Path.of("/Applications/Codex.app/Contents/Resources"));
			}
		}

		Path override = path(configured);
		if (override != null && override.isAbsolute()) add(dirs, override.getParent());
		String searchPath = String.join(separator, dirs.stream().map(Path::toString).toList());
		Set<Invocation> candidates = new LinkedHashSet<>();
		Path node = dirs.stream().map(dir -> dir.resolve("node" + suffix))
				.filter(file -> executable(file, windows)).findFirst().orElse(null);
		if (override != null && override.isAbsolute()) {
			if (executable(override, windows)) addCommand(candidates, searchPath, override);
			// A custom npm shim uses the official package entry point without invoking cmd.exe.
			if (windows && override.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".cmd")) {
				addNpm(candidates, tool, override.getParent(), node, searchPath, windows);
			}
		}
		for (Path dir : dirs) {
			Path file = dir.resolve(tool.executable + suffix);
			if (executable(file, windows)) addCommand(candidates, searchPath, file);
			if (windows) addNpm(candidates, tool, dir, node, searchPath, true);
		}
		return List.copyOf(candidates);
	}

	private static void addNpm(Set<Invocation> candidates, Tool tool, Path dir, Path node,
			String searchPath, boolean windows) {
		Path npm = dir.resolve("node_modules").resolve(tool.npmPackage);
		Path binary = npm.resolve("bin/claude.exe");
		if (tool == Tool.CLAUDE && executable(binary, windows)) addCommand(candidates, searchPath, binary);
		Path script = npm.resolve(tool == Tool.CODEX ? "bin/codex.js" : "cli.js");
		if (node != null && Files.isRegularFile(script)) addCommand(candidates, searchPath, node, script);
	}

	private static void addCommand(Set<Invocation> candidates, String searchPath, Path... command) {
		List<String> prefix = new ArrayList<>();
		for (Path part : command) prefix.add(part.toString());
		candidates.add(new Invocation(List.copyOf(prefix), searchPath));
	}

	private static boolean executable(Path file, boolean windows) {
		return file != null && Files.isRegularFile(file) && (windows
				? file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe")
				: Files.isExecutable(file));
	}

	private static String env(Map<String, String> environment, String name) {
		return environment.entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(name))
				.map(Map.Entry::getValue).findFirst().orElse("");
	}

	private static Path path(String value) {
		if (value == null || value.isBlank()) return null;
		try {
			String clean = value.strip();
			if (clean.length() > 1 && clean.startsWith("\"") && clean.endsWith("\"")) {
				clean = clean.substring(1, clean.length() - 1);
			}
			return Path.of(clean);
		} catch (InvalidPathException ignored) {
			return null;
		}
	}

	private static Path child(Path parent, String relative) {
		return parent != null ? parent.resolve(relative) : null;
	}

	private static void add(Set<Path> dirs, Path dir) {
		if (dir != null && dir.isAbsolute()) dirs.add(dir.normalize());
	}

	private static void addVersions(Set<Path> dirs, Path root, String relative) {
		if (root == null || !Files.isDirectory(root)) return;
		try (var children = Files.list(root)) {
			children.filter(Files::isDirectory).sorted(Comparator.reverseOrder())
					.forEach(version -> add(dirs, version.resolve(relative)));
		} catch (IOException | SecurityException ignored) {
		}
	}

	private static void addCodexAppPackages(Set<Path> dirs, Path root) {
		if (root == null) return;
		try (var children = Files.list(root)) {
			children.filter(dir -> dir.getFileName().toString().startsWith("OpenAI.Codex_"))
					.sorted(Comparator.reverseOrder()).forEach(dir -> add(dirs, dir.resolve("app/resources")));
		} catch (IOException | SecurityException ignored) {
		}
	}
}
