/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights.api;

import net.minecraft.util.Mth;
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.accessor.DynamicLightHandlerHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos; 
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jetbrains.annotations.Nullable;

/**
 * @author LambdAurora
 * @version 2.3.0
 * @since 1.1.0
 */
public final class DynamicLightHandlers {
	private DynamicLightHandlers() {
		throw new UnsupportedOperationException("DynamicLightHandlers only contains static definitions.");
	}

	/**
	 * Registers the default handlers.
	 */
	public static void registerDefaultHandlers() {
		registerDynamicLightHandler(EntityTypes.BLAZE, DynamicLightHandler.makeHandler(blaze -> 10, blaze -> true));
		registerDynamicLightHandler(EntityTypes.CREEPER, DynamicLightHandler.makeCreeperEntityHandler(null));
		registerDynamicLightHandler(EntityTypes.ENDERMAN, entity -> {
			int luminance = 0;
			if (entity.getCarriedBlock() != null)
				luminance = entity.getCarriedBlock().getLightEmission();
			return luminance;
		});
		registerDynamicLightHandler(EntityTypes.ITEM,
				entity -> SodiumDynamicLights.getLuminanceFromItemStack(entity.getItem(), entity.isUnderWater()));
		registerDynamicLightHandler(EntityTypes.ITEM_FRAME, entity -> {
			var world = entity.level();
			return SodiumDynamicLights.getLuminanceFromItemStack(entity.getItem(), !world.getFluidState(entity.blockPosition()).isEmpty());
		});
		//? if >=1.17 {
		registerDynamicLightHandler(EntityTypes.GLOW_ITEM_FRAME, entity -> {
			var world = entity.level();
			return Math.max(14, SodiumDynamicLights.getLuminanceFromItemStack(entity.getItem(),
					!world.getFluidState(entity.blockPosition()).isEmpty()));
		});
		//?}
		registerDynamicLightHandler(EntityTypes.MAGMA_CUBE, entity -> (entity.squish > 0.6) ? 11 : 8);
		registerDynamicLightHandler(EntityTypes.SPECTRAL_ARROW, entity -> 8);
		//? if >=1.17 {
		registerDynamicLightHandler(EntityTypes.GLOW_SQUID,
				entity -> (int) Mth.clampedLerp(0.f, 12.f, 1.f - entity.getDarkTicksRemaining() / 10.f)
		);
		//?}
	}

	/**
	 * Registers an entity dynamic light handler.
	 *
	 * @param type the entity type
	 * @param handler the dynamic light handler
	 * @param <T> the type of the entity
	 */
	@SuppressWarnings("unchecked")
	public static <T extends Entity> void registerDynamicLightHandler(EntityType<T> type, DynamicLightHandler<T> handler) {
		register((DynamicLightHandlerHolder<T>) type, handler);
	}

	/**
	 * Registers a block entity dynamic light handler.
	 *
	 * @param type the block entity type
	 * @param handler the dynamic light handler
	 * @param <T> the type of the block entity
	 */
	@SuppressWarnings("unchecked")
	public static <T extends BlockEntity> void registerDynamicLightHandler(BlockEntityType<T> type, DynamicLightHandler<T> handler) {
		register((DynamicLightHandlerHolder<T>) type, handler);
	}

	private static <T> void register(DynamicLightHandlerHolder<T> holder, DynamicLightHandler<T> handler) {
		var registeredHandler = holder.sodium_dynamic_lights$getDynamicLightHandler();
		if (registeredHandler != null) {
			DynamicLightHandler<T> newHandler = entity -> Math.max(registeredHandler.getLuminance(entity), handler.getLuminance(entity));
			holder.sodium_dynamic_lights$setDynamicLightHandler(newHandler);
		} else {
			holder.sodium_dynamic_lights$setDynamicLightHandler(handler);
		}
	}

