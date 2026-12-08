/*
 * Copyright © 2020 LambdAurora <email@lambdaurora.dev>
 *
 * This file is part of SodiumDynamicLights.
 *
 * Licensed under the MIT License. For more information,
 * see the LICENSE file.
 */

package toni.sodiumdynamiclights;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import toni.sodiumdynamiclights.platform.Platform;

/**
 * The settings, kept in config/sodiumdynamiclights-client.toml. The file has the layout the 1.x releases wrote through
 * the Forge config system (one [sodiumdynamiclights] table), so settings carry over, but it is read and written here:
 * no config library is needed on any loader.
 */
public class DynamicLightsConfig {
	public static final String FILE_NAME = "sodiumdynamiclights-client.toml";
	private static final List<Value<?>> VALUES = new ArrayList<>();

	public static final EnumValue<DynamicLightsMode> DYNAMIC_LIGHTS_MODE =
		new EnumValue<>("mode", DynamicLightsMode.REALTIME, "Lighting mode");

	public static final BooleanValue ENTITIES_LIGHT_SOURCE =
		new BooleanValue("entities", false, "Enable entities light source.");
	public static final BooleanValue SELF_LIGHT_SOURCE =
		new BooleanValue("self", true, "Enable first-person player light source.");
	public static final BooleanValue BLOCK_ENTITIES_LIGHT_SOURCE =
		new BooleanValue("block_entities", true, "Enable block entities light source.");
	public static final BooleanValue WATER_SENSITIVE_CHECK =
		new BooleanValue("water_sensitive_check", true, "Enables water-sensitive light sources check. This means that water-sensitive items will not light up when submerged in water.");

	public static final EnumValue<ExplosiveLightingMode> TNT_LIGHTING_MODE =
		new EnumValue<>("tnt", ExplosiveLightingMode.SIMPLE, "TNT lighting mode. May be off, simple or fancy.");
	public static final EnumValue<ExplosiveLightingMode> CREEPER_LIGHTING_MODE =
		new EnumValue<>("creeper", ExplosiveLightingMode.OFF, "Creeper lighting mode. May be off, simple or fancy.");

	public static final HashMap<String, Boolean> ENTITIES_SETTINGS = new HashMap<>();

	/** The file, saved by {@code SPECS.save()} as before. */
	public static final Specs SPECS = new Specs();

	public static final class Specs {
		private Specs() {
		}

		public void save() {
			DynamicLightsConfig.save();
		}
	}

	public abstract static class Value<T> {
		final String key;
		final String comment;
		final T defaultValue;
		volatile T value;

		Value(String key, T defaultValue, String comment) {
			this.key = key;
			this.defaultValue = defaultValue;
			this.value = defaultValue;
			this.comment = comment;
			VALUES.add(this);
		}

		public T get() {
			return this.value;
		}

		public void set(T value) {
			this.value = value;
		}

		public T getDefault() {
			return this.defaultValue;
		}

		abstract void parse(String text);

		abstract String write();

		String allowed() {
			return null;
		}
	}

	public static final class BooleanValue extends Value<Boolean> {
		BooleanValue(String key, boolean defaultValue, String comment) {
			super(key, defaultValue, comment);
		}

		@Override
		void parse(String text) {
			if (text.equalsIgnoreCase("true")) this.value = true;
			else if (text.equalsIgnoreCase("false")) this.value = false;
		}

		@Override
		String write() {
			return String.valueOf(this.value);
		}
	}

	public static final class EnumValue<E extends Enum<E>> extends Value<E> {
		EnumValue(String key, E defaultValue, String comment) {
			super(key, defaultValue, comment);
		}

		@Override
		void parse(String text) {
			for (E constant : this.defaultValue.getDeclaringClass().getEnumConstants()) {
				if (constant.name().equalsIgnoreCase(text)) this.value = constant;
			}
		}

		@Override
		String write() {
			return '"' + this.value.name() + '"';
		}

		@Override
		String allowed() {
			return Arrays.stream(this.defaultValue.getDeclaringClass().getEnumConstants()).map(Enum::name).collect(Collectors.joining(", "));
		}
	}

	private static Path file() {
		return Platform.get().configDir().resolve(FILE_NAME);
	}

	/** Reads the file if there is one, then writes it (so new settings and comments show up). */
	public static void load() {
		Path file = file();
		if (Files.isRegularFile(file)) {
			try {
				for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
					line = line.trim();
					int eq = line.indexOf('=');
					if (line.isEmpty() || line.startsWith("#") || line.startsWith("[") || eq < 0) continue;
					String key = line.substring(0, eq).trim();
					String text = line.substring(eq + 1).trim();
					if (text.length() >= 2 && (text.startsWith("\"") || text.startsWith("'"))) text = text.substring(1, text.length() - 1);
					for (Value<?> value : VALUES) {
						if (value.key.equals(key)) value.parse(text.toLowerCase(Locale.ROOT));
					}
				}
			} catch (IOException | RuntimeException e) {
				SodiumDynamicLights.LOG.warn("Could not read {}, using the defaults", file, e);
			}
		}
		save();
	}

	public static synchronized void save() {
		StringBuilder out = new StringBuilder("[sodiumdynamiclights]\n");
		for (Value<?> value : VALUES) {
			out.append("\t#").append(value.comment).append('\n');
			if (value.allowed() != null) out.append("\t#Allowed Values: ").append(value.allowed()).append('\n');
			out.append('\t').append(value.key).append(" = ").append(value.write()).append('\n');
		}
		try {
			Path file = file();
			Files.createDirectories(file.getParent());
			Files.writeString(file, out.toString(), StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			SodiumDynamicLights.LOG.warn("Could not save {}", FILE_NAME, e);
		}
	}

	/**
	 * Returns the dynamic lights mode.
	 *
	 * @return the dynamic lights mode
	 */
	public DynamicLightsMode getDynamicLightsMode() {
		return SodiumDynamicLights.steppedAside ? DynamicLightsMode.OFF : DYNAMIC_LIGHTS_MODE.get();
	}

	/**
	 * {@return the entities as light source setting holder}
	 */
	public BooleanValue getEntitiesLightSource() {
		return ENTITIES_LIGHT_SOURCE;
	}

	/**
	 * {@return the first-person player as light source setting holder}
	 */
	public BooleanValue getSelfLightSource() {
		return SELF_LIGHT_SOURCE;
	}

	/**
	 * {@return the block entities as light source setting holder}
	 */
	public BooleanValue getBlockEntitiesLightSource() {
		return BLOCK_ENTITIES_LIGHT_SOURCE;
	}

	/**
	 * {@return the water sensitive check setting holder}
	 */
	public BooleanValue getWaterSensitiveCheck() {
		return WATER_SENSITIVE_CHECK;
	}

	/**
	 * Returns the Creeper dynamic lighting mode.
	 *
	 * @return the Creeper dynamic lighting mode
	 */
	public EnumValue<ExplosiveLightingMode> getCreeperLightingMode() {
		return CREEPER_LIGHTING_MODE;
	}

	/**
	 * Returns the TNT dynamic lighting mode.
	 *
	 * @return the TNT dynamic lighting mode
	 */
	public EnumValue<ExplosiveLightingMode> getTntLightingMode() {
		return TNT_LIGHTING_MODE;
	}

	public HashMap<String, Boolean> getLightSettings() { return ENTITIES_SETTINGS; }
}
