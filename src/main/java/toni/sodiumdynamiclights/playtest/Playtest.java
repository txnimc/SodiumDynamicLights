package toni.sodiumdynamiclights.playtest;

import toni.sodiumdynamiclights.SodiumDynamicLights;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

/**
 * The in-game half of the playtest harness (dev/playtest). Does nothing unless the game was started with
 * -Dsodiumdynamiclights.playtest=<output dir>, which dev/playtest/playtest.py sets through Gradle's runClient.
 *
 * <p>Once the quick-play world has loaded it runs the steps of the script in -Dsodiumdynamiclights.playtest.script with the real
 * player, real key bindings and the integrated server's commands, records every check, takes screenshots, writes
 * <out>/results.json and closes the game. The script language is in dev/playtest/README.md. Version-dependent calls
 * live in {@link PlaytestCompat}.
 */
public final class Playtest {
    private static final String P = SodiumDynamicLights.MOD_ID + ".playtest";
    private static final String OUT_DIR = System.getProperty(P);
    public static final boolean ACTIVE = OUT_DIR != null && !OUT_DIR.isBlank();
    private static final boolean SHOW_WINDOW = "1".equals(System.getProperty(P + ".show"));
    private static boolean windowHidden;

    private static final String MC = System.getProperty(P + ".mc", "0");
    private static final String LOADER = System.getProperty(P + ".loader", "?");
    private static final String SCRIPT = System.getProperty(P + ".script", "");
    /** Ticks in the world before the first step, so chunks around the player are loaded and rendered. */
    private static final int SETTLE_TICKS = Integer.getInteger(P + ".settle", 60);
    /** How long the game may sit outside a world (title screen, a failed quick play) before the run gives up. */
    private static final int MAX_TITLE_TICKS = Integer.getInteger(P + ".titleTimeout", 20 * 180);

    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, SodiumDynamicLights.MOD_ID + "-playtest-writer");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger PENDING = new AtomicInteger();

    private static final List<String> results = new ArrayList<>();
    private static final List<String> shots = new ArrayList<>();
    private static final Map<KeyMapping, Integer> held = new HashMap<>();
    private static List<PlaytestScript.Step> steps = List.of();
    private static int pc, waitUntil, titleTicks, worldTicks = -1, failures;
    private static boolean failFast, finished, stopped;
    private static String pendingShot;
    private static long stopAt;

    private Playtest() {
    }

    public static void onTick(Minecraft mc) {
        if (finished) {
            if (!stopped && (PENDING.get() == 0 || System.currentTimeMillis() > stopAt)) {
                stopped = true;
                log("done, closing the game");
                mc.stop();
            }
            return;
        }
        if (mc.level == null || mc.player == null || mc.getSingleplayerServer() == null) {
            if (worldTicks >= 0) {
                fail("world", "left the world before the script ended (at step " + pc + ")");
                finish();
            } else if (++titleTicks > MAX_TITLE_TICKS) {
                fail("world", "never reached the quick-play world in " + MAX_TITLE_TICKS / 20 + " s (is run/saves/<world> there?)");
                finish();
            }
            return;
        }
        if (++worldTicks == 0) start(mc);
        if (finished || worldTicks < SETTLE_TICKS) return;

        held.entrySet().removeIf(e -> {
            boolean done = worldTicks >= e.getValue();
            e.getKey().setDown(!done);
            return done;
        });
        if (pendingShot != null || worldTicks < waitUntil) return;
        while (!finished && pc < steps.size()) {
            PlaytestScript.Step step = steps.get(pc++);
            boolean goOn;
            try {
                goOn = run(mc, step);
            } catch (Throwable e) {
                fail("script/" + step.line(), step.where() + " threw " + e);
                goOn = true;
            }
            if (failFast && failures > 0) finish();
            if (!goOn) return;
        }
        if (!finished) finish();
    }

    /** After every rendered frame: screenshots are taken here, from the frame that was just drawn. */
    public static void onFrame(Minecraft mc) {
        if (!windowHidden) {
            // on the first frame, so the window is gone long before the world loads (playtest.py --show keeps it)
            windowHidden = true;
            if (!SHOW_WINDOW) PlaytestCompat.hideWindow(mc);
        }
        if (pendingShot == null) return;
        String name = pendingShot;
        pendingShot = null;
        Path file = Path.of(OUT_DIR, "shots", name + ".png");
        PENDING.incrementAndGet();
        try {
            PlaytestCompat.screenshot(mc, img -> WRITER.execute(() -> {
                try (img) {
                    Files.createDirectories(file.getParent());
                    img.writeToFile(file);
                } catch (Exception e) {
                    log("screenshot " + name + " failed: " + e);
                } finally {
                    PENDING.decrementAndGet();
                }
            }));
            shots.add(name);
        } catch (Throwable e) {
            PENDING.decrementAndGet();
            fail("shot/" + name, "screenshot failed: " + e);
        }
    }

    private static void start(Minecraft mc) {
        log("world loaded on " + LOADER + " " + MC + ", script " + (SCRIPT.isEmpty() ? "(built-in)" : SCRIPT));
        if ("1".equals(System.getProperty(P + ".audit"))) auditMixins();
        try {
            String text = SCRIPT.isEmpty() ? defaultScript() : Files.readString(Path.of(SCRIPT), StandardCharsets.UTF_8);
            steps = PlaytestScript.parse(text, MC);
            log(steps.size() + " steps");
        } catch (PlaytestScript.ParseException e) {
            fail("script", e.getMessage());
            finish();
        } catch (Exception e) {
            fail("script", "cannot read " + SCRIPT + ": " + e);
            finish();
        }
    }

    /** No script given: run every registered Java check and take one screenshot. */
    private static String defaultScript() {
        StringBuilder b = new StringBuilder("shot world\n");
        for (String name : PlaytestChecks.names()) b.append("java ").append(name).append('\n');
        return b.toString();
    }

    /** Runs one step; false when the script has to wait (a `wait` or a screenshot) before the next one. */
    private static boolean run(Minecraft mc, PlaytestScript.Step s) throws Exception {
        String a = s.arg();
        switch (s.op()) {
            case "wait" -> {
                waitUntil = worldTicks + Integer.parseInt(a);
                return false;
            }
            case "cmd" -> {
                CommandCapture out = command(mc, a);
                log("cmd " + a + (out.lines.isEmpty() ? "" : "  -> " + out.text()));
                if (out.failedForReal()) fail("cmd/" + s.line(), "/" + a + " failed: " + out.text());
            }
            case "check" -> {
                String[] nr = s.nameAndRest();
                CommandCapture out = command(mc, nr[1]);
                record(nr[0], !out.failed() && !out.lines.isEmpty(), "/" + nr[1] + " -> " + (out.lines.isEmpty() ? "(no output)" : out.text()));
            }
            case "expect" -> {
                String[] e = PlaytestScript.expectParts(a);
                CommandCapture out = command(mc, e[2]);
                Pattern re = Pattern.compile(e[1]);
                boolean hit = out.lines.stream().anyMatch(l -> re.matcher(l.text()).find());
                record(e[0], hit, "/" + e[2] + " -> " + (out.lines.isEmpty() ? "(no output)" : out.text()) + (hit ? "" : "  (wanted /" + e[1] + "/)"));
            }
            case "press" -> {
                KeyMapping k = key(mc, a);
                if (k == null) fail("script/" + s.line(), "no key binding '" + a + "'");
                else KeyMapping.click(k.getDefaultKey());
            }
            case "hold" -> {
                String[] w = a.split("\\s+");
                KeyMapping k = key(mc, w[0]);
                if (k == null) fail("script/" + s.line(), "no key binding '" + w[0] + "'");
                else {
                    k.setDown(true);
                    held.put(k, worldTicks + Integer.parseInt(w[1]));
                }
            }
            case "release" -> {
                KeyMapping k = key(mc, a);
                if (k != null) {
                    k.setDown(false);
                    held.remove(k);
                }
            }
            case "look" -> {
                String[] w = a.split("\\s+");
                float yaw = Float.parseFloat(w[0]), pitch = Float.parseFloat(w[1]);
                mc.player.setYRot(yaw);
                mc.player.setYHeadRot(yaw);
                mc.player.setXRot(pitch);
            }
            case "slot" -> PlaytestCompat.selectSlot(mc.player, Integer.parseInt(a) - 1);
            case "camera" -> mc.options.setCameraType(switch (a) {
                case "first" -> CameraType.FIRST_PERSON;
                case "front" -> CameraType.THIRD_PERSON_FRONT;
                default -> CameraType.THIRD_PERSON_BACK;
            });
            case "hud" -> PlaytestCompat.hideHud(mc, "off".equals(a));
            case "shot" -> {
                pendingShot = a.replaceAll("[^A-Za-z0-9_.-]", "_");
                return false;
            }
            case "screen" -> {
                String[] nr = s.nameAndRest();
                Object screen = PlaytestCompat.screen(mc);
                String actual = screen == null ? "none" : screen.getClass().getSimpleName();
                String want = nr[1];
                boolean ok = "none".equalsIgnoreCase(want) ? screen == null
                    : screen != null && (actual.equalsIgnoreCase(want) || screen.getClass().getName().equalsIgnoreCase(want));
                record(nr[0], ok, "screen is " + (screen == null ? "none" : screen.getClass().getName()) + ", wanted " + want);
            }
            case "close" -> PlaytestCompat.closeScreen(mc);
            case "java" -> {
                String[] nr = s.nameAndRest();
                Function<String, PlaytestChecks.Result> check = PlaytestChecks.get(nr[0]);
                if (check == null) fail(a, "no Java check '" + nr[0] + "' registered (PlaytestChecks.register)");
                else {
                    PlaytestChecks.Result r = check.apply(nr[1]);
                    record(a, r.pass(), r.detail());
                }
            }
            case "log" -> log(a);
            case "logged" -> {
                // checked by playtest.py in the game log after the run
            }
            case "fail-fast" -> failFast = "on".equals(a);
            case "end" -> {
                finish();
                return false;
            }
            default -> throw new IllegalStateException("unhandled step " + s.op());
        }
        return true;
    }

    /** Runs a command on the integrated server as the server itself (permission level 4) and keeps its output. */
    private static CommandCapture command(Minecraft mc, String command) throws Exception {
        MinecraftServer server = mc.getSingleplayerServer();
        CommandCapture out = new CommandCapture();
        String c = command.startsWith("/") ? command.substring(1) : command;
        server.submit(() -> {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(out), c);
        }).get(10, TimeUnit.SECONDS);
        return out;
    }

    /** A key binding by name: `key.jump`, `jump`, or the last part of a mod's `key.sodium_dynamic_lights.something`. */
    private static KeyMapping key(Minecraft mc, String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (KeyMapping k : mc.options.keyMappings) {
            String id = k.getName().toLowerCase(Locale.ROOT);
            if (id.equals(n) || id.equals("key." + n) || id.endsWith("." + n)) return k;
        }
        return null;
    }

    private static void auditMixins() {
        try {
            Class<?> env = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment");
            Object current = env.getMethod("getCurrentEnvironment").invoke(null);
            env.getMethod("audit").invoke(current);
            log("mixin audit done");
        } catch (ReflectiveOperationException | LinkageError e) {
            log("mixin audit unavailable: " + e);
        }
    }

    private static void record(String name, boolean pass, String detail) {
        if (!pass) failures++;
        results.add("{\"name\":" + json(name) + ",\"pass\":" + pass + ",\"detail\":" + json(detail) + "}");
        log((pass ? "PASS " : "FAIL ") + name + "  " + detail);
    }

    private static void fail(String name, String detail) {
        record(name, false, detail);
    }

    private static void finish() {
        if (finished) return;
        finished = true;
        for (KeyMapping k : held.keySet()) k.setDown(false);
        held.clear();
        String json = "{\n  \"mod\": " + json(SodiumDynamicLights.MOD_ID) + ",\n  \"loader\": " + json(LOADER) + ",\n  \"mc\": " + json(MC)
            + ",\n  \"script\": " + json(SCRIPT) + ",\n  \"passed\": " + (failures == 0) + ",\n  \"shots\": ["
            + String.join(", ", shots.stream().map(Playtest::json).toList()) + "],\n  \"results\": [\n    "
            + String.join(",\n    ", results) + "\n  ]\n}\n";
        try {
            Files.createDirectories(Path.of(OUT_DIR));
            Files.writeString(Path.of(OUT_DIR, "results.json"), json, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log("cannot write results.json: " + e);
        }
        log("finished: " + (failures == 0 ? "all passed" : failures + " failed") + ", " + results.size() + " checks, " + shots.size() + " screenshots");
        stopAt = System.currentTimeMillis() + 15_000;
    }

    private static void log(String message) {
        SodiumDynamicLights.LOG.info("[playtest] {}", message);
    }

    private static String json(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        return b.append('"').toString();
    }
}
