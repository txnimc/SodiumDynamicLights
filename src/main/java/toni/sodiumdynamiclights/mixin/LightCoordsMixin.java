package toni.sodiumdynamiclights.mixin;

import toni.sodiumdynamiclights.SodiumDynamicLights;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Dynamic light in the light color vanilla works out for a block position: what block entity renderers, particles
 * and (without Sodium) chunk meshes use. The method moved twice, so there is one version of this class per era.
 */
//? if >=26.3 {
@Mixin(net.minecraft.util.LightCoordsUtil.class)
public abstract class LightCoordsMixin {
	@Inject(
			method = "getLightCoords(Lnet/minecraft/util/LightCoordsUtil$BrightnessGetter;Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)I",
			at = @At("TAIL"),
			cancellable = true
	)
	private static void sodium_dynamic_lights$onGetLightCoords(net.minecraft.util.LightCoordsUtil.BrightnessGetter getter, net.minecraft.world.level.BlockAndLightGetter level, BlockState state, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
		SodiumDynamicLights.onGetLightColor(level, pos, cir);
	}
}
//?} else if >=26.1 {
/*@Mixin(net.minecraft.client.renderer.LevelRenderer.class)
public abstract class LightCoordsMixin {
	@Inject(
			method = "getLightCoords(Lnet/minecraft/client/renderer/LevelRenderer$BrightnessGetter;Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)I",
			at = @At("TAIL"),
			cancellable = true
	)
	private static void sodium_dynamic_lights$onGetLightCoords(net.minecraft.client.renderer.LevelRenderer.BrightnessGetter getter, net.minecraft.world.level.BlockAndLightGetter level, BlockState state, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
		SodiumDynamicLights.onGetLightColor(level, pos, cir);
	}
}
*///?} else {
/*@Mixin(net.minecraft.client.renderer.LevelRenderer.class)
public abstract class LightCoordsMixin {
	@Inject(
			method = "getLightColor(Lnet/minecraft/world/level/BlockAndTintGetter;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)I",
			at = @At("TAIL"),
			cancellable = true
	)
	private static void sodium_dynamic_lights$onGetLightColor(net.minecraft.world.level.BlockAndTintGetter level, BlockState state, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
		SodiumDynamicLights.onGetLightColor(level, pos, cir);
	}
}
*///?}
