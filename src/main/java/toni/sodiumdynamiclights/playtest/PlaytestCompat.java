package toni.sodiumdynamiclights.playtest;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;

/**
 * Every call of the playtest director that differs between the supported Minecraft versions, in one file.
 *
 * <p>On 26.x every loader runs the game with Mojang's names, so where the client API moved between 26.1 and 26.3
 * (screens and the HUD went through the retained-mode GUI rewrite) members are looked up by name instead of guessing
 * an exact `//? if` boundary. On 1.x they are called directly: Fabric 1.x runs with intermediary names, where a
 * lookup by Mojang name would find nothing. If a new Minecraft version breaks the build here, find the new member
 * with javap against that version's jar (minecraft-modding skill, version-bump method) and add a branch.
 */
final class PlaytestCompat {
    private static final Object MISSING = new Object();

    private PlaytestCompat() {
    }

    /**
     * Takes the game window off the screen (playtests run in the background: no window to steal the keyboard focus or
     * capture the mouse). The game keeps rendering into its own framebuffer, which is what screenshots read.
     */
    static void hideWindow(Minecraft mc) {
        //? if >=26.3 {
        org.lwjgl.sdl.SDLVideo.SDL_HideWindow(mc.getWindow().handle());
        //?}
        //? if >=1.21.9 <26.3 {
        /*org.lwjgl.glfw.GLFW.glfwHideWindow(mc.getWindow().handle());
        *///?}
        //? if <1.21.9 {
        /*org.lwjgl.glfw.GLFW.glfwHideWindow(mc.getWindow().getWindow());
        *///?}
    }

    /** The open screen, or null. */
    static Object screen(Minecraft mc) {
        //? if >=26.1 {
        Object screen = member(mc, "screen");
        if (screen != MISSING) return screen;
        Object gui = member(mc, "gui");
        Object viaGui = gui == MISSING ? MISSING : member(gui, "screen");
        return viaGui == MISSING ? null : viaGui;
        //?} else {
        /*return mc.screen;
        *///?}
    }

    static void closeScreen(Minecraft mc) {
        //? if >=26.1 {
        if (!invokeSetScreen(mc)) {
            Object gui = member(mc, "gui");
            if (gui == MISSING || !invokeSetScreen(gui)) throw new IllegalStateException("no setScreen on Minecraft or its gui");
        }
        //?} else {
        /*mc.setScreen(null);
        *///?}
    }

    static void hideHud(Minecraft mc, boolean hidden) {
        //? if >=26.1 {
        if (setBoolean(mc.options, "hideGui", hidden)) return;
        Object gui = member(mc, "gui");
        Object hud = gui == MISSING ? MISSING : member(gui, "hud");
        if (hud == MISSING || !setBoolean(hud, "isHidden", hidden)) throw new IllegalStateException("cannot find the HUD's hidden flag");
        //?} else {
        /*mc.options.hideGui = hidden;
        *///?}
    }

    static void selectSlot(LocalPlayer player, int slot) {
        //? if >=1.21.5 {
        player.getInventory().setSelectedSlot(slot);
        //?} else {
        /*player.getInventory().selected = slot;
        *///?}
    }

    /** Captures the last rendered frame; [then] gets the image (and must close it). */
    static void screenshot(Minecraft mc, Consumer<NativeImage> then) {
        RenderTarget target = mainTarget(mc);
        //? if >=1.21.5 {
        Screenshot.takeScreenshot(target, then);
        //?} else {
        /*then.accept(Screenshot.takeScreenshot(target));
        *///?}
    }

    private static RenderTarget mainTarget(Minecraft mc) {
        //? if >=26.1 {
        Object direct = member(mc, "getMainRenderTarget");
        if (direct instanceof RenderTarget t) return t;
        Object renderer = member(mc, "gameRenderer");
        Object viaRenderer = renderer == MISSING ? MISSING : member(renderer, "mainRenderTarget");
        if (viaRenderer instanceof RenderTarget t) return t;
        throw new IllegalStateException("cannot find the main render target");
        //?} else {
        /*return mc.getMainRenderTarget();
        *///?}
    }

    // --- lookups by Mojang name (26.x only) ---

    /** A field's value or a no-argument method's result, searched up the class hierarchy; MISSING if neither exists. */
    static Object member(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (ReflectiveOperationException | RuntimeException e) {
                return MISSING;
            }
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (NoSuchMethodException ignored) {
            } catch (ReflectiveOperationException | RuntimeException e) {
                return MISSING;
            }
        }
        return MISSING;
    }

    private static boolean setBoolean(Object target, String name, boolean value) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (f.getType() != boolean.class) return false;
                f.setAccessible(true);
                f.setBoolean(target, value);
                return true;
            } catch (NoSuchFieldException ignored) {
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }
        return false;
    }

    private static boolean invokeSetScreen(Object target) {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals("setScreen") || m.getParameterCount() != 1 || m.getParameterTypes()[0].isPrimitive()) continue;
                try {
                    m.setAccessible(true);
                    m.invoke(target, (Object) null);
                    return true;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return false;
                }
            }
        }
        return false;
    }
}
