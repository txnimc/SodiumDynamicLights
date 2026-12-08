package toni.sodiumdynamiclights.platform.fabric;

//? fabric {
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.SodiumDynamicLightsClient;
import toni.sodiumdynamiclights.api.DynamicLightsInitializer;
import java.util.Arrays;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public final class FabricClientEntry implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        SodiumDynamicLightsClient.init();

        // Other mods' dynamic light entrypoints: ours, and the ones written for LambDynamicLights ("dynamiclights").
        for (var container : FabricLoader.getInstance().getEntrypointContainers("sodiumdynamiclights", DynamicLightsInitializer.class)) {
            container.getEntrypoint().onInitializeDynamicLights();
        }
        // "dynamiclights" entrypoints are written for LambDynamicLights. Its Java interface is not part of this mod
        // (the lights those mods declare in dynamiclights/ json files are read, see DataItemLights), so only the old
        // kind without arguments can be run here; with LambDynamicLights installed it runs them itself.
        if (SodiumDynamicLights.steppedAside) return;
        java.util.List<net.fabricmc.loader.api.entrypoint.EntrypointContainer<Object>> others;
        try {
            others = FabricLoader.getInstance().getEntrypointContainers("dynamiclights", Object.class);
        } catch (Throwable e) {
            SodiumDynamicLights.LOG.warn("The dynamic lights integrations of other mods could not be read: {}", e.toString());
            others = java.util.List.of();
        }
        for (var container : others) {
            String mod = container.getProvider().getMetadata().getId();
            try {
                Object initializer = container.getEntrypoint();
                var plain = Arrays.stream(initializer.getClass().getMethods())
                    .filter(method -> method.getName().equals("onInitializeDynamicLights") && method.getParameterCount() == 0).findFirst();
                if (plain.isPresent()) {
                    plain.get().invoke(initializer);
                } else {
                    SodiumDynamicLights.LOG.info("The dynamic lights code of '{}' needs LambDynamicLights itself: only its dynamiclights files are used", mod);
                }
            } catch (Throwable e) {
                SodiumDynamicLights.LOG.warn("The dynamic lights integration of '{}' could not be started: {}", mod, e.toString());
            }
        }
    }
}
//?}
