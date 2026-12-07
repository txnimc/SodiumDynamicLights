/*
 * Copyright © 2021 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights.mixin;

import net.minecraft.network.chat.Component;
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.accessor.DynamicLightHandlerHolder;
import dev.lambdaurora.lambdynlights.api.DynamicLightHandler;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(EntityType.class)
public abstract class EntityTypeMixin<T extends Entity> implements DynamicLightHandlerHolder<T> {
	@Shadow
	public abstract Component getDescription();

	@Unique
	private DynamicLightHandler<T> sodium_dynamic_lights$lightHandler;
	@Unique
	private Boolean sodium_dynamic_lights$setting;

	@Override
	public @Nullable DynamicLightHandler<T> sodium_dynamic_lights$getDynamicLightHandler() {
		return this.sodium_dynamic_lights$lightHandler;
	}

	@Override
	public void sodium_dynamic_lights$setDynamicLightHandler(DynamicLightHandler<T> handler) {
		this.sodium_dynamic_lights$lightHandler = handler;
	}

	@Override
	public boolean sodium_dynamic_lights$getSetting() {
		if (this.sodium_dynamic_lights$setting == null) {
			var self = (EntityType<?>) (Object) this;
			var id = BuiltInRegistries.ENTITY_TYPE.getKey(self);
			if (id.getNamespace().equals("minecraft") && id.getPath().equals("pig") && self != net.minecraft.world.entity.EntityTypes.PIG) {
				return false;
			}

			var path = "light_sources.settings.entities." + id.getNamespace() + '.' + id.getPath().replace('/', '.');

			var config = SodiumDynamicLights.get().config.getLightSettings();
			if (!config.containsKey(path)) {
				this.sodium_dynamic_lights$setting = false;
				return false;
			}

			this.sodium_dynamic_lights$setting = config.getOrDefault(path, false);
		}

		return this.sodium_dynamic_lights$setting;
	}

	@Override
	public Component sodium_dynamic_lights$getName() {
		var name = this.getDescription();
		if (name == null) {
			return Component.translatable("sodium_dynamic_lights.dummy");
		}
		return name;
	}
}
