package toni.sodiumdynamiclights.platform;

import java.nio.file.Path;

/**
 * What the mod needs from the mod loader: the seam between the shared code and platform/fabric, platform/neoforge
 * and platform/forge. Each loader's entry class implements it and passes itself to SodiumDynamicLights.init. Add a method here
 * (and to every entry) instead of calling a loader API from shared code.
 */
public interface Platform {
    /** "fabric", "neoforge" or "forge". */
    String loader();

    boolean isClient();

    Path gameDir();

    Path configDir();

    boolean isModLoaded(String modId);

    static Platform get() {
        return Holder.current;
    }

    static void set(Platform platform) {
        Holder.current = platform;
    }

    final class Holder {
        private static volatile Platform current;

        private Holder() {
        }
    }
}
