package toni.sodiumdynamiclights.playtest;

import java.util.Locale;

/**
 * Minecraft version predicates for playtest scripts, in the Stonecutter syntax: {@code >=1.21.5}, {@code <26.1},
 * {@code >=1.21 <1.21.9} (space = and), {@code =1.20.1} or a bare {@code 1.20.1}. No Minecraft classes.
 */
public final class McVersion {
    private McVersion() {
    }

    public static int compare(String a, String b) {
        int[] x = parts(a), y = parts(b);
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(i < x.length ? x[i] : 0, i < y.length ? y[i] : 0);
            if (c != 0) return c;
        }
        return 0;
    }

    public static boolean matches(String version, String predicate) {
        for (String token : predicate.trim().split("\\s+")) {
            if (token.isEmpty()) continue;
            String op = token.startsWith(">=") || token.startsWith("<=") ? token.substring(0, 2)
                : token.startsWith(">") || token.startsWith("<") || token.startsWith("=") ? token.substring(0, 1) : "";
            int c = compare(version, token.substring(op.length()));
            boolean ok = switch (op) {
                case ">=" -> c >= 0;
                case "<=" -> c <= 0;
                case ">" -> c > 0;
                case "<" -> c < 0;
                default -> c == 0;
            };
            if (!ok) return false;
        }
        return true;
    }

    private static int[] parts(String v) {
        String core = v.trim().toLowerCase(Locale.ROOT).split("[-+]", 2)[0];
        String[] s = core.split("\\.");
        int[] out = new int[s.length];
        for (int i = 0; i < s.length; i++) {
            try {
                out[i] = Integer.parseInt(s[i]);
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }
}
