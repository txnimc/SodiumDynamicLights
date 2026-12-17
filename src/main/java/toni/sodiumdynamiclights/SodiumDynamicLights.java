/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights;

import toni.sodiumdynamiclights.accessor.WorldRendererAccessor;
import toni.sodiumdynamiclights.platform.Platform;
import toni.sodiumdynamiclights.api.DynamicLightHandlers;
import toni.sodiumdynamiclights.api.item.ItemLightSources;

import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;

/**
 * Represents the SodiumDynamicLights mod.
 * <p>
 * The static part is the common entry every loader calls first ({@link #init}, also on a dedicated server, where
 * nothing else of this class is used). The instance is the client side: made by {@link SodiumDynamicLightsClient}.
 *
 * @author LambdAurora
 * @version 2.3.2
 * @since 1.0.0
 */
public class SodiumDynamicLights {
	public static final String MOD_ID = "sodium_dynamic_lights";
	public static final String NAME = "Sodium Dynamic Lights";
	public static final Logger LOG = LoggerFactory.getLogger(NAME);

	public static final String NAMESPACE = MOD_ID;
	private static final double MAX_RADIUS = 7.75;
	private static final double MAX_RADIUS_SQUARED = MAX_RADIUS * MAX_RADIUS;
	private static SodiumDynamicLights INSTANCE;
	/**
	 * LambDynamicLights itself is installed: it does the lighting, and this mod stays out of its way (the mode reads
	 * as off, see {@link DynamicLightsConfig#getDynamicLightsMode()}), so nothing is lit twice.
	 */
	public static boolean steppedAside;
	public final Logger logger = LoggerFactory.getLogger(NAMESPACE);
	public final DynamicLightsConfig config = new DynamicLightsConfig();
	private final Set<DynamicLightSource> dynamicLightSources = new HashSet<>();
	private final ReentrantReadWriteLock lightSourcesLock = new ReentrantReadWriteLock();
	/**
	 * The light sources as an array, replaced whenever the set changes. Read without a lock by the light lookups, which
	 * Sodium's meshing threads call for every vertex: taking the lock there made chunk rebuilds stutter.
	 */
	private volatile DynamicLightSource[] lightSourcesSnapshot = new DynamicLightSource[0];
	private long lastUpdate = System.currentTimeMillis();
	private int lastUpdateCount = 0;

	/** Common entry: every loader's entry class calls this first, on the client and on a dedicated server. */
	public static void init(Platform platform) {
		Platform.set(platform);
		LOG.info("{} loaded on {}", NAME, platform.loader());
	}

	public static Identifier id(String namespace, String path) {
		//? if >=1.21 {
		return Identifier.fromNamespaceAndPath(namespace, path);
		//?} else {
		/*return new Identifier(namespace, path);
		*///?}
	}

	/** Client start (called once by SodiumDynamicLightsClient). */
	public void onInitializeClient() {
		INSTANCE = this;
		this.log("Initializing SodiumDynamicLights...");
		steppedAside = Platform.get().isModLoaded("lambdynlights");
		if (steppedAside) LOG.info("LambDynamicLights is installed: it does the dynamic lighting, {} stays off", NAME);
		DynamicLightsConfig.load();
		DynamicLightHandlers.registerDefaultHandlers();
	}

	/** The light color vanilla worked out for a position, with the dynamic light added (mixin LightCoordsMixin). */
	public static void onGetLightColor(net.minecraft.world.level.BlockGetter level, BlockPos pos, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Integer> cir) {
		var mod = INSTANCE;
		if (mod == null || !mod.config.getDynamicLightsMode().isEnabled() || mod.lightSourcesSnapshot.length == 0) return;
		//? if >=1.21.2 {
		boolean solid = level.getBlockState(pos).isSolidRender();
		//?} else {
		/*boolean solid = level.getBlockState(pos).isSolidRender(level, pos);
		*///?}
		if (!solid) cir.setReturnValue(mod.getLightmapWithDynamicLight(pos, cir.getReturnValue()));
	}

	/** Client resources were (re)loaded: reads the item light sources (mixin ReloadableResourceManagerMixin). */
	public static void onResourceReload(net.minecraft.server.packs.resources.ResourceManager manager) {
		// stepped aside: LambDynamicLights reads these files itself
		if (INSTANCE == null || steppedAside) return;
		ItemLightSources.load(manager);
		toni.sodiumdynamiclights.api.DataEntityLights.load(manager);
	}

