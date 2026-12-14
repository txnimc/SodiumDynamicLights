/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package dev.lambdaurora.lambdynlights.api;

// Forge 1.20.1 only, see DynamicLightHandler: passes everything on to toni.sodiumdynamiclights.api.
//? if forge {
/*import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

public final class DynamicLightHandlers {
	private DynamicLightHandlers() {
	}

	public static <T extends Entity> void registerDynamicLightHandler(EntityType<T> type, DynamicLightHandler<T> handler) {
		toni.sodiumdynamiclights.api.DynamicLightHandlers.registerDynamicLightHandler(type, handler);
	}

	public static <T extends BlockEntity> void registerDynamicLightHandler(BlockEntityType<T> type, DynamicLightHandler<T> handler) {
		toni.sodiumdynamiclights.api.DynamicLightHandlers.registerDynamicLightHandler(type, handler);
	}

	public static <T extends Entity> DynamicLightHandler<T> getDynamicLightHandler(EntityType<T> type) {
		return DynamicLightHandler.wrap(toni.sodiumdynamiclights.api.DynamicLightHandlers.getDynamicLightHandler(type));
	}

	public static <T extends BlockEntity> DynamicLightHandler<T> getDynamicLightHandler(BlockEntityType<T> type) {
		return DynamicLightHandler.wrap(toni.sodiumdynamiclights.api.DynamicLightHandlers.getDynamicLightHandler(type));
	}

	public static <T extends Entity> boolean canLightUp(T entity) {
		return toni.sodiumdynamiclights.api.DynamicLightHandlers.canLightUp(entity);
	}

	public static <T extends BlockEntity> boolean canLightUp(T entity) {
		return toni.sodiumdynamiclights.api.DynamicLightHandlers.canLightUp(entity);
	}

	public static <T extends Entity> int getLuminanceFrom(T entity) {
		return toni.sodiumdynamiclights.api.DynamicLightHandlers.getLuminanceFrom(entity);
	}

	public static <T extends BlockEntity> int getLuminanceFrom(T entity) {
		return toni.sodiumdynamiclights.api.DynamicLightHandlers.getLuminanceFrom(entity);
	}
}
*///?}
