package com.sightbuild.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.BuildModels;
import com.sightbuild.core.BuildModelClient;
import com.sightbuild.core.GenerationUsage;
import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.GameType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;

public class SightbuildClient implements ClientModInitializer {
	public static final String MOD_ID = "sightbuild";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static Path configPath;
	private static SightbuildConfig config;
	private static volatile BoundBlueprint activeBlueprint;
	private static final SurvivalBuilder survivalBuilder = new SurvivalBuilder();
	private static volatile GenerationRequest generation;

	private record BoundBlueprint(ClientLevel level, ActiveBlueprint plan) {}

	private static final class GenerationRequest {
		final WeakReference<ClientLevel> level;
		volatile GenerationStatus status;

		GenerationRequest(ClientLevel level, GenerationStatus status) {
			this.level = new WeakReference<>(level);
			this.status = status;
		}

		boolean belongsTo(Minecraft client) {
			return client.level != null && client.player != null && client.level == level.get();
		}
	}

	public record GenerationStatus(
			boolean active,
			long startedAtMs,
			String stage,
			String detail,
			int charsReceived,
			int opsDetected
	) {
		public static GenerationStatus idle() {
			return new GenerationStatus(false, 0L, "", "", 0, 0);
		}
	}

	public static ActiveBlueprint getActiveBlueprint() {
		BoundBlueprint bound = activeBlueprint;
		return bound != null && bound.level() == Minecraft.getInstance().level ? bound.plan() : null;
	}

	static BlockPos getBuildTarget() {
		return survivalBuilder.active() ? survivalBuilder.focus() : null;
	}

	static boolean waitingForBuildTarget() {
		return survivalBuilder.active() && survivalBuilder.waitingForReach();
	}

	public static boolean isGenerating() {
		GenerationRequest request = generation;
		return request != null && request.belongsTo(Minecraft.getInstance());
	}

	public static GenerationStatus getGenerationStatus() {
		GenerationRequest request = generation;
		return request != null && request.belongsTo(Minecraft.getInstance())
				? request.status : GenerationStatus.idle();
	}