	/**
	 * Updates all light sources.
	 *
	 * @param renderer the renderer
	 */
	public void updateAll(@NotNull LevelRenderer renderer) {
		if (!this.config.getDynamicLightsMode().isEnabled())
			return;

		long now = System.currentTimeMillis();
		if (now >= this.lastUpdate + 50) {
			this.lastUpdate = now;
			this.lastUpdateCount = 0;

			this.lightSourcesLock.readLock().lock();
			for (var lightSource : this.dynamicLightSources) {
				if (lightSource.sodium_dynamic_lights$updateDynamicLight(renderer)) this.lastUpdateCount++;
			}
			this.lightSourcesLock.readLock().unlock();
		}
	}

	/**
	 * Returns the last number of dynamic light source updates.
	 *
	 * @return the last number of dynamic light source updates
	 */
	public int getLastUpdateCount() {
		return this.lastUpdateCount;
	}

	/**
	 * Returns the lightmap with combined light levels.
	 *
	 * @param pos the position
	 * @param lightmap the vanilla lightmap coordinates
	 * @return the modified lightmap coordinates
	 */
	public int getLightmapWithDynamicLight(@NotNull BlockPos pos, int lightmap) {
		return this.getLightmapWithDynamicLight(this.getDynamicLightLevel(pos), lightmap);
	}

	/**
	 * Returns the lightmap with combined light levels.
	 *
	 * @param entity the entity
	 * @param lightmap the vanilla lightmap coordinates
	 * @return the modified lightmap coordinates
	 */
	public int getLightmapWithDynamicLight(@NotNull Entity entity, int lightmap) {
		int posLightLevel = (int) this.getDynamicLightLevel(entity.getOnPos());
		int entityLuminance = ((DynamicLightSource) entity).sdl$getLuminance();

		return this.getLightmapWithDynamicLight(Math.max(posLightLevel, entityLuminance), lightmap);
	}

	/**
	 * Returns the lightmap with combined light levels.
	 *
	 * @param dynamicLightLevel the dynamic light level
	 * @param lightmap the vanilla lightmap coordinates
	 * @return the modified lightmap coordinates
	 */
	public int getLightmapWithDynamicLight(double dynamicLightLevel, int lightmap) {
		if (dynamicLightLevel > 0) {
			// lightmap is (skyLevel << 20 | blockLevel << 4)

			// Get vanilla block light level.
			int blockLevel = (lightmap & 0xFFFF) >> 4;
			if (dynamicLightLevel > blockLevel) {
				// Equivalent to a << 4 bitshift with a little quirk: this one ensure more precision (more decimals are saved).
				int luminance = (int) (dynamicLightLevel * 16.0);
				lightmap &= 0xfff00000;
				lightmap |= luminance & 0x000fffff;
			}
		}

		return lightmap;
	}

	/**
	 * Returns the dynamic light level at the specified position.
	 *
	 * @param pos the position
	 * @return the dynamic light level at the specified position
	 */
	public double getDynamicLightLevel(@NotNull BlockPos pos) {
		double result = 0;
		for (var lightSource : this.lightSourcesSnapshot) {
			result = maxDynamicLightLevel(pos, lightSource, result);
		}

		return Math.clamp(result, 0, 15);
	}

	/**
	 * Returns the dynamic light level generated by the light source at the specified position.
	 *
	 * @param pos the position
	 * @param lightSource the light source
	 * @param currentLightLevel the current surrounding dynamic light level
	 * @return the dynamic light level at the specified position
	 */
	public static double maxDynamicLightLevel(@NotNull BlockPos pos, @NotNull DynamicLightSource lightSource, double currentLightLevel) {
		int luminance = lightSource.sdl$getLuminance();
		if (luminance > 0) {
			// Can't use Entity#squaredDistanceTo because of eye Y coordinate.
			double dx = pos.getX() - lightSource.sdl$getDynamicLightX() + 0.5;
			double dy = pos.getY() - lightSource.sdl$getDynamicLightY() + 0.5;
			double dz = pos.getZ() - lightSource.sdl$getDynamicLightZ() + 0.5;

			double distanceSquared = dx * dx + dy * dy + dz * dz;
			// 7.75 because else we would have to update more chunks and that's not a good idea.
			// 15 (max range for blocks) would be too much and a bit cheaty.
			if (distanceSquared <= MAX_RADIUS_SQUARED) {
				double multiplier = 1.0 - Math.sqrt(distanceSquared) / MAX_RADIUS;
				double lightLevel = multiplier * (double) luminance;
				if (lightLevel > currentLightLevel) {
					return lightLevel;
				}
			}
		}
		return currentLightLevel;
	}

