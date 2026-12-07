package toni.sodiumdynamiclights.mixin;

import toni.sodiumdynamiclights.DynamicLightSource;
import toni.sodiumdynamiclights.SodiumDynamicLights;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ticks the dynamic light of a ticking block entity on the client, right before the block entity's own tick. This is
 * the ticker object the level calls for each block entity, the same on every Minecraft version (the 1.x releases
 * injected into Level.tickBlockEntities, whose local variables differ per version).
 */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public abstract class BlockEntityTickMixin {
	@Shadow
	@Final
	private BlockEntity blockEntity;

	@Inject(method = "tick", at = @At("HEAD"))
	private void sodium_dynamic_lights$onTick(CallbackInfo ci) {
		var mod = SodiumDynamicLights.get();
		if (mod == null || this.blockEntity.isRemoved()) return;
		var level = this.blockEntity.getLevel();
		if (level != null && level.isClientSide() && mod.config.getBlockEntitiesLightSource().get())
			((DynamicLightSource) this.blockEntity).sdl$dynamicLightTick();
	}
}
