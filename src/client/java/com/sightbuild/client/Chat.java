package com.sightbuild.client;

import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/** Sightbuild's chat lines: tagged info, tagged errors, and plain indented detail. */
final class Chat {
	private Chat() {}

	static void info(FabricClientCommandSource source, String message) {
		source.sendFeedback(Component.literal("[Sightbuild] ").withStyle(ChatFormatting.AQUA)
				.append(Component.literal(message).withStyle(ChatFormatting.WHITE)));
	}

	static void error(FabricClientCommandSource source, String message) {
		source.sendError(Component.literal("[Sightbuild] " + message));
	}

	static void detail(FabricClientCommandSource source, String message, ChatFormatting color) {
		source.sendFeedback(Component.literal(message).withStyle(color));
	}
}
