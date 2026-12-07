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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BlockEntityType.class)
public class BlockEntityTypeMixin<T extends BlockEntity> implements DynamicLightHandlerHolder<T> {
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
			var self = (BlockEntityType<?>) (Object) this;
			var id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(self);
			if (id == null) {
				return false;
			}

			var path = "light_sources.settings.block_entities." + id.getNamespace() + '.' + id.getPath().replace('/', '.');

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
		var self = (BlockEntityType<?>) (Object) this;
		var id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(self);
		if (id == null) {
			return Component.empty();
		}
		return Component.literal(id.getNamespace() + ':' + id.getPath());
	}
}