	/**
	 * Adds the light source to the tracked light sources.
	 *
	 * @param lightSource the light source to add
	 */
	public void addLightSource(@NotNull DynamicLightSource lightSource) {
		if (!lightSource.sdl$getDynamicLightLevel().isClientSide())
			return;
		if (!this.config.getDynamicLightsMode().isEnabled())
			return;
		if (this.containsLightSource(lightSource))
			return;
		this.lightSourcesLock.writeLock().lock();
		this.dynamicLightSources.add(lightSource);
		this.lightSourcesSnapshot = this.dynamicLightSources.toArray(new DynamicLightSource[0]);
		this.lightSourcesLock.writeLock().unlock();
	}

	/**
	 * Returns whether the light source is tracked or not.
	 *
	 * @param lightSource the light source to check
	 * @return {@code true} if the light source is tracked, else {@code false}
	 */
	public boolean containsLightSource(@NotNull DynamicLightSource lightSource) {
		if (!lightSource.sdl$getDynamicLightLevel().isClientSide())
			return false;

		boolean result;
		this.lightSourcesLock.readLock().lock();
		result = this.dynamicLightSources.contains(lightSource);
		this.lightSourcesLock.readLock().unlock();
		return result;
	}

	/**
	 * Returns the number of dynamic light sources that currently emit lights.
	 *
	 * @return the number of dynamic light sources emitting light
	 */
	public int getLightSourcesCount() {
		int result;

		this.lightSourcesLock.readLock().lock();
		result = this.dynamicLightSources.size();
		this.lightSourcesLock.readLock().unlock();

		return result;
	}

	/**
	 * Removes the light source from the tracked light sources.
	 *
	 * @param lightSource the light source to remove
	 */
	public void removeLightSource(@NotNull DynamicLightSource lightSource) {
		this.lightSourcesLock.writeLock().lock();

		var dynamicLightSources = this.dynamicLightSources.iterator();
		DynamicLightSource it;
		while (dynamicLightSources.hasNext()) {
			it = dynamicLightSources.next();
			if (it.equals(lightSource)) {
				dynamicLightSources.remove();
				lightSource.sodium_dynamic_lights$scheduleTrackedChunksRebuild(Minecraft.getInstance().levelRenderer);
				break;
			}
		}

		this.lightSourcesSnapshot = this.dynamicLightSources.toArray(new DynamicLightSource[0]);
		this.lightSourcesLock.writeLock().unlock();
	}

	/**
	 * Clears light sources.
	 */
	public void clearLightSources() {
		this.lightSourcesLock.writeLock().lock();

		var dynamicLightSources = this.dynamicLightSources.iterator();
		DynamicLightSource it;
		while (dynamicLightSources.hasNext()) {
			it = dynamicLightSources.next();
			dynamicLightSources.remove();
			if (it.sdl$getLuminance() > 0)
				it.sdl$resetDynamicLight();
			it.sodium_dynamic_lights$scheduleTrackedChunksRebuild(Minecraft.getInstance().levelRenderer);
		}

		this.lightSourcesSnapshot = this.dynamicLightSources.toArray(new DynamicLightSource[0]);
		this.lightSourcesLock.writeLock().unlock();
	}

	/**
	 * Removes light sources if the filter matches.
	 *
	 * @param filter the removal filter
	 */
	public void removeLightSources(@NotNull Predicate<DynamicLightSource> filter) {
		this.lightSourcesLock.writeLock().lock();

		var dynamicLightSources = this.dynamicLightSources.iterator();
		DynamicLightSource it;
		while (dynamicLightSources.hasNext()) {
			it = dynamicLightSources.next();
			if (filter.test(it)) {
				dynamicLightSources.remove();
				if (it.sdl$getLuminance() > 0)
					it.sdl$resetDynamicLight();
				it.sodium_dynamic_lights$scheduleTrackedChunksRebuild(Minecraft.getInstance().levelRenderer);
				break;
			}
		}

		this.lightSourcesSnapshot = this.dynamicLightSources.toArray(new DynamicLightSource[0]);
		this.lightSourcesLock.writeLock().unlock();
	}

	/**
	 * Removes entities light source from tracked light sources.
	 */
	public void removeEntitiesLightSource() {
		this.removeLightSources(lightSource -> (lightSource instanceof Entity && !(lightSource instanceof Player)));
	}

	/**
	 * Removes Creeper light sources from tracked light sources.
	 */
	public void removeCreeperLightSources() {
		this.removeLightSources(entity -> entity instanceof Creeper);
	}

	/**
	 * Removes TNT light sources from tracked light sources.
	 */
	public void removeTntLightSources() {
		this.removeLightSources(entity -> entity instanceof PrimedTnt);
	}

