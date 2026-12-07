package toni.sodiumdynamiclights.mixin.client;

import toni.sodiumdynamiclights.playtest.Playtest;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Client tick and frame hooks without any loader API. Today they only drive the dev playtest director, which does
 * nothing unless the game was started by dev/playtest/playtest.py; add your own client tick logic here too.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void sodium_dynamic_lights$tick(CallbackInfo ci) {
        if (Playtest.ACTIVE) Playtest.onTick((Minecraft) (Object) this);
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void sodium_dynamic_lights$frame(boolean advanceGameTime, CallbackInfo ci) {
        if (Playtest.ACTIVE) Playtest.onFrame((Minecraft) (Object) this);
    }
}
