package toni.sodiumdynamiclights.compat;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import toni.sodiumdynamiclights.DynamicLightsConfig;
import toni.sodiumdynamiclights.DynamicLightsMode;
import toni.sodiumdynamiclights.ExplosiveLightingMode;
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumoptionsapi.api.options.ModOptionsBuilder;
import toni.sodiumoptionsapi.api.options.OptionBuilder;
import toni.sodiumoptionsapi.api.options.SodiumOptions;

/**
 * The "Dynamic Lights" page in Sodium's settings, through Sodium Options API: the same code gives a page in official
 * Sodium (1.21.1 and up) and in Sodium 0.5 / Embeddium (1.20.1). Only loaded when Sodium Options API is installed
 * (SodiumDynamicLightsClient reaches it by name).
 */
public final class OptionsPage {
    private OptionsPage() {
    }

    private static Identifier id(String path) {
        return SodiumDynamicLights.id(SodiumDynamicLights.MOD_ID, path);
    }

    private static Component text(String key) {
        return Component.translatable("sodium.dynamiclights.options." + key);
    }

    public static void register() {
        SodiumOptions.register(SodiumDynamicLights.MOD_ID, options -> options
            .setName("Dynamic Lights")   // in Sodium's menu "Sodium" would be said twice
            .setNonTintedIcon(id("icon.png"))
            .setColorTheme(0x97E060)   // the green of the mod's logo
            .addPage(options.createOptionPage(id("dynamic_lights"))
                .setName(text("page"))
                .addOptionGroup(options.createOptionGroup(id("mode"))
                    .addOption(options.createEnumOption(id("mode"), DynamicLightsMode.class)
                        .setName(text("mode"))
                        .setTooltip(text("mode.desc"))
                        .setElementNameProvider(DynamicLightsMode::getTranslatedText)
                        .setDefaultValue(DynamicLightsConfig.DYNAMIC_LIGHTS_MODE.getDefault())
                        .setBinding(value -> {
                            DynamicLightsConfig.DYNAMIC_LIGHTS_MODE.set(value);
                            if (!value.isEnabled() && SodiumDynamicLights.get() != null) SodiumDynamicLights.get().clearLightSources();
                        }, DynamicLightsConfig.DYNAMIC_LIGHTS_MODE::get)
                        .setStorageHandler(DynamicLightsConfig::save)))
                .addOptionGroup(options.createOptionGroup(id("sources"))
                    .addOption(toggle(options, "self", "self", DynamicLightsConfig.SELF_LIGHT_SOURCE))
                    .addOption(toggle(options, "entities", "entities", DynamicLightsConfig.ENTITIES_LIGHT_SOURCE))
                    .addOption(toggle(options, "block_entities", "blockentities", DynamicLightsConfig.BLOCK_ENTITIES_LIGHT_SOURCE))
                    .addOption(toggle(options, "water_sensitive_check", "underwater", DynamicLightsConfig.WATER_SENSITIVE_CHECK)))
                .addOptionGroup(options.createOptionGroup(id("explosives"))
                    .addOption(explosive(options, "tnt", DynamicLightsConfig.TNT_LIGHTING_MODE))
                    .addOption(explosive(options, "creeper", DynamicLightsConfig.CREEPER_LIGHTING_MODE)))));
    }

    private static OptionBuilder<?> toggle(ModOptionsBuilder options, String path, String key, DynamicLightsConfig.BooleanValue value) {
        return options.createBooleanOption(id(path))
            .setName(text(key))
            .setTooltip(text(key + ".desc"))
            .setDefaultValue(value.getDefault())
            .setBinding(value::set, value::get)
            .setStorageHandler(DynamicLightsConfig::save);
    }

    private static OptionBuilder<?> explosive(ModOptionsBuilder options, String key, DynamicLightsConfig.EnumValue<ExplosiveLightingMode> value) {
        return options.createEnumOption(id(key), ExplosiveLightingMode.class)
            .setName(text(key))
            .setTooltip(text(key + ".desc"))
            .setElementNameProvider(ExplosiveLightingMode::getTranslatedText)
            .setDefaultValue(value.getDefault())
            .setBinding(value::set, value::get)
            .setStorageHandler(DynamicLightsConfig::save);
    }
}
