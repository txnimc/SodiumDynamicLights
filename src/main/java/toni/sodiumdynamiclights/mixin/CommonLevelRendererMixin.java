/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights.mixin;

// Minecraft before 26.3: the level renderer marks sections for a rebuild and draws the level.
// From 26.3 on that is the level extractor (the second class here).
//? if <26.3 {
/*import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.accessor.WorldRendererAccessor;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LevelRenderer.class, priority = 900)
public abstract class CommonLevelRendererMixin implements WorldRendererAccessor {
	@Invoker("setSectionDirty")
	@Override
	public abstract void sodium_dynamic_lights$scheduleChunkRebuild(int x, int y, int z, boolean important);

	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void sodium_dynamic_lights$updateAll(CallbackInfo ci) {
		var mod = SodiumDynamicLights.get();
		if (mod != null) mod.updateAll((LevelRenderer) (Object) this);
	}
}
*///?} else {
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.accessor.WorldRendererAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LevelExtractor.class, priority = 900)
public abstract class CommonLevelRendererMixin implements WorldRendererAccessor {
	@Invoker("setSectionDirty")
	@Override
	public abstract void sodium_dynamic_lights$scheduleChunkRebuild(int x, int y, int z, boolean important);

	@Inject(method = "extract", at = @At("HEAD"))
	private void sodium_dynamic_lights$updateAll(CallbackInfo ci) {
		var mod = SodiumDynamicLights.get();
		if (mod != null) mod.updateAll(Minecraft.getInstance().levelRenderer);
	}
}
//?}
