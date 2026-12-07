package toni.sodiumdynamiclights;

import toni.sodiumdynamiclights.platform.Platform;
import toni.sodiumdynamiclights.playtest.PlaytestChecks;

/** Client-only setup, called by each loader's client entry after {@link SodiumDynamicLights#init}. Never runs on a dedicated server. */
public final class SodiumDynamicLightsClient {
    private SodiumDynamicLightsClient() {
    }

    public static void init() {
        new SodiumDynamicLights().onInitializeClient();

        // The settings page, when Sodium Options API is there (reached by name: the mod is optional at run time).
        if (Platform.get().isModLoaded("sodium_options_api")) {
            try {
                Class.forName("toni.sodiumdynamiclights.compat.OptionsPage").getMethod("register").invoke(null);
            } catch (ReflectiveOperationException | LinkageError e) {
                SodiumDynamicLights.LOG.warn("Could not add the settings page to Sodium", e);
            }
        } else {
            SodiumDynamicLights.LOG.info("Sodium Options API is not installed: settings are in config/{} only", DynamicLightsConfig.FILE_NAME);
        }

        // Checks a playtest script can run with `java <name>` (dev/playtest/README.md). Registering is free; they only
        // run during a playtest.
        PlaytestChecks.register("mod_loaded", () -> PlaytestChecks.result(Platform.get() != null,
            "platform " + (Platform.get() == null ? "missing" : Platform.get().loader())));
        toni.sodiumdynamiclights.selftest.LightChecks.register();
        SodiumDynamicLights.LOG.info("{} client ready", SodiumDynamicLights.NAME);
    }
}
