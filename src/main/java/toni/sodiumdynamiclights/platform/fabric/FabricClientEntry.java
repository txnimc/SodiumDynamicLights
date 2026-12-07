package toni.sodiumdynamiclights.platform.fabric;

//? fabric {
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.SodiumDynamicLightsClient;
import dev.lambdaurora.lambdynlights.api.DynamicLightsInitializer;
import dev.lambdaurora.lambdynlights.api.item.ItemLightSourceManager;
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
        // "dynamiclights" entrypoints are compiled against LambDynamicLights itself, whose interface has changed over
        // time, so they are taken as plain objects and called by method name: first without arguments, then with an
        // item light source manager.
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
                var methods = Arrays.stream(initializer.getClass().getMethods())
                    .filter(method -> method.getName().equals("onInitializeDynamicLights")).toList();
                var plain = methods.stream().filter(method -> method.getParameterCount() == 0).findFirst();
                if (plain.isPresent()) {
                    plain.get().invoke(initializer);
                } else {
                    methods.stream().filter(method -> method.getParameterCount() == 1).findFirst().orElseThrow()
                        .invoke(initializer, new ItemLightSourceManager() { });
                }
            } catch (Throwable e) {
                SodiumDynamicLights.LOG.warn("The dynamic lights integration of '{}' could not be started: {}", mod, e.toString());
            }
        }
    }
}
//?}
