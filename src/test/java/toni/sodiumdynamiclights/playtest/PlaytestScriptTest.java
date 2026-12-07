package toni.sodiumdynamiclights.playtest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Runs without Minecraft: `./gradlew :<target>:test`. Also parses every script in dev/playtest/client. */
class PlaytestScriptTest {
    @Test
    void versions() {
        assertTrue(McVersion.matches("1.21.1", ">=1.21 <1.21.9"));
        assertFalse(McVersion.matches("26.1.2", "<26.1"));
        assertTrue(McVersion.matches("1.20.1", "1.20.1"));
        assertTrue(McVersion.matches("26.3", ">=26.3"));
        assertTrue(McVersion.compare("1.21.11", "1.21.9") > 0);
        assertEquals(0, McVersion.compare("1.21", "1.21.0"));
    }

    @Test
    void parsesStepsAndGates() throws Exception {
        String script = """
            # comment
            wait 20
            [>=1.21.11] cmd gamerule advance_time false
            [<1.21.11] cmd gamerule doDaylightCycle false
            check stone execute if block 0 -61 0 minecraft:stone
            expect seed /Seed/ seed
            hold key.forward 40
            look -90 10.5
            shot after_walk
            """;
        List<PlaytestScript.Step> modern = PlaytestScript.parse(script, "26.3");
        assertEquals(List.of("wait", "cmd", "check", "expect", "hold", "look", "shot"), modern.stream().map(PlaytestScript.Step::op).toList());
        assertEquals("gamerule advance_time false", modern.get(1).arg());
        assertEquals("gamerule doDaylightCycle false", PlaytestScript.parse(script, "1.20.1").get(1).arg());
        assertArrayEquals(new String[] {"stone", "execute if block 0 -61 0 minecraft:stone"}, modern.get(2).nameAndRest());
        assertArrayEquals(new String[] {"seed", "Seed", "seed"}, PlaytestScript.expectParts(modern.get(3).arg()));
    }

    @Test
    void rejectsMistakesWithTheLine() {
        var e = assertThrows(PlaytestScript.ParseException.class, () -> PlaytestScript.parse("wait 5\nwalk 3\n", "26.3"));
        assertTrue(e.getMessage().startsWith("line 2"), e.getMessage());
        assertThrows(PlaytestScript.ParseException.class, () -> PlaytestScript.parse("wait soon", "26.3"));
        assertThrows(PlaytestScript.ParseException.class, () -> PlaytestScript.parse("slot 10", "26.3"));
        assertThrows(PlaytestScript.ParseException.class, () -> PlaytestScript.parse("expect x missing-slashes cmd", "26.3"));
        assertThrows(PlaytestScript.ParseException.class, () -> PlaytestScript.parse("camera sideways", "26.3"));
    }

    @Test
    void everyCommittedScriptParses() throws Exception {
        Path dir = repoRoot().resolve("dev/playtest/client");
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".txt")).toList()) {
                for (String mc : List.of("1.20.1", "1.21.1", "26.1.2", "26.3")) {
                    PlaytestScript.parse(Files.readString(f), mc);
                }
            }
        }
    }

    /** Tests run in versions/<target>; the scripts live at the repository root. */
    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("dev/playtest"))) p = p.getParent();
        return p == null ? Path.of("") : p;
    }
}
