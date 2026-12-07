package toni.sodiumdynamiclights.playtest;

import toni.sodiumdynamiclights.SodiumDynamicLights;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Runs on both sides at mod init, before any Minecraft class is needed: writes the process id where
 * dev/playtest/playtest.py asked (-Dsodiumdynamiclights.playtest.pidfile), so the runner can stop a game that hangs.
 */
public final class PlaytestBoot {
    private PlaytestBoot() {
    }

    public static void init() {
        String pidFile = System.getProperty(SodiumDynamicLights.MOD_ID + ".playtest.pidfile");
        if (pidFile == null || pidFile.isBlank()) return;
        try {
            Path p = Path.of(pidFile);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            Files.writeString(p, Long.toString(ProcessHandle.current().pid()));
        } catch (Exception e) {
            SodiumDynamicLights.LOG.warn("[playtest] cannot write pid file {}: {}", pidFile, e.toString());
        }
    }
}
