package com.sightbuild.client.mixin;

import com.sightbuild.client.SightbuildClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla aborts block breaking on every tick the attack key is up, which would reset the builder's digging. */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
	@Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
	private void sightbuild$keepDigging(boolean leftClick, CallbackInfo ci) {
		if (!leftClick && SightbuildClient.isDigging()) ci.cancel();
	}
}
