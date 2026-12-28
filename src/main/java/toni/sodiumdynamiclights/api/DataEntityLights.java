package toni.sodiumdynamiclights.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
//? if >=1.18.2 {
import net.minecraft.tags.TagKey;
//?} else {
/*import net.minecraft.tags.EntityTypeTags;
*///?}
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import toni.sodiumdynamiclights.SodiumDynamicLights;

import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Entity lights in the file format of LambDynamicLights 4 ({@code assets/<namespace>/dynamiclights/entity/*.json}),
 * so that mods and resource packs written for it light up here as well. Supported: {@code match.type} (an id, a
 * {@code #tag} or a list) and as {@code luminance} a number, {@code lambdynlights:value},
 * {@code lambdynlights:water_sensitive}, {@code lambdynlights:wet_sensitive}, or a list of those (the brightest
 * wins). A file that uses another condition or another luminance type is skipped.
 */
public final class DataEntityLights {
	private static final Map<EntityType<?>, List<Luminance>> BY_TYPE = new Reference2ObjectOpenHashMap<>();
	private static final List<TagRule> BY_TAG = new ArrayList<>();

	private DataEntityLights() {
	}

	private interface Luminance {
		int of(Entity entity);
	}

	//? if >=1.18.2 {
	private record TagRule(TagKey<EntityType<?>> tag, Luminance luminance) {
		TagRule(Identifier tagId, Luminance luminance) {
			this(TagKey.create(Registries.ENTITY_TYPE, tagId), luminance);
		}

		boolean matches(Entity entity) {
			return entity.getType().is(this.tag);
		}
	}
	//?} else {
	/*private record TagRule(Identifier tag, Luminance luminance) {
		// looked up every time: the server sends the tags after the files were read, and again after a /reload
		boolean matches(Entity entity) {
			return EntityTypeTags.getAllTags().getTagOrEmpty(this.tag).contains(entity.getType());
		}
	}
	*///?}

	/** A file this reader can't follow. */
	private static final class Unsupported extends RuntimeException {
		Unsupported(String what) {
			super(what, null, false, false);
		}
	}

	public static void load(ResourceManager resourceManager) {
		BY_TYPE.clear();
		BY_TAG.clear();
		//? if >=1.19 {
		resourceManager.listResources("dynamiclights/entity", path -> path.getPath().endsWith(".json"))
				.forEach(DataEntityLights::load);
		//?} else {
		/*for (var id : resourceManager.listResources("dynamiclights/entity", name -> name.endsWith(".json"))) {
			try (var resource = resourceManager.getResource(id)) {
				load(id, resource);
			} catch (IOException e) {
				SodiumDynamicLights.LOG.warn("Failed to load entity light \"{}\": {}", id, e.toString());
			}
		}
		*///?}
	}

	private static void load(Identifier resourceId, Resource resource) {
		try (var reader = new InputStreamReader(resource.open())) {
			var json = JsonParser.parseReader(reader).getAsJsonObject();
			var match = json.getAsJsonObject("match");
			if (match == null || !match.has("type") || match.size() != 1)
				throw new Unsupported("only \"type\" is supported in \"match\"");

			Luminance luminance = luminance(json.get("luminance"));
			JsonElement type = match.get("type");
			if (type.isJsonArray()) {
				for (var element : type.getAsJsonArray())
					add(element.getAsString(), luminance);
			} else {
				add(type.getAsString(), luminance);
			}
		} catch (Unsupported e) {
			SodiumDynamicLights.LOG.info("Entity light \"{}\" skipped: {}", resourceId, e.getMessage());
		} catch (IOException | RuntimeException e) {
			SodiumDynamicLights.LOG.warn("Failed to load entity light \"{}\": {}", resourceId, e.toString());
		}
	}

	private static Luminance luminance(JsonElement json) {
		if (json == null || json.isJsonNull())
			return entity -> 0;
		if (json.isJsonPrimitive()) {
			int value = Math.max(0, Math.min(15, json.getAsInt()));
			return entity -> value;
		}
		if (json.isJsonArray()) {
			List<Luminance> all = new ArrayList<>();
			for (var element : json.getAsJsonArray())
				all.add(luminance(element));
			return entity -> {
				int max = 0;
				for (var one : all)
					max = Math.max(max, one.of(entity));
				return max;
			};
		}

		var object = json.getAsJsonObject();
		String type = object.get("type").getAsString();
		switch (type) {
			case "lambdynlights:value", "value" -> {
				return luminance(object.get("value"));
			}
			case "lambdynlights:water_sensitive", "water_sensitive" -> {
				Luminance out = luminance(object.get("out_of_water"));
				Luminance in = luminance(object.get("in_water"));
				return entity -> entity.isUnderWater() ? in.of(entity) : out.of(entity);
			}
			case "lambdynlights:wet_sensitive", "wet_sensitive" -> {
				Luminance dry = luminance(object.get("dry"));
				Luminance wet = luminance(object.get("wet"));
				return entity -> entity.isInWater() || entity.level().isRainingAt(entity.blockPosition()) ? wet.of(entity) : dry.of(entity);
			}
			default -> throw new Unsupported("luminance type \"" + type + "\" is not supported");
		}
	}

	private static void add(String name, Luminance luminance) {
		if (name.startsWith("#")) {
			var tagId = Identifier.tryParse(name.substring(1));
			if (tagId != null)
				BY_TAG.add(new TagRule(tagId, luminance));
			return;
		}
		var typeId = Identifier.tryParse(name);
		if (typeId == null)
			return;
		// an entity of a mod that is not installed is simply left out
		BuiltInRegistries.ENTITY_TYPE.getOptional(typeId).ifPresent(type -> BY_TYPE.computeIfAbsent(type, key -> new ArrayList<>(1)).add(luminance));
	}

	/** {@return the brightest light the files give this entity, 0 when none names it} */
	public static int getLuminance(Entity entity) {
		if (BY_TYPE.isEmpty() && BY_TAG.isEmpty())
			return 0;
		int luminance = 0;
		var rules = BY_TYPE.get(entity.getType());
		if (rules != null) {
			for (var rule : rules)
				luminance = Math.max(luminance, rule.of(entity));
		}
		for (int i = 0; i < BY_TAG.size(); i++) {
			var tagRule = BY_TAG.get(i);
			if (tagRule.matches(entity))
				luminance = Math.max(luminance, tagRule.luminance().of(entity));
		}
		return luminance;
	}
}
