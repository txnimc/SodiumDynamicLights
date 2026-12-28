package toni.sodiumdynamiclights.mixin;

import toni.sodiumdynamiclights.SodiumDynamicLights;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ReloadInstance;
//? if >=1.17 {
import net.minecraft.server.packs.resources.ReloadableResourceManager;
//?} else {
/*import net.minecraft.server.packs.resources.SimpleReloadableResourceManager;
*///?}
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Unit;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Reads the item light sources (assets/&lt;namespace&gt;/dynamiclights/item/*.json) after every client resource
 * reload, on every loader and version without a loader API. Not a reload listener: NeoForge (1.21.4 and up) refuses
 * to start when the vanilla listener list holds one it has no name for.
 */
//? if >=1.17 {
@Mixin(ReloadableResourceManager.class)
//?} else {
/*@Mixin(SimpleReloadableResourceManager.class)
*///?}
public abstract class ReloadableResourceManagerMixin {
	@Shadow
	@Final
	private PackType type;

	//? if >=1.17 {
	@Inject(method = "createReload", at = @At("RETURN"))
	//?} else {
	/*@Inject(method = "createFullReload", at = @At("RETURN"))
	*///?}
	private void sodium_dynamic_lights$afterReload(Executor backgroundExecutor, Executor mainThreadExecutor, CompletableFuture<Unit> initialTask, List<PackResources> packs, CallbackInfoReturnable<ReloadInstance> cir) {
		if (this.type != PackType.CLIENT_RESOURCES) return;
		ResourceManager manager = (ResourceManager) (Object) this;
		cir.getReturnValue().done().thenRunAsync(() -> SodiumDynamicLights.onResourceReload(manager), mainThreadExecutor);
	}
}
