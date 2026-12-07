package toni.sodiumdynamiclights.platform.fabric;

//? fabric {
import toni.sodiumdynamiclights.SodiumDynamicLights;
import toni.sodiumdynamiclights.platform.Platform;
import java.nio.file.Path;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public final class FabricEntry implements ModInitializer, Platform {
    @Override
    public void onInitialize() {
        SodiumDynamicLights.init(this);
    }

    @Override
    public String loader() {
        return "fabric";
    }

    @Override
    public boolean isClient() {
        return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
    }

    @Override
    public Path gameDir() {
        return FabricLoader.getInstance().getGameDir();
    }

    @Override
    public Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    @Override
    public boolean isModLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId);
    }
}
//?}
