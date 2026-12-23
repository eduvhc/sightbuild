package com.sightbuild.client;

import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildModelClient.UnusablePlanException;
import com.sightbuild.core.BuildModels;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.GenerationUsage;
import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.GameType;

import java.lang.ref.WeakReference;
import java.util.concurrent.CompletionException;

/**
 * One build request, from the player's prompt to a loaded blueprint. It scans the site and asks the model; when the
 * game cannot use the plan, it sends the reason back with a fresh scan so the model corrects its own design.
 */
final class PlanRequest {
	private static final int ATTEMPTS = 3;

	record Status(boolean active, long startedAtMs, String stage, String detail, int charsReceived, int opsDetected) {
		static final Status IDLE = new Status(false, 0L, "", "", 0, 0);
	}

	private final FabricClientCommandSource source;
	private final Minecraft client;
	private final WeakReference<ClientLevel> level;
	private final SightbuildConfig settings;
	private final String prompt;
	private final String modelLabel;
	private final boolean survival;
	private final long startedAt = System.currentTimeMillis();
	private volatile Status status = Status.IDLE;

	private PlanRequest(FabricClientCommandSource source, SightbuildConfig settings, String prompt, boolean survival) {
		this.source = source;
		this.client = source.getClient();
		this.level = new WeakReference<>(client.level);
		this.settings = settings;
		this.prompt = prompt;
		this.modelLabel = SightbuildCommands.modelLabel(settings);
		this.survival = survival;
	}

	/** a request for the prompt, or null after telling the player why none can start. */
	static PlanRequest create(FabricClientCommandSource source, SightbuildConfig config, String prompt) {
		if (config.needsApiKey() && config.resolveKeyForModel().isEmpty()) {
			Chat.error(source, "No API key set for " + SightbuildCommands.modelLabel(config) + ". Run "
					+ SightbuildCommands.keyCommand(config.model) + " (or try /sightbuild demo).");
			return null;
		}
		Minecraft client = source.getClient();
		boolean survival = inSurvival(client);
		if (survival && SurvivalMaterials.inventory(client.player.getInventory()).isEmpty()) {
			Chat.error(source, "Bring supported building blocks such as planks, cobblestone or bricks first.");
			return null;
		}
		return new PlanRequest(source, config.snapshot(), prompt, survival);
	}

	boolean belongsTo(Minecraft client) {
		return client.level != null && client.player != null && client.level == level.get();
	}

	Status status() {
		return status;
	}

	void run() {
		boolean screenshot = settings.needsApiKey() && settings.includeScreenshot;
		stage("Scanning surroundings", screenshot ? "Terrain, inventory + view screenshot..." : "Terrain & inventory...");
		Chat.info(source, "Scanning terrain, sight, and inventory for " + modelLabel + ": \"" + prompt + "\"...");
		ContextScanner.capture(client, settings.scanRadius, screenshot).whenComplete((scan, error) ->
				onClient(error, () -> ask(site(scan), prompt, 1, null)));
	}

	/** what the model sees: the scan, what stands there now, and in Survival the exact free space and inventory. */
	private BuildContext site(BuildContext scan) {
		BuildContext withBuilds = ContextScanner.withExisting(client, scan, settings.buildRadius());
		return survival ? ContextScanner.withSurvivalSite(client, withBuilds, settings.buildRadius()) : withBuilds;
	}

	private void ask(BuildContext context, String request, int attempt, GenerationUsage spent) {
		if (survival && context.inventoryBlocks().isEmpty()) {
			fail("No supported building blocks remain in your inventory.");
			return;
		}
		stage(attempt > 1 ? "Adapting the design" : "Contacting " + modelLabel, settings.model);
		BuildModels.clientFor(settings.model).generate(settings, context, request, (stage, detail, chars, ops, name) ->
				status = new Status(true, startedAt, stage, detail, chars, ops))
				.whenComplete((plan, error) -> onClient(null, () -> answered(context, attempt, spent, plan, error)));
	}

	private void answered(BuildContext context, int attempt, GenerationUsage spent, BuildPlan plan, Throwable error) {
		if (survival && !inSurvival(client)) {
			fail("Survival mode changed before the design was ready.");
			return;
		}
		String problem;
		GenerationUsage usage;
		if (error == null) {
			usage = GenerationUsage.sum(spent, plan.usage());
			String designedBy = plan.usage() == null ? modelLabel : provider() + plan.usage().model();
			problem = PlanLoader.load(source, context, plan, designedBy, usage, settings);
		} else if (unwrap(error) instanceof UnusablePlanException unusable) {
			usage = GenerationUsage.sum(spent, unusable.usage());
			problem = unusable.getMessage();
		} else {
			crash(unwrap(error));
			return;
		}
		if (problem == null) {
			SightbuildClient.ended(this);
		} else if (attempt >= ATTEMPTS) {
			fail("The design could not be used after " + ATTEMPTS + " attempts: " + problem);
		} else {
			Chat.info(source, "Adapting the plan: " + problem);
			ask(site(context), prompt + "\nThe game rejected the previous plan: " + problem
					+ "\nReturn a corrected complete design for the updated site" + (survival ? ", space and inventory." : "."),
					attempt + 1, usage);
		}
	}

	private String provider() {
		return settings.needsApiKey() ? "" : BuildModels.displayName(settings.model) + " / ";
	}

	/** runs the next step on the game thread, as long as this is still the player's request in the same world. */
	private void onClient(Throwable error, Runnable next) {
		client.execute(() -> {
			if (!SightbuildClient.isCurrent(this) || !belongsTo(client)) return;
			if (error != null) {
				crash(unwrap(error));
				return;
			}
			try {
				next.run();
			} catch (RuntimeException failure) {
				crash(failure);
			}
		});
	}

	private void stage(String stage, String detail) {
		status = new Status(true, startedAt, stage, detail, 0, 0);
	}

	private void fail(String message) {
		SightbuildClient.ended(this);
		Chat.error(source, message);
	}

	private void crash(Throwable cause) {
		SightbuildClient.LOGGER.error("Sightbuild generation failed", cause);
		fail("Generation failed: " + cause.getMessage());
	}

	private static boolean inSurvival(Minecraft client) {
		return client.gameMode != null && client.gameMode.getPlayerMode() == GameType.SURVIVAL;
	}

	private static Throwable unwrap(Throwable error) {
		while (error.getCause() != null && error instanceof CompletionException) error = error.getCause();
		return error;
	}
}
