/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package dev.lambdaurora.lambdynlights.api;

// Forge 1.20.1 only: the 1.x releases had the handler API in this package, and mods there (Radiant Gear) were built
// against it. Never on another target: LambDynamicLights' own API jar has the same package, and two jars with one
// package stop NeoForge from starting. New code uses toni.sodiumdynamiclights.api.
//? if forge {
/*public interface DynamicLightHandler<T> extends toni.sodiumdynamiclights.api.DynamicLightHandler<T> {
	static <T extends net.minecraft.world.entity.LivingEntity> DynamicLightHandler<T> makeHandler(
			java.util.function.Function<T, Integer> luminance, java.util.function.Function<T, Boolean> waterSensitive) {
		return wrap(toni.sodiumdynamiclights.api.DynamicLightHandler.makeHandler(luminance, waterSensitive));
	}

	static <T extends net.minecraft.world.entity.LivingEntity> DynamicLightHandler<T> makeLivingEntityHandler(DynamicLightHandler<T> handler) {
		return wrap(toni.sodiumdynamiclights.api.DynamicLightHandler.makeLivingEntityHandler(handler));
	}

	static <T extends net.minecraft.world.entity.monster.Creeper> DynamicLightHandler<T> makeCreeperEntityHandler(DynamicLightHandler<T> handler) {
		return wrap(toni.sodiumdynamiclights.api.DynamicLightHandler.makeCreeperEntityHandler(handler));
	}

	static <T> DynamicLightHandler<T> wrap(toni.sodiumdynamiclights.api.DynamicLightHandler<T> handler) {
		if (handler == null || handler instanceof DynamicLightHandler<T>) return (DynamicLightHandler<T>) handler;
		return new DynamicLightHandler<>() {
			@Override
			public int getLuminance(T lightSource) {
				return handler.getLuminance(lightSource);
			}

			@Override
			public boolean isWaterSensitive(T lightSource) {
				return handler.isWaterSensitive(lightSource);
			}
		};
	}
}
*///?}
