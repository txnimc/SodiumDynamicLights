package toni.sodiumdynamiclights.playtest;

import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import toni.sodiumdynamiclights.DynamicLightsConfig;
import toni.sodiumdynamiclights.SodiumDynamicLights;

/** Playtest checks (dev/playtest/client/lights.txt): what the mod knows about light sources, read from inside the game. */
public final class LightChecks {
    private LightChecks() {
    }

    private static double levelAtPlayer() {
        var player = Minecraft.getInstance().player;
        return player == null ? -1 : SodiumDynamicLights.get().getDynamicLightLevel(player.blockPosition().above());
    }

    public static void register() {
        // java item_light torch 14  -> the item light sources were loaded from the resource pack
        ol1v3.comparator.api.Checks.register("torch_light", () -> {
            int torch = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.TORCH), false);
            int stick = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.STICK), false);
            int blaze = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.BLAZE_ROD), false);
            return ol1v3.comparator.api.Checks.result(torch == 14 && stick == 0 && blaze > 0, "torch " + torch + ", stick " + stick + ", blaze rod " + blaze);
        });

        // java light_min 10  -> the dynamic light level at the player's head is at least this
        ol1v3.comparator.api.Checks.registerWithArgument("light_min", arg -> {
            double level = levelAtPlayer();
            return ol1v3.comparator.api.Checks.result(level >= Double.parseDouble(arg.trim()), "dynamic light at the player " + level
                + ", sources " + SodiumDynamicLights.get().getLightSourcesCount());
        });

        // java light_max 0  -> ... is at most this
        ol1v3.comparator.api.Checks.registerWithArgument("light_max", arg -> {
            double level = levelAtPlayer();
            return ol1v3.comparator.api.Checks.result(level >= 0 && level <= Double.parseDouble(arg.trim()), "dynamic light at the player " + level
                + ", sources " + SodiumDynamicLights.get().getLightSourcesCount());
        });

        // java lit_lightmap  -> a full-dark lightmap value comes back brighter at the player (what the Sodium mixins use)
        ol1v3.comparator.api.Checks.register("lit_lightmap", () -> {
            var player = Minecraft.getInstance().player;
            if (player == null) return ol1v3.comparator.api.Checks.result(false, "no player");
            int lightmap = SodiumDynamicLights.get().getLightmapWithDynamicLight(player.blockPosition().above(), 0);
            return ol1v3.comparator.api.Checks.result(((lightmap & 0xFFFF) >> 4) >= 10, "block light in the lightmap " + ((lightmap & 0xFFFF) >> 4));
        });

        // java config_is mode=REALTIME  -> a setting's value
        ol1v3.comparator.api.Checks.registerWithArgument("config_is", arg -> {
            String state = "mode=" + DynamicLightsConfig.DYNAMIC_LIGHTS_MODE.get() + " self=" + DynamicLightsConfig.SELF_LIGHT_SOURCE.get()
                + " entities=" + DynamicLightsConfig.ENTITIES_LIGHT_SOURCE.get() + " block_entities=" + DynamicLightsConfig.BLOCK_ENTITIES_LIGHT_SOURCE.get()
                + " tnt=" + DynamicLightsConfig.TNT_LIGHTING_MODE.get() + " creeper=" + DynamicLightsConfig.CREEPER_LIGHTING_MODE.get();
            return ol1v3.comparator.api.Checks.result((" " + state + " ").contains(" " + arg.trim() + " "), state);
        });

        // java set_mode OFF  -> change the mode like the settings page does
        ol1v3.comparator.api.Checks.registerWithArgument("set_mode", arg -> {
            var mode = toni.sodiumdynamiclights.DynamicLightsMode.valueOf(arg.trim().toUpperCase(java.util.Locale.ROOT));
            DynamicLightsConfig.DYNAMIC_LIGHTS_MODE.set(mode);
            if (!mode.isEnabled()) SodiumDynamicLights.get().clearLightSources();
            DynamicLightsConfig.save();
            return ol1v3.comparator.api.Checks.result(true, "mode " + mode);
        });

        // java options_page  -> the settings page was handed to Sodium Options API
        ol1v3.comparator.api.Checks.register("options_page", () -> {
            try {
                var collected = (java.util.List<?>) Class.forName("toni.sodiumoptionsapi.api.options.SodiumOptions").getMethod("collect").invoke(null);
                for (Object mod : collected) {
                    if (SodiumDynamicLights.MOD_ID.equals(mod.getClass().getMethod("modId").invoke(mod)))
                        return ol1v3.comparator.api.Checks.result(true, "registered with Sodium Options API");
                }
                return ol1v3.comparator.api.Checks.result(false, "not among the " + collected.size() + " registered mods");
            } catch (ReflectiveOperationException | LinkageError e) {
                return ol1v3.comparator.api.Checks.result(false, e.toString());
            }
        });
    }
}
