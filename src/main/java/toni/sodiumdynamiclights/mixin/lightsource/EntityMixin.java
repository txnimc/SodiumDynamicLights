/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights.mixin.lightsource;

import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import toni.sodiumdynamiclights.DynamicLightSource;
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.api.DynamicLightHandlers;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public abstract class EntityMixin implements DynamicLightSource {
	@Shadow
	public Level level;

	@Shadow
	public abstract double getX();

	@Shadow
	public abstract double getEyeY();

	@Shadow
	public abstract double getZ();

	@Shadow
	public abstract double getY();

	@Shadow
	public abstract boolean isOnFire();

	@Shadow
	public abstract EntityType<?> getType();

	//? if >=1.17 {
	@Shadow
	public abstract BlockPos getOnPos();
	//?} else {
	/*@Shadow
	protected abstract BlockPos getOnPos();
	*///?}

	//? if >=1.17 {
	@Shadow
	public abstract boolean isRemoved();
	//?} else {
	/*@Shadow
	public boolean removed;
	*///?}

	//? if >=1.17 {
	@Shadow
	public abstract ChunkPos chunkPosition();
	//?} else {
	/*@Shadow
	public abstract BlockPos blockPosition();
	*///?}

	@Unique
	protected int sodium_dynamic_lights$luminance = 0;
	@Unique
	private int sodium_dynamic_lights$lastLuminance = 0;
	@Unique
	private long sodium_dynamic_lights$lastUpdate = 0;
	@Unique
	private double sodium_dynamic_lights$prevX;
	@Unique
	private double sodium_dynamic_lights$prevY;
	@Unique
	private double sodium_dynamic_lights$prevZ;
	@Unique
	private LongOpenHashSet sodium_dynamic_lights$trackedLitChunkPos = new LongOpenHashSet();

	@Inject(method = "tick", at = @At("TAIL"))
	public void onTick(CallbackInfo ci) {
		// We do not want to update the entity on the server.
		if (this.level.isClientSide()) {
			if (this.isRemoved()) {
				this.sdl$setDynamicLightEnabled(false);
			} else {
				this.sdl$dynamicLightTick();
				if ((!SodiumDynamicLights.get().config.getEntitiesLightSource().get() && this.getType() != net.minecraft.world.entity.EntityTypes.PLAYER)
						|| !DynamicLightHandlers.canLightUp((Entity) (Object) this))
					this.sodium_dynamic_lights$luminance = 0;
				SodiumDynamicLights.updateTracking(this);
			}
		}
	}

	//? if >=1.17 {
	@Inject(method = "remove", at = @At("TAIL"))
	//?} else {
	/*@Inject(method = "remove()V", at = @At("TAIL"))
	*///?}
	public void onRemove(CallbackInfo ci) {
		if (this.level.isClientSide())
			this.sdl$setDynamicLightEnabled(false);
	}

	@Override
	public double sdl$getDynamicLightX() {
		return this.getX();
	}

	@Override
	public double sdl$getDynamicLightY() {
		return this.getEyeY();
	}

	@Override
	public double sdl$getDynamicLightZ() {
		return this.getZ();
	}

	@Override
	public Level sdl$getDynamicLightLevel() {
		return this.level;
	}

	@Override
	public void sdl$resetDynamicLight() {
		this.sodium_dynamic_lights$lastLuminance = 0;
	}

	@Override
	public boolean sdl$shouldUpdateDynamicLight() {
		var mode = SodiumDynamicLights.get().config.getDynamicLightsMode();
		if (!mode.isEnabled())
			return false;
		if (mode.hasDelay()) {
			long currentTime = System.currentTimeMillis();
			if (currentTime < this.sodium_dynamic_lights$lastUpdate + mode.getDelay()) {
				return false;
			}

			this.sodium_dynamic_lights$lastUpdate = currentTime;
		}
		return true;
	}

	@Override
	public void sdl$dynamicLightTick() {
		this.sodium_dynamic_lights$luminance = this.isOnFire() ? 15 : 0;

		int luminance = DynamicLightHandlers.getLuminanceFrom((Entity) (Object) this);
		if (luminance > this.sodium_dynamic_lights$luminance)
			this.sodium_dynamic_lights$luminance = luminance;
	}

	@Override
	public int sdl$getLuminance() {
		return this.sodium_dynamic_lights$luminance;
	}

	@Override
	public boolean sodium_dynamic_lights$updateDynamicLight(@NotNull LevelRenderer renderer) {
		if (!this.sdl$shouldUpdateDynamicLight())
			return false;
		double deltaX = this.getX() - this.sodium_dynamic_lights$prevX;
		double deltaY = this.getY() - this.sodium_dynamic_lights$prevY;
		double deltaZ = this.getZ() - this.sodium_dynamic_lights$prevZ;

		int luminance = this.sdl$getLuminance();

		if (Math.abs(deltaX) > 0.1D || Math.abs(deltaY) > 0.1D || Math.abs(deltaZ) > 0.1D || luminance != this.sodium_dynamic_lights$lastLuminance) {
			this.sodium_dynamic_lights$prevX = this.getX();
			this.sodium_dynamic_lights$prevY = this.getY();
			this.sodium_dynamic_lights$prevZ = this.getZ();
			this.sodium_dynamic_lights$lastLuminance = luminance;

			var newPos = new LongOpenHashSet();

			if (luminance > 0) {
				//? if >=1.17 {
				var entityChunkPos = this.chunkPosition();
				//?} else {
				/*var entityChunkPos = new ChunkPos(this.blockPosition());
				*///?}
				var chunkPos = new BlockPos.MutableBlockPos(entityChunkPos.x(), SectionPos.blockToSectionCoord(Mth.floor(this.getEyeY())), entityChunkPos.z());

				SodiumDynamicLights.scheduleChunkRebuild(renderer, chunkPos);
				SodiumDynamicLights.updateTrackedChunks(chunkPos, this.sodium_dynamic_lights$trackedLitChunkPos, newPos);

				var directionX = (this.getOnPos().getX() & 15) >= 8 ? Direction.EAST : Direction.WEST;
				var directionY = ((int) Mth.floor(this.getEyeY()) & 15) >= 8 ? Direction.UP : Direction.DOWN;
				var directionZ = (this.getOnPos().getZ() & 15) >= 8 ? Direction.SOUTH : Direction.NORTH;

				for (int i = 0; i < 7; i++) {
					if (i % 4 == 0) {
						chunkPos.move(directionX); // X
					} else if (i % 4 == 1) {
						chunkPos.move(directionZ); // XZ
					} else if (i % 4 == 2) {
						chunkPos.move(directionX.getOpposite()); // Z
					} else {
						chunkPos.move(directionZ.getOpposite()); // origin
						chunkPos.move(directionY); // Y
					}
					SodiumDynamicLights.scheduleChunkRebuild(renderer, chunkPos);
					SodiumDynamicLights.updateTrackedChunks(chunkPos, this.sodium_dynamic_lights$trackedLitChunkPos, newPos);
				}
			}

			// Schedules the rebuild of removed chunks.
			this.sodium_dynamic_lights$scheduleTrackedChunksRebuild(renderer);
			// Update tracked lit chunks.
			this.sodium_dynamic_lights$trackedLitChunkPos = newPos;
			return true;
		}
		return false;
	}

	@Override
	public void sodium_dynamic_lights$scheduleTrackedChunksRebuild(@NotNull LevelRenderer renderer) {
		if (Minecraft.getInstance().level == this.level)
			for (long pos : this.sodium_dynamic_lights$trackedLitChunkPos) {
				SodiumDynamicLights.scheduleChunkRebuild(renderer, pos);
			}
	}
}
