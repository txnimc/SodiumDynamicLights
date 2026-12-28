package toni.sodiumdynamiclights.api.item;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
//? if >=1.18.2 {
import net.minecraft.tags.TagKey;
//?} else {
/*import net.minecraft.tags.ItemTags;
*///?}
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import toni.sodiumdynamiclights.SodiumDynamicLights;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Item lights in the file format of LambDynamicLights 4 ({@code assets/<namespace>/dynamiclights/item/*.json} with a
 * {@code match} object), so that mods and resource packs written for it light up here as well:
 * <pre>{ "match": { "items": "minecraft:torch" | "#some:tag" | [ids] }, "luminance": 10 | {"type": "block", "block": id}
 * | {"type": "block_self"}, "water_sensitive": true }</pre>
 * Several files may name one item: the brightest wins. A file that names an item replaces the light the item would
 * get from its block, so {@code "luminance": 0} switches an item off. Conditions other than {@code items} are not
 * supported: such a file is skipped.
 */
public final class DataItemLights {
	/** A value for "no file names this item". */
	public static final int NONE = -1;

	private static final Map<Item, List<Rule>> BY_ITEM = new Reference2ObjectOpenHashMap<>();
	private static final List<TagRule> BY_TAG = new ArrayList<>();

	private DataItemLights() {
	}

	private record Rule(int fixed, BlockState mimic, boolean self, boolean waterSensitive) {
		int luminance(ItemStack stack, boolean submergedInWater) {
			if (this.waterSensitive && submergedInWater && SodiumDynamicLights.get().config.getWaterSensitiveCheck().get())
				return 0;
			if (this.self)
				return stack.getItem() instanceof BlockItem blockItem
						? ItemLightSource.BlockItemLightSource.getLuminance(stack, blockItem.getBlock().defaultBlockState()) : 0;
			if (this.mimic != null)
				return ItemLightSource.BlockItemLightSource.getLuminance(stack, this.mimic);
			return this.fixed;
		}
	}

	//? if >=1.18.2 {
	private record TagRule(TagKey<Item> tag, Rule rule) {
		TagRule(Identifier tagId, Rule rule) {
			this(TagKey.create(Registries.ITEM, tagId), rule);
		}

		boolean matches(ItemStack stack) {
			return stack.is(this.tag);
		}
	}
	//?} else {
	/*private record TagRule(Identifier tag, Rule rule) {
		// looked up every time: the server sends the tags after the files were read, and again after a /reload
		boolean matches(ItemStack stack) {
			return ItemTags.getAllTags().getTagOrEmpty(this.tag).contains(stack.getItem());
		}
	}
	*///?}

	static void clear() {
		BY_ITEM.clear();
		BY_TAG.clear();
	}

	/** {@return whether the file is in this format} */
	static boolean matches(JsonObject json) {
		return json.has("match");
	}

	static void load(Identifier id, JsonObject json) {
		try {
			if (!json.get("match").isJsonObject() || !json.has("luminance")) {
				warn(id, "\"match\" and \"luminance\" are needed");
				return;
			}
			var match = json.getAsJsonObject("match");
			if (!match.has("items") || match.size() != 1) {
				SodiumDynamicLights.LOG.info("Item light \"{}\" skipped: only \"items\" is supported in \"match\"", id);
				return;
			}

			Rule rule = rule(id, json);
			if (rule == null)
				return;

			JsonElement items = match.get("items");
			if (items.isJsonArray()) {
				for (var element : items.getAsJsonArray())
					add(element.getAsString(), rule);
			} else {
				add(items.getAsString(), rule);
			}
		} catch (RuntimeException e) {
			warn(id, e.toString());
		}
	}

	private static Rule rule(Identifier id, JsonObject json) {
		boolean waterSensitive = json.has("water_sensitive") && json.get("water_sensitive").getAsBoolean();
		JsonElement luminance = json.get("luminance");
		if (luminance.isJsonPrimitive() && luminance.getAsJsonPrimitive().isNumber())
			return new Rule(Math.max(0, Math.min(15, luminance.getAsInt())), null, false, waterSensitive);

		if (luminance.isJsonObject() && luminance.getAsJsonObject().has("type")) {
			var object = luminance.getAsJsonObject();
			String type = object.get("type").getAsString();
			if (type.startsWith("lambdynlights:"))
				type = type.substring("lambdynlights:".length());
			if (type.equals("block_self"))
				return new Rule(0, null, true, waterSensitive);
			if (type.equals("block") && object.has("block")) {
				var blockId = Identifier.tryParse(object.get("block").getAsString());
				var block = blockId == null ? Blocks.AIR : BuiltInRegistries.BLOCK.getOptional(blockId).orElse(Blocks.AIR);
				// a block of a mod that is not installed: nothing to light
				return block == Blocks.AIR ? null : new Rule(0, block.defaultBlockState(), false, waterSensitive);
			}
		}
		warn(id, "unknown \"luminance\"");
		return null;
	}

	private static void add(String name, Rule rule) {
		if (name.startsWith("#")) {
			var tagId = Identifier.tryParse(name.substring(1));
			if (tagId != null)
				BY_TAG.add(new TagRule(tagId, rule));
			return;
		}
		var itemId = Identifier.tryParse(name);
		if (itemId == null)
			return;
		// an item of a mod that is not installed is simply left out
		BuiltInRegistries.ITEM.getOptional(itemId).ifPresent(item -> BY_ITEM.computeIfAbsent(item, key -> new ArrayList<>(1)).add(rule));
	}

	/** {@return the brightest light the files give this stack, or {@link #NONE} when no file names it} */
	static int getLuminance(ItemStack stack, boolean submergedInWater) {
		int luminance = NONE;
		var rules = BY_ITEM.get(stack.getItem());
		if (rules != null) {
			for (var rule : rules)
				luminance = Math.max(luminance, rule.luminance(stack, submergedInWater));
		}
		for (int i = 0; i < BY_TAG.size(); i++) {
			var tagRule = BY_TAG.get(i);
			if (tagRule.matches(stack))
				luminance = Math.max(luminance, tagRule.rule().luminance(stack, submergedInWater));
		}
		return luminance;
	}

	private static void warn(Identifier id, String why) {
		SodiumDynamicLights.LOG.warn("Failed to load item light \"{}\": {}", id, why);
	}
}
