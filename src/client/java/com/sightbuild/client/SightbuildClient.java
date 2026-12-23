package com.sightbuild.client;

import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/** The mod's state: its settings, the blueprint bound to the world it was made in, the survival builder and the request in flight. */
public class SightbuildClient implements ClientModInitializer {
	public static final String MOD_ID = "sightbuild";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final SurvivalBuilder survivalBuilder = new SurvivalBuilder();
	private static Path configPath;
	private static SightbuildConfig config;
	private static volatile BoundBlueprint activeBlueprint;
	private static volatile PlanRequest generation;

	private record BoundBlueprint(ClientLevel level, ActiveBlueprint plan) {}

	@Override
	public void onInitializeClient() {
		configPath = FabricLoader.getInstance().getConfigDir().resolve("sightbuild.json");
		config = SightbuildConfig.load(configPath);
		BlueprintRenderer.register();
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> SightbuildCommands.register(dispatcher));
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			BoundBlueprint bound = activeBlueprint;
			if (bound != null && client.level != bound.level()) clear();
			PlanRequest request = generation;
			if (request != null && !request.belongsTo(client)) generation = null;
			survivalBuilder.tick(client);
			BlueprintRenderer.refresh(client);
		});
		LOGGER.info("Sightbuild initialized (model={}, effort={}, vision={}).", config.model, config.effortLevel(), config.includeScreenshot);
	}

	static SightbuildConfig config() {
		return config;
	}

	static void saveConfig() {
		config.save(configPath);
	}

	static SurvivalBuilder survivalBuilder() {
		return survivalBuilder;
	}

	public static ActiveBlueprint getActiveBlueprint() {
		BoundBlueprint bound = activeBlueprint;
		return bound != null && bound.level() == Minecraft.getInstance().level ? bound.plan() : null;
	}

	static void activate(ClientLevel level, ActiveBlueprint blueprint) {
		survivalBuilder.stop();
		activeBlueprint = new BoundBlueprint(level, blueprint);
	}

	static void clear() {
		survivalBuilder.stop();
		activeBlueprint = null;
	}

	static void generate(FabricClientCommandSource source, String prompt) {
		if (isGenerating()) {
			Chat.error(source, "Already generating a blueprint. Please wait...");
			return;
		}
		PlanRequest request = PlanRequest.create(source, config, prompt);
		if (request == null) return;
		survivalBuilder.stop();
		generation = request;
		request.run();
	}

	static boolean isCurrent(PlanRequest request) {
		return generation == request;
	}

	static void ended(PlanRequest request) {
		if (generation == request) generation = null;
	}

	public static boolean isGenerating() {
		PlanRequest request = generation;
		return request != null && request.belongsTo(Minecraft.getInstance());
	}

	static PlanRequest.Status getGenerationStatus() {
		PlanRequest request = generation;
		return request != null && request.belongsTo(Minecraft.getInstance()) ? request.status() : PlanRequest.Status.IDLE;
	}

	static BlockPos getBuildTarget() {
		return survivalBuilder.active() ? survivalBuilder.focus() : null;
	}

	static boolean isBuilding() {
		return survivalBuilder.active();
	}

	/** the survival builder is mining a block, so vanilla must not abort it while the attack key is up. */
	public static boolean isDigging() {
		return survivalBuilder.digging();
	}

	static boolean waitingForBuildTarget() {
		return survivalBuilder.active() && survivalBuilder.waitingForReach();
	}

	public static void placementAcknowledged(ClientLevel world, int sequence) {
		survivalBuilder.acknowledged(Minecraft.getInstance(), world, sequence);
	}
}
