package toni.sodiumdynamiclights.playtest;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A playtest script (dev/playtest/client/*.txt): one step per line, parsed up front so a typo fails the run at once
 * instead of halfway through. No Minecraft classes, so it is unit tested (src/test). The language is described in
 * dev/playtest/README.md; {@link #OPS} lists the steps.
 */
public final class PlaytestScript {
    public record Step(int line, String op, String arg) {
        /** The argument split once at the first space: {@code check name rest of the command}. */
        public String[] nameAndRest() {
            int sp = arg.indexOf(' ');
            return sp < 0 ? new String[] {arg, ""} : new String[] {arg.substring(0, sp), arg.substring(sp + 1).trim()};
        }

        public String where() {
            return "line " + line + " (" + op + ")";
        }
    }

    public static final class ParseException extends Exception {
        public ParseException(int line, String message) {
            super("line " + line + ": " + message);
        }
    }

    public static final Set<String> OPS = Set.of("wait", "cmd", "check", "expect", "press", "hold", "release", "look", "slot",
        "camera", "hud", "shot", "screen", "close", "java", "log", "logged", "fail-fast", "end");

    private static final Pattern GATE = Pattern.compile("^\\[([^\\]]*)]\\s*(.*)$");
    private static final Pattern EXPECT = Pattern.compile("^(\\S+)\\s+/(.*)/\\s+(.+)$");
    private static final Pattern LOGGED = Pattern.compile("^(\\S+)\\s+/(.*)/$");

    private PlaytestScript() {
    }

    /** Parses [text] for Minecraft [mc]: lines gated with {@code [>=1.21.11]} that don't match are left out. */
    public static List<Step> parse(String text, String mc) throws ParseException {
        List<Step> steps = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            int n = i + 1;
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            Matcher gate = GATE.matcher(line);
            if (gate.matches()) {
                if (!McVersion.matches(mc, gate.group(1))) continue;
                line = gate.group(2).trim();
            }
            int sp = line.indexOf(' ');
            String op = (sp < 0 ? line : line.substring(0, sp)).toLowerCase(java.util.Locale.ROOT);
            String arg = sp < 0 ? "" : line.substring(sp + 1).trim();
            if (!OPS.contains(op)) throw new ParseException(n, "unknown step '" + op + "' (one of " + String.join(", ", new java.util.TreeSet<>(OPS)) + ")");
            validate(n, op, arg);
            steps.add(new Step(n, op, arg));
        }
        return steps;
    }

    /** For {@code expect name /regex/ command}: {name, regex, command}. */
    public static String[] expectParts(String arg) {
        Matcher m = EXPECT.matcher(arg);
        return m.matches() ? new String[] {m.group(1), m.group(2), m.group(3)} : null;
    }

    private static void validate(int n, String op, String arg) throws ParseException {
        String[] w = arg.isEmpty() ? new String[0] : arg.split("\\s+");
        switch (op) {
            case "wait" -> number(n, w, 0, "wait <ticks>");
            case "cmd", "press", "release", "java", "log", "shot" -> need(n, w.length >= 1, op + " needs an argument");
            case "check" -> need(n, w.length >= 2, "check <name> <command>");
            case "expect" -> {
                need(n, expectParts(arg) != null, "expect <name> /<regex>/ <command>");
                try {
                    Pattern.compile(expectParts(arg)[1]);
                } catch (RuntimeException e) {
                    throw new ParseException(n, "bad regex: " + e.getMessage());
                }
            }
            case "hold" -> {
                need(n, w.length == 2, "hold <key> <ticks>");
                number(n, w, 1, "hold <key> <ticks>");
            }
            case "look" -> {
                need(n, w.length == 2, "look <yaw> <pitch>");
                decimal(n, w[0]);
                decimal(n, w[1]);
            }
            case "slot" -> {
                number(n, w, 0, "slot <1-9>");
                int s = Integer.parseInt(w[0]);
                need(n, s >= 1 && s <= 9, "slot <1-9>");
            }
            case "camera" -> need(n, w.length == 1 && Set.of("first", "back", "front").contains(w[0]), "camera first|back|front");
            case "hud", "fail-fast" -> need(n, w.length == 1 && Set.of("on", "off").contains(w[0]), op + " on|off");
            case "screen" -> need(n, w.length == 2, "screen <name> <ScreenClassName|none>");
            // checked by playtest.py against the game log after the run; nothing to do in game
            case "logged" -> need(n, LOGGED.matcher(arg).matches(), "logged <name> /<regex>/");
            default -> {
            }
        }
    }

    private static void need(int n, boolean ok, String usage) throws ParseException {
        if (!ok) throw new ParseException(n, "usage: " + usage);
    }

    private static void number(int n, String[] w, int i, String usage) throws ParseException {
        need(n, w.length > i, usage);
        try {
            if (Integer.parseInt(w[i]) < 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            throw new ParseException(n, "usage: " + usage + " ('" + w[i] + "' is not a whole number)");
        }
    }

    private static void decimal(int n, String s) throws ParseException {
        try {
            Double.parseDouble(s);
        } catch (NumberFormatException e) {
            throw new ParseException(n, "'" + s + "' is not a number");
        }
    }
}