	@Override
	public void onInitializeClient() {
		configPath = FabricLoader.getInstance().getConfigDir().resolve("sightbuild.json");
		config = SightbuildConfig.load(configPath);
		BlueprintRenderer.register();
		registerCommands();
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			BoundBlueprint bound = activeBlueprint;
			if (bound != null && client.level != bound.level()) {
				activeBlueprint = null;
				survivalBuilder.stop();
			}
			GenerationRequest request = generation;
			if (request != null && !request.belongsTo(client)) generation = null;
			survivalBuilder.tick(client);
		});
		LOGGER.info("Sightbuild initialized (model={}, effort={}, vision={}).", config.model, config.effortLevel(), config.includeScreenshot);
	}

	private void registerCommands() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(ClientCommands.literal("sightbuild")
					.then(ClientCommands.literal("clear").executes(ctx -> {
						survivalBuilder.stop();
						activeBlueprint = null;
						sendInfo(ctx.getSource(), "Cleared active Sightbuild blueprint.");
						return 1;
					}))
					.then(ClientCommands.literal("status").executes(ctx -> {
						showStatus(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("inspect").executes(ctx -> {
						inspectContext(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("demo").executes(ctx -> {
						loadDemoBlueprint(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("build").executes(ctx -> {
						buildActive(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("stop").executes(ctx -> {
						survivalBuilder.stop();
						sendInfo(ctx.getSource(), "Survival building stopped. Use /sightbuild build to resume.");
						return 1;
					}))
					.then(ClientCommands.literal("apikey")
							.then(ClientCommands.argument("key", StringArgumentType.greedyString()).executes(ctx -> {
								config.apiKey = StringArgumentType.getString(ctx, "key").trim();
								config.save(configPath);
								sendInfo(ctx.getSource(), "Saved Anthropic API key to config/sightbuild.json.");
								return 1;
							})))
					.then(ClientCommands.literal("geminikey")
							.then(ClientCommands.argument("key", StringArgumentType.greedyString()).executes(ctx -> {
								config.geminiApiKey = StringArgumentType.getString(ctx, "key").trim();
								config.save(configPath);
								sendInfo(ctx.getSource(), "Saved Gemini API key to config/sightbuild.json. Switch to it with /sightbuild model gemini.");
								return 1;
							})))
					.then(ClientCommands.literal("provider")
							.executes(ctx -> {
								sendInfo(ctx.getSource(), "Current provider: " + providerLabel(config.model)
										+ ". Switch with /sightbuild provider <chatgpt|claude>.");
								return 1;
							})
							.then(ClientCommands.literal("chatgpt").executes(ctx -> {
								setRoute(ctx.getSource(), BuildModels.CHATGPT_ID);
								return 1;
							}))
							.then(ClientCommands.literal("claude").executes(ctx -> {
								setRoute(ctx.getSource(), BuildModels.CLAUDE_CODE_ID);
								return 1;
							})))
					.then(ClientCommands.literal("model")
							.executes(ctx -> {
								sendInfo(ctx.getSource(), "Selected model: " + selectedModelLabel()
										+ ". Change with /sightbuild model <" + String.join("|", modelSuggestions()) + "|model-id>.");
								return 1;
							})
							.then(ClientCommands.argument("model", StringArgumentType.greedyString())
									.suggests((ctx, builder) -> {
										modelSuggestions().stream().filter(model -> model.startsWith(builder.getRemainingLowerCase()))
												.forEach(builder::suggest);
										return builder.buildFuture();
									})
									.executes(ctx -> {
										setModel(ctx.getSource(), StringArgumentType.getString(ctx, "model"));
										return 1;
									})))
					.then(ClientCommands.literal("effort")
							.executes(ctx -> {
								String current = config.effortLevel().isEmpty() ? "the model's default" : config.effortLevel();
								sendInfo(ctx.getSource(), "Effort is " + current + ". Set it with /sightbuild effort <"
										+ String.join("|", BuildModels.EFFORT_LEVELS) + ">.");
								return 1;
							})
							.then(ClientCommands.argument("level", StringArgumentType.word())
									.suggests((ctx, builder) -> {
										BuildModels.EFFORT_LEVELS.forEach(builder::suggest);
										return builder.buildFuture();
									})
									.executes(ctx -> {
										setEffort(ctx.getSource(), StringArgumentType.getString(ctx, "level"));
										return 1;
									})))
					.then(ClientCommands.literal("maxblocks")
							.then(ClientCommands.argument("count", IntegerArgumentType.integer(16, 4096)).executes(ctx -> {
								config.maxBlocks = IntegerArgumentType.getInteger(ctx, "count");
								config.save(configPath);
								sendInfo(ctx.getSource(), "Max blocks set to " + config.maxBlocks);
								return 1;
							})))
					.then(ClientCommands.literal("vision")
							.then(ClientCommands.literal("on").executes(ctx -> {
								config.includeScreenshot = true;
								config.save(configPath);
								sendInfo(ctx.getSource(), "Vision screenshot context enabled.");
								return 1;
							}))
							.then(ClientCommands.literal("off").executes(ctx -> {
								config.includeScreenshot = false;
								config.save(configPath);
								sendInfo(ctx.getSource(), "Vision screenshot context disabled (terrain + inventory only).");
								return 1;
							})))
					.then(ClientCommands.argument("prompt", StringArgumentType.greedyString()).executes(ctx -> {
						String prompt = StringArgumentType.getString(ctx, "prompt");
						generateFromSight(ctx.getSource(), prompt);
						return 1;
					}))
			);
		});
	}

	private static void generateFromSight(FabricClientCommandSource source, String prompt) {
		if (isGenerating()) {
			sendError(source, "Already generating a blueprint. Please wait...");
			return;
		}
		String modelLabel = selectedModelLabel();
		String provider = config.needsApiKey() ? "" : BuildModels.displayName(config.model) + " / ";
		if (config.needsApiKey() && config.resolveKeyForModel().isEmpty()) {
			sendError(source, "No API key set for " + modelLabel + ". Run " + keyCommand(config.model) + " (or try /sightbuild demo).");
			return;
		}

		Minecraft client = source.getClient();
		boolean strictSurvival = client.gameMode != null && client.gameMode.getPlayerMode() == GameType.SURVIVAL;
		Map<String, Integer> owned = strictSurvival ? SurvivalMaterials.inventory(client.player.getInventory()) : Map.of();
		if (strictSurvival && owned.isEmpty()) {
			sendError(source, "Bring supported building blocks such as planks, cobblestone or bricks first.");
			return;
		}
		survivalBuilder.stop();
		SightbuildConfig settings = config.snapshot();
		boolean captureScreenshot = settings.needsApiKey() && settings.includeScreenshot;
		long startedAt = System.currentTimeMillis();
		GenerationRequest request = new GenerationRequest(client.level, new GenerationStatus(true, startedAt,
				"Scanning surroundings",
				captureScreenshot ? "Terrain, inventory + view screenshot..." : "Terrain & inventory...",
				0, 0));
		generation = request;
		sendInfo(source, "Scanning terrain, sight, and inventory for " + modelLabel + ": \"" + prompt + "\"...");

		ContextScanner.capture(client, settings.scanRadius, captureScreenshot)
				.whenComplete((captured, error) -> client.execute(() -> {
					if (generation != request) return;
					if (!request.belongsTo(client)) return;
					if (error != null) {
						finishGenerationError(source, error);
						return;
					}
					try {
						BuildContext buildCtx = strictSurvival ? ContextScanner.withSurvivalSite(client, captured,
								settings.buildRadius()) : captured;
						requestPlan(source, request, settings, buildCtx, prompt, modelLabel, provider, false, null);
					} catch (RuntimeException failure) {
						finishGenerationError(source, failure);
					}
				}));
	}

	private static void requestPlan(FabricClientCommandSource source, GenerationRequest request,
			SightbuildConfig settings, BuildContext context, String prompt, String modelLabel, String provider,
			boolean revision, GenerationUsage previousUsage) {
		Minecraft client = source.getClient();
		long startedAt = request.status.startedAtMs();
		if (context.survivalSite() != null && context.inventoryBlocks().isEmpty()) {
			generation = null;
			sendError(source, "No supported building blocks remain in your inventory.");
			return;
		}
		request.status = new GenerationStatus(true, startedAt, revision ? "Adapting the design" : "Contacting " + modelLabel,
				settings.model, 0, 0);
		BuildModels.clientFor(settings.model).generate(settings, context, prompt, (stage, detail, chars, ops, name) ->
				request.status = new GenerationStatus(true, startedAt, stage, detail, chars, ops))
				.whenComplete((plan, error) -> client.execute(() -> {
					if (generation != request || !request.belongsTo(client)) return;
					if (context.survivalSite() != null && (client.gameMode == null
							|| client.gameMode.getPlayerMode() != GameType.SURVIVAL)) {
						generation = null;
						sendError(source, "Survival mode changed before the design was ready.");
						return;
					}
					if (error != null) {
						Throwable cause = unwrap(error);
						if (context.survivalSite() != null && !revision
								&& cause instanceof BuildModelClient.UnusablePlanException invalid) {
							try {
								revisePlan(source, request, settings, context, prompt, modelLabel, provider,
										invalid.getMessage(), combineUsage(previousUsage, invalid.usage()));
							} catch (RuntimeException failure) {
								finishGenerationError(source, failure);
							}
							return;
						}
						finishGenerationError(source, error);
						return;
					}
					try {
						GenerationUsage usage = combineUsage(previousUsage, plan.usage());
						String label = plan.usage() == null ? modelLabel : provider + plan.usage().model();
						String problem = applyPlan(source, context, plan, label, usage, settings);
						if (problem != null && context.survivalSite() != null && !revision) {
							revisePlan(source, request, settings, context, prompt, modelLabel, provider, problem, usage);
							return;
						}
						generation = null;
						if (problem != null) sendError(source, "The design could not fit the available space and materials: " + problem);
					} catch (RuntimeException failure) {
						finishGenerationError(source, failure);
					}
				}));
	}

	private static void revisePlan(FabricClientCommandSource source, GenerationRequest request,
			SightbuildConfig settings, BuildContext context, String prompt, String modelLabel, String provider,
			String problem, GenerationUsage usage) {
		sendInfo(source, "Adapting the plan to the available space and materials: " + problem);
		BuildContext refreshed = ContextScanner.withSurvivalSite(source.getClient(), context,
				settings.buildRadius());
		requestPlan(source, request, settings, refreshed, prompt
				+ "\nThe previous plan was rejected by the game: " + problem
				+ "\nReturn a smaller or repositioned complete design using the updated exact space and inventory.",
				modelLabel, provider, true, usage);
	}

	private static GenerationUsage combineUsage(GenerationUsage first, GenerationUsage last) {
		if (first == null) return last;
		if (last == null) return first;
		return new GenerationUsage(last.model(), first.inputTokens() + last.inputTokens(),
				first.outputTokens() + last.outputTokens());
	}

	private static void finishGenerationError(FabricClientCommandSource source, Throwable error) {
		generation = null;
		Throwable cause = unwrap(error);
		LOGGER.error("Sightbuild generation failed", cause);
		sendError(source, "Generation failed: " + cause.getMessage());
	}

	private static Throwable unwrap(Throwable error) {
		while (error.getCause() != null && error instanceof CompletionException) error = error.getCause();
		return error;
	}

	private static void loadDemoBlueprint(FabricClientCommandSource source) {
		Minecraft client = source.getClient();
		WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
		ContextScanner.capture(client, config.scanRadius, false).whenComplete((buildCtx, error) -> client.execute(() -> {
			if (client.level == null || client.player == null || client.level != originLevel.get()) {
				return;
			}
			if (error != null) {
				sendError(source, "Failed to scan context: " + error.getMessage());
				return;
			}
			BuildPlan demo = BuildPlan.createDemoHut(buildCtx);
			applyPlan(source, buildCtx, demo, "", demo.usage(), config);
		}));
	}

	/**
	 * loads a compiled plan as the active hologram and prints its material audit.
	 *
	 * @param designedBy the model's display name, shown in chat and the hud so recordings label themselves; blank for the demo
	 */
	/**
	 * planned cells that a full solid block already fills, such as a floor sunk one block into a hillside. the
	 * existing block does the planned block's job, so dropping these saves a second design request. leaves are
	 * kept out because they decay, and a plan that overlaps more than a few cells still goes back to the model.
	 */
	private static Set<BlockPos> solidOverlaps(ClientLevel level, ActiveBlueprint bp, BuildContext ctx, BlockPos anchor) {
		Set<BlockPos> filled = new java.util.LinkedHashSet<>();
		for (BlockPos pos : bp.blocks.keySet()) {
			if (!ctx.survivalSite().unavailable(new BuildPlan.RelPos(pos.getX() - anchor.getX(),
					pos.getY() - anchor.getY(), pos.getZ() - anchor.getZ())) || !level.hasChunkAt(pos)) continue;
			BlockState existing = level.getBlockState(pos);
			if (existing.getFluidState().isEmpty() && !existing.is(BlockTags.LEAVES)
					&& existing.isCollisionShapeFullBlock(level, pos)) {
				filled.add(pos);
			}
		}
		return filled.size() <= Math.max(4, bp.blocks.size() / 10) ? filled : Set.of();
	}

	private static String applyPlan(FabricClientCommandSource source, BuildContext ctx, BuildPlan plan, String designedBy,
			GenerationUsage usage, SightbuildConfig settings) {
		boolean strictSurvival = ctx.survivalSite() != null;
		BuildPlan.CompiledPlan compiled = plan.compile(settings.maxBlocks + (strictSurvival ? 1 : 0),
				settings.buildRadius());
		BlockPos anchor = new BlockPos(ctx.anchorX(), ctx.anchorY(), ctx.anchorZ());
		ActiveBlueprint bp = ActiveBlueprint.fromCompiled(compiled, anchor, source.getLevel(), designedBy, usage);
		if (strictSurvival) {
			if (bp.blocks.size() != compiled.blocks().size()) return "One or more block IDs were invalid.";
			bp = bp.newPlacements(source.getLevel());
			Set<BlockPos> filled = solidOverlaps(source.getLevel(), bp, ctx, anchor);
			if (!filled.isEmpty()) {
				bp = bp.without(filled);
				sendInfo(source, "Kept " + filled.size() + " existing solid block" + (filled.size() == 1 ? "" : "s")
						+ " where the design overlapped the terrain.");
			}
			if (bp.blocks.isEmpty()) return "No new blocks were planned.";
			List<String> problems = new ArrayList<>();
			if (bp.blocks.size() > settings.maxBlocks) problems.add("Too many blocks for the configured limit.");
			Map<String, Integer> planned = bp.requiredBaseBlocks;
			var missing = SurvivalMaterials.missing(planned, ctx.inventoryBlocks());
			if (!missing.isEmpty()) problems.add("More blocks than the inventory holds: " + missing.keySet().stream()
					.map(id -> id.replace("minecraft:", "") + " planned " + planned.get(id) + ", owned "
							+ ctx.inventoryBlocks().getOrDefault(id, 0))
					.collect(java.util.stream.Collectors.joining("; ")));
			var unsupported = bp.blocks.values().stream().filter(state -> !SurvivalMaterials.supported(state))
					.map(state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()).distinct().toList();
			if (!unsupported.isEmpty()) problems.add("Unsupported placement states: " + unsupported);
			var occupied = bp.blocks.keySet().stream().filter(pos -> ctx.survivalSite().unavailable(
					new BuildPlan.RelPos(pos.getX() - anchor.getX(), pos.getY() - anchor.getY(), pos.getZ() - anchor.getZ())))
					.limit(12).map(pos -> "(" + (pos.getX() - anchor.getX()) + "," + (pos.getY() - anchor.getY())
							+ "," + (pos.getZ() - anchor.getZ()) + ")").toList();
			if (!occupied.isEmpty()) problems.add("Occupied relative positions (x,y,z): " + occupied);
			if (!problems.isEmpty()) return String.join("; ", problems);
			String error = SurvivalBuilder.validate(source.getClient(), bp);
			if (error != null) return error;
		}
		survivalBuilder.stop();
		activeBlueprint = new BoundBlueprint(source.getLevel(), bp);

		String byline = designedBy.isBlank() ? "Loaded blueprint: " : designedBy + " designed: ";
		sendInfo(source, byline + bp.name + " (" + bp.blocks.size() + " blocks)");
		if (!bp.usageText.isBlank()) sendInfo(source, bp.usageText);
		if (!bp.summary.isBlank()) {
			source.sendFeedback(Component.literal("  " + bp.summary).withStyle(ChatFormatting.GRAY));
		}

		var unavailable = strictSurvival ? SurvivalMaterials.missing(bp.requiredBaseBlocks, ctx.inventoryBlocks())
				: compiled.audit(ctx.inventoryBlocks()).missing();
		if (unavailable.isEmpty()) {
			source.sendFeedback(Component.literal("  All materials are already in your inventory!")
					.withStyle(ChatFormatting.GREEN));
		} else {
			source.sendFeedback(Component.literal("  Missing / to craft:").withStyle(ChatFormatting.GOLD));
			unavailable.entrySet().stream().limit(8).forEach(e ->
					source.sendFeedback(Component.literal("   - " + e.getKey() + " x" + e.getValue())
							.withStyle(ChatFormatting.YELLOW)));
		}
		source.sendFeedback(Component.literal("  Cyan = in inventory | Amber = need to gather/craft | Red = wrong block")
				.withStyle(ChatFormatting.DARK_AQUA));
		if (source.getPlayer().isCreative()) {
			source.sendFeedback(Component.literal("  Creative mode: run /sightbuild build to place it instantly.")
					.withStyle(ChatFormatting.LIGHT_PURPLE));
		} else if (strictSurvival) {
			sendInfo(source, "Survival: use /sightbuild build to place blocks from your inventory.");
		}
		return null;
	}

	private static void buildActive(FabricClientCommandSource source) {
		Minecraft client = source.getClient();
		ActiveBlueprint bp = getActiveBlueprint();
		if (bp == null) {
			sendError(source, "No active blueprint. Generate one first.");
			return;
		}
		if (source.getPlayer().isCreative()) {
			instantBuildCreative(source);
		} else {
			sendInfo(source, survivalBuilder.start(client, bp));
		}
	}

	public static void placementAcknowledged(ClientLevel world, int sequence) {
		survivalBuilder.acknowledged(Minecraft.getInstance(), world, sequence);
	}

	private static void instantBuildCreative(FabricClientCommandSource source) {
		ActiveBlueprint bp = getActiveBlueprint();
		if (bp == null) {
			sendError(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo first.");
			return;
		}
		if (!source.getPlayer().isCreative()) {
			sendError(source, "Instant build is only available in Creative mode.");
			return;
		}

		Minecraft client = source.getClient();
		IntegratedServer server = client.getSingleplayerServer();
		if (server != null) {
			WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
			var dimension = source.getLevel().dimension();
			Map<BlockPos, BlockState> snapshot = Map.copyOf(bp.blocks);
			String name = bp.name;
			server.execute(() -> {
				ServerLevel serverLevel = server.getLevel(dimension);
				if (serverLevel == null) return;
				int placed = 0;
				for (Map.Entry<BlockPos, BlockState> entry : snapshot.entrySet()) {
					BlockPos pos = entry.getKey();
					BlockState expected = entry.getValue();
					if (!serverLevel.getBlockState(pos).equals(expected)) {
						serverLevel.setBlock(pos, expected, Block.UPDATE_ALL);
						placed++;
					}
				}
				int finalPlaced = placed;
				client.execute(() -> {
					if (client.level != null && client.player != null && client.level == originLevel.get()) {
						sendInfo(source, "Instantly built " + finalPlaced + " blocks for \"" + name + "\"!");
					}
				});
			});
			return;
		}

		// Multiplayer fallback: send /setblock commands (requires OP permissions on the server)
		int sent = 0;
		for (Map.Entry<BlockPos, BlockState> entry : bp.blocks.entrySet()) {
			BlockPos pos = entry.getKey();
			BlockState expected = entry.getValue();
			if (!source.getLevel().getBlockState(pos).equals(expected)) {
				String cmd = "setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " "
						+ BlockStateParser.serialize(expected);
				source.getPlayer().connection.sendCommand(cmd);
				sent++;
			}
		}
		sendInfo(source, "Sent " + sent + " /setblock commands for \"" + bp.name + "\" (requires OP on multiplayer).");
	}

	private static void inspectContext(FabricClientCommandSource source) {
		Minecraft client = source.getClient();
		WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
		ContextScanner.capture(client, config.scanRadius, false).whenComplete((ctx, error) -> client.execute(() -> {
			if (client.level == null || client.player == null || client.level != originLevel.get()) {
				return;
			}
			if (error != null) {
				sendError(source, "Inspect failed: " + error.getMessage());
				return;
			}
			sendInfo(source, "Anchor: (" + ctx.anchorX() + ", " + ctx.anchorY() + ", " + ctx.anchorZ()
					+ ") | Facing: " + ctx.facing() + " | Biome: " + ctx.biome());
			sendInfo(source, "Inventory building blocks (" + ctx.inventoryBlocks().size() + " types):");
			ctx.inventoryBlocks().entrySet().stream().limit(8).forEach(e ->
					source.sendFeedback(Component.literal("  - " + e.getKey() + ": " + e.getValue())
							.withStyle(ChatFormatting.GRAY)));
			if (!ctx.nearbyNotableBlocks().isEmpty()) {
				sendInfo(source, "Detected " + ctx.nearbyNotableBlocks().size() + " nearby notable/structure blocks.");
			}
		}));
	}

	private static void setModel(FabricClientCommandSource source, String input) {
		String model = input.strip().toLowerCase(Locale.ROOT);
		if (config.needsApiKey() || Set.of("chatgpt", "claude-code", "gemini", "neon").contains(model)) {
			setRoute(source, input);
			return;
		}
		if (isGenerating()) {
			sendError(source, "Wait for the current blueprint before switching models.");
			return;
		}
		if (!SightbuildConfig.isModelId(model)) {
			sendError(source, "Enter a model alias or model ID.");
			return;
		}
		if (BuildModels.providerOf(config.model) == BuildModels.Provider.CHATGPT) {
			config.chatGptModel = switch (model) {
				case "astra", "default" -> "gpt-6.3-astra";
				case "sol" -> "gpt-6.2-sol";
				default -> model;
			};
		} else {
			config.claudeCodeModel = "default".equals(model) ? "sonnet" : model;
		}
		config.save(configPath);
		sendInfo(source, "Selected model: " + selectedModelLabel() + ".");
	}

	private static List<String> modelSuggestions() {
		return switch (BuildModels.providerOf(config.model)) {
			case CHATGPT -> List.of("gpt-6.3-astra", "gpt-6.2-sol", "default");
			case CLAUDE_CODE -> List.of("sonnet", "opus", "haiku", "default");
			case ANTHROPIC, GEMINI -> BuildModels.ALIAS_ORDER;
		};
	}

	private static String selectedModelLabel() {
		String provider = BuildModels.displayName(config.model);
		return config.needsApiKey() ? provider : provider + " / " + config.selectedModel();
	}

	private static void setRoute(FabricClientCommandSource source, String input) {
		if (isGenerating()) {
			sendError(source, "Wait for the current blueprint before switching providers or models.");
			return;
		}
		String model = BuildModels.resolve(input);
		if (model.isEmpty()) {
			sendError(source, "Give a model to switch to, for example /sightbuild model fable.");
			return;
		}
		config.model = model;
		config.save(configPath);
		String note = config.needsApiKey() && config.resolveKeyForModel().isEmpty()
				? " Add a key with " + keyCommand(model) + " before building." : "";
		sendInfo(source, "Selected model: " + selectedModelLabel() + "." + note);
	}

	private static String providerLabel(String model) {
		return switch (BuildModels.providerOf(model)) {
			case CHATGPT -> "ChatGPT";
			case CLAUDE_CODE -> "Claude Code";
			case ANTHROPIC -> "Anthropic API";
			case GEMINI -> "Gemini API";
		};
	}

	/** the command that stores the api key the given model needs. */
	private static String keyCommand(String model) {
		if (BuildModels.providerOf(model) == BuildModels.Provider.GEMINI) return "/sightbuild geminikey <key>";
		return "/sightbuild apikey <sk-ant-...>";
	}

	private static void setEffort(FabricClientCommandSource source, String input) {
		String level = input.trim().toLowerCase();
		if (!BuildModels.EFFORT_LEVELS.contains(level)) {
			sendError(source, "\"" + input + "\" isn't an effort level. Use one of " + String.join(", ", BuildModels.EFFORT_LEVELS) + ".");
			return;
		}
		config.effort = level;
		config.save(configPath);
		String geminiNote = "max".equals(level) && BuildModels.providerOf(config.model) == BuildModels.Provider.GEMINI
				? " Gemini tops out at xhigh, so it uses that." : "";
		sendInfo(source, "Effort set to " + level + " for every model." + geminiNote);
	}

	private static void showStatus(FabricClientCommandSource source) {
		String effort = config.effortLevel().isEmpty() ? "model default" : config.effortLevel();
		sendInfo(source, "Selected model: " + selectedModelLabel() + ", effort " + effort + ".");
		ActiveBlueprint bp = getActiveBlueprint();
		if (bp == null) {
			sendInfo(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo.");
			return;
		}
		ActiveBlueprint.Progress p = bp.computeProgress(source.getLevel());
		sendInfo(source, bp.name + ": " + p.placed() + "/" + p.total() + " placed, "
				+ p.remaining() + " remaining" + (p.wrong() > 0 ? " (" + p.wrong() + " wrong)" : ""));
		if (!bp.usageText.isBlank()) sendInfo(source, bp.designedBy + " used " + bp.usageText + ".");
		if (survivalBuilder.active()) sendInfo(source, "Survival auto-build is active. Look at the section to build and follow the green target.");
		Map<String, Integer> inv = ContextScanner.scanInventoryBlocks(source.getPlayer().getInventory());
		p.remainingByBlock().entrySet().stream().limit(8).forEach(e -> {
			int have = inv.getOrDefault(e.getKey(), 0);
			ChatFormatting color = have >= e.getValue() ? ChatFormatting.GREEN : ChatFormatting.YELLOW;
			source.sendFeedback(Component.literal("  - " + e.getKey() + ": need " + e.getValue() + " (have " + have + ")")
					.withStyle(color));
		});
	}

	private static void sendInfo(FabricClientCommandSource source, String msg) {
		source.sendFeedback(Component.literal("[Sightbuild] ").withStyle(ChatFormatting.AQUA)
				.append(Component.literal(msg).withStyle(ChatFormatting.WHITE)));
	}

	private static void sendError(FabricClientCommandSource source, String msg) {
		source.sendError(Component.literal("[Sightbuild] " + msg));
	}

}
