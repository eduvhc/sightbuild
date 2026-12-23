package com.sightbuild.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildModels;
import com.sightbuild.core.DemoPlan;
import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** The /sightbuild command tree and the settings it changes. */
final class SightbuildCommands {
	private SightbuildCommands() {}

	static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
			dispatcher.register(ClientCommands.literal("sightbuild")
					.then(ClientCommands.literal("clear").executes(ctx -> {
						SightbuildClient.clear();
						Chat.info(ctx.getSource(), "Cleared active Sightbuild blueprint.");
						return 1;
					}))
					.then(ClientCommands.literal("status").executes(ctx -> {
						showStatus(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("inspect").executes(ctx -> {
						inspect(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("demo").executes(ctx -> {
						loadDemo(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("build").executes(ctx -> {
						build(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("stop").executes(ctx -> {
						SightbuildClient.survivalBuilder().stop();
						Chat.info(ctx.getSource(), "Survival building stopped. Use /sightbuild build to resume.");
						return 1;
					}))
					.then(ClientCommands.literal("apikey")
							.then(ClientCommands.argument("key", StringArgumentType.greedyString()).executes(ctx -> {
								config().apiKey = StringArgumentType.getString(ctx, "key").trim();
								SightbuildClient.saveConfig();
								Chat.info(ctx.getSource(), "Saved Anthropic API key to config/sightbuild.json.");
								return 1;
							})))
					.then(ClientCommands.literal("geminikey")
							.then(ClientCommands.argument("key", StringArgumentType.greedyString()).executes(ctx -> {
								config().geminiApiKey = StringArgumentType.getString(ctx, "key").trim();
								SightbuildClient.saveConfig();
								Chat.info(ctx.getSource(), "Saved Gemini API key to config/sightbuild.json. Switch to it with /sightbuild model gemini.");
								return 1;
							})))
					.then(ClientCommands.literal("provider")
							.executes(ctx -> {
								Chat.info(ctx.getSource(), "Current provider: " + providerLabel(config().model)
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
								Chat.info(ctx.getSource(), "Selected model: " + modelLabel(config())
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
								String current = config().effortLevel().isEmpty() ? "the model's default" : config().effortLevel();
								Chat.info(ctx.getSource(), "Effort is " + current + ". Set it with /sightbuild effort <"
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
								config().maxBlocks = IntegerArgumentType.getInteger(ctx, "count");
								SightbuildClient.saveConfig();
								Chat.info(ctx.getSource(), "Max blocks set to " + config().maxBlocks);
								return 1;
							})))
					.then(ClientCommands.literal("vision")
							.then(ClientCommands.literal("on").executes(ctx -> {
								config().includeScreenshot = true;
								SightbuildClient.saveConfig();
								Chat.info(ctx.getSource(), "Vision screenshot context enabled.");
								return 1;
							}))
							.then(ClientCommands.literal("off").executes(ctx -> {
								config().includeScreenshot = false;
								SightbuildClient.saveConfig();
								Chat.info(ctx.getSource(), "Vision screenshot context disabled (terrain + inventory only).");
								return 1;
							})))
					.then(ClientCommands.argument("prompt", StringArgumentType.greedyString()).executes(ctx -> {
						String prompt = StringArgumentType.getString(ctx, "prompt");
						SightbuildClient.generate(ctx.getSource(), prompt);
						return 1;
					}))
			);
	}

	private static void inspect(FabricClientCommandSource source) {
		scan(source, ctx -> {
			Chat.info(source, "Anchor: (" + ctx.anchorX() + ", " + ctx.anchorY() + ", " + ctx.anchorZ()
					+ ") | Facing: " + ctx.facing() + " | Biome: " + ctx.biome());
			Chat.info(source, "Inventory building blocks (" + ctx.inventoryBlocks().size() + " types):");
			ctx.inventoryBlocks().entrySet().stream().limit(8).forEach(e ->
					Chat.detail(source, "  - " + e.getKey() + ": " + e.getValue(), ChatFormatting.GRAY));
			if (!ctx.nearbyNotableBlocks().isEmpty()) {
				Chat.info(source, "Detected " + ctx.nearbyNotableBlocks().size() + " nearby notable/structure blocks.");
			}
		});
	}

	private static void setModel(FabricClientCommandSource source, String input) {
		String model = input.strip().toLowerCase(Locale.ROOT);
		if (config().needsApiKey() || Set.of("chatgpt", "claude-code", "gemini", "neon").contains(model)) {
			setRoute(source, input);
			return;
		}
		if (SightbuildClient.isGenerating()) {
			Chat.error(source, "Wait for the current blueprint before switching models.");
			return;
		}
		if (!SightbuildConfig.isModelId(model)) {
			Chat.error(source, "Enter a model alias or model ID.");
			return;
		}
		if (BuildModels.providerOf(config().model) == BuildModels.Provider.CHATGPT) {
			config().chatGptModel = switch (model) {
				case "astra", "default" -> "gpt-6.3-astra";
				case "sol" -> "gpt-6.2-sol";
				default -> model;
			};
		} else {
			config().claudeCodeModel = "default".equals(model) ? "sonnet" : model;
		}
		SightbuildClient.saveConfig();
		Chat.info(source, "Selected model: " + modelLabel(config()) + ".");
	}

	private static List<String> modelSuggestions() {
		return switch (BuildModels.providerOf(config().model)) {
			case CHATGPT -> List.of("gpt-6.3-astra", "gpt-6.2-sol", "default");
			case CLAUDE_CODE -> List.of("sonnet", "opus", "haiku", "default");
			case ANTHROPIC, GEMINI -> BuildModels.ALIAS_ORDER;
		};
	}

	/** the provider, and for subscription routes the model chosen inside it. */
	static String modelLabel(SightbuildConfig settings) {
		String provider = BuildModels.displayName(settings.model);
		return settings.needsApiKey() ? provider : provider + " / " + settings.selectedModel();
	}

	private static void setRoute(FabricClientCommandSource source, String input) {
		if (SightbuildClient.isGenerating()) {
			Chat.error(source, "Wait for the current blueprint before switching providers or models.");
			return;
		}
		String model = BuildModels.resolve(input);
		if (model.isEmpty()) {
			Chat.error(source, "Give a model to switch to, for example /sightbuild model fable.");
			return;
		}
		config().model = model;
		SightbuildClient.saveConfig();
		String note = config().needsApiKey() && config().resolveKeyForModel().isEmpty()
				? " Add a key with " + keyCommand(model) + " before building." : "";
		Chat.info(source, "Selected model: " + modelLabel(config()) + "." + note);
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
	static String keyCommand(String model) {
		if (BuildModels.providerOf(model) == BuildModels.Provider.GEMINI) return "/sightbuild geminikey <key>";
		return "/sightbuild apikey <sk-ant-...>";
	}

	private static void setEffort(FabricClientCommandSource source, String input) {
		String level = input.trim().toLowerCase();
		if (!BuildModels.EFFORT_LEVELS.contains(level)) {
			Chat.error(source, "\"" + input + "\" isn't an effort level. Use one of " + String.join(", ", BuildModels.EFFORT_LEVELS) + ".");
			return;
		}
		config().effort = level;
		SightbuildClient.saveConfig();
		String geminiNote = "max".equals(level) && BuildModels.providerOf(config().model) == BuildModels.Provider.GEMINI
				? " Gemini tops out at xhigh, so it uses that." : "";
		Chat.info(source, "Effort set to " + level + " for every model." + geminiNote);
	}

	private static void showStatus(FabricClientCommandSource source) {
		String effort = config().effortLevel().isEmpty() ? "model default" : config().effortLevel();
		Chat.info(source, "Selected model: " + modelLabel(config()) + ", effort " + effort + ".");
		ActiveBlueprint bp = SightbuildClient.getActiveBlueprint();
		if (bp == null) {
			Chat.info(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo.");
			return;
		}
		ActiveBlueprint.Progress p = bp.computeProgress(source.getLevel());
		Chat.info(source, bp.name + ": " + p.placed() + "/" + p.total() + " placed, "
				+ p.remaining() + " remaining" + (p.wrong() > 0 ? " (" + p.wrong() + " to dig)" : ""));
		if (!bp.usageText.isBlank()) Chat.info(source, bp.designedBy + " used " + bp.usageText + ".");
		if (SightbuildClient.survivalBuilder().active()) Chat.info(source, "Survival auto-build is active. Look at the section to build and follow the green target.");
		Map<String, Integer> inv = ContextScanner.scanInventoryBlocks(source.getPlayer().getInventory());
		p.remainingByBlock().entrySet().stream().limit(8).forEach(e -> {
			int have = inv.getOrDefault(e.getKey(), 0);
			ChatFormatting color = have >= e.getValue() ? ChatFormatting.GREEN : ChatFormatting.YELLOW;
			Chat.detail(source, "  - " + e.getKey() + ": need " + e.getValue() + " (have " + have + ")", color);
		});
	}

	private static SightbuildConfig config() {
		return SightbuildClient.config();
	}

	private static void build(FabricClientCommandSource source) {
		ActiveBlueprint bp = SightbuildClient.getActiveBlueprint();
		if (bp == null) {
			Chat.error(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo first.");
		} else if (source.getPlayer().isCreative()) {
			CreativeBuilder.build(source, bp);
		} else {
			Chat.info(source, SightbuildClient.survivalBuilder().start(source.getClient(), bp));
		}
	}

	private static void loadDemo(FabricClientCommandSource source) {
		scan(source, ctx -> PlanLoader.load(source, ctx, DemoPlan.hut(ctx), "", null, config()));
	}

	/** scans the player's surroundings and continues on the game thread, unless the player left that world meanwhile. */
	private static void scan(FabricClientCommandSource source, Consumer<BuildContext> then) {
		Minecraft client = source.getClient();
		WeakReference<ClientLevel> origin = new WeakReference<>(client.level);
		ContextScanner.capture(client, config().scanRadius, false).whenComplete((ctx, error) -> client.execute(() -> {
			if (client.level == null || client.player == null || client.level != origin.get()) return;
			if (error != null) Chat.error(source, "Scan failed: " + error.getMessage());
			else then.accept(ctx);
		}));
	}
}