	/**
	 * Removes block entities light source from tracked light sources.
	 */
	public void removeBlockEntitiesLightSource() {
		this.removeLightSources(lightSource -> lightSource instanceof BlockEntity);
	}

	/**
	 * Prints a message to the terminal.
	 *
	 * @param info the message to print
	 */
	public void log(String info) {
		this.logger.info("[LambDynLights] " + info);
	}

	/**
	 * Prints a warning message to the terminal.
	 *
	 * @param info the message to print
	 */
	public void warn(String info) {
		this.logger.warn("[LambDynLights] " + info);
	}

	/**
	 * Schedules a chunk rebuild at the specified chunk position.
	 *
	 * @param renderer the renderer
	 * @param chunkPos the chunk position
	 */
	public static void scheduleChunkRebuild(@NotNull LevelRenderer renderer, @NotNull BlockPos chunkPos) {
		scheduleChunkRebuild(renderer, chunkPos.getX(), chunkPos.getY(), chunkPos.getZ());
	}

	/**
	 * Schedules a chunk rebuild at the specified chunk position.
	 *
	 * @param renderer the renderer
	 * @param chunkPos the packed chunk position
	 */
	public static void scheduleChunkRebuild(@NotNull LevelRenderer renderer, long chunkPos) {
		scheduleChunkRebuild(renderer, BlockPos.getX(chunkPos), BlockPos.getY(chunkPos), BlockPos.getZ(chunkPos));
	}

	public static void scheduleChunkRebuild(@NotNull LevelRenderer renderer, int x, int y, int z) {
		if (Minecraft.getInstance().level != null) {
			//? if >=26.3 {
			((WorldRendererAccessor) Minecraft.getInstance().levelExtractor).sodium_dynamic_lights$scheduleChunkRebuild(x, y, z, false);
			//?} else {
			/*((WorldRendererAccessor) renderer).sodium_dynamic_lights$scheduleChunkRebuild(x, y, z, false);
			*///?}
		}
	}

	/**
	 * Updates the tracked chunk sets.
	 *
	 * @param chunkPos the packed chunk position
	 * @param old the set of old chunk coordinates to remove this chunk from it
	 * @param newPos the set of new chunk coordinates to add this chunk to it
	 */
	public static void updateTrackedChunks(@NotNull BlockPos chunkPos, @Nullable LongOpenHashSet old, @Nullable LongOpenHashSet newPos) {
		if (old != null || newPos != null) {
			long pos = chunkPos.asLong();
			if (old != null)
				old.remove(pos);
			if (newPos != null)
				newPos.add(pos);
		}
	}

	/**
	 * Updates the dynamic lights tracking.
	 *
	 * @param lightSource the light source
	 */
	public static void updateTracking(@NotNull DynamicLightSource lightSource) {
		boolean enabled = lightSource.sdl$isDynamicLightEnabled();
		int luminance = lightSource.sdl$getLuminance();

		if (!enabled && luminance > 0) {
			lightSource.sdl$setDynamicLightEnabled(true);
		} else if (enabled && luminance < 1) {
			lightSource.sdl$setDynamicLightEnabled(false);
		}
	}

	private static boolean isEyeSubmergedInFluid(LivingEntity entity) {
		if (!SodiumDynamicLights.get().config.getWaterSensitiveCheck().get()) {
			return false;
		}

		var eyePos = BlockPos.containing(entity.getX(), entity.getEyeY(), entity.getZ());
		return !entity.level().getFluidState(eyePos).isEmpty();
	}

	public static int getLivingEntityLuminanceFromItems(LivingEntity entity) {
		boolean submergedInFluid = isEyeSubmergedInFluid(entity);
		int luminance = 0;

		for (var equipmentSlot : EquipmentSlot.values()) {
			var equipped = entity.getItemBySlot(equipmentSlot);
			if (!equipped.isEmpty())
				luminance = Math.max(luminance, SodiumDynamicLights.getLuminanceFromItemStack(equipped, submergedInFluid));
		}



		return luminance;
	}

	/**
	 * Returns the luminance from an item stack.
	 *
	 * @param stack the item stack
	 * @param submergedInWater {@code true} if the stack is submerged in water, else {@code false}
	 * @return the luminance of the item
	 */
	public static int getLuminanceFromItemStack(@NotNull ItemStack stack, boolean submergedInWater) {
		return ItemLightSources.getLuminance(stack, submergedInWater);
	}

	/**
	 * Returns the SodiumDynamicLights mod instance.
	 *
	 * @return the mod instance
	 */
	public static SodiumDynamicLights get() {
		return INSTANCE;
	}
}