	/**
	 * Returns the registered dynamic light handler of the specified entity.
	 *
	 * @param type the entity type
	 * @param <T> the type of the entity
	 * @return the registered dynamic light handler
	 */
	public static <T extends Entity> @Nullable DynamicLightHandler<T> getDynamicLightHandler(EntityType<T> type) {
		return DynamicLightHandlerHolder.cast(type).sodium_dynamic_lights$getDynamicLightHandler();
	}

	/**
	 * Returns the registered dynamic light handler of the specified block entity.
	 *
	 * @param type the block entity type
	 * @param <T> the type of the block entity
	 * @return the registered dynamic light handler
	 */
	public static <T extends BlockEntity> @Nullable DynamicLightHandler<T> getDynamicLightHandler(BlockEntityType<T> type) {
		return DynamicLightHandlerHolder.cast(type).sodium_dynamic_lights$getDynamicLightHandler();
	}

	/**
	 * Returns whether the given entity can light up.
	 *
	 * @param entity the entity
	 * @param <T> the type of the entity
	 * @return {@code true} if the entity can light up, otherwise {@code false}
	 */
	public static <T extends Entity> boolean canLightUp(T entity) {
		if (entity == Minecraft.getInstance().player && !SodiumDynamicLights.get().config.getSelfLightSource().get())
			return false;

		var setting = DynamicLightHandlerHolder.cast(entity.getType()).sodium_dynamic_lights$getSetting();
		return !setting;
	}

	/**
	 * Returns whether the given block entity can light up.
	 *
	 * @param entity the entity
	 * @param <T> the type of the block entity
	 * @return {@code true} if the block entity can light up, otherwise {@code false}
	 */
	public static <T extends BlockEntity> boolean canLightUp(T entity) {
		var setting = DynamicLightHandlerHolder.cast(entity.getType()).sodium_dynamic_lights$getSetting();
		return !setting;
	}

	/**
	 * Returns the luminance from an entity.
	 *
	 * @param entity the entity
	 * @param <T> the type of the entity
	 * @return the luminance
	 */
	@SuppressWarnings("unchecked")
	public static <T extends Entity> int getLuminanceFrom(T entity) {
		// players count like held items, not like other entities: what lights them up is something another mod lets them wear
		if (!(entity instanceof Player) && !SodiumDynamicLights.get().config.getEntitiesLightSource().get())
			return 0;
		if (entity == Minecraft.getInstance().player && !SodiumDynamicLights.get().config.getSelfLightSource().get())
			return 0;
		if (!canLightUp(entity))
			return 0;
		// lights from dynamiclights/entity files (the LambDynamicLights 4 format): the brightest wins
		int fromFiles = DataEntityLights.getLuminance(entity);
		var handler = (DynamicLightHandler<T>) getDynamicLightHandler(entity.getType());
		if (handler == null)
			return fromFiles;
		if (handler.isWaterSensitive(entity)
				&& !entity.level().getFluidState(BlockPos.containing(entity.getX(), entity.getEyeY(), entity.getZ())).isEmpty())
			return fromFiles;
		return Math.max(fromFiles, handler.getLuminance(entity));
	}

	/**
	 * Returns the luminance from a block entity.
	 *
	 * @param entity the block entity
	 * @param <T> the type of the block entity
	 * @return the luminance
	 */
	@SuppressWarnings("unchecked")
	public static <T extends BlockEntity> int getLuminanceFrom(T entity) {
		if (!SodiumDynamicLights.get().config.getBlockEntitiesLightSource().get())
			return 0;
		DynamicLightHandler<T> handler = (DynamicLightHandler<T>) getDynamicLightHandler(entity.getType());
		if (handler == null)
			return 0;
		if (!canLightUp(entity))
			return 0;
		if (handler.isWaterSensitive(entity) && entity.getLevel() != null && !entity.getLevel().getFluidState(entity.getBlockPos()).isEmpty())
			return 0;
		return handler.getLuminance(entity);
	}
}
