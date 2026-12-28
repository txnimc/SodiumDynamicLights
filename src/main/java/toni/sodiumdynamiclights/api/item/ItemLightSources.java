/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights.api.item;

import com.google.gson.JsonParser;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import toni.sodiumdynamiclights.SodiumDynamicLights;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.Map;

/**
 * Represents an item light sources manager.
 *
 * @author LambdAurora
 * @version 2.3.2
 * @since 1.3.0
 */
public final class ItemLightSources {
	private static final Map<Item, ItemLightSource> ITEM_LIGHT_SOURCES = new Reference2ObjectOpenHashMap<>();
	private static final Map<Item, ItemLightSource> STATIC_ITEM_LIGHT_SOURCES = new Reference2ObjectOpenHashMap<>();

	private ItemLightSources() {
		throw new UnsupportedOperationException("ItemLightSources only contains static definitions.");
	}

	/**
	 * Loads the item light source data from resource pack.
	 *
	 * @param resourceManager The resource manager.
	 */
	public static void load(ResourceManager resourceManager) {
		ITEM_LIGHT_SOURCES.clear();
		DataItemLights.clear();

		//? if >=1.19 {
		resourceManager.listResources("dynamiclights/item", path -> path.getPath().endsWith(".json"))
				.forEach(ItemLightSources::load);
		//?} else {
		/*for (var id : resourceManager.listResources("dynamiclights/item", name -> name.endsWith(".json"))) {
			try (var resource = resourceManager.getResource(id)) {
				load(id, resource);
			} catch (IOException e) {
				SodiumDynamicLights.LOG.warn("Failed to load item light source \"{}\": {}", id, e.toString());
			}
		}
		*///?}

		ITEM_LIGHT_SOURCES.putAll(STATIC_ITEM_LIGHT_SOURCES);
	}

	private static void load(Identifier resourceId, Resource resource) {
		var id = SodiumDynamicLights.id(resourceId.getNamespace(), resourceId.getPath().replace(".json", ""));

		try (var reader = new InputStreamReader(resource.open())) {
			var json = JsonParser.parseReader(reader).getAsJsonObject();

			// the file format of LambDynamicLights 4
			if (DataItemLights.matches(json)) {
				DataItemLights.load(id, json);
				return;
			}

			ItemLightSource.fromJson(id, json).ifPresent(data -> {
				if (!STATIC_ITEM_LIGHT_SOURCES.containsKey(data.item()))
					register(data);
			});
		} catch (IOException | RuntimeException e) {
			SodiumDynamicLights.get().warn("Failed to load item light source \"" + id + "\".");
		}
	}

	/**
	 * Registers an item light source data.
	 *
	 * @param data The item light source data.
	 */
	private static void register(ItemLightSource data) {
		var other = ITEM_LIGHT_SOURCES.get(data.item());

		if (other != null) {
			SodiumDynamicLights.get().warn("Failed to register item light source \"" + data.id() + "\", duplicates item \""
					+ BuiltInRegistries.ITEM.getId(data.item()) + "\" found in \"" + other.id() + "\".");
			return;
		}

		ITEM_LIGHT_SOURCES.put(data.item(), data);
	}

	/**
	 * Registers an item light source data.
	 *
	 * @param data the item light source data
	 */
	public static void registerItemLightSource(ItemLightSource data) {
		var other = STATIC_ITEM_LIGHT_SOURCES.get(data.item());

		if (other != null) {
			SodiumDynamicLights.get().warn("Failed to register item light source \"" + data.id() + "\", duplicates item \""
					+ BuiltInRegistries.ITEM.getId(data.item()) + "\" found in \"" + other.id() + "\".");
			return;
		}

		STATIC_ITEM_LIGHT_SOURCES.put(data.item(), data);
	}

	/**
	 * Returns the luminance of the item in the stack.
	 *
	 * @param stack the item stack
	 * @param submergedInWater {@code true} if the stack is submerged in water, else {@code false}
	 * @return a luminance value
	 */
	public static int getLuminance(ItemStack stack, boolean submergedInWater) {
		var data = ITEM_LIGHT_SOURCES.get(stack.getItem());
		int fromFiles = DataItemLights.getLuminance(stack, submergedInWater);

		if (data != null) {
			return Math.max(fromFiles, data.getLuminance(stack, submergedInWater));
		} else if (fromFiles != DataItemLights.NONE) {
			return fromFiles;
		} else if (stack.getItem() instanceof BlockItem blockItem)
			return ItemLightSource.BlockItemLightSource.getLuminance(stack, blockItem.getBlock().defaultBlockState());
		else return 0;
	}
}
