package com.sightbuild.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class LocalModelProcess {
	private LocalModelProcess() {}

	static int run(LocalCli.Invocation invocation, List<String> args, Path directory, Path input, Path output,
			List<String> ignoredEnvironment, boolean captureErrors, long timeoutSeconds) throws IOException {
		return run(invocation, args, directory, input, output, ignoredEnvironment, captureErrors, timeoutSeconds, null);
	}

	/**
	 * runs the CLI with its output going to {@code output}; when {@code onLine} is set, each complete output line
	 * is also handed to it while the process runs, so the hud can show live progress.
	 */
	static int run(LocalCli.Invocation invocation, List<String> args, Path directory, Path input, Path output,
			List<String> ignoredEnvironment, boolean captureErrors, long timeoutSeconds, Consumer<String> onLine)
			throws IOException {
		List<String> command = new ArrayList<>(invocation.command());
		command.addAll(args);
		ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
				.redirectOutput(output.toFile());
		if (captureErrors) builder.redirectErrorStream(true);
		else builder.redirectError(ProcessBuilder.Redirect.DISCARD);
		ignoredEnvironment.forEach(builder.environment()::remove);
		builder.environment().put("PATH", invocation.path());
		if (input != null) builder.redirectInput(input.toFile());
		Process process = builder.start();
		LineTail tail = onLine == null ? null : new LineTail(output, onLine);
		try {
			if (input == null) process.getOutputStream().close();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
			while (!process.waitFor(tail == null ? timeoutSeconds * 1000 : 250, TimeUnit.MILLISECONDS)) {
				if (tail != null) tail.read();
				if (System.nanoTime() >= deadline) {
					throw new IllegalStateException("The local provider timed out. Try a smaller request.");
				}
			}
			if (tail != null) tail.read();
			return process.exitValue();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("The local provider request was interrupted.");
		} finally {
			if (process.isAlive()) process.destroyForcibly();
		}
	}

	/** reads the lines a running process has appended to its output file since the last read. */
	static final class LineTail {
		private final Path file;
		private final Consumer<String> onLine;
		private final ByteArrayOutputStream partial = new ByteArrayOutputStream();
		private long offset;

		LineTail(Path file, Consumer<String> onLine) {
			this.file = file;
			this.onLine = onLine;
		}

		void read() throws IOException {
			if (!Files.isRegularFile(file)) return;
			try (var channel = Files.newByteChannel(file)) {
				if (channel.size() <= offset) return;
				channel.position(offset);
				ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(channel.size() - offset, 1024 * 1024));
				offset += channel.read(buffer);
				for (int i = 0; i < buffer.position(); i++) {
					byte b = buffer.get(i);
					if (b != '\n') {
						partial.write(b);
						continue;
					}
					String line = partial.toString(StandardCharsets.UTF_8).strip();
					partial.reset();
					if (!line.isEmpty()) {
						try {
							onLine.accept(line);
						} catch (RuntimeException ignored) {
							// progress is cosmetic; an unreadable line never fails the build
						}
					}
				}
			}
		}
	}

	static String readText(Path path) throws IOException {
		return readText(path, 1024 * 1024);
	}

	static String readText(Path path, long maxBytes) throws IOException {
		if (Files.size(path) > maxBytes) {
			throw new IllegalStateException("The local provider returned too much output.");
		}
		return Files.readString(path);
	}

	static void cleanUp(Path directory, String... names) {
		if (directory == null) return;
		for (String name : names) {
			try {
				Files.deleteIfExists(directory.resolve(name));
			} catch (IOException ignored) {
				// The game can keep running if a temporary file is locked.
			}
		}
		try {
			Files.deleteIfExists(directory);
		} catch (IOException ignored) {
			// Only the files the caller created are removed.
		}
	}
}
