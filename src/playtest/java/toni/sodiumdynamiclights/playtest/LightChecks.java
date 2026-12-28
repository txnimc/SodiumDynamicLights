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

        // java data_lights  -> files in the LambDynamicLights 4 format (src/playtest/resources): an item by id, items
        // by tag, and a file that switches an item's own light off
        ol1v3.comparator.api.Checks.register("data_lights", () -> {
            int bone = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.BONE), false);
            int planks = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.OAK_PLANKS), false);
            int glowstone = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.GLOWSTONE), false);
            int lantern = SodiumDynamicLights.getLuminanceFromItemStack(new ItemStack(Items.LANTERN), false);
            return ol1v3.comparator.api.Checks.result(bone == 9 && planks == 9 && glowstone == 0 && lantern == 15,
                "bone " + bone + ", oak planks (tag) " + planks + ", glowstone (switched off) " + glowstone + ", lantern (no file) " + lantern);
        });

        // java pig_light 7  -> the light a dynamiclights/entity file gives the nearest pig
        ol1v3.comparator.api.Checks.registerWithArgument("pig_light", arg -> {
            var level = Minecraft.getInstance().level;
            if (level == null) return ol1v3.comparator.api.Checks.result(false, "no level");
            for (var entity : level.entitiesForRendering()) {
                if (net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath().equals("pig")) {
                    int light = toni.sodiumdynamiclights.api.DataEntityLights.getLuminance(entity);
                    return ol1v3.comparator.api.Checks.result(light == Integer.parseInt(arg.trim()), "pig light from files " + light);
                }
            }
            return ol1v3.comparator.api.Checks.result(false, "no pig in sight");
        });

        // java stepped_aside true  -> whether the mod left the lighting to LambDynamicLights
        ol1v3.comparator.api.Checks.registerWithArgument("stepped_aside", arg -> {
            boolean aside = SodiumDynamicLights.steppedAside;
            return ol1v3.comparator.api.Checks.result(aside == Boolean.parseBoolean(arg.trim()), "stepped aside " + aside
                + ", mode in effect " + SodiumDynamicLights.get().config.getDynamicLightsMode());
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

        // java smooth_lighting false  -> Minecraft's smooth lighting setting: Sodium lights flat faces in another place
        ol1v3.comparator.api.Checks.registerWithArgument("smooth_lighting", arg -> {
            var mc = Minecraft.getInstance();
            var status = Boolean.parseBoolean(arg.trim()) ? net.minecraft.client.AmbientOcclusionStatus.MAX : net.minecraft.client.AmbientOcclusionStatus.OFF;
            //? if >=1.19 {
            mc.options.ambientOcclusion().set(status);
            //?} else {
            /*mc.options.ambientOcclusion = status;
            *///?}
            //? if <1.17 {
            /*// Sodium and Embeddium have a setting of their own here, which replaces Minecraft's
            if (toni.sodiumdynamiclights.platform.Platform.get().isModLoaded("sodium") || toni.sodiumdynamiclights.platform.Platform.get().isModLoaded("embeddium")) {
                try {
                    Object options = Class.forName("me.jellysquid.mods.sodium.client.SodiumClientMod").getMethod("options").invoke(null);
                    Object quality = options.getClass().getField("quality").get(options);
                    var field = quality.getClass().getField("smoothLighting");
                    field.set(quality, field.getType().getEnumConstants()[status == net.minecraft.client.AmbientOcclusionStatus.OFF ? 2 : 0]);
                } catch (ReflectiveOperationException e) {
                    return ol1v3.comparator.api.Checks.result(false, e.toString());
                }
            }
            *///?}
            mc.levelRenderer.allChanged();
            return ol1v3.comparator.api.Checks.result(true, "smooth lighting " + status);
        });

        // java entity_lights true  -> the setting for lights of entities other than players
        ol1v3.comparator.api.Checks.registerWithArgument("entity_lights", arg -> {
            DynamicLightsConfig.ENTITIES_LIGHT_SOURCE.set(Boolean.parseBoolean(arg.trim()));
            return ol1v3.comparator.api.Checks.result(true, "entity lights " + DynamicLightsConfig.ENTITIES_LIGHT_SOURCE.get());
        });

        // java beacon_light 12  -> gives beacons a light, as another mod would: no block entity has one by itself
        ol1v3.comparator.api.Checks.registerWithArgument("beacon_light", arg -> {
            int light = Integer.parseInt(arg.trim());
            toni.sodiumdynamiclights.api.DynamicLightHandlers.registerDynamicLightHandler(net.minecraft.world.level.block.entity.BlockEntityType.BEACON, beacon -> light);
            return ol1v3.comparator.api.Checks.result(true, "beacons light " + light);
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
